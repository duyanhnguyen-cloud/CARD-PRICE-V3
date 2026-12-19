import json
import os
import random
import re
import shutil
import subprocess
import time
import unicodedata
import urllib.request
from collections import Counter
from datetime import datetime, timezone
from urllib.parse import quote_plus, urljoin

import websocket
from bs4 import BeautifulSoup

CARDS_FILE = "cards.txt"
OUTPUT_JSON = "latest_prices.json"
CURSOR_FILE = "cursor.txt"
BATCH_SIZE = int(os.getenv("BATCH_SIZE", "40"))
MAX_SALES_PER_CARD = int(os.getenv("LIMIT_SOLD", "10"))

CDP_PORT = int(os.getenv("CDP_PORT", "9222"))
PROFILE_DIR = os.path.join(os.path.expanduser("~"), ".card_bot_chrome")
SCP_HOME = "https://www.sportscardspro.com/"

PRICE_RE = re.compile(r"\$\s?([0-9][0-9,]*\.?[0-9]*)")
BRACKET_RE = re.compile(r"\[([^\]]+)\]")
BASE_BRACKET_OK = {"base", "base card", "base rc", "base rookie", "rc", "rookie"}
MATCH_ATTAX_ALPHA_NUM_RE = re.compile(r"#\s*[A-Za-z0-9-]*[A-Za-z][A-Za-z0-9-]*\b")
SEASON_RE = re.compile(r"\b(20\d{2})\s*[/\- ]\s*(?:20)?(\d{2})\b")
DETAIL_SEASON_RE = re.compile(
    r"(?<![\d#/])(?:20)?(\d{2})\s*[/\-]\s*(?:20)?(\d{2})(?![\d/])"
)
YEAR_RE = re.compile(r"\b(20\d{2})\b")

GRADED_RE = re.compile(
    r"\b(PSA|BGS|SGC|CGC|CSG|TAG|HGA|ACE|MANA)\s*[-]?\s*\d",
    re.IGNORECASE,
)
LOT_RE = re.compile(
    r"\b(?:lot\s+of|card\s+lot|bundle|complete\s+set|team\s+set|base\s+set|"
    r"multi[- ]?card|hobby\s+box|mega\s+box|blaster|sealed\s+box|retail\s+box|"
    r"fat\s+pack|value\s+pack|cello\s+pack|booster\s+pack|mystery\s+pack|"
    r"tin|oversized|jumbo|booklet|pick\s+your\s+card|u[- ]?pick)\b"
    r"|\(\s*x\d+\s*\)|\bx[2-9]\b|\bx\d{2,}\b",
    re.IGNORECASE,
)
AUTO_RE = re.compile(
    r"\b(?:autos?|autographs?|autographed|signed|signatures?(?!\s+style)|signings?|"
    r"cut\s+signatures?|dual\s+autos?|triple\s+autos?|penmanship|ink|scripts?|"
    r"masterstrokes?|endorsements?|scribbles?|autographics?|monikers?|chirography|"
    r"marks\s+of\s+(?:excellence|greatness|distinction|honor|fame)|"
    r"modern\s+marks|timeless\s+marks|lightning\s+strike|canvas\s+creations?|"
    r"select\s+pairings?|pitchside|"
    r"(?:global|international|club|flashback|star|rookie|dual|triple|hoodie)\s+graphs?|"
    r"rpa(?!\s*[-]?\s*\d))\b",
    re.IGNORECASE,
)
PATCH_RE = re.compile(
    r"(?:\b(?:relics?|patch(?:es)?|jerseys?|memorabilia|swatch(?:es)?|materials?|"
    r"game[- ]?used|match[- ]?worn|player[- ]?worn|"
    r"kit\s+kings?|galaxy\s+gear|cutting\s+edge|"
    r"(?:laundry|treasured)\s+tags?|brand\s+logos?|silhouettes?|"
    r"rpa(?!\s*[-]?\s*\d))\b|"
    r"\bpanini\s+select\b.*?\b(?:double\s+team|sparks)\b|"
    r"\b(?:double\s+team|sparks)\b.*?\bpanini\s+select\b)",
    re.IGNORECASE,
)
AUTO_RELIC_RE = re.compile(
    r"(?:\b(?:autos?|autographs?|autographed|signed|signatures?(?!\s+style)|signings?|"
    r"relics?|patch(?:es)?|jerseys?|memorabilia|swatch(?:es)?|materials?|"
    r"cut\s+signatures?|dual\s+autos?|triple\s+autos?|penmanship|ink|scripts?|"
    r"masterstrokes?|endorsements?|scribbles?|autographics?|monikers?|chirography|"
    r"marks\s+of\s+(?:excellence|greatness|distinction|honor|fame)|"
    r"modern\s+marks|timeless\s+marks|lightning\s+strike|canvas\s+creations?|"
    r"select\s+pairings?|pitchside|"
    r"(?:global|international|club|flashback|star|rookie|dual|triple|hoodie)\s+graphs?|"
    r"game[- ]?used|match[- ]?worn|player[- ]?worn|"
    r"kit\s+kings?|galaxy\s+gear|cutting\s+edge|"
    r"(?:laundry|treasured)\s+tags?|brand\s+logos?|silhouettes?|"
    r"rpa(?!\s*[-]?\s*\d))\b|"
    r"\bpanini\s+select\b.*?\b(?:double\s+team|sparks)\b|"
    r"\b(?:double\s+team|sparks)\b.*?\bpanini\s+select\b)",
    re.IGNORECASE,
)
INSERT_RE = re.compile(
    r"\b(?:insert|golden\s+baller|dream\s+box|kaboom|downtown|stained\s+glass|color\s+blast|colorblast|"
    r"manga|emergent|breakaway|fireworks|global\s+icons|new\s+era|scorchers|"
    r"fractal|vortex|brilliance|thunder|wunderkind|golazo|national\s+landmarks|"
    r"starlight|helix|aurora|titan|mythic|marvels|pitch\s+kings|club\s+legends|"
    r"future\s+stars|zero\s+gravity|shadow\s+etch|radiating|net\s+marvels|"
    r"team\s+logo|checklist|trophy|limited\s+edition|100\s+club|centurion|"
    r"man\s+of\s+the\s+match|motm|signature\s+style|black\s+edge|heritage|"
    r"box[- ]to[- ]box|red\s+hot|hot\s*(?:&|and)\s*cold|build[- ]?a[- ]?baller|"
    r"ultimate|time\s+to\s+shine|worldies|chrome\s+shield|hall\s+of\s+fame|"
    r"pro\s+elite|stealth\s+strike|vintage\s+vibes|legends?|gladiators?|cup\s+champions?|club\s+champions?)\b",
    re.IGNORECASE,
)
PARALLEL_RE = re.compile(
    r"\b(?:silver|gold|red|blue|green|purple|orange|pink|yellow|black|teal|aqua|"
    r"bronze|copper|platinum|emerald|ruby|sapphire|magenta|neon|fluorescent|"
    r"rainbow|white\s+(?:sparkle|ice|prism|prizm|wave|mojo|knight|hyper|laser|disco|refractor)|"
    r"rose\s+(?:gold|wave|mojo|ice)|"
    r"refractor|x[- ]?fractor|superfractor|hyper|wave|cracked\s+ice|ice|mojo|"
    r"shimmer|scope|velocity|laser|disco|fast\s+break|tiger|zebra|peacock|camo|"
    r"snakeskin|elephant|nebula|vinyl|holo|holographic|press\s+proof|die[- ]?cut|"
    r"tie[- ]?dye|cosmic|pulsar|sepia|negative|checkerboard|genesis|honeycomb|"
    r"no\s+huddle|reactive|flash|atomic|speckle|sparkle|glitter|confetti|lava|"
    r"magma|ray\s*wave|sonic|logofractor|geometric|chameleon|finite|multi[- ]?color|"
    r"tri[- ]?color|mirror|foil|parallel|variation|photo\s+var|image\s+var|"
    r"short\s+print|ssp|sp|case\s+hit|choice|tmall|fotl|asian|asia)\b",
    re.IGNORECASE,
)
SERIAL_RE = re.compile(
    r"(?<![\d/])(?:(\d{1,3})\s*/\s*(\d{1,4})|/\s*(\d{1,4}))(?![\d/])"
)
VALID_SERIAL_DENOMS = {
    1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 12, 15, 18, 20, 22, 23, 24, 25,
    30, 35, 39, 40, 45, 49, 50, 60, 65, 70, 75, 76, 80, 85, 88, 90,
    95, 99, 100, 125, 135, 149, 150, 175, 188, 199, 200, 225, 249,
    250, 275, 299, 300, 349, 350, 399, 400, 499, 500, 599, 750, 799,
    999, 1000,
}

