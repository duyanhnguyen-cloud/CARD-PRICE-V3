import os
import re
import time
from collections import Counter
from urllib.parse import unquote, urljoin, urlparse

import requests
# --- ANTI_403_HELPER_START ---
_PW_CTX = {"pw": None, "browser": None, "page": None}

def _make_session():
    try:
        from curl_cffi import requests as cffi_req
        return cffi_req.Session(impersonate="chrome")
    except Exception:
        pass
    try:
        import cloudscraper
        return cloudscraper.create_scraper()
    except Exception:
        pass
    import requests as std_req
    return std_req.Session()

def _playwright_fetch(url: str) -> tuple[int, str, str]:
    try:
        from playwright.sync_api import sync_playwright
        if _PW_CTX["page"] is None:
            pw = sync_playwright().start()
            browser = pw.chromium.launch(
                headless=True,
                args=["--disable-blink-features=AutomationControlled", "--no-sandbox"],
            )
            ctx = browser.new_context(
                user_agent="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
                locale="en-US",
            )
            _PW_CTX["pw"] = pw
            _PW_CTX["browser"] = browser
            _PW_CTX["page"] = ctx.new_page()
        page = _PW_CTX["page"]
        resp = page.goto(url, wait_until="domcontentloaded", timeout=30000)
        status = resp.status if resp else 200
        html = page.content() or ""
        if status == 403 or "just a moment" in html.lower() or "cf-turnstile" in html.lower():
            page.wait_for_timeout(5000)
            html = page.content() or ""
            status = 200 if ("sportscardspro" in html.lower() and "just a moment" not in html.lower()) else status
        return status, page.url, html
    except Exception as e:
        print(f"  [PW-FALLBACK-ERR] {e}", flush=True)
        return 403, url, ""
# --- ANTI_403_HELPER_END ---

from bs4 import BeautifulSoup

CATEGORY_URL = "https://www.sportscardspro.com/category/soccer-cards"
OUT_FILE = "sets_cmp_auto_patch.txt"
FALLBACK_MAIN_FILE = "sets_select_fallback_main.txt"

YEAR_RE = re.compile(r"\b(20\d{2})\b")
SELECT_RE = re.compile(r"\bpanini\s+select\b", re.IGNORECASE)

PANINI_BRAND_RE = re.compile(
    r"\b(?:"
    r"panini|prizm|select|donruss|optic|mosaic|obsidian|chronicles|"
    r"immaculate|impeccable|national\s+treasures|flawless|noir|eminence|"
    r"score|crown\s+royale|origins|contenders|spectra|revolution|"
    r"encore|nobility|treble|aficionado|gold\s+standard"
    r")\b",
    re.IGNORECASE,
)

TOPPS_BRAND_RE = re.compile(
    r"\b(?:"
    r"topps|bowman|chrome|merlin|finest|museum|inception|dynasty|"
    r"reverence|pristine|deco|simplicidad|tier\s+one|sterling|"
    r"stadium\s+club|triple\s+threads|tribute|definitive|transcendent|"
    r"luminaries|gilded"
    r")\b",
    re.IGNORECASE,
)

FALLBACK_HIT_BRANDS_RE = re.compile(
    r"\b(?:"
    r"panini\s+select|obsidian|immaculate|impeccable|national\s+treasures|"
    r"flawless|noir|eminence|museum|inception|dynasty|reverence|"
    r"tier\s+one|sterling|pristine|deco|simplicidad|crown\s+royale|"
    r"origins|spectra|gold\s+standard|encore|treble|nobility"
    r")\b",
    re.IGNORECASE,
)

