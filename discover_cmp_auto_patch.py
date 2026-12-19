import os
import re
import time
from urllib.parse import urljoin, urlparse

import requests
from bs4 import BeautifulSoup

CATEGORY_URL = "https://www.sportscardspro.com/category/soccer-cards"
OUT_FILE = "sets_cmp_auto_patch.txt"
SELECT_FALLBACK_FILE = "sets_select_fallback_main.txt"

YEAR_RE = re.compile(r"\b(20\d{2})\b")
BRAND_RE = re.compile(r"\b(?:chrome|merlin|prizm|panini\s+select)\b", re.IGNORECASE)
SELECT_RE = re.compile(r"\bpanini\s+select\b", re.IGNORECASE)

AUTO_PATCH_RE = re.compile(
    r"\b(?:"
    r"autos?|autographs?|autographed|signed|signatures?(?!\s+style)|"
    r"penmanship|international\s+ink|global\s+graphs?|"
    r"signings?|ink|strokes|endorsements|scribbles|"
    r"memorabilia|swatch(?:es)?|relics?|patch(?:es)?|jerseys?|materials?|"
    r"kits?|threads?|garments?|fabrics?"
    r")\b",
    re.IGNORECASE,
)

SELECT_HIT_EXTRA_RE = re.compile(
    r"\b(?:select\s+pairings?|pitchside|double\s+team|sparks)\b",
    re.IGNORECASE,
)

SKIP_RE = re.compile(
    r"\b(?:signature\s+style|sticker|stickers|album|sealed|pack|packs|box|boxes)\b",
    re.IGNORECASE,
)

SELECT_INSERT_SLUG_RE = re.compile(
    r"-(?:equalizers|unstoppable|artistic-impressions|stained-glass|"
    r"visionary|team-badges|select-future|future|snapshots|"
    r"select-stars|stars|select-few|national-pride|dynamic-duos|"
    r"ultimate-team|in-the-clutch|unlimited-potential|kaboom|"
    r"top-of-the-class|field-level|mezzanine|terrace)$",
    re.IGNORECASE,
)

SELECT_BASE_SEEDS = [
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-select-fifa",
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-select-world-cup",
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-select-premier-league",
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-select-la-liga",
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-select-serie-a",
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-select-ligue-1",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-select-road-to-fifa",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-select-fifa",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-select-premier-league",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-select-la-liga",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-select-serie-a",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-select-ligue-1",
    "https://www.sportscardspro.com/console/soccer-cards-2024-panini-select-fifa",
    "https://www.sportscardspro.com/console/soccer-cards-2024-panini-select-premier-league",
    "https://www.sportscardspro.com/console/soccer-cards-2024-panini-select-la-liga",
    "https://www.sportscardspro.com/console/soccer-cards-2024-panini-select-serie-a",
    "https://www.sportscardspro.com/console/soccer-cards-2023-panini-select-fifa",
    "https://www.sportscardspro.com/console/soccer-cards-2023-panini-select-premier-league",
    "https://www.sportscardspro.com/console/soccer-cards-2023-panini-select-la-liga",
    "https://www.sportscardspro.com/console/soccer-cards-2023-panini-select-serie-a",
    "https://www.sportscardspro.com/console/soccer-cards-2022-panini-select-fifa",
    "https://www.sportscardspro.com/console/soccer-cards-2022-panini-select-premier-league",
    "https://www.sportscardspro.com/console/soccer-cards-2022-panini-select-la-liga",
    "https://www.sportscardspro.com/console/soccer-cards-2022-panini-select-serie-a",
    "https://www.sportscardspro.com/console/soccer-cards-2021-panini-select-road-to-fifa-world-cup",
    "https://www.sportscardspro.com/console/soccer-cards-2020-panini-select-uefa-euro",
    "https://www.sportscardspro.com/console/soccer-cards-2019-panini-select",
    "https://www.sportscardspro.com/console/soccer-cards-2017-panini-select",
    "https://www.sportscardspro.com/console/soccer-cards-2016-panini-select",
    "https://www.sportscardspro.com/console/soccer-cards-2015-panini-select",
]

