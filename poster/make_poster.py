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


BIG_CLUBS = {"Al Hilal", "Al Nassr", "Al Ittihad", "Al Ahli", "Al Ahli Saudi", "Real Madrid", "Barcelona", "Manchester City",
             "Liverpool", "Arsenal", "Manchester United", "Chelsea", "Bayern Munich", "Paris Saint-Germain", "Juventus",
             "Inter Milan", "Internazionale", "AC Milan", "Atlético Madrid", "Al Ahly", "Zamalek", "Tottenham Hotspur"}


def pick_featured(groups):
    """مباراة اليوم: الأندية الكبيرة أولاً ثم أهمية الدوري"""
    best, score = None, -1
    for gi, (_, ms) in enumerate(groups):
        for m in ms:
            sc = 10 * ((m["home"] in BIG_CLUBS) + (m["away"] in BIG_CLUBS)) + max(0, 8 - gi)
            if sc > score:
                best, score = m, sc
    return best


def color(c, fallback):
    c = (c or "").strip().lstrip("#")
    return "#" + c if len(c) == 6 else fallback


def brand_logo():
    import base64
    return "data:image/jpeg;base64," + base64.b64encode((HERE / "dreamtv_logo.jpg").read_bytes()).decode()


def logo_src(url):
    return url if os.environ.get("NO_EMBED") else data_uri(url)


