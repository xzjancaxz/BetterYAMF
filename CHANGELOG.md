# Changelog

## 1.5.8

- External links/app launches from an app hosted in a YAMF window now open the
  target app in a **new freeform YAMF window** while the original window stays
  unchanged. The original `Intent` (action, data/URI, extras, flags) is
  preserved on the fresh VirtualDisplay. Same-app navigation, result-returning
  flows (file pickers/OAuth/permission prompts) and protected system UI keep
  their original in-window behavior; a Resolver/Chooser stays in the source
  window and the chosen target opens in the new window.
- Restored the minimal self-scoped `AccessibilityService` keep-alive used by
  YAMFsquared/reYAMF (empty callbacks, `canRetrieveWindowContent=false`,
  package filter to BetterYAMF only). It has no persistent notification,
  starts/refreshes the sidebar service when connected, and is exposed through
  an "Open Accessibility settings (keep alive)" button in Settings. Battery
  optimization exemption and the restore alarm remain as fallback.
- Added strings in default/Chinese resources and disabled the old manifest
  label hardcoding; version bumped to 1.5.8 (versionCode 38).
- Release CI now runs the release build/lint and the debug unit tests in
  separate sequential Gradle invocations, avoiding intermittent Room KSP
  schema-export truncation races between variants.


## 1.5.7

Stability, security and sidebar hardening from the v1.5.6 audit.

### System and bridge safety
- Contained uncaught exceptions in `runMain`/`runIO` coroutines (SupervisorJob
  + exception handler + guarded entry points) so a failed callback can no
  longer take down `system_server`; guarded `getAppIcon` on a worker executor
  and validated `Instances` before window operations.
- Scoped the `HIDE_NON_SYSTEM_OVERLAY_WINDOWS` exemption to YAMF overlays over
  apps hosted on a managed virtual display (checked through
  `WindowManagerService.setHideOverlayWindows`), so apps on the main display
  keep their requested anti-overlay protection while the sidebar remains
  visible over hosted windows.
- Removed the raw manager binder from `launcher_link` (the launcher only needs
  the per-boot token), restricted the launcher allowlist to supported launchers,
  redacted token values from logs, caught proxy failures with safe defaults,
  closed rejected `SharedMemory` descriptors, added open-count death recipients
  and retried the app provider handshake with backoff.
- Moved the sidebar restore alarm to a non-exported receiver.

### Launcher, Back and sidebar
- Taskbar/popup hooks now honour their live enable flags and only swallow the
  original click when the signed bridge broadcast was delivered.
- Fixed landscape API 34 gesture coordinate detection, stopped cancelling flings
  on the same `ACTION_UP`, and cancelled pending rotation-cleanup timers as soon
  as the user touches the launcher.
- Increased the synthetic Back marker window to 3 s and require an exact task
  match (no wildcard when the task id is unknown).
- Finished the active Quickstep controller on abort instead of leaking it.
- Sidebar menu height is now computed from the available display height, drag
  clamping cannot throw on short screens, and dimensions are refreshed after
  rotation. Closing the menu is idempotent with a fallback timer, so tapping
  the picker dots during the close animation cannot leave an overlay stuck.
- Favorites now match `userId` as well as component, orphan/unavailable
  favorites are pruned, and a second tap during close no longer opens a window
  twice. The embedded picker caches labels off the main thread with debounced
  filtering.
- Avoided repeated restore alarms when the overlay could not attach, removed
  the dead 3 dp touch band and aligned overlay/gesture config ranges.

### Config, window and release engineering
- `ConfigStore` normalizes reads, caches only writes accepted by the module,
  uses the cache during slow boot/restore and survives binder errors; Reset
  updates the cache and text fields save on `onPause`; low-density DPI reduction
  no longer overflows.
- `AppWindow`: exact launcher/default-home matching, reset skips pinned/mini/
  collapsed windows and accounts for frame insets, capture concurrency/bitmap
  guards, trusted-overlay transaction close, `preserveHostedTaskOnDestroy`
  set only after a successful move, and collapse/minimize transition guards.
- Preview workflow uses a global concurrency group; release validation checks
  the exact CHANGELOG heading, a positive `versionCode`, the fixed certificate
  SHA-256 and runs `lintRelease`; `.gitignore` excludes signing material and
  logs; docs wording and the instrumented sample test were corrected.


## 1.5.6

- Fixed the sidebar bar and menu being separated from the right edge in
  landscape: the display cutout reduced `resources.displayMetrics.widthPixels`
  to 2294 while overlay windows use full 2400 px display coordinates. Sidebar
  and menu positioning now uses the full physical display bounds including the
  cutout, and the bar repositions immediately on configuration changes.
