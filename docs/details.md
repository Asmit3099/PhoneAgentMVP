# PhoneAgentMVP

A small Android phone agent (Kotlin, package `com.infinity.phoneagent`, minSdk 26, targetSdk 35). An Accessibility Service reads
the screen as a numbered list and can click, tap, type, swipe, scroll, press Back/Home and open apps. It can be driven two ways:

1. **Built-in agent (optional, needs an Anthropic API key):** type a goal in the app; a loop asks Claude for one JSON action per step.
2. **Remote control over MCP (v0.2, no API key):** the app runs an MCP server on the phone, and you chat with Claude, which calls the phone's tools.

## Build

```
gradlew.bat assembleDebug
```
Output: `app/build/outputs/apk/debug/app-debug.apk`. Needs JDK 17 and the Android SDK (platform 35, build-tools 36.0.0);
`local.properties` (not committed) points at the SDK.

## Install and set up

1. Install the APK.
2. **Allow restricted settings** (Android 13+ for sideloaded apps): Settings > Apps > Phone Agent > three-dot menu > *Allow restricted settings*.
   If the menu is missing, try turning the service on once, accept the restriction prompt, then come back to this menu.
3. Settings > Accessibility > Phone Agent > turn on.
4. For the built-in agent only: paste your Anthropic API key (private SharedPreferences, unencrypted), check the model id and step limit.
   For remote control no key is needed.

## Remote control (MCP)

The **Remote control server** switch in the app is **off by default**. Closing the app (Back, or swiping it out of recents) turns it off, and so does opening the app fresh; Home leaves it running so Claude can drive other apps. The switch and status text always follow the real server state. Turning it on starts an
HTTP server on port 8765, bound to `127.0.0.1` only by default. **v0.4 Wi-Fi mode:** tick "Listen on Wi-Fi" and the server binds to the phone's Wi-Fi IPv4 address only (not mobile data/hotspot); the app shows `http://<phone-ip>:8765/mcp`. Same pairing code, switch and safety gate. Traffic on the LAN is plain http, so use a network you trust.

Tools exposed at `POST /mcp`: `read_screen`, `click`, `tap`, `type_text`, `swipe`, `scroll`, `back`, `home`, `open_app`, `wait`.
Actions return the new screen, so Claude rarely needs a separate `read_screen`.

### How authentication works

Claude custom connectors sign in with OAuth, so the server is a small OAuth 2.1 authorization server. The server's address alone gives no access:

- `/mcp` returns `401` plus a `WWW-Authenticate` pointer to `/.well-known/oauth-protected-resource` unless the request has a valid bearer token.
- Claude registers itself (`POST /register`, dynamic client registration). Redirect URIs are limited to `claude.ai` / `claude.com`
  (and `localhost` for local tools), so authorization codes can't be sent anywhere else.
- Claude opens `/authorize` in your browser (PKCE S256 required). The page asks for the **8-digit pairing code shown in the app** on the phone.
  The code is random, valid 15 minutes, burned after one successful use, and replaced after 5 wrong tries. Anyone who finds the address
  still can't connect without it, and without seeing the phone screen they can't know it.
- After the right code, Claude exchanges the one-time authorization code (+ PKCE verifier) at `/token` for an access token (1 hour) and a rotating refresh token (30 days).
  Only SHA-256 hashes of tokens are stored on the phone. **Revoke all connected apps** in the app deletes every token and client.

### Safety on top of auth (same gate as the built-in agent)

- Clicks/taps/typing near words like pay, buy, order, send, transfer, delete, password, OTP, UPI, confirm (and Hindi equivalents) show an **Allow/Deny overlay on the phone**;
  Deny or a 60 s timeout refuses the action and tells Claude not to retry.
- Google Pay, PhonePe, Paytm, BHIM, YONO SBI, ICICI, HDFC, Axis, Kotak, Google Wallet, Bitwarden and 1Password are never read or acted in
  (only Home/Back, to leave them), and their screens are never returned.
- Password field contents are never read and nothing is typed into password fields.
- A red **STOP** button floats on screen while a client is active (and while the built-in agent runs). Pressing it turns the remote server off.
- Screen text is returned wrapped as untrusted data.

### The tunnel step (not set up yet)

Claude's servers must reach the phone, so a tunnel is needed that gives it a public **https** URL. It was deliberately left out of this build. Needs:

1. A tunnel tool that forwards `https://<public-host>` to `http://127.0.0.1:8765` (run on the phone, e.g. in Termux, so loopback binding is enough;
   or on another device with "Also listen on Wi-Fi" ticked). This will need an account or login for most tunnel services, which you create.
2. Type that public URL into the app's "Public https URL" field **before** turning the switch on. It is used as the OAuth issuer / resource URL.
   (If left empty, the URL is derived from the request's `Host` and `X-Forwarded-Proto` headers.)
3. In Claude: Settings > Connectors > Add custom connector, URL `https://<public-host>/mcp`. Complete the sign-in page with the pairing code.
4. Prefer a tunnel with an extra access layer if available, and leave the switch off when you're not using it.

Status: v0.4 was tested on a real phone over Wi-Fi from a laptop for sign-in (pairing code, token) and `initialize` / `tools/list`. Not tested yet (and v0.5 itself is untested on a phone): Claude's own connector flow, tunnels, or the action tools end to end.

v0.5 hardening: public (no-secret) OAuth clients now work (Claude Code); 5 wrong pairing codes lock sign-in for 30 s; idle connections time out after 5 s; Wi-Fi mode turns itself off if the Wi-Fi address changes or is lost, and holds a Wi-Fi lock while on.

## Built-in agent safety

Same gate as above. Screen text from other apps is sent to the Anthropic API while a built-in task runs.

## Using Claude Code on a laptop over Wi-Fi (v0.6)
Claude Code refuses to send OAuth credentials to a plain-http, non-localhost token endpoint, so the laptop talks to a local forwarder:

1. Phone: tick "Listen on Wi-Fi", switch on; note the Wi-Fi address and pairing code.
2. Laptop: `python tools/phone_forwarder.py <phone-ip>` (listens on 127.0.0.1:8765 only, passes requests through unchanged, Ctrl+C to stop).
3. One time: `claude mcp add --transport http --scope user phone-agent http://localhost:8765/mcp`
4. In Claude Code run `/mcp`, pick phone-agent, sign in, type the pairing code from the phone.
The phone builds its OAuth URLs from the request's Host (or X-Forwarded-Host), so they point at `localhost` when it is reached through the forwarder.
