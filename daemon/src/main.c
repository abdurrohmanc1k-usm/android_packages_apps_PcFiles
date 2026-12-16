/*
 * pc-sharesd: the root service behind the network shares of Files (PcFiles). It mounts a share at
 * /data/media/<user>/mnt/<name>, which apps see as <storage>/mnt/<name> (the user's own storage), and
 * unmounts it again. Files talks to it over a Unix socket with the line protocol in README.md.
 *
 *   pc-sharesd                              serve on init's socket (/dev/socket/pc_sharesd)
 *   pc-sharesd --socket PATH [--media DIR]  serve on PATH; DIR replaces /data/media (host trials, no mounts)
 *
 * SMB (cifs) and NFS are mounted by the kernel. For the shares Files serves itself (SFTP, FTP, WebDAV) the
 * service only opens /dev/fuse, mounts it and hands the descriptor to Files.
 */
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <ctype.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <unistd.h>

#define SOCKET_NAME "pc_sharesd"
#define ANDROID_SOCKET_ENV "ANDROID_SOCKET_" SOCKET_NAME
#define PACKAGES_LIST "/data/system/packages.list"
#define FILES_PACKAGE "org.lineageos.pcfiles"
#define AID_USER_OFFSET 100000u
#define AID_MEDIA_RW 1023u
#define MNT_DIR "mnt"
#define LINE_MAX_LEN 4096
#define ROOT_CAP 512
#define PATH_CAP 1024
#define FIELD_MAX 1024
#define MAX_FIELDS 24
#define MAX_NAME 100
#define SWEEP_MS 5000
#define MEDIA_CONTEXT "u:object_r:media_rw_data_file:s0"

struct field {
	char key[24];
	char value[FIELD_MAX];
};

struct request {
	char word[16];
	struct field fields[MAX_FIELDS];
	int count;
};

struct env {
	const char *media; /* /data/media */
	unsigned peer_uid;
	int trust_self; /* host trials */
};

/* ---- the line protocol ---------------------------------------------------------------- */

static int hex_value(char c)
{
	const char *p = c ? strchr("0123456789abcdef", tolower((unsigned char)c)) : NULL;
	return p ? (int)(p - "0123456789abcdef") : -1;
}

static int decode(const char *in, char *out, size_t cap)
{
	size_t n = 0;
	for (size_t i = 0; in[i]; i++, n++) {
		if (n + 1 >= cap)
			return -1;
		if (in[i] != '%') {
			out[n] = in[i];
			continue;
		}
		int hi = in[i + 1] ? hex_value(in[i + 1]) : -1;
		int lo = hi >= 0 && in[i + 2] ? hex_value(in[i + 2]) : -1;
		if (lo < 0)
			return -1;
		out[n] = (char)(hi << 4 | lo);
		i += 2;
	}
	out[n] = 0;
	return 0;
}

static int parse_request(char *line, struct request *r)
{
	memset(r, 0, sizeof *r);
	char *save = NULL;
	char *tok = strtok_r(line, " \r\n", &save);
	if (!tok || strlen(tok) >= sizeof r->word)
		return -1;
	strcpy(r->word, tok);
	while ((tok = strtok_r(NULL, " \r\n", &save))) {
		char *eq = strchr(tok, '=');
		if (!eq || eq == tok || (size_t)(eq - tok) >= sizeof r->fields[0].key || r->count == MAX_FIELDS)
			return -1;
		struct field *f = &r->fields[r->count++];
		memcpy(f->key, tok, (size_t)(eq - tok));
		if (decode(eq + 1, f->value, sizeof f->value))
			return -1;
	}
	return 0;
}

static const char *get(const struct request *r, const char *key)
{
	for (int i = 0; i < r->count; i++)
		if (!strcmp(r->fields[i].key, key))
			return r->fields[i].value;
	return "";
}

/* Percent-codes the bytes the line protocol keeps apart: anything outside [A-Za-z0-9._/:+-]. */
static void encode_value(const char *in, char *out, size_t cap)
{
	size_t n = 0;
	for (const unsigned char *p = (const unsigned char *)in; *p && n + 4 < cap; p++) {
		if (isalnum(*p) || strchr("._/:+-", *p))
			out[n++] = (char)*p;
		else
			n += (size_t)snprintf(out + n, cap - n, "%%%02X", *p);
	}
	out[n] = 0;
}

