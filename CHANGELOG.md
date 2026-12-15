# Changelog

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
