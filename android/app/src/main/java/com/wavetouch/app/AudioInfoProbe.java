package com.wavetouch.app;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AudioInfoProbe {
    public static class Quality {
        public int sampleRate = 0;   // Hz
        public int bitrateKbps = 0;  // kbps
        public String codec = "";    // MP3 / FLAC / AAC
        public String source = "api"; // telnet / stream-probe / estimate
        public String summary() {
            String sr = sampleRate > 0 ? String.format(java.util.Locale.US, "%.1f", sampleRate / 1000.0) : "--";
            String br = bitrateKbps > 0 ? String.valueOf(bitrateKbps) : "--";
            return sr + " kHz  ·  " + br + " kbps";
        }
    }

    private static int lastSr = 0, lastBr = 0;
    private static String lastCodec = "";
    private static long lastProbeTime = 0;
    private static long lastTelnetTime = 0;

    /** root telnet 模式下，读取 APServer 解析到的真实采样率和码率（最准） */
    public static Quality probeTelnet(String host) {
        long now = System.currentTimeMillis();
        if (now - lastTelnetTime < 6000) {
            if (lastSr > 0) {
                Quality q = new Quality();
                q.sampleRate = lastSr; q.bitrateKbps = lastBr; q.codec = lastCodec; q.source = "telnet";
                return q;
            }
            return null;
        }
        lastTelnetTime = now;
        Socket s = null;
        try {
            s = new Socket(host, 23);
            s.setSoTimeout(4000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            Thread.sleep(200);
            drain(in, "login:");
            out.write("root\n".getBytes("UTF-8"));
            Thread.sleep(250);
            drain(in, "# ");
            out.write("logread | grep -E 'samplerate=|bitRate =' | tail -8\n".getBytes("UTF-8"));
            Thread.sleep(900);
            String outTxt = drain(in, "# ");
            out.write("exit\n".getBytes("UTF-8"));
            s.close();

            Pattern ps = Pattern.compile("samplerate=(\\d+)");
            Matcher ms = ps.matcher(outTxt);
            int sr = 0, br = lastBr;
            while (ms.find()) sr = Integer.parseInt(ms.group(1));
            Pattern pb = Pattern.compile("bitRate\\s*=\\s*(\\d+)");
            Matcher mb = pb.matcher(outTxt);
            while (mb.find()) br = Integer.parseInt(mb.group(1));
            if (sr > 0) lastSr = sr;
            if (br > 0) lastBr = br / 1000;
            Quality q = new Quality();
            q.sampleRate = lastSr; q.bitrateKbps = lastBr;
            q.codec = lastSr > 96000 ? "Hi-Res" : "LOSSY/PCM";
            q.source = "telnet";
            return q;
        } catch (Exception e) {
            return null;
        } finally {
            if (s != null) try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static String drain(InputStream in, String until) throws Exception {
        StringBuilder sb = new StringBuilder();
        long end = System.currentTimeMillis() + 2500;
        byte[] buf = new byte[1024];
        while (System.currentTimeMillis() < end) {
            int av = in.available();
            if (av > 0) {
                int n = in.read(buf, 0, Math.min(buf.length, av));
                if (n > 0) {
                    sb.append(new String(buf, 0, n, "UTF-8"));
                    if (sb.toString().contains(until)) break;
                }
            } else Thread.sleep(60);
        }
        return sb.toString();
    }

    /** 无 root 时，直接从音频流 HTTP URL 抓取头部字节解析 MP3 / FLAC / WAV 头，得到准确采样率与码率 */
    public static Quality probeStream(String urlStr, String formatHint) {
        Quality cached = lastSr > 0 ? new Quality() : null;
        if (cached != null && (urlStr == null || urlStr.isEmpty())) {
            cached.sampleRate = lastSr; cached.bitrateKbps = lastBr; cached.codec = lastCodec; cached.source = "cache";
            return cached;
        }
        long now = System.currentTimeMillis();
        if (now - lastProbeTime < 20000 && lastSr > 0) {
            Quality q = new Quality();
            q.sampleRate = lastSr; q.bitrateKbps = lastBr; q.codec = lastCodec; q.source = "cache";
            return q;
        }
        lastProbeTime = now;
        if (urlStr == null || urlStr.isEmpty() || !urlStr.startsWith("http")) return null;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(5000);
            c.setRequestProperty("Range", "bytes=0-65535");
            c.setRequestProperty("User-Agent", "Lavf/FFmpeg");
            int code = c.getResponseCode();
            if (code != 200 && code != 206) return null;
            byte[] data = new byte[65536];
            InputStream is = c.getInputStream();
            int total = 0;
            while (total < data.length) {
                int n = is.read(data, total, data.length - total);
                if (n <= 0) break;
                total += n;
            }
            is.close();
            Quality q = parseAudioHeader(data, total, formatHint);
            if (q != null && q.sampleRate > 0) {
                lastSr = q.sampleRate;
                lastBr = q.bitrateKbps;
                lastCodec = q.codec;
            }
            return q;
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static Quality parseAudioHeader(byte[] d, int len, String hint) {
        Quality q = new Quality();
        // FLAC: "fLaC" + metadata block 0 (type 0)
        for (int i = 0; i < len - 42 && i < 8192; i++) {
            if (d[i] == 'f' && d[i + 1] == 'L' && d[i + 2] == 'a' && d[i + 3] == 'C') {
                int p = i + 4;
                int type = d[p] & 0x7F;
                if (type == 0) {
                    p += 4;
                    // min/max blocksize(4), min/max framesize(6), sample rate(20) + channels(3) + bps(5) + total samples(36)
                    long b0 = d[p + 10] & 0xFFL, b1 = d[p + 11] & 0xFFL, b2 = d[p + 12] & 0xFFL;
                    q.sampleRate = (int) ((b0 << 12) | (b1 << 4) | ((b2 & 0xF0) >> 4));
                    int bps = (((d[p + 12] & 0x01) << 4) | ((d[p + 13] & 0xF0) >> 4)) + 1;
                    q.codec = "FLAC " + bps + "bit";
                    return q;
                }
            }
        }
        // MP3 帧同步字
        for (int i = 0; i < len - 4; i++) {
            if ((d[i] & 0xFF) == 0xFF && (d[i + 1] & 0xE0) == 0xE0) {
                int hdr = ((d[i] & 0xFF) << 24) | ((d[i + 1] & 0xFF) << 16) | ((d[i + 2] & 0xFF) << 8) | (d[i + 3] & 0xFF);
                int verBits = (hdr >> 19) & 3;
                int layerBits = (hdr >> 17) & 3;
                int brIdx = (hdr >> 12) & 0xF;
                int srIdx = (hdr >> 10) & 3;
                if (verBits == 1 || layerBits == 0 || brIdx == 0 || brIdx == 15 || srIdx == 3) continue;
                int[] v1sr = {44100, 48000, 32000};
                int sr;
                if (verBits == 3) sr = v1sr[srIdx];          // MPEG1
                else if (verBits == 2) sr = v1sr[srIdx] / 2; // MPEG2
                else sr = v1sr[srIdx] / 4;                   // MPEG2.5
                int[][] brTable1 = {
                    {0,32,32,32,48,56,64,80,96,112,128,160,192,224,384,0}, // Layer I
                    {0,32,48,56,64,80,96,112,128,160,192,224,256,320,384,0}, // Layer II
                    {0,32,40,48,56,64,80,96,112,128,160,192,224,256,320,0}   // Layer III
                };
                int[] brTable2 = {0,8,16,24,32,40,48,56,64,80,96,112,128,144,160,0};
                int br;
                if (verBits == 3) {
                    int row = (layerBits == 3) ? 0 : (layerBits == 2 ? 1 : 2);
                    br = brTable1[row][brIdx];
                } else {
                    br = brTable2[brIdx];
                }
                q.sampleRate = sr;
                q.bitrateKbps = br;
                q.codec = "MP3";
                return q;
            }
        }
        // 兜底：根据扩展名/hint 给出常见规格标注为估算
        q.codec = hint != null && hint.toLowerCase().contains("mp3") ? "MP3" : "STREAM";
        q.sampleRate = 44100;
        q.bitrateKbps = 320;
        q.source = "estimate";
        return q;
    }
}