NON_BASE_TYPES = ("insert", "parallel", "numbered", "auto", "patch", "auto_relic")

SET_STOPWORDS = {
    "panini", "topps", "prizm", "chrome", "select", "mosaic", "donruss",
    "optic", "bowman", "match", "attax", "extra", "world", "cup", "soccer",
    "football", "uefa", "fifa", "card", "cards", "base", "limited", "edition",
    "champions", "league", "competitions", "club", "premier", "ucl", "uel",
    "euro", "copa", "serie", "bundesliga", "liga", "ligue", "eredivisie",
    "flagship", "monopoly", "sticker", "stickers", "barcelona", "madrid",
    "arsenal", "chelsea", "liverpool", "bayern", "juventus", "psg",
    "tottenham", "manchester", "inter", "real", "city", "united",
    "silver", "gold", "red", "blue", "green", "purple", "orange", "pink",
    "black", "auto", "patch", "relic", "wave", "ice", "mojo", "shimmer",
    "hyper", "disco", "rookie", "star", "skill", "numbered", "insert",
    "parallel", "refractor", "holo", "foil", "vintage", "vibes", "legend",
    "legends", "stealth", "strike", "gladiator", "gladiators", "worldies",
    "heritage", "shield",
}
NAME_PARTICLES = {
    "de", "da", "di", "la", "le", "el", "al", "van", "von", "san", "dos", "das", "del",
}
STRICT_FIRST_NAME_LASTS = {
    "ronaldo", "bellingham", "mbappe", "thuram", "hernandez", "williams",
    "mendes", "neves", "silva", "martinez", "fernandez", "alvarez", "diaz",
    "garcia", "rodriguez", "torres", "lopez", "costa", "james", "gomez",
}


def _norm_ascii(text: str) -> str:
    nfd = unicodedata.normalize("NFKD", text or "")
    return "".join(ch for ch in nfd if not unicodedata.combining(ch)).lower()


def is_base_query(query: str) -> bool:
    return bool(re.search(r"\bbase\b", query or "", re.IGNORECASE))


def build_search_query(query: str) -> str:
    cleaned = re.sub(r"\bbase\s+card\b|\bbase\b", " ", query or "", flags=re.IGNORECASE)
    cleaned = re.sub(r"\s+", " ", cleaned).strip()
    return cleaned or (query or "").strip()


def extract_query_card_number(query: str) -> str | None:
    m = re.search(r"#\s*(\d+)\b", query or "")
    return m.group(1) if m else None


