# Nightpane

Nightpane gives one Android app a dark view using live color inversion. Drag the preview divider in Nightpane to compare the original and filtered scene.

## Install

Open [Nightpane-1.4.1.apk](Nightpane-1.4.1.apk) from the project root on your Android device. If prompted, allow that browser or file manager to install the app. The release APK includes an Android signing lineage to support updating an earlier Nightpane installation. [Android’s website installation guide](https://developer.android.com/distribute/marketing-tools/alternative-distribution#user-opt-in)

### Verify the download

SHA-256 for the release-signed Nightpane 1.4.1 APK (version code 17)

```text
cb20a0f69410e36c8cdc842c3dc104e9c97189744af4834c1adb710d62297144
```

**VirusTotal scan (November 29, 2026).** [0 of 65 security vendors flagged this APK](https://www.virustotal.com/gui/file/cb20a0f69410e36c8cdc842c3dc104e9c97189744af4834c1adb710d62297144).

If you prefer to inspect the code and compile your own APK, follow [Build from source](#build-from-source).

## Single app

This mode requires Android single-app screen sharing, introduced in Android 14 QPR2. Nightpane processes shared frames on the phone without recording or uploading them.

1. Tap **Choose app**, select **A single app** in Android’s sharing prompt, and pick the app to filter.
2. Nightpane briefly opens to verify the share, then returns to the app. If Nightpane asks you to open it once, switch back to it and then return to the shared app.
3. If Android needs separate overlay access, tap **Allow display over apps**, enable Nightpane in Settings, and return. Nightpane opens the picker automatically.

The filter uses Android’s luminance inversion matrix and dims the screen behind the overlay to reduce bright backgrounds showing through. [Android’s inversion matrix](https://github.com/aosp-mirror/platform_frameworks_base/blob/android16-release/services/core/java/com/android/server/display/color/ColorDisplayService.java#L142-L153) [Android’s dim-behind flag](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#FLAG_DIM_BEHIND)

You can switch away and return while the share is active. Removing the selected app from Recents ends its share. **End share** stops it manually. Android asks for consent for each new share and can end an active share when the phone locks. [Android screen-sharing rules](https://developer.android.com/media/grow/media-projection#user-consent)

Choose **⋮ → Add Quick Settings tile** for direct access. The tile opens the picker when idle and pauses or resumes the filter during a share.

The filter follows the selected app in a matching full-screen layout. Android excludes protected content from the share.

## Entire screen

Choose **⋮ → Entire screen** and turn on Android’s **Color inversion**. If your phone opens the Accessibility menu, look there or search Settings for **Color inversion**. Enable Android’s **Color inversion shortcut** for quick access. [Android Color inversion help](https://support.google.com/accessibility/android/answer/6151800)

Android inverts all colors in this mode, including photos and videos. An existing single-app filter is suspended while system inversion is on and returns to its prior state when you turn it off, while the share is still active.

## Build from source

On Windows, use JDK 17 or newer on `PATH`, Android SDK Platform 36, and Android SDK Build Tools 36.1.0. Run `.\build.ps1` from this directory. Pass `-AndroidSdk` if your SDK lives outside the default location.

The script creates `Nightpane-local.apk` for testing and generates a local signing key in `.build\debug.jks` on the first build. Android requires a compatible signing key to install an update over an existing version. [Android app signing](https://developer.android.com/studio/publish/app-signing)

Release maintainers can pass `-ReleaseKeystore` and `-SigningLineage` to build using the existing release key and its Android upgrade lineage. The script prompts for the keystore password.

The Android package ID and stored Quick Settings component retain their original identifiers so existing installations can be updated.

## License

Nightpane is available under the [Apache License 2.0](LICENSE). See [NOTICE](NOTICE) for the Android Open Source Project attribution.
