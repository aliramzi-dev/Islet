<p align="center">
  <img src="docs/icon.png" width="112" alt="Islet icon">
</p>

<h1 align="center">Islet</h1>

<p align="center"><b>Calm desktop &amp; home-screen widgets for notes, tasks, calendar and focus, synced across Windows and Android.</b></p>

<p align="center">
  <img alt="Windows 10/11" src="https://img.shields.io/badge/Windows-10%20%7C%2011-0078D4?logo=windows&logoColor=white">
  <img alt="Android 10+" src="https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white">
  <img alt="License: proprietary" src="https://img.shields.io/badge/license-proprietary%20(source--available)-lightgrey">
  <a href="https://github.com/aliramzi-dev/Islet/releases"><img alt="Release" src="https://img.shields.io/github/v/release/aliramzi-dev/Islet?include_prereleases&label=release"></a>
</p>

<p align="center">
  <img src="docs/screenshots/hero.png" alt="Islet widgets on a Windows desktop: Calendar, Notes, To-Do and Timer" width="900">
</p>

Islet puts small, quiet, floating widgets on your desktop and on your phone or tablet home screen. Notes, tasks, a
calendar, reminders and a focus timer live in one place, work fully offline, and meet through a folder you already
sync (Syncthing, OneDrive, ...). There is no account and no server.

## Features

- **Notes**: typed notes with search and pinning; on Android, ink notes with the S Pen (pressure, pen, highlighter, eraser).
- **To-Do**: tasks with due dates, overdue highlighting and a done list.
- **Calendar**: month view with dots for tasks and reminders. Gregorian or Persian (Jalali) mode, no holidays, with its
  own OS-independent Jalali algorithm.
- **Reminders**: title, date and an alarm, scheduled on every device from the synced data.
- **Timer and stopwatch**: presets 15m / 30m / 1h / 1h 30m plus a custom length. A running timer collapses into a
  draggable always-on-top pill.
- **Resizable widgets**: free resize or Small / Medium / Large presets, per-widget opacity and placement.
- **Desktop-layer widgets** on Windows that survive Win+D.
- **One widget panel** with an on/off switch for every widget (tray click or `Ctrl+Alt+W`).
- **Offline first, folder sync**: per-field CRDT merge, tested across phone, tablet and PC.

## Widgets gallery

| | | |
|:--:|:--:|:--:|
| <img src="docs/screenshots/widget-calendar.png" width="260"><br>Calendar | <img src="docs/screenshots/widget-notes.png" width="260"><br>Notes | <img src="docs/screenshots/widget-todo.png" width="260"><br>To-Do |
| <img src="docs/screenshots/widget-timer.png" width="260"><br>Timer | <img src="docs/screenshots/widget-reminders.png" width="260"><br>Reminders | <img src="docs/screenshots/widget-calendar-persian.png" width="260"><br>Persian (Jalali) calendar mode |
| <img src="docs/screenshots/panel.png" width="260"><br>Widget panel (`Ctrl+Alt+W`) | <img src="docs/screenshots/widget-quick.png" width="110"><br>Quick action | |

On Android the same modules are available as home-screen widgets: a combined Islet stack plus separate Timer, Tasks,
Month, Note, Quick and Next widgets.

## How it works

Everything is stored locally in a single `data.json` per device with four collections: `notes`, `tasks`, `reminders`
and `days` (the per-day note). Records are soft-deleted, unknown fields are preserved, and saves are debounced and
atomic. Every field of a record also carries merge metadata `_m` (`[timestamp, device id, base hash]`).

Sync works through a shared folder. **Each device writes exactly one file, `islet-<deviceId>.json.gz`, and only reads
the others**, so file-level write conflicts cannot happen. A third-party tool (Syncthing, OneDrive, ...) moves the
files; Islet merges them.