AUTO_PATCH_RE = re.compile(
    r"\b(?:"
    r"autos?|autographs?|autographed|signed|signatures?(?!\s+style)|signings?|"
    r"penmanship|ink|scripts?|masterstrokes?|endorsements?|scribbles?|"
    r"autographics?|monikers?|chirography|"
    r"marks\s+of\s+(?:excellence|greatness|distinction|honor|fame)|"
    r"modern\s+marks|timeless\s+marks|lightning\s+strike|canvas\s+creations?|"
    r"select\s+pairings?|pitchside|"
    r"(?:global|international|club|flashback|star|rookie|dual|triple|hoodie)\s+graphs?|"
    r"memorabilia|swatch(?:es)?|relics?|patch(?:es)?|jerseys?|materials?|"
    r"kit\s+kings?|galaxy\s+gear|cutting\s+edge|"
    r"(?:laundry|treasured)\s+tags?|brand\s+logos?|silhouettes?|"
    r"rpa(?!\s*[-]?\s*\d)"
    r")\b",
    re.IGNORECASE,
)

SELECT_HIT_EXTRA_RE = re.compile(
    r"\b(?:select\s+pairings?|pitchside|double\s+team|sparks)\b",
    re.IGNORECASE,
)

SKIP_RE = re.compile(
    r"\b(?:"
    r"signature\s+style|adrenalyn|sticker|stickers|album|albums|"
    r"sealed|booster|blaster|mega\s+box|hobby\s+box|starter\s+pack|"
    r"collector\s+tin"
    r")\b",
    re.IGNORECASE,
)

ROOT_TOURNAMENT_SUFFIX_RE = re.compile(
    r"-(?:fifa|world-cup|club-world-cup|premier-league|la-liga|serie-a|"
    r"ligue-1|bundesliga|mls|nwsl|uefa|euro|copa-america|champions-league|"
    r"club-competitions|road-to-fifa|road-to-world-cup|road-to-fifa-world-cup|"
    r"road-to-euro|women%27s-champions-league|womens-champions-league)$",
    re.IGNORECASE,
)

CONFIRMED_HIT_SEEDS = [
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-prizm-fifa-global-graphs",
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-donruss-nwsl-beautiful-game-autograph-holo",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-donruss-road-to-fifa-beautiful-game-dual-autograph",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-obsidian-dual-jersey-ink",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-obsidian-volcanic-material-signature",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-national-treasures-road-to-fifa-brand-logo-autograph",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-select-road-to-fifa-autographed-memorabilia",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-select-road-to-fifa-select-signature",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-select-serie-a-select-few-signatures",
    "https://www.sportscardspro.com/console/soccer-cards-2024-panini-immaculate-memorabilia-autograph",
    "https://www.sportscardspro.com/console/soccer-cards-2024-panini-impeccable-premier-league-indelible-ink",
    "https://www.sportscardspro.com/console/soccer-cards-2024-panini-impeccable-premier-league-elegance-jersey-autograph",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-museum-collection-uefa-home-away-dual-relic-autograph",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-museum-collection-uefa-momentous-material-jumbo-relic-autograph",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-inception-uefa-dual-autograph",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-inception-uefa-marks-of-excellence",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-pristine-premier-league-pieces-autograph-relic",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-pristine-premier-league-rookie-jumbo-relic-autograph",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-deco-uefa-dual-autograph",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-uefa-premium-class-autographed-relic",
    "https://www.sportscardspro.com/console/soccer-cards-2024-topps-dynasty-uefa-autograph-patch",
    "https://www.sportscardspro.com/console/soccer-cards-2024-topps-dynasty-uefa-autograph-dual-relic",
    "https://www.sportscardspro.com/console/soccer-cards-2024-topps-reverence-uefa-autograph",
]

HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    ),
    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    "Accept-Language": "en-US,en;q=0.9",
}


def norm_url(href: str, base_url: str = "https://www.sportscardspro.com") -> str:
    u = urljoin(base_url, (href or "").strip())
    return u.split("?")[0].split("#")[0].rstrip("/")


def is_valid_soccer_console(url: str) -> bool:
    parsed = urlparse(url)
    return (
        parsed.scheme in ("http", "https")
        and "sportscardspro.com" in parsed.netloc.lower()
        and parsed.path.lower().startswith("/console/soccer-cards-")
    )


