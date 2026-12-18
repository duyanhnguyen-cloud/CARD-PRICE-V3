import json
import os
import re
import time
from collections import Counter
from urllib.parse import urlparse

import requests
from bs4 import BeautifulSoup

import auto_checklist as ac
import bot

SETS_FILE = "sets_cmp_auto_patch.txt"
CHECKLIST_FILE = "checklist_cmp.json"

MIN_YEAR = int(os.getenv("CMP_MIN_YEAR", "2025"))
MAX_PAGES = int(os.getenv("CMP_MAX_PAGES", "80"))
DELAY_SEC = float(os.getenv("CMP_DELAY", "0.9"))
INCLUDE_MAIN = os.getenv("CMP_INCLUDE_MAIN", "0") == "1"

HIT_TYPES = ("auto", "patch", "auto_relic")
YEAR_RE = re.compile(r"\b(20\d{2})\b")
MARKET_LABEL = "Gi\u00e1 th\u1ecb tr\u01b0\u1eddng"


def clean_cmp_set_name(raw: str) -> str:
    s = ac.clean_set_name(raw)
    s = re.sub(r"(?i)^prices\s+for\s+", "", s).strip()
    s = re.sub(r"(?i)\s+soccer$", "", s).strip()
    return re.sub(r"\s+", " ", s).strip()


def is_market_label(sold_date: str) -> bool:
    sd = (sold_date or "").lower()
    return (
        MARKET_LABEL.lower() in sd
        or "gi\u00e3\u00a1" in sd
        or "th\u00e1\u00bb" in sd
        or "market price" in sd
    )
DIAG_RE = re.compile(
    r"\b(?:autos?|autographs?|signed|signatures?|relics?|patch(?:es)?|jerseys?|"
    r"memorabilia|mem|swatch(?:es)?|materials?|kit|shirt|threads?|fabric|worn|"
    r"game[- ]?used|boots?|gloves?|penmanship|ink|graphs?)\b",
    re.IGNORECASE,
)

MAIN_CONSOLES_2025_2026 = [
    "https://www.sportscardspro.com/console/soccer-cards-2026-topps-chrome-mls",
    "https://www.sportscardspro.com/console/soccer-cards-2026-topps-chrome-premier-league",
    "https://www.sportscardspro.com/console/soccer-cards-2026-topps-merlin-premier-league",
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-prizm-black-nwsl",
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-prizm-fifa",
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-prizm-monopoly-fifa-world-cup",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-chrome-bundesliga",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-chrome-mls",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-chrome-premier-league",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-chrome-sapphire-mls",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-chrome-sapphire-uwcl",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-chrome-uefa",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-chrome-uefa-women%27s-champions-league",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-chrome-uefa-wonderkids",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-stadium-club-chrome-uefa",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-uefa-ultimate-stage-chrome",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-merlin-uefa",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-prizm-fifa",
    "https://www.sportscardspro.com/console/soccer-cards-2025-panini-prizm-fifa-club-world-cup",
]

HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    ),
    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    "Accept-Language": "en-US,en;q=0.9",
}


def url_year(url: str) -> int:
    years = [int(y) for y in YEAR_RE.findall((url or "").replace("-", " "))]
    return max(years) if years else 0


def is_cf_blocked(status: int, html: str) -> bool:
    if status in (403, 429, 503):
        return True
    low = (html or "").lower()
    return (
        "cf-turnstile" in low
        or "challenges.cloudflare.com" in low
        or "<title>just a moment" in low
    )


def has_real_ebay(entry) -> bool:
    if not isinstance(entry, dict):
        return False
    sales = entry.get("last_sold") or []
    if not sales:
        return False
    return any(
        not is_market_label(s.get("sold_date") or "")
        for s in sales
        if isinstance(s, dict)
    )

def load_auto_consoles(path: str) -> list[str]:
    out = []
    if not os.path.exists(path):
        return out
    seen = set()
    with open(path, "r", encoding="utf-8-sig") as f:
        for line in f:
            u = line.strip().split("?")[0].split("#")[0].rstrip("/")
            if not u.startswith("http"):
                continue
            if not urlparse(u).path.lower().startswith("/console/soccer-cards-"):
                continue
            if u not in seen and url_year(u) >= MIN_YEAR:
                seen.add(u)
                out.append(u)
    return out


