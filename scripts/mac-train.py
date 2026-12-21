"""Run one short library session and keep the classes it loaded. Synthetic notes only."""
import json, os, struct, subprocess, sys
home, profile = sys.argv[1:3]
# Jars are named relative to the library folder, and the session runs from inside it. The archive then records
# "lib/x.jar", so it is checked against the jars beside it wherever the app is put, and never against this build folder.
home, profile = os.path.abspath(home), os.path.abspath(profile)
jars = sorted((os.path.join("lib", n) for n in os.listdir(os.path.join(home, "lib")) if n.endswith(".jar")), key=lambda p: p.encode())
flags = ["-XX:+DisplayVMOutputToStderr", "-Xlog:disable", "-Xlog:all=warning:stderr", "-XX:+UseSerialGC", "-Xms32m", "-Xmx1400m", "-XX:TieredStopAtLevel=1", "-Djava.awt.headless=true", "-Dapple.awt.UIElement=true", "-Djna.nosys=false"]
p = subprocess.Popen([os.path.join(home, "runtime/bin/java"), *flags, "-XX:ArchiveClassesAtExit=folio.jsa", "-cp", ":".join(jars),
    "studio.folio.desktop.HelperKt", "--profile", profile], stdin=subprocess.PIPE, stdout=subprocess.PIPE, cwd=home)
def read():
    head = p.stdout.read(4)
    if len(head) < 4: sys.exit("The library ended early")
    return json.loads(p.stdout.read(struct.unpack(">I", head)[0]))
number = 0
def call(op, **params):
    global number
    number += 1
    body = json.dumps({"v": 1, "id": number, "op": op, "p": params}).encode()
    p.stdin.write(struct.pack(">I", len(body)) + body); p.stdin.flush()
    while True:
        m = read()
        if m.get("id") == number and "ok" in m:
            if not m["ok"]: sys.exit(f"{op}: {m.get('error')}")
            return m.get("r")
call("hello", version=1)
items = call("sample")["items"]
for n in items:
    d = call("open", id=n["id"]); call("links", id=n["id"]); call("ink", id=n["id"], page=0); call("history", id=n["id"])
note = call("create", kind="NOTE", title="Training", text="One", project="Inbox", tags=[], localOnly=False)
d = call("edit", id=note["id"], token=note["token"], patch={"text": "One two three"})
call("edit", id=note["id"], token=d["token"], patch={"title": "Trained"})
call("search", q="two"); call("math", source="x^2", size=17, display=False); call("sync")
p.stdin.close(); sys.exit(p.wait())
