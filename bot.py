import os
import re
import json
import csv
import time
import statistics
from datetime import datetime, timezone, timedelta
from urllib.parse import quote_plus, urljoin
import requests
from bs4 import BeautifulSoup

VN_TZ = timezone(timedelta(hours=7))
USD_TO_VND = float(os.getenv("USD_TO_VND", "26000"))
LIMIT_SOLD = int(os.getenv("LIMIT_SOLD", "10"))
TELEGRAM_TOKEN = os.getenv("TELEGRAM_TOKEN", "").strip()
TELEGRAM_CHAT_ID = os.getenv("TELEGRAM_CHAT_ID", "").strip()

HEADERS = {
    "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Safari/537.36",
    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    "Accept-Language": "en-US,en;q=0.9",
}


def load_queries(path="cards.txt"):
    if not os.path.exists(path):
        return ["donruss lionel messi"]
    with open(path, "r", encoding="utf-8") as f:
        return [line.strip() for line in f if line.strip() and not line.strip().startswith("#")]


def parse_detail_sales(soup, base_url):
    sales = []
    seen = set()
    rows = soup.select("div#completed-auctions-used tbody tr, table.sales tbody tr, tr[id^=ebay-]")
    for r in rows:
        title_el = r.select_one("td.title a, a[href*='ebay.com']")
        title = title_el.get_text(" ", strip=True) if title_el else (
            r.select_one("td.title").get_text(" ", strip=True) if r.select_one("td.title") else ""
        )
        if len(title) < 4:
            continue
        if re.search(r"\b(PSA|BGS|SGC|CGC)\s*\d", title, re.IGNORECASE):
            continue

        price_el = r.select_one("td.numeric, td.price")
        price_text = price_el.get_text(" ", strip=True) if price_el else r.get_text(" ", strip=True)
        m_price = re.search(r"\$\s?([0-9][0-9,]*\.?[0-9]*)", price_text)
        if not m_price:
            continue
        price = float(m_price.group(1).replace(",", ""))
        if price <= 0:
            continue

        date_el = r.select_one("td.date")
        sold_date = date_el.get_text(" ", strip=True) if date_el else ""
        url = urljoin(base_url, title_el["href"]).split("?")[0] if title_el and title_el.has_attr("href") else ""

        key = url or f"{title}_{price}_{sold_date}"
        if key in seen:
            continue
        seen.add(key)

        sales.append({
            "title": title,
            "price_usd": price,
            "sold_date": sold_date,
            "url": url,
        })
    return sales


def fetch_from_card_db(domain, query):
    search_url = f"https://{domain}/search-products?q={quote_plus(query)}&type=prices"
    resp = requests.get(search_url, headers=HEADERS, timeout=20)
    if resp.status_code != 200:
        return []

    soup = BeautifulSoup(resp.text, "html.parser")

    # Nếu tự chuyển thẳng vào trang chi tiết 1 thẻ
    if "/game/" in resp.url:
        detail_sales = parse_detail_sales(soup, resp.url)
        if detail_sales:
            return detail_sales[:LIMIT_SOLD]

    rows = soup.select("table#games_table tbody tr, table.hoverable-rows tbody tr")
    if not rows:
        return []

    # Vào trang chi tiết thẻ khớp nhất đầu tiên để lấy danh sách giao dịch eBay đã bán gần nhất
    first_link = rows[0].select_one("td.title a")
    if first_link and first_link.has_attr("href"):
        detail_url = urljoin(resp.url, first_link["href"])
        try:
            d_resp = requests.get(detail_url, headers=HEADERS, timeout=20)
            if d_resp.status_code == 200:
                d_soup = BeautifulSoup(d_resp.text, "html.parser")
                detail_sales = parse_detail_sales(d_soup, detail_url)
                if detail_sales:
                    return detail_sales[:LIMIT_SOLD]
        except Exception:
            pass

    # Dự phòng: lấy bảng giá thị trường (Ungraded) của các thẻ khớp trong danh sách tìm kiếm
    fallback_sales = []
    for row in rows[:LIMIT_SOLD]:
        t_el = row.select_one("td.title a")
        p_el = row.select_one("td.used_price")
        if not t_el or not p_el:
            continue
        title = t_el.get_text(" ", strip=True)
        set_el = row.select_one("td.console a")
        if set_el:
            title = f"{title} ({set_el.get_text(' ', strip=True)})"
        m_price = re.search(r"\$\s?([0-9][0-9,]*\.?[0-9]*)", p_el.get_text(" ", strip=True))
        if not m_price:
            continue
        price = float(m_price.group(1).replace(",", ""))
        if price > 0:
            fallback_sales.append({
                "title": title,
                "price_usd": price,
                "sold_date": "Giá thị trường",
                "url": urljoin(resp.url, t_el["href"]),
            })
    return fallback_sales


