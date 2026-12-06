# My Digital Well Being privacy policy

_Last updated: 2026-12-06. Plain words first; nothing here is hidden in small print._

**My Digital Well Being works without an account. On your phone, your screen time and reminders stay on the phone unless you sign in and turn sync on. Sync is off until you switch it on, and you can delete everything at any time.**

## What the app reads {#reads}
- **Screen time.** With Usage Access, which you turn on yourself in your phone's settings, Android tells the app which app was on screen, when, and for how long, and how many times you picked the phone up. The desktop app counts the same on your computer.
- **Never the inside of other apps.** It cannot see your messages, photos, what you type, or what is on the screen. It only knows an app's name and how long it was in front.
- **App names and icons.** It looks up the names and icons of apps on your phone, to show them in the lists.

## What stays on your phone {#phone}
- Your screen time (hours, sessions and pickups), the apps' names and categories, your reminders and what you did with them (done, snoozed, skipped), and your settings (quiet hours and time zone).
- All of it is in the app's private storage, in a database encrypted with a key that your phone's secure key store protects.
- It is left out of Android's cloud backup and phone-to-phone transfer.
- With sync off, no screen time and no reminders leave your phone.

## Signing in {#account}
Signing in is optional, and only needed to see your screen time on more than one device or in the web app. On a phone, the app uses the OneLifeStack account the phone is already signed in to, or opens our sign-in page in your browser. Signing in, and the sync switch itself, talk to our server about your account and this phone (its model name is its name on your account), but send no screen time or reminders: sync stays off until you switch it on.

## When you turn sync on {#sync}
Before sync starts, the app shows you what it keeps and asks you to confirm. With sync on, these are kept on our server, so your other devices and the web app can show them:
- which apps you used, when and for how long, and on which device;
- each device's name, its pickups, and how far its count has got;
- your reminders and what you did with them;
- your settings: quiet hours, time zone, and a display name, if you set one.

When a device syncs, it also tells the server whether it is in use right now and since when, so your other devices know whether you are using this one. It is never your location. The server holds that only in memory, and drops it after 10 minutes.

## How it is protected {#protected}
- Everything travels over an encrypted connection (HTTPS). The app refuses unencrypted connections.
- **Synced data is not end-to-end encrypted.** Our server can read it: that is how your screen time and reminders can show in the web app and on your other devices. We use it only to run My Digital Well Being for you.
- Every request is checked against your account: no one else can read or change your data through the app.
- On your phone, the app's database is encrypted, as above.

## How long we keep it {#retention}
- **Screen time and reminder history:** 13 months. Every night, our server deletes usage hours, sessions and reminder events dated 13 months ago or earlier, in your own time zone. Your phone keeps to the same 13 months.
- **Your reminders, settings and the names of your apps and devices** stay until you delete them.

## Deleting {#delete}
- **Everything synced:** in the web app, **Settings > Sync & data > Delete all screen-time data**; the phone and desktop apps have the same choice under **Settings > Sync & data**. It deletes your data from our server at once, and every device with sync on clears its own copy the next time it syncs. A device with sync off keeps its own copy until you delete it there or uninstall.
- **Turning sync off** stops sending anything new. What is already on the server stays until you delete it; screen time and reminder history also go after 13 months, as above.
- **Only this phone:** uninstall the app. That deletes everything it kept.
- **Removing a device:** when you remove a phone or computer from your account from another device or the web app, that device erases its own copy of your data the next time it connects. Signing out on a device itself never erases anything there.
- **Your whole account:** write to {EMAIL} from the address you signed up with. See [Delete your data](/support/#delete).

## What we never do {#never}
- No ads, no analytics, no tracking, no crash reporting.
- We never sell or share your data.
- We never read the inside of other apps.

## What the app asks Android for, and why {#permissions}
- **Usage Access:** to count screen time. You turn it on yourself in the phone's settings, after the app says why.
- **Notifications:** to show reminders. You can say no; reminders then can't show on that phone.
- **Starting after a restart:** so reminders keep coming after the phone restarts or the app updates, without opening it.
- **Keeping the phone awake for a moment:** while the screen-time count runs, about every 15 minutes.
- **Internet:** only for sign-in and sync, once you choose them.
- **The OneLifeStack account on this phone:** to use the sign-in the OneLifeStack app already holds, so you sign in once. Only apps from us can use it.

## Children {#children}
My Digital Well Being is not made for children under 13, and we don't knowingly keep an account for one.

## Changes {#changes}
If this ever changes, we will say so on this page before it takes effect, with the date at the top.

## Contact {#contact}
{EMAIL}
