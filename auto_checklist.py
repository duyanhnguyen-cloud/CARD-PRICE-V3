import json
import os
import random
import re
import sys
import time
from collections import Counter
from urllib.parse import parse_qs, quote_plus, urljoin, urlparse

from bs4 import BeautifulSoup

import bot

SETS_FILE = "sets.txt"
CHECKLIST_FILE = "checklist.json"
CARDS_REAL_FILE = "cards_real.txt"
CL_CURSOR_FILE = "checklist_cursor.txt"

BATCH_SIZE = int(os.getenv("BATCH_SIZE", "60"))
DELAY_MIN = float(os.getenv("DELAY_MIN", "0.8"))
DELAY_MAX = float(os.getenv("DELAY_MAX", "1.6"))
SKIP_EXISTING = os.getenv("SKIP_EXISTING", "1") == "1"

DEFAULT_SETS = [
    "# Ghi tu khoa bo the HOAC dan thang link /console/... cua SportsCardsPro",
    "2025 topps match attax uefa",
    "2026 topps match attax uefa",
]

IGNORED_SET_TOKENS = {"soccer", "football", "card", "cards", "prices", "checklist"}


def clean_set_name(raw: str) -> str:
    s = re.sub(r"\s*\([^)]*\)", " ", raw or "")
    s = re.sub(r"\s+", " ", s).strip()
    s = re.sub(r"\s+(?:cards|prices|checklist)\s*$", "", s, flags=re.IGNORECASE).strip()
    return s


def normalize_console_url(url: str) -> str:
    p = urlparse(url)
    return f"{p.scheme}://{p.netloc}{p.path}".rstrip("/")


def load_sets() -> list[str]:
    if not os.path.exists(SETS_FILE):
        with open(SETS_FILE, "w", encoding="utf-8", newline="\n") as f:
            f.write("\n".join(DEFAULT_SETS) + "\n")
        print(f"[+] Đã tạo file mẫu {SETS_FILE}", flush=True)
    with open(SETS_FILE, "r", encoding="utf-8-sig") as f:
        return [
            line.strip()
            for line in f
            if line.strip() and not line.strip().startswith("#")
        ]


def has_real_ebay(entry: dict | None) -> bool:
    if not entry:
        return False
    sales = entry.get("last_sold") or []
    return any(
        "giá thị trường" not in (s.get("sold_date") or "").lower()
        for s in sales
    )


def discover_consoles(cdp: bot.CDPClient, entry: str) -> list[tuple[str, str]]:
    if entry.lower().startswith("http") and "/console/" in entry.lower():
        return [(normalize_console_url(entry), "")]

    search_url = (
        "https://www.sportscardspro.com/search-products"
        f"?q={quote_plus(entry)}&type=prices"
    )
    status, final_url, html = cdp.fetch_page(search_url)
    if status != 200 or not html:
        print(f"  [!] Không tìm được bộ thẻ cho '{entry}' (HTTP {status})", flush=True)
        return []

    if "/console/" in final_url:
        return [(normalize_console_url(final_url), entry)]

    soup = BeautifulSoup(html, "html.parser")
    req_tokens = [
        t for t in re.findall(r"[a-z0-9]+", entry.lower())
        if len(t) >= 2 and t not in IGNORED_SET_TOKENS
    ]

    found = {}
    for row in soup.select("table#games_table tbody tr, table.hoverable-rows tbody tr"):
        c_el = row.select_one("td.console a")
        if not c_el:
            continue
        href = c_el.get("href") or ""
        if "/console/" not in href:
            continue
        c_url = normalize_console_url(urljoin(final_url, href))
        c_name = c_el.get_text(" ", strip=True)
        hay = f"{c_name} {c_url}".lower()
        if req_tokens and not all(tok in hay for tok in req_tokens):
            continue
        if c_url not in found:
            found[c_url] = c_name

    results = sorted(
        found.items(),
        key=lambda x: ("extra" in x[1].lower(), len(x[1]), x[1].lower()),
    )
    return results


