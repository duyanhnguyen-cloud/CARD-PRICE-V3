import json
import os
import random
import re
import shutil
import subprocess
import time
import urllib.request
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
GRADED_RE = re.compile(r"\b(PSA|BGS|SGC|CGC)\s*\d", re.IGNORECASE)
SET_STOPWORDS = {
    "panini", "topps", "prizm", "chrome", "select", "mosaic", "donruss",
    "optic", "bowman", "match", "attax", "world", "cup", "soccer", "football",
    "uefa", "fifa", "card", "cards", "base", "silver", "gold", "rookie",
    "star", "skill",
}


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

        # Nếu fetch gặp Cloudflare/lỗi -> mở thẳng trên tab Chrome để tự vượt hoặc cho người bấm xác minh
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
        json.dump(payload, f, ensure_ascii=False, separators=(",",":"))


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
    tokens = [t for t in re.split(r"[\s\-]+", query.lower()) if len(t) >= 3]
    if not tokens:
        return True
    core = [t for t in tokens if t not in SET_STOPWORDS and not t.isdigit()]
    target = core[-1] if core else tokens[-1]
    return target in title.lower()


def parse_detail_sales(soup: BeautifulSoup, base_url: str, limit: int) -> list[dict]:
    sales = []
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


def fetch_from_sportscardspro(cdp: CDPClient, query: str) -> tuple[list[dict], bool]:
    search_url = (
        "https://www.sportscardspro.com/search-products"
        f"?q={quote_plus(query)}&type=prices"
    )
    status, final_url, html = cdp.fetch_page(search_url)
    if status != 200 or not html:
        print(f"  [BLOCKED] SportsCardsPro HTTP {status}", flush=True)
        return [], True

    soup = BeautifulSoup(html, "html.parser")

    if "/game/" in final_url:
        return parse_detail_sales(soup, final_url, MAX_SALES_PER_CARD), False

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
        detail_url = urljoin(final_url, link_el.get("href", ""))
        time.sleep(random.uniform(1.0, 2.0))
        d_status, d_url, d_html = cdp.fetch_page(detail_url)
        if d_status == 200 and d_html:
            d_soup = BeautifulSoup(d_html, "html.parser")
            detail_sales = parse_detail_sales(d_soup, d_url, MAX_SALES_PER_CARD)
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
                "url": urljoin(final_url, title_el.get("href", "")),
            }
        )
        if len(fallback) >= MAX_SALES_PER_CARD:
            break
    return fallback, False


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

    try:
        print("[*] Đang kiểm tra kết nối SportsCardsPro trên Chrome...", flush=True)
        if not cdp.ensure_ready():
            print("[!] Hết thời gian chờ vượt Cloudflare. Hãy mở trang trong Chrome rồi chạy lại.", flush=True)
            return
        print("[+] SportsCardsPro đã sẵn sàng!", flush=True)

        for card in cards:
            print(f"[*] Đang cào dữ liệu cho thẻ: {card}", flush=True)
            try:
                sales, blocked = fetch_from_sportscardspro(cdp, card)
                if blocked:
                    blocked_streak += 1
                    if blocked_streak >= 2:
                        print("[!] Bị chặn 2 lần liên tiếp -> dừng sớm.", flush=True)
                        break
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
    finally:
        cdp.close()

    save_output(data)
    if next_cursor is not None and blocked_streak < 2:
        save_cursor(next_cursor)
        print(f"[*] Đã lưu cursor mới: {next_cursor}", flush=True)
    print(
        f"[*] Hoàn tất: cập nhật {updated_count} thẻ (tổng kho: {len(data)} thẻ).",
        flush=True,
    )


if __name__ == "__main__":
    main()