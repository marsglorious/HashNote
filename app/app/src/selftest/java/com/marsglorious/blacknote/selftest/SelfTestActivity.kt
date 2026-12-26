package com.marsglorious.blacknote.selftest

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.MotionEvent
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.marsglorious.blacknote.App
import com.marsglorious.blacknote.ui.editor.EditorScreen
import com.marsglorious.blacknote.ui.list.NoteListScreen
import com.marsglorious.blacknote.ui.list.SettingsScreen
import com.marsglorious.blacknote.ui.list.TrashScreen
import com.marsglorious.blacknote.ui.theme.BlackNoteTheme
import com.marsglorious.blacknote.ui.theme.MdColors
import com.marsglorious.blacknote.viewmodel.AppViewModel
import com.marsglorious.blacknote.viewmodel.Screen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

/**
 * "HashNote Test": one button runs the whole on-device suite against the real app code on this
 * phone's real storage, inside a throwaway sandbox. Shows progress, then a pass/fail report with
 * timings that can be copied or shared and is saved under
 * Android/data/com.marsglorious.blacknote.selftest/files/reports/.
 */
class SelfTestActivity : ComponentActivity() {
    private val holder: SelfTestHolder by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        holder.driver.attach(this)
        setContent {
            BlackNoteTheme {
                val hosted by holder.hostedVm
                val vm = hosted
                if (vm != null) HostedApp(vm) else TestScreen(holder)
            }
        }
    }

    override fun onDestroy() {
        holder.driver.detach(this)
        super.onDestroy()
    }
}

/** The real app's screens, routed exactly like MainActivity does. */
@Composable
private fun HostedApp(vm: AppViewModel) {
    val ui by vm.uiState.collectAsState()
    when (ui.screen) {
        Screen.EDITOR -> EditorScreen(state = ui, viewModel = vm, onBack = { vm.navigateBack() })
        Screen.TRASH -> TrashScreen(state = ui, viewModel = vm)
        Screen.SETTINGS -> SettingsScreen(viewModel = vm)
        Screen.LIST -> NoteListScreen(state = ui, viewModel = vm)
    }
}

@Composable
private fun TestScreen(h: SelfTestHolder) {
    val running by h.running
    val progress by h.progress
    val report by h.report
    val saved by h.savedPath
    Column(
        Modifier.fillMaxSize().background(MdColors.Background)
            .windowInsetsPadding(WindowInsets.systemBars).padding(16.dp)
    ) {
        Text("HashNote Test", color = MdColors.OnSurface, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "Runs every check on this phone with fake notes in a separate test folder and database. " +
                "It never opens your real notes. Takes a few minutes; the screen will flicker while it drives the app. " +
                "Please don't touch the screen during the run.",
            color = MdColors.OnSurfaceDim, fontSize = 13.sp,
        )
        Spacer(Modifier.height(12.dp))
        Row {
            Button(onClick = { h.run() }, enabled = !running) { Text(if (running) "Running…" else "Run tests") }
            Spacer(Modifier.width(8.dp))
            if (report != null && !running) {
                OutlinedButton(onClick = { h.copy() }) { Text("Copy") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { h.share() }) { Text("Share") }
            }
        }
        val p = progress
        if (running && p != null) {
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(progress = { if (p.total == 0) 0f else p.done.toFloat() / p.total }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            Text("${p.done}/${p.total} · ${p.step}", color = MdColors.OnSurface, fontSize = 13.sp)
        }
        saved?.let {
            Spacer(Modifier.height(8.dp))
            Text("Saved to $it", color = MdColors.OnSurfaceDim, fontSize = 11.sp)
        }
        Spacer(Modifier.height(8.dp))
        report?.let { text ->
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                SelectionContainer {
                    Text(text, color = MdColors.OnSurface, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 13.sp)
                }
            }
        }
    }
}

