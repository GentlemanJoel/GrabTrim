package com.gentlemanjoel.xapp

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import java.io.File

class MainActivity : ComponentActivity() {
    private var startScreen by mutableStateOf("home")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startScreen = intent.getStringExtra("screen") ?: "home"
        setContent { GrabTheme { Root(startScreen) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startScreen = intent.getStringExtra("screen") ?: "home"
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

@Composable
fun Root(initial: String) {
    var screen by remember(initial) { mutableStateOf(initial) }
    BackHandler(enabled = screen != "home") { screen = "home" }
    Box(Modifier.fillMaxSize().background(Slate.Bg)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TitleBar(
                when (screen) { "queue" -> "GrabTrim  Queue"; "settings" -> "GrabTrim  Settings"; else -> "GrabTrim" }
            )
            when (screen) {
                "queue" -> QueueScreen { screen = "home" }
                "settings" -> SettingsScreen()
                else -> HomeScreen(onQueue = { screen = "queue" }, onSettings = { screen = "settings" })
            }
        }
    }
}

private fun clipFiles(ctx: Context): List<File> =
    File(ctx.filesDir, "clips").listFiles()?.filter { it.extension == "mp4" }?.sortedByDescending { it.lastModified() }?.take(20)
        ?: emptyList()

@Composable
fun HomeScreen(onQueue: () -> Unit, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    var running by remember { mutableStateOf(CaptureService.running) }
    var queueN by remember { mutableIntStateOf(Queue.load(ctx).size) }
    var clips by remember { mutableStateOf(clipFiles(ctx)) }
    var status by remember { mutableStateOf(CaptureService.statusLine) }
    LaunchedEffect(Unit) {
        while (true) {
            running = CaptureService.running
            status = CaptureService.statusLine
            queueN = Queue.load(ctx).size
            clips = clipFiles(ctx)
            delay(700)
        }
    }

    val consent = { ctx.startActivity(Intent(ctx, CaptureConsentActivity::class.java)) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { consent() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            Thread {
                val out = File(File(ctx.filesDir, "clips"), "import_${System.currentTimeMillis()}.mp4")
                out.parentFile?.mkdirs()
                try {
                    ctx.contentResolver.openInputStream(uri)?.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                    (ctx as Activity).runOnUiThread {
                        ctx.startActivity(Intent(ctx, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_PATH, out.absolutePath))
                    }
                } catch (e: Exception) {
                    (ctx as Activity).runOnUiThread { Toast.makeText(ctx, "Import failed", Toast.LENGTH_SHORT).show() }
                }
            }.start()
        }
    }

    fun start() {
        if (!Settings.canDrawOverlays(ctx)) {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            return
        }
        val need = mutableListOf<String>()
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.RECORD_AUDIO
        if (ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty()) permLauncher.launch(need.toTypedArray()) else consent()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        BigButton(
            if (running) "Stop GrabTrim" else "Start GrabTrim",
            Modifier.fillMaxWidth(), primary = true
        ) {
            if (running) ctx.startService(Intent(ctx, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
            else start()
        }
        Text(
            if (running) "Buffering. Open YouTube or any app, play a video, press GRAB."
            else "Starts the floating GRAB button and the 60 second buffer.",
            color = Slate.Muted, fontSize = 13.sp
        )
        if (running && status.isNotEmpty()) {
            Text(status, color = Slate.Muted, fontSize = 11.sp)
        }
        if (!running) {
            Text(
                "Tip: on the share prompt, pick A single app (like YouTube). The GRAB button then stays out of your clips.",
                color = Slate.Muted, fontSize = 12.sp
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Import video", Modifier.weight(1f)) {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
            }
            BigButton("Queue ($queueN)", Modifier.weight(1f), onClick = onQueue)
        }
        BigButton("Settings", Modifier.fillMaxWidth(), onClick = onSettings)

        Text("Recent grabs", color = Slate.Text, fontSize = 16.sp, modifier = Modifier.padding(top = 8.dp))
        if (clips.isEmpty()) Text("Nothing yet.", color = Slate.Muted)
        clips.forEach { f ->
            Row(
                Modifier.fillMaxWidth().background(Slate.Panel, RoundedCornerShape(12.dp))
                    .clickable { ctx.startActivity(Intent(ctx, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_PATH, f.absolutePath)) }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(f.name, color = Slate.Text, modifier = Modifier.weight(1f), fontSize = 14.sp)
                Text(String.format("%.1f MB", f.length() / 1048576.0), color = Slate.Muted, fontSize = 12.sp)
            }
        }
    }
}

@Composable
fun QueueScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var items by remember { mutableStateOf(Queue.load(ctx)) }
    var busy by remember { mutableStateOf<String?>(null) }
    var lastUri by remember { mutableStateOf<Uri?>(null) }
    var lastMime by remember { mutableStateOf("video/mp4") }
    fun update(n: List<QItem>) { items = n; Queue.save(ctx, n) }

    fun export(audio: Boolean) {
        if (items.isEmpty()) return
        busy = if (audio) "Exporting supercut audio" else "Exporting supercut"
        val ts = System.currentTimeMillis()
        val ext = if (audio) "m4a" else "mp4"
        val out = File(ctx.cacheDir, "exp/super_$ts.$ext")
        Exporters.exportClips(ctx, items, audio, out) { ok, err ->
            if (ok) {
                Thread {
                    val mime = if (audio) "audio/mp4" else "video/mp4"
                    val uri = try { Exporters.saveToMediaStore(ctx, out, "GrabTrim_super_$ts.$ext", mime, audio) } catch (e: Exception) { null }
                    lastUri = uri; lastMime = mime; busy = null
                }.start()
            } else { busy = null; Toast.makeText(ctx, "Export failed: $err", Toast.LENGTH_LONG).show() }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (items.isEmpty()) Text("Queue is empty. Press Hold in the editor to add clips.", color = Slate.Muted)
        items.forEachIndexed { i, q ->
            Row(
                Modifier.fillMaxWidth().background(Slate.Panel, RoundedCornerShape(12.dp)).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${i + 1}", color = Slate.Accent, fontSize = 18.sp, modifier = Modifier.padding(end = 12.dp))
                Text(String.format("%.1f s", q.durationMs / 1000.0), color = Slate.Text, modifier = Modifier.weight(1f))
                SmallBtn("Up") { if (i > 0) update(items.toMutableList().also { l -> l.add(i - 1, l.removeAt(i)) }) }
                SmallBtn("Down") { if (i < items.size - 1) update(items.toMutableList().also { l -> l.add(i + 1, l.removeAt(i)) }) }
                SmallBtn("Remove") { update(items.toMutableList().also { l -> l.removeAt(i) }) }
            }
        }
        busy?.let { Text(it, color = Slate.Accent) }
        BigButton("Export supercut MP4", Modifier.fillMaxWidth(), enabled = busy == null && items.isNotEmpty(), primary = true) { export(false) }
        BigButton("Export supercut audio M4A", Modifier.fillMaxWidth(), enabled = busy == null && items.isNotEmpty()) { export(true) }
        BigButton("Share last export", Modifier.fillMaxWidth(), enabled = lastUri != null) { lastUri?.let { shareUri(ctx, it, lastMime) } }
        BigButton("Clear queue", Modifier.fillMaxWidth(), enabled = items.isNotEmpty()) { update(emptyList()) }
        BigButton("Back", Modifier.fillMaxWidth(), onClick = onBack)
    }
}

@Composable
fun SmallBtn(label: String, onClick: () -> Unit) {
    Text(
        label, color = Slate.Text, fontSize = 13.sp,
        modifier = Modifier.padding(start = 6.dp).background(Slate.Bg2, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 10.dp)
    )
}

@Composable
fun CycleRow(label: String, options: List<Int>, current: Int, show: (Int) -> String, onSet: (Int) -> Unit) {
    var cur by remember { mutableIntStateOf(current) }
    Row(
        Modifier.fillMaxWidth().background(Slate.Panel, RoundedCornerShape(12.dp))
            .clickable {
                val n = options[(options.indexOf(cur) + 1).mod(options.size)]
                cur = n; onSet(n)
            }.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Slate.Text, modifier = Modifier.weight(1f))
        Text(show(cur), color = Slate.Accent, fontSize = 16.sp)
    }
}

@Composable
fun ToggleRow(label: String, current: Boolean, onSet: (Boolean) -> Unit) {
    var cur by remember { mutableStateOf(current) }
    Row(
        Modifier.fillMaxWidth().background(Slate.Panel, RoundedCornerShape(12.dp)).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Slate.Text, modifier = Modifier.weight(1f))
        Switch(checked = cur, onCheckedChange = { cur = it; onSet(it) })
    }
}

@Composable
fun SettingsScreen() {
    val ctx = LocalContext.current
    val secs = listOf(5, 15, 30, 60)
    val d = Prefs.dirSeconds(ctx)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Tap a row to change it.", color = Slate.Muted, fontSize = 13.sp)
        Text("Time buttons, left to right above GRAB", color = Slate.Text, fontSize = 15.sp)
        listOf("1st", "2nd", "3rd", "4th").forEachIndexed { i, name ->
            CycleRow("$name button grabs", secs, d[i], { "$it s" }) { Prefs.setDirSeconds(ctx, i, it) }
        }
        Text("Editor", color = Slate.Text, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
        CycleRow("Handle preview loop", listOf(250, 500, 1000, 2000, 3000), Prefs.loopMs(ctx), { fmtLoop(it.toLong()) }) { Prefs.setLoopMs(ctx, it) }
        ToggleRow("Play as soon as the editor opens", Prefs.editorAutoPlay(ctx)) { Prefs.setEditorAutoPlay(ctx, it) }
        Text("Overlay", color = Slate.Text, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
        CycleRow("Border", listOf(0, 1, 2), Prefs.border(ctx), { listOf("Off", "Thin", "Thick")[it] }) { Prefs.setBorder(ctx, it) }
        CycleRow("Buffer arc on the dot", listOf(2, 3, 4, 5), Prefs.arcDp(ctx), { "$it dp" }) { Prefs.setArcDp(ctx, it) }
        CycleRow("Shrink to dot after", listOf(0, 3, 5, 10), Prefs.autoShrinkSec(ctx), { if (it == 0) "Off" else "$it s" }) { Prefs.setAutoShrinkSec(ctx, it) }
        Text("Border and arc changes show the next time the overlay opens.", color = Slate.Muted, fontSize = 12.sp)
        Text("Export", color = Slate.Text, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
        CycleRow("GIF width", listOf(320, 480, 640), Prefs.gifWidth(ctx), { "$it px" }) { Prefs.setGifWidth(ctx, it) }
        CycleRow("GIF frame rate", listOf(10, 15, 20), Prefs.gifFps(ctx), { "$it fps" }) { Prefs.setGifFps(ctx, it) }
        ToggleRow("Haptic buzz", Prefs.haptic(ctx)) { Prefs.setHaptic(ctx, it) }
        ToggleRow("Auto-resume video after Hold", Prefs.autoResume(ctx)) { Prefs.setAutoResume(ctx, it) }
        BigButton("Share debug log", Modifier.fillMaxWidth()) { shareLog(ctx) }
        Text("Send this log to Claude if grabbing does not work.", color = Slate.Muted, fontSize = 12.sp)
    }
}

fun shareLog(ctx: Context) {
    try {
        val f = DLog.file(ctx)
        if (!f.exists()) f.writeText("No log entries yet\n")
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        shareUri(ctx, uri, "text/plain")
    } catch (e: Exception) {
        Toast.makeText(ctx, "Could not share the log", Toast.LENGTH_SHORT).show()
    }
}
