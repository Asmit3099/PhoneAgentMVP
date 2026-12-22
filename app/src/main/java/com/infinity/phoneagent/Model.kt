package com.infinity.phoneagent

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/** One numbered, visible element on screen. */
data class El(
    val index: Int,
    val node: AccessibilityNodeInfo,
    val rect: Rect,
    val label: String,
    val line: String,
    val password: Boolean,
    val editable: Boolean,
)

/** A snapshot of the foreground window. */
data class Screen(
    val pkg: String,
    val width: Int,
    val height: Int,
    val elements: List<El>,
) {
    /** The text list that is sent to Claude. */
    fun asText(): String = elements.joinToString("\n") { it.line }
}

/** One action chosen by the model. Unused fields stay null. */
data class Action(
    val type: String,
    val index: Int? = null,
    val x: Int? = null,
    val y: Int? = null,
    val x2: Int? = null,
    val y2: Int? = null,
    val text: String? = null,
    val direction: String? = null,
    val app: String? = null,
    val thought: String = "",
) {
    fun describe(): String = buildString {
        append(type)
        index?.let { append(" [$it]") }
        if (x != null && y != null) append(" ($x,$y)")
        if (x2 != null && y2 != null) append(" -> ($x2,$y2)")
        direction?.let { append(" $it") }
        app?.let { append(" \"$it\"") }
        text?.let { append(" \"$it\"") }
        if (thought.isNotBlank()) append("  — $thought")
    }
}

data class Config(
    val apiKey: String,
    val model: String,
    val maxSteps: Int,
    val goal: String,
)

/** Tiny shared log so MainActivity can show what the agent is doing. */
object AgentLog {
    private val sb = StringBuilder()
    @Volatile var listener: ((String) -> Unit)? = null
    @Volatile var running = false

    @Synchronized fun add(line: String) {
        sb.append(line).append('\n')
        if (sb.length > 20000) sb.delete(0, sb.length - 15000)
        listener?.invoke(sb.toString())
    }

    @Synchronized fun text(): String = sb.toString()
    @Synchronized fun clear() { sb.setLength(0); listener?.invoke("") }
}
