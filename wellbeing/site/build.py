#!/usr/bin/env python3
"""Builds the My Digital Well Being website into wellbeing/site/dist. No dependencies: python3 wellbeing/site/build.py"""
import hashlib, html, re, shutil, struct, sys, zlib, datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent
SRC, DIST, LEGAL = ROOT / "src", ROOT / "dist", ROOT / "legal"
# Screenshots of the app, taken on the Windows emulator with sample data only (shots/README.md). Each shows once its
# file is here (names in GALLERY); with none, the gallery is left out.
SHOTS = ROOT / "shots"

# ---------- the one place to change the address (owner: production domains not decided yet) ----------
DOMAIN = "mydigitalwellbeing.onelifestack.com"
BASE = f"https://{DOMAIN}"
# The web app (onelifestack-app's wellbeing role) under the same domain, served by its own deploy, not from this dist.
# "" turns every web-app link into "coming soon". Set it to "/app/" only once that deploy answers there (README,
# "Before publishing").
WEB_APP = ""
EMAIL = "hello@onelifestack.com"
# Store links only once real listings exist; until then "coming soon". Android: closed test, not on Play.
# Windows: the installer goes on onelifestack-desktop's GitHub releases once one is published.
PLAY_URL = ""
WINDOWS_URL = ""
DAY = datetime.date.today().isoformat()
e = html.escape

# ---------- tiny markdown (headings with {#id}, paragraphs, lists, bold, italics, links) ----------
def inline(t):
    t = e(t, quote=False)
    t = re.sub(r"\[([^\]]+)\]\(([^)]+)\)", r'<a href="\2">\1</a>', t)
    t = re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", t)
    t = re.sub(r"(?<![\w*])_(.+?)_(?![\w*])", r"<em>\1</em>", t)
    t = re.sub(r"(?<![\w@/:])([\w.+-]+@[\w-]+\.[\w.]+\w)", r'<a href="mailto:\1">\1</a>', t)
    return t

def md(text):
    out, para, items, kind = [], [], [], None
    def flush():
        nonlocal para, items, kind
        if para: out.append("<p>" + inline(" ".join(para)) + "</p>"); para = []
        if items: out.append(f"<{kind}>" + "".join(f"<li>{inline(i)}</li>" for i in items) + f"</{kind}>"); items, kind = [], None
    for line in text.splitlines():
        s = line.rstrip()
        m = re.match(r"^(#{1,3}) (.*?)(?: \{#([\w-]+)\})?$", s)
        if not s.strip(): flush()
        elif m:
            flush(); n = len(m.group(1)); i = f' id="{m.group(3)}"' if m.group(3) else ""
            out.append(f"<h{n}{i}>{inline(m.group(2))}</h{n}>")
        elif s.startswith("- "):
            if kind != "ul": flush(); kind = "ul"
            items.append(s[2:])
        elif re.match(r"^\d+\. ", s):
            if kind != "ol": flush(); kind = "ol"
            items.append(re.sub(r"^\d+\. ", "", s))
        else:
            if items: flush()
            para.append(s.strip())
    flush()
    return "\n".join(out)

def fill(text):
    """The legal text's {placeholders}: the one config above, so the address and links live in one place."""
    return text.replace("{EMAIL}", EMAIL).replace("{BASE}", BASE)

# ---------- page shell ----------
NAV = [("/#what", "What it does"), ("/#reminders", "Reminders"), ("/#surfaces", "Get it"), ("/#faq", "FAQ"), ("/privacy/", "Privacy"), ("/support/", "Support")]
ASSET_V = hashlib.sha256((SRC / "site.css").read_bytes() + (SRC / "site.js").read_bytes() + (SRC / "icon.svg").read_bytes()).hexdigest()[:8]

