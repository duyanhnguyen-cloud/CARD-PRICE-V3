"""Chạy mỗi ngày: lấy giá đã bán cho từng câu tìm kiếm trong cards.json,
tính trung vị và ghi ra data/prices.json. App đọc file này thay vì tự tra eBay.

Biến môi trường:
  PRICE_API_KEY   khóa API của nhà cung cấp dữ liệu (đặt trong GitHub Secrets)
  PRICE_API_URL   địa chỉ endpoint tìm giá đã bán (lấy từ tài liệu nhà cung cấp)
"""
import json
import os
import statistics
import sys
import urllib.parse
import urllib.request
from datetime import datetime, timezone

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CARDS = os.path.join(ROOT, "cards.json")
OUT = os.path.join(ROOT, "data", "prices.json")


def fetch_sold(query: str, api_key: str, api_url: str) -> list[float]:
    """Gọi API của nhà cung cấp và trả về danh sách giá USD đã bán.

    TODO: sửa phần này theo tài liệu của nhà cung cấp đã chọn (tên tham số,
    cách xác thực, cấu trúc JSON trả về). Mẫu dưới giả định trả về
    {"sales": [{"price": 12.5}, ...]}.
    """
    params = urllib.parse.urlencode({"q": query})
    req = urllib.request.Request(
        f"{api_url}?{params}",
        headers={"Authorization": f"Bearer {api_key}", "Accept": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=30) as resp:
        data = json.load(resp)
    return [float(s["price"]) for s in data.get("sales", []) if s.get("price") is not None]


def summarize(prices: list[float]) -> dict:
    if not prices:
        return {"count": 0}
    return {
        "count": len(prices),
        "median_usd": round(statistics.median(prices), 2),
        "low_usd": round(min(prices), 2),
        "high_usd": round(max(prices), 2),
    }


def main() -> int:
    api_key = os.environ.get("PRICE_API_KEY", "")
    api_url = os.environ.get("PRICE_API_URL", "")
    if not api_key or not api_url:
        print("Thiếu PRICE_API_KEY hoặc PRICE_API_URL", file=sys.stderr)
        return 1

    with open(CARDS, encoding="utf-8") as f:
        queries = json.load(f)["queries"]

    result = {
        "updated_at": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "items": {},
    }
    errors = 0
    for q in queries:
        try:
            result["items"][q] = summarize(fetch_sold(q, api_key, api_url))
        except Exception as e:  # ghi lỗi từng dòng, không dừng cả job
            errors += 1
            result["items"][q] = {"error": str(e)[:200]}
        print(q, result["items"][q])

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False, indent=2)
    return 1 if errors == len(queries) else 0


if __name__ == "__main__":
    sys.exit(main())
