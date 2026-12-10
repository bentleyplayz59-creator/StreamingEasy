# Streaming Easy

Streaming Easy is an Android Twitch streaming app for single-device gameplay streaming.

## Features

- Screen capture through Android MediaProjection.
- Microphone and eligible game/media playback audio mixed into one stream.
- H.264 video and AAC audio encoded for Twitch RTMP.
- Twitch stream key encrypted on-device with Android Keystore.
- Floating Sound Alerts controls, stream controls, microphone mute, and a viewer-only break screen.
- Hide or show the Sound Alerts overlay without moving or unloading its browser source; the preference is saved.
- Each user supplies their own Sound Alerts browser-source URL in the app. The URL is stored in local app preferences and is not included in this repository or APK.

## Sound Alerts setup

1. Open your own Sound Alerts dashboard and copy your browser-source URL.
2. In Streaming Easy, choose **Set Sound Alerts browser-source URL**.
3. Paste the URL and save it.
4. Open **Sound Alerts & overlay controls**, then enable the browser source.

The app accepts HTTPS URLs only. Each installation stores its own URL locally.

## Audio capture limitations

Android playback capture requires user-approved MediaProjection access. A game must use a capturable audio usage and allow playback capture. Some apps and games intentionally disallow capture; Streaming Easy cannot override those restrictions. Microphone capture is separate.

## Twitch connection

The connection screen stores the RTMP server and encrypted stream key. The app constructs the RTMP publish URL in memory when streaming starts. Never log, commit, or display the stream key.

## Build

GitHub Actions builds a release APK. If signing secrets are configured, the release uses that keystore; otherwise the CI build uses the standard debug signing key. The workflow uploads only the APK artifact and does not publish diagnostic logs or ZIP files.