def shell(path, title, desc, body, current="", noindex=False):
    canon = BASE + path
    cur = ' aria-current="page"'
    navs = "".join(f'<a href="{h}"{cur if h == current else ""}>{l}</a>' for h, l in NAV)
    robots = '<meta name="robots" content="noindex">' if noindex else ""
    web_foot = f'<li><a href="{WEB_APP}">Open the web app</a></li>' if WEB_APP else ""
    return f"""<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="light dark">
<title>{e(title)}</title>
<meta name="description" content="{e(desc)}">
<meta name="theme-color" content="#FFFFFF" media="(prefers-color-scheme: light)"><meta name="theme-color" content="#0F1115" media="(prefers-color-scheme: dark)">
<meta http-equiv="Content-Security-Policy" content="default-src 'self'; script-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; font-src 'self'; base-uri 'self'; form-action 'none'">
<link rel="canonical" href="{canon}">{robots}
<link rel="icon" href="/assets/icon.svg" type="image/svg+xml"><link rel="icon" href="/assets/icon-32.png" sizes="32x32" type="image/png"><link rel="apple-touch-icon" href="/assets/icon-180.png">
<link rel="manifest" href="/site.webmanifest">
<meta property="og:type" content="website"><meta property="og:site_name" content="My Digital Well Being"><meta property="og:title" content="{e(title)}">
<meta property="og:description" content="{e(desc)}"><meta property="og:url" content="{canon}"><meta property="og:image" content="{BASE}/assets/og.png">
<meta name="twitter:card" content="summary_large_image">
<link rel="stylesheet" href="/assets/site.css?v={ASSET_V}">
<script src="/assets/site.js?v={ASSET_V}" defer></script>
</head><body>
<a class="skip" href="#main">Skip to content</a>
<header class="site"><div class="wrap"><a class="brand" href="/"><img src="/assets/icon.svg" width="40" height="40" alt="">My Digital Well Being</a>
<nav class="main" aria-label="Main">{navs}</nav></div></header>
<main id="main">
{body}
</main>
<footer class="site"><div class="wrap">
<div><a class="brand" href="/"><img src="/assets/icon.svg" width="40" height="40" alt="">My Digital Well Being</a>
<p>Your screen time from your phone and computers in one place, and gentle reminders to look after yourself.</p></div>
<div><h2>My Digital Well Being</h2><ul><li><a href="/#what">What it does</a></li><li><a href="/#reminders">Reminders</a></li><li><a href="/#surfaces">Phone, computer and web</a></li>{web_foot}<li><a href="/#faq">FAQ</a></li><li><a href="/support/">Support</a></li></ul></div>
<div><h2>Fine print</h2><ul><li><a href="/privacy/">Privacy policy</a></li><li><a href="/support/#delete">Delete your data</a></li><li><a href="mailto:{EMAIL}">{EMAIL}</a></li></ul></div>
<small>© {DAY[:4]} OneLifeStack. My Digital Well Being is part of <a href="https://onelifestack.com">OneLifeStack</a>. Google Play is a trademark of Google LLC; Windows is a trademark of the Microsoft group of companies. App names belong to their makers.</small>
</div></footer></body></html>"""

def phone(img, alt, lazy=True):
    l = ' loading="lazy"' if lazy else ""
    return f'<div class="phone"><img src="/assets/shots/{img}" width="1080" height="2400" alt="{e(alt)}"{l}></div>'

def soon(label):
    return f'<span class="btn soon">{e(label)}</span>'  # plain text styled as a button: nothing to press yet

def play_button():
    return f'<a class="btn primary" href="{PLAY_URL}">Get it on Google Play</a>' if PLAY_URL else soon("Android: coming soon")

def windows_button():
    return f'<a class="btn primary" href="{WINDOWS_URL}">Download for Windows</a>' if WINDOWS_URL else soon("Windows: coming soon")

def web_button(cls="ghost"):
    return f'<a class="btn {cls}" href="{WEB_APP}">Open the web app</a>' if WEB_APP else soon("Web app: coming soon")

