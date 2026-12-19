import json
import os
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent
CHECKLIST_CANDIDATES = [
    ROOT / "checklist_cmp.json",
    ROOT / "data" / "checklist_cmp.json",
]

SET_PATTERNS = [
    "prizm", "select", "donruss", "optic", "obsidian", "immaculate",
    "impeccable", "national treasures", "noir", "chronicles", "mosaic",
    "merlin", "chrome", "finest", "stadium club", "bowman", "topps",
    "museum", "dynasty", "luminance", "origins", "revolution", "spectra",
]

def discover_sets_and_years():
    sets_found = set()
    years_found = set()

    for p in CHECKLIST_CANDIDATES:
        if p.exists():
            try:
                data = json.loads(p.read_text(encoding="utf-8"))
                items = data if isinstance(data, list) else data.get("items", data.get("entries", []))
                for it in items:
                    if not isinstance(it, dict):
                        continue
                    s = str(it.get("set") or it.get("set_name") or it.get("line") or "").strip()
                    y = str(it.get("year") or it.get("season") or "").strip()
                    if s:
                        sets_found.add(s)
                    for m in re.findall(r"20(?:1[5-9]|2[0-6])", y + " " + s):
                        years_found.add(m)
            except Exception:
                pass

    for fname in ["sync_cmp_requests.py", "discover_cmp_auto_patch.py", "bot.py"]:
        fp = ROOT / fname
        if fp.exists():
            txt = fp.read_text(encoding="utf-8", errors="ignore")
            for m in re.findall(r"20(?:1[5-9]|2[0-6])", txt):
                years_found.add(m)
            for kw in SET_PATTERNS:
                if kw in txt.lower():
                    sets_found.add(kw.title())

    if not sets_found:
        sets_found = {
            "Panini Prizm", "Panini Select", "Donruss Soccer",
            "Topps Chrome", "Topps Merlin Chrome", "Bowman Chrome",
        }
    if not years_found:
        years_found = {str(y) for y in range(2015, 2027)}

    return sorted(sets_found), sorted(years_found)

def build_requests(sets_list, years_list):
    variants = [
        ("base", "Base", ""),
        ("numbered", "Numbered", "/99 /49 /25 /10 /1"),
        ("parallel", "Parallel", "refractor prizm Mojo wave"),
    ]
    rows = []
    seen = set()
    for yr in years_list:
        for st in sets_list:
            brand = "topps" if any(k in st.lower() for k in ["topps", "merlin", "bowman", "stadium", "finest"]) else "panini"
            for code, label, hints in variants:
                key = f"{yr}|{st.lower()}|{code}"
                if key in seen:
                    continue
                seen.add(key)
                rows.append({
                    "key": key,
                    "year": yr,
                    "brand": brand,
                    "set": st,
                    "card_type": code,
                    "label": label,
                    "query": f"{yr} {st} {hints}".strip(),
                    "status": "pending",
                })
    return rows

def main():
    sets_list, years_list = discover_sets_and_years()
    new_rows = build_requests(sets_list, years_list)

    out_dir = ROOT / "data"
    out_dir.mkdir(parents=True, exist_ok=True)
    out_file = out_dir / "cmp_base_parallel_requests.json"
    out_file.write_text(
        json.dumps(
            {
                "sets_count": len(sets_list),
                "years": years_list,
                "types": ["base", "numbered", "parallel"],
                "requests": new_rows,
            },
            ensure_ascii=False,
            indent=2,
        ),
        encoding="utf-8",
    )

    # Dong bo them vao checklist_cmp.json neu file dang la list hoac dict co entries
    checklist_path = ROOT / "checklist_cmp.json"
    if checklist_path.exists():
        try:
            raw = json.loads(checklist_path.read_text(encoding="utf-8"))
            if isinstance(raw, list):
                existing_keys = {str(x.get("key", "")) for x in raw if isinstance(x, dict)}
                added = 0
                for r in new_rows:
                    if r["key"] not in existing_keys:
                        raw.append(r)
                        added += 1
                checklist_path.write_text(json.dumps(raw, ensure_ascii=False, indent=2), encoding="utf-8")
                print(f"[OK] Da gop them {added} muc base/numbered/parallel vao checklist_cmp.json")
        except Exception as e:
            print(f"[!] Bo qua gop checklist_cmp.json: {e}")

    print(f"[OK] Sets: {len(sets_list)} | Years: {years_list[0]}..{years_list[-1]} | Requests: {len(new_rows)}")
    print(f"[OK] Ghi xong: {out_file}")

if __name__ == "__main__":
    main()