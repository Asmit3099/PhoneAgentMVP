package com.infinity.phoneagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AgentAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: AgentAccessibilityService? = null
        private const val MAX_ELEMENTS = 150
    }

    private val main = Handler(Looper.getMainLooper())
    private var loop: AgentLoop? = null
    private var stopView: View? = null
    private var confirmView: View? = null
    @Volatile private var confirmLatch: CountDownLatch? = null
    @Volatile private var confirmAnswer = false
    private var mcp: McpServer? = null
    @Volatile private var remoteUntil = 0L
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    /** Why remote control was turned off by itself (shown in the app), or null. */
    @Volatile var mcpNote: String? = null

    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        stopTask()
        stopMcp()
        instance = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- task control

    @Synchronized
    fun startTask(cfg: Config) {
        if (loop != null) return
        AgentLog.clear()
        AgentLog.running = true
        showStopButton()
        loop = AgentLoop(this, cfg).also { it.start() }
    }

    @Synchronized
    fun stopTask() {
        loop?.let { it.stopped = true; it.interrupt() }
        confirmAnswer = false
        confirmLatch?.countDown()
    }

    @Synchronized
    fun onTaskFinished() {
        loop = null
        AgentLog.running = false
        main.post {
            if (System.currentTimeMillis() >= remoteUntil) { removeView(stopView); stopView = null }
            removeView(confirmView); confirmView = null
        }
    }

    // ---------------------------------------------------------------- remote (MCP) control

    /** Returns null on success, else an error message. Off until the user flips the switch in the app. */
    @Synchronized
    fun startMcp(lan: Boolean, publicBase: String?): String? {
        if (mcp != null) return null
        mcpNote = null
        val s = McpServer(this, 8765, lan, publicBase)
        val err = s.start()
        if (err == null) {
            mcp = s
            if (lan) try {   // keep the Wi-Fi radio awake while the laptop may talk to us
                val wm = applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager
                val mode = if (android.os.Build.VERSION.SDK_INT >= 29) android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    else @Suppress("DEPRECATION") android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "phoneagent:mcp").apply { setReferenceCounted(false); acquire() }
            } catch (_: Exception) {}
        }
        return err
    }

    /** Turns remote control off, hides STOP (unless a local task runs) and denies any pending confirmation. */
    @Synchronized
    fun stopMcp() {
        mcp?.stop()
        mcp = null
        try { wifiLock?.takeIf { it.isHeld }?.release() } catch (_: Exception) {}
        wifiLock = null
        remoteUntil = 0L
        confirmAnswer = false
        confirmLatch?.countDown()
        if (loop == null) main.post { removeView(stopView); stopView = null }
    }

    fun mcpStatus(): String? = mcp?.let {
        if (!it.wifiStillThere()) {
            stopMcp()
            mcpNote = "Wi-Fi was lost or its address changed, so remote control turned itself OFF. Turn it on again."
            return null
        }
        "Remote control is ON, listening on ${it.bindDescription}\n" +
            (it.wifiUrl?.let { u -> "Wi-Fi address (use on laptop): $u\n" } ?: "") +
            "Pairing code: ${it.auth.pairingCode()}"
    }

    fun mcpRevokeAll() { mcp?.auth?.revokeAll() ?: AuthStore(this).revokeAll() }

    /** Called on every authenticated MCP request: keeps the STOP button visible while a client is active. */
    fun noteRemoteActivity() {
        remoteUntil = System.currentTimeMillis() + 120_000
        showStopButton()
        main.postDelayed({
            if (loop == null && System.currentTimeMillis() >= remoteUntil) { removeView(stopView); stopView = null }
        }, 121_000)
    }

    /** Runs one action. Returns null on success or an error message. Call from a background thread. */
    fun execute(a: Action, screen: Screen): String? = when (a.type) {
        "click" -> if (a.index != null && clickIndex(screen, a.index)) null else "click failed (bad index?)"
        "tap" -> if (a.x != null && a.y != null && tap(a.x, a.y)) null else "tap failed"
        "type" -> typeText(screen, a.index, a.text.orEmpty())
        "swipe" ->
            if (a.x != null && a.y != null && a.x2 != null && a.y2 != null && swipe(a.x, a.y, a.x2, a.y2)) null
            else "swipe failed"
        "scroll" -> if (scroll(a.direction.orEmpty())) null else "scroll failed (direction must be up/down/left/right)"
        "back" -> if (back()) null else "back failed"
        "home" -> if (home()) null else "home failed"
        "open_app" -> if (a.app != null && openApp(a.app)) null else "app not found"
        "wait" -> null
        else -> "unknown action type '${a.type}'"
    }

    // ---------------------------------------------------------------- reading the screen

    fun snapshot(): Screen? {
        val root = rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        val out = ArrayList<El>()
        walk(root, 0, out)
        val dm = resources.displayMetrics
        return Screen(pkg, dm.widthPixels, dm.heightPixels, out)
    }

    private fun walk(n: AccessibilityNodeInfo, depth: Int, out: MutableList<El>) {
        if (out.size >= MAX_ELEMENTS || depth > 50) return
        if (n.isVisibleToUser) {
            val password = n.isPassword
            // Never read the contents of password fields.
            val text = if (password) "" else n.text?.toString()?.trim().orEmpty()
            val desc = if (password) "" else n.contentDescription?.toString()?.trim().orEmpty()
            val interesting = n.isClickable || n.isEditable || n.isScrollable || n.isCheckable ||
                text.isNotEmpty() || desc.isNotEmpty() || password
            if (interesting) {
                val r = Rect().also { n.getBoundsInScreen(it) }
                if (r.width() > 0 && r.height() > 0) {
                    val label = (if (text.isNotEmpty()) text else desc).replace('\n', ' ').take(80)
                    val role = n.className?.toString()?.substringAfterLast('.') ?: "View"
                    val idx = out.size + 1
                    val flags = buildList {
                        if (n.isClickable) add("clickable")
                        if (n.isEditable) add("editable")
                        if (n.isScrollable) add("scrollable")
                        if (n.isCheckable) add(if (n.isChecked) "checked" else "unchecked")
                        if (password) add("password-hidden")
                    }
                    val shown = if (password) "(hidden)" else label
                    val line = buildString {
                        append("[$idx] $role")
                        if (shown.isNotEmpty()) append(" \"$shown\"")
                        if (flags.isNotEmpty()) append(' ').append(flags.joinToString(" "))
                        append(" @(${r.centerX()},${r.centerY()})")
                    }
                    out += El(idx, n, r, shown, line, password, n.isEditable)
                }
            }
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            walk(c, depth + 1, out)
        }
    }

    // ---------------------------------------------------------------- actions (call from a background thread)

    fun clickIndex(screen: Screen, index: Int): Boolean {
        val el = screen.elements.firstOrNull { it.index == index } ?: return false
        var n: AccessibilityNodeInfo? = el.node
        var hops = 0
        while (n != null && !n.isClickable && hops < 6) { n = n.parent; hops++ }
        if (n != null && n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        return tap(el.rect.centerX(), el.rect.centerY())
    }

    fun tap(x: Int, y: Int): Boolean {
        val p = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return gesture(p, 60)
    }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 350): Boolean {
        val p = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }
        return gesture(p, durationMs)
    }

    /** direction = which way the CONTENT should move into view ("down" reveals content further down the page). */
    fun scroll(direction: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        val cx = w / 2
        val cy = h / 2
        return when (direction.lowercase()) {
            "down" -> swipe(cx, (h * 0.70).toInt(), cx, (h * 0.30).toInt())
            "up" -> swipe(cx, (h * 0.30).toInt(), cx, (h * 0.70).toInt())
            "right" -> swipe((w * 0.80).toInt(), cy, (w * 0.20).toInt(), cy)
            "left" -> swipe((w * 0.20).toInt(), cy, (w * 0.80).toInt(), cy)
            else -> false
        }
    }

    /** Types into the given editable element (or the focused / first editable one). Never into password fields. */
    fun typeText(screen: Screen, index: Int?, text: String): String? {
        val el: El? = when {
            index != null -> screen.elements.firstOrNull { it.index == index }
            else -> {
                val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (focused != null) {
                    if (focused.isPassword) return "refused: focused field is a password field"
                    screen.elements.firstOrNull { it.node == focused } ?: screen.elements.firstOrNull { it.editable && !it.password }
                } else screen.elements.firstOrNull { it.editable && !it.password }
            }
        }
        if (el == null) return "no editable field found"
        if (el.password || el.node.isPassword) return "refused: password field"
        if (!el.editable) return "element [${el.index}] is not editable"
        el.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return if (el.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) null else "set-text failed"
    }

    fun back(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun home(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    /** Package name of the launcher app best matching [name], or null. */
    fun resolveApp(name: String): String? {
        val pm = packageManager
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(q, 0).map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        val n = name.trim()
        return apps.firstOrNull { it.first.equals(n, true) }?.second
            ?: apps.firstOrNull { it.first.contains(n, true) }?.second
            ?: apps.firstOrNull { n.contains(it.first, true) && it.first.length >= 3 }?.second
    }

    fun openApp(name: String): Boolean {
        val pkg = resolveApp(name) ?: return false
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        startActivity(i)
        return true
    }

    private fun gesture(path: Path, durationMs: Long): Boolean {
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(1)))
            .build()
        val done = CountDownLatch(1)
        var ok = false
        val accepted = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { ok = true; done.countDown() }
            override fun onCancelled(d: GestureDescription?) { done.countDown() }
        }, main)
        if (!accepted) return false
        done.await(5, TimeUnit.SECONDS)
        return ok
    }

    // ---------------------------------------------------------------- overlays

    private fun overlayParams(gravity: Int, y: Int, width: Int = WindowManager.LayoutParams.WRAP_CONTENT) =
        WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { this.gravity = gravity; this.y = y }

    private fun removeView(v: View?) {
        if (v == null) return
        try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(v) } catch (_: Exception) {}
    }

    private fun showStopButton() {
        main.post {
            if (stopView != null) return@post
            val b = Button(this).apply {
                text = "STOP"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#D32F2F"))
                textSize = 14f
                setPadding(32, 8, 32, 8)
                setOnClickListener { stopTask(); stopMcp() }
            }
            (getSystemService(WINDOW_SERVICE) as WindowManager)
                .addView(b, overlayParams(Gravity.TOP or Gravity.END, 220))
            stopView = b
        }
    }

    /** Blocks the calling (background) thread until the user taps Allow/Deny. Times out as Deny after 60 s. */
    fun confirm(message: String): Boolean {
        val latch = CountDownLatch(1)
        confirmAnswer = false
        confirmLatch = latch
        main.post {
            removeView(confirmView)
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#F2202124"))
                setPadding(40, 32, 40, 32)
            }
            box.addView(TextView(this).apply {
                text = "Phone Agent wants to continue.\n\n$message"
                setTextColor(Color.WHITE)
                textSize = 16f
            })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 24, 0, 0) }
            val deny = Button(this).apply {
                text = "Deny"
                setOnClickListener { confirmAnswer = false; latch.countDown() }
            }
            val allow = Button(this).apply {
                text = "Allow"
                setOnClickListener { confirmAnswer = true; latch.countDown() }
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            row.addView(deny, lp)
            row.addView(allow, lp)
            box.addView(row)
            (getSystemService(WINDOW_SERVICE) as WindowManager)
                .addView(box, overlayParams(Gravity.BOTTOM, 120, WindowManager.LayoutParams.MATCH_PARENT))
            confirmView = box
        }
        latch.await(60, TimeUnit.SECONDS)
        val answer = confirmAnswer && latch.count == 0L
        main.post { removeView(confirmView); confirmView = null }
        return answer
    }
}