# ---------- copy (every line backed by the app's code; see README.md "Content to review") ----------
FEATURES = [
 ("blue", "Every screen, one picture", "Today and this week across your phone and your computers: each device's total, side by side, and which apps took the time."),
 ("plain", "One app, one row", "The same app on your phone and your computer counts as one, so you see the whole of it."),
 ("plain", "Each app's week", "Tap an app to see its week, how it compares with last week, and its busiest 90 minutes."),
 ("blue", "Honest about gaps", "A device that hasn't synced yet is shown shaded at its usual amount, never as zero."),
 ("plain", "Pickups and long stretches", "How often you picked up your phone, and your longest stretch of use in one go."),
 ("plain", "Light and dark", "Follows your device's own setting. Large text works too."),
]
# The starters (wellbeing/.../onboarding/Onboarding.kt ALL): the first three are on by default, the eyes one is not.
REMINDERS = [
 ("Drink water", "Time for a glass of water.", "Every hour, from 9:00 to 19:00."),
 ("Take a break", "Stand up, stretch, look out a window.", "After 50 minutes of screen use."),
 ("Go for a walk", "A short walk outside clears the head.", "Weekdays at 15:00."),
 ("Rest your eyes (20-20-20)", "Look at something about 20 feet away for 20 seconds.", "After 20 minutes of screen use, if you turn it on."),
]
SURFACES = [
 ("phone", "Android phone", "Reads your phone's screen time once you allow Usage Access, and shows reminders as notifications.", "In closed testing. Coming to Google Play.", play_button),
 ("computer", "Windows computer", "The desktop app adds your computer's screen time and shows reminders while you work.", "Coming soon. The download will be on its release page once it is published.", windows_button),
 ("web", "Web app", "Your screen time and reminders in any browser, after you sign in. Settings, reminders and deleting your data are all there.", "Sign in with your OneLifeStack account.", lambda: web_button("primary")),
]
KEEP = ["Screen time on the phone works with no account at all", "Sync is off until you switch it on, after reading what it keeps", "Your phone's copy is encrypted on the phone and left out of Android's cloud backup", "Synced screen-time history is deleted after 13 months"]
NEVER = ["It never reads what is inside other apps: no messages, no screens, no typing", "No ads, no analytics, no tracking", "No screen time leaves your phone while sync is off", "Nothing is sold or shared"]
FAQ = [
 ("Do I need an account?", "No. On your phone, screen time and reminders work without one, and everything stays on the phone. You need a OneLifeStack account only to see your screen time on more than one device, or in the web app."),
 ("What does it read on my phone?", "With Usage Access, Android tells the app which app was on screen and for how long. It never sees what is inside those apps: not your messages, your photos, or what you type."),
 ("What happens when I turn sync on?", "Before sync starts, the app tells you what it keeps: which apps you used, when and for how long, on which device, and your reminders. With sync on, these are kept on our server so your other devices can show them. <a href=\"/privacy/#sync\">The privacy policy has the details.</a>"),
 ("Can I delete my data?", "Yes, all of it. <a href=\"/support/#delete\">Here is how.</a>"),
 ("Why did a reminder come late?", "Your phone saves battery by holding back apps that aren't open, so a reminder can come a few minutes late. If a set-time reminder is more than 10 minutes late, the app skips it and waits for the next one, so you never get a pile of old reminders at once."),
 ("Can I pick quiet hours?", "Yes. In Settings, choose the times when no reminders show, for example 22:00 to 07:00."),
 ("Which devices does it run on?", "Android 8.0 and newer, and Windows computers. The web app works in a current browser."),
 ("Are there ads?", "No. There are no ads, and nothing in the app tracks you."),
]
# The app's screens, by file name in shots/ (only the ones present are shown). Sample data only.
GALLERY = [
 ("01-home.png", "Home: today's screen time on each device, the next reminder and the most used apps", "Today"),
 ("02-time.png", "Screen time: a week of bars, one colour for each device", "Your week"),
 ("03-app.png", "One app's week compared with last week", "One app"),
 ("04-reminders.png", "Reminders: drink water, take a break and rest your eyes, each with an on switch", "Reminders"),
 ("05-settings.png", "Settings: quiet hours, time zone, and Sync & data", "Settings"),
 ("06-home-dark.png", "Home in the dark theme", "Dark theme"),
]

