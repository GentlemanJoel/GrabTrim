package com.gentlemanjoel.xapp

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

object Exporters {
    /** Copies [src] into the shared gallery/music folder and returns its content URI. */
    fun saveToMediaStore(ctx: Context, src: File, name: String, mime: String, audio: Boolean): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                (if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_DCIM) + "/GrabTrim"
            )
        }
        val coll = when {
            audio -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            mime == "image/gif" -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val uri = ctx.contentResolver.insert(coll, values) ?: return null
        ctx.contentResolver.openOutputStream(uri)?.use { o -> src.inputStream().use { it.copyTo(o) } }
        return uri
    }

    /** MP4 (or audio-only M4A) of one or more trimmed clips. Must be called on the main thread. */
    fun exportClips(
        ctx: Context, items: List<QItem>, audioOnly: Boolean, out: File,
        onDone: (Boolean, String?) -> Unit
    ) {
        val edited = items.map { qi ->
            val clip = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(qi.startMs).setEndPositionMs(qi.endMs).build()
            val mi = MediaItem.Builder().setUri(Uri.fromFile(File(qi.path))).setClippingConfiguration(clip).build()
            EditedMediaItem.Builder(mi).setRemoveVideo(audioOnly).build()
        }
        val seq = EditedMediaItemSequence.Builder().apply { edited.forEach { addItem(it) } }.build()
        val comp = Composition.Builder(seq).build()
        out.parentFile?.mkdirs()
        if (out.exists()) out.delete()
        val t = Transformer.Builder(ctx)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) { onDone(true, null) }
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    onDone(false, exportException.message)
                }
            })
            .build()
        t.start(comp, out.absolutePath)
    }

    /** Animated GIF of one trimmed clip. Call from a background thread. */
    fun exportGif(
        ctx: Context, item: QItem, out: File, onProgress: (Int) -> Unit
    ): Boolean {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(item.path)
            var vw = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return false
            var vh = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return false
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = vw; vw = vh; vh = t }
            val gw = Prefs.gifWidth(ctx)
            val gh = (gw.toLong() * vh / vw).toInt().coerceAtLeast(2).let { it - it % 2 }
            val fps = Prefs.gifFps(ctx)
            val stepMs = 1000f / fps
            val total = ((item.endMs - item.startMs) / stepMs).toInt().coerceAtLeast(1)
            out.parentFile?.mkdirs()
            BufferedOutputStream(FileOutputStream(out)).use { os ->
                val enc = GifEncoder(os, gw, gh, fps)
                for (i in 0 until total) {
                    val tMs = item.startMs + (i * stepMs).toLong()
                    val bmp = r.getScaledFrameAtTime(
                        tMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST, gw, gh
                    ) ?: continue
                    val scaled = if (bmp.width == gw && bmp.height == gh) bmp
                    else android.graphics.Bitmap.createScaledBitmap(bmp, gw, gh, true)
                    enc.addFrame(scaled)
                    onProgress((i + 1) * 100 / total)
                }
                enc.finish()
            }
            return true
        } catch (e: Exception) {
            return false
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }
}