```mermaid
flowchart LR
    PC["Windows PC<br/>data.json"] -- "writes islet-pc.json.gz" --> F[("Synced folder<br/>Syncthing / OneDrive / ...")]
    PH["Android phone<br/>data.json"] -- "writes islet-phone.json.gz" --> F
    TB["Android tablet<br/>data.json"] -- "writes islet-tablet.json.gz" --> F
    F -- "other devices' files" --> PC
    F -- "other devices' files" --> PH
    F -- "other devices' files" --> TB
```

Merging is a per-field CRDT join, so the result is the same on every device in any order:

- **Scalar fields** (title, done, due, pinned, ...): the newest write wins per field, by hybrid clock then device id.
  Two devices editing different fields of the same task both keep their change.
- **Text conflicts** (note title and text): when two devices edited the same text concurrently, the newer version stays
  and the other one is preserved as a separate note titled "... (conflict copy)". Nothing is silently lost.
- **Ink strokes**: a union by stroke id minus the erased set.
- **Edit beats delete**: an edit made after a delete brings the record back.

Windows and Android implement the same join (C# and Java) and are checked against a Python reference and shared test
vectors (`sync/merge_ref.py`, `sync/vectors.json`). Details: [docs/SYNC-DRIVE.md](docs/SYNC-DRIVE.md).

## Installation

### Windows 10 / 11

1. Download `Islet.exe` from the [Releases](https://github.com/aliramzi-dev/Islet/releases) page. It is a single
   portable file and needs only the .NET Framework 4.8 that ships with Windows.
2. Run it. Windows SmartScreen may warn that the app is from an unknown publisher because the exe is not code-signed:
   choose **More info, Run anyway**.
3. Open the widget panel with the tray icon or `Ctrl+Alt+W` and switch widgets on.

App data lives in `%APPDATA%\Islet`. Set the `ISLET_DATA` environment variable to use another folder.

### Android 10+

1. Download `Islet.apk` from the Releases page on your device.
2. Allow **Install unknown apps** for your browser or file manager when prompted, then install.
3. Long-press the home screen, open **Widgets**, find **Islet** and add the widgets you want.

### Sync (optional)

1. Pick a folder that is already synced between your devices (a Syncthing folder, a OneDrive folder, ...).
2. In Islet open **Account &amp; sync** (Windows widget panel) or the sync settings (Android) and choose that folder on
   every device.
3. Each device writes its own `islet-<id>.json.gz` into the folder and merges the others automatically.

## Usage

- **Widget panel**: `Ctrl+Alt+W` or the tray icon. One switch per widget, plus the timer pill and sync.
- **Sizes**: drag the edges to resize freely, or right-click a widget for the Small / Medium / Large presets, opacity
  and placement (Desktop, On top, Normal).
- **Timer pill**: start a timer and it collapses into a small always-on-top pill you can drag anywhere. Turn it off in
  the widget panel.
- **Calendar mode**: right-click the tray icon and pick Gregorian or Persian (Solar Hijri). The week start follows the
  mode and can be changed.

## Build from source

Windows (no Visual Studio or SDK needed, uses the C# compiler that ships with .NET Framework):

```bat
windows\build.cmd [output.exe]
```

Android (JDK 17, Android SDK 35, Gradle 8.9 or newer; the project uses Android Gradle Plugin 8.7.2):

```bat
cd android
gradle assembleDebug
```

Optional Google Drive sync needs your own Google OAuth "Desktop app" client. Copy
[`docs/oauth-client.example.json`](docs/oauth-client.example.json) to `secrets/oauth-client.json` (git-ignored) before
building. Without it the app builds normally, Drive sign-in shows "Sync not configured", and folder sync still works.
The published binaries are built without a client.

Tests: `python sync/test_merge_ref.py`, `python server/test_sync.py`, `android/test-merge.cmd`.

## Roadmap

- Cloud sync tier (hosted, account based). A FastAPI + SQLite reference server is already in `server/`; it is not used
  by the current apps.
- Code-signed Windows build.
- More widget sizes and themes.

## License

Islet is a commercial product. The source is published for viewing and personal evaluation only; redistribution and
commercial use require written permission. Copyright (c) 2026 Ali Ramzi. All rights reserved. See [LICENSE](LICENSE).
