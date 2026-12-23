#!/usr/bin/env python3
"""Finds calls in the shared code that Android 10 does not have.

core is an ordinary JVM library, so neither the compiler nor Android lint says when it calls a Java method that came with a later Android. Such a call
passes every test on a computer and stops the app on an older tablet.

    scripts/check-android-api.py [folder of classes ...]      default: core/build/classes/kotlin/main

Needs JAVA_HOME and ANDROID_HOME. Prints each call with the Android version that has it, and ends with 1 if there is one.
"""
import glob, os, re, subprocess, sys
import xml.etree.ElementTree as ET

MIN = 29
here = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
folders = sys.argv[1:] or [os.path.join(here, 'core/build/classes/kotlin/main')]
tables = sorted(glob.glob(os.path.join(os.environ['ANDROID_HOME'], 'platforms/*/data/api-versions.xml')))
if not tables: sys.exit('No api-versions.xml in the Android SDK.')
classes = {c.get('name'): c for c in ET.parse(tables[-1]).getroot().findall('class')}
since = lambda e, up: int(float(e.get('since') or up))
# Written into the app by the Android build where the device does not have them.
backported = re.compile(r'^java/util/(List|Set|Map|Map\$Entry)\.(of|ofEntries|entry|copyOf):|^java/util/Objects\.(requireNonNullElse|requireNonNullElseGet|checkIndex|checkFromToIndex|checkFromIndexSize):'
                        r'|^java/lang/(Math|StrictMath|Integer|Long|Short|Byte|Character|Boolean|Float|Double)\.')

# Declared in a class that is not public, so the table leaves them out. Android has had them from the start.
builder = re.compile(r'^(setCharAt|substring|subSequence|charAt|length|setLength|capacity|ensureCapacity|trimToSize|codePointAt|codePointBefore|codePointCount|getChars)\(')

def version(name, member):
    """The first Android version where [name] has [member], through what it extends; None where the table does not say."""
    c = classes.get(name)
    if c is None: return None
    if name in ('java/lang/StringBuilder', 'java/lang/StringBuffer') and builder.match(member): return 1
    own = since(c, 1); found = [max(own, since(m, own)) for m in c if m.tag in ('method', 'field') and m.get('name') == member]
    for up in c:
        if up.tag in ('extends', 'implements'):
            v = version(up.get('name'), member)
            if v is not None: found.append(max(own, since(up, own), v))
    return min(found) if found else None

files = [f for d in folders for f in glob.glob(os.path.join(d, '**/*.class'), recursive=True)]
if not files: sys.exit('No classes in ' + ', '.join(folders) + '. Build first.')
javap = os.path.join(os.environ['JAVA_HOME'], 'bin/javap'); calls = {}
for i in range(0, len(files), 400):
    out = subprocess.run([javap, '-c', '-p', *files[i:i + 400]], capture_output=True, text=True, check=True).stdout; at = ''
    for line in out.splitlines():
        if line and not line[0].isspace() and '{' in line: at = line.split('{')[0].strip()[:110]; me = re.search(r'(?:class|interface) (\S+)', line)
        m = re.search(r'// (?:Interface)?(?:Method|Field) (javax?/[^.]+)\.("?[^:]+"?):(\S+)', line)
        if m: calls.setdefault((m[1], m[2].strip('"') + (m[3] if '(' in m[3] else '')), me[1] if me else at)
        n = re.search(r'// class (javax?/\S+)$', line)
        if n: calls.setdefault((n[1], ''), me[1] if me else at)
bad = []; unknown = []
for (c, member), at in sorted(calls.items()):
    if backported.match(f'{c}.{member.replace("(", ":", 1)}'): continue
    v = version(c, member) if member else (since(classes[c], 1) if c in classes else None)
    if v is None: unknown.append((c, member, at))
    elif v > MIN: bad.append(f'{c}.{member} needs Android API {v}: {at}')
    # Not in the table at all: a class or method Android never had.
for c, member, at in unknown: bad.append(f'{c}.{member} is not in Android: {at}')
print('\n'.join(bad)); print(f'{len(files)} classes, {len(calls)} Java calls, {len(bad)} that Android {MIN} does not have')
sys.exit(1 if bad else 0)