static void reply(int fd, const char *line)
{
	ssize_t ignored = send(fd, line, strlen(line), MSG_NOSIGNAL);
	(void)ignored;
}

static void reply_error(int fd, const char *code, int err)
{
	char line[128];
	snprintf(line, sizeof line, "ERR code=%s errno=%d\n", code, err);
	reply(fd, line);
}

/* ---- who may ask ---------------------------------------------------------------------- */

static unsigned find_files_app_id(void)
{
	FILE *f = fopen(PACKAGES_LIST, "r");
	char line[1024];
	unsigned app_id = 0;
	size_t n = strlen(FILES_PACKAGE);
	while (f && !app_id && fgets(line, sizeof line, f))
		if (!strncmp(line, FILES_PACKAGE, n) && line[n] == ' ')
			app_id = (unsigned)strtoul(line + n + 1, NULL, 10);
	if (f)
		fclose(f);
	return app_id;
}

/* Only Files of some user, and root (host trials: the daemon's own user). */
static int is_trusted(const struct env *env)
{
	if (env->peer_uid == 0 || (env->trust_self && env->peer_uid == getuid()))
		return 1;
	unsigned app_id = find_files_app_id();
	return app_id && env->peer_uid % AID_USER_OFFSET == app_id % AID_USER_OFFSET;
}

/* ---- names and paths ------------------------------------------------------------------ */

static int is_valid_name(const char *name)
{
	size_t n = strlen(name);
	if (!n || n > MAX_NAME || name[0] == '.')
		return 0;
	for (size_t i = 0; i < n; i++)
		if ((unsigned char)name[i] < ' ' || name[i] == '/' || name[i] == 0x7f)
			return 0;
	return 1;
}

static int has_forbidden(const char *s, int allow_comma)
{
	for (; *s; s++)
		if ((unsigned char)*s < ' ' || (!allow_comma && *s == ','))
			return 1;
	return 0;
}

static void build_root(const struct env *env, char *out, size_t cap)
{
	snprintf(out, cap, "%s/%u/" MNT_DIR, env->media, env->peer_uid / AID_USER_OFFSET);
}

static void build_path(const struct env *env, const char *name, char *out, size_t cap)
{
	char root[ROOT_CAP];
	build_root(env, root, sizeof root);
	snprintf(out, cap, "%s/%s", root, name);
}

static int make_dir(const char *path, mode_t mode)
{
	if (mkdir(path, mode) && errno != EEXIST)
		return -1;
	if (chown(path, AID_MEDIA_RW, AID_MEDIA_RW) && getuid() == 0)
		return -1;
	return chmod(path, mode & 07777);
}

/* <media>/<user>/mnt with a .nomedia file, so the media scanner never crawls a network share. The user's own
 * folder is vold's: it has to exist already (the user is unlocked). */
static int prepare_root(const struct env *env)
{
	char root[ROOT_CAP], marker[PATH_CAP];
	build_root(env, root, sizeof root);
	if (make_dir(root, 0770))
		return -1;
	snprintf(marker, sizeof marker, "%s/.nomedia", root);
	int fd = open(marker, O_WRONLY | O_CREAT | O_CLOEXEC, 0660);
	if (fd < 0)
		return 0;
	if (fchown(fd, AID_MEDIA_RW, AID_MEDIA_RW))
		errno = 0;
	close(fd);
	return 0;
}

/* ---- the kernel mounts ---------------------------------------------------------------- */

static const char *classify(int err)
{
	switch (err) {
	case ENODEV:
		return "unsupported";
	case EACCES:
	case EPERM:
	case EKEYREJECTED:
	case EKEYREVOKED:
	case EKEYEXPIRED:
		return "denied";
	case ENOENT:
	case ENOTDIR:
		return "not_found";
	case ETIMEDOUT:
	case EHOSTDOWN:
	case EHOSTUNREACH:
	case ENETUNREACH:
	case ECONNREFUSED:
	case ECONNRESET:
	case EAGAIN:
		return "unreachable";
	default:
		return "mount_failed";
	}
}

