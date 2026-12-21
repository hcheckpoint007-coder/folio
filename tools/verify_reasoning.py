#!/usr/bin/env python3
"""Work an exported piece of reasoning out again, without Folio.

    python3 verify_reasoning.py reasoning.zip      (or a folder with manifest.json)

It shares no code with Folio. It repeats every calculation with exact fractions and says what does not come out, what points nowhere and
what was left out. It cannot tell whether a source is genuine, whether a statement is true, or whether its author agrees.
"""
import json, math, re, sys, zipfile
from decimal import Decimal, InvalidOperation, ROUND_HALF_EVEN, ROUND_HALF_UP, localcontext
from fractions import Fraction
from pathlib import Path


def number(t):
    """Whole numbers and fractions only. Anything with an exponent could ask for more memory than there is."""
    if not isinstance(t, str) or not re.fullmatch(r"-?\d{1,200}(?:/\d{1,200})?", t): raise ValueError("a number is missing or not written as a fraction")
    return Fraction(t)


def bounded(v):
    if v.numerator.bit_length() > 20_000 or v.denominator.bit_length() > 20_000: raise ValueError("the numbers grow beyond what is allowed")
    return v


def told(e):
    """The steps as they are listed, so that a reader can hold them beside the sentence."""
    if isinstance(e, str): return e[:-2] if e.endswith("/1") else e
    a = told(e["a"]); op = e["op"]
    return f"-({a})" if op == "neg" else f"({a})^{e['n']}" if op == "pow" else f"({a} {dict(add='+', sub='-', mul='*', div='/')[op]} {told(e['b'])})"


# Powers of ten and the parts of a day, beside percent. Other factors turn one unit into another that this program does not know.
KNOWN = {Fraction(10) ** n for n in range(-15, 16)} | {Fraction(60) ** n for n in (-2, -1, 1, 2)} | {Fraction(86400), Fraction(1, 86400)}


def work(e, depth=0):
    if depth > 60: raise ValueError("too deeply nested")
    if isinstance(e, str): return number(e)
    if not isinstance(e, dict): raise ValueError("an input is missing")
    a = work(e.get("a"), depth + 1); op = e.get("op")
    if op == "neg": return -a
    bounded(a)
    if op == "pow":
        n = e.get("n")
        if not isinstance(n, int) or abs(n) > 12: raise ValueError("a power outside what is allowed")
        return bounded(a ** n)
    b = work(e.get("b"), depth + 1)
    if op == "add": return bounded(a + b)
    if op == "sub": return bounded(a - b)
    if op == "mul": return bounded(a * b)
    if op == "div": return bounded(a / b)
    raise ValueError(f"an unknown step: {op}")


def rounded(v, shown):
    """Whether v is what was written, at the places that were written."""
    if not isinstance(shown, str) or not re.fullmatch(r"-?\d{1,30}(?:\.\d{1,30})?", shown): raise ValueError("what was shown is missing")
    said = Decimal(shown); places = max(0, -said.as_tuple().exponent)
    with localcontext() as c:
        c.prec = 60; mine = Decimal(v.numerator) / Decimal(v.denominator); step = Decimal(1).scaleb(-places)
        return any(mine.quantize(step, r) == said for r in (ROUND_HALF_EVEN, ROUND_HALF_UP))


def softmax(v): top = max(v); e = [math.exp(x - top) for x in v]; s = sum(e); return [x / s for x in e]