def decoded_slug_text(url: str, name: str = "") -> str:
    slug = unquote(url.rsplit("/", 1)[-1]).replace("-", " ")
    return f"{slug} {name}".strip()


def is_target_brand(text: str) -> bool:
    return bool(PANINI_BRAND_RE.search(text) or TOPPS_BRAND_RE.search(text))


def keep_console(url: str, name: str = "") -> bool:
    if not is_valid_soccer_console(url):
        return False
    text = decoded_slug_text(url, name)
    if not is_target_brand(text) or SKIP_RE.search(text):
        return False
    if AUTO_PATCH_RE.search(text):
        return True
    if SELECT_RE.search(text) and SELECT_HIT_EXTRA_RE.search(text):
        return True
    return False


def detect_line_label(url: str) -> str:
    t = decoded_slug_text(url).lower()
    checks = [
        ("Panini Select", "select"),
        ("Panini Prizm", "prizm"),
        ("Panini Donruss/Optic", "donruss"),
        ("Panini Donruss/Optic", "optic"),
        ("Panini Mosaic", "mosaic"),
        ("Panini Obsidian", "obsidian"),
        ("Panini Immaculate", "immaculate"),
        ("Panini Impeccable", "impeccable"),
        ("Panini National Treasures", "national treasures"),
        ("Panini Flawless/Noir/Eminence", "flawless"),
        ("Panini Flawless/Noir/Eminence", "noir"),
        ("Panini Flawless/Noir/Eminence", "eminence"),
        ("Panini Chronicles/Crown/Origins", "chronicles"),
        ("Panini Chronicles/Crown/Origins", "crown royale"),
        ("Panini Chronicles/Crown/Origins", "origins"),
        ("Panini Chronicles/Crown/Origins", "contenders"),
        ("Panini Chronicles/Crown/Origins", "spectra"),
        ("Panini Score/Khac", "score"),
        ("Panini Score/Khac", "panini"),
        ("Topps Museum", "museum"),
        ("Topps Finest", "finest"),
        ("Topps Inception", "inception"),
        ("Topps Merlin", "merlin"),
        ("Topps Pristine", "pristine"),
        ("Topps Dynasty/Reverence/Tier One", "dynasty"),
        ("Topps Dynasty/Reverence/Tier One", "reverence"),
        ("Topps Dynasty/Reverence/Tier One", "tier one"),
        ("Topps Dynasty/Reverence/Tier One", "sterling"),
        ("Topps Deco/Simplicidad", "deco"),
        ("Topps Deco/Simplicidad", "simplicidad"),
        ("Bowman", "bowman"),
        ("Topps Chrome", "chrome"),
        ("Topps Flagship/Khac", "topps"),
    ]
    for label, kw in checks:
        if kw in t:
            return label
    return "Khac"


def sort_key(item: tuple[str, str]) -> tuple[int, str]:
    url, name = item
    text = decoded_slug_text(url, name).lower()
    years = [int(y) for y in YEAR_RE.findall(text)]
    year = max(years) if years else 0
    return (-year, url.lower())


def load_existing(path: str) -> dict[str, str]:
    out: dict[str, str] = {}
    if not os.path.exists(path):
        return out
    with open(path, "r", encoding="utf-8-sig") as f:
        for line in f:
            s = line.strip()
            if s.startswith("http"):
                u = norm_url(s)
                if keep_console(u, ""):
                    out[u] = "(existing)"
    return out


def fetch_html(session: requests.Session, url: str) -> tuple[int, str, str]:
    for attempt in range(1, 5):
        try:
            r = session.get(url, headers=HEADERS, timeout=30, allow_redirects=True)
            if r.status_code in (429, 503) and attempt < 4:
                ra = (r.headers.get("Retry-After") or "").strip()
                wait = int(ra) if ra.isdigit() else 12 * attempt
                wait = max(5, min(wait, 75))
                print(f"  [{r.status_code}] Cho {wait}s thu lai ({attempt}/4): {url}", flush=True)
                time.sleep(wait)
                continue
            return r.status_code, r.url, r.text or ""
        except Exception as exc:
            if attempt < 4:
                time.sleep(4 * attempt)
                continue
            print(f"  [ERR] {url}: {exc}", flush=True)
            return 0, url, ""
    return 0, url, ""