def build_html(day, groups):
    names = json.loads((HERE / "teams_ar.json").read_text(encoding="utf-8"))
    ar = lambda n: names.get(n, n)
    date_txt = f"{DAYS[day.weekday()]} {day.day} {MONTHS[day.month - 1]}"
    # كل المباريات بنفس المقاس (بدون مربع كبير لمباراة اليوم)
    feat = None

    def mid_html(m, big=False):
        if m.get("state") == "in":
            return f'<div class="score live">{html.escape(str(m.get("home_score","")))} - {html.escape(str(m.get("away_score","")))}</div>'
        hhmm, ampm = time12(m["start"])
        return f'<div class="time{" big" if big else ""}"><b>{hhmm}</b><i>{ampm}</i></div>'

    hero = ""
    if feat:
        hc, ac = color(feat.get("home_color"), "#1e3a8a"), color(feat.get("away_color"), "#7f1d1d")
        ch = feat.get("channel") or ""
        hero = f'''
        <div class="hero" style="--hc:{hc};--ac:{ac}">
          <div class="tag">⭐ مباراة اليوم • {html.escape(feat.get("league_name") or "")}</div>
          <div class="hrow">
            <div class="hteam"><div class="disc"><img src="{logo_src(feat.get("home_logo"))}"></div><span>{html.escape(ar(feat["home"]))}</span></div>
            <div class="hmid"><div class="vs">VS</div>{mid_html(feat, True)}{f'<div class="ch">📺 {html.escape(ch)}</div>' if ch else ''}</div>
            <div class="hteam"><div class="disc"><img src="{logo_src(feat.get("away_logo"))}"></div><span>{html.escape(ar(feat["away"]))}</span></div>
          </div>
        </div>'''

    blocks = []
    for league_name, matches in groups:
        rows = []
        for m in matches:
            if m is feat:
                continue
            hc, ac = color(m.get("home_color"), "#334155"), color(m.get("away_color"), "#334155")
            ch = m.get("channel") or ""
            rows.append(f'''
            <div class="match" style="--hc:{hc};--ac:{ac}">
              <div class="team home"><img src="{logo_src(m.get("home_logo"))}"><span>{html.escape(ar(m["home"]))}</span></div>
              <div class="mid">{mid_html(m)}{f'<div class="ch">{html.escape(ch)}</div>' if ch else ''}</div>
              <div class="team away"><span>{html.escape(ar(m["away"]))}</span><img src="{logo_src(m.get("away_logo"))}"></div>
            </div>''')
        if rows:
            blocks.append(f'<section><h2><span>{html.escape(league_name)}</span></h2>{"".join(rows)}</section>')

    return f'''<!doctype html><html lang="ar" dir="rtl"><head><meta charset="utf-8"><style>
{font_face()}
*{{box-sizing:border-box;margin:0;padding:0}}
body{{background:#020617;font-family:'Cairo',sans-serif;width:1080px}}
.poster{{width:1080px;padding:50px 50px 40px;color:#fff;position:relative;overflow:hidden;background:#030a14}}
/* إضاءة الملعب */
.poster:before{{content:"";position:absolute;inset:0;
  background:
   conic-gradient(from 200deg at 10% -5%,transparent 0 8deg,rgba(255,255,255,.10) 12deg,transparent 22deg),
   conic-gradient(from 130deg at 90% -5%,transparent 0 8deg,rgba(255,255,255,.10) 12deg,transparent 22deg),
   radial-gradient(900px 420px at 50% 0%,rgba(56,189,248,.20),transparent 70%);}}
/* عشب الملعب أسفل */
.poster:after{{content:"";position:absolute;left:0;right:0;bottom:0;height:46%;opacity:.55;
  background:
   linear-gradient(180deg,#030a14 0%,transparent 35%),
   repeating-linear-gradient(90deg,#0b3d22 0 90px,#0e4a29 90px 180px);
  -webkit-mask:linear-gradient(180deg,transparent,#000 40%);}}
.poster > *{{position:relative;z-index:1}}
header{{text-align:center;margin-bottom:26px}}
.brandlogo{{width:190px;height:190px;border-radius:30px;box-shadow:0 0 50px rgba(40,140,255,.55);display:block;margin:0 auto 4px}}
.brand{{display:inline-flex;align-items:center;gap:12px;font-weight:900;font-size:34px;direction:ltr}}
.logo{{width:54px;height:54px;border-radius:16px;background:linear-gradient(135deg,#ffb300,#ff6a00);display:flex;
  align-items:center;justify-content:center;font-size:26px;color:#111;box-shadow:0 0 34px rgba(255,140,0,.6)}}
.brand em{{font-style:normal;color:#ffb300}}
h1{{font-size:70px;font-weight:900;line-height:1.15;margin-top:8px;text-shadow:0 6px 30px rgba(0,0,0,.6)}}
h1 b{{color:#ffb300}}
.date{{display:inline-block;margin-top:8px;padding:6px 28px;border-radius:40px;font-size:28px;font-weight:700;
  background:rgba(255,255,255,.08);border:1px solid rgba(255,255,255,.18)}}
.hero{{margin:6px 0 10px;border-radius:34px;padding:22px 26px 26px;position:relative;overflow:hidden;
  background:linear-gradient(110deg,var(--hc) 0%,rgba(3,10,20,.9) 48%,rgba(3,10,20,.9) 52%,var(--ac) 100%);
  border:2px solid rgba(255,255,255,.22);box-shadow:0 24px 60px rgba(0,0,0,.55)}}
.hero:before{{content:"";position:absolute;inset:0;background:radial-gradient(400px 220px at 50% 50%,rgba(255,255,255,.12),transparent 70%)}}
.tag{{position:relative;text-align:center;font-size:26px;font-weight:900;color:#ffd54f;margin-bottom:10px}}
.hrow{{position:relative;display:grid;grid-template-columns:1fr 260px 1fr;align-items:center}}
.hteam{{text-align:center}}
.disc{{width:190px;height:190px;margin:0 auto 12px;border-radius:50%;display:flex;align-items:center;justify-content:center;
  background:radial-gradient(circle at 35% 30%,rgba(255,255,255,.35),rgba(255,255,255,.08) 60%);
  border:3px solid rgba(255,255,255,.35);box-shadow:0 0 40px rgba(255,255,255,.15),inset 0 0 30px rgba(0,0,0,.25)}}
.disc img{{width:140px;height:140px;object-fit:contain;filter:drop-shadow(0 8px 14px rgba(0,0,0,.5))}}
.hteam span{{font-size:40px;font-weight:900;text-shadow:0 4px 16px rgba(0,0,0,.6)}}
.hmid{{text-align:center}}
.vs{{font-size:64px;font-weight:900;font-style:italic;color:#fff;opacity:.9;letter-spacing:2px;text-shadow:0 0 24px rgba(255,255,255,.35)}}
section{{margin-top:22px}}
h2{{text-align:center;margin-bottom:10px}}
h2 span{{display:inline-block;padding:4px 30px;border-radius:30px;font-size:26px;font-weight:900;color:#111;
  background:linear-gradient(90deg,#ffb300,#ffe082)}}
.match{{display:grid;grid-template-columns:1fr 200px 1fr;align-items:center;gap:12px;margin:10px 0;padding:14px 20px;
  border-radius:22px;border:1px solid rgba(255,255,255,.14);
  background:linear-gradient(90deg,color-mix(in srgb,var(--hc) 55%,transparent) 0%,rgba(10,18,32,.92) 30%,rgba(10,18,32,.92) 70%,color-mix(in srgb,var(--ac) 55%,transparent) 100%)}}
.team{{display:flex;align-items:center;gap:14px;font-size:31px;font-weight:700;min-width:0}}
.team span{{white-space:nowrap;overflow:hidden;text-overflow:ellipsis}}
.team.away{{justify-content:flex-end}}
.team img{{width:62px;height:62px;object-fit:contain;flex:none;filter:drop-shadow(0 4px 8px rgba(0,0,0,.6))}}
.mid{{text-align:center}}
.time{{display:inline-flex;align-items:baseline;gap:6px;padding:6px 22px;border-radius:16px;direction:ltr;
  background:#fff;color:#0b1220;box-shadow:0 6px 18px rgba(0,0,0,.35)}}
.time b{{font-size:40px;font-weight:900;line-height:1}}
.time i{{font-style:normal;font-size:22px;font-weight:900;direction:rtl}}
.time.big{{padding:8px 30px;background:linear-gradient(180deg,#ffd54f,#ffb300)}}
.time.big b{{font-size:52px}}
.score{{font-size:46px;font-weight:900}}
.live{{color:#ff4d4d}}
.ch{{margin-top:6px;font-size:21px;font-weight:700;color:#ffe082}}
footer{{margin-top:34px;padding:22px 28px;border-radius:24px;display:flex;align-items:center;justify-content:space-between;
  background:linear-gradient(90deg,rgba(255,179,0,.22),rgba(255,179,0,.06));border:1px solid rgba(255,179,0,.45)}}
footer .t{{font-size:28px;font-weight:900}}
footer .s{{font-size:21px;color:#d6dbea;font-weight:700}}
footer .dl{{text-align:left;direction:ltr}}
footer .dl b{{display:block;font-size:30px;color:#ffb300}}
.note{{text-align:center;margin-top:14px;font-size:19px;color:#9aa3bd}}
</style></head><body><div class="poster" id="poster">
<header>
  <img class="brandlogo" src="{brand_logo()}">
  <h1>شاهد اليوم على <b>DreamTV</b></h1>
  <div class="date">{date_txt}</div>
</header>
{hero}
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
    page = build_html(day, ordered)
    if os.environ.get("HTML_ONLY"):
        (HERE / "poster_preview.html").write_text(page, encoding="utf-8")
        print("html written"); return
    render(page, out)
    print("poster:", out, out.stat().st_size, "bytes,", len(todays), "matches")
    caption = f"⚽ مباريات اليوم — شاهدها مباشرة على DreamTV\n📲 حمّل التطبيق: {APP_LINK}\n🔢 كود Downloader: {APP_CODE}"
    send_telegram(out, caption)


if __name__ == "__main__":
    main()
