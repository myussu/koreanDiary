"""Exporta los metadatos de verbos del 한국어기초사전 empacado en KoreanDiary al TSV de 8 columnas
que importa Maru (`maru dict verbs <archivo.tsv>`), sin necesidad de los XML originales.

Replica exactamente las reglas de `VerbUsage.kt` (`shared/.../dictionary/VerbUsage.kt`):
  - Vínculos directos `가봐라` (`동사 → 동사/형용사`) para causativos y pasivos
  - Pasivos con objeto retenido (`빼앗기다`, `긁히다`, `꼬집히다`, `눌리다`, `뜯기다 1`, `빨리다 1`, `잡히다 3`)
  - Pares `X되다` (intransitivo) ↔ `X하다` (transitivo con objeto estricto `을/를`)
  - Pareja derivada principal en el verbo base (`줄다 → causativo: 줄이다`, `닫다 → pasivo: 닫히다`)
  - Patrón de partículas normalizado (`N을/를 V`, `N이/가 V`, `N에게 N을/를 V`, `N이/가 N에게 V`)
  - Los dos patrones si el verbo va con objeto y sin él (`N에 o N을/를 타다`); su papel sigue siendo `intransitive` (D-32)

Uso:
  python tools/export_verb_usage.py [carpeta_diccionario] [salida.tsv]

Por defecto lee `app/src/main/assets/dictionary` y escribe `build/verb_usage.tsv`.
"""
import json
import re
import sys
from pathlib import Path

PAREN_SLOT = re.compile(r"\([^)]*\)")
SPACES = re.compile(r"\s+")
STRICT_OBJ = re.compile(r"\d[을를](?:\s|$|\))")
ANY_OBJ = re.compile(r"\d(?:[가-힣]+/)*[을를](?:/[가-힣]+)*(?:\s|$|\))")
COMPLEMENT = re.compile(r"[2-9]([가-힣/]+)(?=\s|$|\))")
PARTICLES = {"이": "이/가", "가": "이/가", "와": "와/과", "로": "(으)로"}
DAT = re.compile(r"\d[가-힣/]*에게(?:\s|$|\))")
TARGET_HOMONYM = re.compile(r"^(.+?)\s*(\d+)$")
RETAINED_OBJECT_PASSIVE_GLOSSES = {"desplumarse", "chuparse"}


def strip_parens(pat: str) -> str:
    return SPACES.sub(" ", PAREN_SLOT.sub(" ", pat)).strip()


def has_strict_obj(pat: str) -> bool:
    return bool(STRICT_OBJ.search(strip_parens(pat)))


def parse_target(raw: str):
    trimmed = raw.strip()
    m = TARGET_HOMONYM.match(trimmed)
    if m:
        return m.group(1).strip(), int(m.group(2))
    return trimmed, None


def first_pattern(detail: dict) -> str:
    for sn in detail.get("s", []):
        for p in sn.get("p", []):
            p = p.strip()
            if p:
                return p
    return ""


def with_and_without_object(detail: dict, form: str) -> str:
    """`N에 o N을/를 타다`, si en el significado que sale primero el verbo admite objeto pero no siempre lo lleva; "" si no."""
    senses = detail.get("s", [])
    first = detail.get("first", 0)
    for sn in senses[first : first + 1] + senses[:first] + senses[first + 1 :]:
        patterns = [p.strip() for p in sn.get("p", []) if p.strip()]
        if patterns:
            break
    else:
        return ""
    if not any(ANY_OBJ.search(strip_parens(p)) for p in patterns):
        return ""
    without = next((p for p in patterns if not has_strict_obj(p)), None)
    if without is None:
        return ""
    found = COMPLEMENT.search(without)
    particle = next((x for x in found.group(1).split("/") if x not in "을를"), None) if found else None
    return f"N{PARTICLES.get(particle, particle) or '이/가'} o N을/를 {form}"


def is_passive_spanish_gloss(detail: dict) -> bool:
    senses = detail.get("s", [])
    if not senses:
        return False
    lemma = (senses[0].get("l") or "").strip().lower()
    if not lemma:
        return False
    first_term = re.split(r"[,;]", lemma, maxsplit=1)[0].strip()
    return first_term.startswith("ser ") or first_term in RETAINED_OBJECT_PASSIVE_GLOSSES


