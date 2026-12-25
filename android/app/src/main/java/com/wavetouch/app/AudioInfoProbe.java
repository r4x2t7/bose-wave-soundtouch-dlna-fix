package com.wavetouch.app;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AudioInfoProbe {
    public static class Quality {
        public int sampleRate = 0;   // Hz
        public int bitrateKbps = 0;  // kbps
        public String codec = "";
        public String source = "";
        public String summary() {
            String sr = sampleRate > 0 ? String.format(java.util.Locale.US, "%.1f", sampleRate / 1000.0) : "--";
            String br = bitrateKbps > 0 ? String.valueOf(bitrateKbps) : "--";
            return sr + " kHz  ·  " + br + " kbps";
        }
    }

    // ---- 持久 Telnet 会话（登录一次复用，实测单条命令 0.15 秒内返回） ----
    private static Socket tsock;
    private static String tHost = "";
    private static int seq = 0;
    private static int lastSr = 0, lastBr = 0;
    private static String lastCodec = "";
    private static long lastSrChangeTs = 0;
    private static long lastTelnetQuery = 0;
    private static long lastStreamProbe = 0;
    private static String lastStreamUrl = "";

    public static synchronized void resetSession() {
        closeTelnet();
        lastTelnetQuery = 0;
        lastSr = 0;
        lastBr = 0;
    }

    public static boolean hasTelnetHost(String host) {
        return tsock != null && tsock.isConnected() && host != null && host.equals(tHost);
    }

    private static void closeTelnet() {
        if (tsock != null) {
            try { tsock.close(); } catch (Exception ignored) {}
            tsock = null;
        }
    }

    private static String readUntil(InputStream in, String marker, long timeoutMs) {
        StringBuilder sb = new StringBuilder();
        long end = System.currentTimeMillis() + timeoutMs;
        byte[] buf = new byte[2048];
        try {
            while (System.currentTimeMillis() < end) {
                int av = in.available();
                if (av > 0) {
                    int n = in.read(buf, 0, Math.min(buf.length, av));
                    if (n < 0) break;
                    sb.append(new String(buf, 0, n, "UTF-8"));
                    if (sb.indexOf(marker) >= 0) return sb.toString();
                } else {
                    Thread.sleep(25);
                }
            }
        } catch (Exception ignored) {}
        return sb.toString();
    }

    private static boolean ensureTelnet(String host) {
        if (tsock != null && tsock.isConnected() && host.equals(tHost)) return true;
        closeTelnet();
        try {
            Socket s = new Socket();
            s.connect(new java.net.InetSocketAddress(host, 23), 2000);
            s.setSoTimeout(2500);
            s.setTcpNoDelay(true);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            readUntil(in, "login:", 2500);
            out.write("root\n".getBytes("UTF-8"));
            out.flush();
            // shell 就绪后会有 root@lisa 或 # 提示符，用标记确认可执行命令
            Thread.sleep(250);
            out.write("echo __RDY_OK__\n".getBytes("UTF-8"));
            out.flush();
            String rdy = readUntil(in, "__RDY_OK__", 2000);
            // 如果还没读到回显标记，再读一次直到第二次出现 __RDY_OK__（跳过回显）
            if (rdy.indexOf("__RDY_OK__") == rdy.lastIndexOf("__RDY_OK__")) {
                readUntil(in, "__RDY_OK__", 1500);
            }
            tsock = s;
            tHost = host;
            return true;
        } catch (Exception e) {
            closeTelnet();
            return false;
        }
    }

    private static String execTelnet(String host, String cmd) {
        for (int attempt = 0; attempt < 2; attempt++) {
            if (!ensureTelnet(host)) continue;
            try {
                String marker = "__M" + (seq++) + "__";
                String full = cmd + " ; echo " + marker + "\n";
                OutputStream out = tsock.getOutputStream();
                InputStream in = tsock.getInputStream();
                out.write(full.getBytes("UTF-8"));
                out.flush();
                // 第一个 marker 是命令回显，读两次跳过回显拿到真实输出
                StringBuilder acc = new StringBuilder();
                long end = System.currentTimeMillis() + 2800;
                boolean gotEcho = false;
                while (System.currentTimeMillis() < end) {
                    String chunk = readUntil(in, marker, Math.max(200, end - System.currentTimeMillis()));
                    acc.append(chunk);
                    if (chunk.contains(marker)) {
                        if (!gotEcho) {
                            gotEcho = true;
                            // 回显与命令执行可能同一段到达，统计 marker 出现次数
                            int first = acc.indexOf(marker);
                            int second = acc.indexOf(marker, first + marker.length());
                            if (second >= 0) return acc.substring(first + marker.length(), second);
                            continue;
                        } else {
                            int first = acc.indexOf(marker);
                            int second = acc.indexOf(marker, first + marker.length());
                            if (second >= 0) return acc.substring(first + marker.length(), second);
                            return acc.toString();
                        }
                    }
                }
                closeTelnet();
            } catch (Exception e) {
                closeTelnet();
            }
        }
        return null;
    }

    /** 从 telnet 读取 APServer 解码器真实采样率/码率（持久连接、极低延迟） */
    public static Quality probeTelnet(String host) {
        long now = System.currentTimeMillis();
        if (now - lastTelnetQuery < 1500 && lastSr > 0) {
            Quality q = new Quality();
            q.sampleRate = lastSr; q.bitrateKbps = lastBr; q.codec = lastCodec; q.source = "telnet-cache";
            return q;
        }
        lastTelnetQuery = now;
        String cmd = "logread | grep -E 'samplerate=|bitRate =|sampleRate:' | tail -60";
        String out = execTelnet(host, cmd);
        if (out == null) return null;

        int sr = 0, br = 0;
        Matcher ms = Pattern.compile("samplerate=(\\d+)").matcher(out);
        while (ms.find()) sr = Integer.parseInt(ms.group(1));
        if (sr == 0) {
            Matcher ms2 = Pattern.compile("sampleRate:(\\d+)").matcher(out);
            while (ms2.find()) sr = Integer.parseInt(ms2.group(1));
        }
        Matcher mb = Pattern.compile("bitRate\\s*=\\s*(\\d+)").matcher(out);
        while (mb.find()) br = Integer.parseInt(mb.group(1));

        if (sr > 0) {
            if (sr != lastSr) lastSrChangeTs = now;
            lastSr = sr;
        }
        if (br > 0) {
            lastBr = br / 1000;
            // 根据码率/采样率推测编码
            if (lastBr >= 600) lastCodec = "FLAC 无损";
            else if (lastBr <= 0) lastCodec = "PCM";
            else lastCodec = (lastBr == 320 || lastBr == 192 || lastBr == 128) ? "MP3" : lastCodec;
        }
        if (lastBr == 128 || lastBr == 192 || lastBr == 320) lastCodec = "MP3";

        Quality q = new Quality();
        q.sampleRate = lastSr;
        q.bitrateKbps = lastBr;
        q.codec = lastCodec.isEmpty() ? "AUDIO" : lastCodec;
        q.source = "telnet";
        return lastSr > 0 ? q : null;
    }

    /** 当 telnet 不可用时，直接解析音频流 URL 头部（MP3 / FLAC / M4A-AAC / WAV） */
    public static Quality probeStream(String urlStr, String formatHint) {
        long now = System.currentTimeMillis();
        if (urlStr == null || !urlStr.startsWith("http")) {
            if (lastSr > 0) {
                Quality q = new Quality();
                q.sampleRate = lastSr; q.bitrateKbps = lastBr; q.codec = lastCodec; q.source = "cache";
                return q;
            }
            return null;
        }
        boolean urlChanged = !urlStr.equals(lastStreamUrl);
        if (!urlChanged && now - lastStreamProbe < 20000 && lastSr > 0) {
            Quality q = new Quality();
            q.sampleRate = lastSr; q.bitrateKbps = lastBr; q.codec = lastCodec; q.source = "stream-cache";
            return q;
        }
        lastStreamProbe = now;
        lastStreamUrl = urlStr;

        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(3500);
            c.setReadTimeout(4000);
            c.setRequestProperty("Range", "bytes=0-131071");
            c.setRequestProperty("User-Agent", "Lavf/56.15.102");
            c.setRequestProperty("Icy-MetaData", "1");
            int code = c.getResponseCode();
            if (code != 200 && code != 206) return null;

            int brHeader = 0;
            String icyBr = c.getHeaderField("icy-br");
            if (icyBr != null) {
                try { brHeader = Integer.parseInt(icyBr.trim()); } catch (Exception ignored) {}
            }

            byte[] data = new byte[131072];
            InputStream is = c.getInputStream();
            int total = 0;
            while (total < data.length) {
                int n = is.read(data, total, data.length - total);
                if (n <= 0) break;
                total += n;
                // 找到有效帧头后即可提前结束
                if (total > 16384) {
                    Quality early = parseAudioHeader(data, total, formatHint);
                    if (early != null && "mp3-parsed".equals(early.source)) { total = total; break; }
                }
            }
            is.close();

            Quality q = parseAudioHeader(data, total, formatHint);
            if (q != null) {
                if (brHeader > 0 && q.bitrateKbps == 0) q.bitrateKbps = brHeader;
                if (q.sampleRate > 0) {
                    lastSr = q.sampleRate; lastBr = q.bitrateKbps; lastCodec = q.codec;
                    q.source = "stream";
                    return q;
                }
            }
            if (brHeader > 0) {
                Quality qb = new Quality();
                qb.sampleRate = lastSr > 0 ? lastSr : 44100; qb.bitrateKbps = brHeader; qb.codec = "AAC/MP3 Stream"; qb.source = "icy";
                lastSr = qb.sampleRate; lastBr = qb.bitrateKbps;
                return qb;
            }
            return null;
        } catch (Exception e) {
            return lastSr > 0 ? probeTelnetCache() : null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static Quality probeTelnetCache() {
        Quality q = new Quality();
        q.sampleRate = lastSr; q.bitrateKbps = lastBr; q.codec = lastCodec; q.source = "cache";
        return q;
    }

    static Quality parseAudioHeader(byte[] d, int len, String hint) {
        Quality q = new Quality();
        // FLAC 无损："fLaC" + STREAMINFO
        for (int i = 0; i < len - 42 && i < 16384; i++) {
            if (d[i] == 'f' && d[i + 1] == 'L' && d[i + 2] == 'a' && d[i + 3] == 'C') {
                int p = i + 4;
                if ((d[p] & 0x7F) == 0) {
                    p += 4;
                    long b0 = d[p + 10] & 0xFFL, b1 = d[p + 11] & 0xFFL, b2 = d[p + 12] & 0xFFL;
                    q.sampleRate = (int) ((b0 << 12) | (b1 << 4) | ((b2 & 0xF0) >> 4));
                    int bps = (((d[p + 12] & 0x01) << 4) | ((d[p + 13] & 0xF0) >> 4)) + 1;
                    q.codec = "FLAC " + bps + "bit 无损";
                    // 码率估算：无损 FLAC 约 700~1100kbps
                    q.bitrateKbps = (int) (q.sampleRate * (bps / 8) * 2 * 0.6 / 1000);
                    return q;
                }
            }
        }
        // WAV RIFF WAVE
        if (len > 44 && d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F' && d[8] == 'W' && d[9] == 'A' && d[10] == 'V' && d[11] == 'E') {
            for (int i = 12; i < Math.min(len - 16, 512); i++) {
                if (d[i] == 'f' && d[i+1] == 'm' && d[i+2] == 't' && d[i+3] == ' ') {
                    q.sampleRate = (d[i+12]&0xFF) | ((d[i+13]&0xFF)<<8) | ((d[i+14]&0xFF)<<16);
                    int bps = (d[i+22]&0xFF) | ((d[i+23]&0xFF)<<8);
                    int ch = (d[i+10]&0xFF) | ((d[i+11]&0xFF)<<8);
                    q.bitrateKbps = q.sampleRate * bps * ch / 1000;
                    q.codec = "PCM WAV";
                    return q;
                }
            }
        }
        // MP3 / AAC ADTS 帧同步：找连续两帧都合法的同步字确保不误判
        int[] v1sr = {44100, 48000, 32000};
        int[][] brTable1 = {
            {0,32,32,32,48,56,64,80,96,112,128,160,192,224,384,0}, // Layer I
            {0,32,48,56,64,80,96,112,128,160,192,224,256,320,384,0}, // Layer II
            {0,32,40,48,56,64,80,96,112,128,160,192,224,256,320,0}   // Layer III
        };
        int[] brTable2 = {0,8,16,24,32,40,48,56,64,80,96,112,128,144,160,0};

        for (int i = 0; i < len - 4; i++) {
            if ((d[i] & 0xFF) == 0xFF && (d[i + 1] & 0xE0) == 0xE0) {
                int hdr = ((d[i] & 0xFF) << 24) | ((d[i + 1] & 0xFF) << 16) | ((d[i + 2] & 0xFF) << 8) | (d[i + 3] & 0xFF);
                int verBits = (hdr >> 19) & 3;
                int layerBits = (hdr >> 17) & 3;
                int brIdx = (hdr >> 12) & 0xF;
                int srIdx = (hdr >> 10) & 3;
                int pad = (hdr >> 9) & 1;
                if (verBits == 1 || layerBits == 0 || brIdx == 0 || brIdx == 15 || srIdx == 3) continue;

                int sr = verBits == 3 ? v1sr[srIdx] : (verBits == 2 ? v1sr[srIdx] / 2 : v1sr[srIdx] / 4);
                int br;
                if (verBits == 3) {
                    int row = (layerBits == 3) ? 0 : (layerBits == 2 ? 1 : 2);
                    br = brTable1[row][brIdx];
                } else {
                    br = brTable2[brIdx];
                }
                int frameLen;
                if (layerBits == 3) {
                    frameLen = (12 * (br * 1000) / sr + pad) * 4;
                    q.codec = "MP3";
                } else {
                    frameLen = (layerBits == 2 ? 144 : 72) * (br * 1000) / sr + (layerBits == 2 ? pad : 0);
                    q.codec = layerBits == 2 ? "MP2" : "AAC";
                }
                if (frameLen < 24) continue;
                // 验证下一帧同步字（容错范围内允许失败）
                int next = i + frameLen;
                if (next + 2 < len) {
                    if ((d[next] & 0xFF) != 0xFF || (d[next + 1] & 0xE0) != 0xE0) continue;
                }
                q.sampleRate = sr;
                q.bitrateKbps = br;
                q.source = "mp3-parsed";
                return q;
            }
        }
        return null;
    }
}
