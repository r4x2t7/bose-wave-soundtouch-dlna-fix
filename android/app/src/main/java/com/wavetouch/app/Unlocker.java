package com.wavetouch.app;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32;

public class Unlocker {
    public interface Cb {
        void log(String s);
        void progress(int pct);
        void state(String s);
    }

    private static final int STU_SIZE = 95118823;
    private static final int UBI_SZ = 0x4780000;

    // 3 段预压缩 UBIFS 节点的偏移与长度（相对 ubi.img 起点）
    private static final int[] NODE_OFFSETS = {55687136, 24881064, 24931456};
    private static final int[] NODE_LENS = {328, 2368, 2788};

    public static byte[] readAsset(Context ctx, String name) throws Exception {
        InputStream in = ctx.getAssets().open(name);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toByteArray();
    }

    public static byte[] applyNodes(byte[] ubi, byte[] nodes, boolean allThree) {
        byte[] out = ubi.clone();
        int pSrc = 0;
        for (int i = 0; i < 3; i++) {
            boolean use = allThree || i == 0;
            if (use) {
                int off = NODE_OFFSETS[i], len = NODE_LENS[i];
                System.arraycopy(nodes, pSrc, out, off, len);
            }
            pSrc += NODE_LENS[i];
        }
        return out;
    }

    public static byte[] buildStage1Stu(byte[] officialStu, byte[] nodes) {
        int ubiOff = findUbiBlock(officialStu);
        byte[] ubi = Arrays.copyOfRange(officialStu, ubiOff + 0x124, ubiOff + 0x124 + UBI_SZ);
        ubi = applyNodes(ubi, nodes, false);
        byte[] out = officialStu.clone();
        System.arraycopy(ubi, 0, out, ubiOff + 0x124, UBI_SZ);
        byte[] ver = "7.2.38.19576.1125107".getBytes();
        System.arraycopy(ver, 0, out, ubiOff + 0x94, ver.length);
        putBe32(out, ubiOff + 0x118, crc32(Arrays.copyOfRange(out, ubiOff + 0x124, ubiOff + 0x124 + UBI_SZ)));
        putBe32(out, ubiOff + 0x120, crc32(Arrays.copyOfRange(out, ubiOff, ubiOff + 0x120)));
        putBe32(out, 0x10, crc32(Arrays.copyOfRange(out, 0, 0x10)));
        return out;
    }

    private static int findUbiBlock(byte[] stu) {
        int off = 0x14;
        while (off + 0x124 < stu.length) {
            int n = 0;
            while (n < 32 && stu[off + 4 + n] != 0) n++;
            String name = new String(stu, off + 4, n);
            if ("ubi.img".equals(name)) return off;
            off += 0x124 + getBe32(stu, off + 0x84);
        }
        throw new RuntimeException("STU 中找不到 ubi.img");
    }