- Horizontal menu positioning/dragging also uses the full display width, so the
  favorites card and embedded picker sit flush against the edge in landscape.


## 1.5.5

Sidebar recovery, favorites capacity and chrome-only rounded corners.

### Sidebar reliability
- Fixed the sidebar bar/window disappearing after a reboot or after swiping
  the BetterYAMF task away from recents: the bar window now stays attached
  until the menu window is actually added, and the bar is restored before the
  menu window is removed, so the process never has zero overlay windows (the
  system killed a task-removed process at that gap with `remove task`).
- The menu-open watchdog keeps the bar attached if the menu service fails to
  appear; `SidebarMenuService` handles reused stopping instances by reattaching
  the menu window.
- Added automatic sidebar restore: if the service is stopped while the sidebar
  is enabled, an alarm wakes `BootReceiver` after a short delay and restarts the
  bar. Disabling the sidebar persists `enableSidebar=false` first, so it does
  not restore intentionally.
- Cached the last valid config locally so a cold-started service before the
  module binder is linked does not jump to default position/settings.

### Favorites
- Raised the favorite limit from 10 to **20** across the transactional Room
  limit, picker checks, full-favorites strings (default English resources plus partial Chinese) and the sidebar
  grid (now scrollable inside the menu card).

### Window corners
- `windowRoundedCorner` now applies only to the **top header corners** (where
  the buttons are) and the **bottom footer corners** (handle/controls).
- The content surface between them is square and full width: removed content
  clipping, native `SurfaceView` corner radius, corner wedge views and
  `bottomCornerFill`, eliminating black corner squares and wallpaper leaks at
  the header/content and content/footer seams.


## 1.5.4

Security, reliability and maintainability audit follow-up.

### Security and bridges
- Replaced the broken broadcast UID check (`getSentFromUid` returns -1 on this
  ROM) with a per-boot launcher bridge: the token is returned only to allowed
  launcher UIDs through the app provider handshake and never placed in an
  implicit broadcast; launcher requests are signed with HMAC-SHA256 plus a
  single-use nonce/timestamp; config and force-normal broadcasts are
  package-targeted and validated against the token. Unauthenticated broadcasts
  from shell/third-party apps are ignored.
- The app-to-module config provider now cleans up binder links and its
  screenshot API validates SharedMemory size, filename and caller.
- Sidebar/AppList overlays are non-exported; backup is disabled so local
  favorites/config never leave the device.

### Configuration and stability
- Single ConfigValidator for load/update: flags, window mode/surface view,
  sizes, corners, gestures, sidebar values, animation speed, hook booleans and
  API 37 legacy window mode are clamped; malformed JSON falls back safely.
- Legacy surface-view migration runs once from raw JSON (no double inversion);
  config is written with temp+fsync+rename off the main thread.
- Launcher bridge connections, config broadcasts and settings hot-swap work
  after reboot; overlay exemption is limited to BetterYAMF's own overlay so
  third-party overlays stay hidden for hosted apps.
- R8 enabled for release with conservative keep rules for the Xposed module,
  AIDL/Hilt/Room/Gson and reflection helpers; verified hooks, launcher bridge,
  sidebar, capture/back/close on a minified release build (APK ~4.3 MB vs
  ~16.9 MB debug).

### Sidebar, favorites and settings
- Room v5 uses stable package/class/user primary keys with a non-destructive
  4→5 migration (verified on device with all 9 favorites preserved), a backup
  table for unreadable legacy rows, transactional 10-favorite limit, reactive
  Flow and off-main icon/label loading with cancellable jobs.
- Sidebar drag side, closing guard, user picker sorting/switch/search label
  cache, app-list favorite feedback and favorite real-time add/remove fixed.
- Settings reset clears gesture overrides and pushes live config; launch/view
  choices persist immediately; switches/sliders guard rendering loops and
  save on release; MainActivity refreshes on resume; reboot dialog no longer
  shows an inert "do it yourself" tip.
- `BootReceiver` retries config readiness for a bounded ~5 s window; binder
  callbacks finish immediately when the module is not linked, avoiding stuck
  spinners.
- Sidebar service intentionally has no persistent FGS notification (per user
  decision); Android may stop it in the background, and launching the app or
  rebooting restores it. Removed stale FGS/REORDER_TASKS/SCHEDULE_EXACT_ALARM
  declarations and permissioncontroller scope entries.

### Tooling and docs
- Removed committed APKs, IDE/.kotlin logs and obsolete CurrentToFloating /
  TopDisplayId code; removed unused dependencies and invalid Maven repo.
- Release workflow validates tag format against Gradle version and CHANGELOG,
  requires a fixed release keystore for tagged releases, sanitizes artifact
  names, adds concurrency and gates lint; previews run tests/lint, use
  concurrency and prune all stale assets. No build log is published.