def hero_art():
    # Decorative only (aria-hidden): the reminder notification's own words and buttons, as the app shows them.
    return '''<div class="hero-art" aria-hidden="true">
<div class="glance"><p class="glance-title">Today</p>
<div class="bar"><span>Phone</span><i style="--w:46%"></i></div>
<div class="bar"><span>Laptop</span><i class="b" style="--w:72%"></i></div>
<div class="bar"><span>Desktop</span><i class="c" style="--w:24%"></i></div>
<p class="glance-note">Sample data</p></div>
<div class="nudge"><div class="nudge-top"><img src="/assets/icon.svg" width="20" height="20" alt="">My Digital Well Being · now</div><strong>Take a break</strong><span>Stand up, stretch, look out a window.</span><div class="nudge-btns"><span>Done</span><span>Snooze 10 min</span><span>Skip</span></div></div></div>'''

def gallery():
    have = [(f, a, c) for f, a, c in GALLERY if (SHOTS / f).exists()]
    if not have: return ""
    shots = "".join(f'<figure>{phone(f, a)}<figcaption>{c}</figcaption></figure>' for f, a, c in have)
    return f'<section id="screens"><div class="wrap"><div class="section-head"><p class="eyebrow">A look inside</p><h2>Calm in light and dark.</h2><p>Shown with sample data.</p></div><div class="gallery">{shots}</div></div></section>'

def home():
    feats = "".join(f'<div class="tile {c}"><h3>{t}</h3><p>{d}</p></div>' for c, t, d in FEATURES)
    rems = "".join(f'<li><h3>{t}</h3><p class="quote">“{b}”</p><p>{w}</p></li>' for t, b, w in REMINDERS)
    surf = "".join(f'<div class="surface panel" id="get-{k}"><h3>{t}</h3><p>{d}</p><p class="note">{n}</p><div class="cta-row">{b()}</div></div>' for k, t, d, n, b in SURFACES)
    faq = "".join(f"<details><summary>{q}</summary><p>{a}</p></details>" for q, a in FAQ)
    return f"""
<section class="hero"><div class="wrap"><div>
<p class="eyebrow">Screen time and gentle reminders</p>
<h1>See where your day goes.</h1>
<p class="lead">Your phone and your computer each keep their own count, so the whole day is hard to see. My Digital Well Being puts your screen time from all of them in one place, and gives you a gentle nudge to drink water, stretch and rest your eyes.</p>
<div class="cta-row">{web_button("primary")}<a class="btn ghost" href="#surfaces">Phone and Windows</a></div>
<p class="note">Works without an account on your phone. Syncing between devices is your choice.</p></div>
{hero_art()}</div></section>
<div class="promise"><div class="wrap"><ul><li>No ads</li><li>No account needed on the phone</li><li>Sync only if you turn it on</li><li>Delete everything, any time</li></ul></div></div>
<section id="what"><div class="wrap"><div class="section-head"><p class="eyebrow">What it does</p><h2>One honest picture of your screen time.</h2><p>No scores and no guilt. Just where the time went, on every device you use, so you can decide what to do with it.</p></div><div class="grid">{feats}</div></div></section>
<section id="reminders" class="tint"><div class="wrap"><div class="section-head"><p class="eyebrow">Gentle reminders</p><h2>Small nudges, at the right moment.</h2><p>Pick from four ready-made ones, change them, or write your own: at set times, every so many minutes, or after a stretch of screen use. Each reminder offers Snooze 10 min and Skip, and a Done button when you want to count it.</p></div>
<ol class="steps">{rems}</ol>
<p class="after">Quiet hours keep the night calm. With sync on, time on your other devices counts towards a screen-use reminder too.</p></div></section>
{gallery()}
<section id="surfaces"><div class="wrap"><div class="section-head"><p class="eyebrow">Phone, computer and web</p><h2>One product, wherever you are.</h2><p>Use one, or all three. They show the same screen time and the same reminders once you sign in and turn on sync.</p></div><div class="grid three">{surf}</div></div></section>
<section id="privacy" class="tint"><div class="wrap"><div class="section-head"><p class="eyebrow">Privacy</p><h2>Your time, your data.</h2><p>Here it is in short. The <a href="/privacy/">privacy policy</a> says exactly what is kept, where, and for how long.</p></div>
<div class="two"><div class="panel"><h3>What you can count on</h3><ul class="keep">{''.join(f'<li>{k}</li>' for k in KEEP)}</ul></div><div class="panel"><h3>Never happens</h3><ul class="never">{''.join(f'<li>{k}</li>' for k in NEVER)}</ul></div></div></div></section>
<section id="faq"><div class="wrap narrow"><div class="section-head"><p class="eyebrow">FAQ</p><h2>Good questions.</h2></div>{faq}<p class="after">Still stuck? <a href="/support/">Contact support</a>.</p></div></section>
<section id="about" class="tint"><div class="wrap section-head"><p class="eyebrow">About</p><h2>Made by OneLifeStack.</h2><p>My Digital Well Being is part of <a href="https://onelifestack.com">OneLifeStack</a>, a family of calm tools built around one idea: your information is yours, and tools should be gentle to use.</p></div></section>
"""