def check(m):
    wrong, open_, done = [], [], []
    if m.get("folio_reasoning") != 1: return ["This is not a reasoning file of a version this program knows."], [], []
    tables = {}
    for k in ("sources", "claims", "calculations", "figures"):
        if not isinstance(m.get(k), list) or not all(isinstance(x, dict) for x in m[k]): return [f"The list of {k} is missing or has another form."], [], []
        tables[k] = m[k]
    if not tables["claims"]: return ["There is no claim in it, so there is nothing to check."], [], []
    if not isinstance(m.get("left_out"), dict): wrong.append("It does not say what was left out.")
    names = {}
    for k, items in tables.items():
        for x in items:
            n = x.get("alias")
            if not isinstance(n, str) or not n or n in names: wrong.append(f"{k}: the name {n!r} is missing or used twice")
            names[n] = k
    for c in tables["claims"]:
        for k in ("sources", "calculations", "figures"):
            if not isinstance(c.get(k), list): wrong.append(f"{c.get('alias')} does not say which {k} it rests on"); continue
            for n in c[k]:
                if not isinstance(n, str) or names.get(n) != k: wrong.append(f"{c.get('alias')} points to {n}, which is not among the {k}")
        for r in c.get("remarks") if isinstance(c.get("remarks"), list) else []:
            if isinstance(r, dict) and r.get("kind") != "checked": open_.append(f"{c.get('alias')} {r.get('kind')}: {r.get('text')}")
    for x in tables["calculations"]:
        n = x.get("alias")
        try:
            got = work(x.get("expression")); factor = number(x.get("factor")); ok = factor > 0 and got == number(x.get("result")) and rounded(got / factor, x.get("shown"))
            # The sentence a reader sees must end with the number that was worked out, and not with another one.
            said = re.findall(r"-?\d+(?:,\d{3})*(?:\.\d+)?", str(x.get("written")).replace("\u2212", "-"))
            same = bool(said) and Decimal(said[-1].replace(",", "")) in (Decimal(x["shown"]), abs(Decimal(x["shown"])))
            line = f"{n}: {x.get('written')}   [{told(x['expression'])} = {got}" + ("" if factor == 1 else f", in units of {factor}") + "]"
            if not ok: wrong.append(line + f" (worked out: {float(got / factor) if factor else float(got):.6g})")
            elif not same: wrong.append(line + " (the sentence ends with another number)")
            elif factor not in KNOWN: open_.append(line + " rests on a change of units that this program does not know")
            else: done.append(line)
        except (ValueError, ZeroDivisionError, InvalidOperation, TypeError, KeyError, OverflowError) as e: wrong.append(f"{n}: cannot be worked out, {e}")
    for f in tables["figures"]:
        n, kind = f.get("alias"), f.get("kind")
        try:
            if kind == "graph": p = [number(t) for t in f["parts"]]; ok = len(f["points"]) > 1 and all(sum(a * number(x) ** i for i, a in enumerate(p)) == number(y) for x, y in f["points"])
            elif kind == "rates":
                ok = len(f["rows"]) > 1
                for r in f["rows"]:
                    c = r["counts"]; ok &= all(0 <= a <= t for a, t in c); t = sum(t for _, t in c); ok &= (r["together"] is None) if t == 0 else number(r["together"]) == Fraction(sum(a for a, _ in c), t)
                    ok &= (r["equal_mix"] is None) if any(t == 0 for _, t in c) else number(r["equal_mix"]) == sum(Fraction(a, t) for a, t in c) / len(c)
            elif kind == "attention": s = [float(x) for x in f["scores"]]; ok = f["size"] >= 1 and all(abs(a - b) < 1e-9 for a, b in list(zip(softmax(s), f["undivided"])) + list(zip(softmax([x / math.sqrt(f["size"]) for x in s]), f["divided"]))) and len(s) == len(f["divided"]) == len(f["undivided"])
            else: wrong.append(f"{n}: an unknown kind of figure"); continue
            (done if ok else wrong).append(f"{n}: {f.get('given')}")
        except (KeyError, ValueError, TypeError, ZeroDivisionError, OverflowError) as e: wrong.append(f"{n}: cannot be worked out, {e!r}")
    for s in tables["sources"]:
        if s.get("quote") is None: open_.append(f"{s.get('alias')}: the words of this source are not included ({s.get('citation')})")
    left = m.get("left_out") or {}
    if left.get("sections"): open_.append(f"{left['sections']} other sections were left out")
    return wrong, open_, done


def main(path):
    p = Path(path)
    try:
        if p.is_dir(): raw = (p / "manifest.json").read_bytes()
        else:
            with zipfile.ZipFile(p) as z:
                if [i.filename for i in z.infolist()].count("manifest.json") != 1: raise ValueError("it needs exactly one list")
                with z.open("manifest.json") as f: raw = f.read(5_000_001)
        if len(raw) > 5_000_000: raise ValueError("the list is too large")
        m = json.loads(raw)
        if not isinstance(m, dict): raise ValueError("the list has another form")
    except (OSError, KeyError, ValueError, RecursionError, RuntimeError, NotImplementedError, zipfile.BadZipFile) as e: print(f"This cannot be read: {e}"); return 2
    try: wrong, open_, done = check(m)
    except (RecursionError, AttributeError, TypeError) as e: print(f"This cannot be checked: {e!r}"); return 2
    for title, items in (("Comes out", done), ("Does not come out", wrong), ("Not checked here", open_)):
        if items: print(title); [print("  " + i) for i in items]
    print("Checked: the arithmetic and that every name leads somewhere. Not checked: whether the sources are genuine or the statements true.")
    return 1 if wrong else 0


if __name__ == "__main__":
    if len(sys.argv) != 2: print(__doc__); sys.exit(2)
    sys.exit(main(sys.argv[1]))
