# Screen-time record bodies (v1)

The `body` of each `Change` (see README.md). Rules of README "JSON rules" apply: integers only, keys in the order
listed, absent optional keys omitted. Times are epoch milliseconds (UTC); `hourStart` is the epoch ms of the start of
the UTC hour. Merge: whole-record last-writer-wins by `Change.hlc`, except `reminder` and `settings`, which merge
field by field.

| `t` | `id` | `body` |
|---|---|---|
| `usage_hour` | `<deviceId>\|<appId>\|<hourStart>` | `{deviceId, appId, hourStart, seconds}` (`seconds`: integer, foreground time in that hour, 0..3600; stored as-is, minutes = seconds / 60 at read time) |
| `session` | session id | `{id, deviceId, appId, start, end}` |
| `app_meta` | `appId` | `{appId, name, category}` (`category`: Social, Video, Work, Games, Browsing, Music, Travel, Other) |
| `reminder` | reminder id | field map of the **changed fields only**: `{<field>: {v, h}}`, `h` the hlc of that field's last change; fields: `title, message, icon, trigger, days, from, until, devices, markDone, on, deleted` (a field with the newer `h` wins) |
| `reminder_event` | `<reminderId>\|<slot>\|<deviceId>\|<action>\|<at>` | `{reminderId, deviceId, slot, action, at}` (`action`: fired, done, snoozed, skipped); never edited |
| `device_meta` | `deviceId` | `{deviceId, name, kind, usageUntil, tracking, pickups?}` (`kind`: web, android, desktop; `usageUntil`: ms or null; `tracking`: ok, no_access, none; `pickups`: `{"YYYY-MM-DD": count}`, Android only) |
| `settings` | `settings` (one record) | field map as for `reminder`; fields `quietHours` (`{from?, to?}`, "HH:MM"), `timezone` (IANA), `displayName` |

Reminder field values: `title, message, icon` strings; `trigger` is `{"kind":"clock","every":<minutes|null>,"at":["HH:MM"]}`
or `{"kind":"screen","after":<minutes>,"pause":<minutes>}`; `days` 7 booleans, Monday first; `from`/`until` "HH:MM";
`devices` an array of device ids or null (all); `markDone`, `on`, `deleted` booleans.

Active window (`days`, `from`, `until`): `from` ≤ local time ≤ `until`, **both ends inclusive** (water every 60 min
09:00–19:00 fires 09:00, 10:00 … 19:00: 11 slots); `until` < `from` runs over midnight, and the day that counts is the
day the window started (a Friday-only 22:00–02:00 window is active at 01:00 on Saturday); `from` = `until` is all day.
Quiet hours (`settings.quietHours`) are `from` ≤ t < `to` and win over any reminder. A clock slot fires only within
10 min after its time and only while it is the latest slot (no burst after a device wakes); local times in a DST gap
move forward (an instant already taken is one slot), and a repeated autumn hour has one slot.

## Merge rules (every implementation)

- All times are integer milliseconds since the Unix epoch (UTC). `deviceId` is a UUID string (lowercase, hyphenated).
- Compare HLCs as plain strings (the fixed-width format makes string order the clock order); `hlcCompare`.
- **Whole-record last-writer-wins** (`usage_hour`, `session`, `app_meta`, `device_meta`): keep the body of the change
  with the greater `Change.hlc` for that `(t, id)`; an equal or older one is ignored. `reminder_event` is never edited:
  the first one seen for an id is kept.
- Any linked device may carry any device's records (a full copy to a newly linked device sends every row the sender
  holds, so offline devices' history arrives from whoever is online); the batch signature authenticates the sender,
  and the record's own `deviceId` says whose it is. A `device_meta` change's `id` equals its `body.deviceId`.
- `usage_hour` id is exactly `<deviceId>|<appId>|<hourStart>` (ASCII `|`). `session`: `end > start`, else ignore the change.
- **Field-level merge** (`reminder`, `settings`): the body is a map `{field: {v, h}}` and `Change.hlc` equals the `h`
  of every field in that change. The first change of a record carries all fields; later ones only the fields that
  changed. For each field in an incoming change, replace the stored field when its `h` is greater than the stored `h`
  (or the field is absent); a field absent from the change keeps its current value. Fields not listed above are
  ignored (not stored, not forwarded).
- `deleted` is an ordinary last-writer-wins field: a newer `deleted: false` restores the reminder. Readers hide
  reminders whose current `deleted` is true.
- `quietHours` is one whole value (`{from?, to?}`) replaced as a unit, never merged key by key.
- `reminder_event.slot`: clock reminders `YYYY-MM-DD@HH:MM` (local date and time in the account's `settings.timezone`);
  screen-use reminders `YYYY-MM-DD@screen:<base>`, where `<base>` (epoch ms) is the start of the streak being counted:
  `max(start of the current continuous-use stretch, at of that reminder's latest event)`, and the date is `<base>`'s
  local date. So after Done, Skip or a fire, the count starts again and the next one gets a new slot; a snooze keeps
  the slot it snoozed (due again at snooze `at` + 10 min).
- The event id is deterministic: `<reminderId>|<slot>|<deviceId>|<action>|<at>` (`at` the event's epoch ms). A replay
  carries the same `at`, so it is the same id and the first one seen is kept (idempotent); the same action again later
  (a second fire after a snooze, a second snooze) is a new event. An HTTP retry of `POST /api/st/events` gets a
  new `at` and so records a second event; harmless (readers group by slot). Readers group by `(reminderId, slot)`. (`action`
  values as in the table: fired, done, snoozed, skipped.)
- Presence `fired` (README § Presence) names what the sender just showed: `<reminderId>|<slot>`. Others don't fire
  that reminder's slot when a peer's latest ping carries it.