def article(path, title, desc, inner, crumb):
    body = f'<div class="article"><div class="wrap"><p class="crumbs"><a href="/">Home</a> / {crumb}</p>{inner}</div></div>'
    return shell(path, f"{title} | My Digital Well Being", desc, body, current=path)

def support():
    faq = "".join(f"<details><summary>{q}</summary><p>{a}</p></details>" for q, a in FAQ)
    return fill(f"""<h1>Support</h1><p>We are a small team and we read every message.</p>
<div class="panel"><h2 class="flush">Write to us</h2><p>Email <a href="mailto:{EMAIL}">{EMAIL}</a>. Tell us which device you use (phone, computer or browser) and what you saw.</p></div>
<h2>Screen time shows nothing on my phone</h2><ol><li>Open My Digital Well Being. If it asks for <strong>Usage Access</strong>, tap the button and switch it on for My Digital Well Being in your phone's settings.</li><li>Go back to the app.</li><li>The count updates about every 15 minutes, and whenever you open the app.</li></ol>
<h2>Reminders don't show</h2><ol><li>In the app, open <strong>Settings</strong>. If it says notifications are off, tap <strong>Turn on notifications</strong>.</li><li>Check <strong>Quiet hours</strong> in Settings: no reminders show between those times.</li><li>Check the reminder's days and hours in <strong>Reminders</strong>.</li><li>Some phones stop apps that aren't open to save battery. If reminders only come when the app is open, allow My Digital Well Being to run in the background in your phone's battery settings.</li></ol>
<h2>Reminder times are an hour or more off</h2><p>Reminders follow your account's time zone. In <strong>Settings &gt; Time zone</strong>, tap <strong>Use this phone's time zone</strong>.</p>
<h2 id="delete">Delete your data</h2>
<p>You can delete your data yourself at any time, or ask us to do it. Deleting is for good: we can't bring it back.</p>
<h3>Everything synced to your account</h3>
<p>In the web app, open <strong>Settings &gt; Sync &amp; data</strong> and choose <strong>Delete all screen-time data</strong>. The phone app has the same choice under <strong>Settings &gt; Sync &amp; data</strong>. This deletes your screen time, reminders and settings from our server straight away, and every phone with sync on clears its own copy the next time it syncs. A phone with sync off keeps its own copy until you delete it there or uninstall.</p>
<h3>What is only on your phone</h3>
<p>Uninstall My Digital Well Being. Its data lives only in the app's private storage, so uninstalling deletes all of it. It is never in Android's cloud backup.</p>
<h3>Your whole account</h3>
<p>Email <a href="mailto:{EMAIL}?subject=Delete%20my%20account">{EMAIL}</a> from the address you signed up with and ask us to delete your account. We delete the account and everything stored with it, and write back when it is done.</p>
<p>See the <a href="/privacy/">privacy policy</a> for what is kept and for how long.</p>
<h2>Common questions</h2>{faq}""")

