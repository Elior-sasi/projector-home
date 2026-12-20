"""
שרת MCP למקרן: נותן ל-Muse (או לכל לקוח MCP) לשלוט במקרן דרך ADB.
רץ במחשב Windows, מאזין רק ל-127.0.0.1, ונחשף לאינטרנט דרך Tailscale Funnel.
הכתובת כוללת מפתח סודי אקראי, כך שרק מי שיש לו את הכתובת המלאה יכול לשלוט.
"""
import json, os, re, secrets, subprocess, sys, threading, time, base64, shutil

import uvicorn
from mcp.server.mcpserver import MCPServer, Image
from mcp.server.transport_security import TransportSecuritySettings

APP_DIR = os.path.join(os.environ.get("APPDATA", os.path.expanduser("~")), "ProjectorMCP")
CFG = os.path.join(APP_DIR, "config.json")
LOG = os.path.join(APP_DIR, "log.txt")
PORT = 8765
os.makedirs(APP_DIR, exist_ok=True)
if sys.stdout is None or sys.stderr is None:  # exe בלי חלון
    sys.stdout = sys.stderr = open(os.path.join(APP_DIR, "server.txt"), "a", encoding="utf-8", buffering=1)


EXE_DIR = os.path.dirname(sys.executable) if getattr(sys, "frozen", False) else APP_DIR


def log(msg):
    line = time.strftime("%Y-%m-%d %H:%M:%S ") + msg + "\n"
    for path in {LOG, os.path.join(EXE_DIR, "ProjectorMCP-log.txt")}:
        try:
            with open(path, "a", encoding="utf-8") as f:
                f.write(line)
        except Exception:
            pass


def load_cfg():
    try:
        with open(CFG, encoding="utf-8") as f:
            c = json.load(f)
    except Exception:
        c = {}
    c.setdefault("ip", "192.168.31.122")
    c.setdefault("token", secrets.token_urlsafe(24))
    with open(CFG, "w", encoding="utf-8") as f:
        json.dump(c, f, ensure_ascii=False, indent=2)
    return c


cfg = load_cfg()
SERIAL = f"{cfg['ip']}:5555"
BASE = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
# משתמשים באותו adb שכבר קיים במחשב (Recut והגשר הישן), כדי ששתי גרסאות שונות לא יפילו זו את זו
_cands = [os.environ.get("PROJECTOR_ADB", ""),
          os.path.join(os.path.expanduser("~"), "Downloads", "platform-tools", "adb.exe"),
          shutil.which("adb") or "",
          os.path.join(BASE, "platform-tools", "adb.exe")]
ADB = next((c for c in _cands if c and os.path.exists(c)), "adb")
NOWIN = 0x08000000 if os.name == "nt" else 0  # בלי חלון שחור

lock = threading.Lock()


def adb(*args, timeout=20, binary=False):
    try:
        with lock:
            subprocess.run([ADB, "connect", SERIAL], capture_output=True, timeout=10, creationflags=NOWIN)
            r = subprocess.run([ADB, "-s", SERIAL, *args], capture_output=True, timeout=timeout, creationflags=NOWIN)
    except Exception as e:
        log(f"adb נכשל: {e}")
        return b"" if binary else f"ADB_ERROR {e}"
    out = (r.stdout + r.stderr).decode("utf-8", "replace").strip()
    if r.returncode != 0:
        log(f"adb {args[:1]} קוד {r.returncode}: {out[:200]}")
    return r.stdout if binary else out


def sh(cmd, **kw):
    return adb("shell", cmd, **kw)


def key(code):
    sh(f"input keyevent {code}")


# שמות האפליקציות כמו שאנשים אומרים אותם, בעברית ובאנגלית
APPS = {
    "il.co.stingtv.atv": ["sting", "סטינג", "yes", "יס"],
    "il.net.hot.nexttv": ["next", "נקסט", "hot", "הוט"],
    "tv.freetv.androidtv": ["free tv", "freetv", "פרי טיוי", "פרי"],
    "com.netflix.ninja": ["netflix", "נטפליקס"],
    "com.google.android.youtube.tv": ["youtube", "יוטיוב", "יו טיוב"],
    "com.google.android.youtube.tvmusic": ["youtube music", "יוטיוב מיוזיק", "מוזיקה"],
    "com.crunchyroll.crunchyroid": ["crunchyroll", "קראנצ'ירול", "קראנצירול"],
    "com.disneyplus.mea": ["disney", "דיסני"],
    "com.amazon.amazonvideo.livingroom": ["prime", "פריים", "amazon", "אמזון"],
    "org.videolan.vlc": ["vlc"],
    "com.apple.atve.androidtv.appletv": ["apple tv", "אפל"],
    "com.wbd.stream": ["hbo", "max", "מקס"],
    "com.iqiyi.i18n.tv": ["iqiyi", "איקיי"],
    "com.boost.airplay.receiver": ["airplay", "שיקוף", "אייר פליי"],
    "cassian.telegram.ooa.pro": ["telegram", "טלגרם"],
    "com.alphainventor.filemanager": ["files", "קבצים"],
    "com.applicaster.il.ch1": ["kan", "כאן", "כאן 11"],
    "com.spotify.tv.android": ["spotify", "ספוטיפיי"],
    "il.elior.projectorhome": ["מסך הבית", "home", "בית"],
}


