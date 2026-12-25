"""Extrae el inglés de cada significado de las palabras que tienen más de uno, desde el `nikl.db` local de Maru, hacia
`app/src/main/assets/dictionary/senses_en.tsv`.

Sirve para una cosa: una tarjeta de Anki que solo está en inglés (네 «yes») dice con eso cuál de los significados del
diccionario es (네 es «tú», «cuatro» y «sí»), y así entra a Estudio con el español que le toca (D-28).

Uso:
  python tools/import_senses_en_from_nikl.py [ruta_a_nikl.db]
"""
import json
import re
import sqlite3
import sys
from collections import defaultdict
from pathlib import Path

from import_verb_en_from_nikl import default_nikl_path

LETTERS = re.compile(r"[A-Za-z]")


def flat(text: str) -> str:
    return re.sub(r"\s+", " ", text.replace("\xa0", " ")).strip()


def main():
    dict_dir = Path(__file__).resolve().parent.parent / "app/src/main/assets/dictionary"
    nikl_path = Path(sys.argv[1]) if len(sys.argv) > 1 else default_nikl_path()
    if not nikl_path.is_file():
        sys.exit(f"No se encontró nikl.db en {nikl_path}. Pasa la ruta como primer argumento.")

    entries = []
    with (dict_dir / "index.tsv").open(encoding="utf-8") as f:
        for line in f:
            p = line.rstrip("\n").split("\t")
            if len(p) >= 6 and p[5] == "단어":
                entries.append((int(p[0]), p[1], int(p[2] or 0), p[3]))
    spanish = {}
    for part in (dict_dir / "senses").glob("*.jsonl"):
        with part.open(encoding="utf-8") as f:
            for line in f:
                entry = json.loads(line)
                spanish[entry["i"]] = [flat(s.get("l", "")) for s in entry.get("s", [])]

    nikl = defaultdict(list)
    con = sqlite3.connect(f"{nikl_path.as_uri()}?mode=ro", uri=True)
    try:
        for lemma, homonym, pos, en, es in con.execute(
            """
            SELECT e.lemma, e.homonym, e.pos, s.en, s.es
            FROM nikl_entries e JOIN nikl_senses s ON s.entry = e.id
            ORDER BY e.id, s.n
            """
        ):
            nikl[(lemma, int(homonym or 0), pos)].append((flat(en), flat(es)))
    finally:
        con.close()

    by_form = defaultdict(int)
    for ident, form, _, _ in entries:
        by_form[form] += len(spanish.get(ident, []))
    rows, different = [], 0
    for ident, form, homonym, pos in entries:
        # Con un solo significado no hay nada que elegir.
        if by_form[form] < 2:
            continue
        senses = nikl.get((form, homonym, pos), [])
        # Los dos diccionarios son el mismo, de otra fecha: si una entrada no coincide, su inglés podría ser de otro significado.
        if [es for _, es in senses] != spanish.get(ident, []):
            different += 1
            continue
        english = [en if LETTERS.search(en) else "" for en, _ in senses]
        if any(english):
            rows.append((ident, "|".join(e.replace("|", "/") for e in english)))

    out_path = dict_dir / "senses_en.tsv"
    with out_path.open("w", encoding="utf-8", newline="\n") as out:
        out.write("# id\tenglish of each sense\n")
        for ident, english in sorted(rows):
            out.write(f"{ident}\t{english}\n")
    print(f"Escritas {len(rows)} entradas -> {out_path} ({out_path.stat().st_size // 1024} KB); {different} no coinciden")


if __name__ == "__main__":
    main()