# ---------- pictures: the app icon (from wellbeing/src/main/res/drawable/ic_launcher.xml) as PNG, no dependencies ----------
BLUE, WHITE = (0x1A, 0x56, 0xDB), (0xFF, 0xFF, 0xFF)

def _seg(px, py, ax, ay, bx, by):
    dx, dy = bx - ax, by - ay
    t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)))
    return ((px - ax - t * dx) ** 2 + (py - ay - t * dy) ** 2) ** .5

def _icon_at(x, y):
    """The launcher icon in its 48-unit box: None outside, else the colour at (x, y)."""
    r = ((x - 24) ** 2 + (y - 24) ** 2) ** .5
    if r > 20: return None
    if r > 13: return BLUE
    if min(_seg(x, y, 24, 16, 24, 24), _seg(x, y, 24, 24, 30, 28)) <= 1.5: return BLUE
    return WHITE

def png(w, h, pixel, ss=3):
    """A PNG of w×h, each pixel the average of ss×ss samples of pixel(x, y) -> (r, g, b, a)."""
    rows = bytearray()
    for j in range(h):
        rows.append(0)
        for i in range(w):
            acc = [0, 0, 0, 0]
            for sj in range(ss):
                for si in range(ss):
                    c = pixel(i + (si + .5) / ss, j + (sj + .5) / ss)
                    for k in range(4): acc[k] += c[k] * (c[3] if k < 3 else 1)
            a = acc[3]
            rows += bytes([round(acc[k] / a) if a else 0 for k in range(3)] + [round(a / ss / ss)])
    def chunk(t, d): return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(bytes(rows), 9)) + chunk(b"IEND", b"")

def icon_png(size, bg=None):
    """The icon at size px; [bg] fills the corners (the Apple touch icon, which iOS would otherwise fill with black)."""
    def px(x, y):
        c = _icon_at(x * 48 / size, y * 48 / size)
        return (*c, 255) if c else ((*bg, 255) if bg else (0, 0, 0, 0))
    return png(size, size, px)

def og_png(w=1200, h=630, size=300):
    """The share picture: the icon on the site's pale blue."""
    ox, oy = (w - size) / 2, (h - size) / 2
    def px(x, y):
        c = _icon_at((x - ox) * 48 / size, (y - oy) * 48 / size) if ox <= x < ox + size and oy <= y < oy + size else None
        return (*(c or (0xDC, 0xE6, 0xFD)), 255)
    return png(w, h, px, ss=1)  # one sample a pixel: 1200×630 in pure Python stays quick

# ---------- contrast check (WCAG AA, light and dark), with the colours read from src/site.css ----------
def lum(h):
    c = [int(h[i:i+2], 16) / 255 for i in (1, 3, 5)]
    c = [x / 12.92 if x <= .03928 else ((x + .055) / 1.055) ** 2.4 for x in c]
    return .2126 * c[0] + .7152 * c[1] + .0722 * c[2]
def ratio(a, b):
    la, lb = sorted((lum(a), lum(b)), reverse=True); return (la + .05) / (lb + .05)

