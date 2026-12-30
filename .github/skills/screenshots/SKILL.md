---
name: screenshots
description: Capture OTA phone and desktop screenshots from an emulator or demo data into the session files folder.
---

1. Set `shots` to the absolute session `files/` directory from the session context, then run `mkdir -p "$shots"`. Use demo or test data only and keep screenshots out of the repo.
2. Phone: select an API 36+ emulator (`emulator -list-avds`, then `emulator -avd <name>` in a separate terminal if needed). Run `adb devices`, `adb shell getprop sys.boot_completed`, `./gradlew :app:assembleDebug`, and `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Use `adb -s <serial>` if more than one device is attached.
3. For a festive shot, start the debug app with the ISO date override read by `MainActivity.kt`:

   ```bash
   adb shell am start -S -n com.ota.business/com.example.otaapplication.MainActivity --es festive_date 2027-10-29
   ```

   The date selects the festival and its props in `ui/Festivals.kt` and `ui/FestiveProps.kt`; there is no separate motif switch. Relaunch without `--es festive_date ...` for the normal date. Navigate to the target screen, then run `adb exec-out screencap -p > "$shots/phone.png"`.
4. Desktop: run `desktop/gradlew -p desktop screenshots`, then `mkdir -p "$shots/desktop"` and `cp desktop/build/screenshots/*.png "$shots/desktop/"`. The headless renderer and demo state are in `desktop/src/test/kotlin/com/ota/desktop/Screenshots.kt`; edit the fixture only when the requested state isn't covered.
5. Inspect the captures for the intended state, light styling and private data before sharing.
