import re
import time
import bot
import auto_checklist as ac

OUT_FILE = "sets_cmp_auto_patch.txt"

SEED_URLS = [
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-chrome-uefa-autograph",
    "https://www.sportscardspro.com/console/soccer-cards-2025-topps-merlin-uefa-autograph",
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-prizm-fifa-penmanship",
    "https://www.sportscardspro.com/console/soccer-cards-2026-panini-prizm-fifa-signature-moments",
]

QUERIES = [
    # Topps Chrome
    "2026 topps chrome soccer autograph",
    "2026 topps chrome uefa autograph",
    "2026 topps chrome premier league autograph",
    "2026 topps chrome relic",
    "2025 topps chrome uefa autograph",
    "2025 topps chrome uefa relic",
    "2025 topps chrome soccer autograph",
    "2025 topps chrome relic",
    "2024 topps chrome uefa autograph",
    "2024 topps chrome uefa relic",
    # Topps Merlin
    "2026 topps merlin autograph",
    "2026 topps merlin relic",
    "2025 topps merlin uefa autograph",
    "2025 topps merlin uefa relic",
    "2025 topps merlin soccer",
    "2024 topps merlin uefa autograph",
    "2024 topps merlin uefa relic",
    # Panini Prizm
    "2026 panini prizm world cup autograph",
    "2026 panini prizm fifa penmanship",
    "2026 panini prizm fifa signature",
    "2026 panini prizm soccer autograph",
    "2026 panini prizm soccer relic",
    "2025 panini prizm premier league autograph",
    "2025 panini prizm premier league relic",
    "2025 panini prizm soccer autograph",
    "2025 panini prizm fifa",
    "2024 panini prizm soccer autograph",
    "2024 panini prizm premier league autograph",
    "2024 panini prizm copa america autograph",
]

BRAND_RE = re.compile(r"\b(chrome|merlin|prizm)\b", re.I)
AUTO_PATCH_RE = re.compile(
    r"\b(auto|autos|autograph|autographs|autographed|signed|signature|signatures|"
    r"penmanship|ink|relic|relics|patch|patches|jersey|jerseys|memorabilia|"
    r"material|materials|swatch|swatches|worn|marks|scribes|script|scripts|strokes)\b",
    re.I,
)
SKIP_RE = re.compile(
    r"\b(stickers?|album|blaster|mega\s+box|hobby\s+box|value\s+box|fat\s+pack|sealed|booster)\b",
    re.I,
)
YEAR_RE = re.compile(r"\b(20\d{2})\b")


def norm_text(url: str, name: str) -> str:
    slug = url.rsplit("/", 1)[-1].replace("-", " ")
    return f"{slug} {name}".strip()


def sort_key(item: tuple[str, str]) -> tuple[int, int, str]:
    url, name = item
    text = norm_text(url, name).lower()
    years = [int(y) for y in YEAR_RE.findall(text)]
    year = max(years) if years else 0
    if "chrome" in text:
        brand_rank = 0
    elif "merlin" in text:
        brand_rank = 1
    else:
        brand_rank = 2
    return (-year, brand_rank, url.lower())


def main() -> None:
    found: dict[str, str] = {u: "(seed)" for u in SEED_URLS}

    cdp = bot.CDPClient(bot.ensure_browser_ws_url())
    try:
        if not cdp.ensure_ready():
            raise SystemExit("[ERR] SportsCardsPro chua san sang.")

        for q in QUERIES:
            print(f"[*] Tim: {q}")
            try:
                hits = ac.discover_consoles(cdp, q)
            except Exception as exc:
                print(f"  [ERR] {exc}")
                hits = []

            added = 0
            for url, name in hits:
                u = (url or "").strip().split("?")[0].rstrip("/")
                if "/console/soccer-cards-" not in u.lower():
                    continue
                text = norm_text(u, name or "")
                if not BRAND_RE.search(text):
                    continue
                if not AUTO_PATCH_RE.search(text):
                    continue
                if SKIP_RE.search(text):
                    continue
                if u not in found:
                    found[u] = (name or "").strip()
                    added += 1
                elif found[u] == "(seed)" and (name or "").strip():
                    found[u] = (name or "").strip()
            print(f"  -> {len(hits)} ket qua, them {added} console moi.")
            time.sleep(1.5)
    finally:
        cdp.close()

    ordered = sorted(found.items(), key=sort_key)
    with open(OUT_FILE, "w", encoding="utf-8") as f:
        f.write("# Topps Chrome, Topps Merlin, Panini Prizm - Auto & Patch/Relic\n")
        for url, _ in ordered:
            f.write(f"{url}\n")

    print(f"\n[+] XONG! Tong cong {len(ordered)} console -> {OUT_FILE}")
    for url, name in ordered:
        print(f"  - {url} | {name}")


if __name__ == "__main__":
    main()
