package com.infinity.phoneagent

sealed class Verdict {
    object Allow : Verdict()
    data class Ask(val why: String) : Verdict()
    data class Block(val why: String) : Verdict()
}

/** Local, model-independent checks that run before every action. */
object SafetyGate {

    /** Apps the agent must never read or act in (package name or prefix -> display name). */
    private val blockedApps = listOf(
        "com.google.android.apps.nbu.paisa.user" to "Google Pay",
        "com.phonepe.app" to "PhonePe",
        "net.one97.paytm" to "Paytm",
        "in.org.npci.upiapp" to "BHIM",
        "com.sbi.lotusintouch" to "YONO SBI",
        "com.sbi.SBIFreedomPlus" to "YONO SBI",
        "com.csam.icici.bank.imobile" to "ICICI iMobile",
        "com.icicibank" to "ICICI",
        "com.snapwork.hdfc" to "HDFC Bank",
        "com.hdfcbank" to "HDFC Bank",
        "com.axis.mobile" to "Axis Bank",
        "com.msf.kbank.mobile" to "Kotak",
        "com.kotak" to "Kotak",
        "com.google.android.apps.walletnfcrel" to "Google Wallet",
        "com.x8bit.bitwarden" to "Bitwarden",
        "com.bitwarden" to "Bitwarden",
        "com.agilebits.onepassword" to "1Password",
        "com.onepassword" to "1Password",
    )

    fun blockedAppName(pkg: String): String? =
        blockedApps.firstOrNull { pkg == it.first || pkg.startsWith(it.first + ".") }?.second

    // English: whole-word prefixes. Hindi: plain substrings (word boundaries are unreliable there).
    private val english = Regex(
        "\\b(pay\\w*|buy\\w*|purchase\\w*|order\\w*|send\\w*|transfer\\w*|delete\\w*|" +
            "password\\w*|otp|upi|confirm\\w*|checkout)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val hindi = listOf(
        "भुगतान", "पेमेंट", "पे ", "खरीद", "ऑर्डर", "आर्डर", "भेज", "ट्रांसफर", "ट्रान्सफर",
        "हटा", "डिलीट", "मिटा", "पासवर्ड", "ओटीपी", "यूपीआई", "यू.पी.आई", "पुष्टि", "कन्फर्म", "कंफर्म",
    )

    private fun sensitiveWord(s: String): String? {
        english.find(s)?.let { return it.value }
        return hindi.firstOrNull { s.contains(it) }?.trim()
    }

    fun check(a: Action, screen: Screen, resolveApp: (String) -> String?): Verdict {
        when (a.type) {
            "open_app" -> {
                val pkg = a.app?.let(resolveApp) ?: return Verdict.Allow
                blockedAppName(pkg)?.let { return Verdict.Block("Refusing to open $it (banking/wallet/password app).") }
                return Verdict.Allow
            }
            "click", "tap", "type" -> Unit
            else -> return Verdict.Allow
        }

        val target: El? = when {
            a.index != null -> screen.elements.firstOrNull { it.index == a.index }
            a.x != null && a.y != null ->
                screen.elements.filter { it.rect.contains(a.x, a.y) }.minByOrNull { it.rect.width() * it.rect.height() }
            a.type == "type" -> screen.elements.firstOrNull { it.editable && !it.password }
            else -> null
        }

        // The words checked: the thing being touched, what's being typed, and labels close to the target.
        val parts = ArrayList<String>()
        target?.let { t ->
            parts += t.label
            screen.elements.forEach { e ->
                if (e !== t && e.label.isNotBlank()) {
                    val dy = Math.abs(e.rect.centerY() - t.rect.centerY())
                    val dx = Math.abs(e.rect.centerX() - t.rect.centerX())
                    if (dy <= 200 && dx <= 600) parts += e.label
                }
            }
        }
        a.text?.let { parts += it }
        val hit = parts.firstNotNullOfOrNull { sensitiveWord(it) } ?: return Verdict.Allow
        return Verdict.Ask("\"$hit\" appears near this action:\n${a.describe()}")
    }
}
