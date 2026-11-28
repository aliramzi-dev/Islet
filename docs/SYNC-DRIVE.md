# Islet sync v2: the user's own Google Drive (replaces SYNC.md for the clients)

No server of ours. Each user syncs through the hidden **appDataFolder** of their own Google Drive.
Scope: `https://www.googleapis.com/auth/drive.appdata` (+ `openid email`). Works on any network.
`server/` stays in the repo as a possible future paid tier. Clients don't use it.

OAuth client: a Google "Desktop app" client of your own Google Cloud project (publish the consent screen **In production**,
otherwise refresh tokens expire after 7 days). The Drive API must be enabled in that project. File:
`secrets/oauth-client.json` (shape: `docs/oauth-client.example.json`), embedded at build time (Windows: csc /resource;
Android: copied into the APK assets by Gradle). The file is git-ignored; never commit it. Without it the app builds and
runs normally, shows "Sync not configured" for Google sign-in, and folder sync still works. The published binaries are
built without a client.

## Files in appDataFolder
`islet-<deviceId>.json.gz`: written **only** by that device. It holds the device's full merged state:
```json
{"v":2,"device":"<uuid>","name":"Ali's PC","written":1763100000000,
 "state":{"notes":[...],"tasks":[...],"reminders":[...],"days":[...]}}
```
No two devices ever write the same file, so Drive write conflicts are impossible. Each state is a CRDT, so
merging any set of device files in any order gives the same result.

## Record metadata (CRDT)
Every record (data.json fields) also carries:
- `_m`: `{field: [ts, dev, base]}` for every scalar field (title, text, done, due, at, pinned, date, deleted, …).
  `ts` is a hybrid clock (ms), `dev` is the device id, and `base` is `h(previous value)` for text fields
  (`title`, `text`), else "".
- `strokes`: a set of strokes keyed by id. `erased`: the set of erased stroke ids (tombstones, kept forever).

`h(s)` = the first 16 hex characters of SHA-1 over the UTF-8 bytes of `s` (null or missing → "").

**Local edit** of field f to value v: `_m[f] = [hlc(), myDev, (f is title/text) ? h(oldValue) : ""]`, then
`updated = max(updated, ts)`. `hlc()` = `max(nowMs, lastTs + 1)`. `lastTs` is persisted and raised to the max ts
seen in every merge, so an edit is always newer than anything this device has already seen (survives clock skew).
*Clarified (Windows client, 2026-11-14):* `oldValue` for title/text = the value as of this device's last upload/merge,
not the previous keystroke. The base stays fixed across a run of local edits until the next write/merge; otherwise a
multi-keystroke edit would produce a fake conflict copy on the other device.
Erase stroke s: add s.id to `erased` and remove it from `strokes`. New stroke: add it to `strokes`.
Records created before v2 (no `_m`): treat every field as `[updated, "", ""]`.

## Join(a, b) of the same record (must be identical in C#, Java and the Python reference)
1. For each scalar field present in either side: the winner is the side with the larger `(ts, dev)` (ts numerically,
   then dev as an ordinal string). The value and `_m` come from the winner.
   *Clarified:* "scalar fields" = the data.json fields (notes: title,text,pinned,deleted; tasks: title,done,due,deleted;
   reminders: title,at,done,deleted; days: date,text,deleted) plus any key of either `_m` that is present in the record. A field
   present on one side only is taken from that side. A field without an `_m` entry (legacy) counts as `[updated, "", ""]`.
   If `(ts, dev)` are equal and the values differ, the larger canonical-JSON string of the value wins.
   Every output record carries a full `_m` (a record seen on one side only is still passed through `join(r, r)`).