def fetch_html(session: requests.Session, url: str) -> tuple[int, str, str, bool]:
    for attempt in range(1, 5):
        try:
            r = session.get(url, headers=HEADERS, timeout=25, allow_redirects=True)
            html = r.text or ""
            if r.status_code in (429, 503):
                ra = (r.headers.get("Retry-After") or "").strip()
                wait = int(ra) if ra.isdigit() else 12 * attempt
                wait = max(5, min(wait, 90))
                if attempt < 4:
                    print(f"  [{r.status_code}] Cho {wait}s thu lai ({attempt}/4): {url}", flush=True)
                    time.sleep(wait)
                    continue
                return r.status_code, r.url, html, True
            return r.status_code, r.url, html, is_cf_blocked(r.status_code, html)
        except Exception as exc:
            if attempt < 4:
                wait = 5 * attempt
                print(f"  [ERR] {exc} -> cho {wait}s thu lai ({attempt}/4)", flush=True)
                time.sleep(wait)
                continue
            print(f"  [ERR] {url}: {exc}", flush=True)
            return 0, url, "", False
    return 0, url, "", False


def scrape_console(
    session: requests.Session, console_url: str, hits_only: bool
) -> tuple[str, list[dict], int, bool, int, list[str]]:
    status, final_url, html, blocked = fetch_html(session, console_url)
    if blocked or status != 200 or not html:
        print(f"  [SKIP] status={status} blocked={blocked} | {console_url}", flush=True)
        return "", [], 0, blocked, 0, []

    soup0 = BeautifulSoup(html, "html.parser")
    h1_el = soup0.select_one("h1")
    set_name = clean_cmp_set_name(h1_el.get_text(" ", strip=True) if h1_el else console_url)
    base_url = final_url.split("?")[0].split("#")[0].rstrip("/")

    seen_urls = set()
    kept = []
    raw_total = 0
    diag_count = 0
    diag_samples: list[str] = []

    def ingest(soup: BeautifulSoup, page_url: str) -> int:
        nonlocal raw_total, diag_count
        rows = ac.extract_console_rows(soup, page_url, set_name)
        added_raw = 0
        for it in rows:
            if it["url"] in seen_urls:
                continue
            seen_urls.add(it["url"])
            added_raw += 1
            raw_total += 1
            if hits_only:
                if it["card_type"] in HIT_TYPES:
                    kept.append(it)
                elif DIAG_RE.search(it.get("title", "")):
                    diag_count += 1
                    if len(diag_samples) < 5:
                        diag_samples.append(it.get("title", ""))
            elif it["card_type"] not in ("graded", "lot"):
                kept.append(it)
        return added_raw

    ingest(soup0, final_url)
    visited = {0}
    cur_cursor = 0
    next_c = ac.find_next_cursor(soup0, final_url, cur_cursor, visited)
    pages = 1

    while next_c is not None and pages < MAX_PAGES:
        pages += 1
        visited.add(next_c)
        cur_cursor = next_c
        page_url = f"{base_url}?cursor={cur_cursor}"
        time.sleep(DELAY_SEC)
        st, p_url, p_html, p_blocked = fetch_html(session, page_url)
        if p_blocked or st != 200 or not p_html:
            if p_blocked:
                blocked = True
            break
        p_soup = BeautifulSoup(p_html, "html.parser")
        added_raw = ingest(p_soup, p_url)
        if added_raw == 0:
            break
        next_c = ac.find_next_cursor(p_soup, p_url, cur_cursor, visited)

    return set_name, kept, raw_total, blocked, diag_count, diag_samples


def load_existing_checklist() -> dict[str, dict]:
    if not os.path.exists(CHECKLIST_FILE):
        return {}
    try:
        with open(CHECKLIST_FILE, encoding="utf-8-sig") as f:
            items = json.load(f)
        out = {}
        for it in items:
            if isinstance(it, dict) and it.get("url"):
                clean_sn = clean_cmp_set_name(it.get("set_name", ""))
                title = re.sub(r"\s+", " ", (it.get("title") or "")).strip()
                it["set_name"] = clean_sn
                it["title"] = title
                it["key"] = re.sub(r"\s+", " ", f"{clean_sn} {title}".lower()).strip()
                it["card_type"] = bot.classify_card_type(
                    title, set_name=clean_sn, is_scp_title=True
                )
                out[it["url"]] = it
        return out
    except Exception:
        return {}

def save_checklist(by_url: dict[str, dict]) -> list[dict]:
    all_items = sorted(
        by_url.values(),
        key=lambda x: (-url_year(x.get("set_name", "")), x.get("key", "")),
    )
    with open(CHECKLIST_FILE, "w", encoding="utf-8") as f:
        json.dump(all_items, f, ensure_ascii=False, separators=(",", ":"))
    return all_items


