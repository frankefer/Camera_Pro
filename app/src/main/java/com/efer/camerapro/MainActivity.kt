package com.efer.camerapro

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.Gravity
import android.view.KeyEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

class MainActivity : Activity(), TextureView.SurfaceTextureListener {

    companion object {
        const val FRAME_NS = 33_333_333L
        const val REQ_PERM = 7
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences
    private lateinit var cm: CameraManager

    // UI
    private lateinit var root: FrameLayout
    private lateinit var tv: TextureView
    private lateinit var hud: TextView
    private lateinit var recTime: TextView
    private lateinit var modeBtn: TextView
    private lateinit var recBtn: RecordButton
    private lateinit var evSlider: VSlider
    private lateinit var histView: HistView
    private lateinit var devPanel: ScrollView
    private lateinit var devList: LinearLayout

    // cámara
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var builder: CaptureRequest.Builder? = null
    private var previewSurface: Surface? = null
    private var jpegReader: ImageReader? = null
    private var opening = false
    private var busy = false

    // capacidades
    private var manual = false
    private var manualFocus = false
    private var isoMin = 100
    private var isoMax = 800
    private var expMin = 100_000L
    private var expMax = FRAME_NS
    private var minFocus = 0f
    private var compMin = 0
    private var compMax = 0
    private var compStep = 1f
    private var hasDaylight = false
    private var fps30: Range<Int>? = null
    private var sensorOrientation = 90
    private var videoSize = Size(1920, 1080)
    private var previewSize = Size(1920, 1080)
    private var jpegSize = Size(1920, 1080)

    // ajustes
    private var videoMode = true
    private var baseIso = 100
    private var baseExp = FRAME_NS
    private var userEv = 0f
    private var limiterOn = true
    private var focusD = 0f
    private var wbDay = true
    private var showHist = false
    private var logOn = true
    private var orient = 0   // 0 horizontal, 1 vertical, 2 auto (ignora bloqueo), 3 sistema
    private var lastRotation = -1
    private lateinit var col: LinearLayout
    private lateinit var orientBtn: TextView
    private val limiter = HighlightLimiter()

    /** Perfiles de reacción: attack, release, hold (análisis), tau de suavizado (s), analizar cada N cuadros, adelanto máx (EV). */
    private class Perfil(val nombre: String, val corto: String, val attack: Double, val release: Double,
                         val hold: Int, val tau: Double, val every: Int, val lead: Double)
    private val perfiles = arrayOf(
        Perfil("Normal", "NORM", 1.0, 1.0, 2, 0.0, 2, 99.0),
        Perfil("Rápida", "RÁPIDA", 3.0, 2.5, 2, 0.0, 1, 99.0),
        Perfil("Suave", "SUAVE", 1.0, 1.0, 0, 0.35, 1, 0.6),
        Perfil("Rápida suave", "R-SUAVE", 2.5, 2.0, 0, 0.12, 1, 1.2),
    )
    private var modo = 0

    // runtime
    private var lastIso = -1
    private var lastExp = -1L
    private var lastComp = Int.MIN_VALUE
    private var realIso = 0
    private var realExp = 0L
    private val tsBuf = LongArray(32)
    private val evBuf = DoubleArray(32)
    private var tsIdx = 0
    private var frameN = 0
    private var lastAnaT = 0L
    private val anaW = 320
    private val anaH = 180
    private var anaBmp: Bitmap? = null
    private val px = IntArray(320 * 180)
    private val hist = IntArray(256)

    // grabación
    private var recorder: MediaRecorder? = null
    private var recPfd: ParcelFileDescriptor? = null
    private var recUri: Uri? = null
    private var recording = false
    private var recStartT = 0L
    private var logger: DataLogger? = null

    // ---------------------------------------------------------------- ciclo de vida

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = getSharedPreferences("cp", MODE_PRIVATE)
        loadPrefs()
        cm = getSystemService(CAMERA_SERVICE) as CameraManager
        applyOrientation()
        buildUi()
        setContentView(root)
        (getSystemService(DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) {}
            override fun onDisplayRemoved(id: Int) {}
            override fun onDisplayChanged(id: Int) { onRotationMaybeChanged() }
        }, main)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        layoutControls(); root.requestLayout()
        main.post { onRotationMaybeChanged(true) }
    }

    @Suppress("DEPRECATION")
    private fun onRotationMaybeChanged(force: Boolean = false) {
        val r = windowManager.defaultDisplay.rotation
        if (force || r != lastRotation) { lastRotation = r; configureTransform() }
    }

    private val orientNames = arrayOf("HORIZ", "VERT", "AUTO", "SIST")

    private fun applyOrientation() {
        if (recording) return
        requestedOrientation = when (orient) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            2 -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            3 -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun isPortrait() = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    /** Coloca la columna de botones y la barra EV según la orientación. */
    private fun layoutControls() {
        if (!::col.isInitialized) return
        val p = isPortrait()
        col.orientation = if (p) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER
        for (i in 0 until col.childCount) {
            val v = col.getChildAt(i)
            val lp = v.layoutParams as LinearLayout.LayoutParams
            lp.setMargins(0, 0, 0, 0)
            if (v !== recBtn) { if (p) lp.setMargins(dp(10), 0, dp(10), 0) else lp.setMargins(0, dp(12), 0, dp(12)) }
            v.layoutParams = lp
        }
        col.layoutParams = if (p) FrameLayout.LayoutParams(-1, dp(100), Gravity.BOTTOM).apply { bottomMargin = dp(16) }
            else FrameLayout.LayoutParams(dp(100), -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(8) }
        evSlider.layoutParams = if (p) FrameLayout.LayoutParams(dp(56), -1, Gravity.END).apply { setMargins(0, dp(60), dp(8), dp(140)) }
            else FrameLayout.LayoutParams(dp(56), -1, Gravity.END).apply { setMargins(0, dp(30), dp(112), dp(30)) }
        devPanel.layoutParams = if (p) FrameLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.55).toInt(), Gravity.TOP)
            else FrameLayout.LayoutParams(dp(320), -1, Gravity.START)
    }

    override fun onResume() {
        super.onResume()
        hideSystemUi()
        if (hasCam()) {
            if (tv.isAvailable) openCamera()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), REQ_PERM)
        }
    }

    override fun onPause() {
        if (recording) stopRecording(false)
        closeCamera()
        savePrefs()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasCam()) { if (tv.isAvailable) openCamera() } else toast("Se necesita permiso de cámara")
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (event.repeatCount == 0) shutter()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun hasCam() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
    }

    // ---------------------------------------------------------------- preferencias

    private fun loadPrefs() {
        videoMode = prefs.getBoolean("video", true)
        showHist = prefs.getBoolean("hist", false)
        logOn = prefs.getBoolean("log", true)
        orient = prefs.getInt("orient", 0)
        modo = prefs.getInt("modo", 3).coerceIn(0, perfiles.size - 1)
        loadModo(modo)
    }

    /** Cada modo tiene su propia configuración guardada con prefijo m<n>_. */
    private fun loadModo(m: Int) {
        val k = "m${m}_"
        baseIso = prefs.getInt(k + "iso", 100)
        baseExp = prefs.getLong(k + "exp", FRAME_NS)
        userEv = prefs.getFloat(k + "ev", 0f)
        limiterOn = prefs.getBoolean(k + "lim", true)
        limiter.ceiling = prefs.getInt(k + "ceil", 235)
        limiter.speed = prefs.getFloat(k + "speed", 1f).toDouble()
        focusD = prefs.getFloat(k + "focus", 0f)
        wbDay = prefs.getBoolean(k + "wb", true)
        limiter.boostOn = prefs.getBoolean(k + "boost", false)
        limiter.adaptive = prefs.getBoolean(k + "adapt", true)
        limiter.fuerza = prefs.getFloat(k + "fuerza", 1f).toDouble()
        limiter.precise = prefs.getBoolean(k + "prec", true)
        limiter.turbo = prefs.getBoolean(k + "turbo", false)
        limiter.precHold = if (perfiles[m].every == 1) 4 else 2
        val p = perfiles[m]
        limiter.attackMult = p.attack; limiter.releaseMult = p.release
        limiter.holdTicks = p.hold; limiter.maxLead = p.lead
        limiter.reset()
    }

    private fun savePrefs() {
        val k = "m${modo}_"
        prefs.edit().putBoolean("video", videoMode).putBoolean("hist", showHist).putBoolean("log", logOn)
            .putInt("orient", orient).putInt("modo", modo)
            .putInt(k + "iso", baseIso).putLong(k + "exp", baseExp).putFloat(k + "ev", userEv)
            .putBoolean(k + "lim", limiterOn).putInt(k + "ceil", limiter.ceiling)
            .putFloat(k + "speed", limiter.speed.toFloat()).putFloat(k + "focus", focusD).putBoolean(k + "wb", wbDay).putBoolean(k + "boost", limiter.boostOn).putBoolean(k + "adapt", limiter.adaptive).putFloat(k + "fuerza", limiter.fuerza.toFloat()).putBoolean(k + "prec", limiter.precise).putBoolean(k + "turbo", limiter.turbo)
            .apply()
    }

    private fun clampToCaps() {
        baseIso = baseIso.coerceIn(isoMin, isoMax)
        baseExp = baseExp.coerceIn(expMin, expMax)
        focusD = focusD.coerceIn(0f, max(0f, minFocus))
    }

    private fun selectModo(m: Int) {
        if (m == modo) return
        savePrefs()
        modo = m
        loadModo(m)
        if (device != null) clampToCaps()
        evSlider.value = userEv; evSlider.invalidate()
        savePrefs()
        buildDevPanel()
        refreshStatic()
    }

    // ---------------------------------------------------------------- UI

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        tv = TextureView(this)
        tv.surfaceTextureListener = this
        root.addView(tv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        root.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val W = r - l; val H = b - t
            if (W > 0 && H > 0) {
                val (aw, ah) = if (H > W) Pair(9, 16) else Pair(16, 9)
                var w = W; var h = W * ah / aw
                if (h > H) { h = H; w = H * aw / ah }
                val lp = tv.layoutParams as FrameLayout.LayoutParams
                if (lp.width != w || lp.height != h) {
                    root.post { lp.width = w; lp.height = h; tv.layoutParams = lp }
                }
            }
        }

        hud = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 12f; typeface = Typeface.MONOSPACE
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
        }
        root.addView(hud, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(14), dp(10), 0, 0) })

        recTime = TextView(this).apply {
            setTextColor(Color.rgb(255, 70, 70)); textSize = 16f; typeface = Typeface.MONOSPACE
            setShadowLayer(4f, 0f, 0f, Color.BLACK); visibility = View.GONE
        }
        root.addView(recTime, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(8) })

        histView = HistView(this).apply { visibility = if (showHist) View.VISIBLE else View.GONE }
        root.addView(histView, FrameLayout.LayoutParams(dp(170), dp(70), Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(14), 0, 0, dp(14)) })

        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        orientBtn = pill(orientNames[orient]) {
            if (!recording) { orient = (orient + 1) % 4; orientBtn.text = orientNames[orient]; applyOrientation(); savePrefs() }
        }
        modeBtn = pill(if (videoMode) "VIDEO" else "FOTO") { toggleMode() }
        recBtn = RecordButton(this).apply { video = videoMode; setOnClickListener { shutter() } }
        val devBtn = pill("DEV") { devPanel.visibility = if (devPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        col.addView(modeBtn, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(22) })
        col.addView(recBtn, LinearLayout.LayoutParams(dp(76), dp(76)))
        col.addView(devBtn, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(22) })
        col.addView(orientBtn, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14) })
        root.addView(col, FrameLayout.LayoutParams(dp(100), -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(8) })

        evSlider = VSlider(this).apply {
            value = userEv
            onChange = { userEv = it; applyExposure(true) }
        }
        root.addView(evSlider, FrameLayout.LayoutParams(dp(56), -1, Gravity.END).apply { setMargins(0, dp(30), dp(112), dp(30)) })

        devList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(20)) }
        devPanel = ScrollView(this).apply { setBackgroundColor(0xE0101010.toInt()); visibility = View.GONE; addView(devList) }
        root.addView(devPanel, FrameLayout.LayoutParams(dp(320), -1, Gravity.START))
        layoutControls()
    }

    private fun pill(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text; setTextColor(Color.WHITE); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(14), dp(7), dp(14), dp(7)); setBackgroundColor(0x55000000)
        setOnClickListener { onClick() }
    }

    private fun toggleMode() {
        if (recording || busy) return
        videoMode = !videoMode
        modeBtn.text = if (videoMode) "VIDEO" else "FOTO"
        recBtn.video = videoMode
        startSession()
    }

    // ---------------------------------------------------------------- panel DEV

    private fun label(t: String, size: Float = 13f, color: Int = Color.WHITE) = TextView(this).apply {
        text = t; setTextColor(color); textSize = size
    }

    private fun slider(title: String, max: Int, progress: Int, fmt: (Int) -> String, onChange: (Int) -> Unit) {
        val l = label("$title: ${fmt(progress)}")
        val sb = SeekBar(this).apply {
            this.max = max; this.progress = progress.coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    l.text = "$title: ${fmt(p)}"; if (fromUser) onChange(p)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        devList.addView(l, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        devList.addView(sb, LinearLayout.LayoutParams(-1, dp(36)))
    }

    private fun toggle(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        val cb = CheckBox(this).apply {
            text = title; setTextColor(Color.WHITE); isChecked = checked
            setOnCheckedChangeListener { _, c -> onChange(c) }
        }
        devList.addView(cb, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }

    private fun isoToP(i: Int) = if (isoMax <= isoMin) 0 else (ln(i.toDouble() / isoMin) / ln(isoMax.toDouble() / isoMin) * 1000).roundToInt()
    private fun pToIso(p: Int) = (isoMin * (isoMax.toDouble() / isoMin).pow(p / 1000.0)).roundToInt().coerceIn(isoMin, isoMax)
    private fun expLo() = max(expMin, 125_000L)
    private fun expToP(e: Long) = if (expMax <= expLo()) 0 else (ln(e.toDouble() / expLo()) / ln(expMax.toDouble() / expLo()) * 1000).roundToInt()
    private fun pToExp(p: Int) = (expLo() * (expMax.toDouble() / expLo()).pow(p / 1000.0)).toLong().coerceIn(expMin, expMax)

    private fun fmtExp(ns: Long): String =
        if (ns <= 0) "-" else if (ns >= 500_000_000L) "%.1fs".format(ns / 1e9) else "1/${(1e9 / ns).roundToInt()}"

    private fun buildDevPanel() {
        devList.removeAllViews()
        devList.addView(label("DEV · ${Build.MODEL}", 15f, Color.rgb(255, 193, 7)))
        // selector de modos (2x2)
        for (row in 0 until 2) {
            val ll = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 2) {
                val i = row * 2 + c
                val sel = i == modo
                val b = TextView(this).apply {
                    text = perfiles[i].nombre; textSize = 13f; gravity = Gravity.CENTER
                    typeface = if (sel) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(if (sel) Color.BLACK else Color.WHITE)
                    setBackgroundColor(if (sel) Color.rgb(255, 193, 7) else 0x33FFFFFF)
                    setPadding(0, dp(9), 0, dp(9))
                    setOnClickListener { selectModo(i) }
                }
                ll.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            devList.addView(ll, LinearLayout.LayoutParams(-1, -2).apply { if (row == 0) topMargin = dp(8) })
        }
        devList.addView(label("Ajustes de este modo:", 12f, Color.LTGRAY), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        if (!manual) devList.addView(label("Este teléfono no da control manual (MANUAL_SENSOR). Se usa compensación de exposición: control limitado.", 12f, Color.rgb(255, 120, 120)))

        slider("FUERZA del limitador (anti-quemado)", 14, ((limiter.fuerza - 0.2) / 0.2).roundToInt(), { "%.1fx".format(0.2 + it * 0.2) }) {
            limiter.fuerza = 0.2 + it * 0.2; savePrefs()
        }
        toggle("Limitador inteligente (baja solo si se quema)", limiterOn) {
            limiterOn = it; if (!it) limiter.reset(); applyExposure(true)
        }
        if (manual) {
            slider("ISO base", 1000, isoToP(baseIso), { "ISO ${pToIso(it)}" }) { baseIso = pToIso(it); applyExposure(true) }
            slider("Obturador base (S)", 1000, expToP(baseExp), { fmtExp(pToExp(it)) }) { baseExp = pToExp(it); applyExposure(true) }
        }
        slider("Tope de luces", 84, limiter.ceiling - 170, { "${(it + 170) * 100 / 255}%" }) { limiter.ceiling = it + 170 }
        slider("Velocidad de reacción", 9, (limiter.speed * 5).roundToInt() - 1, { "${it + 1}" }) { limiter.speed = (it + 1) / 5.0 }
        if (manualFocus) {
            slider("Enfoque", 1000, (focusD / minFocus * 1000).roundToInt(), {
                val d = it / 1000f * minFocus
                if (it == 0) "∞ (infinito)" else "%.1f m".format(1f / d)
            }) { focusD = it / 1000f * minFocus; refreshStatic() }
        } else {
            devList.addView(label("Enfoque manual no disponible: autoenfoque.", 12f, Color.LTGRAY))
        }
        toggle("Corrección precisa (baja solo lo necesario, sin pasarse)", limiter.precise) {
            limiter.precise = it; savePrefs()
        }
        if (manual) toggle("Turbo preciso (usa la exposición real de cada cuadro)", limiter.turbo) {
            limiter.turbo = it; savePrefs()
        }
        toggle("Adaptativo: lento si es estable, brusco ante cambios bruscos", limiter.adaptive) {
            limiter.adaptive = it; savePrefs()
        }
        toggle("Subir en oscuridad (hasta ISO y S máximos)", limiter.boostOn) {
            limiter.boostOn = it; if (!it) limiter.boost = 0.0; savePrefs()
        }
        if (hasDaylight) toggle("Balance de blancos fijo: Día", wbDay) { wbDay = it; refreshStatic() }
        toggle("Histograma", showHist) { showHist = it; histView.visibility = if (it) View.VISIBLE else View.GONE }
        toggle("Guardar datos al grabar (CSV)", logOn) { logOn = it }

        val reset = Button(this).apply {
            text = "Restablecer este modo"
            setOnClickListener {
                baseIso = max(isoMin, 100).coerceAtMost(isoMax); baseExp = expMax; userEv = 0f; evSlider.set(0f)
                limiter.ceiling = 235; limiter.speed = 1.0; limiter.reset(); focusD = 0f; limiterOn = true
                refreshStatic(); buildDevPanel()
            }
        }
        devList.addView(reset, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14) })
        devList.addView(label("ISO $isoMin–$isoMax · S ${fmtExp(expMin)}–${fmtExp(expMax)} · video ${videoSize.width}x${videoSize.height}", 11f, Color.GRAY))
    }

    // ---------------------------------------------------------------- cámara

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
        previewSurface?.release(); previewSurface = null
        configureTransform()
        if (!hasCam()) return
        if (device != null) startSession() else openCamera()
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = configureTransform()

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        previewSurface?.release(); previewSurface = null
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = analyze()

    private fun openCamera() {
        if (device != null || opening) return
        val id = try {
            cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
        } catch (e: Exception) { null }
        if (id == null) { toast("No hay cámara trasera"); return }
        readCaps(cm.getCameraCharacteristics(id))
        opening = true
        try {
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    opening = false; device = d
                    buildDevPanel(); configureTransform(); startSession()
                }
                override fun onDisconnected(d: CameraDevice) { opening = false; d.close(); device = null }
                override fun onError(d: CameraDevice, error: Int) {
                    opening = false; d.close(); device = null; toast("Error de cámara ($error)")
                }
            }, main)
        } catch (e: SecurityException) { opening = false } catch (e: Exception) { opening = false; toast("No se pudo abrir: ${e.message}") }
    }

    private fun readCaps(ch: CameraCharacteristics) {
        val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        manual = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
        ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { isoMin = it.lower; isoMax = it.upper }
        ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { expMin = it.lower; expMax = min(it.upper, FRAME_NS) }
        if (expMax < expMin) expMax = expMin
        minFocus = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val af = ch.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
        manualFocus = minFocus > 0f && af.contains(CaptureRequest.CONTROL_AF_MODE_OFF)
        ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)?.let { compMin = it.lower; compMax = it.upper }
        ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.let { compStep = it.toFloat() }
        val awb = ch.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: intArrayOf()
        hasDaylight = awb.contains(CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT)
        fps30 = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.firstOrNull { it.lower == 30 && it.upper == 30 }
        sensorOrientation = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        if (map != null) {
            videoSize = pick169(map.getOutputSizes(MediaRecorder::class.java)) ?: videoSize
            val prev = map.getOutputSizes(SurfaceTexture::class.java)
            previewSize = prev?.firstOrNull { it == videoSize } ?: pick169(prev) ?: videoSize
            jpegSize = map.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height } ?: jpegSize
        }
        clampToCaps()
    }

    private fun pick169(sizes: Array<Size>?): Size? {
        if (sizes == null) return null
        sizes.firstOrNull { it.width == 1920 && it.height == 1080 }?.let { return it }
        return sizes.filter { it.width * 9 == it.height * 16 && it.width <= 1920 }.maxByOrNull { it.width }
    }

    private fun closeSessionOnly() {
        try { session?.close() } catch (_: Exception) {}
        session = null; builder = null
        jpegReader?.close(); jpegReader = null
    }

    private fun closeCamera() {
        closeSessionOnly()
        device?.close(); device = null
        busy = false
    }

    private fun ensurePreviewSurface(): Surface? {
        val st = tv.surfaceTexture ?: return null
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        return previewSurface ?: Surface(st).also { previewSurface = it }
    }

    private fun startSession() {
        if (device == null) return
        val ps = ensurePreviewSurface() ?: return
        closeSessionOnly()
        val targets = mutableListOf(ps)
        if (!videoMode) {
            val jr = ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 2)
            jr.setOnImageAvailableListener({ r -> onJpeg(r) }, main)
            jpegReader = jr
            targets.add(jr.surface)
        }
        createSession(targets, CameraDevice.TEMPLATE_PREVIEW, listOf(ps), {}, {})
    }

    @Suppress("DEPRECATION")
    private fun createSession(targets: List<Surface>, template: Int, repeating: List<Surface>, onReady: () -> Unit, onFail: () -> Unit) {
        val d = device ?: return
        try {
            d.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (device == null) { s.close(); return }
                    session = s
                    val b = d.createCaptureRequest(template)
                    repeating.forEach { b.addTarget(it) }
                    builder = b
                    lastIso = -1; lastExp = -1; lastComp = Int.MIN_VALUE
                    fillStatic(b)
                    applyExposure(true)
                    onReady()
                }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    toast("No se pudo configurar la cámara"); onFail()
                }
            }, main)
        } catch (e: Exception) {
            toast("Error de sesión: ${e.message}"); onFail()
        }
    }

    private fun fillStatic(b: CaptureRequest.Builder) {
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        b.set(CaptureRequest.CONTROL_AWB_MODE,
            if (wbDay && hasDaylight) CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT else CaptureRequest.CONTROL_AWB_MODE_AUTO)
        if (manualFocus) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusD)
        } else {
            b.set(CaptureRequest.CONTROL_AF_MODE,
                if (videoMode) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }
        if (manual) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, FRAME_NS)
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            fps30?.let { b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        }
    }

    private fun refreshStatic() {
        builder?.let { fillStatic(it); applyExposure(true) }
    }

    private fun targetEv(): Double = userEv - (if (limiterOn) limiter.applied else 0.0)

    /** EV relativo a la base -> (ISO, tiempo). Primero mueve el ISO (la S elegida se respeta), luego la S. */
    private fun computeManual(): Pair<Int, Long> {
        var iso = baseIso * 2.0.pow(targetEv())
        var t = baseExp.toDouble()
        if (iso < isoMin) { t *= iso / isoMin; iso = isoMin.toDouble() }
        if (iso > isoMax) { t *= iso / isoMax; iso = isoMax.toDouble() }
        t = t.coerceIn(expMin.toDouble(), expMax.toDouble())
        return Pair(iso.roundToInt().coerceIn(isoMin, isoMax), t.toLong())
    }

    private fun applyExposure(force: Boolean = false) {
        val b = builder ?: return
        val s = session ?: return
        if (manual) {
            val (iso, t) = computeManual()
            if (!force && iso == lastIso && abs(t - lastExp) <= lastExp / 100) return
            b.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, t)
            lastIso = iso; lastExp = t
        } else {
            val c = (targetEv() / compStep).roundToInt().coerceIn(compMin, compMax)
            if (!force && c == lastComp) return
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, c)
            lastComp = c
        }
        try { s.setRepeatingRequest(b.build(), capCb, main) } catch (_: Exception) {}
    }

    private val capCb = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) {
            res.get(CaptureResult.SENSOR_SENSITIVITY)?.let { realIso = it }
            res.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { realExp = it }
            val ts = res.get(CaptureResult.SENSOR_TIMESTAMP)
            val iso = res.get(CaptureResult.SENSOR_SENSITIVITY)
            val e = res.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            if (ts != null && iso != null && e != null && iso > 0 && e > 0) {
                tsBuf[tsIdx] = ts; evBuf[tsIdx] = log2(iso.toDouble() * e); tsIdx = (tsIdx + 1) % 32
            }
        }
    }

    // ---------------------------------------------------------------- análisis (el "cerebro")

    private fun analyze() {
        frameN++
        if (frameN % perfiles[modo].every != 0 || session == null) return
        val bmp = anaBmp ?: Bitmap.createBitmap(anaW, anaH, Bitmap.Config.ARGB_8888).also { anaBmp = it }
        try { tv.getBitmap(bmp) } catch (_: Exception) { return }
        bmp.getPixels(px, 0, anaW, 0, 0, anaW, anaH)
        Arrays.fill(hist, 0)
        for (p in px) {
            val r = (p shr 16) and 255; val g = (p shr 8) and 255; val bl = p and 255
            hist[max(r, max(g, bl))]++
        }
        val now = SystemClock.elapsedRealtime()
        val dt = if (lastAnaT == 0L) 0.066 else ((now - lastAnaT) / 1000.0).coerceIn(0.0, 0.25)
        lastAnaT = now

        limiter.measure(hist, px.size)
        // no dejar que la reducción crezca más de lo que el hardware puede bajar
        limiter.maxReduction = if (manual) {
            val floor = log2(isoMin.toDouble() * expMin / (baseIso.toDouble() * baseExp))
            (userEv - floor).coerceIn(0.0, 8.0)
        } else (userEv - compMin * compStep).toDouble().coerceIn(0.0, 8.0)
        if (limiterOn) {
            limiter.maxBoost = if (manual) {
                (log2(isoMax.toDouble() * expMax / (baseIso.toDouble() * baseExp)) - userEv).coerceIn(0.0, 10.0)
            } else (compMax * compStep - userEv).toDouble().coerceIn(0.0, 10.0)
            limiter.detect(-limiter.applied, dt)
            var frameRel = Double.NaN
            if (limiter.turbo && manual) {
                val ts = tv.surfaceTexture?.timestamp ?: 0L
                var best = -1; var bd = Long.MAX_VALUE
                for (i in 0 until 32) { val d = abs(tsBuf[i] - ts); if (tsBuf[i] != 0L && d < bd) { bd = d; best = i } }
                if (best >= 0 && bd < 3_000_000L) frameRel = evBuf[best] - log2(baseIso.toDouble() * baseExp)
            }
            limiter.step(dt, frameRel, userEv.toDouble())
            val tau = if (!limiter.adaptive) perfiles[modo].tau
                else if (limiter.brusco) min(perfiles[modo].tau, 0.06) else max(perfiles[modo].tau, 0.8)
            val net = limiter.reduction - limiter.boost
            limiter.applied = if (tau <= 0.0 || (limiter.turbo && !frameRel.isNaN() && net > limiter.applied)) net
                else limiter.applied + (net - limiter.applied) * (1 - exp(-dt / tau))
        } else limiter.applied = 0.0
        applyExposure()

        updateHud()
        if (showHist) histView.set(hist, limiter.ceiling)
        if (recording) {
            val s = (now - recStartT) / 1000
            recTime.text = "● %02d:%02d".format(s / 60, s % 60)
            logger?.let { logRow(it, now - recStartT) }
        }
    }

    private fun updateHud() {
        val sb = StringBuilder(perfiles[modo].corto).append("  ")
        if (manual) {
            val iso = if (realIso > 0) realIso else lastIso
            val e = if (realExp > 0) realExp else lastExp
            sb.append("ISO ").append(iso).append("  ").append(fmtExp(e))
        } else sb.append("AUTO  comp %+.1f".format(lastComp.coerceIn(compMin, compMax) * compStep))
        sb.append(if (!limiterOn) "  FIJO" else if (limiter.applied < -0.05) "  OSC +%.1f".format(-limiter.applied) else "  LIM -%.1f".format(max(0.0, limiter.applied)))
        sb.append("  luz ").append(limiter.h * 100 / 255).append('%')
        if (limiterOn && limiter.adaptive && limiter.brusco) sb.append("  ⚡")
        if (limiterOn && limiter.turbo) sb.append("  T")
        if (limiter.clip > HighlightLimiter.CLIP_LIMIT) sb.append("  ⚠")
        hud.text = sb.toString()
    }

    private fun logRow(lg: DataLogger, t: Long) {
        val sb = StringBuilder(256)
        sb.append(t).append(',').append(perfiles[modo].corto).append(if (limiterOn) "-lim" else "-fijo").append(',')
            .append(String.format(Locale.US, "%.2f,%.3f,%.3f,", userEv, if (limiterOn) limiter.applied else 0.0, if (limiterOn) limiter.reduction else 0.0))
            .append(lastIso).append(',').append(lastExp).append(',').append(realIso).append(',').append(realExp).append(',')
            .append(limiter.h).append(',').append(String.format(Locale.US, "%.3f,%.1f,", limiter.clip * 100, limiter.mean))
            .append(limiter.p50).append(',').append(limiter.ceiling).append(',').append(String.format(Locale.US, "%.1f,%.3f,%d", limiter.speed, limiter.boost, if (limiter.brusco) 1 else 0))
        for (i in 0 until 32) {
            var s = 0
            for (j in 0 until 8) s += hist[i * 8 + j]
            sb.append(',').append(s)
        }
        lg.log(sb.toString())
    }

    // ---------------------------------------------------------------- disparo

    private fun shutter() {
        if (videoMode) { if (recording) stopRecording(true) else startRecording() } else takePhoto()
    }

    @Suppress("DEPRECATION")
    private fun orientationHint(): Int {
        val deg = when (windowManager.defaultDisplay.rotation) {
            Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0
        }
        return (sensorOrientation - deg + 360) % 360
    }

    private fun takePhoto() {
        val d = device ?: return; val s = session ?: return; val jr = jpegReader ?: return
        try {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            b.addTarget(jr.surface)
            fillStatic(b)
            if (manual) {
                val (iso, t) = computeManual()
                b.set(CaptureRequest.SENSOR_SENSITIVITY, iso); b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, t)
            } else b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, lastComp.coerceIn(compMin, compMax))
            b.set(CaptureRequest.JPEG_ORIENTATION, orientationHint())
            b.set(CaptureRequest.JPEG_QUALITY, 95.toByte())
            s.capture(b.build(), null, main)
            tv.animate().alpha(0.3f).setDuration(60).withEndAction { tv.animate().alpha(1f).setDuration(120) }
        } catch (e: Exception) { toast("Error foto: ${e.message}") }
    }

    private fun onJpeg(r: ImageReader) {
        val img = try { r.acquireNextImage() } catch (_: Exception) { null } ?: return
        val buf = img.planes[0].buffer
        val bytes = ByteArray(buf.remaining()); buf.get(bytes); img.close()
        Thread {
            val ok = try {
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "CP_${stamp()}.jpg")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/Camera_Pro")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), cv)!!
                contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
                cv.clear(); cv.put(MediaStore.MediaColumns.IS_PENDING, 0)
                contentResolver.update(uri, cv, null, null)
                true
            } catch (_: Exception) { false }
            main.post { toast(if (ok) "Foto guardada" else "No se pudo guardar la foto") }
        }.start()
    }

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun startRecording() {
        if (device == null || busy) return
        val ps = ensurePreviewSurface() ?: return
        busy = true
        val name = "CP_${stamp()}"
        try {
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.mp4")
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/Camera_Pro")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), cv)!!
            recUri = uri
            val pfd = contentResolver.openFileDescriptor(uri, "w")!!
            recPfd = pfd
            val audio = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            @Suppress("DEPRECATION")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
            recorder = r
            if (audio) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setOutputFile(pfd.fileDescriptor)
            r.setVideoEncodingBitRate(20_000_000)
            r.setVideoFrameRate(30)
            r.setVideoSize(videoSize.width, videoSize.height)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            if (audio) {
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                r.setAudioEncodingBitRate(192_000)
                r.setAudioSamplingRate(48_000)
            }
            r.setOrientationHint(orientationHint())
            r.prepare()
            val rs = r.surface
            closeSessionOnly()
            createSession(listOf(ps, rs), CameraDevice.TEMPLATE_RECORD, listOf(ps, rs), {
                try {
                    r.start()
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
                    recording = true
                    recStartT = SystemClock.elapsedRealtime()
                    logger = if (logOn) DataLogger(this, name, headerInfo()) else null
                    recBtn.recording = true; modeBtn.alpha = 0.3f; orientBtn.alpha = 0.3f
                    recTime.text = "● 00:00"; recTime.visibility = View.VISIBLE
                } catch (e: Exception) {
                    toast("No se pudo iniciar: ${e.message}")
                    cleanupRecorder(true); startSession()
                }
                busy = false
            }, {
                cleanupRecorder(true); busy = false; startSession()
            })
        } catch (e: Exception) {
            toast("Error al grabar: ${e.message}")
            cleanupRecorder(true); busy = false
        }
    }

    private fun stopRecording(restart: Boolean) {
        if (!recording) return
        recording = false
        try { recorder?.stop() } catch (_: RuntimeException) {}
        cleanupRecorder(false)
        logger?.close(); logger = null
        recBtn.recording = false; modeBtn.alpha = 1f; orientBtn.alpha = 1f; recTime.visibility = View.GONE
        applyOrientation()
        toast("Video guardado en DCIM/Camera_Pro")
        if (restart) startSession()
    }

    private fun cleanupRecorder(delete: Boolean) {
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        try { recPfd?.close() } catch (_: Exception) {}
        recPfd = null
        recUri?.let {
            try {
                if (delete) contentResolver.delete(it, null, null)
                else {
                    val cv = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    contentResolver.update(it, cv, null, null)
                }
            } catch (_: Exception) {}
        }
        recUri = null
    }

    private fun headerInfo(): String =
        "# Camera_Pro v3 (modo ${perfiles[modo].nombre}) · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n" +
        "# manual=$manual iso=$isoMin-$isoMax exp_ns=$expMin-$expMax focus_min_diopt=$minFocus comp=$compMin..$compMax step=$compStep\n" +
        "# base_iso=$baseIso base_exp_ns=$baseExp video=${videoSize.width}x${videoSize.height} wb_dia=$wbDay focus_diopt=$focusD\n"

    // ---------------------------------------------------------------- misc

    @Suppress("DEPRECATION")
    private fun configureTransform() {
        val vw = tv.width.toFloat(); val vh = tv.height.toFloat()
        if (vw == 0f || vh == 0f) return
        val rotation = windowManager.defaultDisplay.rotation
        val matrix = Matrix()
        val viewRect = RectF(0f, 0f, vw, vh)
        val bufferRect = RectF(0f, 0f, previewSize.height.toFloat(), previewSize.width.toFloat())
        val cx = viewRect.centerX(); val cy = viewRect.centerY()
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            bufferRect.offset(cx - bufferRect.centerX(), cy - bufferRect.centerY())
            matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
            val scale = max(vh / previewSize.height, vw / previewSize.width)
            matrix.postScale(scale, scale, cx, cy)
            matrix.postRotate(90f * (rotation - 2), cx, cy)
        } else if (rotation == Surface.ROTATION_180) {
            matrix.postRotate(180f, cx, cy)
        }
        tv.setTransform(matrix)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
