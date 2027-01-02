# Malgeul (말글)

Dictate into any Android app with a floating microphone button — transcribed by
**your own computer**, not a cloud service.

[한국어 README](README.ko.md)

> **Beta:** Malgeul 0.8 is a public beta. Expect rough edges, and please report
> problems through GitHub Issues.

## How it works

1. A floating microphone button appears over the app you are typing in.
2. Tap the button to start recording — it keeps recording after you lift
   your finger. Tap again to stop and send. (While recording, a long
   press cancels without sending.)
3. The recording is sent over your private [Tailscale](https://tailscale.com)
   network to a transcription server running on your own Mac.
4. The transcribed text is pasted into the focused text field.

Your voice never leaves your own devices: phone → your Tailscale network →
your computer. There is no developer server, no account, and no analytics.

## Requirements

- Android 8.0 (API 26) or later
- A Mac that stays on while you dictate — the phone does not transcribe by
  itself. The server is macOS-only for now; Windows and Linux are not yet
  supported.
- Tailscale installed and signed in with the same account on both the phone
  and the Mac

See the [server setup guide](docs/server-setup.md) before installing.

## Download

Get the latest APK from the
[Releases page](https://github.com/organist1004/malgeul/releases/latest).

Malgeul is distributed directly through GitHub, not the Play Store. When you
open the APK, Android may ask you to allow installs from that source, and Play
Protect may show a warning because the app does not come from the Play Store.
Check that you downloaded it from the official Releases page before installing.

## First setup

1. Set up the server on your Mac ([guide](docs/server-setup.md)).
2. Open Malgeul and enter your server address — your Mac's Tailscale address
   (`100.x.x.x`) or its MagicDNS name (`*.ts.net`). Only tailnet addresses are
   accepted, by design.
3. Grant the microphone permission and enable the Malgeul accessibility
   service. The accessibility service is what shows the floating button and
   pastes the result into other apps.
   - If Android blocks the accessibility toggle with a "restricted setting"
     message, open the app info page for Malgeul, use the menu to allow
     restricted settings, then enable the service again.
4. Tap into any text field, tap the floating button to start recording,
   speak, then tap the button again to stop and send.

## Features

- Floating dictation button that follows the text field and hides when the
  keyboard closes
- Transcription queue — start the next sentence while the previous one is
  still being transcribed; nothing is lost
- Transcription history kept in the app
- Waveform indicator while transcription is in progress
- Your own word hints: names and terms you use often, sent with each request
  so the model spells them the way you do
- Model choice in settings (Turbo by default)

> **Note:** The app lets you choose a transcription model, but only the model
> you select and download during server installation will work.

## Privacy

- Audio is sent only to the server address you enter, over your own Tailscale
  network.
- No account, no analytics, no third-party transcription service.
- Transcription history stays on your phone.

## Troubleshooting

- **You turn on the quick-settings tile, but the floating button does not
  appear and Malgeul's settings screen opens instead** → the accessibility
  service has been turned off. Check Settings → Accessibility → Malgeul and
  turn it back on.
- **Transcription fails or times out** → check that the Mac is awake, Tailscale
  is connected on both devices with the same account, and the server address
  in Malgeul matches the Mac's current Tailscale address.
- **The button covers something** → drag it; Malgeul remembers the offset.

## Screenshots

<p><img src="docs/screenshots/malgeul_dictation_public.png" width="32%" alt="Dictation"> <img src="docs/screenshots/malgeul_history_public.jpg" width="32%" alt="History"> <img src="docs/screenshots/malgeul_settings_0811_public.jpg" width="32%" alt="Settings"></p>

## Support

Malgeul is free. If it saves you time, you can support development with a
voluntary PayPal donation — scan the QR code:

<img src="assets/paypal-qr.png" width="180" alt="PayPal donation QR">

## License

MIT. See [LICENSE](LICENSE).

## Issues

There are two ways to send a log or report a problem:

1. **Telegram log bot (fastest)** — open
   [@sulhee_log_bot](https://t.me/sulhee_log_bot), tap **Start**, then share
   the log from the app (History tab → Send log). Logs sent this way reach
   the developer directly, so they can be checked quickly.
2. **GitHub Issues** — you can also
   [open an issue](https://github.com/organist1004/malgeul/issues).
   If you can, attach a log from the app (History tab → Send log) — it helps
   more than a description alone.
