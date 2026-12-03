#!/usr/bin/env python3
"""بوستر «شاهد اليوم على DreamTV»: يجيب مباريات اليوم من اللوحة، يرسم صورة، ويرسلها لقناة تلغرام.

متغيرات البيئة:
  SPORTS_URL           رابط sports_api.php (الافتراضي لوحة skytv)
  TELEGRAM_BOT_TOKEN   توكن البوت (سر في GitHub)
  TELEGRAM_CHAT        القناة مثل @dreamtv (سر أو متغير)
  POSTER_DATE          (اختياري) تاريخ بصيغة YYYY-MM-DD بدل اليوم
  MATCHES_JSON         (اختياري، للتجربة) ملف JSON بدل الطلب من اللوحة
"""
import base64, datetime as dt, html, json, os, pathlib, sys, urllib.request, zoneinfo

HERE = pathlib.Path(__file__).resolve().parent
TZ = zoneinfo.ZoneInfo("Asia/Riyadh")
SPORTS_URL = os.environ.get("SPORTS_URL", "https://skytv.online/panel/sports_api.php")
APP_LINK = os.environ.get("APP_LINK", "skytv.online/dreamtv")
APP_CODE = os.environ.get("APP_CODE", "2528121")
UA = {"User-Agent": "Mozilla/5.0 DreamTV-Poster"}

LEAGUE_ORDER = ["ksa.1", "ksa.kings.cup", "ksa.super_cup", "uefa.champions", "eng.1", "esp.1", "ita.1",
                "esp.super_cup", "uefa.europa", "ger.1", "fra.1", "egy.1", "afc.champions"]
DAYS = ["الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة", "السبت", "الأحد"]
MONTHS = ["يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو", "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر"]


def get(url, timeout=25):
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=timeout) as r:
        return r.read()


def data_uri(url):
    """الشعار كصورة مضمّنة (عشان يطلع حتى لو تأخر التحميل)"""
    if not url:
        return ""
    # نسخة مصغّرة من شعارات ESPN (أسرع وأصغر)
    if "espncdn.com/i/teamlogos" in url:
        url = "https://a.espncdn.com/combiner/i?img=" + url.split("espncdn.com", 1)[1] + "&w=128&h=128"
    try:
        b = get(url, 15)
        mime = "image/png" if url.lower().endswith(".png") else "image/jpeg"
        return f"data:{mime};base64," + base64.b64encode(b).decode()
    except Exception:
        return ""


def time12(ts):
    t = dt.datetime.fromtimestamp(ts, TZ)
    h = t.hour % 12 or 12
    return f"{h}:{t.minute:02d}", ("ص" if t.hour < 12 else "م")


def font_face():
    css = []
    for w in (700, 900):
        for sub in ("arabic", "latin"):
            f = HERE / "fonts" / f"cairo-{sub}-{w}-normal.woff2"
            if f.exists():
                b64 = base64.b64encode(f.read_bytes()).decode()
                css.append(f"@font-face{{font-family:'Cairo';font-weight:{w};src:url(data:font/woff2;base64,{b64}) format('woff2');}}")
    return "\n".join(css)