    private static int getBe32(byte[] b, int o) {
        return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    private static void putBe32(byte[] b, int o, long v) {
        b[o] = (byte) ((v >>> 24) & 0xFF);
        b[o + 1] = (byte) ((v >>> 16) & 0xFF);
        b[o + 2] = (byte) ((v >>> 8) & 0xFF);
        b[o + 3] = (byte) (v & 0xFF);
    }

    private static long crc32(byte[] b) {
        CRC32 c = new CRC32();
        c.update(b);
        return c.getValue();
    }

    // 官方固件自动下载（GitHub Releases 优先，archive.org 备用）
    public static byte[] fetchOfficialStu(Context ctx, Cb cb) throws Exception {
        File cache = new File(ctx.getFilesDir(), "official_7.2.21_Update.stu");
        if (cache.exists() && cache.length() == STU_SIZE) {
            cb.log("使用已缓存的官方 7.2.21 Update.stu");
            return readAll(new FileInputStream(cache));
        }
        String[] urls = {
            "https://github.com/r4x2t7/bose-wave-soundtouch-dlna-fix/releases/download/v1.4.0/Firmware_7.2.21_Official_STU.zip",
            "https://archive.org/download/bose-soundtouch-software-and-firmware/Firmware/2013-2015_No_Bluetooth/Airplay-1_Wave_SoundTouch/Airplay-1_WST_07.02.21.zip"
        };
        Exception last = null;
        for (String u : urls) {
            try {
                cb.log("正在下载固件：" + (u.contains("github") ? "GitHub Release 镜像（国内推荐）" : "archive.org"));
                File tmp = new File(ctx.getFilesDir(), "fw_dl.zip");
                downloadToFile(u, tmp, cb);
                cb.log("解压 Update.stu...");
                java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(new BufferedInputStream(new FileInputStream(tmp)));
                java.util.zip.ZipEntry ze;
                while ((ze = zis.getNextEntry()) != null) {
                    if (ze.getName().endsWith("Update.stu")) {
                        byte[] data = readAll(zis);
                        if (data.length != STU_SIZE) throw new RuntimeException("Update.stu 大小不对");
                        FileOutputStream fos = new FileOutputStream(cache);
                        fos.write(data); fos.close();
                        zis.close();
                        tmp.delete();
                        return data;
                    }
                }
                zis.close();
            } catch (Exception e) {
                last = e;
                cb.log("该源下载失败：" + e.getMessage() + "，尝试下一个源...");
            }
        }
        throw new RuntimeException("固件自动下载失败（可手动选择本地 Update.stu）：" + (last != null ? last.getMessage() : ""));
    }

    private static void downloadToFile(String urlStr, File dst, Cb cb) throws Exception {
        URL u = new URL(urlStr);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0");
        if (c.getResponseCode() >= 400) throw new RuntimeException("HTTP " + c.getResponseCode());
        InputStream in = c.getInputStream();
        FileOutputStream out = new FileOutputStream(dst);
        byte[] buf = new byte[65536];
        int n; long total = 0;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            total += n;
            cb.progress((int) Math.min(95, total * 95 / 66567747L));
        }
        out.close(); in.close(); c.disconnect();
        if (dst.length() < 65000000) throw new RuntimeException("下载不完整: " + dst.length());
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    // ---------------- Stage 1 ----------------

    public static void stage1(Context ctx, String host, Cb cb) throws Exception {
        byte[] nodes = readAsset(ctx, "nodes.bin");
        cb.log("阶段 1：检查是否已有 telnet...");
        if (tcpOpen(host, 23, 1500)) {
            String id = telnetCmd(host, "id");
            if (id.contains("uid=0")) {
                cb.log("已有 root telnet，阶段 1 已完成，可直接做阶段 2。");
                cb.progress(100);
                return;
            }
        }

        File local = new File(ctx.getFilesDir(), "stage1_update.stu");
        if (!(local.exists() && local.length() == STU_SIZE)) {
            byte[] official = fetchOfficialStu(ctx, cb);
            cb.log("正在注入 telnet 补丁并重新计算 STU CRC...");
            byte[] patched = buildStage1Stu(official, nodes);
            local = new File(ctx.getFilesDir(), "stage1_update.stu");
            FileOutputStream fos = new FileOutputStream(local);
            fos.write(patched); fos.close();
        }
        File stu = local;

        cb.log("上传到音箱 17008（约 2~4 分钟，请勿退出或断网）...");
        try {
            Socket s = new Socket(host, 17000);
            s.setSoTimeout(3000);
            s.getOutputStream().write("swupdate abort\n".getBytes());
            Thread.sleep(500); s.close();
        } catch (Exception ignored) {}

        uploadFile(host, stu, cb);
        cb.log("上传完毕，音箱开始刷写并重启，等待 23 端口上线（最长 8 分钟）...");
        boolean back = waitPort(host, 23, 480);
        if (!back) throw new RuntimeException("超时未检测到 telnet 上线，请确认音箱是否开机。");
        String id = telnetCmd(host, "id");
        if (!id.contains("uid=0")) throw new RuntimeException("telnet 返回异常：" + id);
        cb.log("阶段 1 成功！Root telnet 已开启（root 空密码）。");
        cb.progress(100);
    }

    private static void uploadFile(String host, File f, Cb cb) throws Exception {
        String boundary = "----WaveTouch" + System.currentTimeMillis();
        long contentLen = f.length() + 512;
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, 17008), 10000);
        s.setSoTimeout(120000);
        s.setTcpNoDelay(true);
        OutputStream os = new BufferedOutputStream(s.getOutputStream(), 65536);
        String hdr = "POST /update.html HTTP/1.1\r\nHost: " + host + ":17008\r\nContent-Type: multipart/form-data; boundary=" + boundary +
                "\r\nContent-Length: " + (f.length() + 180 + boundary.length() + 8) + "\r\nConnection: close\r\n\r\n" +
                "--" + boundary + "\r\nContent-Disposition: form-data; name=\"filename\"; filename=\"Update_7.2.38.19576.1125107.stu\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n";
        os.write(hdr.getBytes("ISO-8859-1"));
        BufferedInputStream in = new BufferedInputStream(new FileInputStream(f), 65536);
        byte[] buf = new byte[65536];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            os.write(buf, 0, n);
            total += n;
            if ((total & 0xFFFFF) < 65536) cb.progress((int) (total * 98 / f.length()));
        }
        os.write(("\r\n--" + boundary + "--\r\n").getBytes("ISO-8859-1"));
        os.flush();
        in.close();
        cb.progress(100);
        try {
            InputStream is = s.getInputStream();
            is.read();
        } catch (Exception ignored) {}
        s.close();
    }

    // ---------------- Stage 2 ----------------

    public static void stage2(Context ctx, String host, Cb cb) throws Exception {
        cb.log("阶段 2：三合一 DLNA 补丁（端口 45678 + URL 修复 + Root）");
        if (!tcpOpen(host, 23, 1500)) throw new RuntimeException("23 端口未开放，请先执行阶段 1。");

        String cmdline = telnetCmd(host, "cat /proc/cmdline");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("ubi\\.mtd=(\\d+)").matcher(cmdline);
        if (!m.find()) throw new RuntimeException("解析当前槽位失败：" + cmdline);
        int curMtd = Integer.parseInt(m.group(1));
        int targetRootMtd = curMtd == 9 ? 8 : 9;
        int targetKernelMtd = curMtd == 9 ? 6 : 7;
        String bootScript = targetRootMtd == 8 ? "run nand_boot" : "run nand_boot2";
        cb.log("当前槽 mtd" + curMtd + " -> 写入备用槽：rootfs=mtd" + targetRootMtd + "，kernel=mtd" + targetKernelMtd);

        byte[] official = fetchOfficialStu(ctx, cb);
        int ubiOff = findUbiBlock(official);
        byte[] ubi = Arrays.copyOfRange(official, ubiOff + 0x124, ubiOff + 0x124 + UBI_SZ);
        byte[] patchedUbi = applyNodes(ubi, readAsset(ctx, "nodes.bin"), true);
        File img = new File(ctx.getCacheDir(), "ubi_patched.img");
        FileOutputStream fos = new FileOutputStream(img);
        fos.write(patchedUbi); fos.close();

        byte[] kernel = readAsset(ctx, "kernel_7.2.21.uimage");
        File kf = new File(ctx.getCacheDir(), "kernel.uimage");
        FileOutputStream kfos = new FileOutputStream(kf);
        kfos.write(kernel); kfos.close();
        final File gzAsset = new File(ctx.getFilesDir(), "upnp_v4.bin.gz");
        copyAsset(ctx, "upnp_v4.bin.gz", gzAsset);
        final File shAsset = new File(ctx.getFilesDir(), "qplay_daemon.sh");
        copyAsset(ctx, "qplay_daemon.sh", shAsset);
        cb.log("补丁镜像与连播/消噪组件就绪");

        final AtomicBoolean stopSrv = new AtomicBoolean(false);
        int[] boundPort = new int[1];
        // 本地 HTTP 服务给音箱下载文件
        ServerSocket ss = new ServerSocket();
        ss.bind(new InetSocketAddress("0.0.0.0", 0));
        boundPort[0] = ss.getLocalPort();
        final ServerSocket fss = ss;
        Thread srvThread = new Thread(() -> {
            while (!stopSrv.get()) {
                try {
                    Socket cli = fss.accept();
                    serveHttp(cli, img, kf, gzAsset, shAsset);
                } catch (Exception e) {
                    if (stopSrv.get()) break;
                }
            }
        });
        srvThread.setDaemon(true);
        srvThread.start();

        try {
            String phoneIp = localIpAddress();
            cb.log("手机临时文件服务：http://" + phoneIp + ":" + boundPort[0]);
            telnetCmdTimeout(host, "ln -sf /usr/bin/fw_printenv /mnt/nv/fw_setenv", 15);

            cb.log("正在写入 7.2.21 内核到 mtd" + targetKernelMtd + "...");
            cb.progress(15);
            downloadFromPhone(host, phoneIp, boundPort[0], "kernel.uimage", "/mnt/nv/k_stage2.uimage", cb);
            telnetCmdTimeout(host, "flash_erase /dev/mtd" + targetKernelMtd + " 0 0 >/dev/null 2>&1; nandwrite -p /dev/mtd" + targetKernelMtd + " /mnt/nv/k_stage2.uimage", 60);

            cb.log("正在向 mtd" + targetRootMtd + " 刷入系统镜像（约 2 分钟，保持手机与音箱同 Wi-Fi）...");
            cb.progress(30);
            telnetCmdTimeout(host,
                "(wget -O - http://" + phoneIp + ":" + boundPort[0] + "/ubi_patched.img | ubiformat /dev/mtd" + targetRootMtd + " -f - -S 74973184 -y) >/mnt/nv/s2_ubiformat.log 2>&1",
                420);

            cb.log("挂载备用槽校验补丁字节...");
            cb.progress(85);
            String v = telnetCmdTimeout(host,
                "ubidetach -m " + targetRootMtd + " 2>/dev/null; ubiattach -m " + targetRootMtd + " -d 3; " +
                "mkdir -p /mnt/nv/vchk; mount -t ubifs -o ro ubi3:rootfs /mnt/nv/vchk; " +
                "dd if=/mnt/nv/vchk/opt/Bose/UpnpSource bs=1 skip=1213200 count=8 2>/dev/null | hexdump -C; " +
                "dd if=/mnt/nv/vchk/opt/Bose/UpnpSource bs=1 skip=1284856 count=8 2>/dev/null | hexdump -C; " +
                "umount /mnt/nv/vchk; ubidetach -m 8 2>/dev/null; ubidetach -m 9 2>/dev/null; echo CHK_OK", 60);
            if (!v.contains("6e b2 00 00") || !v.contains("78 50 9d e5") || !v.contains("CHK_OK")) {
                throw new RuntimeException("写入后校验未通过，未切换启动（当前系统未受影响）：\n" + v);
            }

            // 附加：写入 UpnpSource v4（10s SetURI 超时 + 超时也返回 200 不报 501，防 QQ 音乐报“设备断开”）
            // 以及 QPlay 自动连播 / AUX 空源消噪守护脚本
            try {
                // 如果这台设备已经装了 Mac 端 QPlay v5.1（进度条跳转 + 长地址下一曲修复），
                // 绝对不能再把旧版 v4 守护/组件写进去，否则会覆盖降级。
                String v51chk = telnetCmdTimeout(host, "test -s /mnt/nv/qplay51/wave-bridge && echo HAS_V51 || echo NO_V51", 15);
                if (v51chk != null && v51chk.contains("HAS_V51")) {
                    cb.log("检测到本机已安装 QPlay v5.1，跳过旧版 v4 附加组件写入，保留 v5.1。");
                } else {
                cb.log("附加写入 QPlay 连播优化组件与消噪守护...");
                cb.progress(88);
                // 1) 下载到音箱 /mnt/nv（保证会话不断）
                telnetCmdTimeout(host, "wget -q -O /mnt/nv/upnp_v4.gz http://" + phoneIp + ":" + boundPort[0] + "/upnp_v4.bin.gz; wget -q -O /mnt/nv/qplay_daemon.sh http://" + phoneIp + ":" + boundPort[0] + "/qplay_daemon.sh; echo WGET_DONE", 60);
                // 2) 写入备用槽 /mnt/nv/vchk（rootfs 文件较大，直接在挂载点内用临时文件再 mv，稳妥可靠）
                String upCmd =
                    "umount /mnt/nv/vchk 2>/dev/null; ubidetach -m " + targetRootMtd + " 2>/dev/null; " +
                    "ubiattach -m " + targetRootMtd + " -d 3; mount -t ubifs -o rw ubi3:rootfs /mnt/nv/vchk; " +
                    "mkdir -p /mnt/nv/vchk/opt/Bose/custom; " +
                    "gzip -dc /mnt/nv/upnp_v4.gz > /mnt/nv/vchk/opt/Bose/UpnpSource.v4.new && chmod 755 /mnt/nv/vchk/opt/Bose/UpnpSource.v4.new && " +
                    "mv -f /mnt/nv/vchk/opt/Bose/UpnpSource.v4.new /mnt/nv/vchk/opt/Bose/UpnpSource.v4 && " +
                    "rm -f /mnt/nv/vchk/opt/Bose/UpnpSource && cp /mnt/nv/vchk/opt/Bose/UpnpSource.v4 /mnt/nv/vchk/opt/Bose/UpnpSource && " +
                    "cp /mnt/nv/qplay_daemon.sh /mnt/nv/vchk/opt/Bose/custom/qplay_daemon.sh && chmod 755 /mnt/nv/vchk/opt/Bose/custom/qplay_daemon.sh; " +
                    "echo '#!/bin/sh' > /mnt/nv/vchk/etc/init.d/qplayfix; " +
                    "echo '/opt/Bose/custom/qplay_daemon.sh >/dev/null 2>&1 &' >> /mnt/nv/vchk/etc/init.d/qplayfix; " +
                    "chmod 755 /mnt/nv/vchk/etc/init.d/qplayfix; " +
                    "ln -sf ../init.d/qplayfix /mnt/nv/vchk/etc/rc5.d/S98qplayfix; " +
                    "ln -sf ../init.d/qplayfix /mnt/nv/vchk/etc/rc3.d/S98qplayfix; " +
                    "sync; umount /mnt/nv/vchk; ubidetach -m " + targetRootMtd + "; echo ADDON_OK";
                String rAdd = telnetCmdTimeout(host, upCmd, 90);
                if (rAdd.contains("ADDON_OK")) cb.log("连播优化组件与消噪守护安装完成。");
                else cb.log("提示：附加组件安装返回：" + rAdd.substring(0, Math.min(80, rAdd.length())));
                }
            } catch (Exception e) {
                cb.log("附加组件安装跳过（不影响基础 QPlay 功能）：" + e.getMessage());
            }

            cb.log("校验通过，切换启动槽并重启音箱...");
            telnetCmdTimeout(host, "/mnt/nv/fw_setenv bootcmd \"" + bootScript + "\" && fw_printenv bootcmd && sync", 15);
            cb.progress(95);
            try { telnetCmdTimeout(host, "busybox reboot -f", 6); } catch (Exception ignored) {}
        } finally {
            stopSrv.set(true);
            try { fss.close(); } catch (Exception ignored) {}
            img.delete();
            kf.delete();
        }

        cb.log("等待音箱重启上线...");
        Thread.sleep(12000);
        if (!waitPort(host, 45678, 240)) {
            throw new RuntimeException("重启后未检测到 45678 监听，请稍后在主界面手动检查。");
        }
        cb.log("🎉 阶段 2 成功！端口 45678 已上线。打开手机 QQ 音乐 → 设备投放即可发现 'LISA - 音箱名'。");
        cb.progress(100);
    }

    private static void copyAsset(Context ctx, String name, File out) throws Exception {
        InputStream in = ctx.getAssets().open(name);
        FileOutputStream fos = new FileOutputStream(out);
        byte[] b = new byte[32768]; int n;
        while ((n = in.read(b)) > 0) fos.write(b, 0, n);
        fos.close(); in.close();
    }

    private static void serveHttp(Socket cli, File f1, File f2, File f3, File f4) {
        try {
            cli.setSoTimeout(30000);
            BufferedReaderWrap r = new BufferedReaderWrap(cli.getInputStream());
            String line = r.readLine();
            if (line == null) { cli.close(); return; }
            String path = line.split(" ")[1];
            while (!r.readLine().isEmpty()) { /* skip headers */ }
            File target = path.contains("kernel") ? f2 : (path.contains("upnp_v4") ? f3 : (path.contains("qplay_daemon") ? f4 : f1));
            OutputStream os = cli.getOutputStream();
            String h = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: " + target.length() + "\r\nConnection: close\r\n\r\n";
            os.write(h.getBytes("ISO-8859-1"));
            FileInputStream fis = new FileInputStream(target);
            byte[] buf = new byte[32768];
            int n;
            while ((n = fis.read(buf)) > 0) os.write(buf, 0, n);
            os.flush(); fis.close(); cli.close();
        } catch (Exception e) {
            try { cli.close(); } catch (Exception ignored) {}
        }
    }

    private static void downloadFromPhone(String host, String phoneIp, int port, String name, String dst, Cb cb) throws Exception {
        telnetCmdTimeout(host, "wget -O " + dst + " http://" + phoneIp + ":" + port + "/" + name, 90);
    }

    static class BufferedReaderWrap {
        private final InputStream in;
        BufferedReaderWrap(InputStream i) { in = i; }
        String readLine() throws Exception {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            int c;
            while ((c = in.read()) != -1) {
                if (c == '\n') break;
                if (c != '\r') b.write(c);
            }
            if (c == -1 && b.size() == 0) return "";
            return b.toString("ISO-8859-1");
        }
    }

    public static String telnetCmd(String host, String cmd) throws Exception {
        return telnetCmdTimeout(host, cmd, 20);
    }

    public static String telnetCmdTimeout(String host, String cmd, int timeoutSec) throws Exception {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, 23), 5000);
        try {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            String marker = "WT_END_" + (System.currentTimeMillis() % 100000) + "_OK";
            readUntil(in, "login: ", 10);
            out.write("root\n".getBytes()); out.flush();
            readUntil(in, "# ", 10);
            // 中间插入 '' 避免回显行出现完整 marker，只有真正的 echo 输出才包含 marker
            String half = marker.substring(0, marker.length() / 2);
            String cmdMarker = half + "''" + marker.substring(marker.length() / 2);
            out.write((cmd + "; echo " + cmdMarker + "\n").getBytes());
            out.flush();
            return readUntil(in, marker, timeoutSec);
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static String readUntil(InputStream in, String token, int timeoutSec) throws Exception {
        long end = System.currentTimeMillis() + timeoutSec * 1000L;
        ByteArrayOutputStream sb = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int countSeen = 0;
        while (System.currentTimeMillis() < end) {
            int avail = in.available();
            if (avail > 0) {
                int n = in.read(b, 0, Math.min(b.length, avail));
                if (n < 0) break;
                sb.write(b, 0, n);
                String tail = sb.toString("UTF-8");
                int idx = tail.indexOf(token);
                if (idx >= 0) return tail.substring(0, idx);
            } else Thread.sleep(50);
        }
        throw new RuntimeException("telnet 读取超时");
    }

    private static boolean tcpOpen(String h, int p, int t) {
        try { Socket s = new Socket(); s.connect(new InetSocketAddress(h, p), t); s.close(); return true; }
        catch (Exception e) { return false; }
    }

    private static boolean waitPort(String h, int p, int sec) throws Exception {
        long end = System.currentTimeMillis() + sec * 1000L;
        while (System.currentTimeMillis() < end) {
            if (tcpOpen(h, p, 1200)) return true;
            Thread.sleep(3000);
        }
        return false;
    }

    private static String localIpAddress() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> en = java.net.NetworkInterface.getNetworkInterfaces();
            while (en.hasMoreElements()) {
                java.net.NetworkInterface ni = en.nextElement();
                if (ni.getName() != null && ni.getName().startsWith("wlan")) {
                    java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                    while (addrs.hasMoreElements()) {
                        java.net.InetAddress a = addrs.nextElement();
                        if (!a.isLoopbackAddress() && a.getAddress().length == 4) return a.getHostAddress();
                    }
                }
            }
            java.util.Enumeration<java.net.NetworkInterface> en2 = java.net.NetworkInterface.getNetworkInterfaces();
            while (en2.hasMoreElements()) {
                java.util.Enumeration<java.net.InetAddress> addrs = en2.nextElement().getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress a = addrs.nextElement();
                    if (!a.isLoopbackAddress() && a.getAddress().length == 4) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {}
        return "127.0.0.1";
    }
}
