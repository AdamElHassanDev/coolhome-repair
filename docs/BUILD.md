# Build / install

JDK17–21 and Android SDK platform/build-tools36 are required. Set JAVA_HOME and ANDROID_HOME, then create local.properties with sdk.dir. The project uses Gradle wrapper8.14.3, Android plugin8.13.2 and OkHttp4.12.0.

For a fresh source archive, use `tools/import-oem-config.sh` with the original app installed on an authorized ADB phone, or run `tools/extract-auth-config.py` against an original base APK. This imports only public client configuration and never official private storage/session files. The generated asset is deliberately absent from the archive.

Run `tools/build-companion.sh`; install `deliverables/coolhome-repair.apk` with `adb install --no-incremental -r`. The local Gradle debug key must be retained for future compatible updates; signing identity cannot be inherited from the official application. The app’s package differs from official, so it does not overwrite official storage/configuration.

Run the three tools/test-*.sh scripts for JVM checks. Instrumentation requires installing the test APK and invoking android.test.InstrumentationTestRunner. Default tests are synthetic except for a guarded optional method; the live read-only method requires the explicit instrumentation.allowLive flag and a previously authenticated app session. See README for exact commands.

The private configuration-backup deliverable is not included inside the source ZIP. Research APKs, account snapshots, generated OEM configuration, credentials, session tokens and signing keys are excluded from that ZIP.