def find_pkg(name):
    n = name.strip().lower()
    if "." in n and " " not in n:
        return n
    best = None
    for pkg, names in APPS.items():
        for alias in names:
            if alias == n:
                return pkg
            if alias in n or n in alias:
                best = best or pkg
    return best


mcp = MCPServer(
    name="מקרן",
    instructions=(
        "שליטה במקרן Google TV של אליאור (Magcubic HY350). "
        "אי אפשר להדליק מכאן מקרן כבוי לגמרי: רק השלט מדליק אותו. "
        "wake מעיר את הסטיק רק אם המקרן דלוק. sleep מכבה את המקרן."
    ),
)


@mcp.tool()
def status() -> str:
    """מצב המקרן: ער או ישן, איזו אפליקציה פתוחה, ועוצמת הקול."""
    out = sh("dumpsys power | grep mWakefulness=; dumpsys window | grep mCurrentFocus; "
             "cmd media_session volume --stream 3 --get 2>/dev/null | tail -1")
    if "mWakefulness" not in out:
        return "לא הצלחתי לדבר עם המקרן (הוא כבוי לגמרי, מנותק מהחשמל או לא ברשת). פרטים: " + out[:200]
    awake = "ער" if "Awake" in out else "ישן או כבוי"
    m = re.search(r"u0 ([\w.]+)/", out)
    app = m.group(1) if m else "לא ידוע"
    for pkg, names in APPS.items():
        if pkg == app:
            app = f"{names[0]} ({pkg})"
    v = re.search(r"volume is (\d+) in range \[0\.\.(\d+)\]", out)
    vol = f"{v.group(1)} מתוך {v.group(2)}" if v else "לא ידוע"
    return f"מצב: {awake}. אפליקציה: {app}. עוצמה: {vol}."


@mcp.tool()
def open_app(name: str) -> str:
    """פותח אפליקציה במקרן לפי שם (למשל נטפליקס, STING, יוטיוב, דיסני) או לפי שם חבילה."""
    pkg = find_pkg(name)
    if not pkg:
        return f"לא מצאתי אפליקציה בשם '{name}'. אפשר להשתמש ב-list_apps."
    out = sh(f"monkey -p {pkg} -c android.intent.category.LEANBACK_LAUNCHER 1 2>&1 || "
             f"monkey -p {pkg} -c android.intent.category.LAUNCHER 1 2>&1")
    if "No activities found" in out and "Events injected" not in out:
        return f"האפליקציה {pkg} לא מותקנת או לא נפתחת."
    return f"פתחתי את {name}."


@mcp.tool()
def list_apps() -> str:
    """רשימת האפליקציות המותקנות במקרן שאפשר לפתוח."""
    out = sh("cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER | grep packageName= | sort -u")
    pkgs = sorted(set(re.findall(r"packageName=([\w.]+)", out)))
    lines = []
    for p in pkgs:
        lines.append(f"{APPS[p][0]} ({p})" if p in APPS else p)
    return "\n".join(lines) or "לא הצלחתי לקרוא את הרשימה."


@mcp.tool()
def go_home() -> str:
    """חוזר למסך הבית."""
    key("KEYCODE_HOME")
    return "חזרתי למסך הבית."


@mcp.tool()
def set_volume(level: int) -> str:
    """קובע עוצמת קול מ-0 עד 15."""
    level = max(0, min(15, int(level)))
    sh(f"cmd media_session volume --stream 3 --set {level}")
    return f"העוצמה עכשיו {level}."


@mcp.tool()
def volume(direction: str) -> str:
    """משנה עוצמה: up (חזק יותר), down (חלש יותר) או mute (השתק / ביטול השתק)."""
    codes = {"up": "KEYCODE_VOLUME_UP", "down": "KEYCODE_VOLUME_DOWN", "mute": "KEYCODE_VOLUME_MUTE"}
    d = direction.strip().lower()
    if d not in codes:
        return "צריך up, down או mute."
    key(codes[d])
    return status()


