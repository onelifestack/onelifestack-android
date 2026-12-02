# OneLifeStack for Android

The OneLifeStack Android app (Kotlin, Jetpack Compose): your screen time across your devices and wellbeing reminders,
end-to-end encrypted. The phone counts its own app use, and syncs it with your other devices in batches only they can
read; reminders show on the device you are using.

- Package `com.onelifestack.app`, Android 8.0 (API 26) and up.
- Build: `./gradlew testDebugUnitTest lint assembleRelease` (JDK 21). Instrumented tests: `./gradlew connectedDebugAndroidTest`.
- Status: [STATUS.md](STATUS.md). Security problems: [SECURITY.md](SECURITY.md), never a public issue.

Not yet on Google Play. The source is public so you can see what the app does with your data; it is not open source
(see [LICENSE](LICENSE)).
