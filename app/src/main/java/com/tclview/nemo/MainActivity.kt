package com.tclview.nemo

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot

class MainActivity : AppCompatActivity(), SurfaceHolder.Callback {

    private lateinit var etIpAddress: EditText
    private lateinit var etPort: EditText
    private lateinit var btnScan: Button
    private lateinit var btnConnect: Button
    private lateinit var tvStatus: TextView
    private lateinit var surfaceTvView: SurfaceView
    private lateinit var layoutKeyboardPanel: LinearLayout
    private lateinit var etRemoteText: EditText

    private lateinit var adbClient: AdbTcpClient
    private var decoder: H264StreamDecoder? = null
    private var surfaceReady = false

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
        surfaceTvView = findViewById(R.id.surfaceTvView)
        layoutKeyboardPanel = findViewById(R.id.layoutKeyboardPanel)
        etRemoteText = findViewById(R.id.etRemoteText)

        val prefs = getSharedPreferences("tcl_view_prefs", MODE_PRIVATE)
        etIpAddress.setText(prefs.getString("last_ip", ""))
        etPort.setText(prefs.getString("last_port", "5555"))

        surfaceTvView.holder.addCallback(this)

        // Membedakan ketukan singkat (tap) dan geseran jari (swipe) pada pratinjau layar TV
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
                    val distance = hypot(event.x - touchDownX, event.y - touchDownY)
                    val startX = ((touchDownX / view.width) * 1920).toInt().coerceIn(0, 1920)
                    val startY = ((touchDownY / view.height) * 1080).toInt().coerceIn(0, 1080)

                    if (distance < 24f) {
                        sendCommand("input tap $startX $startY")
                    } else {
                        val endX = ((event.x / view.width) * 1920).toInt().coerceIn(0, 1920)
                        val endY = ((event.y / view.height) * 1080).toInt().coerceIn(0, 1080)
                        val duration = (System.currentTimeMillis() - touchDownTime).coerceIn(120L, 700L)
                        sendCommand("input swipe $startX $startY $endX $endY $duration")
                    }
                }
            }
            true
        }

        btnScan.setOnClickListener {
            scanNetworkForTv()
        }

        btnConnect.setOnClickListener {
            if (adbClient.isConnected) {
                disconnectTv()
            } else {
                connectToTv()
            }
        }

        bindRemoteButtons()
        bindKeyboardControls()
    }

    private fun scanNetworkForTv() {
        val port = etPort.text.toString().trim().toIntOrNull() ?: 5555
        btnScan.isEnabled = false
        tvStatus.text = "Status: Memindai jaringan Wi-Fi (port $port)..."

        scope.launch {
            val foundIps = LanScanner.findOpenPortDevices(port)
            btnScan.isEnabled = true

            when {
                foundIps.isEmpty() -> {
                    tvStatus.text = "Status: Tidak ditemukan TV dengan port $port terbuka"
                }
                foundIps.size == 1 -> {
                    val ip = foundIps.first()
                    etIpAddress.setText(ip)
                    tvStatus.text = "Status: TCL TV ditemukan di $ip"
                    connectToTv()
                }
                else -> {
                    tvStatus.text = "Status: Ditemukan ${foundIps.size} perangkat"
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Pilih IP TCL Google TV")
                        .setItems(foundIps.toTypedArray()) { _, which ->
                            etIpAddress.setText(foundIps[which])
                            connectToTv()
                        }
                        .show()
                }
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
            findViewById<Button>(viewId).setOnClickListener {
                sendCommand("input keyevent $keyCode")
            }
        }
    }

    private fun bindKeyboardControls() {
        findViewById<Button>(R.id.btnToggleKeyboard).setOnClickListener {
            val show = layoutKeyboardPanel.visibility != View.VISIBLE
            layoutKeyboardPanel.visibility = if (show) View.VISIBLE else View.GONE
            if (show) {
                etRemoteText.requestFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(etRemoteText, InputMethodManager.SHOW_IMPLICIT)
            }
        }

        findViewById<Button>(R.id.btnSendText).setOnClickListener {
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

        findViewById<Button>(R.id.btnKeySpace).setOnClickListener {
            sendCommand("input keyevent 62")
        }

        findViewById<Button>(R.id.btnKeyBackspace).setOnClickListener {
            sendCommand("input keyevent 67")
        }

        findViewById<Button>(R.id.btnKeyEnter).setOnClickListener {
            sendCommand("input keyevent 66")
        }
    }

    private fun submitTextToTv(sendEnterAfter: Boolean) {
        val raw = etRemoteText.text.toString()
        if (raw.isEmpty()) {
            if (sendEnterAfter) sendCommand("input keyevent 66")
            return
        }

        // Escape karakter khusus shell agar input teks pencarian aman dieksekusi di daemon ADB
        val escaped = raw
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("$", "\\$")
            .replace("`", "\\`")
            .replace(" ", "%s")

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
            tvStatus.text = "Status: Masukkan IP atau tekan tombol Scan"
            return
        }

        getSharedPreferences("tcl_view_prefs", MODE_PRIVATE).edit()
            .putString("last_ip", ip)
            .putString("last_port", port.toString())
            .apply()

        btnConnect.isEnabled = false
        tvStatus.text = "Status: Menghubungkan ke $ip:$port..."

        streamJob = scope.launch(Dispatchers.IO) {
            val ok = adbClient.connect(ip, port) { msg ->
                scope.launch { tvStatus.text = "Status: $msg" }
            }

            withContext(Dispatchers.Main) {
                btnConnect.isEnabled = true
                if (ok) {
                    btnConnect.text = "Putus"
                    startScreenStream()
                }
            }
        }
    }

    private fun startScreenStream() {
        if (!surfaceReady) return
        decoder?.release()
        decoder = H264StreamDecoder(surfaceTvView.holder.surface)

        scope.launch(Dispatchers.IO) {
            adbClient.streamScreenH264(
                onNalChunk = { chunk ->
                    decoder?.feedStreamBytes(chunk)
                },
                onError = { err ->
                    scope.launch {
                        tvStatus.text = "Status: $err"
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
        tvStatus.text = "Status: Terputus"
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
        disconnectTv()
    }
}
