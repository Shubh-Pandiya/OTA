---
name: release
description: Prepare, publish, and verify a phone or desktop OTA release.
---

1. Start at current `origin/main`. Use the personal GitHub account for Git and `gh` (`gh api user --jq .login` must print `Shubh-Pandiya`). Pick a higher numeric `X.Y.Z`. Let the script bump `otaAndroidVersion` in root `gradle.properties` or `otaDesktopVersion` in `desktop/gradle.properties`.
2. Add `X.Y.Z` and one or more plain-language `- ` bullets at the top of `app/src/main/assets/whats_new.txt` (phone) or `desktop/src/main/resources/whats_new.txt` (desktop). Add the matching `app/release-notes/X.Y.Z.md` or `desktop/release-notes/X.Y.Z.md`. Leave unrelated changes out of the release worktree.
3. Run `scripts/release.sh phone X.Y.Z --dry-run` or `scripts/release.sh desktop X.Y.Z --dry-run`. This tests the proposed Gradle version without changing tracked files; it prints the expected assets. No new CI run or release exists to watch in dry-run mode.
4. Once authorized to publish, run the same command without `--dry-run`. It rebases from `main`, commits the bump and notes, atomically pushes `main` and `phone-vX.Y.Z` or `desktop-vX.Y.Z`, finds the tagged run in `.github/workflows/android.yml` or `.github/workflows/desktop.yml`, and runs `gh run watch RUN_ID --exit-status`. Don't use `android-vX.Y.Z` for the current phone app; that is the legacy move bridge.
5. Confirm the printed assets: phone `OTA-Business-X.Y.Z.apk`; desktop `OTA-Business-X.Y.Z.msi`, `OTA-Business-Setup-X.Y.Z.exe`, `OTA-Business-X.Y.Z-mac-arm64.dmg`; both `SHA256SUMS.txt`. To verify the downloaded bytes, set `tag` to the exact release tag, then run:

   ```bash
   assets_dir=$(mktemp -d)
   gh release download "$tag" --dir "$assets_dir"
   (cd "$assets_dir" && shasum -a 256 -c SHA256SUMS.txt)
   ```

   For phone releases, CI appends `<!-- ota-min-sdk: N -->` to the GitHub release notes using the APK's actual minimum SDK. The in-app updater reads this marker; do not remove or edit it.

6. If publishing fails after a push, inspect `gh run list --branch "$tag"` and `gh release view "$tag"` before retrying. Don't move or overwrite an existing release tag.
