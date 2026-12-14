package com.gentlemanjoel.xapp

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import java.io.File

class EditorActivity : ComponentActivity() {
    companion object { const val EXTRA_PATH = "path" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_PATH)
        if (path == null) { finish(); return }
        setContent { GrabTheme { EditorScreen(path) { finish() } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    override fun onResume() {
        super.onResume()
        AppState.onResume()
    }

    override fun onPause() {
        AppState.onPause()
        super.onPause()
    }
}

private fun buzz(ctx: Context) {
    if (!Prefs.haptic(ctx)) return
    ctx.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
}

/** Short label for the preview loop length: 0.5s, 1s, 2s. */
fun fmtLoop(ms: Long): String {
    val s = ms / 1000.0
    return if (s < 1.0) String.format("%.2f", s).trimEnd('0').trimEnd('.') + "s"
    else String.format("%.0f", s) + "s"
}

private fun fmt(ms: Long): String {
    val s = ms / 1000.0
    return String.format("%d:%04.1f", (s / 60).toInt(), s % 60)
}

fun shareUri(ctx: Context, uri: Uri, mime: String) {
    val i = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
fun BigButton(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    height: Int = 56,
    fontSize: Int = 15,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(height.dp),
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) Slate.Accent else Slate.Panel,
            contentColor = Slate.Text,
            disabledContainerColor = Slate.Bg2,
            disabledContentColor = Slate.Muted
        )
    ) { Text(label, fontSize = fontSize.sp, maxLines = 1) }
}

