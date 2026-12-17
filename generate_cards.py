# Danh sách các bộ sưu tập mục tiêu
SETS = [
    "2026 panini prizm world cup",
    "2025 topps chrome uefa club competitions",
    "2025 topps match attax uefa",
    "2026 topps match attax uefa",
]

# Danh sách biến thể / dòng thẻ (Subsets & Parallels)
VARIANTS = [
    "",  # bản Base
    "silver",
    "gold",
    "wave",
    "cracked ice",
    "refractor",
    "black nitro",
    "whoosh",
    "20th anniversary",
    "genuine genius",
    "future stars",
    "power players",
    "autograph",
]

# Danh sách cầu thủ (bạn có thể bổ sung thêm hàng trăm cầu thủ khác vào đây)
PLAYERS = [
    "lionel messi", "cristiano ronaldo", "kylian mbappe", "erling haaland",
    "lamine yamal", "jude bellingham", "vinicius junior", "pedri",
    "bukayo saka", "cole palmer", "mohamed salah", "kevin de bruyne",
    "robert lewandowski", "harry kane", "rodri", "gavi", "endrick",
    "rayan cherki", "bernardo silva", "ousmane dembele", "michael olise",
    "jobe bellingham", "jeremie frimpong", "joao neves", "weston mckennie",
    "jonathan david", "gabriel martinelli", "inaki williams", "nico williams",
    "eduardo camavinga", "savinho", "isco", "federico dimarco",
    "dean huijsen", "scott mctominay", "viktor gyokeres", "vitinha",
    "jeremy doku", "marcus thuram", "morgan gibbs-white", "estevao willian",
    "jamal musiala", "florian wirtz", "phil foden", "declan rice",
    "martin odegaard", "bruno fernandes", "rafael leao", "lautaro martinez",
    "julian alvarez", "federico valverde", "rodrygo", "trent alexander-arnold",
    "virgil van dijk", "alisson", "thibaut courtois", "gianluigi donnarumma",
    "neymar jr", "son heung-min", "antonie griezmann", "achraf hakimi",
    "kaka", "ronaldinho", "thierry henry", "zinedine zidane", "david beckham",
]

def main():
    queries = []
    for s in SETS:
        for v in VARIANTS:
            for p in PLAYERS:
                q = f"{s} {v} {p}".replace("  ", " ").strip()
                queries.append(q)

    with open("cards.txt", "w", encoding="utf-8") as f:
        for q in queries:
            f.write(q + "\n")

    print(f"Đã tạo thành công {len(queries)} từ khóa thẻ trong file cards.txt!")

if __name__ == "__main__":
    main()