def scrape_all(queries):
    results = {}
    for q in queries:
        print(f"[*] Đang lấy dữ liệu thẻ: {q}")
        sales = []
        # Thử lần lượt SportsCardsPro -> PriceCharting, nếu chưa khớp thì tự rút gọn còn tên cầu thủ (2 từ cuối)
        candidates = [q]
        parts = [w for w in q.split() if len(w) >= 3]
        if len(parts) >= 2:
            short_q = f"{parts[-2]} {parts[-1]}"
            if short_q.lower() != q.lower():
                candidates.append(short_q)

        for cand in candidates:
            for domain in ["www.sportscardspro.com", "www.pricecharting.com"]:
                try:
                    sales = fetch_from_card_db(domain, cand)
                    if sales:
                        print(f"    -> Lấy được {len(sales)} giao dịch từ {domain} (từ khóa: '{cand}').")
                        break
                except Exception as e:
                    print(f"    [!] Lỗi {domain}: {e}")
            if sales:
                break

        results[q.lower()] = sales
        for idx, s in enumerate(sales[:5], 1):
            print(f"       #{idx}: ${s['price_usd']} | {s['sold_date']} | {s['title'][:65]}")
        time.sleep(1.5)
    return results


def calc_stats(sales):
    if not sales:
        return None
    prices = sorted(s["price_usd"] for s in sales)
    median_usd = statistics.median(prices)
    mean_usd = statistics.mean(prices)
    return {
        "count": len(prices),
        "median_usd": round(median_usd, 2),
        "mean_usd": round(mean_usd, 2),
        "low_usd": round(min(prices), 2),
        "high_usd": round(max(prices), 2),
        "median_vnd": round(median_usd * USD_TO_VND),
    }


def save_outputs(new_data, timestamp_str):
    merged = {}
    if os.path.exists("latest_prices.json"):
        try:
            with open("latest_prices.json", "r", encoding="utf-8") as f:
                old = json.load(f)
                if isinstance(old.get("data"), dict):
                    merged.update(old["data"])
        except Exception:
            pass

    for k, v in new_data.items():
        if v.get("last_sold"):
            merged[k] = v

    with open("latest_prices.json", "w", encoding="utf-8") as f:
        json.dump(
            {"updated_at": timestamp_str, "usd_to_vnd": USD_TO_VND, "data": merged},
            f,
            ensure_ascii=False,
            indent=2,
        )

    csv_exists = os.path.exists("price_history.csv")
    with open("price_history.csv", "a", newline="", encoding="utf-8") as f:
        writer = csv.writer(f)
        if not csv_exists:
            writer.writerow(["Thoi_Gian", "Ten_The", "So_Mau", "Trung_Vi_USD", "Trung_Vi_VND", "Thap_Nhat_USD", "Cao_Nhat_USD"])
        for query, info in new_data.items():
            st = info["stats"]
            if st:
                writer.writerow([
                    timestamp_str, query, st["count"],
                    st["median_usd"], st["median_vnd"], st["low_usd"], st["high_usd"],
                ])


def send_telegram(all_data, timestamp_str):
    if not TELEGRAM_TOKEN or not TELEGRAM_CHAT_ID:
        return
    lines = [f"📊 <b>BÁO CÁO GIÁ THẺ ({timestamp_str})</b>\n"]
    for query, info in all_data.items():
        st = info["stats"]
        if not st:
            continue
        vnd_fmt = f"{st['median_vnd']:,}".replace(",", ".")
        lines.append(
            f"🃏 <b>{query}</b>\n"
            f"   💰 Trung vị ({st['count']} mẫu): <b>${st['median_usd']}</b> (≈ <b>{vnd_fmt}đ</b>)\n"
            f"   📉 Khoảng giá: ${st['low_usd']} – ${st['high_usd']}"
        )
    if len(lines) == 1:
        return
    try:
        requests.post(
            f"https://api.telegram.org/bot{TELEGRAM_TOKEN}/sendMessage",
            json={"chat_id": TELEGRAM_CHAT_ID, "text": "\n".join(lines), "parse_mode": "HTML"},
            timeout=15,
        )
    except Exception as e:
        print(f"[!] Lỗi gửi Telegram: {e}")


def main():
    now_vn = datetime.now(VN_TZ).strftime("%Y-%m-%d %H:%M")
    test_card = os.getenv("TEST_CARD", "").strip()
    queries = [test_card] if test_card else load_queries()
    raw_results = scrape_all(queries)

    all_data = {}
    for q, sales in raw_results.items():
        st = calc_stats(sales)
        all_data[q] = {"stats": st, "last_sold": sales}
        if st:
            print(f"=== KẾT QUẢ [{q}]: Trung vị ${st['median_usd']} (~{st['median_vnd']:,}đ) từ {st['count']} giao dịch ===")

    save_outputs(all_data, now_vn)
    send_telegram(all_data, now_vn)
    print("[✓] Hoàn tất cập nhật dữ liệu!")


if __name__ == "__main__":
    main()
