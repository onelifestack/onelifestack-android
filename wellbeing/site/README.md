# My Digital Well Being website

Static marketing and privacy site for My Digital Well Being, built the same way as My Battery's and Pocketful's
(`python3 build.py`, standard library only, published by a script to a public `-site` repo on GitHub Pages). The look is
the app's Classic palette (`wellbeing/.../ui/Theme.kt`), light and dark via `prefers-color-scheme`, system fonts. No
trackers, no cookies, no third-party requests.

**Not published.** The public repo, GitHub Pages and DNS are the owner's steps at launch (below). The copy is written
for the release, so some of it depends on work that isn't merged yet: see **Before publishing**.

Pages: home (what it does, reminders, screenshots once there are any, the three surfaces, privacy in short, FAQ),
`/privacy/` (rendered from `legal/PRIVACY.md`), `/support/` with the `#delete` section Play's data-deletion form links
to, 404, sitemap, robots, web manifest.

## Why here
The repo holds two apps (`app/`, the OneLifeStack app, and `wellbeing/`). The site's source sits with the app it
describes, in `wellbeing/site/`, and its publish script is `scripts/publish-wellbeing-site.sh`: named for the app, so
the main app can get its own `publish-site` script later without a clash.

## Build
```
python3 wellbeing/site/build.py    # writes wellbeing/site/dist and runs the checks
python3 -m http.server --directory wellbeing/site/dist 8000    # preview (always pass --directory)
```
The build fails on: a broken internal link or anchor (on any page), an `<img>` without `alt`, duplicate ids, a page
without exactly one `h1`, a missing `#delete` section on Support, an outside link to anywhere but onelifestack.com,
Google Play or GitHub, or a colour pair below WCAG AA in light or dark. The contrast check reads the colour tokens from
`src/site.css` itself (light `:root`, then the dark one over it; the build fails if the dark block is missing), so
there is no second list of colours to keep in step. Which pairs are checked is still a list, `CONTRAST` in `build.py`;
add a pair there when a new text or control colour is added: text 4.5:1, a control's edge (`--control`) and the focus ring 3:1. `--border` is
decoration only (cards, panels, rules, below 3:1 on purpose), and the build fails if a rule uses it for text or for a
button's or summary's edge. Links under `WEB_APP` are the one exemption from the link check: the web app is served
there by its own deploy, not from this folder.

Motion is an enhancement: the CSS without `.motion` is the final state, `site.js` adds `.motion` only when it runs and
motion is welcome, and no animation starts from an invisible state. So the hero heading, the "Today" bars and every
section show without JS, with reduced motion, and in a render that never scrolls or waits.

## Config (top of `build.py`)
- `DOMAIN`: the one place for the address (working assumption `mydigitalwellbeing.onelifestack.com`; the owner hasn't
  decided). Canonical URLs, the sitemap, robots and `CNAME` all follow it.
- `WEB_APP`: `""` for now, so the hero's main button and the web card's button read "Web app: coming soon", as Play
  and Windows do, and the footer has no web-app link. Set it to `"/app/"` once the web deploy serves the web app there (checklist below).
