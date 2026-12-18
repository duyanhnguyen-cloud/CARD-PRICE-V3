import os
import re
import time
from urllib.parse import urljoin, urlparse

import requests
from bs4 import BeautifulSoup

OUT_FILE = "sets_cmp_auto_patch.txt"
CATEGORY_URL = "https://www.sportscardspro.com/category/soccer-cards"

SEED_URLS = [
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-chrome-uefa-autograph",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-merlin-uefa-autograph",
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-prizm-fifa-penmanship",
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-prizm-fifa-signature-moments",
]

SEARCH_QUERIES = [
    "2026 topps chrome soccer autograph",
    "2026 topps chrome relic",
    "2025 topps chrome uefa autograph",
    "2025 topps chrome uefa relic",
    "2026 topps merlin autograph",
    "2025 topps merlin uefa autograph",
    "2025 topps merlin uefa relic",
    "2026 panini prizm world cup autograph",
    "2026 panini prizm fifa penmanship",
    "2025 panini prizm premier league autograph",
]

HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    ),
    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    "Accept-Language": "en-US,en;q=0.9",
}

BRAND_RE = re.compile(r"\b(chrome|merlin|prizm)\b", re.I)
AUTO_PATCH_RE = re.compile(
    r"\b(auto|autos|autograph|autographs|autographed|signed|signature|signatures|"
    r"penmanship|ink|relic|relics|patch|patches|jersey|jerseys|memorabilia|"
    r"material|materials|swatch|swatches|worn|marks|scribes|script|scripts|strokes|global\s+graphs?)\b",
    re.I,
)
SKIP_RE = re.compile(
    r"\b(stickers?|album|blaster|mega\s+box|hobby\s+box|value\s+box|fat\s+pack|sealed|booster)\b",
    re.I,
)
YEAR_RE = re.compile(r"\b(20\d{2})\b")


def norm_url(href: str, base_url: str = "https://www.sportscardspro.com") -> str:
    return urljoin(base_url, href.strip()).split("?")[0].split("#")[0].rstrip("/")


def is_cf_blocked(status: int, html: str) -> bool:
    if status in (403, 429, 503):
        return True
    low = (html or "").lower()
    return (
        "cf-turnstile" in low
        or "challenges.cloudflare.com" in low
        or "<title>just a moment" in low
    )


def page_title(html: str) -> str:
    soup = BeautifulSoup(html or "", "html.parser")
    return soup.title.get_text(" ", strip=True)[:80] if soup.title else "(no title)"


def extract_consoles(html: str, base_url: str) -> list[tuple[str, str]]:
    soup = BeautifulSoup(html or "", "html.parser")
    seen: dict[str, str] = {}
    for a in soup.find_all("a", href=True):
        u = norm_url(a["href"], base_url)
        if not urlparse(u).path.lower().startswith("/console/soccer-cards-"):
            continue
        label = a.get_text(" ", strip=True)
        if u not in seen or (not seen[u] and label):
            seen[u] = label
    return list(seen.items())


def keep_console(url: str, name: str) -> bool:
    slug = url.rsplit("/", 1)[-1].replace("-", " ")
    text = f"{slug} {name}".strip()
    return bool(BRAND_RE.search(text) and AUTO_PATCH_RE.search(text) and not SKIP_RE.search(text))


def sort_key(item: tuple[str, str]) -> tuple[int, int, str]:
    url, name = item
    text = f"{url.rsplit('/', 1)[-1].replace('-', ' ')} {name}".lower()
    years = [int(y) for y in YEAR_RE.findall(text)]
    year = max(years) if years else 0
    brand_rank = 0 if "chrome" in text else 1 if "merlin" in text else 2
    return (-year, brand_rank, url.lower())


def load_existing(path: str) -> dict[str, str]:
    out: dict[str, str] = {}
    if not os.path.exists(path):
        return out
    with open(path, "r", encoding="utf-8-sig") as f:
        for line in f:
            s = line.strip()
            if s.startswith("http") and urlparse(s).path.lower().startswith("/console/soccer-cards-"):
                out[norm_url(s)] = "(existing)"
    return out


def save_results(found: dict[str, str]) -> list[tuple[str, str]]:
    ordered = sorted(found.items(), key=sort_key)
    with open(OUT_FILE, "w", encoding="utf-8", newline="\n") as f:
        f.write("# Topps Chrome, Topps Merlin, Panini Prizm - Auto & Patch/Relic\n")
        for url, _ in ordered:
            f.write(f"{url}\n")
    return ordered


