# -*- coding: utf-8 -*-
"""通过 telnet (23) 在音箱上以 root 执行命令，例：python telnet_cmd.py "uname -a" "cat /proc/cpuinfo" """
import socket
import sys
import time

HOST = sys.argv[1] if len(sys.argv) > 2 else "192.168.10.5"
CMDS = sys.argv[2:] if len(sys.argv) > 2 else sys.argv[1:]


def run(cmds):
    s = socket.socket()
    s.settimeout(5)
    s.connect((HOST, 23))
    time.sleep(0.3)

    def recv_until(marker, t=3.0):
        s.settimeout(0.3)
        buf = b""
        end = time.time() + t
        while time.time() < end:
            try:
                d = s.recv(8192)
                if not d:
                    break
                buf += d
                if marker in buf:
                    break
            except socket.timeout:
                continue
        return buf

    recv_until(b"login: ")
    s.sendall(b"root\n")
    recv_until(b"# ")
    for c in cmds:
        s.sendall(c.encode() + b"\n")
        time.sleep(0.4)
        s.sendall(b"echo __END__\n")
        data = recv_until(b"__END__", 5.0)
        print("=== " + c)
        print(data.decode("utf-8", "replace"))
    s.close()


if __name__ == "__main__":
    run(CMDS)
