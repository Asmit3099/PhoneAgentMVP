package com.infinity.phoneagent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import android.util.Base64

/**
 * OAuth 2.1 state for the MCP server: dynamically registered clients, one-time authorization codes,
 * hashed access/refresh tokens, and the pairing code the user must type on the authorize page.
 * Only SHA-256 hashes of tokens and client secrets are written to disk.
 */
class AuthStore(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("mcp_auth", Context.MODE_PRIVATE)
    private val rnd = SecureRandom()

    data class Client(val id: String, val redirects: List<String>, val secretHash: String?)
    private data class PendingCode(
        val clientId: String, val redirect: String, val challenge: String, val expires: Long,
    )

    private val codes = HashMap<String, PendingCode>()

    // ---------------------------------------------------------------- helpers

    fun randomToken(bytes: Int = 32): String {
        val b = ByteArray(bytes); rnd.nextBytes(b)
        return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    fun sha256Hex(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    fun pkceS256(verifier: String): String =
        Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
        )

    fun constantEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    /** Only Claude's own callback hosts (and localhost for local tools) may receive authorization codes. */
    fun redirectAllowed(u: String): Boolean {
        val uri = try { URI(u) } catch (_: Exception) { return false }
        val host = uri.host?.lowercase() ?: return false
        if (uri.fragment != null) return false
        val claude = host == "claude.ai" || host.endsWith(".claude.ai") ||
            host == "claude.com" || host.endsWith(".claude.com")
        return (uri.scheme == "https" && claude) ||
            (uri.scheme == "http" && (host == "localhost" || host == "127.0.0.1"))
    }

    // ---------------------------------------------------------------- pairing code

    private var pairing = ""
    private var pairingAt = 0L
    private var pairingFails = 0
    private var lockedUntil = 0L

    @Synchronized fun pairingCode(): String {
        if (pairing.isEmpty() || System.currentTimeMillis() - pairingAt > 15 * 60_000) rotatePairing()
        return pairing
    }

    /** Forget the pairing code entirely (server stopped). */
    @Synchronized fun clearPairing() { pairing = ""; pairingAt = 0L; pairingFails = 0; lockedUntil = 0L }

    @Synchronized fun rotatePairing() {
        pairing = "%08d".format(rnd.nextInt(100_000_000))
        pairingAt = System.currentTimeMillis()
        pairingFails = 0
    }

    @Synchronized fun pairingLocked(): Boolean = System.currentTimeMillis() < lockedUntil

    /**
     * Checks what the user typed on the authorize page. 5 wrong tries burn the code AND lock all attempts
     * for 30 s, so a device on the same Wi-Fi can't just keep guessing fresh codes at full speed.
     */
    @Synchronized fun tryPairing(input: String): Boolean {
        if (pairingLocked()) return false
        val cur = pairingCode()
        if (constantEquals(input.trim(), cur)) { rotatePairing(); return true }
        if (++pairingFails >= 5) { rotatePairing(); lockedUntil = System.currentTimeMillis() + 30_000 }
        return false
    }

    // ---------------------------------------------------------------- clients

    @Synchronized fun registerClient(redirects: List<String>, wantSecret: Boolean): Pair<Client, String?> {
        val id = randomToken(16)
        val secret = if (wantSecret) randomToken(24) else null
        val c = Client(id, redirects, secret?.let { sha256Hex(it) })
        val arr = loadArray("clients")
        arr.put(JSONObject().put("id", id).put("r", JSONArray(redirects)).put("s", c.secretHash ?: JSONObject.NULL))
        while (arr.length() > 20) arr.remove(0)
        prefs.edit().putString("clients", arr.toString()).apply()
        return c to secret
    }

    @Synchronized fun client(id: String): Client? {
        val arr = loadArray("clients")
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.getString("id") == id) {
                val r = o.getJSONArray("r")
                return Client(id, (0 until r.length()).map { r.getString(it) }, if (o.isNull("s")) null else o.optString("s").ifEmpty { null })
            }
        }
        return null
    }

    // ---------------------------------------------------------------- authorization codes

    @Synchronized fun newCode(clientId: String, redirect: String, challenge: String): String {
        val code = randomToken(24)
        codes[code] = PendingCode(clientId, redirect, challenge, System.currentTimeMillis() + 5 * 60_000)
        return code
    }

    /** Single use. Returns true only if every binding matches. */
    @Synchronized fun redeemCode(code: String, clientId: String, redirect: String, verifier: String): Boolean {
        val p = codes.remove(code) ?: return false
        if (System.currentTimeMillis() > p.expires) return false
        if (p.clientId != clientId || p.redirect != redirect) return false
        return constantEquals(pkceS256(verifier), p.challenge)
    }

    // ---------------------------------------------------------------- tokens

    @Synchronized fun issueTokens(clientId: String): Triple<String, String, Long> {
        val access = randomToken(); val refresh = randomToken()
        val now = System.currentTimeMillis()
        val o = loadObject("tokens")
        o.put(sha256Hex(access), JSONObject().put("t", "a").put("c", clientId).put("e", now + ACCESS_MS))
        o.put(sha256Hex(refresh), JSONObject().put("t", "r").put("c", clientId).put("e", now + REFRESH_MS))
        saveTokens(o)
        return Triple(access, refresh, ACCESS_MS / 1000)
    }

    @Synchronized fun accessValid(token: String): Boolean {
        val e = loadObject("tokens").optJSONObject(sha256Hex(token)) ?: return false
        return e.getString("t") == "a" && System.currentTimeMillis() < e.getLong("e")
    }

    /** Rotates: the old refresh token is revoked. Returns the new pair or null. */
    @Synchronized fun refresh(refreshToken: String, clientId: String): Triple<String, String, Long>? {
        val o = loadObject("tokens")
        val h = sha256Hex(refreshToken)
        val e = o.optJSONObject(h) ?: return null
        if (e.getString("t") != "r" || e.getString("c") != clientId || System.currentTimeMillis() > e.getLong("e")) return null
        o.remove(h)
        saveTokens(o)
        return issueTokens(clientId)
    }

    @Synchronized fun revokeAll() {
        prefs.edit().remove("tokens").remove("clients").apply()
        codes.clear()
        rotatePairing()
    }

    private fun saveTokens(o: JSONObject) {
        val now = System.currentTimeMillis()
        val keys = o.keys().asSequence().toList()
        keys.filter { o.getJSONObject(it).getLong("e") < now }.forEach { o.remove(it) }
        prefs.edit().putString("tokens", o.toString()).apply()
    }

    private fun loadArray(k: String) = try { JSONArray(prefs.getString(k, "[]")) } catch (_: Exception) { JSONArray() }
    private fun loadObject(k: String) = try { JSONObject(prefs.getString(k, "{}")) } catch (_: Exception) { JSONObject() }

    companion object {
        const val ACCESS_MS = 60 * 60_000L
        const val REFRESH_MS = 30L * 24 * 60 * 60_000L
    }
}