def fetch_requests(session: requests.Session, url: str) -> tuple[int, str, str]:
    try:
        r = session.get(url, headers=HEADERS, timeout=20, allow_redirects=True)
        return r.status_code, r.url, r.text
    except Exception as exc:
        print(f"  [REQ ERR] {url}: {exc}", flush=True)
        return 0, url, ""


def main() -> None:
    found: dict[str, str] = load_existing(OUT_FILE)
    for u in SEED_URLS:
        found.setdefault(norm_url(u), "(seed)")

    targets = [CATEGORY_URL] + SEED_URLS
    session = requests.Session()
    need_cdp: list[str] = []
    all_cmp_seen: set[str] = set()

    print("=== BUOC 1: Quet nhanh bang requests (khong qua /search-products) ===", flush=True)
    for url in targets:
        status, final_url, html = fetch_requests(session, url)
        blocked = is_cf_blocked(status, html)
        links = [] if blocked else extract_consoles(html, final_url)
        print(
            f"[REQ] {status} | {page_title(html)} | consoles={len(links)} "
            f"| blocked={blocked} | {url}",
            flush=True,
        )
        if blocked or not links:
            need_cdp.append(url)
            continue

        added = 0
        for cu, cname in links:
            slug_text = f"{cu.rsplit('/', 1)[-1].replace('-', ' ')} {cname}"
            if BRAND_RE.search(slug_text):
                all_cmp_seen.add(cu)
            if keep_console(cu, cname) and cu not in found:
                found[cu] = cname
                added += 1
        print(f"  -> Them {added} console auto/patch moi (tong cmp da thay: {len(all_cmp_seen)})", flush=True)
        time.sleep(1.0)

    save_results(found)

    use_search = os.getenv("USE_SEARCH", "0") == "1"
    if need_cdp or use_search:
        print("\n=== BUOC 2: Du phong bang Chrome/CDP ===", flush=True)
        import bot
        import auto_checklist as ac

        cdp = None
        try:
            cdp = bot.CDPClient(bot.ensure_browser_ws_url())
            if not cdp.ensure_ready():
                print("[!] Chrome/CDP khong vuot duoc trang chu SportsCardsPro.", flush=True)
            else:
                for url in need_cdp:
                    print(f"[CDP] Dang mo: {url}", flush=True)
                    status, final_url, html = cdp.fetch_page(url)
                    links = extract_consoles(html, final_url)
                    print(
                        f"[CDP] {status} | {page_title(html)} | consoles={len(links)} | {url}",
                        flush=True,
                    )
                    added = 0
                    for cu, cname in links:
                        slug_text = f"{cu.rsplit('/', 1)[-1].replace('-', ' ')} {cname}"
                        if BRAND_RE.search(slug_text):
                            all_cmp_seen.add(cu)
                        if keep_console(cu, cname) and cu not in found:
                            found[cu] = cname
                            added += 1
                    print(f"  -> Them {added} console auto/patch moi", flush=True)
                    if url == CATEGORY_URL and len(links) >= 50:
                        break
                    time.sleep(1.5)

                if use_search:
                    for q in SEARCH_QUERIES:
                        print(f"[*] Tim (USE_SEARCH=1): {q}", flush=True)
                        for cu, cname in ac.discover_consoles(cdp, q):
                            u = norm_url(cu)
                            if urlparse(u).path.lower().startswith("/console/soccer-cards-") and keep_console(u, cname or ""):
                                found.setdefault(u, (cname or "").strip())
                        time.sleep(2.0)
        finally:
            if cdp is not None:
                cdp.close()

    ordered = save_results(found)
    print(f"\n[+] XONG! Tong cong {len(ordered)} console -> {OUT_FILE}", flush=True)
    print(f"[*] Tong console Chrome/Merlin/Prizm (ca base/insert) da nhin thay: {len(all_cmp_seen)}", flush=True)
    other=sorted((u for u in all_cmp_seen if u not in found), key=lambda u: sort_key((u, ""))); print("[*] CMP KHAC:", len(other), flush=True); [print("  ~", u, flush=True) for u in other[:120]]
    for url, name in ordered:
        print(f"  - {url} | {name}", flush=True)


if __name__ == "__main__":
    main()