def card_number_sort_key(title: str) -> tuple[int, int]:
    m = re.search(r"#(\d+)\b", title or "")
    if m:
        return (1, -int(m.group(1)))
    return (0, 0)


def extract_query_years(query: str) -> tuple[str | None, str | None, str | None]:
    q = query or ""
    m = SEASON_RE.search(q)
    if m:
        y1, y2_short = m.group(1), m.group(2)
        if int(y2_short) == (int(y1) % 100) + 1:
            return y1, y1[:2] + y2_short, y2_short
    ym = YEAR_RE.search(q)
    if ym:
        return ym.group(1), None, None
    return None, None, None


def year_match_score(query: str, set_name: str) -> int:
    q_low = (query or "").lower()
    s_low = (set_name or "").lower()
    y1, y2, y2_short = extract_query_years(q_low)
    if not y1 or not s_low:
        return 0
    if y2 and y2_short and any(
        pat in s_low
        for pat in (f"{y1}-{y2_short}", f"{y1}/{y2_short}", f"{y1}-{y2}", f"{y1}/{y2}")
    ):
        return 4
    if y1 in s_low:
        return 3
    if y2 and y2 in s_low:
        return 2
    if "match attax" in q_low and YEAR_RE.search(s_low):
        return -4
    return 0


def set_compatibility_ok(query: str, set_name: str) -> bool:
    q_low = (query or "").lower()
    s_low = (set_name or "").lower()
    if "panini" in q_low and "topps" in s_low and "panini" not in s_low:
        return False
    if "topps" in q_low and "panini" in s_low and "topps" not in s_low:
        return False
    if "match attax" in q_low and "match attax" not in s_low:
        return False
    return True


def set_match_score(query: str, set_name: str) -> int:
    q_low = (query or "").lower()
    s_low = (set_name or "").lower()
    if not s_low:
        return 0
    score = year_match_score(q_low, s_low)
    for kw, pts in (("match attax", 3), ("prizm", 3), ("world cup", 2), ("chrome", 2)):
        if kw in q_low and kw in s_low:
            score += pts
    for noisy in ("extra", "sticker", "monopoly"):
        if noisy in s_low:
            score += 2 if noisy in q_low else -3
    return score


def has_conflicting_season(query: str, title: str) -> bool:
    y1, y2, _ = extract_query_years(query)
    if not y1:
        return False
    q_low = (query or "").lower()
    is_ma = "match attax" in q_low
    if not is_ma and y2 is None:
        return False

    target_start = int(y1)
    found_season = False
    for m in DETAIL_SEASON_RE.finditer(title or ""):
        g1, g2 = int(m.group(1)), int(m.group(2))
        if g2 == (g1 + 1) % 100 and 15 <= g1 <= 35:
            found_season = True
            if 2000 + g1 != target_start:
                return True
    if not found_season and is_ma:
        years = [int(y) for y in YEAR_RE.findall(title or "") if 2015 <= int(y) <= 2035]
        if years and all(y < target_start for y in years):
            return True
    return False


def extract_variant_tokens(query: str) -> set[str]:
    phrases = set()
    low = (query or "").lower()
    for regex in (PARALLEL_RE, AUTO_RELIC_RE, INSERT_RE):
        for m in regex.finditer(low):
            phrase = re.sub(r"[\s\-]+", " ", m.group(0).strip())
            if len(phrase) >= 2:
                phrases.add(phrase)
    if re.search(r"\bnumbered\b", low) or is_numbered(low):
        phrases.add("numbered")
    return phrases


def variant_match_score(variant_tokens: set[str], full_title: str, c_type: str) -> int:
    low = re.sub(r"[\s\-]+", " ", (full_title or "").lower())
    score = 0
    for tok in variant_tokens:
        if tok == "numbered":
            if c_type == "numbered" or is_numbered(full_title):
                score += 1
        elif tok in ("auto", "autograph", "autographed"):
            if re.search(r"\bauto(?:graph|graphed)?\b", low):
                score += 1
        elif re.search(rf"\b{re.escape(tok)}\b", low):
            score += 1
    return score


def is_numbered(text: str) -> bool:
    if re.search(r"\b(?:1\s*of\s*1|one\s+of\s+one)\b", text, re.IGNORECASE):
        return True
    for m in SERIAL_RE.finditer(text):
        left, right_pair, right_only = m.group(1), m.group(2), m.group(3)
        denom_str = right_pair or right_only
        if not denom_str:
            continue
        denom = int(denom_str)
        if denom not in VALID_SERIAL_DENOMS:
            continue
        if left is not None:
            num = int(left)
            if num <= 0 or num > denom:
                continue
            if (
                15 <= num <= 30
                and denom == num + 1
                and not re.search(rf"#\s*{re.escape(left)}\s*/", text)
            ):
                continue
        return True
    return False


def classify_card_type(title: str, set_name: str = "", is_scp_title: bool = False) -> str:
    combined = f"{title} ({set_name})" if set_name else (title or "")
    raw = combined.strip()
    if not raw:
        return "base"

    check = re.sub(r"\b(?:red\s+bull|red\s+star)\b", " ", raw, flags=re.IGNORECASE)

    if GRADED_RE.search(check):
        return "graded"
    if LOT_RE.search(check):
        return "lot"
    hit_check = re.sub(
        r"(?:\[\s*(?:white|red|blue|black|yellow|green|navy|sky|pink|orange|purple|gold|silver|striped|alternate|home|away|third|keeper|goalkeeper|retro|classic|throwback)\s+jerseys?\s*\]|"
        r"\bjersey\s+(?:numbers?|match)\b|"
        r"\b(?:signature\s+style|(?:facsimile|printed|replica|laser|stamped)\s+(?:autos?|autographs?|signatures?)|unsigned|no\s+(?:autos?|autographs?)|non[- ]?auto)\b)",
        " ",
        check,
        flags=re.IGNORECASE,
    )
    has_auto = bool(AUTO_RE.search(hit_check))
    has_patch = bool(PATCH_RE.search(hit_check))
    if has_auto and has_patch:
        return "auto_relic"
    if has_auto:
        return "auto"
    if has_patch:
        return "patch"
    if is_numbered(check):
        return "numbered"
    if INSERT_RE.search(check):
        return "insert"
    if PARALLEL_RE.search(check):
        return "parallel"

    if is_scp_title and "match attax" in check.lower() and MATCH_ATTAX_ALPHA_NUM_RE.search(title or ""):
        return "insert"

    for bm in BRACKET_RE.finditer(check):
        tag = re.sub(r"\s+", " ", bm.group(1).strip().lower())
        if tag not in BASE_BRACKET_OK:
            return "parallel"

    return "base"


