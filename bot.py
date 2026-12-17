import json
import os
import random
import re
import time
from datetime import datetime, timezone
from urllib.parse import quote_plus, urljoin

from bs4 import BeautifulSoup
from curl_cffi import requests

CARDS_FILE = "cards.txt"
OUTPUT_JSON = "latest_prices.json"
CURSOR_FILE = "cursor.txt"
BATCH_SIZE = int(os.getenv("BATCH_SIZE", "40"))
MAX_SALES_PER_CARD = int(os.getenv("LIMIT_SOLD", "10"))

# Để curl_cffi tự gắn User-Agent & các header khớp đúng dấu vân tay TLS của Chrome
HEADERS = {
    "Accept-Language": "en-US,en;q=0.9",
}

PRICE_RE = re.compile(r"\$\s?([0-9][0-9,]*\.?[0-9]*)")
GRADED_RE = re.compile(r"\b(PSA|BGS|SGC|CGC)\s*\d", re.IGNORECASE)
SET_STOPWORDS = {
    "panini",
    "topps",
    "prizm",
    "chrome",
    "select",
    "mosaic",
    "donruss",
    "optic",
    "bowman",
    "match",
    "attax",
    "world",
    "cup",
    "soccer",
    "football",
    "uefa",
    "fifa",
    "card",
    "cards",
    "base",
    "silver",
    "gold",
    "rookie",
    "star",
    "skill",
}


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
        json.dump(payload, f, ensure_ascii=False, indent=2)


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


def is_blocked(status_code: int, text: str) -> bool:
    if status_code in (403, 429, 503):
        return True
    low = (text or "").lower()
    return any(
        kw in low
        for kw in (
            "captcha",
            "access denied",
            "cloudflare",
            "just a moment",
            "attention required",
        )
    )


def matches_player(query: str, title: str) -> bool:
    tokens = [t for t in re.split(r"[\s\-]+", query.lower()) if len(t) >= 3]
    if not tokens:
        return True
    core = [t for t in tokens if t not in SET_STOPWORDS and not t.isdigit()]
    target = core[-1] if core else tokens[-1]
    return target in title.lower()


def parse_detail_sales(soup: BeautifulSoup, base_url: str, limit: int) -> list[dict]:
    sales = []
    rows = soup.select(
        "div#completed-auctions-used tbody tr, table.sales tbody tr, tr[id^=ebay-]"
    )
    for r in rows:
        date_el = r.select_one("td.date")
        date_text = date_el.get_text(strip=True) if date_el else ""
        title_el = r.select_one("td.title a, a[href*=ebay.com]")
        if title_el:
            title = title_el.get_text(strip=True)
        else:
            fallback_title_el = r.select_one("td.title")
            title = fallback_title_el.get_text(strip=True) if fallback_title_el else ""
        if len(title) < 4 or GRADED_RE.search(title):
            continue
        price_el = r.select_one("td.numeric, td.price")
        price_usd = parse_price(
            price_el.get_text(strip=True) if price_el else r.get_text(" ", strip=True)
        )
        if price_usd <= 0:
            continue
        href = urljoin(base_url, title_el.get("href", "")) if title_el else base_url
        sales.append(
            {
                "title": title,
                "price_usd": price_usd,
                "sold_date": date_text,
                "url": href,
            }
        )
        if len(sales) >= limit:
            break
    return sales


def fetch_from_sportscardspro(
    session: requests.Session, query: str
) -> tuple[list[dict], bool]:
    search_url = (
        "https://www.sportscardspro.com/search-products"
        f"?q={quote_plus(query)}&type=prices"
    )
    resp = session.get(search_url, headers=HEADERS, timeout=20)
    if is_blocked(resp.status_code, resp.text):
        print(
            f"  [BLOCKED] SportsCardsPro HTTP {resp.status_code}, len={len(resp.text)}",
            flush=True,
        )
        return [], True
    if resp.status_code != 200:
        print(f"  [ERR] HTTP {resp.status_code}", flush=True)
        return [], False

    soup = BeautifulSoup(resp.text, "html.parser")

    if "/game/" in resp.url:
        detail = parse_detail_sales(soup, resp.url, MAX_SALES_PER_CARD)
        return detail, False

    rows = soup.select("table#games_table tbody tr, table.hoverable-rows tbody tr")
    if not rows:
        return [], False

    matched_row = None
    for row in rows:
        t_el = row.select_one("td.title a")
        if t_el and matches_player(query, t_el.get_text(strip=True)):
            matched_row = row
            break

    if matched_row:
        link_el = matched_row.select_one("td.title a")
        detail_url = urljoin(resp.url, link_el.get("href", ""))
        time.sleep(random.uniform(1.0, 2.0))
        d_resp = session.get(detail_url, headers=HEADERS, timeout=20)
        if is_blocked(d_resp.status_code, d_resp.text):
            print(
                f"  [BLOCKED] Detail HTTP {d_resp.status_code}, len={len(d_resp.text)}",
                flush=True,
            )
            return [], True
        if d_resp.status_code == 200:
            d_soup = BeautifulSoup(d_resp.text, "html.parser")
            detail_sales = parse_detail_sales(d_soup, detail_url, MAX_SALES_PER_CARD)
            if detail_sales:
                return detail_sales, False

    fallback = []
    for row in rows:
        title_el = row.select_one("td.title a")
        if not title_el:
            continue
        title = title_el.get_text(strip=True)
        if not matches_player(query, title):
            continue
        set_el = row.select_one("td.console a")
        set_name = set_el.get_text(strip=True) if set_el else ""
        full_title = f"{title} ({set_name})" if set_name else title
        price_el = row.select_one("td.used_price")
        price_usd = parse_price(price_el.get_text(strip=True) if price_el else "")
        if price_usd <= 0:
            continue
        fallback.append(
            {
                "title": full_title,
                "price_usd": price_usd,
                "sold_date": "Giá thị trường (Ungraded)",
                "url": urljoin(resp.url, title_el.get("href", "")),
            }
        )
        if len(fallback) >= MAX_SALES_PER_CARD:
            break
    return fallback, False


def main() -> None:
    test_card = os.getenv("TEST_CARD", "").strip().lower()
    data = load_existing_data()
    session = requests.Session(impersonate="chrome")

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

    blocked_streak = 0
    updated_count = 0

    for card in cards:
        print(f"[*] Đang cào dữ liệu cho thẻ: {card}", flush=True)
        try:
            sales, blocked = fetch_from_sportscardspro(session, card)
            if blocked:
                blocked_streak += 1
                if blocked_streak >= 3:
                    print(
                        "[!] Bị chặn 3 lần liên tiếp -> dừng sớm để bảo vệ IP.",
                        flush=True,
                    )
                    break
                time.sleep(5)
                continue

            blocked_streak = 0
            if sales:
                data[card] = {"last_sold": sales}
                updated_count += 1
                print(
                    f"  [+] Lưu {len(sales)} giao dịch (giá đầu: ${sales[0]['price_usd']})",
                    flush=True,
                )
            else:
                print("  [-] Chưa có giao dịch khớp.", flush=True)
        except Exception as e:
            print(f"  [ERR] {e}", flush=True)

        time.sleep(random.uniform(2.0, 4.0))

    save_output(data)
    if next_cursor is not None and blocked_streak < 3:
        save_cursor(next_cursor)
        print(f"[*] Đã lưu cursor mới: {next_cursor}", flush=True)
    print(
        f"[*] Hoàn tất: cập nhật {updated_count} thẻ (tổng kho: {len(data)} thẻ).",
        flush=True,
    )


if __name__ == "__main__":
    main()