/* With the media label first, so the storage service reads the files; a policy that refuses it gets the mount without. */
static int mount_labeled(const char *source, const char *path, const char *fs, unsigned long flags, const char *data)
{
	char with_context[2048];
	snprintf(with_context, sizeof with_context, "%s,context=" MEDIA_CONTEXT, data);
	if (!mount(source, path, fs, flags, with_context))
		return 0;
	return mount(source, path, fs, flags, data);
}

static void append_password(char *out, size_t cap, const char *password)
{
	size_t n = strlen(out);
	for (; *password && n + 3 < cap; password++) {
		out[n++] = *password;
		if (*password == ',')
			out[n++] = ',';
	}
	out[n] = 0;
}

/* //host/share[/dir]: the share and what is below it, with backslashes as the kernel's unc= wants. */
static void build_unc(char *out, size_t cap, const char *host, const char *share)
{
	size_t n = (size_t)snprintf(out, cap, "\\\\%s\\", host);
	for (const char *p = share; *p && n + 1 < cap; p++)
		out[n++] = *p == '/' ? '\\' : *p;
	out[n] = 0;
}

static int mount_cifs(const struct request *r, const char *path, unsigned long flags)
{
	const char *host = get(r, "host"), *share = get(r, "share");
	char unc[512], source[512], data[1536];
	build_unc(unc, sizeof unc, host, share);
	snprintf(source, sizeof source, "//%s/%s", host, share);
	snprintf(data, sizeof data, "unc=%s,ip=%s,uid=%u,gid=%u,file_mode=0660,dir_mode=0770,noperm,iocharset=utf8,nobrl",
		 unc, host, AID_MEDIA_RW, AID_MEDIA_RW);
	if (*get(r, "port"))
		snprintf(data + strlen(data), sizeof data - strlen(data), ",port=%s", get(r, "port"));
	if (*get(r, "vers"))
		snprintf(data + strlen(data), sizeof data - strlen(data), ",vers=%s", get(r, "vers"));
	if (!strcmp(get(r, "guest"), "1")) {
		strncat(data, ",guest", sizeof data - strlen(data) - 1);
	} else {
		snprintf(data + strlen(data), sizeof data - strlen(data), ",username=%s", get(r, "user"));
		if (*get(r, "domain"))
			snprintf(data + strlen(data), sizeof data - strlen(data), ",domain=%s", get(r, "domain"));
		strncat(data, ",password=", sizeof data - strlen(data) - 1);
		append_password(data, sizeof data, get(r, "pass"));
	}
	int failed = mount_labeled(source, path, "cifs", flags, data);
	memset(data, 0, sizeof data);
	return failed ? errno : 0;
}

/* NFS 4.2 first, then 3: servers that are only v3 answer the second try. */
static int mount_nfs(const struct request *r, const char *path, unsigned long flags)
{
	static const char *const VERSIONS[] = { "4.2", "3" };
	const char *host = get(r, "host"), *share = get(r, "share");
	const char *asked = get(r, "vers");
	char source[512], data[512];
	int err = 0;
	snprintf(source, sizeof source, "%s:%s", host, share);
	for (size_t i = 0; i < sizeof VERSIONS / sizeof *VERSIONS; i++) {
		const char *vers = *asked ? asked : VERSIONS[i];
		int is_v3 = !strcmp(vers, "3");
		snprintf(data, sizeof data, "addr=%s,vers=%s,proto=tcp,soft,timeo=100,retrans=3,noacl%s", host, vers,
			 is_v3 ? ",nolock,mountaddr=" : "");
		if (is_v3)
			strncat(data, host, sizeof data - strlen(data) - 1);
		if (*get(r, "port"))
			snprintf(data + strlen(data), sizeof data - strlen(data), ",port=%s", get(r, "port"));
		if (!mount_labeled(source, path, "nfs", flags, data))
			return 0;
		err = errno;
		if (*asked || err != EINVAL)
			break;
	}
	return err;
}