/** Survives rotation, so the run (and the hosted app view model) outlives activity recreation. */
class SelfTestHolder(application: Application) : AndroidViewModel(application) {
    val running = mutableStateOf(false)
    val progress = mutableStateOf<Progress?>(null)
    val report = mutableStateOf<String?>(null)
    val savedPath = mutableStateOf<String?>(null)
    val hostedVm = mutableStateOf<AppViewModel?>(null)
    val driver = ActivityUiDriver(this)
    private val main = Handler(Looper.getMainLooper())

    private val reportsDir: File get() =
        File(getApplication<Application>().getExternalFilesDir(null) ?: getApplication<Application>().filesDir, "reports")

    init {
        // Show the last saved report when the app is opened again.
        reportsDir.listFiles()?.maxByOrNull { it.lastModified() }?.let { f ->
            report.value = runCatching { f.readText() }.getOrNull(); savedPath.value = f.absolutePath
        }
    }

    fun run() {
        if (running.value) return
        running.value = true
        report.value = null; savedPath.value = null
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.Default) {
            val text = try {
                val base = app.getExternalFilesDir(null) ?: app.filesDir
                SelfTestSandbox.sweepStale(base, SelfTestGuard.allowedBases(app), SelfTestGuard.protectedPaths(app, null))
                val runner = SelfTestRunner(app, app as App, ui = driver,
                    onProgress = { p -> main.post { progress.value = p } })
                runner.run().toText()
            } catch (t: Throwable) {
                "HashNote self test crashed:\n" + android.util.Log.getStackTraceString(t)
            }
            val file = runCatching {
                reportsDir.mkdirs()
                val name = "hashnote-selftest-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
                File(reportsDir, name).apply { writeText(text) }.absolutePath
            }.getOrNull()
            withContext(Dispatchers.Main) {
                hostedVm.value = null
                report.value = text; savedPath.value = file
                running.value = false
            }
        }
    }

    fun copy() {
        val ctx = getApplication<Application>()
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("HashNote self test", report.value ?: return))
        Toast.makeText(ctx, "Report copied", Toast.LENGTH_SHORT).show()
    }

    fun share() {
        val ctx = getApplication<Application>()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "HashNote self test report")
            putExtra(Intent.EXTRA_TEXT, report.value ?: return)
        }
        ctx.startActivity(Intent.createChooser(send, "Share report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/**
 * Drives the real screens without instrumentation: touch and key events are dispatched into
 * this app's own window (allowed for an app's own views), frames are timed with Choreographer
 * and FrameMetrics, and rotation uses requestedOrientation, which recreates the activity just
 * like a real rotation does in the main app.
 */
class ActivityUiDriver(private val holder: SelfTestHolder) : UiDriver {
    @Volatile private var activity: ComponentActivity? = null
    @Volatile private var attached = CompletableDeferred<ComponentActivity>()

    fun attach(a: ComponentActivity) {
        activity = a
        if (attached.isCompleted) attached = CompletableDeferred()
        attached.complete(a)
    }

    fun detach(a: ComponentActivity) {
        if (activity === a) { activity = null; attached = CompletableDeferred() }
    }

    private suspend fun act(): ComponentActivity =
        activity ?: withTimeoutOrNull(10_000) { attached.await() } ?: error("test screen not showing")

    override suspend fun host(vm: AppViewModel?) {
        withContext(Dispatchers.Main) { holder.hostedVm.value = vm }
        awaitFrame(); awaitFrame()
    }

    private suspend fun awaitFrame(): Long = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { c -> Choreographer.getInstance().postFrameCallback { c.resume(it) } }
    }

    override suspend fun frames(n: Int): Double {
        val t = System.nanoTime()
        repeat(n) { awaitFrame() }
        return (System.nanoTime() - t) / 1e6
    }

    private fun refreshHz(a: ComponentActivity): Float =
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 30) a.display?.refreshRate
            else @Suppress("DEPRECATION") a.windowManager.defaultDisplay.refreshRate
        }.getOrNull() ?: 60f

    override suspend fun scroll(flings: Int, upward: Boolean): FrameStats {
        val a = act()
        val durations = java.util.Collections.synchronizedList(mutableListOf<Double>())
        val thread = HandlerThread("frame-metrics").apply { start() }
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            durations += metrics.getMetric(FrameMetrics.TOTAL_DURATION) / 1e6
        }
        withContext(Dispatchers.Main) { a.window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper)) }
        try {
            repeat(flings) {
                drag(a, fromY = if (upward) 0.75f else 0.3f, toY = if (upward) 0.3f else 0.75f)
                delay(450)
            }
            delay(300)
        } finally {
            withContext(Dispatchers.Main) { runCatching { a.window.removeOnFrameMetricsAvailableListener(listener) } }
            thread.quitSafely()
        }
        val xs = durations.toList().sorted()
        val hz = refreshHz(a)
        if (xs.isEmpty()) return FrameStats(0, 0.0, 0.0, 0.0, 0.0, hz)
        val budget = 1000.0 / hz
        return FrameStats(xs.size, xs[xs.size / 2], xs[(xs.size * 95 / 100).coerceAtMost(xs.size - 1)], xs.last(),
            100.0 * xs.count { it > budget * 1.05 } / xs.size, hz)
    }

    private suspend fun drag(a: ComponentActivity, fromY: Float, toY: Float) {
        val v = a.window.decorView
        val x = v.width * 0.5f
        val y0 = v.height * fromY; val y1 = v.height * toY
        val down = SystemClock.uptimeMillis()
        suspend fun send(action: Int, y: Float) = withContext(Dispatchers.Main) {
            val ev = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            ev.source = InputDevice.SOURCE_TOUCHSCREEN
            v.dispatchTouchEvent(ev); ev.recycle()
        }
        send(MotionEvent.ACTION_DOWN, y0)
        val steps = 10
        for (i in 1..steps) { delay(12); send(MotionEvent.ACTION_MOVE, y0 + (y1 - y0) * i / steps) }
        send(MotionEvent.ACTION_UP, y1)
    }

    override suspend fun tap(xFrac: Float, yFrac: Float) {
        val a = act()
        val v = a.window.decorView
        val down = SystemClock.uptimeMillis()
        val x = v.width * xFrac; val y = v.height * yFrac
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            withContext(Dispatchers.Main) {
                val ev = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                ev.source = InputDevice.SOURCE_TOUCHSCREEN
                v.dispatchTouchEvent(ev); ev.recycle()
            }
            delay(60)
        }
    }

    override suspend fun type(text: String): List<Double> {
        val a = act()
        val map = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
        val out = mutableListOf<Double>()
        for (ch in text) {
            val events = map.getEvents(charArrayOf(ch)) ?: continue
            val t = System.nanoTime()
            withContext(Dispatchers.Main) { for (e in events) a.dispatchKeyEvent(e) }
            awaitFrame(); awaitFrame()
            out += (System.nanoTime() - t) / 1e6
            delay(40)
        }
        return out
    }

    override suspend fun keyboardVisible(): Boolean = withContext(Dispatchers.Main) {
        val v = act().window.decorView
        ViewCompat.getRootWindowInsets(v)?.isVisible(WindowInsetsCompat.Type.ime()) == true
    }

    override suspend fun hideKeyboard() {
        val a = act()
        withContext(Dispatchers.Main) {
            WindowCompat.getInsetsController(a.window, a.window.decorView).hide(WindowInsetsCompat.Type.ime())
        }
        delay(400)
    }

    override suspend fun rotate(landscape: Boolean): Double {
        val old = act()
        val t = System.nanoTime()
        withContext(Dispatchers.Main) {
            old.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                                       else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        // A real rotation destroys and recreates the activity; wait for the new one to draw.
        withTimeoutOrNull(8_000) { while (activity === old || activity == null) delay(10) }
        frames(2)
        return (System.nanoTime() - t) / 1e6
    }

    override suspend fun unlockOrientation() {
        val a = activity ?: return
        withContext(Dispatchers.Main) { a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        delay(300)
    }
}
