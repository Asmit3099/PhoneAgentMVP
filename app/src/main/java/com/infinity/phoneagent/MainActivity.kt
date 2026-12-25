package com.infinity.phoneagent

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.CheckBox
import android.widget.Switch
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val prefs by lazy { getSharedPreferences("agent", Context.MODE_PRIVATE) }
    private lateinit var keyField: EditText
    private lateinit var modelField: EditText
    private lateinit var stepsField: EditText
    private lateinit var goalField: EditText
    private lateinit var status: TextView
    private lateinit var logView: TextView
    private lateinit var mcpSwitch: Switch
    private lateinit var mcpInfo: TextView
    private lateinit var lanBox: CheckBox
    private lateinit var publicUrlField: EditText
    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { refreshMcp(); ui.postDelayed(this, 2000) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun field(hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) =
        EditText(this).apply { this.hint = hint; setText(value); inputType = type }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A fresh launch (not a rotation) always starts with remote control off, even if the
        // accessibility service kept the process and the server alive after the app was swiped away.
        if (savedInstanceState == null) AgentAccessibilityService.instance?.stopMcp()

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        val scroll = ScrollView(this).apply {
            addView(col)
            fitsSystemWindows = true
        }
        setContentView(scroll)

        col.addView(TextView(this).apply { text = "Phone Agent"; textSize = 24f })
        status = TextView(this).apply { setPadding(0, dp(8), 0, dp(8)) }
        col.addView(status)
        col.addView(Button(this).apply {
            text = "Open Accessibility settings"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })

        keyField = field("Anthropic API key", prefs.getString("key", "").orEmpty(),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        modelField = field("Model id", prefs.getString("model", "claude-opus-5-6").orEmpty())
        stepsField = field("Step limit", prefs.getInt("steps", 15).toString(), InputType.TYPE_CLASS_NUMBER)
        goalField = EditText(this).apply {
            hint = "Goal, e.g. \"Open Settings and turn on Wi-Fi\""
            setText(prefs.getString("goal", ""))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
        }
        listOf(keyField, modelField, stepsField, goalField).forEach {
            col.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        col.addView(Button(this).apply { text = "Start task"; setOnClickListener { start() } })
        col.addView(Button(this).apply {
            text = "Stop"
            setOnClickListener { AgentAccessibilityService.instance?.stopTask() }
        })

        col.addView(TextView(this).apply {
            text = "Remote control (MCP) — lets Claude control this phone from chat, no API key needed. OFF by default."
            setPadding(0, dp(20), 0, 0)
        })
        mcpSwitch = Switch(this).apply { text = "Remote control server" }
        mcpSwitch.setOnCheckedChangeListener(mcpListener)
        col.addView(mcpSwitch)
        lanBox = CheckBox(this).apply {
            text = "Listen on Wi-Fi (laptop on same network can connect). Off = this phone only."
            isChecked = prefs.getBoolean("lan", false)
        }
        col.addView(lanBox)
        publicUrlField = field("Public https URL of the tunnel (optional, e.g. https://x.example.com)", prefs.getString("publicUrl", "").orEmpty())
        col.addView(publicUrlField, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        mcpInfo = TextView(this).apply { setTextIsSelectable(true); setPadding(0, dp(8), 0, dp(8)) }
        col.addView(mcpInfo)
        col.addView(Button(this).apply {
            text = "Revoke all connected apps"
            setOnClickListener {
                AgentAccessibilityService.instance?.mcpRevokeAll()
                Toast.makeText(this@MainActivity, "All remote connections revoked.", Toast.LENGTH_SHORT).show()
            }
        })

        logView = TextView(this).apply { setTextIsSelectable(true); textSize = 13f; setPadding(0, dp(12), 0, 0) }
        col.addView(logView)
    }

    private val mcpListener = android.widget.CompoundButton.OnCheckedChangeListener { _, on ->
        if (on) startMcp() else stopMcp()
    }

    /** Sets the switch without triggering the listener, so UI changes never start/stop the server. */
    private fun setSwitch(on: Boolean) {
        if (mcpSwitch.isChecked == on) return
        mcpSwitch.setOnCheckedChangeListener(null)
        mcpSwitch.isChecked = on
        mcpSwitch.setOnCheckedChangeListener(mcpListener)
    }

    private fun startMcp() {
        val svc = AgentAccessibilityService.instance
        if (svc == null) {
            Toast.makeText(this, "Turn on the Phone Agent accessibility service first.", Toast.LENGTH_LONG).show()
            setSwitch(false)
            return
        }
        val url = publicUrlField.text.toString().trim()
        prefs.edit().putString("publicUrl", url).apply()
        prefs.edit().putBoolean("lan", lanBox.isChecked).apply()
        val err = svc.startMcp(lanBox.isChecked, url.ifEmpty { null })
        if (err != null) {
            Toast.makeText(this, err, Toast.LENGTH_LONG).show()
            setSwitch(false)
        }
        refreshMcp()
    }

    private fun stopMcp() {
        AgentAccessibilityService.instance?.stopMcp()
        refreshMcp()
    }

    private fun refreshMcp() {
        // The server is the single source of truth: switch and text both follow it.
        val st = AgentAccessibilityService.instance?.mcpStatus()
        val ip = McpServer.wifiAddress()?.hostAddress
        lanBox.isEnabled = st == null          // changing these while running would be misleading
        publicUrlField.isEnabled = st == null
        val note = if (st == null) AgentAccessibilityService.instance?.mcpNote?.let { "\n$it" }.orEmpty() else ""
        mcpInfo.text = (st ?: "Remote control is OFF.") + note +
            "\nPhone Wi-Fi address: " +(ip ?: "not connected to Wi-Fi")
        setSwitch(st != null)
    }

    override fun onResume() {
        super.onResume()
        ui.post(tick)
        refreshStatus()
        logView.text = AgentLog.text()
        AgentLog.listener = { t -> runOnUiThread { logView.text = t; refreshStatus() } }
    }

    override fun onDestroy() {
        // Closing the app (Back, or swiping it out of recents) turns remote control off.
        // Home keeps it running on purpose, so Claude can drive other apps.
        if (isFinishing) AgentAccessibilityService.instance?.stopMcp()
        super.onDestroy()
    }

    override fun onPause() {
        ui.removeCallbacks(tick)
        AgentLog.listener = null
        super.onPause()
    }

    private fun refreshStatus() {
        val on = AgentAccessibilityService.instance != null
        status.text = when {
            !on -> "Accessibility service is OFF. Allow restricted settings, then turn it on (see README)."
            AgentLog.running -> "Service on. A task is running."
            else -> "Service on. Ready."
        }
        status.setTextColor(if (on) 0xFF2E7D32.toInt() else 0xFFC62828.toInt())
    }

    private fun start() {
        val svc = AgentAccessibilityService.instance
        if (svc == null) {
            Toast.makeText(this, "Turn on the Phone Agent accessibility service first.", Toast.LENGTH_LONG).show()
            return
        }
        val key = keyField.text.toString().trim()
        val goal = goalField.text.toString().trim()
        val model = modelField.text.toString().trim().ifEmpty { "claude-opus-5-6" }
        val steps = (stepsField.text.toString().toIntOrNull() ?: 15).coerceIn(1, 100)
        if (key.isEmpty() || goal.isEmpty()) {
            Toast.makeText(this, "Enter an API key and a goal.", Toast.LENGTH_SHORT).show()
            return
        }
        if (AgentLog.running) {
            Toast.makeText(this, "A task is already running.", Toast.LENGTH_SHORT).show()
            return
        }
        prefs.edit().putString("key", key).putString("model", model).putInt("steps", steps).putString("goal", goal).apply()
        svc.startTask(Config(key, model, steps, goal))
    }
}
