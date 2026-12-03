package dev.phonemirror.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import io.github.muntashirakon.adb.PairingConnectionCtx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var hostInput: EditText
    private lateinit var pairPortInput: EditText
    private lateinit var pairCodeInput: EditText
    private lateinit var connectPortInput: EditText
    private lateinit var pairButton: Button
    private lateinit var connectButton: Button
    private lateinit var statusText: TextView
    private lateinit var scrollView: ScrollView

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
        statusText = findViewById(R.id.statusText)
        scrollView = findViewById(R.id.scrollView)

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
