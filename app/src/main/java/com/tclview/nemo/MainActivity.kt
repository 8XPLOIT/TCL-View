package com.tclview.nemo

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.hypot

class MainActivity : AppCompatActivity(), SurfaceHolder.Callback {

    companion object {
        private const val REQ_WRITE_STORAGE = 1001
        private const val REQ_RECORD_AUDIO = 1002
        private const val PS3_TIMER_PACKAGE = "com.ps3timertv.nemo"
    }

    private lateinit var etIpAddress: EditText
    private lateinit var etPort: EditText
    private lateinit var btnScan: TextView
    private lateinit var btnConnect: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvConnectionBadge: TextView
    private lateinit var tvLiveDot: TextView
    private lateinit var tvTelemetry: TextView
    private lateinit var frameScreenContainer: FrameLayout
    private lateinit var surfaceTvView: SurfaceView
    private lateinit var layoutEmptyPreview: LinearLayout
    private lateinit var layoutKeyboardPanel: LinearLayout
    private lateinit var etRemoteText: EditText

    private lateinit var adbClient: AdbTcpClient
    private var decoder: H264StreamDecoder? = null
    private var surfaceReady = false
    private var pendingSaveBitmap: Bitmap? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var voiceDialog: Dialog? = null
    private var voiceForceTypeMode = false

