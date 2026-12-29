# PX5 Custom Build — Port & Cherry-Pick Plan (`PORT_PLAN.md`)

- **Base repository:** `esso15/StradaOS` (fork of `lordnordic-debug/StradaOS`, `main` @ `d2c41f9`, **v2.60.0**)
- **Target branch:** `feat/px5-custom-build`
- **Reference repo 1:** `nothanks91/Crux` (`main` @ `7984d3b`, v3.9.1, GPL-3.0, pure Java)
- **Reference repo 2:** `MarouaneAI/CarLinkrOS` (`main` @ `4840fce`, v1.5.0, GPL-3.0, pure Java)
- **Ignored repo:** `sunlinpeng110-svg/stradaos-car-themes` (confirmed empty — README copy only)
- **Target head unit:** Rockchip **PX5 (RK3368)**, 8× Cortex-A53 @ 1.5 GHz, ~4 GB RAM, **1024×600** landscape, **Android 9 (API 28)**, MCU **`MTCE_HA_V3.40_2`** (HotAudio / Dasaita — **not** FYT)

---

## 1. StradaOS v2.60.0 Feature Gates Audit

Inspected `app/src/main/java/com/stradaos/launcher/Prem.java`, `Main.java`, `Lic.java`, `Trial.java`, `Canal.java`, `Pay.java`, and `app/build.gradle`.

### Category (A) — Local Client-Side Gates (Cleanly Unlockable)
| Gate | Exact Location | Current Behavior | Plan |
|---|---|---|---|
| Theme free/paid gate | `Prem.java` (`free(String id)`, L18) & `Main.java` (`premiumUnlocked(String id)`, L5238–5241) | Only `Aurora`, `Cobalto`, and `Arco` return `true` from `Prem.free()`. The other 7 built-in themes (`Faro`, `Carbono`, `Premium Cards`, `Sport Cockpit`, `Mirage Glass`, `Cristal`, `Halo`) require `debugUnlock()`, RSA license (`Lic.has()`), Play Billing (`Pay.owns()`), or an ad-based 30-min trial (`Trial.active()`). | Centralize behind `Prem.ENABLE_ALL_LOCAL_FEATURES = true` and `Prem.localFeatureUnlocked(String id)` so all local themes unlock cleanly in both debug and release builds while preserving every original StradaOS theme name and ID. |
| Build-time trial key generation | `app/build.gradle` (L18–29) | Generates `TrialKey.java` from `STRADAOS_KEY_PASSWORD` for the external ad-trial worker. | Keep build logic intact (empty key safely disables ad trials when unset); do **not** bypass or hardcode secrets. |

### Category (B) — External Server / Paid API / Billing Dependencies (Left Untouched)
| Gate / Service | Exact Location | Reason Left Untouched |
|---|---|---|
| RSA signed Ko-fi license verification | `Lic.java` (`PUB` RSA key, `raw.githubusercontent.com/lordnordic-debug/StradaOS/licencias/l/`) | Requires upstream private signing key and remote license branch. Left intact and un-faked. |
| Cloudflare Worker ad-trial service | `Trial.java` (`stradaos-pruebas.stradaoslauncher.workers.dev`, `prueba.json`) | External Cloudflare Worker + AdSense server. Left untouched. |
| Google Play Billing | `app/src/play/java/com/stradaos/launcher/Pay.java`, `app/build.gradle` (`-Pplay` + `billing:9.1.0`) | External Play Store billing SDK (inactive in standard GitHub builds where `Canal.PLAY = false`). Left untouched. |
| Optional TomTom Live Traffic API key (ported from Crux) | `LiveMapView.java` (`trafficTpl()`), `Nav.java` (`fetchTomTomList()`) | Requires user's own free TomTom Developer API key (read from `local.properties` → `BuildConfig.TOMTOM_API_KEY` or user-editable Settings). Never hardcoded. |

---

## 2. `Crux` — Live Traffic Audit

Verified in `nothanks91/Crux`:
- **Map tile overlay:** `app/src/main/java/com/crux/launcher/LiveMapView.java`
  - Adds tile layer `L_TRAFFIC = 3`, `TRAFFIC_TTL_MS = 240000L` (4-minute TTL cache on disk as `tr_{l|d}_{hash}_{z}_{x}_{y}.png`), `trafficGen` + `clearTrafficCache()`, `trafficEpochPv()`, `trafficTpl()`, `getTraffic()`, and `fetchTrafficTile()`.
  - Uses TomTom Traffic Flow Tiles v4 (`relative0` / `relative0-dark`, 256 px PNG) or a user-configured custom `{z}/{x}/{y}` tile URL (`traffic_url`).
  - Only requests traffic tiles at zoom `>= 11`, respects `offline()`, and catches network failures without tripping `netOffline` on the base map.
