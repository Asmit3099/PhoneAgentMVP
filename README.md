# Phone Agent

Let Claude operate an Android phone, with a safety gate that the model cannot switch off.

An Android Accessibility Service turns the screen into a numbered list. The model picks one action, the app checks it, and the phone carries it out. It works in two ways:

- **Remote control over MCP.** The app runs an MCP server on the phone, and Claude calls its tools.
- **Built-in agent.** Type a goal in the app. A loop asks Claude for one JSON action per step. This needs an Anthropic API key.

> Status: working prototype, not a product. See [Limits](#limits).

## How it works

```mermaid
flowchart LR
    C[Claude] -->|MCP + OAuth token| S[MCP server on the phone]
    G[Built-in agent loop] --> SG
    S --> SG{Safety gate}
    SG -->|allowed| A[Accessibility Service]
    SG -->|sensitive| O[Allow or Deny on the phone]
    SG -->|bank or wallet app| X[Blocked]
    O -->|allow| A
    A -->|new screen as a numbered list| C
```

Tools: `read_screen`, `click`, `tap`, `type_text`, `swipe`, `scroll`, `back`, `home`, `open_app`, `wait`.

## Design decisions

**The safety gate is plain code, not a prompt.** Every action from either mode goes through `SafetyGate.kt`. Actions near words such as pay, send, delete or OTP, in English or Hindi, need a tap on Allow on the phone. Listed banking, wallet and password apps are never read or controlled. No prompt can turn it off.

**Screen text is untrusted.** Any app or web page can show text that looks like an instruction. Screen content is wrapped and labelled as data, and the gate still applies if the model is fooled.

**Knowing the address is not enough.** The server is a small OAuth 2.1 authorization server with PKCE. Sign-in needs a one-time code shown on the phone, and only hashes of tokens are stored. The server is off by default.

**Text instead of screenshots.** A numbered list of elements is sent to the model, so it can click item 7 instead of guessing at coordinates.

## Run it

Needs JDK 17 and the Android SDK (platform 35).

```
gradlew.bat assembleDebug
```

Install `app/build/outputs/apk/debug/app-debug.apk`, then turn on the service under Settings > Accessibility > Phone Agent. On Android 13 and later, first choose "Allow restricted settings" in the app's info page.

To connect Claude Code on a laptop over Wi-Fi:

1. In the app, tick "Listen on Wi-Fi" and switch the server on.
2. Run `python tools/phone_forwarder.py <phone-ip>`.
3. Run `claude mcp add --transport http --scope user phone-agent http://localhost:8765/mcp`.
4. In Claude Code, run `/mcp`, choose phone-agent, and enter the pairing code from the phone.

Full setup and sign-in details: [docs/details.md](docs/details.md).

## Limits

- The gate matches words. It can ask too often, and it can miss a risky button with an unusual label.
- Apps that hide their content from accessibility services cannot be read.
- Wi-Fi mode uses plain HTTP on the local network. Use a network you trust.
- The API key for the built-in agent is stored unencrypted in the app's private storage.
- Sign-in over Wi-Fi was tested on a real phone. The action tools have not been tested end to end in a structured way, and there are no automated tests yet.

## Built with

Kotlin, Android Accessibility Service, Model Context Protocol, Anthropic Java SDK, Python for the laptop tools. Developed with Claude Code.
