# MovieAdda Android Build

This repository is prepared for cloud APK builds using GitHub Actions. No PC or Android Studio is required.

## Add the source project

Upload the complete MovieAdda Android project ZIP to this repository and name it exactly:

`MovieAdda.zip`

The ZIP must contain an Android Gradle project with a `gradlew` file, Gradle build files, and the app module. Alternatively, upload the extracted project with `gradlew` at the repository root.

## Build and download

1. Open the **Actions** tab.
2. Select **Build MovieAdda APK**.
3. Tap **Run workflow** (or push the source ZIP to trigger it).
4. Wait for the workflow to finish successfully.
5. Open the completed run and download **MovieAdda-debug-apk** under Artifacts.

The workflow currently builds a debug APK. It does not create a signed release APK.