def infer_card_type_from_sales(
    parent_type: str, sales: list[dict], raw_types: list[str]
) -> str:
    if parent_type != "base" or not sales:
        return parent_type
    non_base = Counter(t for t in raw_types if t in NON_BASE_TYPES)
    if not non_base:
        return parent_type
    dominant, dom_count = non_base.most_common(1)[0]
    if dom_count >= 2 or dom_count * 3 >= len(sales):
        for s in sales:
            if s["card_type"] == "base":
                s["card_type"] = dominant
                s["is_base"] = False
        return dominant
    return parent_type


def find_browser_executable() -> str:
    env_path = os.getenv("CHROME_PATH", "").strip()
    if env_path and os.path.exists(env_path):
        return env_path

    candidates = [
        os.path.join(os.environ.get("ProgramFiles", r"C:\Program Files"), r"Google\Chrome\Application\chrome.exe"),
        os.path.join(os.environ.get("ProgramFiles(x86)", r"C:\Program Files (x86)"), r"Google\Chrome\Application\chrome.exe"),
        os.path.join(os.environ.get("LOCALAPPDATA", ""), r"Google\Chrome\Application\chrome.exe"),
        os.path.join(os.environ.get("ProgramFiles(x86)", r"C:\Program Files (x86)"), r"Microsoft\Edge\Application\msedge.exe"),
        os.path.join(os.environ.get("ProgramFiles", r"C:\Program Files"), r"Microsoft\Edge\Application\msedge.exe"),
    ]
    for path in candidates:
        if path and os.path.exists(path):
            return path

    for name in ("chrome", "google-chrome", "msedge"):
        found = shutil.which(name)
        if found:
            return found

    raise RuntimeError("Không tìm thấy Chrome hoặc Edge. Hãy cài Chrome hoặc đặt biến CHROME_PATH.")


def _local_get_json(url: str, method: str = "GET"):
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    req = urllib.request.Request(url, method=method)
    with opener.open(req, timeout=5) as resp:
        return json.loads(resp.read().decode("utf-8"))


def get_cdp_targets() -> list | None:
    try:
        return _local_get_json(f"http://127.0.0.1:{CDP_PORT}/json/list")
    except Exception:
        return None


