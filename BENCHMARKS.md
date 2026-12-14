# Live TV benchmark: Méliès TV vs TCL Live

Device: **TCL C06_2K_GB** (`TCL/C06_2K_GB/C06:11/AR2101/AR21:user/release-keys`, Android 11 SDK 30, 32-bit `armeabi-v7a`, 1280×720, **1 GB RAM**), live DVB-T signal via `com.tcl.tvinput/.TDTVInputService`.

```bash
scripts/install.sh 192.168.1.X:5555 app/build/outputs/apk/release/app-release.apk
scripts/bench.sh 192.168.1.X:5555 com.melies.tv/.MainActivity 5 --cold
scripts/bench.sh 192.168.1.X:5555 com.tcl.tv/.TVActivity 5
```

## Measurement protocol

Because `com.tcl.tv` (`TIF_LiveTV.apk`) is closed-source, both apps are timed against the **same monotonic clock events emitted by the shared tuner process (`com.tcl.tvinput`)** in `logcat -v monotonic`:

- **`tune_ms`**: `Bench` marker → `TvInputSession: onTune:` (when the tuner service receives the `TvView.tune` Binder call).
- **`play_ms`**: `Bench` marker → `EN_TCL_CHANNEL_PLAY_END  isMyTune = true` (when the hardware demodulator/decoder finishes switching to the target service).
- **`video_ms`**: `Bench` marker → post-tune `EN_TCL_VIDEO_MUTE msg.arg1 = 0` / `notifyVideoAvailable` / non-zero `videoInfo.hResolution`.
- **`cpu_ms`**: process user+kernel ticks from `/proc/<pid>/stat` (`utime + stime`, 10 ms/tick).
- **Note on key injection**: each `adb shell input keyevent` spawns an `app_process` JVM on this 32-bit ARM SoC (~650 ms overhead before the key reaches `InputDispatcher`), common to both apps.

Both apps start aligned on channel 18 (`FDF`, `_id=144`, `dbprimarykey=56`) and step through the exact same DVB-T channels/muxes. Medians are over 5 runs (`ZAP_MEDIAN` over 6 zaps: 3× `CH+` + 3× `CH-`).

---

## Reverse-engineering findings (`com.tcl.tv` & `com.tcl.tvinput`)

Static inspection of `/product/app/TIF_LiveTV/TIF_LiveTV.apk` (`9.85 MB`) and `/product/priv-app/TIF_TvInput/TIF_TvInput.apk` (`3.31 MB`):

1. **Private `com.tcl.tvmanager` IPC is gated by SELinux + signed package token**: `TvInputSession` runs as `system` (`UID 1000`, `u:r:system_app:s0`) and authenticates via `systemAuthorized` bound to `com.tcl.tvinput`. For an `untrusted_app` caller, `Bundle` extra `"dbprimarykey"` is the **only** fast-path read by `TvInputSession.tuneChannel(Uri, Bundle)`.
2. **`TvInputSession` does not implement `onKeyDown`**: dispatching `CH+`/`CH-` into `TvView` first (`tunerZaps = true` in Méliès v0.1.0) wasted a cross-process `InputChannel` round-trip on the first zap of every session.
3. **`TVActivity.onResume()` in TCL Live burns ~1.8 s of CPU after `onStop()`**: despite `android:persistent="true"` keeping its process alive permanently, resuming from Home triggers ~15 synchronous Binder/audio/DBC/system-property/EventBus operations, and returning from the translucent Settings panel needlessly re-calls `tune()`.
4. **TCL Live inflates UI dialogs *before* calling `mTvView.tune()`**: `changeProgramNumTIF()` invokes `showTvInfoBar()` (Dialog/WindowManager + Binder queries `getZiggoCbctStatus`, `getDtvType`) ahead of `tuneCurrentChannel()`, producing **82.7 % janky frames** (`p50 = 30 ms`) and ~70–200 ms extra delay before `onTune`.
5. **TCL Live drops rapid remote taps and delays bursts**: `doChChangeKeyEventTIF()` discards presses `< 100 ms` apart (`"twoDownTime is less 100ms, do nothing..."`) and adds a `300 ms` handler delay (`sendMsgDelay(18, 300)`) for presses `100–300 ms` apart.
6. **TCL Live hardcodes a `3,000 ms` digit timeout**: `ChInputer.resetTimer()` always waits 3 seconds after typing a channel number unless `OK` is pressed manually.