def extract_consoles(html: str, base_url: str) -> list[tuple[str, str]]:
    soup = BeautifulSoup(html or "", "html.parser")
    seen: dict[str, str] = {}
    for a in soup.find_all("a", href=True):
        u = norm_url(a["href"], base_url)
        if not is_valid_soccer_console(u):
            continue
        label = a.get_text(" ", strip=True)
        if u not in seen or (not seen[u] and label):
            seen[u] = label
    return list(seen.items())


def save_results(found: dict[str, str], fallback_main: list[str]) -> list[tuple[str, str]]:
    ordered = sorted(found.items(), key=sort_key)
    with open(OUT_FILE, "w", encoding="utf-8", newline="\n") as f:
        f.write("# All Panini & Topps/Bowman Soccer - Auto & Patch/Relic Consoles\n")
        for url, _ in ordered:
            f.write(f"{url}\n")
    with open(FALLBACK_MAIN_FILE, "w", encoding="utf-8", newline="\n") as f:
        f.write("# High-end / Select main consoles without split auto/patch sub-consoles (scan HIT_ONLY)\n")
        for url in fallback_main:
            f.write(f"{url}\n")
    return ordered


def main() -> None:
    found = load_existing(OUT_FILE)
    for u in CONFIRMED_HIT_SEEDS:
        nu = norm_url(u)
        if keep_console(nu, ""):
            found.setdefault(nu, "(seed)")

    session = _make_session()
    print("[*] Quet danh muc tong SportsCardsPro cho toan bo Panini & Topps/Bowman...", flush=True)
    st, final_u, html = fetch_html(session, CATEGORY_URL)
    links = extract_consoles(html, final_u) if st == 200 else []
    print(f"    status={st} | tong console bong da tren trang danh muc: {len(links)}", flush=True)

    all_cat_urls: set[str] = set()
    added_cat = 0
    for cu, cname in links:
        all_cat_urls.add(cu)
        if keep_console(cu, cname) and cu not in found:
            found[cu] = cname
            added_cat += 1

    # Tim cac bo goc hit-heavy (Select / Museum / Obsidian / Immaculate / Impeccable / Dynasty...)
    # chua duoc SportsCardsPro tach console con rieng de quet du phong o che do HIT_ONLY
    fallback_candidates: list[str] = []
    for cu in sorted(all_cat_urls, key=lambda x: sort_key((x, ""))):
        txt = decoded_slug_text(cu)
        if not FALLBACK_HIT_BRANDS_RE.search(txt) or SKIP_RE.search(txt):
            continue
        if keep_console(cu, ""):
            continue
        # Bo qua neu da co console con auto/patch
        if any(u.startswith(cu + "-") for u in found):
            continue
        # Bo qua neu cu la mot insert/parallel con cua mot bo goc khac (tru khi ket thuc bang ten giai dau)
        has_parent = any(cu != p and cu.startswith(p + "-") for p in all_cat_urls)
        if has_parent and not ROOT_TOURNAMENT_SUFFIX_RE.search(cu):
            continue
        fallback_candidates.append(cu)

    ordered = save_results(found, fallback_candidates)
    by_line = Counter(detect_line_label(u) for u, _ in ordered)

    print(
        f"\n[+] XONG DISCOVER! Tong {len(ordered)} console Auto/Patch "
        f"(+{added_cat} moi) | Bo goc du phong HIT_ONLY: {len(fallback_candidates)}",
        flush=True,
    )
    print("    Thong ke theo dong the:", flush=True)
    for line_name, cnt in sorted(by_line.items(), key=lambda x: (-x[1], x[0])):
        print(f"      * {line_name}: {cnt} console", flush=True)


if __name__ == "__main__":
    main()