- **Traffic-aware routing & incidents (optional when TomTom key is present):** `app/src/main/java/com/crux/launcher/Nav.java`
  - Adds `Route.trafficDelayS`, `Nav.trafficDelayS`, `fetchTomTomList()`, `parseTomTomList()`, `parseTomTomSingle()`, and `fetchTomTomIncidents()` (falls back cleanly to StradaOS's OSRM / offline `.map` routing when offline or when no API key is configured).
- **Settings UI:** `Main.java` (`C_MAP` / Navigation settings)
  - Toggle `map_traffic` ("Live traffic"), editable `tomtom_key` ("TomTom API key"), optional `traffic_url` ("Custom traffic tile URL").
  - Also supports `BuildConfig.TOMTOM_API_KEY` loaded from `local.properties` (`tomtom.api.key=...`) as default fallback if preference is empty.
- **Dependencies / Permissions:** Pure Java (`HttpURLConnection` via `Net.get()`). Zero new Gradle dependencies or manifest permissions required.

---

## 3. `Crux` — Prayer Times / Multi-Faith Companion Audit

Verified in `nothanks91/Crux`:
- **Core offline engine & Canvas views:** `app/src/main/java/com/crux/launcher/Prayer.java` (803 lines, pure Java, API 16+, zero lambdas, zero external libraries)
  - Offline astronomical calculation for Fajr, Sunrise, Dhuhr, Asr (Standard/Hanafi), Maghrib, Isha using GPS coordinates and device timezone (`Calendar` / `TimeZone`).
  - Already includes **Method 2: `Egyptian General Authority`** (`19.5°` Fajr, `17.5°` Isha) — will set **Method 2 as default** (`prayer_method = 2`) with `Africa/Cairo` fallback coordinates (`30.0444, 31.2357`) when no GPS fix has been recorded yet.
  - Offline Hijri calendar (`hijriDate()` with moon-sighting offset `hijri_adj`), Qibla bearing/distance + car-relative heading (`QiblaCompassView`), Mihrab arch view (`MihrabView`), Safar (travel > 80 km) & Du'a al-Safar.
  - Opt-in audio/chime notification (`playAlert()`) using `AudioManager.requestAudioFocus(..., AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)` + `abandonAudioFocus()` so music/navigation ducks cleanly instead of stopping abruptly. Default alert mode set to opt-in (`0 = Off` or user-selectable `Chime` / `Voice`).
- **Multi-faith wrapper:** `app/src/main/java/com/crux/launcher/Faith.java` (507 lines, pure Java)
  - Modular wrapper (`off`, `islam`, `christianity`, `judaism`, `hinduism`, `sikhism`) reusing `Prayer.java` math with zero overhead when disabled.
- **UI integration:** Dedicated compact card / top-bar indicator, full companion dialog sized cleanly for **1024×600** landscape, and Settings tab/section in `Main.java` (kept strictly surgical via helper methods).
- **Excluded:** Heavy streaming radio (`FaithRadio.java` / `QuranRadio.java`) is omitted to avoid unnecessary network streaming code and keep the port minimal and offline-first.

---

## 4. `Crux` — Extra Lightweight Themes Audit

Verified in `nothanks91/Crux`:
- **`CruxThemes.java`** (1,017 lines) + **`M3Theme.java`** (249 lines): Pure Java 2D `Canvas` + `GradientDrawable` + tonal color palettes, **zero** OpenGL shaders, **zero** heavy RenderScript/GPU blur, **zero** large bitmaps.
- Provides **3 lightweight modular themes** not present in `StradaOS` v2.60.0:
  1. **Horizon Glass** (`horizon`): Full-bleed live map with floating translucent cards (`cluster`, `weather`/`faith`, `music`) and compact 5-icon floating dock pill.
  2. **Apex Cockpit** (`apex`): 3-column obsidian cockpit (`weather`/`car` | `map` + `obd` | `music` + `quick`).
  3. **Bento Grid** (`bento`): 2×2 rounded card grid with slim left vertical dock rail (`map`, `weather`/`car`, `obd`, `music`).
- **ADAS stripping (required):** All references to `adas`, `AdasContainerView`, `Adas3dRoadView`, `AdasRealityView`, and `cardBgGlassAdas` will be completely removed during porting; default `"adas"` slots are replaced with lightweight `"weather"` / `"car"` modules so all 3 themes run smoothly on PX5 / 1024×600 / Android 9.
- **No resource collisions:** Pure programmatic views (no new XML drawables/layouts that could collide with StradaOS).

---

## 5. `CarLinkrOS` Cherry-Pick Verification vs `StradaOS` v2.60.0

Re-verified every selected item directly against `StradaOS` v2.60.0 (`d2c41f9`):

| Item | Verified Status in StradaOS v2.60.0 | Target Files | Action |
|---|---|---|---|
| `LiveMapView.still(la, lo)` idle redraw stop (`f113473`) | **Absent** in v2.60.0 | `LiveMapView.java` | **Port** (Commit 5) |
| `btTicker` BG throttle (`2000ms` → `6000ms` + immediate `onResume()`) (`229fa39`) | **Absent** in v2.60.0 | `Main.java` | **Port** (Commit 5) |
| Load `sun_lat`/`sun_lon` before `applyTheme()` (`14b4a55`) | **Absent** in v2.60.0 (still loaded after `applyTheme()`) | `Main.java` | **Port** (Commit 5) |
| `BootReceiver.appOpened` late boot broadcast guard (`75b7b85`) | **Absent** in v2.60.0 | `BootReceiver.java`, `Main.java` | **Port** (Commit 5; skip Android 10+ low-RAM Accessibility fallback) |
| `Main.nn()` null-safe diagnostics + localized Z-Link tap hint (`8e82746`) | `nn()` **absent**; `ZLINK_SRC` exists in v2.60.0 but has no tap hint subtitle | `Main.java`, `MediaWatcher.java`, `NowPlaying.java`, `Hcn.java`, `Projection.java` | **Port** (Commit 5; localize via `I18n.t()`) |
| Foreground odometer `Odo.java` + `OdoService.java` + `getElapsedRealtimeNanos()` (`6512a89`, `14b4a55`, `b77f71b`) | **Absent** in v2.60.0 (still counts in `Main.java` only, uses `getTime()`) | `Odo.java`, `OdoService.java`, `FgNote.java`, `BootReceiver.java`, `AndroidManifest.xml`, `Main.java` | **Port** (Commit 6; API 28 `FOREGROUND_SERVICE` already declared) |
| Generic calendar expiry-date maintenance task (`taskDaysLeft`, `taskFrac`, date picker) | **Absent** in v2.60.0 (`MAINT_TEMPLATES` only supports km/interval) | `Main.java`, `assets/i18n/{en,ar}.txt` | **Port** decoupled from `Rdw.java` (Commit 7) |
| Settings `uiScale()` (80–140%) + tab width fix + `I18n.t(def)` in `ask()` (`c16f0d9`, `d10657e`, `ad48a93`) | **Absent** in v2.60.0 | `Main.java` | **Port** (Commit 7) |
| `resumeLastApp()` (`resume_app`, `FRONT_CLEAR = 60000L`) (`c16f0d9`) | **Absent** in v2.60.0 (only fixed `boot_app` exists) | `Main.java` | **Port** opt-in (`default = false`) (Commit 7) |
| `PhotoDrop.java` (LAN QR car photo) & `Perf.java` (startup/FrameMetrics diag) | **Absent** in v2.60.0 | `PhotoDrop.java`, `Perf.java`, `Main.java` | **Port** debranded & clean auto-stop (Commit 8) |
| Sustained 60s low-voltage alert (`carWarnings()`/`voltCheck`) | **Absent** in v2.60.0 (only `Obd.VOLT` 15s hold exists) | `VoltageMonitor.java` (new provider), `Main.java` | **Port** refactored behind provider interface (Commit 9 — **not** wired to FYT-only `fyt.voltDeci`) |

---

## 6. `applicationId` & `StradaOS Link` Audit

Searched all occurrences of `com.stradaos.launcher` across `app/`, `link/`, `build.gradle`, and `settings.gradle`:
- `app/build.gradle`: `namespace 'com.stradaos.launcher'`, `applicationId 'com.stradaos.launcher'`; `debug` buildType adds `applicationIdSuffix '.debug'`.
- `app/src/main/AndroidManifest.xml`:
  - `ApkProvider` **already** uses `android:authorities="${applicationId}.apk"` (L110) and `ApkProvider.onCreate()` sets `AUTH = getContext().getPackageName() + ".apk"` (L27).
  - All `<activity>`, `<service>`, and `<receiver>` entries use fully qualified `com.stradaos.launcher.*` class names, so changing `applicationId` via suffix does not break class resolution.
- `UsbSerial.java` (L32, L113): Uses `ACTION_PERMISSION = "com.stradaos.launcher.USB_PERMISSION"` scoped via `.setPackage(c.getPackageName())`, so side-by-side installs do not collide; we can also scope the action string cleanly if desired.
- `StradaOS Link` (`link/StradaOS-Link.apk`, `LinkServer.java`, `Link.java`): Communicates purely over LAN Wi-Fi TCP/UDP sockets (`LinkServer`), **not** Android Binder IPC or package-name intent targeting.
- **Verdict:** Applying `applicationIdSuffix '.custom'` on `release` (`com.stradaos.launcher.custom`) and `applicationIdSuffix '.custom.debug'` on `debug` (`com.stradaos.launcher.custom.debug`) is **100% safe** for side-by-side installation and does **not** break `StradaOS Link`.
- **Updater guard:** In `Updates.java`, add a clean guard (`CUSTOM_BUILD_DISABLE_OFFICIAL_UPDATES = true`) when `packageName` contains `.custom` so automatic official `StradaOS` update checks/prompts never attempt to overwrite the custom build with the official APK.

---

## 7. Battery Voltage Source Audit (`MTCE_HA_V3.40_2`)

Inspected `Fyt.java`, `Obd.java`, `FactoryBt.java`, `NowPlaying.java`, and `Main.java` in StradaOS v2.60.0:
1. **FYT (`Fyt.java`):** Reads MCU voltage via `com.syu.ms` Binder (`M_MAIN = 0, C_VOLT = 114`). **Incompatible** with `MTCE_HA_V3.40_2` (HotAudio/Dasaita Microntek MCU).
2. **Existing Microntek / MTCE code in StradaOS (`FactoryBt.java`, `NowPlaying.java`):** Only hooks Microntek Bluetooth/music broadcasts (`com.microntek.bt.report`, `com.microntek.widget.btstatechange`, `android.microntek.mtcser.BlueToothService`). There is **no** existing MTCE MCU voltage reader in StradaOS v2.60.0.
3. **Existing OBD-II telemetry (`Obd.java`):** Already reads vehicle battery voltage reliably via **OBD-II ECU PID `0x42`** (Control Module Voltage) with automatic fallback to **ELM327 `ATRV`** (`Obd.VOLT`, 10–16 V range, 0.1 V precision). Works on any head unit including `MTCE_HA_V3.40_2` whenever an OBD-II adapter is connected.
4. **Android `Intent.ACTION_BATTERY_CHANGED` / `MTCE_HA` MCU:** On PX5 MTCE units, `ACTION_BATTERY_CHANGED` typically reports a dummy/static battery value (e.g. `4200 mV` or `0 mV`) unless patched by a custom ROM (Hal9k/Malaysk), whereas Vivid Launcher reads either `CarManager.getParameters("av_voltage=")` / `Microntek` MCU broadcast (`com.microntek.canbusdisplay` / `com.hct.canbus`) or a vendor sysfs/property node.
5. **Implementation plan (Commit 9):**
   - Implement a clean `VoltageMonitor.java` provider architecture with:
     - **Verified active source:** `Obd.VOLT` (live OBD-II PID `0x42` / `ATRV`) when OBD-II is live.
     - **Opt-in stubbed `MTCE` hook (disabled by default):** Clean `MtceProvider` placeholder behind a setting toggle — **no guessed MTCE APIs** called by default.
     - **60-second sustained low-voltage alert** (ported from `CarLinkrOS`'s `carWarnings()`/`voltCheck`, ignoring starter crank dip, configurable threshold, 12h cooldown) + compact **1024×600 top-bar voltage pill** (e.g., `14.6V` when a verified source is live).
   - Provide exact on-device `adb` diagnostic commands in the PR description so the user can capture which exact broadcast/property/service Vivid Launcher reads on `MTCE_HA_V3.40_2`.
