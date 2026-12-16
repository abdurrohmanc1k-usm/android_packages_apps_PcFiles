package org.lineageos.pcfiles.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.lineageos.pcfiles.core.FileEntry
import org.lineageos.pcfiles.core.FileKind
import org.lineageos.pcfiles.core.Place
import org.lineageos.pcfiles.core.PlaceKind
import org.lineageos.pcfiles.services

private val KIND_ICONS: Map<FileKind, ImageVector> = mapOf(
    FileKind.FOLDER to Icons.Filled.Folder,
    FileKind.IMAGE to Icons.Filled.Image,
    FileKind.VIDEO to Icons.Filled.Movie,
    FileKind.AUDIO to Icons.Filled.AudioFile,
    FileKind.PDF to Icons.Filled.PictureAsPdf,
    FileKind.DOCUMENT to Icons.Filled.Description,
    FileKind.SPREADSHEET to Icons.Filled.TableChart,
    FileKind.PRESENTATION to Icons.Filled.Slideshow,
    FileKind.TEXT to Icons.AutoMirrored.Filled.Article,
    FileKind.CODE to Icons.Filled.Code,
    FileKind.ARCHIVE to Icons.Filled.FolderZip,
    FileKind.APK to Icons.Filled.Android,
    FileKind.OTHER to Icons.AutoMirrored.Filled.InsertDriveFile,
)

/** A kind's hue on a light surface and its lighter tone on a dark one. */
private class KindHue(val light: Color, val dark: Color)

/** Fixed hues per kind, so types are told apart at a glance; folders use the theme's primary color. */
private val KIND_COLORS: Map<FileKind, KindHue> = mapOf(
    FileKind.IMAGE to KindHue(Color(0xFF2E7D32), Color(0xFF81C784)),
    FileKind.VIDEO to KindHue(Color(0xFFC62828), Color(0xFFEF9A9A)),
    FileKind.AUDIO to KindHue(Color(0xFF6A1B9A), Color(0xFFCE93D8)),
    FileKind.PDF to KindHue(Color(0xFFD32F2F), Color(0xFFE57373)),
    FileKind.DOCUMENT to KindHue(Color(0xFF1565C0), Color(0xFF90CAF9)),
    FileKind.SPREADSHEET to KindHue(Color(0xFF2E7D32), Color(0xFF81C784)),
    FileKind.PRESENTATION to KindHue(Color(0xFFEF6C00), Color(0xFFFFB74D)),
    FileKind.ARCHIVE to KindHue(Color(0xFF6D4C41), Color(0xFFBCAAA4)),
    FileKind.APK to KindHue(Color(0xFF558B2F), Color(0xFFAED581)),
)

private val HUE_TONES: Map<Boolean, (KindHue) -> Color> = mapOf(false to { it.light }, true to { it.dark })

val PLACE_ICONS: Map<PlaceKind, ImageVector> = mapOf(
    PlaceKind.RECENT to Icons.Filled.History,
    PlaceKind.HOME to Icons.Filled.Home,
    PlaceKind.DESKTOP to Icons.Filled.DesktopWindows,
    PlaceKind.DOCUMENTS to Icons.Filled.Description,
    PlaceKind.DOWNLOADS to Icons.Filled.Download,
    PlaceKind.PICTURES to Icons.Filled.Photo,
    PlaceKind.MUSIC to Icons.Filled.MusicNote,
    PlaceKind.VIDEOS to Icons.Filled.Videocam,
    PlaceKind.TRASH to Icons.Filled.Delete,
    PlaceKind.SHARE to Icons.Filled.Dns,
    PlaceKind.BOOKMARK to Icons.Filled.Bookmark,
    PlaceKind.OFFLINE to Icons.Filled.CloudDone,
)

val DEVICE_ICON: ImageVector = Icons.Filled.Computer

/** A phone or camera on USB (MTP). */
val MTP_DEVICE_ICON: ImageVector = Icons.Filled.PhoneAndroid

/** Volumes: USB drives, SD cards and the rest. */
private val VOLUME_ICONS: List<Pair<(Place) -> Boolean, ImageVector>> = listOf(
    { place: Place -> !place.isEjectable } to Icons.Filled.Storage,
    { place: Place -> "sd" in place.label.orEmpty().lowercase().split(' ', '-', '_') } to Icons.Filled.SdCard,
    { _: Place -> true } to Icons.Filled.Usb,
)

fun volumeIcon(place: Place): ImageVector = VOLUME_ICONS.first { (applies, _) -> applies(place) }.second

/** A cloud account (Nextcloud, Google Drive) has a cloud; the other shares keep the server icon. */
fun placeIcon(place: Place): ImageVector =
    Icons.Filled.Cloud.takeIf { place.share?.protocol?.isCloud == true } ?: PLACE_ICONS[place.kind] ?: volumeIcon(place)

@Composable
private fun kindTint(entry: FileEntry): Color =
    KIND_COLORS[entry.kind]?.let(HUE_TONES.getValue(isSystemInDarkTheme())) ?: MaterialTheme.colorScheme.primary.takeIf { entry.isDirectory }
        ?: MaterialTheme.colorScheme.onSurfaceVariant

/** The kind's icon: folders are a bare glyph, files sit on a rounded tile tinted with the kind's hue. */
@Composable
fun FileIcon(entry: FileEntry, size: Dp, modifier: Modifier = Modifier) {
    val tint = kindTint(entry)
    if (entry.isDirectory) return Icon(KIND_ICONS.getValue(entry.kind), contentDescription = null, tint = tint, modifier = modifier.size(size))
    Box(
        modifier.size(size).clip(RoundedCornerShape(size * 0.24f)).background(tint.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(KIND_ICONS.getValue(entry.kind), contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.62f))
    }
}

/** The preview when the kind has one and it loads, else the kind's icon. */
@Composable
fun FileThumbnail(entry: FileEntry, size: Dp, showPreview: Boolean, modifier: Modifier = Modifier) {
    val thumbnails = LocalContext.current.services.thumbnails
    val px = with(LocalDensity.current) { size.roundToPx() }
    val wantsPreview = showPreview && entry.kind.hasThumbnail
    val bitmap: ImageBitmap? by produceState(
        thumbnails.cached(entry, px)?.asImageBitmap().takeIf { wantsPreview }, entry.path, entry.modified, px, wantsPreview,
    ) {
        if (value == null && wantsPreview) value = thumbnails.load(entry, px)?.asImageBitmap()
    }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image == null) {
            FileIcon(entry, size)
            return@Box
        }
        Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.size(size).clip(RoundedCornerShape(size * 0.2f)))
    }
}