def css_tokens(css):
    """site.css's colour tokens as (light, dark): light is the first :root block, dark is light with the :root inside
    @media (prefers-color-scheme: dark) laid over it."""
    tok = lambda m: dict(re.findall(r"--([\w-]+):\s*(#[0-9A-Fa-f]{6})\b", m.group(1))) if m else {}
    light = tok(re.search(r":root\s*\{([^}]*)\}", css))
    return light, {**light, **tok(re.search(r"prefers-color-scheme:\s*dark\)\s*\{\s*:root\s*\{([^}]*)\}", css))}

# (foreground token, background token, minimum ratio), checked in both schemes. Text is 4.5:1. A control's edge (the
# ghost button's --control) and the focus ring (--primary) are 3:1 on every background they sit on. The device bars
# and the sample notification in the hero are decoration (aria-hidden), so they are not in the list.
TEXT_ON = ("bg", "surface", "tint", "blue", "soon")
CONTRAST = ([(fg, bg, 4.5) for fg in ("ink", "muted") for bg in TEXT_ON]
            + [("link", bg, 4.5) for bg in ("bg", "surface", "tint", "soon")]
            + [("on-primary", "primary", 4.5), ("promise-ink", "promise-bg", 4.5)]
            + [(fg, bg, 3) for fg in ("control", "primary") for bg in ("bg", "surface", "tint")])

def border_misuse(css):
    """--border is below 3:1 on purpose (cards and rules): the selectors that use it for text or a control's edge."""
    return [sel.strip() for sel, body in re.findall(r"([^{}]+)\{([^{}]*)\}", css) if "var(--border)" in body
            and (re.search(r"(?<![-\w])color:\s*var\(--border\)", body) or re.search(r"\.btn|button|summary|input|select", sel))]

def check_contrast():
    css = (SRC / "site.css").read_text(encoding="utf-8")
    light, dark = css_tokens(css)
    # dark is light plus the dark block: if that block went missing, dark would silently re-check the light colours
    problems = [] if light and dark != light else ["contrast: no light :root or no dark :root colours found in site.css"]
    for scheme, tokens in (("light", light), ("dark", dark)):
        for fg, bg, need in CONTRAST:
            gone = [t for t in (fg, bg) if t not in tokens]
            if gone: problems.append(f"contrast {scheme}: no --{gone[0]} colour in site.css"); continue
            r = ratio(tokens[fg], tokens[bg])
            if r < need: problems.append(f"contrast {scheme} {fg} on {bg}: {r:.2f}, needs {need}")
    return problems + [f"site.css: {s} uses --border (decoration only) for text or a control; use --control" for s in border_misuse(css)]

