package ir.nino.phonecompanion

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast

/**
 * Status screen:
 *  - whether Accessibility and Notification Listener access are granted,
 *    with buttons into the matching Android Settings pages,
 *  - the local pairing code (generated/stored on-device, Regenerate button),
 *  - the shared on-device activity log,
 *  - a prominent STOP button that sets the shared "control disabled" flag,
 *    plus a re-enable button and a start/stop for the foreground service,
 *  - (v0.2) the WhatsApp test panel: contact + message fields and a run
 *    button; the flow types the message and waits for the approval
 *    notification before anything is sent,
 *  - (v0.2) the Telegram relay settings: bot token + chat id, dormant
 *    until both are saved.
 */
class MainActivity : Activity() {

    private lateinit var accessibilityStatus: TextView
    private lateinit var notificationStatus: TextView
    private lateinit var controlStatus: TextView
    private lateinit var serviceStatus: TextView
    private lateinit var pairingCodeView: TextView
    private lateinit var logView: TextView
    private lateinit var waContactInput: EditText
    private lateinit var waMessageInput: EditText
    private lateinit var relayStatus: TextView
    private lateinit var botTokenInput: EditText
    private lateinit var relayChatIdInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Android 13+: without this runtime grant the foreground service
        // runs but its persistent notification never appears in the shade.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_POST_NOTIFICATIONS
            )
        }

        accessibilityStatus = findViewById(R.id.accessibilityStatus)
        notificationStatus = findViewById(R.id.notificationStatus)
        controlStatus = findViewById(R.id.controlStatus)
        serviceStatus = findViewById(R.id.serviceStatus)
        pairingCodeView = findViewById(R.id.pairingCode)
        logView = findViewById(R.id.logView)
        waContactInput = findViewById(R.id.waContactInput)
        waMessageInput = findViewById(R.id.waMessageInput)
        relayStatus = findViewById(R.id.relayStatus)
        botTokenInput = findViewById(R.id.botTokenInput)
        relayChatIdInput = findViewById(R.id.relayChatIdInput)

        // Prefill the relay fields once; refresh() must not rewrite them
        // while Armin is typing.
        botTokenInput.setText(ControlState.getBotToken(this))
        relayChatIdInput.setText(ControlState.getRelayChatId(this))

        findViewById<Button>(R.id.openAccessibilitySettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.openNotificationSettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<Button>(R.id.regeneratePairing).setOnClickListener {
            val code = ControlState.regeneratePairingCode(this)
            CompanionLog.append(this, "UI", "Pairing code regenerated")
            pairingCodeView.text = code
        }
        findViewById<Button>(R.id.stopButton).setOnClickListener {
            ControlState.setControlDisabled(this, true)
            stopService(Intent(this, CompanionForegroundService::class.java))
            CompanionLog.append(this, "UI", "STOP pressed: control disabled")
            refresh()
            Toast.makeText(this, R.string.toast_stopped, Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.resumeButton).setOnClickListener {
            ControlState.setControlDisabled(this, false)
            CompanionLog.append(this, "UI", "Control re-enabled")
            refresh()
        }
        findViewById<Button>(R.id.startServiceButton).setOnClickListener {
            val intent = Intent(this, CompanionForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            CompanionLog.append(this, "UI", "Foreground service start requested")
            refresh()
        }
        findViewById<Button>(R.id.runWhatsAppButton).setOnClickListener {
            runWhatsAppTest()
        }
        findViewById<Button>(R.id.saveRelayButton).setOnClickListener {
            ControlState.setBotToken(this, botTokenInput.text.toString())
            ControlState.setRelayChatId(this, relayChatIdInput.text.toString())
            CompanionLog.append(this, "UI", "Relay settings saved")
            // Make sure the foreground service (the relay's host) runs so
            // the new settings take effect immediately.
            if (ControlState.isRelayConfigured(this)) {
                val intent = Intent(this, CompanionForegroundService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            }
            Toast.makeText(this, R.string.toast_relay_saved, Toast.LENGTH_SHORT).show()
            refresh()
        }
        findViewById<Button>(R.id.refreshButton).setOnClickListener { refresh() }
        findViewById<Button>(R.id.copyLogButton).setOnClickListener {
            val log = CompanionLog.read(this)
            if (log.isEmpty()) {
                Toast.makeText(this, R.string.toast_log_empty, Toast.LENGTH_SHORT).show()
            } else {
                // Copy the log in its stored (chronological) order, not the
                // newest-first display order, so pasted logs read naturally.
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(
                    android.content.ClipData.newPlainText("Nino Companion log", log)
                )
                Toast.makeText(this, R.string.toast_log_copied, Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<Button>(R.id.clearLogButton).setOnClickListener {
            CompanionLog.clear(this)
            refresh()
        }

        pairingCodeView.text = ControlState.ensurePairingCode(this)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    /** Starts the v0.2 WhatsApp test flow from the on-device panel. */
    private fun runWhatsAppTest() {
        val contact = waContactInput.text.toString().trim()
        val message = waMessageInput.text.toString().trim()
        if (contact.isEmpty() || message.isEmpty()) {
            Toast.makeText(this, R.string.toast_wa_fields_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val service = NinoAccessibilityService.activeInstance
        if (service == null) {
            CompanionLog.append(
                this, "UI",
                "WhatsApp test aborted: accessibility service is not connected"
            )
            Toast.makeText(this, R.string.toast_a11y_not_connected, Toast.LENGTH_SHORT).show()
            return
        }
        val started = WhatsAppFlow.start(service, contact, message, null)
        if (started) {
            CompanionLog.append(this, "UI", "WhatsApp test started for contact: " + contact)
            Toast.makeText(this, R.string.toast_wa_started, Toast.LENGTH_SHORT).show()
        } else {
            CompanionLog.append(this, "UI", "WhatsApp test refused: a flow is already active")
        }
    }

    private fun refresh() {
        accessibilityStatus.text = statusText(isAccessibilityEnabled())
        notificationStatus.text = statusText(isNotificationListenerEnabled())
        controlStatus.text = if (ControlState.isControlEnabled(this)) {
            getString(R.string.status_control_on)
        } else {
            getString(R.string.status_control_off)
        }
        serviceStatus.text = getString(
            if (ControlState.isServiceRunning(this)) {
                R.string.status_service_on
            } else {
                R.string.status_service_off
            }
        )
        relayStatus.text = getString(
            if (ControlState.isRelayConfigured(this)) {
                R.string.status_relay_on
            } else {
                R.string.status_relay_off
            }
        )
        pairingCodeView.text = ControlState.ensurePairingCode(this)
        val log = CompanionLog.read(this)
        // Newest first, so the latest events are visible without scrolling.
        logView.text = if (log.isEmpty()) {
            getString(R.string.log_empty)
        } else {
            log.trimEnd().lines().reversed().joinToString("\n")
        }
    }

    companion object {
        private const val REQUEST_POST_NOTIFICATIONS = 1001
    }

    private fun statusText(enabled: Boolean): String {
        return getString(if (enabled) R.string.status_on else R.string.status_off)
    }

    private fun isAccessibilityEnabled(): Boolean {
        val manager = getSystemService(AccessibilityManager::class.java) ?: return false
        val enabled = manager.getEnabledAccessibilityServiceList(
            android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        )
        for (info in enabled) {
            if (info.resolveInfo.serviceInfo.packageName == packageName) return true
        }
        return false
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val flat = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val names = flat.split(":")
        for (name in names) {
            val component = ComponentName.unflattenFromString(name) ?: continue
            if (component.packageName == packageName) return true
        }
        return !TextUtils.isEmpty(flat) && flat.contains(packageName) &&
            flat.contains(NinoNotificationListener::class.java.name)
    }
}