static int mount_fuse(const struct request *r, const char *path, unsigned long flags, int *fd_out)
{
	char data[256], source[PATH_CAP];
	int fd = open("/dev/fuse", O_RDWR | O_CLOEXEC);
	if (fd < 0)
		return errno;
	snprintf(data, sizeof data, "fd=%d,rootmode=40000,user_id=%u,group_id=%u,allow_other,max_read=1048576", fd,
		 AID_MEDIA_RW, AID_MEDIA_RW);
	snprintf(source, sizeof source, "pcshare:%s", get(r, "name"));
	if (mount_labeled(source, path, "fuse", flags, data)) {
		int err = errno;
		close(fd);
		return err;
	}
	*fd_out = fd;
	return 0;
}

static int has_mount_fs(const char *proto)
{
	return !strcmp(proto, "cifs") || !strcmp(proto, "nfs") || !strcmp(proto, "fuse");
}

static int check_mount_request(const struct request *r)
{
	const char *proto = get(r, "proto");
	if (!has_mount_fs(proto) || !is_valid_name(get(r, "name")))
		return -1;
	if (!strcmp(proto, "fuse"))
		return 0;
	struct in_addr v4;
	struct in6_addr v6;
	const char *host = get(r, "host");
	if (!inet_pton(AF_INET, host, &v4) && !inet_pton(AF_INET6, host, &v6))
		return -1;
	if (!*get(r, "share") || has_forbidden(get(r, "share"), 0) || has_forbidden(get(r, "user"), 0) ||
	    has_forbidden(get(r, "domain"), 0) || has_forbidden(get(r, "vers"), 0) || has_forbidden(get(r, "port"), 0) ||
	    has_forbidden(get(r, "pass"), 1))
		return -1;
	return 0;
}

static void send_fuse_reply(int sock, const char *line, int fuse_fd)
{
	char control[CMSG_SPACE(sizeof(int))] = { 0 };
	struct iovec iov = { (void *)line, strlen(line) };
	struct msghdr mh = { .msg_iov = &iov, .msg_iovlen = 1, .msg_control = control, .msg_controllen = sizeof control };
	struct cmsghdr *c = CMSG_FIRSTHDR(&mh);
	c->cmsg_level = SOL_SOCKET;
	c->cmsg_type = SCM_RIGHTS;
	c->cmsg_len = CMSG_LEN(sizeof(int));
	memcpy(CMSG_DATA(c), &fuse_fd, sizeof(int));
	ssize_t ignored = sendmsg(sock, &mh, MSG_NOSIGNAL);
	(void)ignored;
}

static void do_mount(int sock, const struct env *env, const struct request *r)
{
	char path[PATH_CAP], line[PATH_CAP + 32];
	const char *proto = get(r, "proto");
	unsigned long flags = MS_NOSUID | MS_NODEV | MS_NOEXEC | MS_NOATIME | (!strcmp(get(r, "ro"), "1") ? MS_RDONLY : 0);
	int fuse_fd = -1;
	if (check_mount_request(r))
		return reply_error(sock, "bad_request", 0);
	if (prepare_root(env))
		return reply_error(sock, "mount_failed", errno);
	build_path(env, get(r, "name"), path, sizeof path);
	umount2(path, MNT_DETACH); /* a share of the same name that was left behind, even a dead FUSE one */
	rmdir(path);
	if (make_dir(path, 0770))
		return reply_error(sock, "mount_failed", errno);
	int err = !strcmp(proto, "cifs") ? mount_cifs(r, path, flags)
		  : !strcmp(proto, "nfs") ? mount_nfs(r, path, flags)
					  : mount_fuse(r, path, flags, &fuse_fd);
	if (err) {
		rmdir(path);
		return reply_error(sock, classify(err), err);
	}
	snprintf(line, sizeof line, "OK path=%s\n", path);
	if (fuse_fd >= 0)
		send_fuse_reply(sock, line, fuse_fd);
	else
		reply(sock, line);
	if (fuse_fd >= 0)
		close(fuse_fd);
}