def build_html(day, groups):
    names = json.loads((HERE / "teams_ar.json").read_text(encoding="utf-8"))
    ar = lambda n: names.get(n, n)
    date_txt = f"{DAYS[day.weekday()]} {day.day} {MONTHS[day.month - 1]}"
    blocks = []
    for league_name, matches in groups:
        rows = []
        for m in matches:
            hhmm, ampm = time12(m["start"])
            live = m.get("state") == "in"
            mid = (f'<div class="score live">{html.escape(str(m.get("home_score","")))} - {html.escape(str(m.get("away_score","")))}</div>'
                   if live else f'<div class="time"><b>{hhmm}</b><i>{ampm}</i></div>')
            ch = m.get("channel") or ""
            rows.append(f'''
            <div class="match">
              <div class="team home"><img src="{data_uri(m.get("home_logo"))}" onerror="this.style.visibility='hidden'"><span>{html.escape(ar(m["home"]))}</span></div>
              <div class="mid">{mid}{f'<div class="ch">📺 {html.escape(ch)}</div>' if ch else ''}</div>
              <div class="team away"><span>{html.escape(ar(m["away"]))}</span><img src="{data_uri(m.get("away_logo"))}" onerror="this.style.visibility='hidden'"></div>
            </div>''')
        blocks.append(f'<section><h2><span>{html.escape(league_name)}</span></h2>{"".join(rows)}</section>')
    return f'''<!doctype html><html lang="ar" dir="rtl"><head><meta charset="utf-8"><style>
{font_face()}
*{{box-sizing:border-box;margin:0;padding:0}}
body{{background:#05070f;font-family:'Cairo',sans-serif;width:1080px}}
.poster{{width:1080px;padding:56px 54px 44px;color:#fff;position:relative;overflow:hidden;
  background:radial-gradient(1200px 600px at 85% -10%,rgba(255,177,0,.28),transparent 60%),
             radial-gradient(900px 700px at -10% 110%,rgba(124,58,237,.35),transparent 60%),
             linear-gradient(160deg,#0b1024 0%,#070a17 55%,#04050c 100%);}}
.poster:before{{content:"";position:absolute;inset:0;opacity:.06;
  background-image:repeating-linear-gradient(135deg,#fff 0 2px,transparent 2px 22px);}}
header{{text-align:center;position:relative;margin-bottom:34px}}
.brand{{display:inline-flex;align-items:center;gap:14px;font-weight:900;font-size:40px;letter-spacing:1px;direction:ltr}}
.logo{{width:62px;height:62px;border-radius:18px;background:linear-gradient(135deg,#ffb300,#ff6a00);display:flex;
  align-items:center;justify-content:center;font-size:30px;color:#111;box-shadow:0 10px 30px rgba(255,140,0,.45)}}
.brand em{{font-style:normal;color:#ffb300}}
h1{{font-size:78px;font-weight:900;line-height:1.15;margin-top:14px;
  background:linear-gradient(180deg,#fff 30%,#ffd27a);-webkit-background-clip:text;color:transparent}}
h1 b{{color:#ffb300;-webkit-text-fill-color:#ffb300}}
.date{{display:inline-block;margin-top:12px;padding:8px 30px;border-radius:40px;font-size:30px;font-weight:700;
  background:rgba(255,255,255,.08);border:1px solid rgba(255,255,255,.14)}}
section{{position:relative;margin-top:26px}}
h2{{text-align:center;margin-bottom:14px}}
h2 span{{display:inline-block;padding:6px 34px;border-radius:30px;font-size:28px;font-weight:900;color:#111;
  background:linear-gradient(90deg,#ffb300,#ffd54f);box-shadow:0 6px 20px rgba(255,179,0,.35)}}
.match{{display:grid;grid-template-columns:1fr 210px 1fr;align-items:center;gap:14px;margin:12px 0;padding:16px 22px;
  border-radius:24px;background:linear-gradient(180deg,rgba(255,255,255,.10),rgba(255,255,255,.04));
  border:1px solid rgba(255,255,255,.12);box-shadow:0 10px 30px rgba(0,0,0,.35)}}
.team{{display:flex;align-items:center;gap:16px;font-size:32px;font-weight:700;min-width:0}}
.team span{{white-space:nowrap;overflow:hidden;text-overflow:ellipsis}}
.team.away{{justify-content:flex-end}}
.team img{{width:64px;height:64px;object-fit:contain;flex:none;filter:drop-shadow(0 4px 8px rgba(0,0,0,.5))}}
.mid{{text-align:center}}
.time{{display:inline-flex;align-items:baseline;gap:8px;padding:8px 26px;border-radius:18px;
  background:linear-gradient(180deg,#1fbf75,#0f8f55);box-shadow:0 8px 22px rgba(31,191,117,.35);direction:ltr}}
.time b{{font-size:44px;font-weight:900;line-height:1}}
.time i{{font-style:normal;font-size:24px;font-weight:700;direction:rtl}}
.score{{font-size:44px;font-weight:900}}
.live{{color:#ff4d4d}}
.ch{{margin-top:8px;font-size:21px;font-weight:700;color:#ffd27a}}
footer{{position:relative;margin-top:40px;padding:24px 30px;border-radius:26px;display:flex;align-items:center;
  justify-content:space-between;background:rgba(255,179,0,.10);border:1px solid rgba(255,179,0,.35)}}
footer .t{{font-size:28px;font-weight:900}}
footer .s{{font-size:22px;color:#cbd2e6;font-weight:700}}
footer .dl{{text-align:left;direction:ltr}}
footer .dl b{{display:block;font-size:30px;color:#ffb300}}
.note{{position:relative;text-align:center;margin-top:16px;font-size:19px;color:#8f97b3}}
</style></head><body><div class="poster" id="poster">
<header>
  <div class="brand"><div class="logo">▶</div>Dream<em>TV</em></div>
  <h1>شاهد اليوم على <b>DreamTV</b></h1>
  <div class="date">{date_txt}</div>
</header>
{"".join(blocks)}
<footer>
  <div><div class="t">كل المباريات مباشرة وبجودة عالية</div><div class="s">حمّل التطبيق واشترك الآن</div></div>
  <div class="dl"><b>{html.escape(APP_LINK)}</b><span class="s">Downloader: {html.escape(APP_CODE)}</span></div>
</footer>
<div class="note">الأوقات بتوقيت مكة المكرمة</div>
</div></body></html>'''