def ensure_browser_ws_url() -> str:
    targets = get_cdp_targets()
    if targets is None:
        browser = find_browser_executable()
        os.makedirs(PROFILE_DIR, exist_ok=True)
        print(f"[*] Đang mở trình duyệt: {browser}", flush=True)
        print(f"[*] Hồ sơ lưu cookie tại: {PROFILE_DIR}", flush=True)
        subprocess.Popen(
            [
                browser,
                f"--remote-debugging-port={CDP_PORT}",
                f"--user-data-dir={PROFILE_DIR}",
                "--no-first-run",
                "--no-default-browser-check",
                SCP_HOME,
            ],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        for _ in range(40):
            time.sleep(0.5)
            targets = get_cdp_targets()
            if targets is not None:
                break
        if targets is None:
            raise RuntimeError(f"Không kết nối được cổng debug Chrome {CDP_PORT}.")

    pages = [t for t in targets if t.get("type") == "page" and t.get("webSocketDebuggerUrl")]
    for p in pages:
        if "sportscardspro.com" in (p.get("url") or "").lower():
            return p["webSocketDebuggerUrl"]
    if pages:
        return pages[0]["webSocketDebuggerUrl"]

    for method in ("PUT", "GET"):
        try:
            new_tab = _local_get_json(
                f"http://127.0.0.1:{CDP_PORT}/json/new?{quote_plus(SCP_HOME)}",
                method=method,
            )
            if new_tab.get("webSocketDebuggerUrl"):
                return new_tab["webSocketDebuggerUrl"]
        except Exception:
            pass
    raise RuntimeError("Không tìm thấy tab trình duyệt để điều khiển.")


def is_blocked(status_code: int, text: str) -> bool:
    if status_code in (403, 429, 503):
        return True
    low = (text or "").lower()
    return any(
        kw in low
        for kw in (
            "<title>just a moment",
            "verify you are human",
            "attention required",
            "access denied",
            "checking if the site connection is secure",
            "enable javascript and cookies to continue",
        )
    )


def is_challenge_page(title: str, body_head: str) -> bool:
    t = (title or "").lower()
    b = (body_head or "").lower()
    if any(kw in t for kw in ("just a moment", "attention required", "access denied")):
        return True
    return any(
        kw in b
        for kw in (
            "verify you are human",
            "checking if the site connection is secure",
            "enable javascript and cookies to continue",
        )
    )


class CDPClient:
    def __init__(self, ws_url: str):
        self.ws = websocket.create_connection(ws_url, timeout=30, suppress_origin=True)
        self.msg_id = 0

    def close(self) -> None:
        try:
            self.ws.close()
        except Exception:
            pass

    def call(self, method: str, params: dict | None = None) -> dict:
        self.msg_id += 1
        mid = self.msg_id
        self.ws.send(json.dumps({"id": mid, "method": method, "params": params or {}}))
        while True:
            raw = self.ws.recv()
            msg = json.loads(raw)
            if msg.get("id") == mid:
                if "error" in msg:
                    raise RuntimeError(f"CDP error ({method}): {msg['error']}")
                return msg.get("result", {})

    def eval_js(self, expression: str, await_promise: bool = False):
        res = self.call(
            "Runtime.evaluate",
            {
                "expression": expression,
                "returnByValue": True,
                "awaitPromise": await_promise,
            },
        )
        if "exceptionDetails" in res:
            raise RuntimeError(f"JS exception: {res['exceptionDetails']}")
        return res.get("result", {}).get("value")

    def navigate_and_wait(self, url: str, timeout: int = 120) -> tuple[bool, str, str]:
        self.call("Page.navigate", {"url": url})
        time.sleep(2.0)
        deadline = time.time() + timeout
        last_warn = 0.0

        while time.time() < deadline:
            try:
                info = self.eval_js(
                    """({
                        url: location.href || '',
                        title: document.title || '',
                        ready: document.readyState || '',
                        bodyHead: (document.body && document.body.innerText ? document.body.innerText.slice(0, 600) : '')
                    })"""
                )
            except Exception:
                time.sleep(1.5)
                continue

            if not isinstance(info, dict):
                time.sleep(1.0)
                continue

            cur_url = info.get("url", "")
            title = info.get("title", "")
            ready = info.get("ready", "")
            body_head = info.get("bodyHead", "")

            if "sportscardspro.com" not in cur_url.lower():
                time.sleep(1.0)
                continue

            if is_challenge_page(title, body_head):
                now = time.time()
                if now - last_warn >= 12:
                    print(
                        "  [!] Cloudflare đang kiểm tra -> hãy tích ô xác minh trên cửa sổ Chrome...",
                        flush=True,
                    )
                    last_warn = now
                time.sleep(1.5)
                continue

            if ready == "complete" and title.strip():
                try:
                    html = self.eval_js("document.documentElement.outerHTML") or ""
                    return True, cur_url, html
                except Exception:
                    time.sleep(1.0)
                    continue

            time.sleep(1.0)

        return False, url, ""

    def ensure_ready(self) -> bool:
        try:
            info = self.eval_js(
                """({
                    url: location.href || '',
                    title: document.title || '',
                    ready: document.readyState || '',
                    bodyHead: (document.body && document.body.innerText ? document.body.innerText.slice(0, 600) : '')
                })"""
            )
            if (
                isinstance(info, dict)
                and "sportscardspro.com" in info.get("url", "").lower()
                and info.get("ready") == "complete"
                and info.get("title", "").strip()
                and not is_challenge_page(info.get("title", ""), info.get("bodyHead", ""))
            ):
                return True
        except Exception:
            pass

        ok, _, _ = self.navigate_and_wait(SCP_HOME, timeout=120)
        return ok

    def fetch_page(self, url: str) -> tuple[int, str, str]:
        js = f"""
        (async () => {{
            try {{
                const r = await fetch({json.dumps(url)}, {{ credentials: "include" }});
                const html = await r.text();
                return {{ status: r.status, url: r.url, html: html }};
            }} catch (e) {{
                return {{ status: 0, url: "", html: String(e) }};
            }}
        }})()
        """
        try:
            res = self.eval_js(js, await_promise=True)
            if isinstance(res, dict):
                status = int(res.get("status", 0))
                final_url = str(res.get("url", url))
                html = str(res.get("html", ""))
                if status == 200 and not is_blocked(status, html):
                    return 200, final_url, html
        except Exception:
            pass

        ok, final_url, html = self.navigate_and_wait(url, timeout=120)
        if ok and html and not is_blocked(200, html):
            return 200, final_url, html
        return 403, url, html


def parse_price(text: str) -> float:
    m = PRICE_RE.search(text or "")
    if not m:
        return 0.0
    try:
        return float(m.group(1).replace(",", ""))
    except ValueError:
        return 0.0


def load_existing_data() -> dict:
    if not os.path.exists(OUTPUT_JSON):
        return {}
    try:
        with open(OUTPUT_JSON, "r", encoding="utf-8") as f:
            obj = json.load(f)
            return obj.get("data", {}) if isinstance(obj, dict) else {}
    except Exception:
        return {}


def save_output(data: dict) -> None:
    payload = {
        "updated_at": datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M UTC"),
        "total_cards": len(data),
        "data": data,
    }
    with open(OUTPUT_JSON, "w", encoding="utf-8") as f:
        json.dump(payload, f, ensure_ascii=False, separators=(",", ":"))


def load_cursor(total: int) -> int:
    if total <= 0 or not os.path.exists(CURSOR_FILE):
        return 0
    try:
        with open(CURSOR_FILE, "r", encoding="utf-8") as f:
            val = int(f.read().strip())
        return val if 0 <= val < total else 0
    except Exception:
        return 0


def save_cursor(pos: int) -> None:
    with open(CURSOR_FILE, "w", encoding="utf-8") as f:
        f.write(str(pos))


def matches_player(query: str, title: str) -> bool:
    q_norm = _norm_ascii(query)
    t_norm = _norm_ascii(title)
    tokens = [t for t in re.split(r"[\s\-]+", q_norm) if len(t) >= 3]
    if not tokens:
        return True
    core = [
        t for t in tokens
        if t not in SET_STOPWORDS and t not in NAME_PARTICLES and not t.lstrip("#").isdigit()
    ]
    if not core:
        core = [tokens[-1]]
    last = core[-1]
    if not re.search(rf"\b{re.escape(last)}\b", t_norm):
        return False

    if len(core) >= 2:
        first = core[-2]
        if re.search(rf"\b{re.escape(first)}\b", t_norm):
            return True
        if re.search(rf"\b{re.escape(first[0])}\.?\s+{re.escape(last)}\b", t_norm):
            return True
        if first == "cristiano" and last == "ronaldo" and re.search(r"\bcr7\b", t_norm):
            return True
        # Họ dễ trùng (vd: Ronaldo vs Cristiano Ronaldo, Jobe vs Jude Bellingham)
        # bắt buộc khớp tên riêng hoặc chữ cái đầu
        if last in STRICT_FIRST_NAME_LASTS:
            return False
        m = re.search(rf"\b([a-z]{{2,}})\s+{re.escape(last)}\b", t_norm)
        if m:
            prev = m.group(1)
            if prev not in NAME_PARTICLES and prev != first:
                return False
    return True


def parse_detail_sales(
    soup: BeautifulSoup,
    base_url: str,
    limit: int,
    strict_base: bool = False,
    parent_type: str = "base",
    query: str = "",
) -> tuple[list[dict], Counter, list[str]]:
    sales = []
    skipped = Counter()
    raw_types = []
    rows = soup.select(
        "div#completed-auctions-used tbody tr, table.sales tbody tr, tr[id^='ebay-']"
    )
    for r in rows:
        date_el = r.select_one("td.date")
        date_text = date_el.get_text(strip=True) if date_el else ""
        title_el = r.select_one("td.title a, a[href*='ebay.com']")
        if title_el:
            title = title_el.get_text(strip=True)
        else:
            fallback_title_el = r.select_one("td.title")
            title = fallback_title_el.get_text(strip=True) if fallback_title_el else ""
        if len(title) < 4:
            continue

        if query and has_conflicting_season(query, title):
            skipped["wrong_year"] += 1
            continue
        if query and not matches_player(query, title):
            skipped["wrong_player"] += 1
            continue

        raw_type = classify_card_type(title, is_scp_title=False)
        if raw_type in ("graded", "lot"):
            skipped[raw_type] += 1
            continue
        if strict_base and raw_type != "base":
            skipped[raw_type] += 1
            continue

        c_type = raw_type
        if c_type == "base" and parent_type not in ("base", "unknown", "none"):
            c_type = parent_type

        price_el = r.select_one("td.numeric, td.price")
        price_usd = parse_price(
            price_el.get_text(strip=True) if price_el else r.get_text(" ", strip=True)
        )
        if price_usd <= 0:
            continue

        href = urljoin(base_url, title_el.get("href", "")) if title_el else base_url
        raw_types.append(raw_type)
        sales.append(
            {
                "title": title,
                "price_usd": price_usd,
                "sold_date": date_text,
                "url": href,
                "card_type": c_type,
                "is_base": c_type == "base",
            }
        )
        if len(sales) >= limit:
            break
    return sales, skipped, raw_types


def make_fallback_sale(row, base_url: str, full_title: str, c_type: str) -> dict | None:
    title_el = row.select_one("td.title a")
    if not title_el:
        return None
    price_el = row.select_one("td.used_price")
    price_usd = parse_price(price_el.get_text(strip=True) if price_el else "")
    if price_usd <= 0:
        return None
    label = "Giá thị trường (Base Ungraded)" if c_type == "base" else f"Giá thị trường ({c_type})"
    return {
        "title": full_title,
        "price_usd": price_usd,
        "sold_date": label,
        "url": urljoin(base_url, title_el.get("href", "")),
        "card_type": c_type,
        "is_base": c_type == "base",
    }


def fetch_from_sportscardspro(
    cdp: CDPClient, query: str
) -> tuple[list[dict], str, bool]:
    want_base = is_base_query(query)
    search_q = build_search_query(query)
    q_num = extract_query_card_number(search_q)
    variant_tokens = set() if want_base else extract_variant_tokens(search_q)
    has_year = extract_query_years(search_q)[0] is not None

    if want_base:
        print(f"  [MODE] CHỈ BASE | tìm SCP: '{search_q}'", flush=True)
    elif variant_tokens:
        print(f"  [MODE] VARIANT ({', '.join(sorted(variant_tokens))})", flush=True)

    search_url = (
        "https://www.sportscardspro.com/search-products"
        f"?q={quote_plus(search_q)}&type=prices"
    )
    status, final_url, html = cdp.fetch_page(search_url)
    if status != 200 or not html:
        print(f"  [BLOCKED] SportsCardsPro HTTP {status}", flush=True)
        return [], "unknown", True

    soup = BeautifulSoup(html, "html.parser")

    if "/game/" in final_url:
        h1_el = soup.select_one("h1#product_name, h1")
        page_title = h1_el.get_text(" ", strip=True) if h1_el else ""
        page_type = classify_card_type(page_title, is_scp_title=True) if page_title else "base"
        print(f"  [SCP] Trang chi tiết [{page_type.upper()}]: {page_title}", flush=True)
        if want_base and page_type != "base":
            print(f"  [-] Bỏ qua vì trang đích không phải base ({page_type}).", flush=True)
            return [], page_type, False
        detail, skipped, raw_types = parse_detail_sales(
            soup, final_url, MAX_SALES_PER_CARD,
            strict_base=want_base, parent_type=page_type, query=search_q,
        )
        if skipped:
            note = ", ".join(f"{k}:{v}" for k, v in skipped.items())
            print(f"  [-] Đã lọc bỏ giao dịch nhiễu ({note})", flush=True)
        inferred = infer_card_type_from_sales(page_type, detail, raw_types)
        if inferred != page_type:
            print(f"  [~] Tự cập nhật loại thẻ từ tiêu đề eBay: {page_type} -> {inferred}", flush=True)
        return detail, inferred, False

    rows = soup.select("table#games_table tbody tr, table.hoverable-rows tbody tr")
    if not rows:
        return [], "unknown", False

    raw_candidates = []
    for row in rows:
        t_el = row.select_one("td.title a")
        if not t_el:
            continue
        r_title = t_el.get_text(strip=True)
        if not matches_player(search_q, r_title):
            continue
        set_el = row.select_one("td.console a") or row.select_one("td.console")
        set_name = set_el.get_text(" ", strip=True) if set_el else ""
        if not set_compatibility_ok(search_q, set_name):
            continue
        full_title = f"{r_title} ({set_name})" if set_name else r_title
        r_type = classify_card_type(r_title, set_name=set_name, is_scp_title=True)
        raw_candidates.append((row, r_title, set_name, full_title, r_type))

    if not raw_candidates:
        return [], "unknown", False

    if "match attax" in search_q.lower() and has_year:
        same_year = [c for c in raw_candidates if year_match_score(search_q, c[2]) > 0]
        if not same_year:
            print("  [-] Không có dòng Match Attax đúng năm/tên cầu thủ trên SCP.", flush=True)
            return [], "none", False
        candidates = same_year
    else:
        candidates = raw_candidates

    base_candidates = [c for c in candidates if c[4] == "base"]
    v_candidates = []
    if want_base:
        if not base_candidates:
            types_seen = Counter(c[4] for c in candidates)
            note = ", ".join(f"{k}:{v}" for k, v in types_seen.items())
            print(f"  [-] Không có dòng BASE khớp trên SCP (chỉ thấy: {note}).", flush=True)
            return [], "none", False
        base_candidates.sort(
            key=lambda c: (
                1 if (q_num and re.search(rf"#0*{re.escape(q_num)}\b", c[1])) else 0,
                set_match_score(search_q, c[2]),
                card_number_sort_key(c[1]),
            ),
            reverse=True,
        )
        candidates_to_try = base_candidates[:3]
    elif variant_tokens:
        v_candidates = [
            c for c in candidates
            if variant_match_score(variant_tokens, c[3], c[4]) > 0
            and (not has_year or year_match_score(search_q, c[2]) > 0)
        ]
        if "extra" not in search_q.lower():
            non_extra = [c for c in v_candidates if "extra" not in c[2].lower()]
            if non_extra:
                v_candidates = non_extra
        if not v_candidates:
            print(
                f"  [-] Không có dòng khớp biến thể ({', '.join(sorted(variant_tokens))}) đúng năm.",
                flush=True,
            )
            return [], "none", False
        chosen = max(
            v_candidates,
            key=lambda c: (
                1 if (q_num and re.search(rf"#0*{re.escape(q_num)}\b", c[1])) else 0,
                variant_match_score(variant_tokens, c[3], c[4]),
                set_match_score(search_q, c[2]),
                1 if c[4] != "base" else 0,
            ),
        )
        candidates_to_try = [chosen]
    else:
        candidates_sorted = sorted(
            candidates,
            key=lambda c: (
                1 if (q_num and re.search(rf"#0*{re.escape(q_num)}\b", c[1])) else 0,
                set_match_score(search_q, c[2]),
                1 if c[4] == "base" else 0,
                card_number_sort_key(c[1]),
            ),
            reverse=True,
        )
        candidates_to_try = candidates_sorted[:1]

    chosen_type = candidates_to_try[0][4]
    rejected_urls = set()

    for chosen_row, chosen_title, chosen_set, chosen_full, c_type in candidates_to_try:
        chosen_type = c_type
        print(f"  [SCP] Chọn dòng [{c_type.upper()}]: {chosen_full}", flush=True)

        link_el = chosen_row.select_one("td.title a")
        detail_url = urljoin(final_url, link_el.get("href", ""))
        time.sleep(random.uniform(1.0, 2.0))
        d_status, d_url, d_html = cdp.fetch_page(detail_url)
        if d_status != 200 or not d_html:
            if d_status == 403:
                print(f"  [BLOCKED] Detail HTTP {d_status}", flush=True)
                return [], "unknown", True
            continue

        d_soup = BeautifulSoup(d_html, "html.parser")
        h1_el = d_soup.select_one("h1#product_name, h1")
        h1_text = h1_el.get_text(" ", strip=True) if h1_el else ""
        if want_base and h1_text:
            h1_type = classify_card_type(h1_text, is_scp_title=True)
            if h1_type != "base":
                print(f"  [-] Trang chi tiết thực chất là [{h1_type.upper()}]: {h1_text} -> bỏ qua.", flush=True)
                rejected_urls.add(detail_url)
                continue

        strict = want_base or (c_type == "base" and not variant_tokens)
        detail_sales, skipped, raw_types = parse_detail_sales(
            d_soup, d_url, MAX_SALES_PER_CARD,
            strict_base=strict, parent_type=c_type, query=search_q,
        )
        if skipped:
            note = ", ".join(f"{k}:{v}" for k, v in skipped.items())
            print(f"  [-] Đã lọc bỏ giao dịch nhiễu ({note})", flush=True)

        non_base_skipped = sum(v for k, v in skipped.items() if k in NON_BASE_TYPES)
        if (
            detail_sales
            and not (
                strict and non_base_skipped >= 2
                and non_base_skipped > len(detail_sales)
            )
        ):
            inferred = infer_card_type_from_sales(c_type, detail_sales, raw_types)
            if inferred != c_type:
                print(f"  [~] Tự cập nhật loại thẻ từ tiêu đề eBay: {c_type} -> {inferred}", flush=True)
            return detail_sales, inferred, False

        if want_base and non_base_skipped:
            print("  [-] Toàn bộ giao dịch của dòng này là thẻ phụ/nhiễu -> thử dòng base tiếp theo.", flush=True)
            rejected_urls.add(detail_url)
            continue

        if not want_base and strict:
            relaxed, _, rel_raw_types = parse_detail_sales(
                d_soup, d_url, MAX_SALES_PER_CARD,
                strict_base=False, parent_type=c_type, query=search_q,
            )
            if relaxed:
                inferred = infer_card_type_from_sales(c_type, relaxed, rel_raw_types)
                if inferred != c_type:
                    print(f"  [~] Tự cập nhật loại thẻ từ tiêu đề eBay: {c_type} -> {inferred}", flush=True)
                return relaxed, inferred, False

    fallback = []
    if want_base:
        pool = [
            c for c in base_candidates
            if urljoin(final_url, c[0].select_one("td.title a").get("href", "")) not in rejected_urls
        ]
    else:
        pool = [c for c in candidates if c[4] not in ("graded", "lot")]
        if variant_tokens:
            pool = [c for c in v_candidates if c[4] not in ("graded", "lot")]

    if "extra" not in search_q.lower():
        non_extra = [c for c in pool if "extra" not in c[2].lower()]
        if non_extra:
            pool = non_extra
    if has_year:
        year_matched = [c for c in pool if year_match_score(search_q, c[2]) > 0]
        if year_matched:
            pool = year_matched
    pool.sort(
        key=lambda c: (
            1 if (q_num and re.search(rf"#0*{re.escape(q_num)}\b", c[1])) else 0,
            set_match_score(search_q, c[2]),
            card_number_sort_key(c[1]),
        ),
        reverse=True,
    )

    for row, _, _, full_title, r_type in pool:
        item = make_fallback_sale(row, final_url, full_title, r_type)
        if item:
            fallback.append(item)
        if len(fallback) >= MAX_SALES_PER_CARD:
            break

    return fallback, chosen_type, False


def main() -> None:
    test_card = os.getenv("TEST_CARD", "").strip().lower()
    data = load_existing_data()

    if test_card:
        cards = [test_card]
        next_cursor = None
        print(f"[*] Chế độ TEST_CARD: {test_card}", flush=True)
    else:
        if not os.path.exists(CARDS_FILE):
            print(f"[!] Không tìm thấy {CARDS_FILE}", flush=True)
            return
        with open(CARDS_FILE, "r", encoding="utf-8") as f:
            all_cards = [line.strip().lower() for line in f if line.strip()]
        if not all_cards:
            print("[!] cards.txt rỗng.", flush=True)
            return

        start = load_cursor(len(all_cards))
        end = min(start + BATCH_SIZE, len(all_cards))
        cards = all_cards[start:end]
        next_cursor = 0 if end >= len(all_cards) else end
        print(
            f"[*] Đang chạy lô thẻ {start} -> {end - 1} / {len(all_cards)}",
            flush=True,
        )

    ws_url = ensure_browser_ws_url()
    cdp = CDPClient(ws_url)
    blocked_streak = 0
    updated_count = 0
    interrupted = False

    try:
        print("[*] Đang kiểm tra kết nối SportsCardsPro trên Chrome...", flush=True)
        if not cdp.ensure_ready():
            print("[!] Hết thời gian chờ vượt Cloudflare. Hãy mở trang trong Chrome rồi chạy lại.", flush=True)
            return
        print("[+] SportsCardsPro đã sẵn sàng!", flush=True)

        for card in cards:
            print(f"[*] Đang cào dữ liệu cho thẻ: {card}", flush=True)
            try:
                sales, card_type, blocked = fetch_from_sportscardspro(cdp, card)
                if blocked:
                    blocked_streak += 1
                    if blocked_streak >= 2:
                        print("[!] Bị chặn 2 lần liên tiếp -> dừng sớm.", flush=True)
                        break
                    continue

                blocked_streak = 0
                if sales:
                    base_count = sum(1 for s in sales if s.get("is_base"))
                    data[card] = {
                        "card_type": card_type,
                        "is_base": card_type == "base",
                        "base_count": base_count,
                        "last_sold": sales,
                    }
                    updated_count += 1
                    print(
                        f"  [+] Lưu {len(sales)} giao dịch (base: {base_count}) | loại: {card_type} | giá đầu: ${sales[0]['price_usd']}",
                        flush=True,
                    )
                    if test_card:
                        for s in sales:
                            print(
                                f"      [{s['card_type'].upper()}] ${s['price_usd']} | {s['sold_date']} | {s['title']}",
                                flush=True,
                            )
                else:
                    print("  [-] Chưa có giao dịch khớp.", flush=True)
            except Exception as e:
                print(f"  [ERR] {e}", flush=True)

            time.sleep(random.uniform(2.0, 4.0))
    except KeyboardInterrupt:
        interrupted = True
        print("\n[!] Đã dừng bằng Ctrl+C -> lưu tạm các thẻ đã cào trong phiên này.", flush=True)
    finally:
        cdp.close()

    save_output(data)
    if next_cursor is not None and blocked_streak < 2 and not interrupted:
        save_cursor(next_cursor)
        print(f"[*] Đã lưu cursor mới: {next_cursor}", flush=True)
    print(
        f"[*] Hoàn tất: cập nhật {updated_count} thẻ (tổng kho: {len(data)} thẻ).",
        flush=True,
    )


if __name__ == "__main__":
    main()