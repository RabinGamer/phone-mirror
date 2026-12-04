package dev.phonemirror.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import io.github.muntashirakon.adb.PairingConnectionCtx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {
    private lateinit var hostInput: EditText
    private lateinit var pairPortInput: EditText
    private lateinit var pairCodeInput: EditText
    private lateinit var connectPortInput: EditText
    private lateinit var pairButton: Button
    private lateinit var connectButton: Button
    private lateinit var qualityButton: Button
    private lateinit var statusText: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var savedDevicesSection: View
    private lateinit var savedDevicesContainer: LinearLayout

    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        hostInput = findViewById(R.id.hostInput)
        pairPortInput = findViewById(R.id.pairPortInput)
        pairCodeInput = findViewById(R.id.pairCodeInput)
        connectPortInput = findViewById(R.id.connectPortInput)
        pairButton = findViewById(R.id.pairButton)
        connectButton = findViewById(R.id.connectButton)
        qualityButton = findViewById(R.id.qualityButton)
        statusText = findViewById(R.id.statusText)
        scrollView = findViewById(R.id.scrollView)
        savedDevicesSection = findViewById(R.id.savedDevicesSection)
        savedDevicesContainer = findViewById(R.id.savedDevicesContainer)

        hostInput.setText(prefs.getString("host", ""))
        pairPortInput.setText(prefs.getString("pair_port", ""))
        connectPortInput.setText(prefs.getString("connect_port", ""))

        ViewCompat.setOnApplyWindowInsetsListener(scrollView) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        pairButton.setOnClickListener { pair() }
        connectButton.setOnClickListener { connectAndMirror() }
        qualityButton.setOnClickListener { showQualityDialog() }
    }

    override fun onResume() {
        super.onResume()
        refreshSavedDevices()
        refreshQualityButton()
    }

    private fun pair() {
        val host = hostInput.text.toString().trim()
        val pairPort = pairPortInput.text.toString().trim().toIntOrNull()
        val code = pairCodeInput.text.toString().trim()
        val identityCheck = validateHostAndPort(host, pairPort)
        if (identityCheck != null) {
            showProblem(identityCheck)
            return
        }
        if (code.length != 6 || code.any { !it.isDigit() }) {
            showProblem("Enter the 6-digit pairing code shown on Phone A.")
            return
        }

        saveSettings(host, pairPort!!, connectPortInput.text.toString().trim().toIntOrNull())
        setBusy(true)
        appendStatus("Pairing with $host:$pairPort…")

        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val identity = AdbIdentity.load(this@MainActivity)
                    PairingConnectionCtx(
                        host,
                        pairPort,
                        code.toByteArray(Charsets.UTF_8),
                        identity.privateKey,
                        identity.certificate,
                        "PhoneMirror"
                    ).use { it.start() }
                }
                appendStatus("Paired successfully.")
                appendStatus("Now enter the connect port shown on Phone A's Wireless debugging screen.")
            } catch (t: Throwable) {
                appendStatus("Pairing failed: ${t.message ?: t.javaClass.simpleName}")
                appendStatus("Keep the pairing dialog open on Phone A and check the IP, port and code.")
            } finally {
                setBusy(false)
            }
        }
    }

    private fun connectAndMirror() {
        val host = hostInput.text.toString().trim()
        val connectPort = connectPortInput.text.toString().trim().toIntOrNull()
        val validation = validateHostAndPort(host, connectPort)
        if (validation != null) {
            showProblem(validation)
            return
        }

        saveSettings(host, pairPortInput.text.toString().trim().toIntOrNull(), connectPort)
        startActivity(
            Intent(this, MirrorActivity::class.java)
                .putExtra(MirrorSession.EXTRA_HOST, host)
                .putExtra(MirrorSession.EXTRA_PORT, connectPort)
        )
    }

    private fun connectTo(device: SavedDevice) {
        hostInput.setText(device.host)
        connectPortInput.setText(device.port.toString())
        connectAndMirror()
    }

    private fun refreshSavedDevices() {
        val devices = AppPrefs.savedDevices(this)
        savedDevicesContainer.removeAllViews()
        savedDevicesSection.visibility = if (devices.isEmpty()) View.GONE else View.VISIBLE

        devices.forEach { device ->
            val button = Button(this).apply {
                text = device.displayName
                isAllCaps = false
                textSize = 14f
                setOnClickListener { connectTo(device) }
                setOnLongClickListener {
                    confirmForget(device)
                    true
                }
            }
            val params = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * resources.displayMetrics.density).roundToInt()
            }
            savedDevicesContainer.addView(button, params)
        }
    }

    private fun confirmForget(device: SavedDevice) {
        AlertDialog.Builder(this)
            .setTitle(R.string.forget_device_title)
            .setMessage(getString(R.string.forget_device_message, device.displayName))
            .setPositiveButton(R.string.forget) { _, _ ->
                AppPrefs.forgetDevice(this, device.host, device.port)
                refreshSavedDevices()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun refreshQualityButton() {
        val settings = AppPrefs.videoSettings(this)
        qualityButton.text = "${getString(R.string.quality_button)}: ${settings.title} (${settings.summary})"
    }

    private fun showQualityDialog() {
        val current = AppPrefs.videoSettings(this)
        val labels = arrayOf(
            getString(R.string.quality_low),
            getString(R.string.quality_medium),
            getString(R.string.quality_high),
            getString(R.string.quality_custom)
        )
        val checked = when (current.preset) {
            AppPrefs.PRESET_LOW -> 0
            AppPrefs.PRESET_HIGH -> 2
            AppPrefs.PRESET_CUSTOM -> 3
            else -> 1
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.quality_dialog_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    0 -> applyPreset(AppPrefs.PRESET_LOW)
                    1 -> applyPreset(AppPrefs.PRESET_MEDIUM)
                    2 -> applyPreset(AppPrefs.PRESET_HIGH)
                    else -> showCustomQualityDialog()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun applyPreset(preset: String) {
        AppPrefs.setVideoPreset(this, preset)
        qualityChanged()
    }

    private fun showCustomQualityDialog() {
        val current = AppPrefs.videoSettings(this)
        val view = layoutInflater.inflate(R.layout.dialog_custom_quality, null)
        val sizeInput = view.findViewById<EditText>(R.id.customSize).apply {
            setText(current.maxSize.toString())
        }
        val fpsInput = view.findViewById<EditText>(R.id.customFps).apply {
            setText(current.maxFps.toString())
        }
        val bitrateInput = view.findViewById<EditText>(R.id.customBitrate).apply {
            setText(String.format(Locale.US, "%.1f", current.bitRate / 1_000_000.0))
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.quality_custom_title)
            .setView(view)
            .setPositiveButton(R.string.apply, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val maxSize = sizeInput.text.toString().trim().toIntOrNull()
                val maxFps = fpsInput.text.toString().trim().toIntOrNull()
                val mbps = bitrateInput.text.toString().trim().toDoubleOrNull()
                val sizeOk = maxSize != null && (maxSize == 0 || maxSize in 240..3840)
                val fpsOk = maxFps != null && maxFps in 1..120
                val rateOk = mbps != null && mbps in 0.2..50.0
                if (!sizeOk || !fpsOk || !rateOk) {
                    Toast.makeText(this, R.string.quality_invalid, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                AppPrefs.setCustomVideo(
                    this,
                    maxSize!!,
                    maxFps!!,
                    (mbps!! * 1_000_000).roundToInt()
                )
                dialog.dismiss()
                qualityChanged()
            }
        }
        dialog.show()
    }

    private fun qualityChanged() {
        refreshQualityButton()
        Toast.makeText(this, R.string.quality_saved, Toast.LENGTH_SHORT).show()
    }

    private fun validateHostAndPort(host: String, port: Int?): String? {
        if (host.isBlank()) return "Enter Phone A's IP address."
        if (host.contains(" ")) return "The IP address must not contain spaces."
        if (port == null || port !in 1..65535) return "Enter a valid port number (1–65535)."
        return null
    }

    private fun saveSettings(host: String, pairPort: Int?, connectPort: Int?) {
        prefs.edit()
            .putString("host", host)
            .putString("pair_port", pairPort?.toString() ?: pairPortInput.text.toString().trim())
            .putString("connect_port", connectPort?.toString() ?: connectPortInput.text.toString().trim())
            .apply()
    }

    private fun showProblem(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        appendStatus(message)
    }

    private fun setBusy(busy: Boolean) {
        pairButton.isEnabled = !busy
        connectButton.isEnabled = !busy
    }

    private fun appendStatus(message: String) {
        runOnUiThread {
            if (statusText.text.isNotBlank()) statusText.append("\n")
            statusText.append(message)
            scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
        }
    }
}
