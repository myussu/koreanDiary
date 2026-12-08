"""Extrae glosas cortas en inglés de verbos y adjetivos base desde el `nikl.db` local de Maru
hacia `app/src/main/assets/dictionary/verb_en.tsv` (opcional en KoreanDiary).

Así KoreanDiary también puede mostrar `(español · inglés)` en el campo `Usage` de Anki y en la app
(`Causativo de 줄다 (disminuir · to decrease) · N을/를 줄이다`), 100 % offline y en ~15 KB.

Uso:
  python tools/import_verb_en_from_nikl.py [ruta_a_nikl.db] [salida_verb_en.tsv]
"""
import os
import re
import sqlite3
import sys
from pathlib import Path

ASCII_ONLY = re.compile(r"^[A-Za-z0-9\s\-']+$")


def default_nikl_path() -> Path:
    appdata = os.environ.get("APPDATA")
    if appdata:
        for rel in ("maru/Maru/data/nikl.db", "dev.maru.Maru/data/nikl.db"):
            cand = Path(appdata) / rel
            if cand.is_file():
                return cand
    return Path.home() / ".local/share/maru/nikl.db"


def short_en(raw: str) -> str:
    first = re.split(r"[;,]", raw.strip(), maxsplit=1)[0].strip()
    if len(first) > 40:
        cut = first[:40].rsplit(" ", 1)[0].rstrip(",; ")
        first = cut if len(cut) >= 16 else first[:40].rstrip(",; ")
    return first


def load_needed_bases(dict_dir: Path) -> set[str]:
    """Todos los verbos y adjetivos que existen como entrada en el diccionario de KoreanDiary."""
    needed = set()
    with (dict_dir / "index.tsv").open(encoding="utf-8") as f:
        for line in f:
            p = line.rstrip("\n").split("\t")
            if len(p) >= 6 and p[3] in ("동사", "형용사"):
                needed.add(p[1])
    return needed


def main():
    root = Path(__file__).resolve().parent.parent
    dict_dir = root / "app/src/main/assets/dictionary"
    nikl_path = Path(sys.argv[1]) if len(sys.argv) > 1 else default_nikl_path()
    out_path = Path(sys.argv[2]) if len(sys.argv) > 2 else dict_dir / "verb_en.tsv"
    if not nikl_path.is_file():
        sys.exit(f"No se encontró nikl.db en {nikl_path}. Pasa la ruta como primer argumento.")

    needed = load_needed_bases(dict_dir)
    con = sqlite3.connect(str(nikl_path))
    rows = {}
    try:
        cur = con.execute(
            """
            SELECT e.lemma, e.homonym, s.en
            FROM nikl_entries e
            JOIN nikl_senses s ON s.entry = e.id
            WHERE e.pos IN ('동사', '형용사') AND s.en != ''
            ORDER BY e.lemma, e.homonym, s.n
            """
        )
        for lemma, homonym, en in cur:
            if lemma not in needed:
                continue
            key = (lemma, int(homonym or 0))
            if key in rows:
                continue
            gloss = short_en(en)
            if gloss and ASCII_ONLY.match(gloss):
                rows[key] = gloss
    finally:
        con.close()

    out_path.parent.mkdir(parents=True, exist_ok=True)
    with out_path.open("w", encoding="utf-8", newline="\n") as out:
        out.write("# lemma\thomonym\tenglish\n")
        for (lemma, hom), gloss in sorted(rows.items()):
            out.write(f"{lemma}\t{hom}\t{gloss}\n")
    print(f"Escritas {len(rows)} glosas en inglés -> {out_path}")


if __name__ == "__main__":
    main()
