#!/bin/bash
# Compiles the app (core + Compose UI) on the host with the tree's Kotlin compiler and Compose plugin,
# against the prebuilt androidx jars and the framework, MediaProvider module and coroutines jars of a previous build
# (out/soong/.intermediates). A quick check before a full build; it builds no APK.
#   tools/typecheck.sh [WORK_DIR]
set -e
HERE=$(cd "$(dirname "$0")/.." && pwd)
TOP=${ANDROID_BUILD_TOP:-$(cd "$HERE/../../.." && pwd)}
WORK=${1:-$HERE/build/typecheck}
M=$TOP/prebuilts/sdk/current/androidx/m2repository/androidx
INTER=$TOP/out/soong/.intermediates
rm -rf "$WORK" && mkdir -p "$WORK/libs" "$WORK/gen"

for a in $(cd "$M" && ls -d compose/*/* lifecycle/* activity/* savedstate/* navigationevent/* core/core work/work-runtime \
           collection/collection-jvm annotation/annotation-jvm annotation/annotation-experimental); do
  v=$(ls "$M/$a" | sort -V | tail -1)
  for f in "$M/$a/$v"/*; do
    case "$f" in
      *sources*) ;;
      *.aar) unzip -p "$f" classes.jar > "$WORK/libs/$(echo "$a" | tr / _).jar" 2>/dev/null || true ;;
      *.jar) cp "$f" "$WORK/libs/" ;;
    esac
  done
done

# R with the string, plural and drawable ids the code uses.
python3 - "$HERE/res" "$WORK/gen/R.kt" <<'PY'
import sys, xml.etree.ElementTree as ET
from pathlib import Path
res = Path(sys.argv[1])
root = ET.parse(res / "values" / "strings.xml").getroot()
kinds = {
    "string": [e.get("name") for e in root if e.tag == "string"],
    "plurals": [e.get("name") for e in root if e.tag == "plurals"],
    "drawable": sorted(f.stem for f in (res / "drawable").glob("*.xml")),
}
blocks = []
for kind, names in kinds.items():
    ids = "\n".join(f"        const val {n} = {i + 1}" for i, n in enumerate(names))
    blocks.append(f"    object {kind} {{\n{ids}\n    }}")
body = "\n".join(blocks)
open(sys.argv[2], "w").write(f"package org.lineageos.pcfiles\n\nobject R {{\n{body}\n}}\n")
PY

# SFTP and FTP libraries of the network shares (external/jsch, external/apache-commons-net): compiled here with the
# same source sets as their Android.bp files, since a previous build may not have them yet.
mkdir -p "$WORK/netlibs"
JSCH=$TOP/external/jsch/src/main
{ find "$JSCH/java" -name '*.java' | grep -vE 'jsch/(JavaVersion|Slf4jLogger|Log4j2Logger|PageantConnector|JUnixSocketFactory|SSHAgentConnector)\.java|jce/(XDH|KeyPairGenEdDSA|SignatureEd25519|SignatureEd448|SignatureEdDSA)\.java|/jgss/|/bc/|module-info'
  echo "$JSCH/java10/com/jcraft/jsch/JavaVersion.java"; echo "$JSCH/java11/com/jcraft/jsch/jce/XDH.java"
  ls "$JSCH"/java15/com/jcraft/jsch/jce/*.java; } > "$WORK/jsch.txt"
mkdir -p "$WORK/gen/com/jcraft/jsch"
sed 's/\${versionWithoutMinus}/0/' "$JSCH/java-templates/com/jcraft/jsch/Version.java" > "$WORK/gen/com/jcraft/jsch/Version.java"
echo "$WORK/gen/com/jcraft/jsch/Version.java" >> "$WORK/jsch.txt"
NET=$TOP/external/apache-commons-net/src/main/java/org/apache/commons/net
{ find "$NET" -maxdepth 1 -name '*.java'; find "$NET/ftp" "$NET/io" "$NET/util" -name '*.java'; } > "$WORK/net.txt"
javac -J-Xmx700m -nowarn -d "$WORK/netlibs" @"$WORK/jsch.txt" @"$WORK/net.txt" 2>&1 | grep -v '^Note' || true
jar cf "$WORK/libs/netshares.jar" -C "$WORK/netlibs" .
CP=$(ls "$WORK"/libs/*.jar | tr '\n' ':')
# WorkManager (offline folders) returns Guava's ListenableFuture.
CP=$CP$TOP/prebuilts/tools/common/m2/repository/com/google/guava/guava/listenablefuture/1.0/listenablefuture-1.0.jar:
CP=$CP$INTER/external/kotlinx.coroutines/kotlinx_coroutines/linux_glibc_common/combined/kotlinx_coroutines.jar
CP=$CP:$INTER/frameworks/base/framework-minus-apex/android_common/combined/framework.jar
# android.system.Os (the mount watcher) is libcore's, in the ART module.
CP=$CP:$INTER/libcore/core-libart/android_common_apex31/combined/core-libart.jar
# MediaStore and PdfRenderer live in the MediaProvider module, outside framework.jar.
CP=$CP:$INTER/packages/providers/MediaProvider/apex/framework/framework-mediaprovider.impl/android_common_apex31/combined/framework-mediaprovider.jar
CP=$CP:$INTER/packages/providers/MediaProvider/pdf/framework-v/framework-pdf-v.impl/android_common_apex31/combined/framework-pdf-v.jar
# ConnectivityManager and the mDNS search (NsdManager) live in the Connectivity module.
CP=$CP:$INTER/packages/modules/Connectivity/framework/framework-connectivity.impl/android_common_apex31/combined/framework-connectivity.jar
CP=$CP:$INTER/packages/modules/Connectivity/framework-t/framework-connectivity-t.impl/android_common_apex31/combined/framework-connectivity-t.jar
JAVA_OPTS="-Xmx1536m" nice -n 19 "$TOP/external/kotlinc/bin/kotlinc" -no-reflect -jvm-target 21 \
  -Xplugin="$TOP/external/kotlinc/lib/compose-compiler-plugin.jar" \
  -cp "$CP" -d "$WORK/out" "$HERE/core/src" "$HERE/src" "$WORK/gen/R.kt"
echo "typecheck: ok"