static void do_unmount(int sock, const struct env *env, const struct request *r)
{
	char path[PATH_CAP];
	if (!is_valid_name(get(r, "name")))
		return reply_error(sock, "bad_request", 0);
	build_path(env, get(r, "name"), path, sizeof path);
	if (umount2(path, !strcmp(get(r, "force"), "1") ? MNT_DETACH : 0) && errno != EINVAL && errno != ENOENT)
		return reply_error(sock, errno == EBUSY ? "busy" : "unmount_failed", errno);
	rmdir(path);
	reply(sock, "OK\n");
}

/* mountinfo writes space, tab, newline and backslash in a mount point as \ooo. */
static void unescape_mount_point(char *p)
{
	char *out = p;
	while (*p) {
		if (p[0] == '\\' && p[1] >= '0' && p[1] <= '3' && p[2] >= '0' && p[2] <= '7' && p[3] >= '0' && p[3] <= '7') {
			*out++ = (char)((p[1] - '0') * 64 + (p[2] - '0') * 8 + (p[3] - '0'));
			p += 4;
		} else {
			*out++ = *p++;
		}
	}
	*out = 0;
}

/* Every share mounted under this user's mnt folder, from this process' own mountinfo. */
static void do_list(int sock, const struct env *env)
{
	char root[ROOT_CAP], line[LINE_MAX_LEN * 2], text[LINE_MAX_LEN];
	FILE *f = fopen("/proc/self/mountinfo", "r");
	build_root(env, root, sizeof root);
	size_t root_len = strlen(root);
	while (f && fgets(text, sizeof text, f)) {
		char *p = text;
		for (int i = 0; i < 4 && p; i++) {
			p = strchr(p, ' ');
			p = p ? p + 1 : NULL;
		}
		char *end = p ? strchr(p, ' ') : NULL;
		char *fs = end ? strstr(end + 1, " - ") : NULL;
		if (!end || !fs)
			continue;
		*end = 0;
		unescape_mount_point(p);
		if (strncmp(p, root, root_len) || p[root_len] != '/')
			continue;
		char kind[24] = "";
		sscanf(fs + 3, "%23s", kind);
		char name[LINE_MAX_LEN];
		encode_value(p + root_len + 1, name, sizeof name);
		snprintf(line, sizeof line, "SHARE name=%s kind=%s\n", name, kind);
		reply(sock, line);
	}
	if (f)
		fclose(f);
	reply(sock, "OK\n");
}

static void serve_client(int sock, const struct env *env)
{
	char line[LINE_MAX_LEN];
	struct request r;
	ssize_t n = recv(sock, line, sizeof line - 1, 0);
	if (n <= 0)
		return;
	line[n] = 0;
	if (!is_trusted(env))
		return reply_error(sock, "denied", 0);
	if (parse_request(line, &r))
		return reply_error(sock, "bad_request", 0);
	if (!strcmp(r.word, "PING"))
		return reply(sock, "OK version=1\n");
	if (!strcmp(r.word, "MOUNT"))
		return do_mount(sock, env, &r);
	if (!strcmp(r.word, "UNMOUNT"))
		return do_unmount(sock, env, &r);
	if (!strcmp(r.word, "LIST"))
		return do_list(sock, env);
	reply_error(sock, "bad_request", 0);
	memset(line, 0, sizeof line);
	memset(&r, 0, sizeof r);
}

/* ---- a user that stopped keeps no shares ---------------------------------------------- */

/* The mount point field of a mountinfo line, unescaped in place; NULL for a line without one. */
static char *cut_mount_point(char *text)
{
	char *p = text;
	for (int i = 0; i < 4 && p; i++) {
		p = strchr(p, ' ');
		p = p ? p + 1 : NULL;
	}
	char *end = p ? strchr(p, ' ') : NULL;
	if (!end)
		return NULL;
	*end = 0;
	unescape_mount_point(p);
	return p;
}

/* vold mounts a user's emulated storage (/mnt/user/<user>/emulated) when the user starts and unmounts it when the
 * user stops. sys.user.<id>.ce_available cannot tell: the system sets it for user 0 only, so with HSUM (user 10)
 * every share was unmounted again a moment after it was mounted (#388). */