2. **Text conflict** (`title`/`text` of notes, `text` of days): if both sides have the field, the values differ, the
   loser's value is non-empty, and `h(loser.value) != winner.base` → the edits were concurrent, so the loser is
   preserved as a **conflict-copy note**: `id = "cc-" + sha1(kind + ":" + recordId + ":" + field + ":" + h(loser.value))[:24]`,
   `title` = (the note's winning title, or `"Day " + date` for days) + `" (conflict copy)"`, `text` = the loser's value
   (when field is `title`: title = loser title + " (conflict copy)" and text = the winner's text),
   strokes `[]`, erased `[]`, `deleted=false`, every `_m` entry = `[loser.ts, loser.dev, ""]`,
   `created = updated = loser.ts`. The id is deterministic, so every device creates the same copy.
   *Clarified:* `kind` in the id is the state key (`"notes"` or `"days"`), `recordId` is the joined record's id. The copy is always
   a **note** (it goes into `notes`, also for days), with exactly the fields `id,title,text,pinned(false),strokes,erased,deleted,
   created,updated,_m` and `_m` keys `title,text,pinned,deleted`. "Winning title/text/date" means the value after rule 1. Day copy:
   title = `"Day " + date + " (conflict copy)"`, text = loser's text. Copies are queued and joined into `notes` one by one, so a
   copy that exists on both sides is joined like a normal record. Associativity holds for records with a consistent history; mixing
   unrelated histories of one record id may produce different copies depending on merge order (the base check is pairwise).
3. `strokes` = the union by id of both sides minus `erased`, sorted by id. `erased` = the union, sorted ascending.
   *Clarified:* `strokes`/`erased` are emitted (both) iff either side has either key. A stroke id on both sides: the larger
   canonical JSON wins. Stroke numbers in vectors are integers (avoid float formatting differences).
4. **Edit beats delete:** if the winning `deleted` is true and any other field's winning ts > deleted's ts,
   the output is `deleted=false` with `_m.deleted = [thatMaxTs, thatDev, ""]`.
   *Clarified:* "other fields" = every scalar field except `deleted`; the max is by `(ts, dev)`, so `thatDev` is the dev of the
   greatest one. Equal ts does not resurrect (strictly greater only). Rule 4 runs after rule 2 (copies already made are kept).
5. `updated` = the max of both sides. `created` = the min of both sides. Unknown fields: kept, winner by `updated`.
State join = per-kind union of record ids, joining records present on both sides, plus every conflict copy (a copy that
already exists is joined like any record).
*Clarified:* the output state has all four kinds (missing = `[]`), each sorted by id. `canon()` = JSON with sorted keys,
separators `(',',':')`, no ASCII escaping, the four record lists sorted by id.

Reference implementation and test vectors: `sync/merge_ref.py` and `sync/vectors.json`. Both clients must reproduce
every `expected` exactly (compare after canonical JSON: keys sorted, records sorted by id).

## Sync loop (each device)
1. List appDataFolder: `GET https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&fields=files(id,name,md5Checksum,modifiedTime)`.
2. Download each `islet-*.json.gz` (other than its own) whose `md5Checksum` changed since the last cycle
   (`GET .../files/<id>?alt=media`), and join it into local state.
3. If the local state changed since this device last wrote its file, upload its own file (create once with
   multipart `parents:["appDataFolder"]`, then `PATCH https://www.googleapis.com/upload/drive/v3/files/<id>?uploadType=media`).
4. Persist the state + md5 map + lastTs + own file id.
When: on start, 3 s after a local edit (debounced), on resume/foreground, every 20 s while running (Windows: always;
Android: while visible), Android JobScheduler every 15 min (with network). Exponential backoff, max 5 min.
Never block the UI. Status line: "Synced · 2 min ago" / "Syncing…" / "Offline — changes saved" /
"Sign in with Google to sync" / "Sync not configured" (no oauth-client.json).

## Google sign-in (OAuth 2.0 installed app, PKCE S256, same Desktop client on both platforms)
- Open the system browser (Android: ACTION_VIEW intent, never a WebView) at
  `https://accounts.google.com/o/oauth2/v2/auth?client_id=…&redirect_uri=http://127.0.0.1:<port>&response_type=code&scope=https://www.googleapis.com/auth/drive.appdata%20openid%20email&code_challenge=…&code_challenge_method=S256&access_type=offline&prompt=consent`
  while the app listens on a random loopback port (Windows: TcpListener; Android: ServerSocket on 127.0.0.1;
  the Android app stays alive in the background while Chrome is in front).
- Exchange the code at `https://oauth2.googleapis.com/token` (client_id, client_secret, code, code_verifier,
  redirect_uri, grant_type=authorization_code). Keep the refresh_token encrypted (Windows DPAPI, Android Keystore
  AES-GCM) and refresh the access token when it expires. Email from the id_token payload.
- Settings/Account: signed-in email, Sync now, last sync, device list (from file names + `name`), Sign out
  (deletes the tokens only, never data).

## Folder mode (no Google: Syncthing / OneDrive / any synced folder), 2026-11-14
Same files, same CRDT, same loop. Instead of appDataFolder the client uses a folder the user picks; a third-party sync
tool copies the files between devices. Exclusive with Google (choosing a folder resets md5/fileId/written state).
- Windows: `drive.json` key `folder` (path). List = `islet-*.json.gz` in the folder, "md5" = `lastWriteUtcTicks:length`.
  Own file written to `<name>.tmp` then File.Replace/Move (atomic). Missing folder → status "Sync folder not found".
- Android: prefs `sync/folder` = SAF tree URI (ACTION_OPEN_DOCUMENT_TREE + persistable permission). "md5" =
  `lastModified:size`. Own file created once, then overwritten in place (`"wt"`, not atomic). Unreadable folder →
  State FOLDER_BAD.
- A file that fails to read or gunzip (half-copied by the sync tool) is skipped without storing its md5, so it is
  read again next cycle. Sync-tool conflict copies (e.g. `islet-x.sync-conflict-….json.gz`) are just joined; harmless.
- Tested 2026-11-14: tablet ⇄ Windows build through one folder, both directions.
- Tested 2026-11-14 evening, 3 devices over Syncthing 2.1.7 (PC) + Syncthing-Fork 2.1.7.0 (S23 Ultra, Tab S7), folder id
  `islet-sync`, Android path /storage/emulated/0/IsletSync: a note made on the phone reached the PC and tablet, and a
  note made on the tablet reached the phone and PC. Android merges on open, every 20 s while visible, ~15 min in background.
  During the test the devices reached the PC through `adb forward tcp:22001/22002 → 22000`. Sync without the cable was NOT tested.

## Reminders across devices
Every device schedules alarms from the merged state. Marking done on one device cancels it elsewhere after the next sync.
