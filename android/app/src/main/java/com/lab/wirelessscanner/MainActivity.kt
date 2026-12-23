package com.lab.wirelessscanner

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors

private const val REPEAT_GAP_MS = 2000L // a code must leave the view this long to be sent again
private const val REPLY_TIMEOUT_MS = 5000L

class MainActivity : ComponentActivity() {
    private val ui = Handler(Looper.getMainLooper())
    private val network = Executors.newSingleThreadExecutor() // all MQTT calls run here
    private var client: MqttClient? = null
    private lateinit var scanner: BarcodeScanner
    private lateinit var camera: LifecycleCameraController
    private lateinit var preview: PreviewView
    private lateinit var box: BoxView
    private lateinit var status: TextView
    private lateinit var setupStatus: TextView
    private lateinit var scanPage: View
    private lateinit var setupPage: View
    private val fields = mutableMapOf<String, EditText>()
    private val lastSeen = mutableMapOf<String, Long>()
    private val waiting = mutableMapOf<String, String>() // message id -> code
    private var scanning = true
    private var beeper: ToneGenerator? = null
    private var beeperVolume = -1
    private val prefs by lazy { getSharedPreferences("mqtt", Context.MODE_PRIVATE) }

    private val askCamera =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera() else show("Camera permission is required", Color.RED)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildUi())
        scanner = BarcodeScanning.getClient()
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            askCamera.launch(Manifest.permission.CAMERA)
        }
        if (setting("host").isEmpty()) showTab(false)
    }

    override fun onDestroy() {
        network.execute { dropClient() }
        network.shutdown()
        scanner.close()
        beeper?.release()
        super.onDestroy()
    }

    // ---- user interface -------------------------------------------------------------------

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        val tabs = LinearLayout(this)
        for ((title, isScan) in listOf("Scan" to true, "Setup" to false)) {
            tabs.addView(Button(this).apply {
                text = title
                setOnClickListener { showTab(isScan) }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(tabs)

        preview = PreviewView(this)
        box = BoxView(this)
        status = TextView(this).apply {
            textSize = 20f
            setPadding(32, 32, 32, 32)
            text = "Ready"
        }
        val cameraArea = FrameLayout(this).apply {
            addView(preview)
            addView(box)
        }
        scanPage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(cameraArea, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(status, LinearLayout.LayoutParams(-1, -2))
        }
        setupPage = buildSetup()
        setupPage.visibility = View.GONE
        root.addView(scanPage, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(setupPage, LinearLayout.LayoutParams(-1, 0, 1f))
        return root
    }

    private fun buildSetup(): View {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }
        fun field(key: String, label: String, type: Int) {
            form.addView(TextView(this).apply { text = label })
            val edit = EditText(this).apply {
                inputType = type
                setText(setting(key))
            }
            fields[key] = edit
            form.addView(edit)
        }
        val plain = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        field("host", "Broker IP", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        field("port", "Port", InputType.TYPE_CLASS_NUMBER)
        field("user", "Username", plain)
        field("password", "Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        field("topic", "Topic", plain)

        val number = InputType.TYPE_CLASS_NUMBER
        field("beepMs", "Beep duration (ms, 50-2000)", number)
        field("volume", "Beep volume (%, 0-100)", number)

        setupStatus = TextView(this).apply { textSize = 18f }
        form.addView(Button(this).apply {
            text = "Save"
            setOnClickListener { save() }
        })
        form.addView(Button(this).apply {
            text = "Test"
            setOnClickListener { test() }
        })
        form.addView(Button(this).apply {
            text = "Test beep"
            setOnClickListener { beep(number("beepMs", typed("beepMs")), number("volume", typed("volume"))) }
        })
        form.addView(setupStatus)
        return ScrollView(this).apply { addView(form) }
    }

    private fun showTab(scan: Boolean) {
        scanning = scan
        scanPage.visibility = if (scan) View.VISIBLE else View.GONE
        setupPage.visibility = if (scan) View.GONE else View.VISIBLE
    }

    private fun show(text: String, color: Int) {
        status.text = text
        status.setTextColor(color)
    }

    private fun setting(key: String): String =
        prefs.getString(key, null) ?: when (key) {
            "port" -> "1883"
            "topic" -> "scanner/scan"
            "beepMs" -> "300"
            "volume" -> "100"
            else -> ""
        }

    private fun typed(key: String) = fields[key]?.text.toString()

    /** A beep setting as a number, kept inside its allowed range. */
    private fun number(key: String, value: String): Int =
        if (key == "volume") (value.toIntOrNull() ?: 100).coerceIn(0, 100)
        else (value.toIntOrNull() ?: 300).coerceIn(50, 2000)

    /** Plays on the alarm channel, so a muted media volume does not silence the scanner. */
    private fun beep(ms: Int, volume: Int, tone: Int = ToneGenerator.TONE_DTMF_D) {
        if (volume != beeperVolume) {
            beeper?.release()
            beeper = runCatching { ToneGenerator(AudioManager.STREAM_ALARM, volume) }.getOrNull()
            beeperVolume = if (beeper == null) -1 else volume
        }
        beeper?.startTone(tone, ms)
    }

    private fun save() {
        val editor = prefs.edit()
        for ((key, edit) in fields) {
            val value = edit.text.toString()
            editor.putString(key, if (key == "password") value else value.trim())
        }
        editor.apply()
        network.execute { dropClient() } // reconnect with the new settings
        setupStatus.text = "Saved"
    }

    private fun test() {
        save()
        setupStatus.text = "Connecting..."
        network.execute {
            val result = try {
                connect()
                "Connected to the broker"
            } catch (e: Exception) {
                "Failed: ${e.message}"
            }
            ui.post { setupStatus.text = result }
        }
    }

    // ---- camera ---------------------------------------------------------------------------

    private fun startCamera() {
        camera = LifecycleCameraController(this)
        camera.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
        val executor = mainExecutor
        camera.setImageAnalysisAnalyzer(
            executor,
            MlKitAnalyzer(listOf(scanner), CameraController.COORDINATE_SYSTEM_VIEW_REFERENCED, executor) { result ->
                onCodes(result.getValue(scanner) ?: emptyList())
            },
        )
        preview.controller = camera
        camera.bindToLifecycle(this)
    }

    private fun onCodes(codes: List<Barcode>) {
        if (!scanning) return
        val frame = box.frame()
        // Only codes inside the box; if there are several, take the one nearest the centre.
        val code = codes
            .filter { c -> c.boundingBox?.let { frame.contains(it.centerX(), it.centerY()) } == true }
            .filter { !it.rawValue.isNullOrEmpty() }
            .minByOrNull {
                val r = it.boundingBox!!
                val dx = (r.centerX() - frame.centerX()).toLong()
                val dy = (r.centerY() - frame.centerY()).toLong()
                dx * dx + dy * dy
            }?.rawValue ?: return

        val now = SystemClock.elapsedRealtime()
        val previous = lastSeen.put(code, now)
        if (previous == null || now - previous > REPEAT_GAP_MS) send(code)
    }

    // ---- MQTT -----------------------------------------------------------------------------

    private fun send(code: String) {
        beep(number("beepMs", setting("beepMs")), number("volume", setting("volume")))
        show("Sending: $code", Color.YELLOW)
        val id = UUID.randomUUID().toString()
        val queuedAt = SystemClock.elapsedRealtime()
        val topic = setting("topic")
        waiting[id] = code
        ui.postDelayed({ finish(id, false, "No reply from the PC") }, REPLY_TIMEOUT_MS)
        network.execute {
            try {
                val mqtt = connect()
                // Never send late: stale data could land in the wrong input field.
                check(SystemClock.elapsedRealtime() - queuedAt < REPLY_TIMEOUT_MS) { "Connection too slow" }
                val payload = JSONObject().put("id", id).put("code", code).toString()
                mqtt.publish(topic, payload.toByteArray(), 1, false)
            } catch (e: Exception) {
                dropClient()
                ui.post { finish(id, false, e.message ?: "Send failed") }
            }
        }
    }

    private fun finish(id: String, ok: Boolean, error: String) {
        val code = waiting.remove(id) ?: return
        if (ok) {
            show("OK: $code", Color.GREEN)
        } else {
            beep(800, number("volume", setting("volume")), ToneGenerator.TONE_SUP_ERROR)
            show("FAILED: $code\n$error", Color.RED)
        }
    }

    /** Call on the network thread only. */
    private fun connect(): MqttClient {
        client?.let { if (it.isConnected) return it }
        dropClient()
        val deviceId = prefs.getString("device", null)
            ?: ("scanner-" + UUID.randomUUID().toString().take(8))
                .also { prefs.edit().putString("device", it).apply() }
        val mqtt = MqttClient("tcp://${setting("host")}:${setting("port")}", deviceId, MemoryPersistence())
        mqtt.timeToWait = REPLY_TIMEOUT_MS
        val options = MqttConnectOptions().apply {
            isCleanSession = true
            connectionTimeout = 4
            if (setting("user").isNotEmpty()) {
                userName = setting("user")
                password = setting("password").toCharArray()
            }
        }
        client = mqtt
        mqtt.connect(options)
        mqtt.subscribe(setting("topic") + "/ack", 1) { _: String, message: MqttMessage ->
            val reply = runCatching { JSONObject(String(message.payload)) }.getOrNull()
            if (reply != null) {
                ui.post { finish(reply.optString("id"), reply.optBoolean("ok"), reply.optString("error")) }
            }
        }
        return mqtt
    }

    /** Call on the network thread only. */
    private fun dropClient() {
        val old = client ?: return
        client = null
        runCatching { old.disconnectForcibly(500, 500) }
        runCatching { old.close(true) }
    }

    /** The green scan frame drawn over the camera preview. */
    private class BoxView(context: Context) : View(context) {
        private val paint = Paint().apply {
            style = Paint.Style.STROKE
            strokeWidth = 8f
            color = Color.GREEN
        }

        fun frame() = Rect(width / 10, height * 3 / 10, width * 9 / 10, height * 7 / 10)

        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(frame(), paint)
        }
    }
}
