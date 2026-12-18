"""Reads a Portable Markdown export the way a colleague without Folio would.

Standard library only. It never imports Folio code: it parses the Markdown text itself and checks
that every numbered citation marker in the body resolves to exactly one entry in the reference
list, that every entry is cited, and that nothing internal or local is left behind.

Usage: python3 -I scripts/check-portable-markdown.py FILE [--expect N=TEXT ...]
  --expect N=TEXT   entry N must contain TEXT (checks the citation points at the right source)
Exit status 0 when every check passes.
"""
import re
import sys


def strip_code(text):
    """Blank out fenced blocks and inline code spans, keeping offsets."""
    out = list(text)
    lines = text.split("\n")
    pos = 0
    fence = None
    start = 0
    for line in lines:
        body = line.lstrip(" ")
        indent = len(line) - len(body)
        if fence is None:
            m = re.match(r"(`{3,}|~{3,})", body)
            if indent <= 3 and m and not (m.group(1)[0] == "`" and "`" in body[len(m.group(1)):]):
                fence = m.group(1)
                start = pos
        elif indent <= 3 and body.startswith(fence) and set(body.rstrip()) == {fence[0]}:
            for i in range(start, pos + len(line)):
                if out[i] != "\n":
                    out[i] = " "
            fence = None
        pos += len(line) + 1
    if fence is not None:
        for i in range(start, len(text)):
            if out[i] != "\n":
                out[i] = " "
    blanked = "".join(out)
    for m in re.finditer(r"(?<!\\)(`+)(?!`)(.+?)(?<!`)\1(?!`)", blanked, re.S):
        for i in range(m.start(), m.end()):
            if out[i] != "\n":
                out[i] = " "
    return "".join(out)


def main(argv):
    if not argv:
        raise SystemExit(__doc__)
    path = argv[0]
    expect = {}
    args = argv[1:]
    while args:
        flag = args.pop(0)
        if flag != "--expect" or not args:
            raise SystemExit("Unknown argument: " + flag)
        number, _, needle = args.pop(0).partition("=")
        expect[int(number)] = needle
    with open(path, encoding="utf-8") as handle:
        text = handle.read()
    problems = []
    prose = strip_code(text)

    headings = [m for m in re.finditer(r"(?m)^## References[ \t]*$", prose)]
    if headings:
        split = headings[-1].start()
        body, tail = prose[:split], prose[headings[-1].end():]
    else:
        body, tail = prose, ""

    entries = {}
    for m in re.finditer(r"(?m)^(\d+)\. (.+)$", tail):
        number = int(m.group(1))
        if number in entries:
            problems.append("Reference %d appears twice" % number)
        entries[number] = m.group(2)
    if sorted(entries) != list(range(1, len(entries) + 1)):
        problems.append("References are not numbered 1..%d: %s" % (len(entries), sorted(entries)))

    # A marker is [N] or [N, p. LABEL]; an escaped \[ still displays as a marker.
    markers = list(re.finditer(r"\\?\[(\d+)(?:, p\. ((?:\\.|[^\]\\])+))?\]", body))
    cited = set()
    for m in markers:
        number = int(m.group(1))
        matches = [n for n in entries if n == number]
        if len(matches) != 1:
            problems.append("Citation %r at offset %d resolves to %d references" % (m.group(0), m.start(), len(matches)))
        cited.add(number)
        after = body[m.end():m.end() + 1]
        if after in ("(", "[") and not m.group(0).startswith("\\"):
            problems.append("Citation %r would render as a link" % m.group(0))
    for number in entries:
        if number not in cited:
            problems.append("Reference %d is never cited" % number)
    for number, needle in expect.items():
        if needle not in entries.get(number, ""):
            problems.append("Reference %d does not contain %r" % (number, needle))

    if "folio://" in prose:
        problems.append("A Folio link remains outside code")
    for pattern in (r"\]\(\s*<?file:", r"\]\(\s*<?content:", r"/storage/emulated/", r"\]\(\s*/"):
        if re.search(pattern, prose):
            problems.append("Local path or file link remains: " + pattern)
    if re.search(r"(?m)^\d+\. .*\]\(", tail):
        problems.append("A reference entry contains a Markdown link with a target")

    print("%d citation markers, %d references, %d distinct sources cited" % (len(markers), len(entries), len(cited)))
    for number in sorted(entries):
        uses = sum(1 for m in markers if int(m.group(1)) == number)
        print("  [%d] x%d  %s" % (number, uses, entries[number]))
    if problems:
        for problem in problems:
            print("FAIL " + problem)
        return 1
    print("PASS every citation resolves to exactly one reference")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
