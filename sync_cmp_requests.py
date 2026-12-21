import json
import os
import re
import time
from collections import Counter
from urllib.parse import unquote, urlparse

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

import auto_checklist as ac
import bot

SETS_FILE = "sets_cmp_auto_patch.txt"
SELECT_FALLBACK_FILE = "sets_select_fallback_main.txt"
CHECKLIST_FILE = "checklist_cmp.json"
SYNC_STATE_FILE = "synced_cmp_consoles.json"

BRAND_FILTER = os.getenv("CMP_BRAND", "all").strip().lower()
MIN_YEAR = int(os.getenv("CMP_MIN_YEAR", "2015"))
SKIP_SYNCED = os.getenv("CMP_SKIP_SYNCED", "1") == "1"
MAX_PAGES = int(os.getenv("CMP_MAX_PAGES", "80"))
BASE_DELAY_SEC = float(os.getenv("CMP_DELAY", "0.8"))
INCLUDE_MAIN = os.getenv("CMP_INCLUDE_MAIN", "0") == "1"
MAX_RUNTIME_SEC = int(float(os.getenv("CMP_MAX_MINUTES", "45")) * 60)

HIT_TYPES = ("auto", "patch", "auto_relic", "numbered", "parallel")
YEAR_RE = re.compile(r"\b(20\d{2})\b")
MARKET_LABEL = "Gi\u00e1 th\u1ecb tr\u01b0\u1eddng"

PANINI_RE = re.compile(
    r"\b(?:panini|prizm|select|donruss|optic|mosaic|obsidian|chronicles|"
    r"immaculate|impeccable|national\s+treasures|flawless|noir|eminence|"
    r"score|crown\s+royale|origins|contenders|spectra|revolution|"
    r"encore|nobility|treble|aficionado|gold\s+standard)\b",
    re.IGNORECASE,
)

TOPPS_RE = re.compile(
    r"\b(?:topps|bowman|chrome|merlin|finest|museum|inception|dynasty|"
    r"reverence|pristine|deco|simplicidad|tier\s+one|sterling|"
    r"stadium\s+club|triple\s+threads|tribute|definitive|transcendent|"
    r"luminaries|gilded)\b",
    re.IGNORECASE,
)

CMP_ONLY_RE = re.compile(r"\b(?:chrome|merlin|prizm)\b", re.IGNORECASE)

