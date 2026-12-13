# OneAlbum

[简体中文](README.zh-CN.md)

OneAlbum is a local-first Android gallery that backs up original photos and videos to your own OneDrive. It uses Microsoft Graph directly and runs without a self-hosted server.

## 0.5.0-rc.1

- Browse local photos and videos by date, search and organize them in collections, and choose which folders to show or back up.
- Back up media to a directory dedicated to this installation under `/PhotoLibrary/Devices/`. Browse backups from this device, other devices, or supported legacy directories.
- Browse a combined local and OneDrive timeline. Save individual originals or an entire album for offline access.
- Free device storage after OneAlbum verifies the corresponding OneDrive originals. Android 10 handles one item at a time. Android 11 and later support system-confirmed batch cleanup. Cleanup removes device copies and preserves the OneDrive originals.

[Release notes](docs/RELEASE_NOTES.md) · [Release validation](docs/RELEASE_VALIDATION.md) · [Project documentation](docs/README.md)

## Build

Use JDK 17, Android SDK Platform 36 and the Gradle 8.13 wrapper. The minimum supported version is Android 10 (API 29).

```powershell
.\gradlew.bat assembleDebug testDebugUnitTest lintDebug
```

The Debug APK is written to `app/build/outputs/apk/debug/`. For a configured Windows distribution environment, run `pwsh -File scripts/build-signed.ps1`. The script builds and checks the signed APK in `app/build/outputs/apk/release/`. It uses the release key in the current Windows user's app data directory and a passphrase protected by Windows DPAPI.

### OneDrive sign-in for custom builds

OneAlbum uses a Microsoft Entra public client with the Android package name `com.onealbum.app` and the delegated Microsoft Graph permission `Files.ReadWrite`. Android redirects are bound to the package name and signing certificate. For a different signing key, register the Base64-encoded SHA-1 of that certificate in Entra and configure the matching redirect before building. Android upgrades require the existing install and the new APK to use the same signing key.

For a custom debug build, register the debug certificate in Entra with package name `com.onealbum.app` and set `ONEALBUM_DEBUG_SIGNING_HASH` to its Base64-encoded SHA-1 before running `assembleDebug`.

## Attribution and license

OneAlbum's interface and feature research drew on ReFra, Fossify Gallery, Immich and Aves. Photo gestures use Telephoto, and video playback uses AndroidX Media3. OneDrive integration uses Microsoft MSAL and Graph. OneAlbum is distributed under GPL-3.0-or-later. [Third-party notices](NOTICE.md) · [License](LICENSE)