def main():
    if DIST.exists(): shutil.rmtree(DIST)
    (DIST / "assets/shots").mkdir(parents=True)
    for f in ("site.css", "site.js", "icon.svg"): shutil.copy(SRC / f, DIST / "assets" / f)
    for n in (32, 192, 512): (DIST / f"assets/icon-{n}.png").write_bytes(icon_png(n))
    (DIST / "assets/icon-180.png").write_bytes(icon_png(180, bg=WHITE))
    (DIST / "assets/og.png").write_bytes(og_png())
    for f, _, _ in GALLERY:
        if (SHOTS / f).exists(): shutil.copy(SHOTS / f, DIST / "assets/shots" / f)

    pages = {"/": shell("/", "My Digital Well Being: your screen time in one place, and gentle reminders",
                        "Your screen time from your phone and computers in one place, and gentle reminders to drink water, stretch and rest your eyes. No ads; sync is your choice.", home())}
    pages["/privacy/"] = article("/privacy/", "Privacy policy", "What My Digital Well Being keeps, where, for how long, and how to delete it. In plain words.", md(fill((LEGAL / "PRIVACY.md").read_text(encoding="utf-8"))), "Privacy policy")
    pages["/support/"] = article("/support/", "Support", "Get help with My Digital Well Being, or delete your data.", support(), "Support")
    for path, h in pages.items():
        out = DIST / path.lstrip("/") / "index.html"; out.parent.mkdir(parents=True, exist_ok=True); out.write_text(h, encoding="utf-8")
    (DIST / "404.html").write_text(shell("/404.html", "Page not found | My Digital Well Being", "That page is not here.", '<div class="article"><div class="wrap"><h1>Page not found</h1><p>That page is not here. Try the <a href="/">home page</a> or <a href="/support/">support</a>.</p></div></div>', noindex=True), encoding="utf-8")
    (DIST / "sitemap.xml").write_text('<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n' + "".join(f"<url><loc>{BASE}{p}</loc><lastmod>{DAY}</lastmod></url>\n" for p in pages) + "</urlset>\n", encoding="utf-8")
    lf = {"encoding": "utf-8", "newline": "\n"}  # the same bytes from Windows and Linux
    (DIST / "CNAME").write_text(DOMAIN + "\n", **lf); (DIST / ".nojekyll").write_text("")
    (DIST / "robots.txt").write_text(f"User-agent: *\nAllow: /\nSitemap: {BASE}/sitemap.xml\n", **lf)
    (DIST / "site.webmanifest").write_text(**lf, data='{"name":"My Digital Well Being","short_name":"Well Being","icons":[{"src":"/assets/icon-192.png","sizes":"192x192","type":"image/png"},{"src":"/assets/icon-512.png","sizes":"512x512","type":"image/png"}],"theme_color":"#FFFFFF","background_color":"#FFFFFF"}\n')
    return check(pages)

def check(pages):
    problems = []
    all_pages = {**pages, "/404.html": (DIST / "404.html").read_text(encoding="utf-8")}
    ids_of = {p: re.findall(r'id="([^"]+)"', h) for p, h in all_pages.items()}
    for path, h in all_pages.items():
        for href in re.findall(r'(?:href|src)="(/[^"#?]*)', h):
            # the web app is served at WEB_APP by its own deploy, never from this dist: the one exemption
            if WEB_APP and href.startswith(WEB_APP): continue
            t = DIST / href.lstrip("/")
            if not (t.exists() or (t / "index.html").exists()): problems.append(f"{path}: broken {href}")
        for page, frag in re.findall(r'href="(/[^"#?]*)?#([^"]+)"', h):
            target = page or path
            if target not in ids_of or frag not in ids_of[target]: problems.append(f"{path}: missing anchor {target}#{frag}")
        for tag in re.findall(r"<img [^>]*>", h):
            if " alt=" not in tag: problems.append(f"{path}: img without alt: {tag[:60]}")
        if len(ids_of[path]) != len(set(ids_of[path])): problems.append(f"{path}: duplicate ids")
        if h.count("<h1") != 1: problems.append(f"{path}: needs exactly one h1")
        if "{EMAIL}" in h or "{BASE}" in h: problems.append(f"{path}: unfilled placeholder")
        for url in re.findall(r'href="(https?://[^"]*)"', h):
            if not re.match(rf"https://({re.escape(DOMAIN)}|onelifestack\.com|play\.google\.com|github\.com)(/|$)", url): problems.append(f"{path}: unexpected outside link {url}")
    if 'id="delete"' not in pages["/support/"]: problems.append("/support/: the #delete section Play needs is missing")
    problems += check_contrast()
    if "http://" in (DIST / "assets/site.css").read_text(encoding="utf-8"): problems.append("css has an insecure url")
    return problems

if __name__ == "__main__":
    pr = main()
    if pr: print("\n".join(pr)); sys.exit(1)
    missing = [f for f, _, _ in GALLERY if not (SHOTS / f).exists()]
    print("site built:", sum(1 for _ in DIST.rglob("*.html")), "pages;", len(GALLERY) - len(missing), "screenshots",
          f"(to add in wellbeing/site/shots/: {', '.join(missing)})" if missing else "")
