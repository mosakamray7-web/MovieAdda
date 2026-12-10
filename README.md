# MovieAdda Android Build

This repository can import the Android source from a ZIP, extract it on GitHub's runner, commit the individual project files to the repository, and build a debug APK. No PC or Android Studio is required.

## Upload the source ZIP
1. Upload the integrated source archive to the repository root.
2. Name it exactly `MovieAdda.zip`.
3. The **Import MovieAdda and Build APK** workflow starts automatically.

The workflow extracts the ZIP, copies the Android project files into the repository, removes the uploaded ZIP, commits the extracted files, and builds the APK in the same run. You do not need to extract the ZIP yourself.

## Download the APK
1. Open the **Actions** tab.
2. Open the latest **Import MovieAdda and Build APK** run.
3. Wait for it to finish successfully.
4. Download **MovieAdda-debug-apk** under Artifacts.

This is a debug APK, not a signed Play Store release.

## Optional TMDB token
If you use TMDB-powered movie/series lists, add a `TMDB_TOKEN` repository secret under **Settings → Secrets and variables → Actions**. Do not commit `local.properties` or API tokens to the repository.

Anime catalogue metadata and stream resolving depend on third-party services and can change or become unavailable. Some embed-only providers may require additional extractors. Only use sources you are authorized to access and distribute.