- README corrected (System Framework + launcher scope, no accessibility
  service, local-only storage, controls, license/third-party notice); missing
  Chinese translations expanded for the new picker and favorites settings (a few legacy strings remain English).


## 1.5.3

Sidebar and multi-window polish release.

### Sidebar
- The drag handle background now matches the sidebar card instead of showing a
  black square.
- Adding a favorite from the app picker updates the favorites column in real
  time; removing one keeps working in real time too.
- The search field in the sidebar now stays LTR when the sidebar is on the right
  side, so the cursor/text is no longer on the opposite side.
- The app picker is sorted alphabetically by app label.
- Added a **Sidebar Bar Height** slider below Sidebar Width (40-200 dp, default
  50 dp). It controls only the collapsed edge handle height.
- Added **Open Sidebar With** in Settings: **Tap** or **Swipe inward**. The
  swipe gesture works against the current screen edge and is excluded from the
  system back gesture.
- `SidebarService` now stays alive while the menu is open instead of being
  destroyed and restarted; the menu asks the running service to show the bar
  again. This fixes the sidebar disappearing after opening a window and the
  need for repeated taps to open it.
- The sidebar stays visible while a hosted app on a YAMF virtual display sets
  `HIDE_NON_SYSTEM_OVERLAY_WINDOWS` (for example Settings); normal windows on
  the main display keep the security behaviour.
- The floating-window back-gesture overlay strips are non-touchable, so they no
  longer block the sidebar at the screen edges.

### App and window controls
- Fixed Open Count: the callback is now oneway, added an explicit current-count
  getter, and the main screen refreshes it on resume and live on changes.
- Overflow menu: removed **Current to window** and **Telegram channel**; the
  **GitHub** entry now opens `https://github.com/xzjancaxz/BetterYAMF`.
- With several floating windows open, touching a lower window raises it above
  the others after the touch finishes (window re-added on top, touchable region
  reinstalled); the hosted app keeps rendering.

### Defaults
- Shipped defaults now match the current daily configuration: 300x400 window,
  100 DPI reduction, 10dp rounded corners, Colored Controller on, Hybrid launch
  method, SurfaceView, Legacy virtual display, Force Prevent Window Relaunch
  on, gesture thresholds 15%/30%, bottom-right drop corner, portrait Y 842,
  landscape Y 81, right sidebar with width 5, transparency 40, collapsed bar
  height 50, Swipe inward open mode, launch at boot on, Recents hook on.


## 1.5.2

Floating-window polish release: new bottom controls, navigation fixes, native
Smooth Freeform and updated defaults.

### Window controls
- Added a dark bottom bar matching the header with a Back button on the left and
  a Capture window button on the right. Capture saves only the hosted app's
  content to `Pictures/YAMF/YAMF_<timestamp>.png` (no YAMF chrome).
- While pinned, the Back and Capture buttons disappear and the bar becomes a
  compact opacity slider on the same 28dp dark bar. Opacity now goes from 5% to
  100% in 5% steps.
- Pinned windows now let touches in the content area pass through to the normal
  screen behind while the hosted app keeps running. The overlay window and its
  SurfaceView layer are marked as trusted overlays so Android 14 does not drop
  the touches as untrusted occlusion.
- The bottom bar follows the Colored Controller header colour.
- The Back button navigates inside the hosted app only. When there is no more
  in-app history it no longer closes the app: finishes that would empty the
  hosted task are cancelled only for the floating window's synthetic Back.

### Appearance and modes
- Colored Controller no longer paints a white header for apps with a light or
  white task background; those keep the default dark header with light icons.
- Fixed the white wedges outside the rounded window corners.
- Smooth Freeform now launches a native freeform window with its own system
  controls instead of drawing the legacy YAMF overlay card. The old fullscreen
  config spoofing and surface/input scaling hooks were removed.
- Launch Method Move Task, Start Activity and Hybrid all render correctly;
  TextureView reattaches its surface after unlock/restore.
- Added the Transient Taskbar hook.
- Removed the unused Force Show IME and Use App List options.
- Fixed the Flags dialog and enabled `VIRTUAL_DISPLAY_FLAG_PUBLIC` by default
  with a config schema v2 migration (flags 1669).
- Fixed Force Prevent Window Relaunch leaving the resumed activity without a
  visible window (black screen) after navigating back from a sub-activity.

### Defaults
- The shipped default configuration now matches the recommended daily setup:
  Colored Controller on, Hybrid launch method, SurfaceView, Virtual Display
  Legacy, Force Prevent Window Relaunch on, 320x420 default window, 120 DPI
  reduction, 10dp rounded corners, bottom-right drop corner, gesture thresholds
  15%/30%, sidebar on the right with width 6 and transparency 40, launch at boot
  on, and the Recents hook on.


