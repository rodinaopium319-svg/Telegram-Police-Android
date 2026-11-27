# Telegram Police (Android)

Android APK version of Telegram Police - a minimal Telegram client with the dark glass look of the Windows version.

- Sign in with your phone number (Telegram code / 2-step password supported)
- Chat list with your profile on top
- Dark translucent glass theme over a background image you pick (Background button)
- Text messages, sent and received
- Swipe a message left or right to reply; long-press for Reply / Pin reply (quotes every message until unpinned)
- Log out from the top bar to sign in with another number
- In groups, the sender's name (or @username, or phone number) shows small above each incoming message

First run asks for your API ID and API hash from https://my.telegram.org (entered once, stored only on your device).

## Build

GitHub Actions (`build-android` workflow) compiles TDLib for Android (arm64-v8a, armeabi-v7a) with the official TDLib build scripts, then builds the APK and publishes it to the `latest` release. TDLib is cached between builds, so later builds are much faster.