def extract_console_rows(
    soup: BeautifulSoup, base_url: str, set_name: str
) -> list[dict]:
    items = []
    for row in soup.select("table#games_table tbody tr, table.hoverable-rows tbody tr"):
        t_el = row.select_one("td.title a")
        if not t_el:
            continue
        href = t_el.get("href") or ""
        if "/game/" not in href:
            continue
        r_title = re.sub(r"\s+", " ", t_el.get_text(" ", strip=True)).strip()
        if not r_title:
            continue
        card_url = urljoin(base_url, href).split("#")[0]
        used_el = row.select_one("td.used_price")
        market_price = bot.parse_price(used_el.get_text(strip=True) if used_el else "")
        c_type = bot.classify_card_type(r_title, set_name=set_name, is_scp_title=True)
        key = re.sub(r"\s+", " ", f"{set_name} {r_title}".lower()).strip()
        items.append(
            {
                "key": key,
                "title": r_title,
                "set_name": set_name,
                "url": card_url,
                "card_type": c_type,
                "market_price_usd": market_price,
            }
        )
    return items


def find_next_cursor(
    soup: BeautifulSoup, base_url: str, cur_cursor: int, visited: set[int]
) -> int | None:
    cands = []
    for inp in soup.select("form input[name='cursor']"):
        val = (inp.get("value") or "").strip()
        if val.isdigit():
            cands.append(int(val))
    for a in soup.select("a[href*='cursor=']"):
        qs = parse_qs(urlparse(urljoin(base_url, a.get("href") or "")).query)
        raw = qs.get("cursor", [""])[0]
        if raw.isdigit():
            cands.append(int(raw))
    valid = sorted(c for c in set(cands) if c > cur_cursor and c not in visited)
    return valid[0] if valid else None


def scrape_console_checklist(
    cdp: bot.CDPClient, console_url: str, hint_name: str
) -> tuple[str, list[dict]]:
    ok, final_url, html = cdp.navigate_and_wait(console_url, timeout=120)
    if not ok or not html:
        print(f"  [!] Không mở được trang bộ thẻ: {console_url}", flush=True)
        return "", []

    soup0 = BeautifulSoup(html, "html.parser")
    h1_el = soup0.select_one("h1")
    raw_name = h1_el.get_text(" ", strip=True) if h1_el else hint_name
    set_name = clean_set_name(raw_name) or clean_set_name(hint_name) or console_url

    scroll_js = """
    (() => {
        const btns = [...document.querySelectorAll('button, a')];
        for (const b of btns) {
            const txt = (b.innerText || '').trim().toLowerCase();
            if ((txt === 'load more' || txt === 'show more' || txt === 'view more') && b.offsetParent !== null) {
                b.click();
            }
        }
        window.scrollTo(0, document.body.scrollHeight);
        return document.querySelectorAll('table#games_table tbody tr, table.hoverable-rows tbody tr').length;
    })()
    """
    last_count = 0
    idle = 0
    for _ in range(80):
        try:
            count = int(cdp.eval_js(scroll_js) or 0)
        except Exception:
            break
        if count > last_count:
            last_count = count
            idle = 0
        else:
            idle += 1
            if idle >= 4:
                break
        time.sleep(1.5)

    try:
        full_html = cdp.eval_js("document.documentElement.outerHTML") or html
    except Exception:
        full_html = html

    soup = BeautifulSoup(full_html, "html.parser")
    seen_urls = set()
    items = []
    for it in extract_console_rows(soup, final_url, set_name):
        if it["url"] not in seen_urls:
            seen_urls.add(it["url"])
            items.append(it)

    # Dự phòng nếu trang chia nhiều ?cursor=N thay vì cuộn vô hạn
    visited_cursors = {0}
    cur_cursor = 0
    next_c = find_next_cursor(soup, final_url, cur_cursor, visited_cursors)
    base_console = normalize_console_url(final_url)
    page_guard = 0
    while next_c is not None and page_guard < 60:
        page_guard += 1
        visited_cursors.add(next_c)
        cur_cursor = next_c
        page_url = f"{base_console}?cursor={cur_cursor}"
        time.sleep(random.uniform(0.7, 1.3))
        st, p_url, p_html = cdp.fetch_page(page_url)
        if st != 200 or not p_html:
            break
        p_soup = BeautifulSoup(p_html, "html.parser")
        added = 0
        for it in extract_console_rows(p_soup, p_url, set_name):
            if it["url"] not in seen_urls:
                seen_urls.add(it["url"])
                items.append(it)
                added += 1
        if added == 0:
            break
        next_c = find_next_cursor(p_soup, p_url, cur_cursor, visited_cursors)

    return set_name, items