DIAG_RE = re.compile(
    r"\b(?:autos?|autographs?|signed|signatures?|signings?|relics?|patch(?:es)?|jerseys?|"
    r"memorabilia|mem|swatch(?:es)?|materials?|kit\s+kings?|galaxy\s+gear|cutting\s+edge|"
    r"penmanship|ink|scripts?|graphs?|pairings?|pitchside|sparks|silhouettes?)\b",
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

cur_delay = BASE_DELAY_SEC


def clean_cmp_set_name(raw: str) -> str:
    s = ac.clean_set_name(raw)
    s = re.sub(r"(?i)^(?:most\s+expensive\s+|prices\s+for\s+|checklist(?:\s*:\s*|\s+for\s+))\s*", "", s).strip()
    s = re.sub(r"(?i)\s+(?:soccer\s+cards|soccer|card\s+prices|price\s+guide|checklist)$", "", s).strip()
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


def url_year(url: str) -> int:
    txt = unquote(url or "").replace("-", " ")
    years = [int(y) for y in YEAR_RE.findall(txt)]
    return max(years) if years else 0


def console_slug(url: str) -> str:
    parts = [p for p in unquote(urlparse(url or "").path).lower().split("/") if p]
    if len(parts) >= 2 and parts[0] == "console":
        return parts[1]
    return ""


def game_to_console_slug(card_url: str) -> str:
    parts = [p for p in unquote(urlparse(card_url or "").path).lower().split("/") if p]
    if len(parts) >= 3 and parts[0] == "game":
        return parts[1]
    return ""


def is_cf_blocked(status: int, html: str) -> bool:
    if status in (403, 429, 503):
        return True
    low = (html or "").lower()
    return (
        "cf-turnstile" in low
        or "challenges.cloudflare.com" in low
        or "<title>just a moment" in low
    )


def allow_console(url: str) -> bool:
    slug_txt = unquote(url or "").rsplit("/", 1)[-1].replace("-", " ")
    if BRAND_FILTER == "panini" and not PANINI_RE.search(slug_txt):
        return False
    if BRAND_FILTER == "topps" and not TOPPS_RE.search(slug_txt):
        return False
    if BRAND_FILTER == "select" and "panini select" not in slug_txt.lower():
        return False
    if BRAND_FILTER == "cmp" and not CMP_ONLY_RE.search(slug_txt):
        return False
    y = url_year(url)
    return y >= MIN_YEAR if y > 0 else True


def load_console_file(path: str) -> list[str]:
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
            if u not in seen and allow_console(u):
                seen.add(u)
                out.append(u)
    return out


def fetch_html(session: requests.Session, url: str) -> tuple[int, str, str, bool]:
    global cur_delay
    for attempt in range(1, 5):
        try:
            r = session.get(url, headers=HEADERS, timeout=25, allow_redirects=True)
            html = r.text or ""
            if r.status_code in (429, 503):
                cur_delay = min(cur_delay + 0.2, 2.0)
                ra = (r.headers.get("Retry-After") or "").strip()
                wait = int(ra) if ra.isdigit() else 15 * attempt
                wait = max(6, min(wait, 90))
                if attempt < 4:
                    print(
                        f"  [{r.status_code}] Cho {wait}s thu lai ({attempt}/4, delay={cur_delay:.2f}s): {url}",
                        flush=True,
                    )
                    time.sleep(wait)
                    continue
                return r.status_code, r.url, html, True
            blocked_now = is_cf_blocked(r.status_code, html)
            if blocked_now:
                pw_st, pw_url, pw_html = _playwright_fetch(url)
                if pw_html and not is_cf_blocked(pw_st, pw_html):
                    return pw_st, pw_url, pw_html, False
            return r.status_code, r.url, html, blocked_now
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
                if it["card_type"] in HIT_TYPES or ("[" in it.get("title", "") and "]" in it.get("title", "")):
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
        time.sleep(cur_delay)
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
                it.pop("console_url", None)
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


def load_sync_state(by_url: dict[str, dict]) -> dict[str, int]:
    state: dict[str, int] = {}
    if os.path.exists(SYNC_STATE_FILE):
        try:
            with open(SYNC_STATE_FILE, encoding="utf-8-sig") as f:
                raw = json.load(f)
            if isinstance(raw, dict):
                for k, v in raw.items():
                    if isinstance(k, str) and isinstance(v, (int, float)):
                        state[k] = int(v)
        except Exception:
            pass
    for it in by_url.values():
        slug = game_to_console_slug(it.get("url", ""))
        if slug and slug not in state:
            state[slug] = 1
    return state


def save_sync_state(state: dict[str, int]) -> None:
    with open(SYNC_STATE_FILE, "w", encoding="utf-8") as f:
        json.dump(state, f, ensure_ascii=False, separators=(",", ":"))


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
        low_k = k.lower()
        if (
            low_k.startswith("prices for ")
            or low_k.startswith("checklist:")
            or low_k.startswith("most expensive ")
        ) and url0 in clean_urls:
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


def brand_bucket(set_name: str) -> str:
    low = (set_name or "").lower()
    if PANINI_RE.search(low):
        return "Panini"
    if TOPPS_RE.search(low):
        return "Topps/Bowman"
    return "Khac"


def main() -> None:
    start_ts = time.time()
    by_url = load_existing_checklist()
    done_slugs = load_sync_state(by_url)

    raw_targets: list[tuple[str, bool]] = []
    seen_targets: set[str] = set()
    for u in load_console_file(SETS_FILE):
        if u not in seen_targets:
            seen_targets.add(u)
            raw_targets.append((u, False))
    for u in load_console_file(SELECT_FALLBACK_FILE):
        if u not in seen_targets:
            seen_targets.add(u)
            raw_targets.append((u, True))
    if INCLUDE_MAIN:
        for u in MAIN_CONSOLES_2025_2026:
            if u not in seen_targets and allow_console(u):
                seen_targets.add(u)
                raw_targets.append((u, True))

    # Uu tien console chua dong bo -> AUTO_SET truoc HIT_ONLY -> mua moi nhat (2026 -> 2015)
    raw_targets.sort(
        key=lambda item: (
            1 if (SKIP_SYNCED and console_slug(item[0]) in done_slugs) else 0,
            1 if item[1] else 0,
            -url_year(item[0]),
            item[0],
        )
    )

    pending_total = sum(
        1 for u, _ in raw_targets if not (SKIP_SYNCED and console_slug(u) in done_slugs)
    )
    print(
        f"[*] Bat dau sync Panini + Topps (BRAND={BRAND_FILTER}, MIN_YEAR={MIN_YEAR}, "
        f"SKIP_SYNCED={SKIP_SYNCED}, DELAY={BASE_DELAY_SEC}s) "
        f"| tong muc tieu: {len(raw_targets)} (can cao moi: {pending_total})",
        flush=True,
    )

    session = _make_session()
    blocked_list = []
    cached_skipped = 0
    scraped_this_run = 0
    stopped_early = False

    try:
        for idx, (url, hits_only) in enumerate(raw_targets, 1):
            slug = console_slug(url)
            if SKIP_SYNCED and slug in done_slugs:
                cached_skipped += 1
                continue

            if time.time() - start_ts > MAX_RUNTIME_SEC:
                stopped_early = True
                print(
                    f"[!] Da chay {int(time.time() - start_ts)}s, dung som an toan de luu Git.",
                    flush=True,
                )
                break

            mode = "HIT_ONLY" if hits_only else "AUTO_PATCH_SET"
            print(f"[{idx}/{len(raw_targets)}] ({mode}) {url}", flush=True)
            set_name, kept, raw_total, blocked, diag_count, diag_samples = scrape_console(
                session, url, hits_only
            )
            if blocked:
                blocked_list.append(url)
            if set_name:
                priced = sum(1 for it in kept if it.get("market_price_usd", 0) > 0)
                for it in kept:
                    by_url[it["url"]] = it
                if not blocked:
                    done_slugs[slug] = int(time.time())
                scraped_this_run += 1
                if scraped_this_run % 8 == 0:
                    save_checklist(by_url)
                    save_sync_state(done_slugs)
                extra = ""
                if hits_only and diag_count > 0:
                    extra = f" | diag_goi_y={diag_count} mau={diag_samples}"
                print(
                    f"  [+] {set_name}: giu {len(kept)}/{raw_total} the "
                    f"(co gia Ungraded: {priced}){extra}",
                    flush=True,
                )
            time.sleep(cur_delay)
    finally:
        all_items = save_checklist(by_url)
        save_sync_state(done_slugs)
        seeded, total_keys, size_mb = save_prices(all_items)

    remaining = sum(
        1 for u, _ in raw_targets if console_slug(u) not in done_slugs
    )
    by_maker = Counter(brand_bucket(it.get("set_name", "")) for it in all_items)
    priced_by_maker = Counter(
        brand_bucket(it.get("set_name", ""))
        for it in all_items
        if (it.get("market_price_usd") or 0) > 0
    )

    print("\n[+] HOAN TAT SYNC PANINI & TOPPS AUTO/PATCH!", flush=True)
    print(
        f"    - Da cao moi luot nay: {scraped_this_run} console | "
        f"Bo qua da co san: {cached_skipped} console | Con chua cao: {remaining} console",
        flush=True,
    )
    print(f"    - Tong checklist_cmp.json: {len(all_items)} the", flush=True)
    print(f"    - Phan loai nhan: {dict(Counter(it['card_type'] for it in all_items))}", flush=True)
    print(
        f"    - Theo hang: {dict(by_maker)} (co gia Ungraded: {dict(priced_by_maker)})",
        flush=True,
    )
    print(f"    - Seeded/cap nhat gia Ungraded vao kho: {seeded} the", flush=True)
    print(f"    - Tong kho latest_prices.json: {total_keys} the ({size_mb:.2f} MB)", flush=True)
    if stopped_early and remaining > 0:
        print(
            f"    [!] Con {remaining} console mua cu chua cao kip trong gioi han thoi gian -> "
            f"bam Run workflow them 1 lan nua la hoan tat not!",
            flush=True,
        )
    if blocked_list:
        print(f"    - Console bi chan/429 ({len(blocked_list)}):", flush=True)
        for bu in blocked_list:
            print(f"      * {bu}", flush=True)


if __name__ == "__main__":
    main()
