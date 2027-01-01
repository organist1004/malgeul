# Malgeul (말글)

[한국어 README](README.ko.md)

Dictate into any app and get text back — transcribed by **your own computer**, not a cloud service.

Malgeul is a dictation front end plus a transcription server you run yourself. You speak into the app; the recording travels over your private [Tailscale](https://tailscale.com) network to the Malgeul server on your own computer; the transcribed text comes back and is pasted where you were typing. There is no developer server, no account, and no analytics.

**Platforms:** Android · iOS · iPadOS · macOS

**This repository:** the Android app. The other parts of Malgeul live in their own repositories — [Server](https://github.com/organist1004/malgeul-server) · [iOS · iPadOS](https://github.com/organist1004/malgeul-ios) · [macOS](https://github.com/organist1004/malgeul-macos).

## How it works

1. Start dictation in the app — on Android, a floating microphone button sits over the app you are typing in. Tap it once to start recording (it keeps recording after you lift your finger), and tap again to stop and send. While recording, a long press cancels without sending.
2. The recording is sent over your private Tailscale network to the transcription server running on your own computer. The server listens on port **8000**.
3. The server transcribes the audio locally and returns the text.
4. The text is pasted into the field you were typing in.

Your voice never leaves your own devices: app → your Tailscale network → your computer.

## Platforms and status

| Platform | Status |
| --- | --- |
| Android app | **Released** — v1.0.0 on the [Releases page](https://github.com/organist1004/malgeul/releases/latest) (this repository) |
| iOS · iPadOS app | Source released — v1.1.4 in [malgeul-ios](https://github.com/organist1004/malgeul-ios); App Store release in preparation |
| macOS app | **Released** — v1.0.0 in [malgeul-macos](https://github.com/organist1004/malgeul-macos), signed and notarized |
| Transcription server | Source and installer in [malgeul-server](https://github.com/organist1004/malgeul-server) — runs on macOS today; Windows and Linux versions are planned |

The macOS app lives in the menu bar: press a global shortcut anywhere, speak, and the transcribed text is pasted at the cursor (with Accessibility permission; otherwise it is copied to the clipboard so you can paste it yourself).

## Requirements

- One of the apps above
- A computer that stays on while you dictate, running the Malgeul server — the apps do not transcribe by themselves. The server is macOS-only for now.
- Tailscale installed and signed in with the same account on both the device and the server computer
- Android app: Android 8.0 (API 26) or later

## Quick start

1. **Connect both devices with Tailscale.** Install Tailscale on the device and on the server computer, and sign in with the same account on both.
2. **Install the server.** Download the server install script (`install_malgeul_server.sh`) from the [malgeul-server repository](https://github.com/organist1004/malgeul-server) and run it on the server computer. It checks the prerequisites, lets you pick a transcription model, downloads and verifies the model, registers the server to start automatically at login, and finishes with a self-test that prints your server address.
3. **Enter the server address in the app.** Enter your Mac's Tailscale IP (`100.x.x.x`) or MagicDNS name (`your-mac.tail-xxxx.ts.net`). The app accepts a bare host, `host:port`, `http://host:8000`, or the full URL printed by the install script ending in `/api/v1/transcribe`. If you omit http:// or the port on HTTP, Malgeul automatically uses http:// and port 8000 (and strips `/api/v1/transcribe`, `/api/v1/health`, `/api/v1`, or `/api`). Only Tailscale addresses (`100.64.0.0/10` or `*.ts.net`) are accepted by default.
4. **Grant the permissions the app asks for** (microphone; on Android, the accessibility service that shows the floating button and pastes the result).
5. **Dictate.** Tap into any text field, start recording, speak, and send.

For the full step-by-step walkthrough, see the [server setup guide on organist.kr](https://organist.kr/malgeul/server-setup.html) or the [guide in this repository](docs/server-setup.md).

## Download

- **Android:** get the latest APK from the [Releases page](https://github.com/organist1004/malgeul/releases/latest). Malgeul is distributed directly through GitHub, not the Play Store. When you open the APK, Android may ask you to allow installs from that source, and Play Protect may show a warning because the app does not come from the Play Store. Check that you downloaded it from the official Releases page before installing.
- **iOS · iPadOS:** App Store release in preparation. Source code: [malgeul-ios](https://github.com/organist1004/malgeul-ios).
- **macOS:** v1.0.0 from the [malgeul-macos releases](https://github.com/organist1004/malgeul-macos/releases/tag/v1.0.0-macos) — signed with Developer ID and notarized by Apple.
- **Server:** [malgeul-server](https://github.com/organist1004/malgeul-server).

## Features

- Floating dictation button that follows the text field and hides when the keyboard closes (Android)
- Transcription queue — start the next sentence while the previous one is still being transcribed; nothing is lost
- Transcription history kept in the app
- Waveform indicator while transcription is in progress
- Your own word hints: names and terms you use often, sent with each request so the model spells them the way you do
- Model choice in settings (Turbo by default)
- Send a log from the app when something goes wrong (see [Issues](#issues))

> **Note:** The app lets you choose a transcription model, but only the model you select and download during server installation will work.

## Privacy

- Audio is sent only to the server address you enter, over your own Tailscale network.
- No account, no analytics, no third-party transcription service.
- Transcription history stays on your device.

## Troubleshooting

- **You turn on the quick-settings tile, but the floating button does not appear and Malgeul's settings screen opens instead** → the accessibility service has been turned off. Check Settings → Accessibility → Malgeul and turn it back on.
- **Transcription fails or times out** → check that the server computer is awake, Tailscale is connected on both devices with the same account, and the server address in Malgeul matches the computer's current Tailscale address.
- **The button covers something** → drag it; Malgeul remembers the offset.
- **Names come out spelled wrong** → add them to your word hints in settings. Hints are sent with each transcription request.

## Screenshots

<p><img src="docs/screenshots/malgeul_dictation_public.png" width="32%" alt="Dictation"> <img src="docs/screenshots/malgeul_history_public.jpg" width="32%" alt="History"> <img src="docs/screenshots/malgeul_settings_0811_public.jpg" width="32%" alt="Settings"></p>

## Support

Malgeul is free. If it saves you time, you can support development with a voluntary PayPal donation — scan the QR code:

<img src="assets/paypal-qr.png" width="180" alt="PayPal donation QR">

## License

MIT · Donationware. Malgeul is free to use; donations are voluntary. See [LICENSE](LICENSE).

## Issues

There are two ways to send a log or report a problem:

1. **Telegram log bot (fastest)** — open [@sulhee_log_bot](https://t.me/sulhee_log_bot), tap **Start**, then share the log from the app (History tab → Send log). Logs sent this way reach the developer directly, so they can be checked quickly.
2. **GitHub Issues** — you can also [open an issue](https://github.com/organist1004/malgeul/issues). If you can, attach a log from the app (History tab → Send log) — it helps more than a description alone.
