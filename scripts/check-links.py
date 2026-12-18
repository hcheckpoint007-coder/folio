#!/usr/bin/env python3
"""Every relative link and image in the Markdown files must point at a file in the repository,
and every #anchor at a heading that exists. Web links are not fetched: that would make the check
depend on the network and on other people's servers."""
import os, re, subprocess, sys, unicodedata

root = subprocess.check_output(['git', 'rev-parse', '--show-toplevel'], text=True).strip()
files = [f for f in subprocess.check_output(['git', 'ls-files', '-co', '--exclude-standard', '*.md'], text=True, cwd=root).splitlines()]
link = re.compile(r'!?\[[^\]]*\]\(\s*<?([^)\s>]+)>?(?:\s+"[^"]*")?\s*\)')
fence = re.compile(r'^(```|~~~)')

def anchors(path):
    found, fenced = set(), False
    for line in open(path, encoding='utf-8'):
        if fence.match(line.strip()): fenced = not fenced
        if fenced or not line.startswith('#'): continue
        text = re.sub(r'[`*_]|\[([^\]]*)\]\([^)]*\)', r'\1', line.lstrip('#').strip()).lower()
        slug = ''.join(c for c in text if c.isalnum() or c in ' -_' or unicodedata.category(c).startswith('L')).replace(' ', '-')
        n, base = 0, slug
        while slug in found: n += 1; slug = f'{base}-{n}'
        found.add(slug)
    return found

bad = []
for name in files:
    path = os.path.join(root, name)
    if not os.path.exists(path): continue
    fenced = False
    for number, line in enumerate(open(path, encoding='utf-8'), 1):
        if fence.match(line.strip()): fenced = not fenced
        if fenced: continue
        for target in link.findall(re.sub(r'`[^`]*`', '', line)):
            if re.match(r'^[a-z][a-z0-9+.-]*:', target, re.I): continue
            file, _, anchor = target.partition('#')
            dest = path if not file else os.path.normpath(os.path.join(os.path.dirname(path), file))
            if not dest.startswith(root) or not os.path.exists(dest): bad.append(f'{name}:{number}: {target} does not exist'); continue
            if anchor and dest.endswith('.md') and anchor.lower() not in anchors(dest): bad.append(f'{name}:{number}: no heading for #{anchor} in {os.path.relpath(dest, root)}')
for line in bad: print(line)
print(f'{len(files)} Markdown files, {len(bad)} broken links')
sys.exit(1 if bad else 0)
