@file:Suppress("DEPRECATION")

package com.example.durakoutline

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.text.InputType
import android.widget.EditText
import java.io.ByteArrayOutputStream
import android.hardware.Camera
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import org.opencv.android.OpenCVLoader
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView

/**
 * Живая камера с обводкой карт. На телефон ничего не записывается.
 * Если введён ключ Gemini, раз в 6 секунд один кадр отправляется в Google.
 */
class MainActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var surface: SurfaceView
    private lateinit var overlay: OverlayView
    private lateinit var status: TextView
    private var camera: Camera? = null
    private var ready = false
    private val detector by lazy { CardDetector() }
    private val tracker = CardTracker()
    private val objTracker = ObjectTracker()
    @Volatile private var pendingTap: FloatArray? = null
    private var frameNo = 0
    private var shownCards: List<CardBox> = emptyList()
    private var cvOk = false
    private var sens = 40
    private lateinit var cfg: Config
    private var lastAi = 0L
    private var aiBusy = false
    private var aiText = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cvOk = OpenCVLoader.initLocal()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cfg = Config(this)
        surface = SurfaceView(this)
        overlay = OverlayView(this)
        overlay.setOnTouchListener { v, ev ->
            if (ev.action == MotionEvent.ACTION_UP && v.width > 0 && v.height > 0) {
                pendingTap = floatArrayOf(ev.x / v.width, ev.y / v.height)
            }
            true
        }
        status = TextView(this).apply { setTextColor(Color.WHITE); textSize = 16f; setPadding(32, 64, 32, 0) }
        val seek = SeekBar(this).apply {
            min = 10
            max = 120
            progress = sens
            setPadding(64, 32, 64, 96)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { sens = p }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        val root = FrameLayout(this)
        root.addView(surface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.addView(seek, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        val keyField = EditText(this).apply {
            hint = "Ключ Gemini (пусто = без ИИ)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
            setBackgroundColor(0x99000000.toInt())
            setSingleLine()
            setText(cfg.apiKey)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    cfg.apiKey = s.toString().trim()
                    tracker.clearLabels()
                    aiText = ""
                }
            })
        }
        root.addView(keyField, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = 180 })
        setContentView(root)
        surface.holder.addCallback(this)
        if (!allowed()) requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
    }

    private fun allowed() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (allowed()) openCamera() else status.text = "Нет доступа к камере. Разрешите его в настройках приложения."
    }

    override fun surfaceCreated(holder: SurfaceHolder) { ready = true; openCamera() }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) { ready = false; closeCamera() }
    override fun onResume() { super.onResume(); openCamera() }
    override fun onPause() { closeCamera(); super.onPause() }

    private fun openCamera() {
        if (!ready || !allowed() || camera != null) return
        try {
            val cam = Camera.open() ?: throw RuntimeException("нет задней камеры")
            camera = cam
            val info = Camera.CameraInfo()
            Camera.getCameraInfo(0, info)
            val p = cam.parameters
            val size = p.supportedPreviewSizes.minByOrNull { Math.abs(it.width - 1280) }!!
            p.setPreviewSize(size.width, size.height)
            if (p.supportedFocusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                p.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            }
            cam.parameters = p
            cam.setDisplayOrientation(info.orientation)

            // Подгоняем окно под пропорции кадра, чтобы рамки совпадали с картинкой
            val root = surface.parent as FrameLayout
            val w = minOf(root.width, root.height * size.height / size.width)
            val lp = FrameLayout.LayoutParams(w, w * size.width / size.height, Gravity.CENTER)
            surface.layoutParams = lp
            overlay.layoutParams = FrameLayout.LayoutParams(lp)

            cam.setPreviewDisplay(surface.holder)
            cam.setPreviewCallback { data, _ ->
                val now = System.currentTimeMillis()
                // Рамки двигает сам телефон, ИИ только подписывает карты
                find(data, size.width, size.height, info.orientation)
                if (cfg.apiKey.isNotEmpty() && !aiBusy && now - lastAi >= 6000) {
                    lastAi = now
                    ask(data.clone(), size.width, size.height, info.orientation)
                }
            }
            cam.startPreview()
        } catch (e: Exception) {
            status.text = "Камера не открылась: ${e.message}"
            closeCamera()
        }
    }

    /** Каждый кадр: слежение за выбранным объектом; раз в три кадра: поиск карт. */
    private fun find(data: ByteArray, fw: Int, fh: Int, rotation: Int) {
        if (!cvOk) { status.text = "OpenCV не загрузился"; return }
        try {
            detector.prepare(data, fw, fh, rotation)
            frameNo++
            val tap = pendingTap
            var fresh: List<FloatArray> = emptyList()
            if (tap != null || frameNo % 3 == 0) {
                fresh = detector.detect(sens, 6)
                shownCards = tracker.update(fresh)
            }
            if (tap != null) {
                pendingTap = null
                objTracker.select(tap[0], tap[1], detector.frame, fresh)
            } else {
                objTracker.update(detector.frame, fresh)
            }
        } catch (e: Exception) {
            status.text = "Ошибка поиска: ${e.message}"
            return
        }
        overlay.setSelected(objTracker.polygon)
        overlay.set(shownCards, Color.GREEN, 3, false, "")
        val text = if (objTracker.active) "Слежу за объектом. Нажмите на него ещё раз, чтобы отпустить. $aiText"
        else "Карт: ${shownCards.size}. Нажмите на объект, чтобы следить. $aiText"
        if (status.text.toString() != text) status.text = text
    }

    /** Превращает кадр в повёрнутый JPEG в памяти и спрашивает Gemini. */
    private fun ask(data: ByteArray, w: Int, h: Int, rotation: Int) {
        aiBusy = true
        val key = cfg.apiKey
        Thread {
            val result = runCatching {
                val raw = ByteArrayOutputStream()
                YuvImage(data, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 80, raw)
                val bytes = raw.toByteArray()
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                val turn = Matrix().apply { postRotate(rotation.toFloat()) }
                val out = ByteArrayOutputStream()
                Bitmap.createBitmap(bmp, 0, 0, w, h, turn, true).compress(Bitmap.CompressFormat.JPEG, 80, out)
                GeminiClient.detect(key, out.toByteArray())
            }
            runOnUiThread {
                aiBusy = false
                if (key != cfg.apiKey) return@runOnUiThread
                result.onSuccess { cards ->
                    tracker.applyAi(cards)
                    aiText = "ИИ узнал: " + cards.joinToString { it.label }
                }.onFailure { aiText = "ИИ: ${it.message}" }
            }
        }.start()
    }

    private fun closeCamera() {
        objTracker.clear()
        camera?.apply { setPreviewCallback(null); stopPreview(); release() }
        camera = null
    }
}
