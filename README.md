# vortcord

Custom multi-platform Discord client and plugin suite by **2gb1** — available on **Windows Desktop**, **Android**, **Web Browsers (Chrome / Edge / Brave / Opera / Firefox)**, and **Official Discord**.

- **Website:** https://2gb1.github.io/vortcord/
- **Releases:** https://github.com/2gb1/vortcord/releases/latest
- **Android APK CI:** https://github.com/2gb1/vortcord/actions

---

## Editions

| Platform | Output | Auto-Update |
| --- | --- | --- |
| **Windows Standalone App** | `vortcord-Setup.exe` & `vortcord-Portable.exe` | Built-in OTA via `dist/version.json` |
| **Official Discord Mod** | `vortcord-installer.bat` (`dist/patcher.js`) | Built-in OTA via `dist/version.json` |
| **Android App** | `vortcord-Android.apk` (GitHub Actions) | Built-in OTA via `dist/vortcordMobile.js` |
| **Chrome / Edge / Brave / Opera** | `vortcord-Extension.zip` (MV3) | Re-download or use Userscript |
| **Firefox** | `vortcord-Firefox.zip` (MV3) | Re-download or use Userscript |
| **Universal Userscript** | `vortcord.user.js` (Tampermonkey) | Automatic via `@updateURL` |

---

## Repository Structure

```text
vortcord/
├── index.html                  # Official website (English / Arabic + vortcord ai)
├── vortcord-installer.bat      # Official Discord (Stable / PTB / Canary) installer
├── uninstall.bat               # Official Discord uninstaller
├── vip.json                    # Live VIP access & plugin visibility config
├── broadcast.json              # Live owner broadcast banner config
├── dist/                       # Built bundles (Desktop, Mod, Mobile OTA, version.json)
├── desktop/                    # Standalone Electron Windows app (local workspace)
├── mobile/                     # Native Kotlin Android app (WebView + Voice + OTA)
├── web/
│   ├── chrome/                 # Chrome / Edge / Brave / Opera MV3 manifest & rules
│   ├── firefox/                # Firefox MV3 manifest & rules
│   ├── worker/                 # Cloudflare Worker powering vortcord ai
│   └── docs/                   # Browser store submission guide
└── .github/workflows/
    └── build-android.yml       # Auto-builds signed vortcord-Android.apk on push
```

---

## One-Command Publishing (Local Workspace)

```bash
# Full release: builds & updates EVERYTHING (Mod + .exe Setup/Portable + Android APK + Chrome/Firefox + Website + GitHub Release)
pnpm ship

# Full release with custom commit message
pnpm ship "Add new plugin"

# Fast OTA release (~20s): updates Website, Mod/Desktop OTA, Mobile OTA + Android APK, Chrome/Firefox, Userscript (skips .exe repackage)
pnpm ship:fast
```
