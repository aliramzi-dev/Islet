# Islet sync protocol v1 (cloud server, future paid tier)

Not used by the current clients: they sync through a shared folder or Google Drive, see SYNC-DRIVE.md.

Goal: every device works fully offline, and changes meet through a cloud server over any network (no shared
Wi-Fi needed). Nothing the user wrote is ever silently lost.

## Server
`server/` (Python FastAPI + SQLite, deployable on any VPS behind HTTPS/Caddy). Base URL is a client setting.
Dev/test: `python server/app.py` on the PC (port 8787). Tablet over USB: `adb reverse tcp:8787 tcp:8787`, then the
tablet uses `http://127.0.0.1:8787`.

All endpoints are JSON. Except auth, send `Authorization: Bearer <token>`.

| Method | Path | Body → Response |
|---|---|---|
| POST | /v1/auth/register | `{email,password,device_name}` → `{token,device_id}` |
| POST | /v1/auth/login | `{email,password,device_name}` → `{token,device_id}` |
| POST | /v1/sync | `{since, changes:[Change]}` → `{seq, changes:[ServerRec]}` |
| GET | /v1/wait?since=N | long-poll up to 25 s; returns `{seq}` as soon as server seq > N (realtime trigger) |
| GET | /v1/devices | `[{device_id,name,last_seen,current}]` |
| DELETE | /v1/devices/{id} | revoke a device's token |
| GET | /v1/export | every record of the account (data export) |
| DELETE | /v1/account | `{password}` → deletes the account and all data |

`Change = {kind:"notes|tasks|reminders|days", id, base_seq, fields:[...], record:{...}}`
- `record` = the full record exactly as stored in data.json (no `_`-prefixed keys; the server strips them).
- `base_seq` = the `seq` this device last received for this record (0 if never synced).
- `fields` = names of the fields this device changed since `base_seq` (its local dirty set), e.g. `["text","updated"]`.
  For a brand-new record, send all field names.

`ServerRec = {kind, id, seq, record}`: the server's authoritative merged record.

## Merge rules (server, per record)
- The server keeps a per-field seq. If a field in `fields` was **not** changed on the server after `base_seq`, it is applied.
- If it **was** changed concurrently (both sides edited the same field):
  - `strokes`: never conflicts. The result is the union by stroke id, minus every id in `erased` (the union of both sides).
    Clients must therefore record erasures in `erased: [strokeId,...]` on notes/days, not just drop strokes.
  - `text` / `title` of **notes**: the newer `updated` stays in place. The other version becomes a **new note** titled
    `"<title> (conflict copy)"`, so both versions survive.
  - `text` of **days**: the newer one stays, and the other is appended below a line `— conflict copy —`.
  - Anything else (done, due, at, pinned...): last writer wins by `updated`.
- `deleted:true` is ignored when the server holds concurrent content edits (an edit beats a delete, so no data is lost).
- Every accepted change increments the account `seq` and stamps the record with it.

## Client contract
- Local record metadata (stored locally, never sent): `_seq` (last server seq of this record) and
  `_dirty` (a set of changed field names). Every local edit adds field names to `_dirty` and bumps `updated`.
- A sync cycle: send all records with a non-empty `_dirty`, plus `since` = the stored account cursor.
  For each returned ServerRec: if the local record was **not** edited again while the request was in flight,
  replace it with the server record, set `_seq=seq` and clear `_dirty`. If it was edited, keep the local edits, set
  `_seq=seq` and keep `_dirty` (they go up next cycle). Store `since = response.seq`.
- Triggers: app start, 2 s after any local edit (debounced), app resume/foreground, a `/v1/wait` long-poll loop
  while the app is running (Windows always, Android while visible), and Android JobScheduler every 15 min
  (network required). Back off exponentially on errors (max 5 min). Never block the UI.
- Show sync status: "Synced · 2 min ago" / "Syncing…" / "Offline — changes saved". Account sign-in, server URL
  and device list (with revoke) live in Settings.
- Token storage: Windows DPAPI (`ProtectedData`, CurrentUser). Android: app-private storage encrypted with an
  Android Keystore AES key.
- Reminders: every device schedules its own alarm from synced data. When one device marks a reminder done,
  the other devices cancel their alarm after sync (and drop the notification if it is showing).
