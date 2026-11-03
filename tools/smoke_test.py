#!/usr/bin/env python3
"""End-to-end smoke test: runs the real server and talks to it with real ssh clients.

Needs Linux, ssh, ssh-keygen and libssh. Usage: tools/smoke_test.py [path-to-sshc.kexe]
Run ./gradlew linkDebugExecutableNative first. Touches nothing outside a temporary directory.
"""
import ctypes as C, fcntl, os, re, signal, socket, subprocess, sys, tempfile, time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BIN = os.path.abspath(sys.argv[1]) if len(sys.argv) > 1 else f"{ROOT}/build/bin/native/debugExecutable/sshc.kexe"
failures = []


def check(name, ok, detail=""):
    print(f"{'ok  ' if ok else 'FAIL'} {name}{'' if ok else f'  -> {detail!r}'}")
    if not ok:
        failures.append(name)


def nonblocking(f):
    fcntl.fcntl(f, fcntl.F_SETFL, fcntl.fcntl(f, fcntl.F_GETFL) | os.O_NONBLOCK)


def read(p):
    try:
        return p.stdout.read() or b""
    except (OSError, ValueError):
        return b""


def plain(data):
    return re.sub(rb"\x1b\[[0-9;]*[A-Za-z]|\r", b"", data).decode(errors="replace")


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class Server:
    def __init__(self, port, hostkey="hostkey"):
        self.proc = subprocess.Popen([BIN, str(port), hostkey], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        self.stdout = self.proc.stdout
        nonblocking(self.stdout)
        self.port = port
        time.sleep(0.5)

    def log(self):
        return read(self.proc)

    def stop(self):
        self.proc.send_signal(signal.SIGTERM)
        return self.proc.wait(5)

    def tcp(self, source="127.0.0.1"):
        s = socket.socket()
        s.settimeout(2)
        s.bind((source, 0))
        s.connect(("127.0.0.1", self.port))
        return s

    def client(self, user, key="key_a", source="127.0.0.1"):
        p = subprocess.Popen(
            ["ssh", "-F", "/dev/null", "-tt", "-e", "~", "-b", source, "-i", key, "-p", str(self.port),
             "-o", "StrictHostKeyChecking=no", "-o", "UserKnownHostsFile=/dev/null", "-o", "LogLevel=ERROR",
             "-o", "IdentitiesOnly=yes", "-o", "ConnectTimeout=5", "-l", user, "127.0.0.1"],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, bufsize=0)
        nonblocking(p.stdout)
        started.append(p)
        wait_for(p, b"Welcome")
        return p


started = []


def wait_for(p, text, timeout=3):
    """Everything read until text shows up, or until the timeout."""
    out, end = b"", time.time() + timeout
    while text not in out and time.time() < end:
        out += read(p)
        time.sleep(0.01)
    return out


def send(p, data):
    p.stdin.write(data)
    p.stdin.flush()


def test_startup(port):
    with socket.socket() as busy:
        busy.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        busy.bind(("0.0.0.0", port))
        busy.listen()
        r = subprocess.run([BIN, str(port), "hostkey"], capture_output=True, timeout=5)
        check("busy port exits with 1", r.returncode == 1, r)
    r = subprocess.run([BIN, str(port), "no-such-key"], capture_output=True, timeout=5)
    check("missing host key exits with 1", r.returncode == 1, r)
    r = subprocess.run([BIN, "1", "2", "3"], capture_output=True, timeout=5)
    check("too many arguments exits with 2", r.returncode == 2, r)


def test_chat(srv):
    bob, alice = srv.client("bob", "key_b"), srv.client("alice", source="127.0.0.2")
    check("join is announced with the fingerprint", re.search(r"alice \(\S{8}\) joined", plain(wait_for(bob, b"joined"))))
    send(alice, "szia árvíz 😀\r".encode())
    check("message arrives intact", "alice: szia árvíz 😀" in plain(wait_for(bob, "😀".encode())))
    read(alice)

    send(alice, b"\xc3")
    time.sleep(0.1)
    send(alice, b"\xa1\r")
    check("character split across reads survives", "alice: á" in plain(wait_for(bob, "á".encode())))
    send(alice, b"\x1b[Aarrow\r")
    out = plain(wait_for(bob, b"arrow"))
    check("arrow keys leave no trace", "alice: arrow" in out, out)

    time.sleep(0.2)
    read(alice), read(bob)
    send(alice, b"/foo secret\r/nick\r/help\r")
    out = plain(wait_for(alice, b"slash"))
    check("unknown command answers the sender", "unknown command /foo" in out and "usage: /nick" in out, out)
    check("commands stay private", read(bob) == b"")

    send(alice, b"/nick bob\r")
    check("a taken nick is refused", "is taken" in plain(wait_for(alice, b"taken")))
    second = srv.client("BOB", source="127.0.0.3")
    check("a taken nick gets a suffix on join", b"BOB-2" in wait_for(bob, b"BOB-2"))
    send(second, b"\x03")
    wait_for(bob, b"left")

    read(bob)
    time.sleep(8)  # refill the message limit
    send(alice, b"".join(b"flood%d\r" % i for i in range(30)))
    time.sleep(0.5)
    seen = plain(read(bob)).count("flood")
    check("message flood is limited", seen == 8, seen)
    return bob


def test_exits(srv, bob):
    for i, (name, data) in enumerate([("/quit", b"/quit\r"), ("Ctrl-C", b"\x03"), ("Ctrl-D", b"half\x04")]):
        read(bob)
        c = srv.client(f"q{i}", source=f"127.0.1.{i + 1}")
        wait_for(bob, b"joined")
        send(c, data)
        rc = c.wait(4)
        out = plain(read(c))
        check(f"{name}: ssh exits with 0, no error", rc == 0 and "remote host" not in out and "Broken" not in out, (rc, out))
        check(f"{name}: others see the departure", "left" in plain(wait_for(bob, b"left")))
    for i, (name, stop) in enumerate([("kill -9", lambda c: c.kill()), ("hangup", lambda c: c.send_signal(signal.SIGHUP))]):
        read(bob)
        c = srv.client("ghost", source=f"127.0.2.{i + 1}")
        wait_for(bob, b"joined")
        stop(c)
        check(f"{name}: no ghost stays behind", "left" in plain(wait_for(bob, b"left")))
    send(bob, b"\r")


def test_hostile(srv, bob):
    read(bob)
    stalled = [srv.tcp("127.0.3.1") for _ in range(3)]
    t = time.time()
    c = srv.client("late", source="127.0.3.2")
    check("stalled connections don't block logins", time.time() - t < 2)
    c.kill(), c.wait()
    for s in stalled:
        s.close()

    held = [srv.tcp("127.0.3.3") for _ in range(16)]
    extra = srv.tcp("127.0.3.3")
    time.sleep(0.3)
    check("connections per IP are capped", b"Reject;127.0.3.3" in srv.log())
    for s in held + [extra]:
        s.close()

    read(bob)
    lib = C.CDLL("libssh.so.4")
    ptr = C.c_void_p
    lib.ssh_new.restype = ptr
    lib.ssh_channel_new.restype = ptr
    session = ptr(lib.ssh_new())
    lib.ssh_options_set(session, 0, b"127.0.0.1")
    port = C.c_int(srv.port)
    lib.ssh_options_set(session, 1, C.byref(port))
    lib.ssh_options_set(session, 4, b"\x1b[2J\x1b]0;PWNED\x07evil\r\n* fake")
    check("libssh client connects", lib.ssh_connect(session) == 0)
    key = ptr()
    lib.ssh_pki_import_privkey_file(b"key_a", None, None, None, C.byref(key))
    lib.ssh_userauth_publickey(session, None, key)
    channel = ptr(lib.ssh_channel_new(session))
    lib.ssh_channel_open_session(channel)
    lib.ssh_channel_request_pty(channel)
    lib.ssh_channel_request_shell(channel)
    out = wait_for(bob, b"joined")
    check("control characters in a username are removed", b"\x1b[2J" not in out and b"\x07" not in out and b"joined" in out, out)
    log = srv.log()
    check("control characters don't reach the log", b"\x1b[2J" not in log, log)

    # This client never reads: everything it hasn't received must wait, in order, not get lost.
    senders = [srv.client(f"s{i}", source=f"127.0.4.{i + 1}") for i in range(12)]
    time.sleep(0.5)
    wanted = []
    for i, s in enumerate(senders):
        for m in range(8):
            wanted.append(f"<{i}.{m}>")
            send(s, (wanted[-1] + "P" * 950 + "\r").encode())
    time.sleep(1)
    buffer = C.create_string_buffer(65536)
    received, idle = b"", 0
    while idle < 30:
        n = lib.ssh_channel_read_nonblocking(channel, buffer, 65536, 0)
        received, idle = (received + buffer.raw[:n], 0) if n > 0 else (received, idle + 1)
        time.sleep(0.02)
    lost = [w for w in wanted if w.encode() not in received]
    check("a client that reads late loses nothing", not lost, f"{len(lost)}/{len(wanted)} lost")
    for s in senders:
        s.kill(), s.wait()


def test_shutdown(srv, bob):
    stalled = srv.tcp("127.0.5.1")
    read(bob)
    check("shutdown exits with 0", srv.stop() == 0)
    check("users are told about the shutdown", "shutting down" in plain(wait_for(bob, b"shutting")))
    check("the log says it stopped", b"Server stopped" in srv.log())
    stalled.close()


def test_closed_stdout(port):
    r, w = os.pipe()
    p = subprocess.Popen([BIN, str(port), "hostkey"], stdout=w, stderr=subprocess.DEVNULL)
    os.close(w)
    time.sleep(0.4)
    os.close(r)
    for _ in range(3):
        socket.create_connection(("127.0.0.1", port)).close()
        time.sleep(0.2)
    check("a closed stdout doesn't stop the server", p.poll() is None, p.poll())
    p.send_signal(signal.SIGTERM)
    check("...and it still shuts down cleanly", p.wait(5) == 0)


def main():
    with tempfile.TemporaryDirectory() as tmp:
        os.chdir(tmp)
        for name in ("hostkey", "key_a", "key_b"):
            subprocess.run(["ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", name], check=True)
        port = free_port()
        try:
            test_startup(port)
            srv = Server(port)
            bob = test_chat(srv)
            test_exits(srv, bob)
            test_hostile(srv, bob)
            test_shutdown(srv, bob)
            test_closed_stdout(port)
        finally:
            for p in started:
                if p.poll() is None:
                    p.kill()
    print(f"\n{'FAILED: ' + ', '.join(failures) if failures else 'all passed'}")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
