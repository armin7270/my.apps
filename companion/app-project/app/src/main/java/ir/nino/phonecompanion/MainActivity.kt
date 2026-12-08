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
import android.widget.TextView
import android.widget.Toast

/**
 * Status screen (v0.1 skeleton):
 *  - whether Accessibility and Notification Listener access are granted,
 *    with buttons into the matching Android Settings pages,
 *  - the local pairing code (generated/stored on-device, Regenerate button),
 *  - the shared on-device activity log,
 *  - a prominent STOP button that sets the shared "control disabled" flag,
 *    plus a re-enable button and a start/stop for the foreground service.
 */
class MainActivity : Activity() {

    private lateinit var accessibilityStatus: TextView
    private lateinit var notificationStatus: TextView
    private lateinit var controlStatus: TextView
    private lateinit var pairingCodeView: TextView
    private lateinit var logView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        accessibilityStatus = findViewById(R.id.accessibilityStatus)
        notificationStatus = findViewById(R.id.notificationStatus)
        controlStatus = findViewById(R.id.controlStatus)
        pairingCodeView = findViewById(R.id.pairingCode)
        logView = findViewById(R.id.logView)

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
        findViewById<Button>(R.id.refreshButton).setOnClickListener { refresh() }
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

    private fun refresh() {
        accessibilityStatus.text = statusText(isAccessibilityEnabled())
        notificationStatus.text = statusText(isNotificationListenerEnabled())
        controlStatus.text = if (ControlState.isControlEnabled(this)) {
            getString(R.string.status_control_on)
        } else {
            getString(R.string.status_control_off)
        }
        pairingCodeView.text = ControlState.ensurePairingCode(this)
        val log = CompanionLog.read(this)
        logView.text = if (log.isEmpty()) getString(R.string.log_empty) else log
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