    private val speechFallbackLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                val spoken = matches?.firstOrNull()?.trim().orEmpty()
                if (spoken.isNotEmpty()) {
                    applyVoiceToTv(spoken, voiceForceTypeMode)
                }
            }
        }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var streamJob: Job? = null

    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownTime = 0L

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        adbClient = AdbTcpClient(this)

        etIpAddress = findViewById(R.id.etIpAddress)
        etPort = findViewById(R.id.etPort)
        btnScan = findViewById(R.id.btnScan)
        btnConnect = findViewById(R.id.btnConnect)
        tvStatus = findViewById(R.id.tvStatus)
        tvConnectionBadge = findViewById(R.id.tvConnectionBadge)
        tvLiveDot = findViewById(R.id.tvLiveDot)
        tvTelemetry = findViewById(R.id.tvTelemetry)
        frameScreenContainer = findViewById(R.id.frameScreenContainer)
        surfaceTvView = findViewById(R.id.surfaceTvView)
        layoutEmptyPreview = findViewById(R.id.layoutEmptyPreview)
        layoutKeyboardPanel = findViewById(R.id.layoutKeyboardPanel)
        etRemoteText = findViewById(R.id.etRemoteText)

        frameScreenContainer.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val radiusPx = 12f * resources.displayMetrics.density
                outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
            }
        }
        frameScreenContainer.clipToOutline = true

        val prefs = getSharedPreferences("tcl_view_prefs", MODE_PRIVATE)
        etIpAddress.setText(prefs.getString("last_ip", ""))
        etPort.setText(prefs.getString("last_port", "5555"))

        surfaceTvView.holder.setFixedSize(1024, 576)
        surfaceTvView.holder.addCallback(this)

        surfaceTvView.setOnTouchListener { view, event ->
            if (!adbClient.isConnected || view.width <= 0 || view.height <= 0) {
                return@setOnTouchListener true
            }

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    touchDownX = event.x
                    touchDownY = event.y
                    touchDownTime = System.currentTimeMillis()
                }
                MotionEvent.ACTION_UP -> {
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    val distance = hypot(event.x - touchDownX, event.y - touchDownY)
                    val startX = ((touchDownX / view.width) * 1920).toInt().coerceIn(0, 1920)
                    val startY = ((touchDownY / view.height) * 1080).toInt().coerceIn(0, 1080)

                    if (distance < 24f) {
                        sendCommand("input tap $startX $startY")
                    } else {
                        val endX = ((event.x / view.width) * 1920).toInt().coerceIn(0, 1920)
                        val endY = ((event.y / view.height) * 1080).toInt().coerceIn(0, 1080)
                        val duration = (System.currentTimeMillis() - touchDownTime).coerceIn(90L, 600L)
                        sendCommand("input swipe $startX $startY $endX $endY $duration")
                    }
                }
            }
            true
        }

        btnScan.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            scanNetworkForTv()
        }

        btnConnect.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (adbClient.isConnected) {
                disconnectTv()
            } else {
                connectToTv()
            }
        }

        findViewById<View>(R.id.btnLaunchPs3).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            launchTvPackage(PS3_TIMER_PACKAGE, "PS3 Timer TV")
        }

        findViewById<View>(R.id.btnVoiceAssistant).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            startPhoneVoiceAssistant()
        }

        findViewById<View>(R.id.btnDockScreenshot).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            captureAndPreviewScreenshot()
        }

        bindRemoteButtons()
        bindKeyboardControls()
    }

    private fun startPhoneVoiceAssistant() {
        if (!adbClient.isConnected) {
            tvStatus.text = "Hubungkan TV terlebih dahulu untuk Voice Assistant"
            Toast.makeText(this, "Hubungkan ke TV terlebih dahulu", Toast.LENGTH_SHORT).show()
            return
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQ_RECORD_AUDIO
            )
            return
        }

        openVoiceAssistantDialog()
    }

    private fun openVoiceAssistantDialog() {
        voiceDialog?.dismiss()
        stopSpeechRecognizer()

        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val view = layoutInflater.inflate(R.layout.dialog_voice_assistant, null)
        dialog.setContentView(view)
        dialog.setCancelable(true)

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                (resources.displayMetrics.widthPixels * 0.90).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val tvSubtitle = view.findViewById<TextView>(R.id.tvVoiceSubtitle)
        val tvTranscript = view.findViewById<TextView>(R.id.tvVoiceTranscript)
        val viewPulse = view.findViewById<View>(R.id.viewVoicePulse)
        val btnAuto = view.findViewById<TextView>(R.id.btnVoiceModeAuto)
        val btnType = view.findViewById<TextView>(R.id.btnVoiceModeType)
        val btnCancel = view.findViewById<TextView>(R.id.btnVoiceCancel)
        val btnRetryOrSend = view.findViewById<TextView>(R.id.btnVoiceRetryOrSend)

        fun refreshModeButtons() {
            if (!voiceForceTypeMode) {
                btnAuto.setBackgroundResource(R.drawable.bg_pill_red)
                btnAuto.setTextColor(Color.WHITE)
                btnType.setBackgroundResource(R.drawable.bg_pill_dark)
                btnType.setTextColor(Color.parseColor("#D4D4D8"))
            } else {
                btnType.setBackgroundResource(R.drawable.bg_pill_red)
                btnType.setTextColor(Color.WHITE)
                btnAuto.setBackgroundResource(R.drawable.bg_pill_dark)
                btnAuto.setTextColor(Color.parseColor("#D4D4D8"))
            }
        }
        refreshModeButtons()

        btnAuto.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            voiceForceTypeMode = false
            refreshModeButtons()
        }

        btnType.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            voiceForceTypeMode = true
            refreshModeButtons()
        }

        btnCancel.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dialog.dismiss()
        }

        dialog.setOnDismissListener {
            stopSpeechRecognizer()
            voiceDialog = null
        }

        voiceDialog = dialog
        dialog.show()

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            dialog.dismiss()
            launchSystemSpeechFallback()
            return
        }

        fun beginListening() {
            stopSpeechRecognizer()
            tvSubtitle.text = "Mikrofon ponsel aktif — silakan bicara..."
            tvTranscript.text = "Mendengarkan..."
            btnRetryOrSend.text = "Ulangi Mic"

            val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer = recognizer

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    tvSubtitle.text = "Mikrofon siap — ucapkan perintah atau pencarian"
                }

                override fun onBeginningOfSpeech() {
                    tvSubtitle.text = "Merekam suara Anda..."
                }

                override fun onRmsChanged(rmsdB: Float) {
                    val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    val scale = 0.88f + normalized * 0.34f
                    viewPulse.scaleX = scale
                    viewPulse.scaleY = scale
                }

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    tvSubtitle.text = "Memproses suara..."
                    viewPulse.scaleX = 1.0f
                    viewPulse.scaleY = 1.0f
                }

                override fun onError(error: Int) {
                    viewPulse.scaleX = 1.0f
                    viewPulse.scaleY = 1.0f
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "Suara tidak dikenali, coba bicara lebih jelas"
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Tidak ada suara terdeteksi dari mikrofon"
                        SpeechRecognizer.ERROR_AUDIO -> "Gagal mengakses audio mikrofon"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Izin mikrofon diperlukan"
                        else -> "Gangguan mikrofon ($error), tekan Ulangi Mic"
                    }
                    tvSubtitle.text = msg
                    tvTranscript.text = "Tekan Ulangi Mic untuk mencoba lagi"
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val spoken = matches?.firstOrNull()?.trim().orEmpty()
                    if (spoken.isNotEmpty()) {
                        tvTranscript.text = "\"$spoken\""
                        tvSubtitle.text = "Menerapkan suara ke TCL TV..."
                        applyVoiceToTv(spoken, voiceForceTypeMode)
                        Handler(Looper.getMainLooper()).postDelayed({
                            if (dialog.isShowing) {
                                dialog.dismiss()
                            }
                        }, 550L)
                    } else {
                        tvSubtitle.text = "Suara kosong, tekan Ulangi Mic"
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotEmpty()) {
                        tvTranscript.text = "\"$partial\""
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            try {
                recognizer.startListening(intent)
            } catch (_: Exception) {
                dialog.dismiss()
                launchSystemSpeechFallback()
            }
        }

        btnRetryOrSend.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            beginListening()
        }

        view.findViewById<View>(R.id.btnVoiceOrb).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            beginListening()
        }

        beginListening()
    }

    private fun launchSystemSpeechFallback() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Bicara untuk kontrol / cari di TV")
            }
            speechFallbackLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "Layanan pengenalan suara tidak tersedia di ponsel ini",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun stopSpeechRecognizer() {
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
    }

    private fun applyVoiceToTv(spokenRaw: String, forceTypeMode: Boolean) {
        val lower = spokenRaw.lowercase(Locale.ROOT).trim()
        tvStatus.text = "Suara TV: \"$spokenRaw\""

        if (forceTypeMode || lower.startsWith("ketik ")) {
            val textToType = if (lower.startsWith("ketik ")) {
                spokenRaw.substring(6).trim()
            } else {
                spokenRaw
            }
            if (textToType.isNotEmpty()) {
                val escaped = escapeShellInputText(textToType)
                sendCommand("input text \"$escaped\" && input keyevent 66")
                Toast.makeText(this, "Diketik ke TV: $textToType", Toast.LENGTH_SHORT).show()
            }
            return
        }

        when {
            lower == "home" || lower == "beranda" || lower == "menu utama" -> {
                sendCommand("input keyevent 3")
                return
            }
            lower == "kembali" || lower == "back" -> {
                sendCommand("input keyevent 4")
                return
            }
            lower.contains("volume naik") || lower.contains("besarkan volume") ||
                lower.contains("naikkan volume") || lower == "volume up" -> {
                sendCommand("input keyevent 24 && input keyevent 24 && input keyevent 24")
                return
            }
            lower.contains("volume turun") || lower.contains("kecilkan volume") ||
                lower.contains("turunkan volume") || lower == "volume down" -> {
                sendCommand("input keyevent 25 && input keyevent 25 && input keyevent 25")
                return
            }
            lower == "mute" || lower.contains("bisukan") || lower.contains("senyap") -> {
                sendCommand("input keyevent 164")
                return
            }
            lower.contains("matikan tv") || lower.contains("matikan layar") || lower == "power" -> {
                sendCommand("input keyevent 26")
                return
            }
            lower == "setelan" || lower == "pengaturan" || lower == "settings" -> {
                sendCommand("input keyevent 176")
                return
            }
            lower.contains("buka ps3") || lower == "ps3" || lower.contains("ps3 timer") -> {
                launchTvPackage(PS3_TIMER_PACKAGE, "PS3 Timer TV")
                return
            }
            lower == "buka youtube" || lower == "youtube" -> {
                launchTvPackage("com.google.android.youtube.tv", "YouTube TV")
                return
            }
            lower == "buka netflix" || lower == "netflix" -> {
                launchTvPackage("com.netflix.ninja", "Netflix")
                return
            }
            lower.endsWith(" di youtube") -> {
                val query = spokenRaw
                    .replace(Regex("(?i)^(cari|putar|tonton|buka)\\s+"), "")
                    .replace(Regex("(?i)\\s+di\\s+youtube$"), "")
                    .trim()
                if (query.isNotEmpty()) {
                    val encoded = URLEncoder.encode(query, "UTF-8")
                    sendCommand(
                        "am start -a android.intent.action.VIEW -d \"https://www.youtube.com/results?search_query=$encoded\" com.google.android.youtube.tv"
                    )
                    Toast.makeText(this, "Mencari \"$query\" di YouTube TV", Toast.LENGTH_SHORT).show()
                    return
                }
            }
        }

        // Apply spoken phrase to active TV text input if keyboard/search field is focused,
        // otherwise launch Google TV Assistant / global search with the spoken query.
        scope.launch(Dispatchers.IO) {
            val imeState = adbClient.executeShellCommandWithOutput("dumpsys input_method", 2)
            val inputActive = imeState.contains("mInputShown=true") ||
                imeState.contains("mServedInputConnectionWrapper") && !imeState.contains("mServedInputConnectionWrapper=null")

            val cleanQuery = spokenRaw.replace(Regex("(?i)^(cari|search|google)\\s+"), "").trim()
                .ifEmpty { spokenRaw }

            if (inputActive) {
                val escapedInput = escapeShellInputText(cleanQuery)
                adbClient.executeShellCommand("input text \"$escapedInput\" && input keyevent 66")
            } else {
                val escapedArg = cleanQuery.replace("\\", "\\\\").replace("\"", "\\\"")
                val searchCmd =
                    "am start -a android.intent.action.WEB_SEARCH --es query \"$escapedArg\" 2>/dev/null || " +
                        "am start -a android.intent.action.SEARCH --es query \"$escapedArg\" 2>/dev/null || " +
                        "am start -a android.intent.action.ASSIST --es query \"$escapedArg\""
                adbClient.executeShellCommand(searchCmd)
            }

            withContext(Dispatchers.Main) {
                Toast.makeText(
                    this@MainActivity,
                    "Suara diterapkan ke TV: \"$cleanQuery\"",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun escapeShellInputText(raw: String): String {
        return raw
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("$", "\\$")
            .replace("`", "\\`")
            .replace(" ", "%s")
    }

    private fun scanNetworkForTv() {
        val port = etPort.text.toString().trim().toIntOrNull() ?: 5555
        val fallbackIp = etIpAddress.text.toString().trim()
        btnScan.isEnabled = false
        btnScan.text = "Scanning..."
        tvStatus.text = "Memindai jaringan lokal untuk port $port..."

        scope.launch {
            val outcome = LanScanner.findOpenPortDevices(
                context = this@MainActivity,
                port = port,
                fallbackIp = fallbackIp
            )
            btnScan.isEnabled = true
            btnScan.text = "Scan"

            if (outcome.subnetPrefix == null) {
                tvStatus.text = "Subnet jaringan tidak terdeteksi, masukkan IP TV manual"
                Toast.makeText(
                    this@MainActivity,
                    "Tidak dapat mendeteksi subnet lokal, isi IP TV secara manual",
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }

            val foundIps = outcome.openHosts
            if (foundIps.isEmpty()) {
                tvStatus.text = "Tidak ada open port $port di ${outcome.subnetPrefix}.0/24"
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Hasil Scan Port $port")
                    .setMessage("Pemindaian jaringan ${outcome.subnetPrefix}.1 - ${outcome.subnetPrefix}.254 selesai.\n\nStatus: Tidak ditemukan perangkat dengan port $port terbuka.\n\nPastikan Debugging USB (ADB) di TCL Google TV aktif.")
                    .setPositiveButton("Tutup", null)
                    .show()
            } else {
                val labels = foundIps.map { ip -> "$ip:$port  •  OPEN" }.toTypedArray()
                val firstIp = foundIps.first()
                etIpAddress.setText(firstIp)
                tvStatus.text = "Open port ditemukan: $firstIp:$port (${foundIps.size} perangkat)"

                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Hasil Scan Port $port (${foundIps.size} Ditemukan)")
                    .setItems(labels) { _, which ->
                        val chosenIp = foundIps[which]
                        etIpAddress.setText(chosenIp)
                        connectToTv()
                    }
                    .setPositiveButton("Hubungkan ($firstIp)") { _, _ ->
                        etIpAddress.setText(firstIp)
                        connectToTv()
                    }
                    .setNegativeButton("Tutup", null)
                    .show()
            }
        }
    }

    private fun launchTvPackage(packageName: String, appLabel: String) {
        if (!adbClient.isConnected) {
            tvStatus.text = "Hubungkan TV terlebih dahulu untuk membuka $appLabel"
            Toast.makeText(this, "Hubungkan ke TV terlebih dahulu", Toast.LENGTH_SHORT).show()
            return
        }
        tvStatus.text = "Membuka $appLabel ($packageName)..."
        val cmd =
            "monkey -p $packageName -c android.intent.category.LEANBACK_LAUNCHER 1 || monkey -p $packageName 1"
        sendCommand(cmd)
    }

    private fun captureAndPreviewScreenshot() {
        if (!adbClient.isConnected) {
            tvStatus.text = "Hubungkan ke TV terlebih dahulu untuk Screenshot"
            Toast.makeText(this, "Hubungkan ke TV terlebih dahulu", Toast.LENGTH_SHORT).show()
            return
        }

        tvStatus.text = "Mengambil screenshot layar TV..."
        scope.launch {
            val pngBytes = withContext(Dispatchers.IO) {
                adbClient.captureScreenPng()
            }

            var bitmap: Bitmap? = null
            if (pngBytes != null && pngBytes.isNotEmpty()) {
                bitmap = withContext(Dispatchers.Default) {
                    BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)
                }
            }

            if (bitmap == null && surfaceReady && surfaceTvView.width > 0 && surfaceTvView.height > 0) {
                bitmap = captureSurfaceFallback()
            }

            if (bitmap == null) {
                tvStatus.text = "Gagal menangkap screenshot layar TV"
                Toast.makeText(this@MainActivity, "Gagal mengambil screenshot TV", Toast.LENGTH_SHORT).show()
                return@launch
            }

            tvStatus.text = "Screenshot TV berhasil (${bitmap.width}x${bitmap.height})"
            showScreenshotModal(bitmap)
        }
    }

    private suspend fun captureSurfaceFallback(): Bitmap? =
        suspendCancellableCoroutine { cont ->
            try {
                val bmp = Bitmap.createBitmap(
                    surfaceTvView.width,
                    surfaceTvView.height,
                    Bitmap.Config.ARGB_8888
                )
                PixelCopy.request(
                    surfaceTvView,
                    bmp,
                    { result ->
                        if (cont.isActive) {
                            if (result == PixelCopy.SUCCESS) {
                                cont.resume(bmp)
                            } else {
                                bmp.recycle()
                                cont.resume(null)
                            }
                        }
                    },
                    Handler(Looper.getMainLooper())
                )
            } catch (_: Exception) {
                if (cont.isActive) cont.resume(null)
            }
        }

    private fun showScreenshotModal(bitmap: Bitmap) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val view = layoutInflater.inflate(R.layout.dialog_screenshot_preview, null)
        dialog.setContentView(view)
        dialog.setCancelable(true)

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                (resources.displayMetrics.widthPixels * 0.92).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val framePreview = view.findViewById<FrameLayout>(R.id.frameScreenshotPreview)
        framePreview.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                val radiusPx = 12f * resources.displayMetrics.density
                outline.setRoundRect(0, 0, v.width, v.height, radiusPx)
            }
        }
        framePreview.clipToOutline = true

        view.findViewById<TextView>(R.id.tvScreenshotMeta).text =
            "${bitmap.width}×${bitmap.height} PNG"
        view.findViewById<ImageView>(R.id.ivScreenshotPreview).setImageBitmap(bitmap)

        var saved = false
        dialog.setOnDismissListener {
            if (!saved && !bitmap.isRecycled) {
                bitmap.recycle()
            }
        }

        view.findViewById<View>(R.id.btnCloseScreenshot).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            dialog.dismiss()
        }

        view.findViewById<View>(R.id.btnSaveScreenshot).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                pendingSaveBitmap = bitmap
                saved = true
                dialog.dismiss()
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                    REQ_WRITE_STORAGE
                )
            } else {
                saved = true
                saveBitmapToGallery(bitmap)
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_WRITE_STORAGE -> {
                val bmp = pendingSaveBitmap
                pendingSaveBitmap = null
                if (bmp != null) {
                    if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                        saveBitmapToGallery(bmp)
                    } else {
                        bmp.recycle()
                        Toast.makeText(this, "Izin penyimpanan ditolak", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            REQ_RECORD_AUDIO -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    openVoiceAssistantDialog()
                } else {
                    Toast.makeText(
                        this,
                        "Izin mikrofon diperlukan untuk Voice Assistant",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun saveBitmapToGallery(bitmap: Bitmap) {
        scope.launch {
            val savedName = withContext(Dispatchers.IO) {
                try {
                    val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val fileName = "TCL_TV_$timestamp.png"
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            put(
                                MediaStore.Images.Media.RELATIVE_PATH,
                                Environment.DIRECTORY_PICTURES + "/TCLView"
                            )
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                    }

                    val resolver = contentResolver
                    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: return@withContext null

                    resolver.openOutputStream(uri)?.use { out ->
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                    }
                    fileName
                } catch (_: Exception) {
                    null
                } finally {
                    if (!bitmap.isRecycled) {
                        bitmap.recycle()
                    }
                }
            }

            if (savedName != null) {
                tvStatus.text = "Tersimpan: Pictures/TCLView/$savedName"
                Toast.makeText(
                    this@MainActivity,
                    "Screenshot disimpan: $savedName",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                tvStatus.text = "Gagal menyimpan screenshot ke perangkat"
                Toast.makeText(
                    this@MainActivity,
                    "Gagal menyimpan screenshot",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun bindRemoteButtons() {
        val keyMap = mapOf(
            R.id.btnPower to 26,
            R.id.btnSource to 178,
            R.id.btnSettings to 176,
            R.id.btnUp to 19,
            R.id.btnDown to 20,
            R.id.btnLeft to 21,
            R.id.btnRight to 22,
            R.id.btnOk to 23,
            R.id.btnBack to 4,
            R.id.btnHome to 3,
            R.id.btnVolDown to 25,
            R.id.btnMute to 164,
            R.id.btnVolUp to 24
        )

        for ((viewId, keyCode) in keyMap) {
            findViewById<View>(viewId).setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                sendCommand("input keyevent $keyCode")
            }
        }
    }

    private fun bindKeyboardControls() {
        val toggleAction = View.OnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            val show = layoutKeyboardPanel.visibility != View.VISIBLE
            layoutKeyboardPanel.visibility = if (show) View.VISIBLE else View.GONE
            if (show) {
                etRemoteText.requestFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(etRemoteText, InputMethodManager.SHOW_IMPLICIT)
            }
        }

        findViewById<View>(R.id.btnToggleKeyboard).setOnClickListener(toggleAction)
        findViewById<View>(R.id.btnDockKeyboard).setOnClickListener(toggleAction)

        findViewById<View>(R.id.btnSendText).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            submitTextToTv(sendEnterAfter = false)
        }

        etRemoteText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submitTextToTv(sendEnterAfter = true)
                true
            } else {
                false
            }
        }

        findViewById<View>(R.id.btnKeySpace).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            sendCommand("input keyevent 62")
        }

        findViewById<View>(R.id.btnKeyBackspace).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            sendCommand("input keyevent 67")
        }

        findViewById<View>(R.id.btnKeyEnter).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            sendCommand("input keyevent 66")
        }
    }

    private fun submitTextToTv(sendEnterAfter: Boolean) {
        val raw = etRemoteText.text.toString()
        if (raw.isEmpty()) {
            if (sendEnterAfter) sendCommand("input keyevent 66")
            return
        }

        val escaped = escapeShellInputText(raw)
        val cmd = if (sendEnterAfter) {
            "input text \"$escaped\" && input keyevent 66"
        } else {
            "input text \"$escaped\""
        }

        sendCommand(cmd)
        etRemoteText.text.clear()
    }

    private fun connectToTv() {
        val ip = etIpAddress.text.toString().trim()
        val port = etPort.text.toString().trim().toIntOrNull() ?: 5555
        if (ip.isEmpty()) {
            tvStatus.text = "Masukkan IP atau tekan Scan"
            return
        }

        getSharedPreferences("tcl_view_prefs", MODE_PRIVATE).edit()
            .putString("last_ip", ip)
            .putString("last_port", port.toString())
            .apply()

        btnConnect.isEnabled = false
        tvStatus.text = "Menghubungkan ke $ip:$port..."

        streamJob = scope.launch(Dispatchers.IO) {
            val ok = adbClient.connect(ip, port) { msg ->
                scope.launch { tvStatus.text = msg }
            }

            withContext(Dispatchers.Main) {
                btnConnect.isEnabled = true
                if (ok) {
                    btnConnect.text = "Putus"
                    tvConnectionBadge.text = "● TERHUBUNG (AKTIF)"
                    tvConnectionBadge.setTextColor(Color.parseColor("#4ADE80"))
                    tvConnectionBadge.setBackgroundResource(R.drawable.bg_badge_connected)
                    tvLiveDot.setTextColor(Color.parseColor("#EF4444"))
                    tvTelemetry.text = "LIVE • 60 FPS • 0.03s Latency"
                    layoutEmptyPreview.visibility = View.GONE
                    startScreenStream()
                }
            }
        }
    }

    private fun startScreenStream() {
        if (!surfaceReady) return
        decoder?.release()
        decoder = H264StreamDecoder(surfaceTvView.holder.surface) { fps, latencySec ->
            scope.launch {
                val formatted = String.format(Locale.US, "LIVE • %d FPS • %.2fs Latency", fps, latencySec)
                tvTelemetry.text = formatted
            }
        }

        scope.launch(Dispatchers.IO) {
            adbClient.streamScreenH264(
                onNalChunk = { chunk ->
                    decoder?.feedStreamBytes(chunk)
                },
                onError = { err ->
                    scope.launch {
                        tvStatus.text = err
                        disconnectTv()
                    }
                }
            )
        }
    }

    private fun sendCommand(cmd: String) {
        scope.launch(Dispatchers.IO) {
            adbClient.executeShellCommand(cmd)
        }
    }

    private fun disconnectTv() {
        streamJob?.cancel()
        adbClient.close()
        decoder?.release()
        decoder = null
        btnConnect.text = "Hubungkan"
        tvStatus.text = "Siap memindai atau menghubungkan TV"
        tvConnectionBadge.text = "● TERPUTUS"
        tvConnectionBadge.setTextColor(Color.parseColor("#FCA5A5"))
        tvConnectionBadge.setBackgroundResource(R.drawable.bg_badge_disconnected)
        tvLiveDot.setTextColor(Color.parseColor("#71717A"))
        tvTelemetry.text = "STANDBY • H.264"
        layoutEmptyPreview.visibility = View.VISIBLE
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        if (adbClient.isConnected) {
            startScreenStream()
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        decoder?.release()
        decoder = null
    }

    override fun onDestroy() {
        super.onDestroy()
        stopSpeechRecognizer()
        disconnectTv()
    }
}
