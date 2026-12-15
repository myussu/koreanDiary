"""Exporta las descomposiciones de prefijos productivos del 한국어기초사전 empacado en KoreanDiary
al TSV de 5 columnas (`prefix_usage.tsv`) para que Maru (`koreanOCR`) pueda mostrar también prefijos
en el campo `Usage` de `Maru Korean` v3 sin necesidad de los XML originales.

Replica exactamente las reglas de `WordPrefix.kt` (`shared/.../dictionary/WordPrefix.kt`):
  - 14 prefijos sino-coreanos (`불-`, `부-`, `비-`, `무-`, `미-`, `재-`, `과-`, `초-`, `반-`, `신-`,
    `구-`, `다-`, `저-`, `고-`) validados contra el hanja exacto de `origin` y raíz con ≥ 2 hanja
    (o adjetivo de nivel 1 con `불-`/`부-`, como `불편하다 ← 편하다`).
  - 7 prefijos nativos (`되-`, `덧-`, `빗-`, `헛-`, `맨-`, `풋-`, `맏-`), descartando causativos
    derivados cuya base no lleva el prefijo (`빗기다 ← 빗다`).

Columnas de salida:
  # lemma \t homonym \t prefix \t hanja \t prefix_gloss \t base_lemma \t base_homonym

Uso:
  python tools/export_prefix_usage.py [carpeta_diccionario] [salida.tsv]

Por defecto lee `app/src/main/assets/dictionary` y escribe `build/prefix_usage.tsv`.
"""
import json
import re
import sys
from pathlib import Path

NON_CORE = re.compile(r"[^가-힣\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff]")
HANJA = re.compile(r"[\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff]")
TARGET_NUM = re.compile(r"\s*\d+$")
CONTENT_POS = {"명사", "동사", "형용사"}
PREDICATE_POS = {"동사", "형용사"}

HANJA_PREFIXES = [
    ("불", "不", "no"),
    ("부", "不", "no"),
    ("비", "非", "no"),
    ("무", "無", "sin"),
    ("미", "未", "aún no"),
    ("재", "再", "re-"),
    ("과", "過", "en exceso"),
    ("초", "超", "súper"),
    ("반", "反", "anti-"),
    ("신", "新", "nuevo"),
    ("구", "舊", "antiguo"),
    ("다", "多", "multi-"),
    ("저", "低", "bajo"),
    ("고", "高", "alto"),
]

NATIVE_PREFIXES = [
    ("되", {"동사"}, "de vuelta", False),
    ("덧", {"동사", "명사"}, "encima", False),
    ("빗", {"동사"}, "desviado", False),
    ("헛", {"명사", "동사", "형용사"}, "en vano", False),
    ("맨", {"명사"}, "solo / desnudo", True),
    ("풋", {"명사"}, "inmaduro", False),
    ("맏", {"명사"}, "primogénito", False),
]


def compatible_pos(a: str, b: str) -> bool:
    return a == b or (a in PREDICATE_POS and b in PREDICATE_POS)