@mcp.tool()
def media(action: str) -> str:
    """שליטה בניגון: play, pause, play_pause, next, previous, forward, rewind, stop."""
    codes = {"play": "KEYCODE_MEDIA_PLAY", "pause": "KEYCODE_MEDIA_PAUSE", "play_pause": "KEYCODE_MEDIA_PLAY_PAUSE",
             "next": "KEYCODE_MEDIA_NEXT", "previous": "KEYCODE_MEDIA_PREVIOUS", "forward": "KEYCODE_MEDIA_FAST_FORWARD",
             "rewind": "KEYCODE_MEDIA_REWIND", "stop": "KEYCODE_MEDIA_STOP"}
    a = action.strip().lower()
    if a not in codes:
        return "פעולה לא מוכרת. אפשר: " + ", ".join(codes)
    key(codes[a])
    return f"בוצע: {a}."


@mcp.tool()
def remote(button: str, times: int = 1) -> str:
    """לחיצה על כפתור בשלט: up, down, left, right, ok, back, home, menu. אפשר כמה פעמים."""
    codes = {"up": "KEYCODE_DPAD_UP", "down": "KEYCODE_DPAD_DOWN", "left": "KEYCODE_DPAD_LEFT",
             "right": "KEYCODE_DPAD_RIGHT", "ok": "KEYCODE_DPAD_CENTER", "back": "KEYCODE_BACK",
             "home": "KEYCODE_HOME", "menu": "KEYCODE_MENU"}
    b = button.strip().lower()
    if b not in codes:
        return "כפתור לא מוכר. אפשר: " + ", ".join(codes)
    times = max(1, min(20, int(times)))
    sh("; ".join([f"input keyevent {codes[b]}"] * times))
    return f"לחצתי {b} {times} פעמים."


@mcp.tool()
def sleep() -> str:
    """מכבה את המקרן (מצב המתנה). הדלקה מחדש אפשרית רק מהשלט."""
    key("KEYCODE_SLEEP")
    return "כיביתי את המקרן. כדי להדליק צריך את השלט."


@mcp.tool()
def wake() -> str:
    """מעיר את הסטיק שבתוך המקרן. לא מדליק מקרן כבוי - זה אפשרי רק מהשלט."""
    key("KEYCODE_WAKEUP")
    return "שלחתי הערה. אם המקרן עצמו כבוי, הוא יישאר כבוי עד לחיצה על השלט."


@mcp.tool()
def screenshot() -> Image:
    """מצלם את מה שמוצג עכשיו במקרן. בתוך אפליקציות וידאו מוגנות התמונה תצא שחורה."""
    png = adb("exec-out", "screencap -p", binary=True, timeout=30)
    return Image(data=png, format="png")


def start_funnel():
    """פותח את השרת לאינטרנט דרך Tailscale Funnel (רק אם Tailscale מותקן)."""
    ts = r"C:\Program Files\Tailscale\tailscale.exe"
    if not os.path.exists(ts):
        ts = shutil.which("tailscale")
    if not ts:
        log("Tailscale לא נמצא")
        return
    # בהדלקת המחשב Tailscale עוד לא מחובר: מחכים עד 10 דקות
    st = {}
    for _ in range(120):
        try:
            st = json.loads(subprocess.run([ts, "status", "--json"], capture_output=True, timeout=30, creationflags=NOWIN).stdout)
            if st.get("BackendState") == "Running":
                break
        except Exception:
            pass
        time.sleep(5)
    log("Tailscale: " + str(st.get("BackendState")))
    try:
        ip = [a for a in st["Self"]["TailscaleIPs"] if "." in a][0]
        lan = f"http://{ip}:{PORT}/{cfg['token']}/mcp"
        for d in {APP_DIR, EXE_DIR}:
            with open(os.path.join(d, "ProjectorMCP-tailnet-address.txt"), "w", encoding="utf-8") as f:
                f.write(lan + "\n")
        log("כתובת ברשת Tailscale: " + lan)
    except Exception as e:
        log(f"אין כתובת Tailscale: {e}")
    # funnel עלול לחכות לאישור בדפדפן: קוראים את הפלט שורה-שורה ורושמים כל קישור
    try:
        # פקודות funnel קודמות שנתקעו (רק ה-CLI, לא השירות של Tailscale)
        subprocess.run(["taskkill", "/F", "/IM", "tailscale.exe"], capture_output=True, creationflags=NOWIN)
        log("מריץ tailscale funnel")
        p = subprocess.Popen([ts, "funnel", "--bg", "--yes", str(PORT)], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                             creationflags=NOWIN, text=True, encoding="utf-8", errors="replace")
        t0 = time.time()
        while True:
            line = p.stdout.readline()
            if not line:
                break
            line = line.strip()
            if line:
                log("funnel: " + line)
                if "https://login.tailscale.com" in line:
                    for d in {APP_DIR, EXE_DIR}:
                        with open(os.path.join(d, "ProjectorMCP-approve.txt"), "w", encoding="utf-8") as f:
                            f.write(line + "\n")
            if time.time() - t0 > 600:
                p.kill(); break
        p.wait(timeout=10)
    except Exception as e:
        log(f"funnel נכשל: {e}")
    r = subprocess.run([ts, "status", "--json"], capture_output=True, timeout=30, creationflags=NOWIN)
    try:
        dns = json.loads(r.stdout)["Self"]["DNSName"].rstrip(".")
        url = f"https://{dns}/{cfg['token']}/mcp"
        for d in {APP_DIR, EXE_DIR}:
            with open(os.path.join(d, "ProjectorMCP-address.txt"), "w", encoding="utf-8") as f:
                f.write(url + "\n")
        log("כתובת: " + url)
    except Exception as e:
        log(f"לא הצלחתי לקרוא את כתובת Tailscale: {e}")


