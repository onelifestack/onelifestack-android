# My Digital Well Being website

Static marketing and privacy site for My Digital Well Being, built the same way as My Battery's and Pocketful's
(`python3 build.py`, standard library only, published by a script to a public `-site` repo on GitHub Pages). The look is
the app's Classic palette (`wellbeing/.../ui/Theme.kt`), light and dark via `prefers-color-scheme`, system fonts. No
trackers, no cookies, no third-party requests.

**Not published.** The public repo, GitHub Pages and DNS are the owner's steps at launch (below).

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
Google Play or GitHub, or a text colour pair below WCAG AA 4.5:1 in light or dark (the list in `check_contrast`, kept in
step with `src/site.css`). Links under `WEB_APP` (`/app/`) are the one exemption: the web app is served there by its
own deploy, not from this folder.

## Config (top of `build.py`)
- `DOMAIN`: the one place for the address (working assumption `mydigitalwellbeing.onelifestack.com`; the owner hasn't
  decided). Canonical URLs, the sitemap, robots and `CNAME` all follow it.
- `WEB_APP`: the web app's path on that domain (`/app/`); `""` turns its links into "coming soon".
- `PLAY_URL`, `WINDOWS_URL`: empty until a real listing or a published installer exists (the Windows one goes on
  onelifestack-desktop's GitHub releases); until then the buttons say "coming soon".

## Screenshots
Put the app's screens in `shots/` as 1080×2400 PNGs named as in `GALLERY` in `build.py` (`01-home.png` …
`06-home-dark.png`); each shows once its file is there, and the gallery section appears with the first one. **Take them
on the Windows emulator with sample data only, never from a phone with real data.** Until then the home page has only
the decorative card in the hero (sample numbers, marked "Sample data", hidden from screen readers). The icons and the
share picture are drawn by `build.py` from the launcher icon's shapes (`src/icon.svg`).

## Publishing (owner, at launch)
1. Create the public repo `onelifestack/mydigitalwellbeing-site` (only the built output goes there).
2. From `main` or a `release/X.Y` branch: `scripts/publish-wellbeing-site.sh`.
3. In Pages settings for that repo: deploy from `main`, custom domain from `CNAME`.
4. DNS: in the `onelifestack.com` zone add `CNAME  mydigitalwellbeing  ->  onelifestack.github.io`; when GitHub has
   issued the certificate, tick "Enforce HTTPS". Then `https://<DOMAIN>/privacy/` is the privacy policy URL and
   `https://<DOMAIN>/support/#delete` the data-deletion URL for Play Console.
5. If the web app is to live at `/app/` on the same domain, that needs the web deploy in front of Pages (Pages alone
   can't serve it).

## Content to review
Home copy lives in `build.py` (`FEATURES`, `REMINDERS`, `SURFACES`, `KEEP`, `NEVER`, `FAQ`, `support()`); the privacy
policy in `legal/PRIVACY.md`. Every claim is meant to match the code on `develop` (and, for the server side, the
web repo's notes on everyday data). Change the copy when the code changes.
