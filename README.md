# MovieAdda Android Build

This repository builds the MovieAdda Android app in GitHub Actions. You can do the workflow from an Android phone; no PC or Android Studio is required.

## Upload the updated source
Upload the updated project archive from this chat to the repository root and name it exactly `MovieAdda.zip`.

The ZIP contains the Kotlin Android project, anime episode/stream resolver, Gradle build files, and the APK workflow. It does not need a `gradlew` wrapper because Actions installs Gradle 8.9.

## Build and download
1. Open the **Actions** tab.
2. Select **Build MovieAdda APK**.
3. Tap **Run workflow** (or let the upload trigger it).
4. Wait for the run to finish.
5. Open the completed run and download **MovieAdda-debug-apk** under Artifacts.

The workflow creates a debug APK, not a signed Play Store release.

## Optional TMDB token
TMDB is optional. If you want TMDB-powered movie/series lists, add a `TMDB_TOKEN` repository secret under **Settings → Secrets and variables → Actions**. Do not commit `local.properties` or API tokens to the repository.

Anime catalogue metadata comes from AniList. Anime episode/stream resolution uses the AllAnime-compatible implementation in the source. Direct media and AllAnime clock links are supported; embed-only hosts requiring separate extractors may not play. Third-party endpoints can change or be unavailable. Only use sources you have rights to access and distribute.