def render(html_text, out_png):
    from playwright.sync_api import sync_playwright
    tmp = HERE / "_poster.html"
    tmp.write_text(html_text, encoding="utf-8")
    with sync_playwright() as p:
        b = p.chromium.launch(args=["--no-sandbox"])
        page = b.new_page(viewport={"width": 1080, "height": 1350}, device_scale_factor=1)
        page.goto(tmp.as_uri())
        page.wait_for_timeout(600)
        page.locator("#poster").screenshot(path=str(out_png))
        b.close()
    tmp.unlink(missing_ok=True)


def send_telegram(png, caption):
    token, chat = os.environ.get("TELEGRAM_BOT_TOKEN"), os.environ.get("TELEGRAM_CHAT")
    if not token or not chat:
        print("no telegram settings — skipping send")
        return
    boundary = "----dreamtv" + os.urandom(6).hex()
    parts = []
    for k, v in (("chat_id", chat), ("caption", caption)):
        parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode())
    parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="photo"; filename="poster.png"\r\nContent-Type: image/png\r\n\r\n'.encode())
    parts.append(png.read_bytes())
    parts.append(f"\r\n--{boundary}--\r\n".encode())
    req = urllib.request.Request(f"https://api.telegram.org/bot{token}/sendPhoto", data=b"".join(parts),
                                 headers={"Content-Type": f"multipart/form-data; boundary={boundary}"})
    with urllib.request.urlopen(req, timeout=60) as r:
        res = json.loads(r.read())
    print("telegram:", "ok" if res.get("ok") else res)
    if not res.get("ok"):
        sys.exit(1)


def main():
    day = dt.date.fromisoformat(os.environ["POSTER_DATE"]) if os.environ.get("POSTER_DATE") else dt.datetime.now(TZ).date()
    src = os.environ.get("MATCHES_JSON")
    data = json.loads(pathlib.Path(src).read_text() if src else get(SPORTS_URL))
    todays = [m for m in data.get("matches", []) if dt.datetime.fromtimestamp(m["start"], TZ).date() == day and m.get("state") != "post"]
    if not todays:
        print("no matches today — nothing to post")
        return
    groups = {}
    for m in sorted(todays, key=lambda m: m["start"]):
        groups.setdefault(m["league"], (m.get("league_name") or m["league"], []))[1].append(m)
    ordered = [groups[k] for k in sorted(groups, key=lambda k: LEAGUE_ORDER.index(k) if k in LEAGUE_ORDER else 99)]
    out = HERE / "poster.png"
    render(build_html(day, ordered), out)
    print("poster:", out, out.stat().st_size, "bytes,", len(todays), "matches")
    caption = f"⚽ مباريات اليوم — شاهدها مباشرة على DreamTV\n📲 حمّل التطبيق: {APP_LINK}\n🔢 كود Downloader: {APP_CODE}"
    send_telegram(out, caption)


if __name__ == "__main__":
    main()