def load_dictionary(dict_dir: Path):
    entries = {}
    by_form = {}
    with (dict_dir / "index.tsv").open(encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if not line:
                continue
            p = line.split("\t")
            if len(p) < 6:
                continue
            eid = int(p[0])
            form = p[1]
            hom = int(p[2] or 0)
            pos = p[3]
            level = int(p[4] or 0)
            grammar = p[5] == "문법‧표현" or pos in ("어미", "조사")
            entries[eid] = (eid, form, hom, pos, level, grammar)
            by_form.setdefault(form, []).append(eid)

    for ids in by_form.values():
        ids.sort(key=lambda eid: (9 if entries[eid][4] == 0 else entries[eid][4], entries[eid][2]))

    details = {}
    for shard in range(64):
        path = dict_dir / "senses" / f"{shard:02d}.jsonl"
        if not path.is_file():
            continue
        with path.open(encoding="utf-8") as f:
            for line in f:
                if line.strip():
                    obj = json.loads(line)
                    details[obj["i"]] = obj
    return entries, by_form, details


def export_tsv(dict_dir: Path, out_path: Path):
    entries, by_form, details = load_dictionary(dict_dir)
    rows = {}
    hanja_count = 0
    native_count = 0

    for eid, (_, form, hom, pos, level, grammar) in sorted(
        entries.items(), key=lambda kv: (kv[1][1], kv[1][2], 9 if kv[1][4] == 0 else kv[1][4])
    ):
        if grammar or pos not in CONTENT_POS or len(form) < 2:
            continue
        key = (form, hom)
        if key in rows:
            continue
        detail = details.get(eid, {})
        origin = (detail.get("o") or "").strip()

        if origin:
            first_char = origin[0]
            for pref, han, gloss_es in HANJA_PREFIXES:
                if han != first_char or not form.startswith(pref):
                    continue
                rest = form[len(pref):]
                if len(rest) < 2:
                    continue
                rem_core = NON_CORE.sub("", origin[1:])
                if not rem_core:
                    continue
                root_hanja_count = len(HANJA.findall(rem_core))
                root_id = None
                for cid in by_form.get(rest, []):
                    _, _, _, cpos, clevel, cgram = entries[cid]
                    if cgram or not compatible_pos(pos, cpos):
                        continue
                    rorig = NON_CORE.sub("", (details.get(cid, {}).get("o") or ""))
                    if rorig != rem_core:
                        continue
                    if root_hanja_count >= 2 or (pos == "형용사" and cpos == "형용사" and clevel == 1 and pref in ("불", "부")):
                        root_id = cid
                        break
                if root_id is not None:
                    rows[key] = (form, hom, pref, han, gloss_es, rest, entries[root_id][2])
                    hanja_count += 1
                    break
            continue

        derived_targets = [rv.strip() for rt, rv in detail.get("r", []) if rt == "가봐라"]
        for pref, allowed_pos, gloss_es, allow_one_syll in NATIVE_PREFIXES:
            if pos not in allowed_pos or not form.startswith(pref):
                continue
            blocked = False
            for t in derived_targets:
                tform = TARGET_NUM.sub("", t)
                t_is_pred = any(not entries[cid][5] and entries[cid][3] in PREDICATE_POS for cid in by_form.get(tform, []))
                if not t_is_pred:
                    continue
                trest = tform[len(pref):] if tform.startswith(pref) else ""
                if len(trest) < 2 or not any(not entries[cid][5] and entries[cid][3] in PREDICATE_POS for cid in by_form.get(trest, [])):
                    blocked = True
                    break
            if blocked:
                continue
            rest = form[len(pref):]
            if not rest or (len(rest) == 1 and not allow_one_syll):
                continue
            root_id = next(
                (
                    cid
                    for cid in by_form.get(rest, [])
                    if not entries[cid][5] and compatible_pos(pos, entries[cid][3]) and (len(rest) >= 2 or entries[cid][4] in (1, 2))
                ),
                None,
            )
            if root_id is not None:
                rows[key] = (form, hom, pref, "", gloss_es, rest, entries[root_id][2])
                native_count += 1
                break

    out_path.parent.mkdir(parents=True, exist_ok=True)
    with out_path.open("w", encoding="utf-8", newline="\n") as out:
        out.write("# lemma\thomonym\tprefix\thanja\tprefix_gloss\tbase_lemma\tbase_homonym\n")
        for key in sorted(rows.keys()):
            form, hom, pref, han, gloss_es, base_lemma, base_hom = rows[key]
            out.write(f"{form}\t{hom}\t{pref}\t{han}\t{gloss_es}\t{base_lemma}\t{base_hom}\n")
    return len(rows), hanja_count, native_count


def main():
    root = Path(__file__).resolve().parent.parent
    dict_dir = Path(sys.argv[1]) if len(sys.argv) > 1 else root / "app/src/main/assets/dictionary"
    out_path = Path(sys.argv[2]) if len(sys.argv) > 2 else root / "build/prefix_usage.tsv"
    total, hanja_count, native_count = export_tsv(dict_dir, out_path)
    print(f"Exportadas {total} palabras con prefijo -> {out_path} (hanja={hanja_count}, nativos={native_count})")


if __name__ == "__main__":
    main()