## 1.5.1

### Windows
- Removed the side bars and the four corner drop zones shown while dragging a
  floating window. Dropping the card near an edge or corner no longer minimises
  or collapses it; use the header buttons instead. (The launcher gesture corners
  used to open apps in freeform are unchanged.)

## 1.5.0

Big floating-window update: automatic rotation, a pin button with opacity
control, and fixes for closing, unlocking and the gesture.

### Windows
- Automatic rotation for landscape apps: the virtual display keeps its rotation
  frozen and the window adapts to landscape or portrait according to the
  orientation requested by the activity. Content is no longer sideways and the
  card matches the real height.
- New manual rotate button in the header, next to the minimise button. In apps
  that support both orientations it works immediately; in locked apps it keeps
  the current size by swapping the long and short sides.
- Removed the three dots from the header. They are replaced by a pin button:
  grey when the window is free and white when it is pinned.
- While pinned the window cannot be moved or resized, it does not resize itself
  on rotation, the minimise, rotate, fullscreen and close buttons turn grey and
  stop responding, and the hosted app does not receive touches to avoid
  accidental taps.
- The bottom handle no longer closes or fullscreens the window: while unpinned it
  is only used to move it, and while pinned it becomes a window opacity slider
  (20%–100%). Unpinning restores opacity to 100% automatically.
- Closing with the X or the close gesture removes the app task: it no longer
  reappears fullscreen or flashes for a moment in the top-left corner.
- Resizing with the handles no longer loops between portrait and landscape; the
  chosen size is kept and automatic rotation does not interfere during the drag.
- Fixed the flash of another screen when opening from a gesture: the virtual
  display no longer starts a secondary launcher/wallpaper, and the card is
  created once the main display has finished its transition.
- The gesture now presses Home before creating the card, avoiding the ~10 s
  transition stall that left the window invisible.
- After unlocking the phone apps draw again (relaunched with CLEAR_TOP) and slow
  starting apps get more time before the window is closed.
- The virtual display is now public so Play Games can see it: games that look up
  their display through Google Play Services no longer crash when opened in a
  window.
- The card is kept on screen after rotating or resizing a landscape app.

### Sidebar
- No changes in this version.

## 1.4.0

Release focused on floating windows and the sidebar menu: the areas that were
most noticeable in daily use.

### Windows
- Fixed black content when opening from recents or with the gesture: the app is
  now opened on the virtual display as a new activity, which is the only path
  that actually draws on this ROM.
- Window bar with classic desktop icons: collapse, fullscreen and close, plus
  the three dots as the only drag handle.
- Removed the minimise button: its slot is taken by the collapse button.
- The resize handles are hidden when the window is collapsed; they used to keep
  catching touches on something invisible.
- The minimised bubble can now be dragged across the whole screen and no longer
  blocks touches to the apps behind it.

### Sidebar
- Mirror mode no longer reverses the app order: the layout is flipped, not the
  list.
- Flipping the menu side while it is open applies immediately, including the
  mirror and the tools card.

### Gesture
- The corner only activates when the gesture is really armed: upward movement
  and turn above the configured thresholds. Before, releasing inside the box was
  enough.

## 1.3.0

First stable version on the preview line. Most of the work went into floating
windows and the sidebar, where it was most noticeable in daily use.

### Windows
- Resizing also from the bottom-left corner. The window keeps its right edge
  fixed and the preview follows the finger, so it no longer grows the wrong way
  or leaves the screen.
- Resizing stopped shaking: dragging only moves the preview and the real size is
  applied when the finger pauses or is released.
- The freeform gesture can be released in any of the four corners.

### Gesture
- A normal upward swipe belongs to the system again, so recents open as usual.
  The corner only arms when you have swiped up a little and then turned to a
  side.
- Both thresholds are adjustable in Settings: how far to swipe up and how firm
  the turn must be.
- The task carousel no longer stays open behind the new window.

### Sidebar
- Width and transparency apply instantly, without restarting the bar.
- The bar can be dragged around the screen with a handle at the bottom of the
  menu: vertically free, always attached to one edge.
- Favourites become a two-column grid limited to ten apps.
- The three dots open an embedded app picker: search, tap to open in a window
  and long-press to pin.
- Tapping a pinned app opens it again (it used to close the menu and do
  nothing).
- Removed the empty tools card that used to sit next to the sidebar.

### Fixes
- The power switch now actually turns off the sidebar.
- Settings no longer revert when saved from another screen.
- Window Implementation Method is saved correctly.
- Fixed a task listener bug that could bring down the system when minimising a
  window.
- Floating windows are anchored to the top-left corner instead of staying
  centred.
