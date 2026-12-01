#!/usr/bin/python3
"""
Stand-in for nginx / lighttpd in lifecycle tests. Reads the port and pid file
from the configuration the app generated, and its behaviour from
<dir of this file>/fake-control.json:
  {"mode": "ok" | "config_invalid" | "exit_immediately" | "no_listen" | "crash_after" | "ignore_term",
   "seconds": 1, "workers": 2}
"""
import json, os, re, signal, socket, sys, threading, time

here = os.path.dirname(os.path.abspath(__file__))
try:
    ctl = json.load(open(os.path.join(here, "fake-control.json")))
except Exception:
    ctl = {}
mode = ctl.get("mode", "ok")
args = sys.argv[1:]

def arg(flag):
    return args[args.index(flag) + 1] if flag in args else None

conf = arg("-c") or arg("-f")
text = open(conf).read()
base = os.path.dirname(conf)
for inc in ("managed/default-site.conf", "managed.conf"):
    p = os.path.join(base, inc)
    if os.path.exists(p):
        text += "\n" + open(p).read()

if "-t" in args or "-tt" in args:
    if mode == "config_invalid":
        print('nginx: [emerg] unknown directive "bogus" in ' + conf + ':1')
        sys.exit(1)
    print("syntax is ok")
    sys.exit(0)

if mode == "exit_immediately":
    print("[emerg] bind() to 0.0.0.0:8080 failed (98: Address already in use)", flush=True)
    sys.exit(1)

m = re.search(r"listen\s+([\d.]+):(\d+);", text) or re.search(r'server\.port\s*=\s*(\d+)', text)
if m and m.re.pattern.startswith("listen"):
    host, port = m.group(1), int(m.group(2))
else:
    host, port = "127.0.0.1", int(m.group(1))
pidm = re.search(r"^pid\s+(\S+);", text, re.M) or re.search(r'server\.pid-file\s*=\s*"([^"]+)"', text)
if pidm:
    open(pidm.group(1), "w").write(str(os.getpid()))

if mode == "ignore_term":
    signal.signal(signal.SIGTERM, signal.SIG_IGN)

for _ in range(int(ctl.get("workers", 0))):
    if os.fork() == 0:  # worker: just sleeps, like an idle nginx worker
        signal.signal(signal.SIGTERM, signal.SIG_DFL)
        while True:
            time.sleep(1)

if mode == "no_listen":
    while True:
        time.sleep(1)

srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
srv.bind(("127.0.0.1" if host == "0.0.0.0" else host, port))
srv.listen(16)
print("fake server listening on %s:%d" % (host, port), flush=True)

if mode == "crash_after":
    def die():
        time.sleep(float(ctl.get("seconds", 1)))
        print("[crit] simulated crash", flush=True)
        os._exit(3)
    threading.Thread(target=die, daemon=True).start()

while True:
    c, _ = srv.accept()
    try:
        c.recv(1024)
        c.sendall(b"HTTP/1.1 200 OK\r\nServer: fake\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok")
    finally:
        c.close()