def sync_checklists() -> None:
    entries = load_sets()
    if not entries:
        print(f"[!] {SETS_FILE} chưa có bộ thẻ nào.", flush=True)
        return

    ws_url = bot.ensure_browser_ws_url()
    cdp = bot.CDPClient(ws_url)
    all_items = []
    seen_card_urls = set()
    seen_consoles = set()

    try:
        print("[*] Kiểm tra kết nối SportsCardsPro trên Chrome...", flush=True)
        if not cdp.ensure_ready():
            print("[!] Hết thời gian chờ vượt Cloudflare.", flush=True)
            return
        print("[+] Sẵn sàng! Đang dò danh sách bộ thẻ...", flush=True)

        console_targets = []
        for entry in entries:
            print(f"[*] Dò bộ thẻ từ: {entry}", flush=True)
            hits = discover_consoles(cdp, entry)
            for c_url, c_name in hits:
                if c_url not in seen_consoles:
                    seen_consoles.add(c_url)
                    console_targets.append((c_url, c_name))
                    print(f"    + {c_name or c_url} -> {c_url}", flush=True)
            time.sleep(random.uniform(0.8, 1.4))

        if not console_targets:
            print("[!] Không tìm thấy trang /console/ nào. Bạn có thể dán thẳng link /console/... vào sets.txt.", flush=True)
            return

        print(f"\n[*] Bắt đầu tải checklist từ {len(console_targets)} bộ thẻ...", flush=True)
        for c_url, c_name in console_targets:
            set_name, items = scrape_console_checklist(cdp, c_url, c_name)
            added = 0
            for it in items:
                if it["url"] not in seen_card_urls:
                    seen_card_urls.add(it["url"])
                    all_items.append(it)
                    added += 1
            priced = sum(1 for it in items if it["market_price_usd"] > 0)
            print(
                f"  [+] {set_name}: {added} thẻ (có giá Ungraded: {priced})",
                flush=True,
            )
            time.sleep(random.uniform(1.0, 1.8))
    finally:
        cdp.close()

    with open(CHECKLIST_FILE, "w", encoding="utf-8") as f:
        json.dump(all_items, f, ensure_ascii=False, separators=(",", ":"))
    with open(CARDS_REAL_FILE, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(it["key"] for it in all_items) + "\n")
    with open(CL_CURSOR_FILE, "w", encoding="utf-8") as f:
        f.write("0")

    # Đổ sẵn giá thị trường Ungraded vào latest_prices.json (không ghi đè thẻ đã có eBay thật)
    data = bot.load_existing_data()
    seeded = 0
    for it in all_items:
        p = it["market_price_usd"]
        if p <= 0:
            continue
        k = it["key"]
        if has_real_ebay(data.get(k)):
            continue
        c_type = it["card_type"]
        label = "Giá thị trường (Base Ungraded)" if c_type == "base" else f"Giá thị trường ({c_type})"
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

    types_count = Counter(it["card_type"] for it in all_items)
    print("\n[+] HOÀN TẤT TẢI CHECKLIST!", flush=True)
    print(f"    - Tổng thẻ thật: {len(all_items)} (lưu ở {CHECKLIST_FILE} & {CARDS_REAL_FILE})", flush=True)
    print(f"    - Phân loại tạm từ SCP: {dict(types_count)}", flush=True)
    print(f"    - Đã điền sẵn giá thị trường: {seeded} thẻ (tổng kho: {len(data)})", flush=True)


def load_cl_cursor(total: int) -> int:
    if total <= 0 or not os.path.exists(CL_CURSOR_FILE):
        return 0
    try:
        val = int(open(CL_CURSOR_FILE, encoding="utf-8").read().strip())
        return val if 0 <= val < total else 0
    except Exception:
        return 0


def save_cl_cursor(pos: int) -> None:
    with open(CL_CURSOR_FILE, "w", encoding="utf-8") as f:
        f.write(str(pos))


