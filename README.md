# PhoneAgentMVP

A small Android phone agent (Kotlin, package `com.infinity.phoneagent`, minSdk 26, targetSdk 35).
An Accessibility Service reads the screen as a numbered list, and a loop asks Claude for one JSON action per step
(click, tap, type, swipe, scroll, back, home, open_app, wait, done) until it finishes or hits the step limit.

## Build

```
gradlew.bat assembleDebug
```
Output: `app/build/outputs/apk/debug/app-debug.apk`. Needs JDK 17 and the Android SDK (platform 35, build-tools 36.0.0);
`local.properties` points at the SDK (edit `sdk.dir` for your machine).

## Install and set up

1. Install the APK (`adb install -r app/build/outputs/apk/debug/app-debug.apk`, or copy it to the phone and open it).
2. **Allow restricted settings** (Android 13+ for sideloaded apps): Settings > Apps > Phone Agent > three-dot menu
   (top right) > *Allow restricted settings*. If the menu is missing, first try to turn the service on once (step 3), get the
   "restricted setting" prompt, then come back to this menu.
3. Settings > Accessibility > Installed/Downloaded apps > **Phone Agent** > turn on.
4. Open Phone Agent, paste your Anthropic API key (stored in the app's private SharedPreferences, unencrypted),
   check the model id (default `claude-opus-5-6`, editable) and step limit (default 15).
5. Type a goal and tap **Start task**. A red **STOP** button floats on screen while it runs.

## Safety behaviour

- Before each click/tap/type, the target label, nearby labels and typed text are checked for words like pay, buy, order,
  send, transfer, delete, password, OTP, UPI, confirm (and Hindi equivalents). On a match an Allow/Deny overlay pauses the
  task; Deny or a 60 s timeout ends it.
- Banking/UPI/wallet/password-manager apps (Google Pay, PhonePe, Paytm, BHIM, YONO SBI, ICICI, HDFC, Axis, Kotak,
  Google Wallet, Bitwarden, 1Password) are never read or acted in: if one is in the foreground the task stops and nothing is
  sent to Claude; opening one is refused.
- Password field contents are never read, and the agent never types into password fields.
- Screen text is sent to Claude marked as untrusted data, not instructions.

Screen text from other apps is sent to the Anthropic API while a task runs. Only use it with a key and goals you are comfortable with.
This is an MVP: untested on a real device.
