#!/usr/bin/env python3
"""APK Builder: يطبّق إعدادات اللوحة (الاسم، الحزمة، الألوان، الشعار، السيرفر) على المشروع قبل البناء.
الإعدادات تأتي كـ JSON مشفّر base64 في المتغير CONFIG_B64."""
import base64, io, json, os, re, sys, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, 'app/src/main/res')


def die(msg):
    print('ERROR:', msg)
    sys.exit(1)


def read(p):
    with open(os.path.join(ROOT, p), encoding='utf-8') as f:
        return f.read()


def write(p, s):
    with open(os.path.join(ROOT, p), 'w', encoding='utf-8') as f:
        f.write(s)


def xml_escape(s):
    return (s.replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')
             .replace("'", "\\'").replace('"', '\\"'))


def kt_escape(s):
    return s.replace('\\', '\\\\').replace('"', '\\"').replace('$', '\\$')


cfg = json.loads(base64.b64decode(os.environ.get('CONFIG_B64', '')).decode('utf-8'))
print('Config:', {k: v for k, v in cfg.items()})

name = (cfg.get('app_name') or '').strip()
pkg = (cfg.get('package') or '').strip()
vname = (cfg.get('version_name') or '1.0').strip()
vcode = int(cfg.get('version_code') or 1)
accent = (cfg.get('accent') or '').strip()
bg = (cfg.get('bg') or '').strip()
api_url = (cfg.get('api_url') or '').strip()
server = (cfg.get('server') or '').strip()
server_name = (cfg.get('server_name') or '').strip()
logo_url = (cfg.get('logo_url') or '').strip()
banner_url = (cfg.get('banner_url') or '').strip()
logo_size = (cfg.get('logo_size') or 'm').strip()

if not name or len(name) > 40:
    die('bad app_name')
if not re.fullmatch(r'[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+', pkg):
    die('bad package')
if not re.fullmatch(r'[0-9A-Za-z.\-]{1,20}', vname):
    die('bad version_name')
hexc = re.compile(r'#[0-9A-Fa-f]{6}')

# ---- الحزمة والإصدار ----
g = read('app/build.gradle.kts')
g = re.sub(r'applicationId = "[^"]*"', lambda m: f'applicationId = "{pkg}"', g)
g = re.sub(r'versionCode = \d+', lambda m: f'versionCode = {vcode}', g)
g = re.sub(r'versionName = "[^"]*"', lambda m: f'versionName = "{vname}"', g)
write('app/build.gradle.kts', g)

# ---- اسم التطبيق ----
for p in ('app/src/main/res/values/strings.xml', 'app/src/main/res/values-ar/strings.xml'):
    s = read(p)
    s = re.sub(r'<string name="app_name">.*?</string>', lambda m: f'<string name="app_name">{xml_escape(name)}</string>', s)
    write(p, s)

# ---- الألوان ----
c = read('app/src/main/res/values/colors.xml')
if hexc.fullmatch(accent):
    c = re.sub(r'<color name="accent">#[0-9A-Fa-f]+</color>', lambda m: f'<color name="accent">{accent}</color>', c)
if hexc.fullmatch(bg):
    c = re.sub(r'<color name="bg">#[0-9A-Fa-f]+</color>', lambda m: f'<color name="bg">{bg}</color>', c)
write('app/src/main/res/values/colors.xml', c)

# ---- ربط اللوحة والسيرفر الافتراضي ----
pc_path = 'app/src/main/java/com/mytv/player/PanelConfig.kt'
pc = read(pc_path)
if api_url and re.match(r'https?://', api_url):
    pc = re.sub(r'const val API_URL = "[^"]*"', lambda m: f'const val API_URL = "{kt_escape(api_url)}"', pc)
if server and re.match(r'https?://', server):
    pc = re.sub(r'const val DEFAULT_SERVER = "[^"]*"', lambda m: f'const val DEFAULT_SERVER = "{kt_escape(server.rstrip("/"))}"', pc)