---

## Results

| Metric | TCL Live (`com.tcl.tv`) | Méliès TV v0.1.0 (baseline) | **Méliès TV v0.2.0** | v0.2.0 vs TCL Live |
|---|---:|---:|---:|---|
| **Cold start `tune_ms`** (median of 5) | *(persistent system app)* | 635 ms | **401 ms** | `-234 ms` vs v0.1.0 (`-37 %`) |
| **Cold start `play_ms`** (median of 5) | *(persistent system app)* | 1,388 ms | **821 ms** | `-567 ms` vs v0.1.0 (`-41 %`) |
| **Warm resume from Home `tune_ms`** (`onStop` → `onStart`) | 280 ms | — | **169 ms** | **`-111 ms` (`-40 %`)** |
| **Warm resume from Home `play_ms`** | 763 ms | — | **605 ms** | **`-158 ms` (`-21 %`)** |
| **Warm resume from Home `cpu_ms`** | 1,790 ms | — | **60 ms** | **`29.8×` less CPU** |
| **Overlay resume `tune_ms` / `cpu_ms`** (Settings panel) | 105 ms (1 retune) / 100 ms | 0 retunes / 30 ms | **0 retunes / 20 ms** | **Uninterrupted video, `5×` less CPU** |
| **First zap `tune_ms`** (incl. ~650 ms `input` spawn) | 931 ms | 778 ms | **725 ms** | **`-206 ms` faster** |
| **Single zap `tune_ms`** (median of 6) | 792 ms | 751 ms | **721 ms** | **`-71 ms` faster** |
| **Single zap `play_ms`** (median of 6) | 1,369 ms | 1,399 ms | **1,265 ms** | **`-104 ms` faster** |
| **App CPU across 6 zaps** (`total_6zap_cpu_ms`) | 4,110 ms (685 ms/zap) | — | **270 ms (45 ms/zap)** | **`15.2×` less CPU** |
| **Rapid 3× `CH+` burst** (`play_ms` / destination) | 1,538 ms (**dropped 1 tap**: +2 ch) | — | **1,295 ms (exact +3 ch)** | **`-243 ms` & zero dropped taps** |
| **Spaced 3× `CH+` burst** (`tune_ms` / `play_ms`) | 3,518 / 3,662 ms | 3,128 / 3,274 ms | **3,142 / 3,327 ms** | **`-376 / -335 ms` faster** |
| **Direct digit `"18"`** (`tune_ms` / `play_ms`, no `OK`) | 3,818 / 4,409 ms | 3,427 ms / — | **767 / 1,285 ms** | **`-3,051 / -3,124 ms` (`5.0×` faster)** |
| **Janky frames** (`dumpsys gfxinfo`) | 82.72 % (`225 / 272`) | 0.00 % (`0 / 37`) | **0.00 % (`0 / 18`)** | **0 jank vs 82.7 %** |
| **Frame times (`p50 / p90 / p99`)** | 30 / 38 / 48 ms | 5 / 11 / 12 ms | **6 / 9 / 10 ms** | **`5×` faster `p50`** |
| **Memory (`TOTAL PSS`)** | 50,518 KB (49 MB) | 24,689 KB (24 MB) | **27,756 KB (27 MB)** | **`-45 %` RAM (`-22.8 MB`)** |
| **APK size** | 9,850,061 B (9.4 MB) | — | **36,777 B (35.9 KiB)** | **`268×` smaller** |

---

## What changed in v0.2.0