def normalize_pattern(raw_pat: str, form: str, role: str) -> str:
    clean = raw_pat.strip()
    if not clean:
        return ""
    req = strip_parens(clean)
    obj_match = STRICT_OBJ.search(req)
    dat_match = DAT.search(req)
    has_obj = obj_match is not None
    dat_before_obj = dat_match is not None and obj_match is not None and dat_match.start() < obj_match.start()
    pure_agent_dat = dat_match is not None and (not form.endswith("되다") or "에/" not in dat_match.group(0))
    if role == "passive" and dat_before_obj:
        return f"N이/가 N에게 N을/를 {form}"
    if role == "passive" and not has_obj and pure_agent_dat:
        return f"N이/가 N에게 {form}"
    if role == "passive":
        return f"N이/가 {form}"
    if dat_before_obj:
        return f"N에게 N을/를 {form}"
    if has_obj:
        return f"N을/를 {form}"
    return f"N이/가 {form}"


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
            entry_id = int(p[0])
            form = p[1]
            hom = int(p[2] or 0)
            pos = p[3]
            level = int(p[4] or 0)
            grammar = p[5] == "문법‧표현" or pos in ("어미", "조사")
            entries[entry_id] = (entry_id, form, hom, pos, level, grammar)
            by_form.setdefault(form, []).append(entry_id)

    def common_key(eid):
        _, _, hom, _, level, _ = entries[eid]
        return (9 if level == 0 else level, hom)

    for ids in by_form.values():
        ids.sort(key=common_key)

    details = {}
    for shard in range(64):
        path = dict_dir / "senses" / f"{shard:02d}.jsonl"
        if not path.is_file():
            continue
        with path.open(encoding="utf-8") as f:
            for line in f:
                if not line.strip():
                    continue
                obj = json.loads(line)
                details[obj["i"]] = obj
    # El significado que sale primero, cuando no es el primero del diccionario (D-31).
    fixes = dict_dir / "spanish_fixes.tsv"
    if fixes.is_file():
        for line in fixes.read_text(encoding="utf-8").splitlines():
            p = line.split("\t")
            if line.startswith("#") or len(p) < 8 or not p[5]:
                continue
            detail = details.get(int(p[0]), {})
            place = int(p[4]) - 1
            senses = detail.get("s", [])
            if place < len(senses) and SPACES.sub(" ", senses[place].get("l") or "").strip() == p[6]:
                detail["first"] = place
    return entries, by_form, details


