# MovieAdda Android App

MovieAdda is a Kotlin + Jetpack Compose Android app.

## Build APK with GitHub Actions
1. Upload this project to your GitHub repository.
2. Open **Actions** → **Build MovieAdda APK** → **Run workflow**.
3. Download the `MovieAdda-debug-apk` artifact from the completed run.

The workflow installs Gradle 8.9 and builds `:app:assembleDebug`. A Gradle wrapper is not required.

## API configuration
- Anime catalogue metadata is loaded from AniList.
- Anime episode lists and direct/clock stream links are resolved through the AllAnime-compatible provider implementation in `AnimeStreaming.kt`.
- The resolver currently supports direct media URLs and AllAnime clock links. Embed sources that require a separate host-specific extractor are skipped and may not play.
- TMDB is optional. If needed, add a `TMDB_TOKEN` repository secret in GitHub Settings → Secrets and variables → Actions. The token is read from the environment during the build and is not stored in the source archive.

## Notes
Third-party services may change, block requests, or be unavailable. Only use streams and services for which you have appropriate viewing/distribution rights.
