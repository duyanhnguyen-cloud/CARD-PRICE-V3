SETS = [
    "2026 panini prizm world cup",
    "2025 topps chrome uefa club competitions",
    "2025 topps match attax uefa",
    "2026 topps match attax uefa",
    "2025 panini donruss road to fifa",
    "2024 panini prizm premier league",
]

VARIANTS = [
    "",                  # Base
    "silver",
    "gold",
    "wave",
    "cracked ice",
    "refractor",
    "red",
    "blue",
    "green",
    "purple",
    "orange",
    "black",
    "black nitro",
    "whoosh",
    "20th anniversary",
    "genuine genius",
    "future stars",
    "power players",
    "autograph",
    "kaboom",
    "manga",
    "color blast",
]

PLAYERS = [
    # Siêu sao hàng đầu
    "lionel messi", "cristiano ronaldo", "kylian mbappe", "erling haaland",
    "lamine yamal", "jude bellingham", "vinicius junior", "pedri",
    "bukayo saka", "cole palmer", "mohamed salah", "kevin de bruyne",
    "robert lewandowski", "harry kane", "rodri", "gavi", "endrick",
    "neymar jr", "jamal musiala", "florian wirtz", "phil foden",
    "declan rice", "martin odegaard", "bruno fernandes", "rafael leao",
    "lautaro martinez", "julian alvarez", "federico valverde", "rodrygo",
    "trent alexander-arnold", "virgil van dijk", "alisson", "thibaut courtois",
    "gianluigi donnarumma", "son heung-min", "antoine griezmann", "achraf hakimi",
    # Nhóm cầu thủ trẻ & trụ cột châu Âu
    "estevao willian", "nico williams", "inaki williams", "eduardo camavinga",
    "aurelien tchouameni", "jobe bellingham", "rayan cherki", "bernardo silva",
    "ousmane dembele", "michael olise", "jeremie frimpong", "joao neves",
    "vitinha", "warren zaire-emery", "bradley barcola", "desire doue",
    "gabriel martinelli", "william saliba", "gabriel magalhaes", "kai havertz",
    "marcus rashford", "kobbie mainoo", "alejandro garnacho", "rasmus hojlund",
    "lisandro martinez", "enzo fernandez", "moises caicedo", "nicolas jackson",
    "alexander isak", "bruno guimaraes", "anthony gordon", "dominik szoboszlai",
    "alexis mac allister", "luis diaz", "darwin nunez", "diogo jota",
    "jeremy doku", "savinho", "josko gvardiol", "ruben dias", "jack grealish",
    "ollie watkins", "morgan rogers", "viktor gyokeres", "rafael leao",
    "theo hernandez", "christian pulisic", "khvicha kvaratskhelia", "victor osimhen",
    "scott mctominay", "nicolo barella", "federico dimarco", "alessandro bastoni",
    "marcus thuram", "hakan calhanoglu", "kenan yildiz", "dusan vlahovic",
    "weston mckennie", "jonathan david", "alphonso davies", "joshua kimmich",
    "leroy sane", "serge gnabry", "dayot upamecano", "dani olmo", "pau cubarsi",
    "fermin lopez", "alejandro balde", "jules kounde", "frenkie de jong",
    "raphinha", "ferran torres", "arda guler", "brahin diaz", "antonio rudiger",
    "eder militao", "dani carvajal", "isco", "dean huijsen", "takefusa kubo",
    "kaoru mitoma", "kim min-jae", "lee kang-in",
    # Huyền thoại (Legends)
    "kaka", "ronaldinho", "thierry henry", "zinedine zidane", "david beckham",
    "ronaldo nazario", "diego maradona", "pele", "johan cruyff", "paolo maldini",
    "andres iniesta", "xavi", "carles puyol", "sergio ramos", "luka modric",
    "toni kroos", "karim benzema", "gareth bale", "wayne rooney", "steven gerrard",
    "frank lampard", "didier drogba", "eden hazard", "sergio aguero",
    "robin van persie", "arjen robben", "franck ribery", "bastian schweinsteiger",
    "manuel neuer", "iker casillas", "gianluigi buffon", "andrea pirlo",
    "francesco totti", "alessandro del piero", "roberto baggio", "zlatan ibrahimovic",
]

def main():
    seen = set()
    queries = []
    for s in SETS:
        for v in VARIANTS:
            for p in PLAYERS:
                q = f"{s} {v} {p}".replace("  ", " ").strip()
                if q not in seen:
                    seen.add(q)
                    queries.append(q)

    # Cắt đúng 10.000 thẻ nếu vượt quá
    queries = queries[:10000]

    with open("cards.txt", "w", encoding="utf-8") as f:
        for q in queries:
            f.write(q + "\n")

    print(f"Đã tạo thành công {len(queries)} thẻ vào file cards.txt!")

if __name__ == "__main__":
    main()
