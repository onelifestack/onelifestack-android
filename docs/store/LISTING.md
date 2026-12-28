# Google Play listing: My Digital Wellbeing

Everything to paste into Play Console for `com.onelifestack.wellbeing`. The pictures are the app's real screens with
made-up data: `SCREENSHOTS=1 ./gradlew :wellbeing:testDebugUnitTest --tests '*StoreScreenshotsTest*'`.

## Store listing
- **App name** (30 max): `My Digital Wellbeing`
- **Short description** (80 max): `Your screen time across phone and computer, with gentle reminders. No ads.`
- **App or game:** App. **Category:** Productivity. **Free.**
- **Contact email:** hello@onelifestack.com. **Website:** https://wellbeing.onelifestack.com/about

### Full description (4000 max)
See where your screen time goes, on your phone and your computer together.

Your phone can already tell you about your phone. But a day on screens is often a phone and a laptop. My Digital Wellbeing counts your phone here, and if you want, adds your computer, so you see one honest total for the day.

YOUR DAY AT A GLANCE
• Today's screen time, and whether it's more or less than usual
• Hour by hour, and day by day through the week
• Which apps took the time, and how that compares with last week
• How often you picked up your phone, and your longest stretch

GENTLE REMINDERS
• Drink water, take a break, go for a walk, rest your eyes, or write your own
• At set times, or after a while on a screen
• Quiet hours, so nights stay calm
• Tap Done and see how the day is going

PHONE AND COMPUTER TOGETHER, IF YOU WANT IT
• Turn on sync to see all your devices in one place, in the app and on the web
• There is an app for Windows too
• Sync needs a OneLifeStack account. Accounts are by invitation during the beta
• Without an account, everything on your phone still works

PRIVATE BY DEFAULT
• Sync is off until you turn it on, and the app shows you what it keeps first
• With sync off, your screen time and reminders stay on your phone, in an encrypted database
• With sync on, your data is kept on our server for up to 13 months. It travels encrypted, but it is not end-to-end encrypted, so we could read it. We use it only to run this app for you
• The app knows an app's name and how long it was on screen. It never sees your messages, photos or what you type
• No ads and no tracking, and your data is never sold
• Delete everything at any time, in Settings

WHAT THE APP ASKS FOR
• Usage Access, so it can count screen time. You turn it on yourself in your phone's settings
• Notifications, so reminders can show. You can say no

My Digital Wellbeing shows you your time. It doesn't block apps or lock your phone.

Made by OneLifeStack: small, calm apps that keep your information yours. It isn't made by Google, and it isn't part of Android's own settings.

Questions or ideas: hello@onelifestack.com

## Graphics (in `docs/store/screenshots/`)
- **Icon:** `icon-512.png`. **Feature graphic:** `feature-graphic.png` (1024×500)
- **Phone screenshots** (1080×2160), in this order:
  1. `01-home.png`
  2. `02-day.png`
  3. `03-week.png`
  4. `05-reminders.png`
  5. `04-app.png`
  6. `06-settings.png`
  7. `07-home-dark.png`
- **Tablets** (9:16): `tablet-7/` (1224×2176) and `tablet-10/` (1620×2880), all six each
- **Android TV** (`tv/`, not uploaded yet: first a check on a real TV, then add Android TV under Form factors):
  banner `banner.png` (1280×720), screenshots (1920×1080) `01-home.png`, `02-day.png`, `03-week.png`, `04-app.png`,
  `05-home-dark.png`. They show the TV's own time only: no sign-in, sync or reminders on a TV yet, so the listing must
  say so before the TV version goes to review.

## App content forms
- **Privacy policy:** https://onelifestack.com/privacy (sections 4, 5, 7, 12 and 14 are this app's)
- **Ads:** no. **Advertising ID:** no. **In-app purchases:** none.
- **App access:** some parts are restricted. Everything on the phone works without signing in; sync needs an account.
  Give the reviewer a test account (kept out of this repository) and: "Settings > Account & sync > Sign in. Then turn Sync on."
- **Target audience:** 18 and over (the account is for adults). **Appeals to children:** no.
- **Content rating:** utility; no to every question about violence, sex, language, drugs, gambling and location.
  Users can't talk to each other in the app.
- **News, government, financial features:** none. **Health features:** none (it counts time; it gives no medical advice).
- **Account creation:** username and password, on our website. **Delete account:** https://onelifestack.com/delete-account

### Data safety
Only what leaves the phone counts, and that happens only when a person signs in and turns sync on.
- **Collects data:** yes. **Shares data:** no. **Encrypted in transit:** yes. **People can ask for deletion:** yes.

| Type | What it is here | Optional | Why |
|---|---|---|---|
| Personal info: Email address | the account | yes | App functionality, Account management |
| Personal info: Name | the account's name | yes | App functionality, Account management |
| Personal info: User IDs | the account's own number | yes | App functionality, Account management |
| App activity: Installed apps | names of the apps that were used | yes | App functionality |
| App activity: Other actions | when and how long apps were on screen, pickups, reminders done or skipped | yes | App functionality |
| App activity: Other user-generated content | the reminders a person writes | yes | App functionality |
| Device or other IDs | a random number for each linked device | yes | App functionality |

None of it is processed only in passing ("ephemerally"), used for ads or analytics, or shared.
