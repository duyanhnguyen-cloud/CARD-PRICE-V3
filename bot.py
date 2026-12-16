import os
import re
import json
import csv
import time
import statistics
from datetime import datetime, timezone, timedelta
from urllib.parse import quote_plus
import requests
from bs4 import BeautifulSoup
from playwright.sync_api import sync_playwright

VN_TZ = timezone(timedelta(hours=7))
USD_TO_VND = float(os.getenv("USD_TO_VND", "26000"))
LIMIT_SOLD = int(os.getenv("LIMIT_SOLD", "10"))
TELEGRAM_TOKEN = os.getenv("TELEGRAM_TOKEN", "").strip()
TELEGRAM_CHAT_ID = os.getenv("TELEGRAM_CHAT_ID", "").strip()


def load_queries(path="cards.txt"):
    if not os.path.exists(path):
        return ["donruss lionel messi"]
    with open(path, "r", encoding="utf-8") as f:
        return [line.strip() for line in f if line.strip() and not line.strip().startswith("#")]


def parse_ebay_html(html):
    soup = BeautifulSoup(html, "html.parser")
    items = soup.select("li.s-item, li.s-card, div.s-item__wrapper")
    sales = []
    seen = set()

    for el in items:
        title_el = el.select_one(".s-item__title, .s-card__title, [role=heading]")
        if not title_el:
            continue
        title = title_el.get_text(" ", strip=True).replace("New Listing", "").strip()
        if not title or "Shop on eBay" in title or "Results matching fewer words" in title:
            continue

        if re.search(r"\b(PSA|BGS|SGC|CGC)\s*\d", title, re.IGNORECASE):
            continue

        price_el = el.select_one(".s-item__price, .s-card__price")
        if not price_el:
            continue
        price_text = price_el.get_text(" ", strip=True)
        if "to" in price_text.lower():
            continue

        m_price = re.search(r"\$\s?([0-9][0-9,]*\.?[0-9]*)", price_text)
        if not m_price:
            continue
        price = float(m_price.group(1).replace(",", ""))
        if price <= 0:
            continue

        m_date = re.search(r"Sold\s+([A-Z][a-z]{2}\s+\d{1,2},?\s+\d{4})", el.get_text(" "))
        sold_date = m_date.group(1) if m_date else ""

        link_el = el.select_one("a[href*='/itm/']")
        url = link_el["href"].split("?")[0] if link_el and link_el.has_attr("href") else ""
        if url and url in seen:
            continue
        if url:
            seen.add(url)

        sales.append({
            "title": title,
            "price_usd": price,
            "sold_date": sold_date,
            "url": url
        })
    return sales


def parse_130point_html(html):
    soup = BeautifulSoup(html, "html.parser")
    sales = []
    seen = set()
    for row in soup.select("tr#rows_data, table tr, div.card, li.list-group-item"):
        link_el = row.select_one("a[href*='ebay.com/itm'], a[href*='/itm/']")
        if not link_el:
            continue
        title = link_el.get_text(" ", strip=True)
        if len(title) < 5 or re.search(r"\b(PSA|BGS|SGC|CGC)\s*\d", title, re.IGNORECASE):
            continue
        row_text = row.get_text(" ", strip=True)
        m_price = re.search(r"(?:Sale Price|Price|Sold for|USD|\$)[^0-9]{0,10}([0-9][0-9,]*\.?[0-9]*)", row_text, re.IGNORECASE)
        if not m_price:
            continue
        price = float(m_price.group(1).replace(",", ""))
        if price <= 0:
            continue
        url = link_el["href"].split("?")[0]
        if url and url in seen:
            continue
        if url:
            seen.add(url)
        m_date = re.search(r"(?:Date|Sold|Ended)[:\s]+([A-Za-z]{3,9}\s+\d{1,2},?\s+\d{4}|\d{4}-\d{2}-\d{2})", row_text, re.IGNORECASE)
        sales.append({
            "title": title,
            "price_usd": price,
            "sold_date": m_date.group(1) if m_date else "",
            "url": url
        })
    return sales