reseller = (cfg.get('reseller') or '').strip()
if re.fullmatch(r'[A-Za-z0-9]{4,16}', reseller):
    pc = re.sub(r'const val RESELLER = "[^"]*"', lambda m: f'const val RESELLER = "{reseller}"', pc)
if server_name:
    pc = re.sub(r'const val DEFAULT_SERVER_NAME = "[^"]*"', lambda m: f'const val DEFAULT_SERVER_NAME = "{kt_escape(server_name)}"', pc)
write(pc_path, pc)

# ---- الشعار (أيقونة + بانر التلفزيون) ----
def fetch_image(url):
    # بعض الاستضافات تحجب الطلبات الغريبة وترجع صفحة HTML بدل الصورة: نتصرف كمتصفح ونعيد المحاولة
    from PIL import Image
    import time
    last = ''
    agents = ['Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36',
              'Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36',
              'curl/8.5.0']
    for attempt in range(8):
        data = b''
        try:
            req = urllib.request.Request(url + ('&' if '?' in url else '?') + 't=' + str(int(time.time())) + str(attempt), headers={
                'User-Agent': agents[attempt % len(agents)],
                'Accept': '*/*'})
            data = urllib.request.urlopen(req, timeout=60).read()
            if len(data) > 5 * 1024 * 1024:
                die('image too large')
            return Image.open(io.BytesIO(data)).convert('RGBA')
        except Exception as e:
            last = f'{e} | first bytes: {data[:120]!r}'
            # الاستضافة أحياناً تحجب طلبات متتالية من نفس الـIP (HTTP 415): ننتظر أطول كل مرة
            time.sleep(min(10 * (attempt + 1), 45))
    # ما قدرنا نجيب الصورة: نوقف البناء بدل ما يطلع التطبيق بشعار دريم بدل شعار الموزع
    die(f'could not load image {url}: {last}')


nodpi = os.path.join(RES, 'drawable-nodpi')
os.makedirs(nodpi, exist_ok=True)

def drop_xml(name):
    p = os.path.join(RES, 'drawable', name)
    if os.path.exists(p):
        os.remove(p)

def cover(img, w, h):
    from PIL import Image
    k = max(w / img.width, h / img.height)
    im = img.resize((max(w, round(img.width * k)), max(h, round(img.height * k))), Image.LANCZOS)
    x, y = (im.width - w) // 2, (im.height - h) // 2
    return im.crop((x, y, x + w, y + h))

logo_img = fetch_image(logo_url) if logo_url else None
banner_img = fetch_image(banner_url) if banner_url else None

if logo_img is not None:
    from PIL import Image
    img = logo_img
    # أيقونة مربعة 512
    side = max(img.size)
    sq = Image.new('RGBA', (side, side), (0, 0, 0, 0))
    sq.paste(img, ((side - img.width) // 2, (side - img.height) // 2), img)
    sq.resize((512, 512), Image.LANCZOS).save(os.path.join(nodpi, 'ic_launcher.png'))
    drop_xml('ic_launcher.xml')

if banner_img is not None or logo_img is not None:
    from PIL import Image
    W, H = 640, 360
    if banner_img is not None:
        # بانر خاص: يغطي المساحة كاملة 16:9
        banner = cover(banner_img, W, H).convert('RGB')
    else:
        bgc = bg if hexc.fullmatch(bg) else '#0E1525'
        rgb = tuple(int(bgc[i:i + 2], 16) for i in (1, 3, 5))
        banner = Image.new('RGBA', (W, H), rgb + (255,))
        if logo_size == 'f':
            lg = cover(logo_img, W, H)
        else:
            box = {'s': (300, 170), 'l': (620, 360)}.get(logo_size, (520, 280))
            lg = logo_img.copy()
            k = min(box[0] / lg.width, box[1] / lg.height)
            lg = lg.resize((max(1, round(lg.width * k)), max(1, round(lg.height * k))), Image.LANCZOS)
        banner.paste(lg, ((W - lg.width) // 2, (H - lg.height) // 2), lg)
        banner = banner.convert('RGB')
    banner.save(os.path.join(nodpi, 'banner.png'))
    drop_xml('banner.xml')

print('Applied OK')
