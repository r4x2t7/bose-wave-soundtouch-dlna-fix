# -*- coding: utf-8 -*-
"""上传第一阶段 Update.stu 到音箱 17008/update.html（multipart 字段名必须为 filename）"""
import http.client
import os
import sys
import time
import uuid

HOST = sys.argv[2] if len(sys.argv) > 2 else "192.168.10.5"
PORT = 17008
STU = sys.argv[1]

boundary = "----BosePatch" + uuid.uuid4().hex[:12]
payload = open(STU, "rb").read()
fname = os.path.basename(STU)
head = (
    f"--{boundary}\r\n"
    f'Content-Disposition: form-data; name="filename"; filename="{fname}"\r\n'
    "Content-Type: application/octet-stream\r\n\r\n"
).encode()
tail = f"\r\n--{boundary}--\r\n".encode()
body = head + payload + tail

c = http.client.HTTPConnection(HOST, PORT, timeout=300)
c.putrequest("POST", "/update.html")
c.putheader("Content-Type", f"multipart/form-data; boundary={boundary}")
c.putheader("Content-Length", str(len(body)))
c.endheaders()
t0 = time.time()
for i in range(0, len(body), 262144):
    c.send(body[i:i + 262144])
    if (i // 262144) % 20 == 0:
        print(f"{(i + 262144) / len(body) * 100:.1f}%  {time.time() - t0:.1f}s", flush=True)
r = c.getresponse()
print("HTTP", r.status, r.read()[:200])
c.close()
print("设备会自动重启，等待约 2 分钟后 telnet 23 即可登录 root（空密码）。")
