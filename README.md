[![Build](https://github.com/xzjancaxz/BetterYAMF/actions/workflows/release.yml/badge.svg)](https://github.com/xzjancaxz/BetterYAMF/actions/workflows/release.yml)
[![Latest release](https://img.shields.io/github/v/release/xzjancaxz/BetterYAMF?display_name=tag)](https://github.com/xzjancaxz/BetterYAMF/releases)
[![Changelog](https://img.shields.io/badge/changelog-v1.5.8-blue)](CHANGELOG.md)

# BetterYAMF

A performance-focused fork of [reYAMF](https://github.com/JuanArton/reYAMF), with HyperOS-style gesture and floating-window improvements.

## Preview
![Preview](Preview/preview.gif)

## Requirements
- Android 13+ (minSdk 33, targetSdk 36); tested in daily use on Android 14 (API 34)
- Root + LSPosed/Vector
- No cloud account: configuration and favorites stay on the device

## Features
- Quick launch use gesture.
- HyperOS-style bottom-up gesture: pause for task view, continue toward the upper-right zone for a small window.
- Direct-manipulation animation that follows the real touch point, including off-centre gestures and landscape mode.
- Edge-aware handoff: the window changes pivot only after touching the top/right display boundary, then settles into the compact corner zone.
- No Overview flash during small-window commit or rotation; stale Quickstep state is cleared automatically.
- Automatic cleanup when the hosted task is killed, with reliable floating-ball icon and touch interaction recovery.
- All reYAMF features are supported.

## Launch by gesture like HyperOS
- Enable the module in LSPosed and select both **System Framework (`android`)** and your launcher (`com.motorola.launcher3`, `com.android.launcher3` or `com.google.android.apps.nexuslauncher`) in the module scope.
- Reboot after enabling or updating the module so `system_server` loads the matching version.

## How to install
- Grab the latest APK from the [releases section](https://github.com/xzjancaxz/BetterYAMF/releases)
- Install it over the previous version (`pm install -r -d` keeps favorites/config) or normally from the file manager
- Enable the module in LSPosed and scope it to **System Framework (`android`)** plus your launcher
- Grant "Display over other apps" (`SYSTEM_ALERT_WINDOW`) for the sidebar and floating windows
- Recommended: enable **BetterYAMF background service** in Accessibility settings (also reachable from the in-app Settings button) so Android keeps the sidebar process alive without a persistent notification
- Reboot

## Build locally
```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest lintDebug
```

The installable debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.
A tagged GitHub release builds the `release` variant; it is signed with the fixed
CI release keystore when the repository Actions secrets are configured. Without
those secrets a tagged release is rejected, while manual branch builds may fall
back to debug signing for testing only.

## GitHub Actions release
Push a version tag to build, test, sign, and publish an APK automatically:
```bash
git tag v1.5.8
git push origin v1.5.8
```

The workflow also uploads the APK as a workflow artifact. Running it manually from
the **Actions** tab performs the same build and test steps without creating a release.

Release signing is supplied by repository Actions secrets (`RELEASE_KEYSTORE_BASE64`,
`RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD`); the
keystore is decoded only inside the ephemeral runner and is never committed. All
four secrets are required for a tag release; fixed signing keeps updates installable
without wiping app data. Preview builds use the debug variant and must not be used
as production updates.

## Controls
- Use the Quick Settings tiles (New window / Enter window / Reset all windows) and the sidebar menu.
- The old unauthenticated `CURRENT_TO_WINDOW` broadcast API has been removed; launcher-to-module requests are authenticated per boot.

## Issues
- The system will crash if the module is different from the injected version, its an xposed thing
- Some apps can't seem to launch in small windows
- Some apps scale abnormally at certain sizes
- Some app restart while being resized. (Will fix by adding lock DPI option)

## TODO
- Improve compatibility with vendor-specific Quickstep forks.
- Add more automated device tests for vendor-specific launchers.

## License / third-party notices
This fork derives from [reYAMF](https://github.com/JuanArton/reYAMF); review the upstream
project's licensing before redistributing. Files under `com.qauxv` keep their original
AGPL-3.0-or-later headers and attributions.

## Contributors List
<!-- readme: contributors -start -->
<table>
	<tbody>
		<tr>
            <td align="center">
                <a href="https://github.com/C70246247">
                    <img src="https://avatars.githubusercontent.com/u/59191002?v=4" width="100;" alt="C70246247"/>
                    <br />
                    <sub><b>BuildSession</b></sub>
                </a>
            </td>
            <td align="center">
                <a href="https://github.com/JuanArton">
                    <img src="https://avatars.githubusercontent.com/u/69680526?v=4" width="100;" alt="JuanArton"/>
                    <br />
                    <sub><b>Juan Arton</b></sub>
                </a>
            </td>
            <td align="center">
                <a href="https://github.com/duzhaokun123">
                    <img src="https://avatars.githubusercontent.com/u/39830683?v=4" width="100;" alt="duzhaokun123"/>
                    <br />
                    <sub><b>o0kam1</b></sub>
                </a>
            </td>
            <td align="center">
                <a href="https://github.com/No-22-Github">
                    <img src="https://avatars.githubusercontent.com/u/132265925?v=4" width="100;" alt="No-22-Github"/>
                    <br />
                    <sub><b>No.22</b></sub>
                </a>
            </td>
		</tr>
	<tbody>
</table>
<!-- readme: contributors -end -->

## Special Thanks
- MASSIVE thanks to [duzhaokun123](https://github.com/duzhaokun123) and [kaii-lb](https://github.com/kaii-lb/YAMFsquared)

- [reYAMF](https://github.com/JuanArton/reYAMF)
- [AOSP](https://source.android.com/)
- [EzXHelper](https://github.com/KyuubiRan/EzXHelper)
- [FlexboxLayout](https://github.com/google/flexbox-layout)
- [Hide-My-Applist](https://github.com/Dr-TSNG/Hide-My-Applist)
- [LSPosed](https://github.com/LSPosed/LSPosed)
- [Material](https://material.io/)
- [Mi-FreeForm](https://github.com/sunshine0523/Mi-FreeForm)
- [QAuxiliary](https://github.com/cinit/QAuxiliary)
- [ViewBindingUtil](https://github.com/matsudamper/ViewBindingUtil)
- [gson](https://github.com/google/gson)
- [xposed](https://forum.xda-developers.com/xposed)