def scrape_with_playwright(queries):
    results = {}
    with sync_playwright() as p:
        browser = p.chromium.launch(
            headless=True,
            args=["--disable-blink-features=AutomationControlled", "--no-sandbox"]
        )
        context = browser.new_context(
            user_agent="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Safari/537.36",
            locale="en-US",
            viewport={"width": 1366, "height": 768}
        )
        context.add_init_script("Object.defineProperty(navigator, 'webdriver', {get: () => undefined})")
        page = context.new_page()

        for q in queries:
            sales = []
            # Nguồn 1: eBay trực tiếp
            encoded = quote_plus(f"{q} -PSA -BGS -SGC -CGC")
            ebay_url = f"https://www.ebay.com/sch/i.html?_nkw={encoded}&LH_Sold=1&LH_Complete=1&_ipg=60&_sop=13"
            print(f"[*] Đang cào eBay Last Sold: {q}")
            try:
                page.goto(ebay_url, wait_until="domcontentloaded", timeout=30000)
                page.wait_for_timeout(3000)
                html = page.content()
                if "Pardon Our Interruption" not in html and "captcha" not in html.lower():
                    sales = parse_ebay_html(html)[:LIMIT_SOLD]
                    print(f"    -> eBay trả về {len(sales)} giao dịch.")
                else:
                    print("    [!] eBay hiện Captcha trên IP GitHub, chuyển sang 130point...")
            except Exception as e:
                print(f"    [!] Lỗi eBay '{q}': {e}")

            # Nguồn 2: Fallback sang 130point bằng Chromium nếu eBay chặn IP đám mây
            if not sales:
                try:
                    page.goto("https://130point.com/sales/", wait_until="domcontentloaded", timeout=30000)
                    page.wait_for_timeout(2000)
                    inp = page.locator("input[type='text']:visible, input[type='search']:visible").first
                    inp.fill(q)
                    inp.press("Enter")
                    page.wait_for_timeout(5000)
                    sales = parse_130point_html(page.content())[:LIMIT_SOLD]
                    print(f"    -> 130point trả về {len(sales)} giao dịch.")
                except Exception as e:
                    print(f"    [!] Lỗi 130point '{q}': {e}")

            results[q.lower()] = sales
            for idx, s in enumerate(sales[:5], 1):
                print(f"       #{idx}: ${s['price_usd']} | {s['sold_date']} | {s['title'][:65]}")
            time.sleep(2)

        browser.close()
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
        "median_vnd": round(median_usd * USD_TO_VND)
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
        json.dump({
            "updated_at": timestamp_str,
            "usd_to_vnd": USD_TO_VND,
            "data": merged
        }, f, ensure_ascii=False, indent=2)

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
                    st["median_usd"], st["median_vnd"], st["low_usd"], st["high_usd"]
                ])


def send_telegram(all_data, timestamp_str):
    if not TELEGRAM_TOKEN or not TELEGRAM_CHAT_ID:
        return
    lines = [f"📊 <b>BÁO CÁO GIÁ THẺ EBAY ({timestamp_str})</b>\n"]
    for query, info in all_data.items():
        st = info["stats"]
        if not st:
            continue
        vnd_fmt = f"{st['median_vnd']:,}".replace(",", ".")
        lines.append(
            f"🃏 <b>{query}</b>\n"
            f"   💰 Trung vị ({st['count']} Last Sold): <b>${st['median_usd']}</b> (≈ <b>{vnd_fmt}đ</b>)\n"
            f"   📉 Khoảng giá: ${st['low_usd']} – ${st['high_usd']}"
        )
    if len(lines) == 1:
        return
    try:
        requests.post(
            f"https://api.telegram.org/bot{TELEGRAM_TOKEN}/sendMessage",
            json={"chat_id": TELEGRAM_CHAT_ID, "text": "\n".join(lines), "parse_mode": "HTML"},
            timeout=15
        )
    except Exception as e:
        print(f"[!] Lỗi gửi Telegram: {e}")


def main():
    now_vn = datetime.now(VN_TZ).strftime("%Y-%m-%d %H:%M")
    test_card = os.getenv("TEST_CARD", "").strip()
    queries = [test_card] if test_card else load_queries()
    raw_results = scrape_with_playwright(queries)

    all_data = {}
    for q, sales in raw_results.items():
        st = calc_stats(sales)
        all_data[q] = {
            "stats": st,
            "last_sold": sales
        }
        if st:
            print(f"=== KẾT QUẢ [{q}]: Trung vị ${st['median_usd']} (~{st['median_vnd']:,}đ) từ {st['count']} giao dịch ===")

    save_outputs(all_data, now_vn)
    send_telegram(all_data, now_vn)
    print("[✓] Hoàn tất cập nhật dữ liệu!")


if __name__ == "__main__":
    main()