@Composable
fun TitleBar(title: String) {
    Row(
        Modifier.fillMaxWidth().background(Slate.Bg2).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = Slate.Text, fontSize = 18.sp, modifier = Modifier.weight(1f))
        Text("v" + BuildConfig.VERSION_NAME, color = Slate.Muted, fontSize = 11.sp)
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(path: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val durMs = remember(path) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(path)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1000L
        } catch (e: Exception) { 1000L } finally { r.release() }
    }
    val player = remember(path) {
        ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))))
            prepare()
            playWhenReady = Prefs.editorAutoPlay(ctx)
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }

    var range by remember { mutableStateOf(0f..durMs.toFloat()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var lastUri by remember { mutableStateOf<Uri?>(null) }
    var lastMime by remember { mutableStateOf("video/mp4") }
    // 0 = whole trim, 1 = loop the start handle, 2 = loop the end handle
    var loopMode by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(Prefs.editorAutoPlay(ctx)) }
    val loopMs = remember { Prefs.loopMs(ctx).toLong() }

    fun loopStart(): Long = when (loopMode) {
        1 -> range.start.toLong()
        2 -> (range.endInclusive.toLong() - loopMs).coerceAtLeast(range.start.toLong())
        else -> range.start.toLong()
    }

    fun loopEnd(): Long = when (loopMode) {
        1 -> (range.start.toLong() + loopMs).coerceAtMost(range.endInclusive.toLong())
        else -> range.endInclusive.toLong()
    }

    LaunchedEffect(player) {
        while (true) {
            playing = player.isPlaying
            if (player.isPlaying) {
                val pos = player.currentPosition
                if (pos >= loopEnd() || pos < loopStart() - 250) player.seekTo(loopStart())
            }
            delay(40)
        }
    }

    LaunchedEffect(loopMode) {
        if (loopMode != 0) {
            player.seekTo(loopStart())
            player.play()
        }
    }

    fun item() = QItem(path, range.start.toLong(), range.endInclusive.toLong())
    val ts = System.currentTimeMillis()

    fun finishExport(f: File, name: String, mime: String, audio: Boolean) {
        Thread {
            val uri = try { Exporters.saveToMediaStore(ctx, f, name, mime, audio) } catch (e: Exception) { null }
            lastUri = uri; lastMime = mime; busy = null
            if (uri == null) android.os.Handler(android.os.Looper.getMainLooper()).post {
                Toast.makeText(ctx, "Could not save", Toast.LENGTH_LONG).show()
            } else buzz(ctx)
        }.start()
    }

  Box(Modifier.fillMaxSize().background(Slate.Bg)) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        TitleBar("GrabTrim")
        Box(Modifier.weight(1f).fillMaxWidth().background(Slate.Bg2)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { c -> PlayerView(c).apply { this.player = player; useController = false } }
            )
        }
        Column(Modifier.padding(horizontal = 14.dp, vertical = 2.dp)) {
            RangeSlider(
                value = range,
                onValueChange = { r ->
                    val gap = 300f
                    val moved = if (r.start != range.start) r.start else r.endInclusive
                    if (r.endInclusive - r.start >= gap) {
                        range = r
                        player.seekTo(moved.toLong())
                    }
                },
                valueRange = 0f..durMs.toFloat(),
                startThumb = { Box(Modifier.width(16.dp).height(34.dp).background(Slate.Accent, RoundedCornerShape(6.dp))) },
                endThumb = { Box(Modifier.width(16.dp).height(34.dp).background(Slate.Accent, RoundedCornerShape(6.dp))) }
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(fmt(range.start.toLong()), color = Slate.Muted, fontSize = 12.sp)
                Text("Length " + fmt((range.endInclusive - range.start).toLong()), color = Slate.Text, fontSize = 13.sp)
                Text(fmt(range.endInclusive.toLong()), color = Slate.Muted, fontSize = 12.sp)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BigButton(
                "Start " + fmtLoop(loopMs), Modifier.weight(1f),
                primary = loopMode == 1, height = 44, fontSize = 13
            ) { loopMode = if (loopMode == 1) 0 else 1 }
            BigButton(
                if (playing) "Pause" else "Play", Modifier.weight(1f), height = 44, fontSize = 13
            ) {
                if (player.isPlaying) player.pause() else {
                    if (player.currentPosition >= loopEnd()) player.seekTo(loopStart())
                    player.play()
                }
            }
            BigButton(
                "End " + fmtLoop(loopMs), Modifier.weight(1f),
                primary = loopMode == 2, height = 44, fontSize = 13
            ) { loopMode = if (loopMode == 2) 0 else 2 }
        }
        busy?.let { Text(it, color = Slate.Accent, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 14.dp)) }
        Column(
            Modifier.padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton("Hold", Modifier.weight(1f), primary = true, height = 48) {
                    Queue.add(ctx, item())
                    buzz(ctx)
                    player.pause()
                    if (Prefs.autoResume(ctx)) {
                        val am = ctx.getSystemService(AudioManager::class.java)
                        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
                        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
                    }
                    onClose()
                }
                BigButton("Queue (${Queue.load(ctx).size})", Modifier.weight(1f), height = 48) {
                    ctx.startActivity(Intent(ctx, MainActivity::class.java).putExtra("screen", "queue"))
                    onClose()
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton("Save MP4", Modifier.weight(1f), enabled = busy == null, height = 48) {
                    busy = "Exporting MP4"
                    player.pause()
                    val out = File(ctx.cacheDir, "exp/trim_$ts.mp4")
                    Exporters.exportClips(ctx, listOf(item()), false, out) { ok, err ->
                        if (ok) finishExport(out, "GrabTrim_$ts.mp4", "video/mp4", false)
                        else { busy = null; Toast.makeText(ctx, "Export failed: $err", Toast.LENGTH_LONG).show() }
                    }
                }
                BigButton("Save GIF", Modifier.weight(1f), enabled = busy == null, height = 48) {
                    busy = "Making GIF"
                    player.pause()
                    val it = item()
                    val out = File(ctx.cacheDir, "exp/trim_$ts.gif")
                    Thread {
                        val ok = Exporters.exportGif(ctx, it, out) { p -> busy = "Making GIF $p%" }
                        if (ok) finishExport(out, "GrabTrim_$ts.gif", "image/gif", false)
                        else busy = null
                    }.start()
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton("Audio M4A", Modifier.weight(1f), enabled = busy == null, height = 48) {
                    busy = "Exporting audio"
                    player.pause()
                    val out = File(ctx.cacheDir, "exp/trim_$ts.m4a")
                    Exporters.exportClips(ctx, listOf(item()), true, out) { ok, err ->
                        if (ok) finishExport(out, "GrabTrim_$ts.m4a", "audio/mp4", true)
                        else { busy = null; Toast.makeText(ctx, "Export failed: $err", Toast.LENGTH_LONG).show() }
                    }
                }
                BigButton("Share last", Modifier.weight(1f), enabled = lastUri != null, height = 48) {
                    lastUri?.let { shareUri(ctx, it, lastMime) }
                }
            }
        }
    }
  }
}