1. **Zero-wait cold start via on-disk channel snapshot (`noBackupFilesDir/channels.tsv`)**: `onCreate()` restores the channel list and last channel ID in `< 1 ms` and fires `TvView.tune()` immediately, overlapping the ~420 ms hardware tuner lock with background `TvProvider` revalidation on a worker thread. Cold `tune_ms` dropped from `635 ms` to `401 ms`, and `play_ms` from `1,388 ms` to `821 ms` (within 58 ms of TCL Live's *warm* resume).
2. **Prebuilt `Uri` + `dbprimarykey` `Bundle` arrays & tune-before-UI ordering**: `MainActivity` pre-allocates `TvContract` channel URIs, `"dbprimarykey"` `Bundle`s, and formatted banner labels once per channel list load, and dispatches Binder `tv.tune()` *before* dirtying the OSD `TextView`.
3. **Bypass dead `TvView` key round-trip on TCL inputs**: channels under `com.tcl.tvinput/` go straight to `zap()` instead of probing `tv.dispatchKeyEvent()` first, cutting `-53 ms` off the first zap (`-206 ms` vs TCL Live) while preserving `TvInputSession` key forwarding for non-TCL tuners (e.g. Sony).
4. **Adaptive burst coalescing (`150 ms` settle while a tune is in flight)**: single presses from idle fire `tv.tune()` with 0 ms delay; rapid `CH+`/`CH-` bursts update the OSD label on every tap with zero dropped presses and coalesce intermediate hardware tunes.
5. **Prefix-aware instant numeric tuning**: when typed digits cannot match any longer channel number in the user's lineup (`!canExtendNumber(channels, digits)`), Méliès tunes immediately (`0 ms` wait vs TCL Live's `3,000 ms`, with a `1,200 ms` guard absorbing muscle-memory `OK` presses) and uses an `850 ms` timeout otherwise.
6. **Filtered `TvProvider` queries + `ContentObserver`**: queries `buildChannelsUriForInput` per non-passthrough tuner (skipping streaming apps' `TYPE_PREVIEW` rows in SQLite) and only re-queries on `onStart()` when `TvContract.Channels` actually notified a change.
7. **Window & build optimizations**: `window.setBackgroundDrawable(null)` avoids redundant `DecorView` overdraw behind the hardware video plane, expanded `android:configChanges` prevents Activity recreation, `ACTION_VIEW` supports direct channel URIs from Lumen Launcher, and R8 + `shrinkResources` + `Intrinsics` stripping produce a `35.9 KiB` APK compiled AOT (`speed`).

---

## v0.3.0 baseline and optimization loop (no variant promoted)

v0.3.0 added the parallel snapshot preload in `MeliesApp.attachBaseContext`, a single `melies-io`
worker thread and the vector logos. Baseline, 5 runs, same commands as above:

| Metric | v0.2.0 | **v0.3.0** |
|---|---:|---:|
| Cold start `tune_ms` / `play_ms` | 401 / 821 | **387 / 843** |
| Warm resume from Home `tune_ms` / `play_ms` / `cpu_ms` | 169 / 605 / 60 | **162 / 597 / 60** |
| Overlay resume | 0 retunes / 20 ms | 0 retunes / 20 ms |
| Single zap `tune_ms` / `play_ms` (median of 6) | 721 / 1,265 | **706 / 1,263** |
| CPU across 6 zaps | 270 ms | 290 ms |
| Rapid 3× `CH+` (`play_ms`, destination) | 1,295, +3 | **1,221, +3 (`_id=146`)** |
| Spaced 3× `CH+` (`tune_ms` / `play_ms`) | 3,142 / 3,327 | 3,053 / 3,169 |
| Digit `"18"` (`tune_ms` / `play_ms`) | 767 / 1,285 | 731 / 2,016 (one sample; tuner outlier) |
| Janky frames, `p50 / p90 / p99` | 0 %, 6 / 9 / 10 ms | 0 %, 6 / 8 / 10 ms |
| `TOTAL PSS` | 27 MB | 26 MB |
| APK | 36,777 B | 42,237 B (logos) |

v0.3.0 equals v0.2.0 within run-to-run variation. Two limits of the bench itself:

- `net_tune_ms` is invalid (it came out as −442): `input keyevent 0` is timed over the whole
  `input` process (1,148 ms) while a real key reaches the app midway. Read `tune_ms` instead.
- `play_ms` and `video_ms` have tuner outliers (2.0–2.3 s on single samples); only medians count.

### Where the app's own time goes

Timeline of a cold start (ms after `am start`), from `logcat -v monotonic`:

| Event | Cold | Warm from Home |
|---|---:|---:|
| `Start proc` | +104 | — |
| Tuner `onCreateSession end` | +265 | +98 |
| Tuner `onSetSurface` (~40 ms of tuner work) | +351 | +125 |
| Tuner `onTune` | +397 | +164 |

The session callback reaches the app about 75 ms after `onCreateSession end` (the TCL input goes
through a hardware session). By then the first frame and the video surface exist, so `TvView`
sends `setSurface` and then `tune`, and the tuner handles them in that order.

### Variants tried (one hypothesis: get `tune` out ahead of the surface)

| Variant | Cold `tune_ms` | Cold `play_ms` | Warm `tune_ms` | Verdict |
|---|---:|---:|---:|---|
| baseline v0.3.0 | 387 | 843 | 162 | — |
| V1: `TvView` hidden at every start, shown after 60 ms | 360 / 427 | 877 / 1,019 | 193 | rejected: slower from Home (an extra frame) |
| V2: shown on the tuner's first video callback, 400 ms fallback | 349 / 318 | 787 / 758 | 163 / 174 | rejected: TCL sends no "tuning" callback on the first tune, so the surface reaches the tuner after `PLAY_END` (+790 ms vs +351) |
| V3: activity window added 25 ms after `tune()` | 393 / 371 / 381 | 832 / 817 / 807 | — | rejected: no effect (the callback arrives after the window anyway) |
| V1b: V1 on cold start only | **325 / 327** | 824 / 822 | 172 / 160 | rejected: see below |

V1b was confirmed with an A/B/A/B run, 5 cold starts per round (medians):

| Round | `tune_ms` | `play_ms` | `video_ms` |
|---|---:|---:|---:|
| v0.3.0 | 391 | 832 | 2,949 |
| V1b | 325 | 824 | 2,974 |
| v0.3.0 | 375 | 800 | 2,526 |
| V1b | 327 | 822 | 2,452 |

`tune` goes out about 57 ms earlier, repeatably, but the channel plays at the same time: the
tuner then takes about 40 ms longer because it handles the surface afterwards. The work is
reordered, not removed, so nothing was promoted and the code stays at v0.3.0.

What is left is outside the app: process start to `onCreateSession` (~150 ms), the tuner's
hardware session (~75 ms) and the DVB-T lock (~450 ms).

---

## v0.4.0: Sony BRAVIA, own `tune()` for CH+/CH− (native tuner zap removed)

Device: **Sony BRAVIA 4K GB ATV3** (`BRAVIA_ATV3_4K`, MediaTek MT5891, Android 9, 32-bit cortex-a9, 2 GB),
tuner `com.sony.dtv.tvinput.tuner/.DvbTerrCableInputService/HW0`. `bench.sh` only understands TCL logs, so
`scripts/bench-sony.sh` times the same thing from the Sony tuner's own lines:

```bash
scripts/bench-sony.sh 192.168.1.X:5555 3
```

- `req_ms`: request reaches the tuner (`TIS_BuiltinTisBase_BC: onTune` / `onKeyDown`).
- `lock_ms`: `[mtk] notifyTuningStatus status:1`. `video_ms`: first non-zero `notifyVideoResolutionChanged`.
- Zap t0 is the `input` tool's own `injectKeyEvent ... ACTION_DOWN` line: `input` takes ~3.4 s just to start here.

v0.3.0 sent CH+/CH−/DPAD ↑↓ to the Sony session (`tv.dispatchKeyEvent`). Sony changes the channel itself
(`TIS_KeyRepeater`, `ChUpDownKeyHandlerImpl, handled`) and locks ~1.8–1.9 s after the key. With our own
`tv.tune(uri)` (what TCL already did) it locks in ~0.8–0.9 s. A/B/A/B, zap medians (6 zaps: 3× CH+ then 3× CH−):

| Round | `lock_ms` | `video_ms` | Channels |
|---|---:|---:|---|
| A1 v0.3.0 | 1,896 | 3,096 | 1110 1111 1112 1111 1110 1109 |
| B1 own tune | **904** | **2,678** | same |
| A2 v0.3.0 | 1,765 | 2,880 | same |
| B2 own tune | **796** | **2,235** | same |

Cold and warm don't use this path and didn't change (cold `req_ms` 373–874, noisy; warm 136–225).

Limits of this measurement:

- These rounds ran 02:53–03:03 on 2026-11-28 while another session was also using this TV (Lumen installs,
  force-stop/start, Settings, VLC, `logcat -c`). Both B rounds came out ~1 s faster to lock, and the channel path
  was identical, but a zap confirmation on an idle TV is still pending (the 03:16 retry only got through the
  baseline's cold/warm before both TVs were switched off).
- One sample per round repeated the previous one (`logcat -c` failed) and was dropped; bench-sony.sh now keeps
  the last marker in the log.

Sony warm resume: after `onStop`, the tuner takes ~3.5 s to release the session (`setSurfaceRequestToHardware(null)`
→ `completed`). Coming back before that waits for it (warm `req_ms` 823 ms vs 140–190 ms after 8 s at Home). That's
the tuner, not the app; the bench waits 8 s at Home.

TCL regression, v0.4.0, 4 rounds of `bench.sh ... 3`: zap tune/play 726–744 / 1,270–1,388, warm 164–186 /
607–672, cold 389 / 868, on par with the v0.3.0 table. On TCL the removed code only ran for non-TCL inputs.

A/B note: `install.sh` uses `install -r`, which refuses a lower `versionCode`. To go back to an older build,
`adb uninstall com.melies.tv` first and reopen the same channel
(`am start -a android.intent.action.VIEW -d content://android.media.tv/channel/<id> -n com.melies.tv/.MainActivity`).

Rollback: v0.3.0 sent CH±/DPAD ↑↓ (keydown and keyup) to `tv.dispatchKeyEvent` for non-`com.tcl.tvinput/` inputs
(`tunerKey`, `onKeyUp`), fell back to `zap()` from `setOnUnhandledInputEventListener`, and accepted
`onChannelRetuned` to any channel in that mode. Restore that and `versionCode = 3`.

---

## v0.6.0: one build per TV, and a faster start over TCL's own TV app (2026-11-28)

Méliès is now two builds of one project (product flavors in `app/build.gradle.kts`):

```bash
./gradlew assembleRelease          # app/build/outputs/apk/{tcl,sony}/release/app-{tcl,sony}-release.apk
scripts/install.sh <device>        # picks the build for that TV's brand (ro.product.manufacturer)
```

`src/tcl/Brand.kt` and `src/sony/Brand.kt` set `const val TCL`/`SONY`, so R8 drops the other TV's code:
the Sony build has no TCL panels, internet guide or own INFO overlay (Sony's tuner draws its banner),
and no internet permission; the TCL build has no key forwarding to the tuner session. Dex: TCL 64 KB,
Sony 43 KB (one build was 64 KB). Correctness gate: unit tests of both flavors pass, every bench
scenario completes, zaps land on the expected channels, TCL `≡` opens TCL's panel and INFO shows the
programme, Sony INFO reaches the tuner (`TIS_KeyEventManager: onKeyDown(KEYCODE_INFO) ... handled`).

### TCL (C06): over TCL's own TV app

The TV button, and closing TCL's guide, open Méliès while TCL's app is on screen. TCL's app releases
its tuner session ~0.4 s after Méliès tunes and sets the tuner to "storage" (black picture); Méliès
retuned only after its 2.5 s check. New scenario, Home → TCL's app playing → Méliès, 5 runs:

```bash
scripts/bench-from-live.sh 192.168.1.X:5555 5
```

| Variant | Hypothesis | restore | **picture** | Correct? | Verdict |
|---|---|---:|---:|---|---|
| split build (check at 2.5 s, retune) | — | 2,634 / 2,641 | **5,118 / 5,051** | yes | — |
| T1 check at 1.0 s, retune | the check comes too late | 1,596 / 1,631 | **3,839 / 3,922** | yes | **promoted** |
| T2 check at 1.0 s, `set_input_source` private command | restore the source without a retune | 1,579 | 4,021 | yes | rejected: the tuner still re-locks (~2.3 s) |
| T3 check at 0.7 s, retune | closer to the release | 1,227 | 3,604 | **no** | rejected: in `BURST_3CH_UP` a slow channel had no tracks yet: 4 tunes instead of 3, play 4,270 vs 3,437 ms |

Back from TCL's guide (Méliès → guide → Back → Lumen reopens Méliès) the picture stayed **black**
with T1: TCL's player had the channel on, so Méliès's session listed tracks at once (4), then TCL's
release set "storage" and one track stayed listed: the check saw tracks and did nothing. A later run
had TCL's release at 1.66 s, after the only check. Both fixed by:

| Variant | Change | Back from the guide (3 runs) | Over TCL's app (`bench-from-live.sh`, 5–6 runs) | Verdict |
|---|---|---|---|---|
| T1 | check at 1 s, retune when no tracks | **black** (17 s, until Home) | 5,208 (new channel list), black once in T4's rounds | replaced |
| T4 | + when tracks are listed, `set_input_source` (DTV) | 2,764 / 2,172 / 2,333 ms | 4,795, **one black** (release at 1,658 ms) | replaced |
| **T5** | T4, checked again at 2.5 s | — | 5,036, no black (n=11) | **shipped** |

Then three tries at getting the picture sooner over TCL's app (new channel list, 6 runs each,
alternated with T5; T5 itself gave 5,036 / 5,360 / 5,079 / 5,441):

| Variant | Hypothesis | restore | picture | Verdict |
|---|---|---:|---:|---|
| T6: T5 + `set_input_source` at 0.5 s | set the source right after TCL's release, no detection needed | 991 / 915 | 5,092 / 4,888 | rejected: the 1 s check then saw no tracks (the channel re-locking) and retuned, restarting the wait |
| T7: only `set_input_source`, at 0.5 / 1 / 2.5 s, never a retune | the retune is what is slow | 953 / 934 | 5,200 / 5,382 | rejected: after the command alone this channel shows its picture later than after a retune (~4.3 vs ~3.5 s) |
| T8: T5, first check at 0.6 s on the activity's start tune only (zaps keep 1 s) | only a start races another app's release | 1,258 / 1,225 | 4,927 / 5,148 | rejected: within the noise (±0.3 s), and 0.6 s leaves a healthy start (tracks at ~0.45 s) little margin |

What is left over TCL's app is the tuner: ~3.5 s from the retune to the picture on this channel. The
release cannot be avoided from Méliès; tuning only after it (Lumen would have to tell Méliès that TCL's
app was in front) is the untried idea.

`set_input_source` is a no-op when the source is right: 20 commands in a normal bench run gave only
`curSource = EN_TCL_DTV,desSource = EN_TCL_DTV`, no mute. A channel scan on the TV during this loop
changed the channel ids (146 → 234 at the end of the bursts) and the test channel, so "over TCL's app"
is ~5 s with any variant afterwards (3.8–3.9 s with T1 before the scan): compare within one list only.

T1 in the normal bench (`bench.sh ... 3 --cold`, two rounds): one tune per cold start, warm resume and
zap; burst 3 tunes; cold play 928 / 838, warm 633 / 641, zap 1,313 / 1,300 ms: the same as the split
build (902–930, 659–667, 1,340–1,343). `set_input_source` takes `target_source` = the
`EnTCLInputSource` ordinal (`EN_TCL_DTV` = 2, from `/product/framework/com.tcl.tvmanager.jar`).

### Sony (BRAVIA)

Split vs the single build, pooled over A/B rounds (`bench-sony.sh <device> 3|5`): cold lock 1,817 vs
1,751 ms (n=19/16), warm lock 1,306 vs 1,405, zap lock 904 vs 872 (n=30/24). A cold-start breakdown
with alternated installs then put the split build ahead (`onTune` 526 vs 622, lock 1,740 vs 1,814, n=6):
the gap is this TV's noise (cold `onTune` 430–760 ms either way), not the split.

Cold-start phases (ms after `am start`): process ~130, tuner `onCreateSession` ~315, `onSetSurface` and
`onTune` 430–750, lock 1,550–2,050. The tune waits for the app's main thread to get the session callback,
which comes after the first frame.

| Variant | Hypothesis | cold `onTune` | cold lock | Verdict |
|---|---|---:|---:|---|
| split build | — | 486 (n=6) | 1,822 / 1,754 (n=6/10) | **shipped** |
| S1: `TvView` invisible for the first frame, shown 60 ms after | the session callback comes sooner without the video surface | 437 (n=6) | 1,735 / 1,786 (n=6/10) | rejected: the gain did not repeat in the full bench |

Rollback: v0.5.0 is a single build (no `productFlavors`, brand checks on `Build.MANUFACTURER`), with
`SOURCE_CHECK_MS = 2500`. `install.sh` refuses a lower `versionCode`: `adb uninstall com.melies.tv` first.

### Smoothness (2026-11-28)

`scripts/bench-fluid.sh <device> 3` (Méliès on screen): channel list open, 10 down, 10 up, close,
then 4 zaps; `dumpsys gfxinfo` reset before each round.

| Variant | Hypothesis | TCL frames | TCL janky | TCL p90 / p99 | Verdict |
|---|---|---:|---:|---|---|
| v0.6.0 (T5) | — | 436–442 | 28–34 % | 24–30 / 36–42 ms | — |
| F1 `isVerticalFadingEdgeEnabled = false` | fading-edge layers cost the GPU | 437–444 | 30–39 % | 25–32 / 38–42 ms | rejected: no change |
| **F2 `isVerticalScrollBarEnabled = false`** | each key press makes the scrollbar fade out: ~19 redraws of the list | **34–36** | **3–14 %** | **9–26 / 18–105 ms** | **shipped** |

Found with `dumpsys gfxinfo com.melies.tv framestats`: Méliès draws nothing while idle (0 frames in
6 s, list open or not); one DPAD press drew 1 frame, then 19 more ~0.75 s later over 250 ms, the last
ones 15–56 ms (GPU-bound: `IssueDrawCommands` 17.7 ms median in slow frames). Two rounds each, A/B/A.
The 105 ms p99 is the list's first opening (first round only). On the Sony (Android 9) the list drew
~34 frames with or without F2 (janky 6–12 %): F2 is neutral there.

### Cold start: C1 no starting window, no open animation (2026-11-28)

`res/values/themes.xml` (`Melies`: `windowDisablePreview`, `windowAnimationStyle @null`). A/B/A/B,
TCL `bench.sh ... 3 --cold`, Sony `scratchpad`-style phase breakdown (4 cold starts a round):

| | TCL cold tune / play | TCL warm play | Sony first frame / tune / lock |
|---|---|---|---|
| F2 | 485, 481 / 910, 908 | 648 | 592 / 630 / 1,688 (n=8) |
| **C1** | **433, 402** / 881, 901 | 600, 628 | **489 / 512** / 1,719 (n=8) |

The tune request goes out ~60 ms (TCL) and ~120 ms (Sony) sooner in every round; the picture still
comes when the tuner locks. Shipped: never slower, and the channel no longer animates in. C2 (move
the channel observer and list revalidation after the first frame) was not built: it moves a few ms
of main-thread work, far below the ±100 ms cold-start noise.

## v0.6.2: zap loop, no source check on plain zaps (2026-12-19)

Operation: CH+/CH− to picture. Gate: unit tests, same channels reached, `bench-from-live.sh` still
gets its picture back. Budget: 3 variants. Baseline (v0.6.1 rebuilt 2026-12-19, 1 run per TV):

| TV | Key → tune request | Tuner after that |
|---|---:|---|
| Sony (`bench-sony.sh`, 6 zaps) | 9–12 ms (78 ms first) | lock 618–1,576 ms, video 1,376–3,520 ms |
| TCL (`bench.sh`, 6 zaps) | 736 ms incl. the `input` tool's start | play ~550 ms after the tune |

The app's own share of a zap is ~10 ms; the rest is the tuner and the broadcast (the wait for a
keyframe), so nothing was tried on that path. What the baseline did show on TCL: `BURST_3CH_UP`
with 4 tunes instead of 3. The 1 s source check (v0.6.0, T1) retuned the last channel when it had
no tracks yet; the picture on that channel normally comes 0.6–2.7 s after the tune.

| Variant | Hypothesis | Bursts with a retune | Correct? | Notes |
|---|---|---:|---|---|
| baseline | check armed after every tune | 2 of 11 | yes | the retune restarts the wait for the picture |
| Z1: check armed only for tunes within 2.5 s of the first tune after a stop | TCL's app releases its session once, at our start; later zaps have nothing to fix | **0 of 18** | yes | **promoted** |

Rerun (A/B, 18 bursts each, same night): baseline 2 of 18 with a retune, Z1 0 of 18. Totals: baseline
4 of 29, Z1 0 of 36. Median picture after the third tune 1,302 vs 1,080 ms, within the channel's
own spread (0.6–4.5 s): the gain is the removed retunes, not the median.

Not tried, as within noise: a shorter `ZAP_SETTLE_MS` (150 ms) would send a rapid burst's last tune
~70 ms sooner, against 0.6–4.5 s of tuner time to the picture.

Gate with Z1: `bench-from-live.sh 192.168.1.X:5555 3` → restore 1,145 ms, video 3,944 ms (T1
had 3,839–3,922). Sony is untouched (the check is TCL-only). Not measured: a zap within 2.5 s of a
start can still be retuned. Rollback: arm the check in `tune()` unconditionally (`sourceCheckUntil`).

```bash
# 3 spaced CH+ from channel 18; count the `TvInputSession: onTune:` lines (3 = no retune)
adb -s $dev shell "input keyevent 8 15 66; sleep 3; logcat -c; input keyevent 166; input keyevent 166; \
  input keyevent 166; sleep 4.5; logcat -d -s com.tcl.tvinput.TvInputSession:D" | grep -c onTune:
```

## v0.6.2 full baseline, and Rust (2026-12-20, nothing promoted)

`scripts/bench.sh 192.168.1.X:5555 com.melies.tv/.MainActivity 3 --cold` (TCL C06):

| Metric | v0.6.2 | Earlier best |
|---|---:|---:|
| Cold start `tune_ms` / `play_ms` | 373 / 866 | 402–433 / 881–901 (C1) |
| Warm resume from Home `tune_ms` / `play_ms` / `cpu_ms` | 164 / 574 / 90 | 162 / 597 / 60 |
| Single zap `tune_ms` / `play_ms` | 737 / 1,254 | 706 / 1,263 |
| Spaced 3× `CH+` (`tune_ms` / `play_ms`, tunes) | 3,184 / 3,326, 3 | 3,053 / 3,169 |
| Janky frames, `p50 / p90 / p99` | 0 %, 6 / 10 / 12 ms | 0 %, 6 / 8 / 10 ms |
| CPU across 6 zaps | 490 ms | 270–290 ms (v0.2–0.3) |

Every latency is at its earlier best, so no variant was built. The zap CPU is higher than in v0.3
but is not on the path to the picture: per thread over 6 zaps, RenderThread 130 ms and main 110 ms
(the banner and logo, drawn after `tune()` has gone out), GC 70 ms.

Rust (`rust-anything analyze .`, v6.1.0): "No unit is a safe first port yet". The main unit is
blocked (Android framework classes have no Rust equivalent) and the two "ready" units are the
`Brand.kt` constants. The one piece of plain computation is `downloadGuide` (gunzip + XML, a few
seconds of CPU on the TCL), which runs at most twice a day on its own thread, 10 s after a start,
and is on no path the viewer waits for; a JNI library would also multiply the 36 KB APK. Not ported.
