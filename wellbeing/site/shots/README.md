# Screenshots for the site's gallery

Drop the app's screens here and run `python3 wellbeing/site/build.py`. Each file shows as soon as it is here, in
this order, and the "A look inside" section appears with the first one. The build's last line names the ones still
missing.

| File | Screen |
|---|---|
| `01-home.png` | Home: today's screen time on each device, the next reminder, the most used apps |
| `02-time.png` | Screen time: a week of bars, one colour for each device |
| `03-app.png` | One app's week compared with last week |
| `04-reminders.png` | Reminders: drink water, take a break, rest your eyes, each with its switch |
| `05-settings.png` | Settings: quiet hours, time zone, Sync & data |
| `06-home-dark.png` | Home in the dark theme |

- 1080×2400 PNG, portrait, no status-bar clutter (demo mode).
- **Sample data only, from the Windows emulator** (the device pass, #25). Never a phone with real data: these files
  are public.
- The captions and alt text live in `GALLERY` in `build.py`; change them there if a screen shows something else.