def save_prices(all_items: list[dict]) -> tuple[int, int, float]:
    data = bot.load_existing_data()
    clean_urls = {it.get("url") for it in all_items if it.get("url")}
    cleaned_old = 0
    for k in list(data.keys()):
        entry = data.get(k)
        if has_real_ebay(entry):
            continue
        sales = entry.get("last_sold") if isinstance(entry, dict) else None
        url0 = ""
        if isinstance(sales, list) and sales and isinstance(sales[0], dict):
            url0 = sales[0].get("url") or ""
        if k.lower().startswith("prices for ") and url0 in clean_urls:
            del data[k]
            cleaned_old += 1
            continue
        if isinstance(sales, list):
            for s in sales:
                if isinstance(s, dict) and is_market_label(s.get("sold_date") or ""):
                    ct = s.get("card_type") or (entry.get("card_type") if isinstance(entry, dict) else None) or "base"
                    s["sold_date"] = (
                        f"{MARKET_LABEL} (Base Ungraded)"
                        if ct == "base"
                        else f"{MARKET_LABEL} ({ct})"
                    )
    seeded = 0
    for it in all_items:
        p = it.get("market_price_usd", 0) or 0
        if p <= 0:
            continue
        k = it["key"]
        if has_real_ebay(data.get(k)):
            continue
        c_type = it["card_type"]
        label = (
            f"{MARKET_LABEL} (Base Ungraded)"
            if c_type == "base"
            else f"{MARKET_LABEL} ({c_type})"
        )
        data[k] = {
            "card_type": c_type,
            "is_base": c_type == "base",
            "base_count": 1 if c_type == "base" else 0,
            "last_sold": [
                {
                    "title": f"{it['title']} ({it['set_name']})",
                    "price_usd": p,
                    "sold_date": label,
                    "url": it["url"],
                    "card_type": c_type,
                    "is_base": c_type == "base",
                }
            ],
        }
        seeded += 1
    bot.save_output(data)
    if cleaned_old:
        print(f"    - Da don {cleaned_old} key cu co 'prices for ...' / loi font", flush=True)
    size_mb = (
        os.path.getsize("latest_prices.json") / (1024 * 1024)
        if os.path.exists("latest_prices.json")
        else 0.0
    )
    return seeded, len(data), size_mb

def main() -> None:
    targets: list[tuple[str, bool]] = []
    for u in load_auto_consoles(SETS_FILE):
        targets.append((u, False))
    if INCLUDE_MAIN:
        seen = {u for u, _ in targets}
        for u in MAIN_CONSOLES_2025_2026:
            if u not in seen and url_year(u) >= MIN_YEAR:
                seen.add(u)
                targets.append((u, True))

    print(
        f"[*] Bat dau sync CMP (MIN_YEAR={MIN_YEAR}, INCLUDE_MAIN={INCLUDE_MAIN}, DELAY={DELAY_SEC}s) "
        f"| tong console: {len(targets)}",
        flush=True,
    )

    by_url = load_existing_checklist()
    session = requests.Session()
    blocked_list = []

    try:
        for idx, (url, hits_only) in enumerate(targets, 1):
            mode = "HIT_ONLY" if hits_only else "AUTO_SET"
            print(f"[{idx}/{len(targets)}] ({mode}) {url}", flush=True)
            set_name, kept, raw_total, blocked, diag_count, diag_samples = scrape_console(
                session, url, hits_only
            )
            if blocked:
                blocked_list.append(url)
            if set_name:
                priced = sum(1 for it in kept if it.get("market_price_usd", 0) > 0)
                for it in kept:
                    by_url[it["url"]] = it
                save_checklist(by_url)
                extra = ""
                if hits_only and diag_count > 0:
                    extra = f" | diag_goi_y={diag_count} mau={diag_samples}"
                print(
                    f"  [+] {set_name}: giu {len(kept)}/{raw_total} the "
                    f"(co gia Ungraded: {priced}){extra}",
                    flush=True,
                )
            time.sleep(DELAY_SEC)
    finally:
        all_items = save_checklist(by_url)
        seeded, total_keys, size_mb = save_prices(all_items)

    print("\n[+] HOAN TAT SYNC CMP!", flush=True)
    print(f"    - Tong checklist_cmp.json: {len(all_items)} the", flush=True)
    print(f"    - Phan loai: {dict(Counter(it['card_type'] for it in all_items))}", flush=True)
    print(f"    - Seeded/cap nhat gia Ungraded: {seeded} the", flush=True)
    print(f"    - Tong kho latest_prices.json: {total_keys} the ({size_mb:.2f} MB)", flush=True)
    if blocked_list:
        print(f"    - Console bi chan/429 ({len(blocked_list)}):", flush=True)
        for bu in blocked_list:
            print(f"      * {bu}", flush=True)


if __name__ == "__main__":
    main()