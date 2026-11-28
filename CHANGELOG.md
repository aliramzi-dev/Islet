# Changelog

## 1.0.0 - 2026-11-28

First public release.

### Windows
- Desktop widgets: Notes, To-Do, Calendar, Reminders, Timer/Stopwatch and a Quick action button.
- Resizable widgets with free sizing and Small / Medium / Large presets, per-widget opacity and placement
  (desktop layer, on top, normal). Desktop-layer widgets survive Win+D.
- One widget panel with an on/off switch per widget (tray icon click or Ctrl+Alt+W).
- Timer with 15m / 30m / 1h / 1h 30m presets and a custom length; running timers collapse into a draggable
  always-on-top pill.
- Calendar in Gregorian or Persian (Jalali) mode, using an OS-independent jalaali algorithm. No holidays.
- Optional local notifications to the "Dynamic" companion app on 127.0.0.1:47890.
- `ISLET_DATA` environment variable to keep all app data in a custom folder.

### Android
- Home-screen widgets: combined Islet stack plus separate Timer, Tasks, Month, Note, Quick and Next widgets.
- Ink notes with S Pen support (pressure, pen / highlighter / eraser, side button = eraser).
- Reminders with alarms and an overlay timer pill.

### Sync
- Folder sync through any synced folder (Syncthing, OneDrive, ...): one file per device, per-field CRDT merge.
- Optional Google Drive (appDataFolder) sync for builds that include an OAuth client.
- Verified across phone, tablet and PC.
