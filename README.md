# Living Launcher

Custom home screen for a Philips Android TV (Android 11).

- **Inputs row**: each HDMI port shows the name of the device announced over HDMI-CEC (or a custom name); ports with nothing connected are dimmed.
- **Apps row**: Leanback apps with banners, favorites first, hideable. Last tile = settings (press MENU on it for launcher options).
- **Background**: slideshow from a shared Google Photos album link and/or images in `/sdcard/Android/data/ar.living.launcher/files/photos/`.
- **Idle mode**: after N minutes the UI fades out leaving photos and a large clock.
- Also ships a screensaver (`PhotoDream`) with the same photos.

Press **MENU** (or hold OK) on any card for options: rename, force state (auto / always on / always dimmed), hide.

## Build & install

```powershell
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Set the album from a PC:

```powershell
adb shell am start -n ar.living.launcher/.MainActivity --es album "https://photos.app.goo.gl/..."
```

Config lives in `/sdcard/Android/data/ar.living.launcher/files/config.json`.