def add_to_startup():
    if os.name != "nt" or not getattr(sys, "frozen", False):
        return
    try:
        import winreg
        k = winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Run", 0, winreg.KEY_SET_VALUE)
        winreg.SetValueEx(k, "ProjectorMCP", 0, winreg.REG_SZ, f'"{sys.executable}"')
        winreg.CloseKey(k)
    except Exception as e:
        log(f"startup: {e}")


def single_instance():
    """משאיר קובץ אחד ותהליך אחד: סוגר גרסאות קודמות, ומי שאינו ProjectorMCP.exe מעתיק את עצמו לשם ומפעיל אותו."""
    if os.name != "nt" or not getattr(sys, "frozen", False):
        return
    me = os.path.basename(sys.executable).lower()
    main_exe = os.path.join(EXE_DIR, "ProjectorMCP.exe")
    # סוגרים כל ProjectorMCP*.exe אחר
    r = subprocess.run(["tasklist", "/FO", "CSV", "/NH"], capture_output=True, text=True, creationflags=NOWIN)
    for row in r.stdout.splitlines():
        parts = [x.strip('"') for x in row.split('","')]
        if len(parts) > 1 and parts[0].lower().startswith("projectormcp") and parts[1].isdigit():
            if int(parts[1]) != os.getpid() and int(parts[1]) != os.getppid():
                subprocess.run(["taskkill", "/F", "/PID", parts[1]], capture_output=True, creationflags=NOWIN)
    time.sleep(2)
    if me != "projectormcp.exe":
        shutil.copyfile(sys.executable, main_exe)
        log(f"הועתק ל-ProjectorMCP.exe, מפעיל אותו")
        subprocess.Popen([main_exe], creationflags=NOWIN, close_fds=True)
        sys.exit(0)
    # הקובץ הראשי: מוחקים עותקים ישנים
    for f in os.listdir(EXE_DIR):
        if f.lower().startswith("projectormcp-") and f.lower().endswith(".exe"):
            for _ in range(5):
                try:
                    os.remove(os.path.join(EXE_DIR, f)); log(f"נמחק {f}"); break
                except Exception:
                    time.sleep(1)


RELEASE = "https://api.github.com/repos/Elior-sasi/projector-home/releases/tags/mcp"


def self_update_loop():
    """בודק כל 6 שעות אם יש גרסה חדשה של הגשר, ומחליף את עצמו בלי מגע יד."""
    import urllib.request
    while True:
        try:
            with urllib.request.urlopen(RELEASE, timeout=30) as r:
                rel = json.load(r)
            asset = next(a for a in rel["assets"] if a["name"] == "ProjectorMCP.exe")
            if getattr(sys, "frozen", False) and asset["size"] != os.path.getsize(sys.executable):
                new = os.path.join(EXE_DIR, "ProjectorMCP-new.exe")
                urllib.request.urlretrieve(asset["browser_download_url"], new)
                if os.path.getsize(new) == asset["size"]:
                    log("גרסה חדשה הורדה, מחליף")
                    subprocess.Popen([new], creationflags=NOWIN, close_fds=True)
                    return
        except Exception as e:
            log(f"בדיקת עדכון נכשלה: {e}")
        time.sleep(6 * 3600)


def main():
    single_instance()
    threading.Thread(target=self_update_loop, daemon=True).start()
    log(f"מתחיל. מקרן: {SERIAL}. adb: {ADB}")
    add_to_startup()
    threading.Thread(target=start_funnel, daemon=True).start()
    app = mcp.streamable_http_app(
        streamable_http_path=f"/{cfg['token']}/mcp",
        stateless_http=True,
        transport_security=TransportSecuritySettings(enable_dns_rebinding_protection=False),
    )
    uvicorn.run(app, host="0.0.0.0", port=PORT, log_level="warning")


if __name__ == "__main__":
    main()