def fetch_prices_from_checklist() -> None:
    if not os.path.exists(CHECKLIST_FILE):
        print(f"[!] Chưa có {CHECKLIST_FILE}. Hãy chạy: py auto_checklist.py sync", flush=True)
        return
    with open(CHECKLIST_FILE, "r", encoding="utf-8") as f:
        checklist = json.load(f)
    if not checklist:
        print("[!] checklist.json rỗng.", flush=True)
        return

    data = bot.load_existing_data()
    start = load_cl_cursor(len(checklist))
    end = min(start + BATCH_SIZE, len(checklist))
    batch = checklist[start:end]
    next_cursor = 0 if end >= len(checklist) else end
    print(f"[*] Lấy giá eBay lô {start} -> {end - 1} / {len(checklist)} (SKIP_EXISTING={SKIP_EXISTING})", flush=True)

    ws_url = bot.ensure_browser_ws_url()
    cdp = bot.CDPClient(ws_url)
    blocked_streak = 0
    updated = 0
    skipped_existing = 0
    interrupted = False

    try:
        if not cdp.ensure_ready():
            print("[!] Hết thời gian chờ vượt Cloudflare.", flush=True)
            return
        print("[+] SportsCardsPro đã sẵn sàng!", flush=True)

        for it in batch:
            k = it["key"]
            if SKIP_EXISTING and has_real_ebay(data.get(k)):
                skipped_existing += 1
                continue

            print(f"[*] {k}", flush=True)
            try:
                status, d_url, d_html = cdp.fetch_page(it["url"])
                if status != 200 or not d_html:
                    print(f"  [BLOCKED] HTTP {status}", flush=True)
                    blocked_streak += 1
                    if blocked_streak >= 2:
                        print("[!] Bị chặn 2 lần liên tiếp -> dừng sớm.", flush=True)
                        break
                    time.sleep(5.0)
                    continue
                blocked_streak = 0

                d_soup = BeautifulSoup(d_html, "html.parser")
                c_type = it["card_type"]
                raw_sales, skipped, raw_types = bot.parse_detail_sales(
                    d_soup, d_url, 25, strict_base=False, parent_type=c_type, query=""
                )

                sales, kept_raw_types = [], []
                wrong_year = 0
                for s, rt in zip(raw_sales, raw_types):
                    if bot.has_conflicting_season(it["set_name"], s["title"]):
                        wrong_year += 1
                        continue
                    sales.append(s)
                    kept_raw_types.append(rt)

                if wrong_year:
                    skipped["wrong_year"] += wrong_year

                inferred = bot.infer_card_type_from_sales(c_type, sales, kept_raw_types)
                if inferred == "base" and sales:
                    only_base = [s for s in sales if s["card_type"] == "base"]
                    if only_base and len(only_base) < len(sales):
                        sales = only_base
                sales = sales[: bot.MAX_SALES_PER_CARD]

                if sales:
                    base_count = sum(1 for s in sales if s.get("is_base"))
                    data[k] = {
                        "card_type": inferred,
                        "is_base": inferred == "base",
                        "base_count": base_count,
                        "last_sold": sales,
                    }
                    updated += 1
                    tag = f" ({c_type}->{inferred})" if inferred != c_type else ""
                    print(
                        f"  [+] {len(sales)} GD (base:{base_count}) | {inferred}{tag} | ${sales[0]['price_usd']}",
                        flush=True,
                    )
                elif it.get("market_price_usd", 0) > 0 and k not in data:
                    label = "Giá thị trường (Base Ungraded)" if c_type == "base" else f"Giá thị trường ({c_type})"
                    data[k] = {
                        "card_type": c_type,
                        "is_base": c_type == "base",
                        "base_count": 1 if c_type == "base" else 0,
                        "last_sold": [
                            {
                                "title": f"{it['title']} ({it['set_name']})",
                                "price_usd": it["market_price_usd"],
                                "sold_date": label,
                                "url": it["url"],
                                "card_type": c_type,
                                "is_base": c_type == "base",
                            }
                        ],
                    }
                    updated += 1
                    print(f"  [~] Chưa có GD eBay -> giữ giá thị trường ${it['market_price_usd']}", flush=True)
                else:
                    print("  [-] Chưa có giao dịch khớp.", flush=True)
            except Exception as e:
                print(f"  [ERR] {e}", flush=True)

            time.sleep(random.uniform(DELAY_MIN, DELAY_MAX))
    except KeyboardInterrupt:
        interrupted = True
        print("\n[!] Đã dừng bằng Ctrl+C -> lưu tạm kết quả lô này.", flush=True)
    finally:
        cdp.close()

    bot.save_output(data)
    if blocked_streak < 2 and not interrupted:
        save_cl_cursor(next_cursor)
        print(f"[*] Cursor mới: {next_cursor}", flush=True)
    print(
        f"[*] Xong lô: cập nhật {updated}, bỏ qua {skipped_existing} đã có eBay (tổng kho: {len(data)}).",
        flush=True,
    )


def main() -> None:
    mode = sys.argv[1].lower() if len(sys.argv) > 1 else "all"
    if mode == "sync":
        sync_checklists()
    elif mode == "prices":
        fetch_prices_from_checklist()
    else:
        sync_checklists()
        fetch_prices_from_checklist()


if __name__ == "__main__":
    main()