CONFIRMED_HIT_SEEDS = [
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-prizm-fifa-global-graphs",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-select-road-to-fifa-autographed-memorabilia",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-select-road-to-fifa-select-signature",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-select-serie-a-select-few-signatures",
    "https://www.sportscardspro.com/console/soccer-cards-2024-panini-select-premier-league-autographed-memorabilia",
    "https://www.sportscardspro.com/console/soccer-cards-2022-panini-select-fifa-memorabilia",
    "https://www.sportscardspro.com/console/soccer-cards-2016-panini-select-double-team-memorabilia",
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


def keep_console(url: str, name: str = "") -> bool:
    if not is_valid_soccer_console(url):
        return False
    slug = url.rsplit("/", 1)[-1].replace("-", " ")
    text = f"{slug} {name}".strip()
    if not BRAND_RE.search(text) or SKIP_RE.search(text):
        return False
    if AUTO_PATCH_RE.search(text):
        return True
    if SELECT_RE.search(text) and SELECT_HIT_EXTRA_RE.search(text):
        return True
    return False


def is_select_base_console(url: str) -> bool:
    if not is_valid_soccer_console(url):
        return False
    slug_raw = url.rsplit("/", 1)[-1].lower()
    slug_text = slug_raw.replace("-", " ")
    if not SELECT_RE.search(slug_text) or SKIP_RE.search(slug_text):
        return False
    if keep_console(url, ""):
        return False
    if SELECT_INSERT_SLUG_RE.search(slug_raw):
        return False
    return True


def sort_key(item: tuple[str, str]) -> tuple[int, int, str]:
    url, name = item
    text = f"{url.rsplit('/', 1)[-1].replace('-', ' ')} {name}".lower()
    years = [int(y) for y in YEAR_RE.findall(text)]
    year = max(years) if years else 0
    if "panini select" in text:
        brand_rank = 0
    elif "chrome" in text:
        brand_rank = 1
    elif "merlin" in text:
        brand_rank = 2
    else:
        brand_rank = 3
    return (-year, brand_rank, url.lower())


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
            r = session.get(url, headers=HEADERS, timeout=25, allow_redirects=True)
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


def save_results(found: dict[str, str], fallback_select: list[str]) -> list[tuple[str, str]]:
    ordered = sorted(found.items(), key=sort_key)
    with open(OUT_FILE, "w", encoding="utf-8", newline="\n") as f:
        f.write("# Topps Chrome, Topps Merlin, Panini Prizm, Panini Select - Auto & Patch/Relic\n")
        for url, _ in ordered:
            f.write(f"{url}\n")
    with open(SELECT_FALLBACK_FILE, "w", encoding="utf-8", newline="\n") as f:
        f.write("# Panini Select main consoles without separate auto/patch sub-consoles (scan HIT_ONLY)\n")
        for url in fallback_select:
            f.write(f"{url}\n")
    return ordered


def main() -> None:
    found = load_existing(OUT_FILE)
    for u in CONFIRMED_HIT_SEEDS:
        nu = norm_url(u)
        if keep_console(nu, ""):
            found.setdefault(nu, "(seed)")

    session = requests.Session()
    select_bases: set[str] = {norm_url(u) for u in SELECT_BASE_SEEDS}
    all_select_seen: set[str] = set()

    print("[*] Buoc 1: Quet danh muc tong SportsCardsPro...", flush=True)
    st, final_u, html = fetch_html(session, CATEGORY_URL)
    links = extract_consoles(html, final_u) if st == 200 else []
    print(f"    status={st} | tong console bong da tren trang danh muc: {len(links)}", flush=True)

    added_cat = 0
    for cu, cname in links:
        slug_text = f"{cu.rsplit('/', 1)[-1].replace('-', ' ')} {cname}"
        if SELECT_RE.search(slug_text):
            all_select_seen.add(cu)
            if is_select_base_console(cu):
                select_bases.add(cu)
        if keep_console(cu, cname) and cu not in found:
            found[cu] = cname
            added_cat += 1
    print(
        f"    -> Them {added_cat} console auto/patch moi tu danh muc "
        f"(thay {len(all_select_seen)} console Panini Select).",
        flush=True,
    )

    print(f"[*] Buoc 2: Kiem tra {len(select_bases)} bo goc Panini Select cac mua (2015-2026)...", flush=True)
    valid_select_bases: list[str] = []
    for idx, bu in enumerate(sorted(select_bases, key=lambda x: sort_key((x, ""))), 1):
        time.sleep(0.55)
        bst, bfinal, bhtml = fetch_html(session, bu)
        if bst != 200 or not bhtml:
            continue
        real_bu = norm_url(bfinal)
        if not is_valid_soccer_console(real_bu) or real_bu != bu:
            continue
        soup_Check = BeautifulSoup(bhtml, "html.parser")
        h1 = (soup_Check.select_one("h1").get_text(" ", strip=True) if soup_Check.select_one("h1") else "").lower()
        if "select" not in h1 or "page not found" in h1 or "404" in h1:
            continue
        valid_select_bases.append(bu)
        sub_added = 0
        for cu, cname in extract_consoles(bhtml, bfinal):
            if SELECT_RE.search(cu.replace("-", " ")):
                all_select_seen.add(cu)
            if keep_console(cu, cname) and cu not in found:
                found[cu] = cname
                sub_added += 1
        if sub_added > 0:
            print(f"    + {bu} -> phat hien them {sub_added} console con", flush=True)

    fallback_select: list[str] = []
    for bu in valid_select_bases:
        sub_hits = [u for u in found if u.startswith(bu + "-")]
        if not sub_hits:
            fallback_select.append(bu)
            print(f"    [~] {bu}: chua tach console con -> se quet HIT_ONLY tren bo goc", flush=True)

    ordered = save_results(found, fallback_select)
    select_hits = [u for u, _ in ordered if "panini-select" in u.lower()]
    cmp_hits = len(ordered) - len(select_hits)
    print(
        f"\n[+] XONG DISCOVER! Tong {len(ordered)} console auto/patch "
        f"(Panini Select: {len(select_hits)} | Chrome/Merlin/Prizm: {cmp_hits} | "
        f"Select bo goc HIT_ONLY: {len(fallback_select)})",
        flush=True,
    )
    for u in select_hits:
        print(f"  [SELECT] {u}", flush=True)


if __name__ == "__main__":
    main()