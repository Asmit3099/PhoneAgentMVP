package com.infinity.phoneagent

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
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

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun field(hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) =
        EditText(this).apply { this.hint = hint; setText(value); inputType = type }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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

        logView = TextView(this).apply { setTextIsSelectable(true); textSize = 13f; setPadding(0, dp(12), 0, 0) }
        col.addView(logView)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        logView.text = AgentLog.text()
        AgentLog.listener = { t -> runOnUiThread { logView.text = t; refreshStatus() } }
    }

    override fun onPause() {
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