static int is_user_running(unsigned user)
{
#ifdef __ANDROID__
	char wanted[64], text[LINE_MAX_LEN];
	int found = 0;
	snprintf(wanted, sizeof wanted, "/mnt/user/%u/emulated", user);
	FILE *f = fopen("/proc/self/mountinfo", "r");
	while (f && !found && fgets(text, sizeof text, f)) {
		const char *mount_point = cut_mount_point(text);
		found = mount_point && !strcmp(mount_point, wanted);
	}
	if (f)
		fclose(f);
	return found;
#else
	(void)user;
	return 1;
#endif
}

/* "<media>/<user>/mnt/<name>" in a mountinfo mount point field: the user, or -1. */
static long read_share_user(const char *media, const char *mount_point)
{
	size_t n = strlen(media);
	unsigned user;
	int used = 0;
	if (strncmp(mount_point, media, n) || mount_point[n] != '/')
		return -1;
	if (sscanf(mount_point + n + 1, "%u/" MNT_DIR "/%n", &user, &used) < 1 || !used)
		return -1;
	return (long)user;
}

static void sweep_stopped_users(const struct env *env)
{
	char text[LINE_MAX_LEN];
	FILE *f = fopen("/proc/self/mountinfo", "r");
	while (f && fgets(text, sizeof text, f)) {
		char *p = cut_mount_point(text);
		long user = p ? read_share_user(env->media, p) : -1;
		if (user < 0 || is_user_running((unsigned)user))
			continue;
		if (!umount2(p, MNT_DETACH))
			rmdir(p);
	}
	if (f)
		fclose(f);
}

/* ---- the socket ----------------------------------------------------------------------- */

static int listen_on(const char *path)
{
	const char *inherited = getenv(ANDROID_SOCKET_ENV);
	/* init only binds a service's socket; without listen() select() kept reporting it ready, accept() failed and
	 * the loop spun a CPU core with nothing to do. */
	if (inherited && !path)
		return listen(atoi(inherited), 8) ? -1 : atoi(inherited);
	struct sockaddr_un addr = { .sun_family = AF_UNIX };
	int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
	if (fd < 0 || !path || strlen(path) >= sizeof addr.sun_path)
		return -1;
	strcpy(addr.sun_path, path);
	unlink(path);
	if (bind(fd, (struct sockaddr *)&addr, sizeof addr) || listen(fd, 8))
		return -1;
	return fd;
}

static int wait_client(int server)
{
	fd_set set;
	struct timeval tv = { SWEEP_MS / 1000, 0 };
	FD_ZERO(&set);
	FD_SET(server, &set);
	int ready = select(server + 1, &set, NULL, NULL, &tv);
	int client = ready > 0 ? accept4(server, NULL, NULL, SOCK_CLOEXEC) : -1;
	/* A socket that keeps failing waits instead of spinning. */
	if (ready < 0 || (ready > 0 && client < 0 && errno != EINTR && errno != EAGAIN))
		sleep(1);
	return client;
}

int main(int argc, char **argv)
{
	struct env env = { .media = "/data/media" };
	const char *socket_path = NULL;
	for (int i = 1; i < argc; i++) {
		if (!strcmp(argv[i], "--socket") && i + 1 < argc)
			socket_path = argv[++i];
		else if (!strcmp(argv[i], "--media") && i + 1 < argc)
			env.media = argv[++i];
		else if (!strcmp(argv[i], "--trust-self"))
			env.trust_self = 1;
	}
	signal(SIGCHLD, SIG_IGN);
	int server = listen_on(socket_path);
	if (server < 0) {
		perror("pc-sharesd: socket");
		return 1;
	}
	for (;;) {
		int client = wait_client(server);
		sweep_stopped_users(&env);
		if (client < 0)
			continue;
		struct ucred cred;
		socklen_t len = sizeof cred;
		if (getsockopt(client, SOL_SOCKET, SO_PEERCRED, &cred, &len)) {
			close(client);
			continue;
		}
		pid_t pid = fork();
		if (pid == 0) {
			struct env mine = env;
			mine.peer_uid = cred.uid;
			close(server);
			serve_client(client, &mine);
			_exit(0);
		}
		close(client);
	}
}