- `PLAY_URL`, `WINDOWS_URL`: empty until a real listing or a published installer exists (the Windows one goes on
  onelifestack-desktop's GitHub releases); until then the buttons say "coming soon".

## Screenshots
The gallery is skipped until there are screenshots; they come from the device pass (#25), on the Windows emulator with
sample data only, never from a phone with real data. To add them: drop 1080×2400 PNGs into `shots/` with the names in
`shots/README.md` (`01-home.png` … `06-home-dark.png`, the same as `GALLERY` in `build.py`) and rebuild. Each shows
once its file is there, the gallery section appears with the first one, and the build's last line names the ones
still missing. Until then the home page has only the decorative card in the hero (sample numbers, marked "Sample
data", hidden from screen readers). The icons and the share picture are drawn by `build.py` from the launcher icon's
shapes (`src/icon.svg`).

## Before publishing
The copy describes the apps as they will be at launch. Tick every line before the publish run; the publish script
refuses to run without `LAUNCH_CHECKLIST=done`. If a line can't be ticked, change the copy it names instead.

- [ ] **Delete everything on the phone** (android #24). Backs: Support `#delete` ("The phone app has the same choice
  under Settings > Sync & data", "every phone with sync on clears its own copy the next time it syncs"), the privacy
  policy's lead paragraph and `#delete` ("Everything synced"), and on the home page the promise strip's "Delete
  everything, any time" and the FAQ "Can I delete my data?". Check: #24 is merged into the released build; on it,
  Settings > Sync & data has "Delete all screen-time data", which empties the server, and a second phone with sync on
  is empty after its next sync.
- [ ] **Android erases on an unlink from elsewhere** (android #24). Backs: the privacy policy's `#delete` "Removing a
  phone". Check: remove the phone from the account in the web app; the phone's data is gone the next time it
  connects; signing out on the phone itself erases nothing.
- [ ] **Windows** (desktop #33). The delete and erase lines name the web app and the phone only, because neither the
  delete choice nor the erase is on onelifestack-desktop's `develop` (its erase work is in open PRs). Set
  `WINDOWS_URL` only once a Windows installer with #33 is published; then check the Windows copy against that app
  (the surfaces card: counts screen time and shows reminders while you work; the FAQ "Which devices does it run on?";
  the privacy policy's "The desktop app counts the same") and add Windows back to Support `#delete` and the privacy
  policy's `#delete` (the same choice, clears its copy, erases on an unlink from elsewhere). If no Windows app is out
  at launch, leave `WINDOWS_URL` empty (its button reads "coming soon") and say "coming" in that FAQ answer and that
  privacy line.
- [ ] **Release servers set** in `wellbeing/build.gradle.kts`: `SERVER_URL` and `ACCOUNTS_URL` in the `release` block
  are `""` today, so a release build can't sign in or sync at all. Backs everything about signing in and sync: the
  three surfaces, the FAQ, `KEEP`, and the privacy policy's `#account` and `#sync`. Check: both are https URLs in the
  release build that ships, and it signs in and syncs.
- [ ] **The web app deployed at `/app/`** on `DOMAIN` (it needs the web deploy in front of Pages, Publishing step 5).
  Then set `WEB_APP = "/app/"` in `build.py` and rebuild, so the hero's main button, the web card and the footer link
  open it. Check: `https://<DOMAIN>/app/` opens the web app and its Settings > Sync & data has "Delete all screen-time
  data", which Support and the privacy policy point to.
- [ ] **The address**: `DOMAIN` in `build.py` is the one the owner chose (it becomes `CNAME`, canonical URLs and
  the Play Console privacy and deletion URLs).
- [ ] **The policy's owner items**: `EMAIL` (`hello@onelifestack.com`) is a mailbox someone reads; account deletion by
  email, "not made for children under 13" and "we use it only to run My Digital Well Being" are the owner's policy.
- [ ] **The build passes**: `python3 wellbeing/site/build.py` exits 0; then look at home, privacy and support at
  360 px, light and dark, and with large text.

## Publishing (owner, at launch)
1. Create the public repo `onelifestack/mydigitalwellbeing-site` (only the built output goes there).
2. With **Before publishing** ticked, from `main` or a `release/X.Y` branch:
   `LAUNCH_CHECKLIST=done scripts/publish-wellbeing-site.sh`.
3. In Pages settings for that repo: deploy from `main`, custom domain from `CNAME`.
4. DNS: in the `onelifestack.com` zone add `CNAME  mydigitalwellbeing  ->  onelifestack.github.io`; when GitHub has
   issued the certificate, tick "Enforce HTTPS". Then `https://<DOMAIN>/privacy/` is the privacy policy URL and
   `https://<DOMAIN>/support/#delete` the data-deletion URL for Play Console.
5. If the web app is to live at `/app/` on the same domain, that needs the web deploy in front of Pages (Pages alone
   can't serve it).

## Content to review
Home copy lives in `build.py` (`FEATURES`, `REMINDERS`, `SURFACES`, `KEEP`, `NEVER`, `FAQ`, `support()`); the privacy
policy in `legal/PRIVACY.md`. Every claim is meant to match the code on `develop` (and, for the server side, the
web repo's notes on everyday data), except the ones listed in **Before publishing**, which wait on named issues.
Change the copy when the code changes. The site says "No ads", not "free": whether My Digital Well Being stays free
(a Pro may come later) is the owner's call.