def export_tsv(dict_dir: Path, out_path: Path):
    entries, by_form, details = load_dictionary(dict_dir)

    def lookup_base(src_form: str, raw_target: str):
        base_form, explicit_hom = parse_target(raw_target)
        cands = [
            eid
            for eid in by_form.get(base_form, [])
            if not entries[eid][5] and entries[eid][3] in ("동사", "형용사")
        ]
        if not cands:
            return None
        reciprocal = [
            eid
            for eid in cands
            if any(
                rt == "파생어" and parse_target(rv)[0] == src_form
                for rt, rv in details.get(eid, {}).get("r", [])
            )
        ]
        pool = reciprocal or cands
        if explicit_hom is not None:
            for eid in pool:
                if entries[eid][2] == explicit_hom:
                    return eid
            if not reciprocal:
                for eid in cands:
                    if entries[eid][2] == explicit_hom:
                        return eid
        pool.sort(key=lambda eid: (0 if entries[eid][3] == "동사" else 1, 9 if entries[eid][4] == 0 else entries[eid][4], entries[eid][2]))
        return pool[0]

    def classify_derived(eid: int):
        _, form, hom, pos, _, grammar = entries[eid]
        if grammar or pos != "동사":
            return None
        detail = details.get(eid, {})
        raw_pat = first_pattern(detail)
        for rel_type, rel_target in detail.get("r", []):
            if rel_type != "가봐라":
                continue
            base_id = lookup_base(form, rel_target)
            if base_id is None:
                continue
            _, base_form, base_hom, base_pos, _, _ = entries[base_id]
            if base_form == form:
                continue
            req = strip_parens(raw_pat)
            has_obj = bool(STRICT_OBJ.search(req))
            has_dat = bool(DAT.search(req))
            retained_passive = has_obj and has_dat and is_passive_spanish_gloss(detail)
            if base_pos == "형용사":
                role = "causative"
            elif retained_passive:
                role = "passive"
            elif has_obj:
                role = "causative"
            else:
                role = "passive"
            return (role, base_form, base_hom, normalize_pattern(raw_pat, form, role))

        if form.endswith("되다") and len(form) > 2 and raw_pat and not has_strict_obj(raw_pat):
            hada_form = form[:-2] + "하다"
            hada_id = next(
                (cid for cid in by_form.get(hada_form, []) if not entries[cid][5] and entries[cid][3] == "동사"),
                None,
            )
            if hada_id is not None and has_strict_obj(first_pattern(details.get(hada_id, {}))):
                return ("passive", hada_form, entries[hada_id][2], normalize_pattern(raw_pat, form, "passive"))
        return None

    def find_partner(eid: int, base_role: str):
        _, form, _, _, _, _ = entries[eid]
        detail = details.get(eid, {})
        found = []
        for rel_type, rel_target in detail.get("r", []):
            if rel_type != "파생어":
                continue
            target_form, target_hom = parse_target(rel_target)
            if target_form == form:
                continue
            cands = [cid for cid in by_form.get(target_form, []) if not entries[cid][5] and entries[cid][3] == "동사"]
            if not cands:
                continue
            chosen = next((cid for cid in cands if target_hom is not None and entries[cid][2] == target_hom), cands[0])
            derived = classify_derived(chosen)
            if derived is not None and derived[1] == form and derived[0] in ("causative", "passive"):
                found.append((chosen, derived[0], entries[chosen][1]))
        if found:
            found.sort(key=lambda item: (9 if entries[item[0]][4] == 0 else entries[item[0]][4], entries[item[0]][2]))
            return found[0][1], found[0][2]

        if base_role == "transitive" and form.endswith("하다") and len(form) > 2:
            doeda_form = form[:-2] + "되다"
            doeda_id = next(
                (
                    cid
                    for cid in by_form.get(doeda_form, [])
                    if not entries[cid][5] and entries[cid][3] == "동사"
                ),
                None,
            )
            if doeda_id is not None:
                doeda_pat = first_pattern(details.get(doeda_id, {}))
                if doeda_pat and not has_strict_obj(doeda_pat):
                    return "passive", doeda_form
        return "", ""

    rows = {}
    counts = {"causative": 0, "passive": 0, "transitive": 0, "intransitive": 0}
    for eid, (_, form, hom, pos, level, grammar) in sorted(
        entries.items(), key=lambda kv: (kv[1][1], kv[1][2], 9 if kv[1][4] == 0 else kv[1][4])
    ):
        if grammar or pos != "동사":
            continue
        key = (form, hom)
        if key in rows:
            continue
        derived = classify_derived(eid)
        if derived is not None:
            role, base_form, base_hom, pattern = derived
            rows[key] = (form, hom, role, base_form, base_hom, pattern, "", "")
            counts[role] += 1
            continue
        raw_pat = first_pattern(details.get(eid, {}))
        if not raw_pat:
            continue
        role = "transitive" if has_strict_obj(raw_pat) else "intransitive"
        partner_role, partner_lemma = find_partner(eid, role)
        pattern = (role == "intransitive" and with_and_without_object(details.get(eid, {}), form)) or normalize_pattern(raw_pat, form, role)
        rows[key] = (form, hom, role, "", 0, pattern, partner_role, partner_lemma)
        counts[role] += 1

    out_path.parent.mkdir(parents=True, exist_ok=True)
    with out_path.open("w", encoding="utf-8", newline="\n") as out:
        out.write("# lemma\thomonym\trole\tbase_lemma\tbase_homonym\tpattern\tpartner_role\tpartner_lemma\n")
        for key in sorted(rows.keys()):
            form, hom, role, base_form, base_hom, pattern, partner_role, partner_lemma = rows[key]
            out.write(
                f"{form}\t{hom}\t{role}\t{base_form}\t{base_hom}\t{pattern}\t{partner_role}\t{partner_lemma}\n"
            )
    return len(rows), counts


def main():
    root = Path(__file__).resolve().parent.parent
    dict_dir = Path(sys.argv[1]) if len(sys.argv) > 1 else root / "app/src/main/assets/dictionary"
    out_path = Path(sys.argv[2]) if len(sys.argv) > 2 else root / "build/verb_usage.tsv"
    total, counts = export_tsv(dict_dir, out_path)
    print(
        f"Exportados {total} verbos -> {out_path} "
        f"(causative={counts['causative']}, passive={counts['passive']}, "
        f"transitive={counts['transitive']}, intransitive={counts['intransitive']})"
    )


if __name__ == "__main__":
    main()
