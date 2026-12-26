package com.wavetouch.app;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class DeviceInfoProbe {
    public static class Info {
        // 基础档案（HTTP 8090 /info 直接可读，无需 Root）
        public String name = "";
        public String fwScm = "";
        public String snScm = "";
        public String snProduct = "";
        public String fwPack = "";
        public String fwSmsc = "";
        public String snSmsc = "";
        public String macScm = "";
        public String macSmsc = "";
        public String langCode = "10";
        public String langLabel = "简体中文";
        public String setupState = "";
        public String sourcesList = "";

        // Wi-Fi 网络参数（通过 root telnet 走本机 17000 CLI + 系统网络节点）
        public String wifiSsid = "";
        public String wifiRssi = "";
        public String wifiRssiRaw = "";
        public String wifiCipher = "";
        public String wifiDhcp = "";
        public String wifiMask = "";
        public String wifiGateway = "";
        public String wifiDns = "";
        public String netConnType = "";

        // 系统运行状态（root telnet /proc）
        public long uptimeSec = 0;
        public int memTotalKb = 0, memFreeKb = 0, memCachedKb = 0;
        public String cpuFreqMhz = "";
        public String cpuGovernor = "";
        public String loadAvg = "";
        public boolean telnetOpen = false;
        public boolean upnpOpen = false;
        public boolean daemonRunning = false;
        public boolean v51Installed = false;
        public boolean v51Active = false;
        public String airplayDelayMs = "";
        public String dspPlaystate = "";
        public String dspUrlHost = "";

        public List<String[]> rows(boolean rootAvailable) {
            List<String[]> r = new ArrayList<>();
            // 1. 网络
            if (!wifiSsid.isEmpty()) {
                r.add(new String[]{"Wi-Fi SSID", wifiSsid});
                if (!wifiRssi.isEmpty()) r.add(new String[]{"Wi-Fi 信号强度", wifiRssi});
                if (!wifiCipher.isEmpty()) r.add(new String[]{"Wi-Fi 加密方式", wifiCipher});
                if (!wifiDhcp.isEmpty()) r.add(new String[]{"IP 分配方式", wifiDhcp});
                if (!wifiMask.isEmpty()) r.add(new String[]{"子网掩码", wifiMask});
                if (!wifiGateway.isEmpty()) r.add(new String[]{"网关 IP", wifiGateway});
                if (!wifiDns.isEmpty()) r.add(new String[]{"DNS 服务器", wifiDns});
                if (!netConnType.isEmpty()) r.add(new String[]{"网络连接类型", netConnType});
            } else {
                r.add(new String[]{"IP 地址", macScm.isEmpty() ? "--" : hostIp});
                if (!macScm.isEmpty()) r.add(new String[]{"主控 MAC 地址", macScm});
                r.add(new String[]{"Wi-Fi 详情（SSID/信号/掩码）", rootAvailable ? "未读取到" : "需 Root Telnet（阶段 1 解锁后可见）"});
            }
            // 2. 硬件与固件档案
            r.add(new String[]{"主控固件版本 (SCM)", fwScm});
            if (!fwPack.isEmpty()) r.add(new String[]{"功放板固件 (SpeakerPackage)", fwPack});
            if (!fwSmsc.isEmpty()) r.add(new String[]{"无线模块固件 (SMSC/BCO)", fwSmsc});
            if (!snScm.isEmpty()) r.add(new String[]{"机身序列号 (SCM)", snScm});
            if (!snProduct.isEmpty()) r.add(new String[]{"产品序列号", snProduct});
            if (!macSmsc.isEmpty()) r.add(new String[]{"无线模块 MAC", macSmsc});

            // 3. 系统与运行状态
            r.add(new String[]{"Root Telnet (23)", telnetOpen ? "已开启" : "未开启"});
            r.add(new String[]{"UPnP QPlay (45678)", upnpOpen ? "已开启" : "未开启"});
            if (v51Installed) {
                r.add(new String[]{"QPlay 修复版本", "v5.1（进度条跳转 + 长地址下一曲修复）" + (v51Active ? " 运行中" : " 已安装未激活")});
            } else {
                r.add(new String[]{"连播与消噪守护", daemonRunning ? "运行中（v4 旧版）" : "未运行（可在下方开启）"});
            }
            if (!cpuFreqMhz.isEmpty()) r.add(new String[]{"CPU 当前/最高频率", cpuFreqMhz});
            if (!loadAvg.isEmpty()) r.add(new String[]{"系统负载 (1/5/15 分钟)", loadAvg});
            if (memTotalKb > 0) {
                int usedMb = (memTotalKb - memFreeKb - memCachedKb) / 1024;
                int totalMb = memTotalKb / 1024;
                r.add(new String[]{"内存占用（不含缓存）", usedMb + " / " + totalMb + " MB"});
            }
            if (uptimeSec > 0) r.add(new String[]{"开机运行时长", formatUptime(uptimeSec)});
            if (!dspPlaystate.isEmpty()) r.add(new String[]{"音频引擎 (APServer) 状态", dspPlaystate});
            if (!dspUrlHost.isEmpty()) r.add(new String[]{"当前拉流服务器", dspUrlHost});
            if (!airplayDelayMs.isEmpty()) r.add(new String[]{"AirPlay 延迟偏移值", airplayDelayMs});
            r.add(new String[]{"屏幕显示语言", langLabel + " (" + langCode + ")"});
            if (!setupState.isEmpty()) r.add(new String[]{"配网模式状态", "SETUP_INACTIVE".equals(setupState) ? "正常（未进入配网热点）" : setupState});
            if (!sourcesList.isEmpty()) r.add(new String[]{"已注册音源", sourcesList});
            return r;
        }

        public String hostIp = "";

        private static String formatUptime(long s) {
            long d = s / 86400, h = (s % 86400) / 3600, m = (s % 3600) / 60;
            StringBuilder sb = new StringBuilder();
            if (d > 0) sb.append(d).append(" 天 ");
            if (h > 0 || d > 0) sb.append(h).append(" 小时 ");
            sb.append(m).append(" 分钟");
            return sb.toString();
        }
    }

    public static String langLabelForCode(String code) {
        if (code == null) return "简体中文";
        switch (code.trim()) {
            case "3": return "English（英文）";
            case "10": return "简体中文";
            case "11": return "繁體中文（繁体）";
            case "2": return "Deutsch（德文）";
            case "4": return "Español（西文）";
            case "5": return "Français（法文）";
            case "6": return "Italiano（意文）";
            case "9": return "日本語（日文）";
            case "12": return "한국어（韩文）";
            default: return "语言代码 " + code;
        }
    }

    /** 从 8090 读取硬件信息、语言、音源、设置状态（无需 Root） */
    public static Info readBasic(String host) {
        Info in = new Info();
        in.hostIp = host;
        in.telnetOpen = open(host, 23, 1200);
        in.upnpOpen = open(host, 45678, 1200);

        String infoXml = httpGet(host, 8090, "/info", 2500);
        if (infoXml != null) {
            in.name = firstMatch(infoXml, "<name>(.*?)</name>");
            // 解码 UTF-8 传输文本（Bose XML 默认 ISO 输出中文时根据编码处理）
            Matcher cm = Pattern.compile("<component>(.*?)</component>", Pattern.DOTALL).matcher(infoXml);
            while (cm.find()) {
                String blk = cm.group(1);
                String cat = firstMatch(blk, "<componentCategory>(.*?)</componentCategory>");
                String ver = firstMatch(blk, "<softwareVersion>(.*?)</softwareVersion>");
                String sn = firstMatch(blk, "<serialNumber>(.*?)</serialNumber>");
                if ("SCM".equals(cat)) { in.fwScm = shortenVer(ver); in.snScm = sn; }
                else if ("PackagedProduct".equals(cat)) { in.snProduct = sn; }
                else if ("SpeakerPackage".equals(cat)) { in.fwPack = ver; }
                else if ("SMSC".equals(cat)) { in.fwSmsc = shortenVer(ver); in.snSmsc = sn; }
            }
            Matcher nm = Pattern.compile("<networkInfo[^>]*type=\"SCM\"[^>]*>.*?<macAddress>(.*?)</macAddress>").matcher(infoXml);
            if (nm.find()) in.macScm = nm.group(1);
            Matcher sm = Pattern.compile("<networkInfo[^>]*type=\"SMSC\"[^>]*>.*?<macAddress>(.*?)</macAddress>").matcher(infoXml);
            if (sm.find()) in.macSmsc = sm.group(1);
        }

        String langXml = httpGet(host, 8090, "/language", 2000);
        if (langXml != null) {
            String c = firstMatch(langXml, "<sysLanguage>(.*?)</sysLanguage>");
            if (!c.isEmpty()) {
                in.langCode = c;
                in.langLabel = langLabelForCode(c);
            }
        }

        String setup = httpGet(host, 8090, "/setup", 2000);
        if (setup != null) in.setupState = firstMatch(setup, "state=\"([^\"]+)\"");

        String src = httpGet(host, 8090, "/sources", 2000);
        if (src != null) {
            StringBuilder sb = new StringBuilder();
            Matcher sm = Pattern.compile("source=\"([^\"]+)\"[^>]*status=\"([^\"]+)\"").matcher(src);
            while (sm.find()) {
                if (sb.length() > 0) sb.append("  ·  ");
                sb.append(SoundTouchApi.sourceLabel(sm.group(1))).append("(").append(sm.group(2)).append(")");
            }
            in.sourcesList = sb.toString();
        }
        return in;
    }

    /** 有 Root Telnet 时，一次性拉取 Wi-Fi BCO 参数、CPU/内存/负载、守护状态 */
    public static void fillRootDetails(Info in, String host) {
        if (!in.telnetOpen) return;

        // 一次 telnet 会话里完成：发 17000 命令给 BoseApp -> 等待 BCO 返回 -> 直接读 logread 最新值 -> 读系统指标
        String bcoCmds =
            "airplay get SSID\\n" +
            "airplay get rssi level\\n" +
            "airplay get wpa cipher\\n" +
            "airplay get bco dhcp\\n" +
            "airplay get connection type\\n" +
            "airplay get ip profile\\n" +
            "airplay get audio delay\\n" +
            "audiopath playstate\\n" +
            "audiopath geturl\\n";

        String cmd =
            "mkdir -p /tmp/dinfo; printf '" + bcoCmds + "' > /tmp/dinfo/q.txt; " +
            "(cat /tmp/dinfo/q.txt; sleep 2) | busybox nc -w 4 127.0.0.1 17000 >/dev/null 2>&1; " +
            "sleep 1; " +
            "echo '===MARK_LOG==='; logread | grep -A 2 'BCO OUTPUT' | tail -100; " +
            "echo '===MARK_SYS==='; " +
            "cat /proc/uptime; " +
            "grep -E 'MemTotal|MemFree|Cached:' /proc/meminfo; " +
            "cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq 2>/dev/null; " +
            "cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_max_freq 2>/dev/null; " +
            "cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null; " +
            "cat /proc/loadavg; " +
            "route -n | head -5; cat /etc/resolv.conf | grep nameserver; " +
            "ps | grep qplay_fix_daemo | grep -v grep | head -1; " +
            "test -s /mnt/nv/qplay51/wave-bridge && echo V51_INSTALLED=yes || echo V51_INSTALLED=no; " +
            "test -s /tmp/qplay_fix/native.ok && echo V51_NATIVE=yes || echo V51_NATIVE=no; " +
            "pidof wave-bridge >/dev/null 2>&1 && echo V51_BRIDGE=up || echo V51_BRIDGE=down; " +
            "echo '===DSP_STATE==='; echo 'audiopath playstate' | busybox nc -w 2 127.0.0.1 17000; " +
            "echo '===DSP_URL==='; echo 'audiopath geturl' | busybox nc -w 2 127.0.0.1 17000; " +
            "echo '===MARK_END==='\n";

        String out = runTelnetScript(host, cmd);
        if (out == null) return;

        // 解析 BCO 标签与紧随其后的日志值（标签行与值行相隔一行 syslog 头）
        Matcher m = Pattern.compile("<BCO OUTPUT ([^>]+)>[^\\n]*\\n[^\\n]*INFO\\]([^\\r\\n]*)").matcher(out);
        while (m.find()) {
            String tag = m.group(1).trim();
            String val = m.group(2).trim();
            if (tag.contains("Current SSID") && !val.isEmpty()) in.wifiSsid = val;
            else if (tag.contains("RSSI Band") && !val.isEmpty()) {
                in.wifiRssiRaw = val;
                in.wifiRssi = translateRssi(val);
            }
            else if (tag.contains("WPA Cipher") && !val.isEmpty()) in.wifiCipher = val;
            else if (tag.contains("DHCP") && !val.isEmpty()) in.wifiDhcp = ("ON".equalsIgnoreCase(val) ? "DHCP 自动获取 (ON)" : val);
            else if ((tag.contains("Connection Type") || tag.contains("Connnection Type")) && !val.isEmpty()) {
                in.netConnType = val.replace("WIFI_CONNECTION", "Wi-Fi 无线").replace("ETHERNET", "有线以太网");
            }
        }
        // AirPlay 延迟偏移值（CnE Read Result path="cneGroup/AirTunesSetTimelineOffset）
        Matcher dm = Pattern.compile("AirTunesSetTimelineOffset[^\\n]*\\n[^\\n]*INFO\\]\\s*(-?\\d+)").matcher(out);
        String lastDelay = "";
        while (dm.find()) lastDelay = dm.group(1);
        if (!lastDelay.isEmpty()) {
            try {
                int v = Integer.parseInt(lastDelay);
                // 原始时间线偏移（微秒量级刻度），同时换算毫秒展示更直观
                in.airplayDelayMs = String.format(java.util.Locale.US, "%.1f ms（原始刻度 %d）", v / 1000.0, v);
            } catch (Exception ignored) {}
        }

        // 网关和 DNS（系统节点最准）
        Matcher gw = Pattern.compile("0\\.0\\.0\\.0\\s+(\\d+\\.\\d+\\.\\d+\\.\\d+)").matcher(out);
        if (gw.find()) in.wifiGateway = gw.group(1);
        Matcher dns = Pattern.compile("nameserver\\s+(\\d+\\.\\d+\\.\\d+\\.\\d+)").matcher(out);
        if (dns.find()) in.wifiDns = dns.group(1);
        Matcher mk = Pattern.compile("<BCO OUTPUT BCO Mask>.*?INFO\\]\\s*([^\\r\\n]+)", Pattern.DOTALL).matcher(out);
        String lastMask = "";
        while (mk.find()) lastMask = mk.group(1).trim();
        if (!lastMask.isEmpty() && lastMask.matches("\\d+\\.\\d+\\.\\d+\\.\\d+")) in.wifiMask = lastMask;

        String sysPart = out.contains("===MARK_SYS===") ? out.substring(out.indexOf("===MARK_SYS===")) : out;
        String up = firstLine(sysPart);
        if (up != null) {
            try { in.uptimeSec = (long) Double.parseDouble(up.trim().split("\\s+")[0]); } catch (Exception ignored) {}
        }
        String mt = firstMatch(sysPart, "MemTotal:\\s+(\\d+)\\s*kB");
        String mf = firstMatch(sysPart, "MemFree:\\s+(\\d+)\\s*kB");
        String mc = firstMatch(sysPart, "Cached:\\s+(\\d+)\\s*kB");
        if (!mt.isEmpty()) in.memTotalKb = Integer.parseInt(mt);
        if (!mf.isEmpty()) in.memFreeKb = Integer.parseInt(mf);
        if (!mc.isEmpty()) in.memCachedKb = Integer.parseInt(mc);

        String curF = firstMatch(sysPart, "(?m)^\\s*(\\d{6,7})\\s*$");
        String maxF = lastMatch(sysPart, "(?m)^\\s*(\\d{6,7})\\s*$");
        if (!curF.isEmpty()) {
            long cMhz = Long.parseLong(curF) / 1000;
            long mxMhz = maxF.isEmpty() ? cMhz : Long.parseLong(maxF) / 1000;
            in.cpuFreqMhz = cMhz + " MHz / " + mxMhz + " MHz";
        }
        if (sysPart.contains("performance")) in.cpuGovernor = "performance";
        else if (sysPart.contains("ondemand")) in.cpuGovernor = "ondemand";
        if (!in.cpuGovernor.isEmpty() && !in.cpuFreqMhz.isEmpty()) in.cpuFreqMhz += " (" + in.cpuGovernor + ")";

        Matcher lm = Pattern.compile("(\\d+\\.\\d+\\s+\\d+\\.\\d+\\s+\\d+\\.\\d+)\\s+\\d+/\\d+").matcher(sysPart);
        if (lm.find()) in.loadAvg = lm.group(1);

        in.daemonRunning = sysPart.contains("qplay_fix_daemo");
        in.v51Installed = sysPart.contains("V51_INSTALLED=yes");
        in.v51Active = in.v51Installed && sysPart.contains("V51_NATIVE=yes") && sysPart.contains("V51_BRIDGE=up");

        // 解析音频引擎状态与当前流地址（来自 telnet 命令标准输出，不走 syslog）
        String dspSt = firstMatch(out, "===DSP_STATE===\\s*([\\s\\S]*?)===DSP_URL===");
        if (!dspSt.isEmpty()) {
            Matcher pm = Pattern.compile("(STATE_[A-Z]+)").matcher(dspSt);
            String last = "";
            while (pm.find()) last = pm.group(1);
            if (!last.isEmpty()) in.dspPlaystate = translateDspState(last);
        }
        String dspUrl = firstMatch(out, "===DSP_URL===\\s*([\\s\\S]*?)===MARK_END===");
        if (!dspUrl.isEmpty()) {
            Matcher um = Pattern.compile("https?://([^/\\s\\r\\n]+)").matcher(dspUrl);
            if (um.find()) in.dspUrlHost = um.group(1);
        }
    }

    private static String translateDspState(String st) {
        if (st == null) return "";
        if (st.startsWith("STATE_PLAYING")) return "正在解码播放 (PLAYING)";
        if (st.startsWith("STATE_BUFFERING")) return "正在缓冲 (BUFFERING)";
        if (st.startsWith("STATE_STOPPED")) return "已停止 (STOPPED)";
        if (st.startsWith("STATE_PAUSED")) return "已暂停 (PAUSED)";
        if (st.startsWith("STATE_ERROR")) return "播放错误 (" + st + ")";
        return st;
    }

    private static String translateRssi(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        if (raw.contains("EXCELLENT") || raw.contains("100")) return "极佳 Excellent";
        if (raw.contains("GOOD")) {
            if (raw.contains("36")) return "良好 Good（信号强）";
            return "良好 Good";
        }
        if (raw.contains("MARGINAL")) return "一般 Marginal（信号偏弱）";
        if (raw.contains("WEAK") || raw.contains("POOR")) return "较弱 Weak（建议靠近路由器）";
        if (raw.contains("NO_SIGNAL") || raw.contains("NONE")) return "无信号";
        return raw.replace("RSSI_LQ_", "").replace("_", " ");
    }

    private static String firstLine(String s) {
        for (String l : s.split("\\r?\\n")) {
            String t = l.trim();
            if (!t.isEmpty() && t.matches("^[\\d.]+\\s+[\\d.]+")) return t;
        }
        return null;
    }

    private static String shortenVer(String v) {
        if (v == null) return "";
        String s = v.trim();
        int sp = s.indexOf(' ');
        String first = sp > 0 ? s.substring(0, sp) : s;
        return first;
    }

    private static String firstMatch(String s, String regex) {
        if (s == null) return "";
        Matcher m = Pattern.compile(regex, Pattern.DOTALL).matcher(s);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String lastMatch(String s, String regex) {
        if (s == null) return "";
        Matcher m = Pattern.compile(regex, Pattern.DOTALL).matcher(s);
        String last = "";
        while (m.find()) last = m.group(1).trim();
        return last;
    }

    public static boolean open(String h, int port, int timeoutMs) {
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress(h, port), timeoutMs);
            s.close();
            return true;
        } catch (Exception e) { return false; }
    }

    public static String httpGet(String host, int port, String path, int timeoutMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://" + host + ":" + port + path).openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setUseCaches(false);
            c.setRequestProperty("Connection", "close");
            InputStream is = c.getInputStream();
            byte[] b = new byte[8192];
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            int n;
            while ((n = is.read(b)) > 0) bos.write(b, 0, n);
            is.close();
            // Bose 老固件 XML 中文字符常以原始字节发送，按 UTF-8 读取
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    public static String httpPostXml(String host, int port, String path, String body, int timeoutMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://" + host + ":" + port + path).openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setUseCaches(false);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/xml");
            c.setRequestProperty("Connection", "close");
            c.setDoOutput(true);
            byte[] b = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(b.length);
            OutputStream os = c.getOutputStream();
            os.write(b);
            os.close();
            InputStream is = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            if (is != null) {
                byte[] buf = new byte[2048]; int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                is.close();
            }
            return c.getResponseCode() + ":" + new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "-1:" + e.getMessage();
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** 执行一段 shell 脚本到音箱 telnet 并返回唯一结束标记前的完整输出 */
    public static String runTelnetScript(String host, String scriptBody) {
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress(host, 23), 3000);
            s.setSoTimeout(35000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();

            readUntilContains(in, "login:", 3000);
            out.write("root\n".getBytes("UTF-8"));
            out.flush();
            Thread.sleep(300);
            drainAvailable(in);

            String marker = "__DINFO_DONE_9281__";
            // 将整段脚本 Base64 编码后传输，彻底避免引号/换行转义错乱
            String b64 = base64Encode(scriptBody.getBytes("UTF-8"));
            StringBuilder setup = new StringBuilder();
            // 按 512 字节分块追加写入 base64 文件，避免单行超长
            setup.append("rm -f /tmp/_d.b64 /tmp/_d.sh\n");
            for (int i = 0; i < b64.length(); i += 512) {
                String chunk = b64.substring(i, Math.min(b64.length(), i + 512));
                setup.append("echo -n '").append(chunk).append("' >> /tmp/_d.b64\n");
            }
            setup.append("busybox base64 -d /tmp/_d.b64 > /tmp/_d.sh && sh /tmp/_d.sh ; echo ").append(marker).append("\n");
            out.write(setup.toString().getBytes("UTF-8"));
            out.flush();

            // 跳过包含回显标记的第一行（脚本写入行），直接找标记独立出现在输出尾部的位置
            String all = readUntilMarkerLine(in, marker, 32000);
            return all;
        } catch (Exception e) {
            return null;
        } finally {
            if (s != null) try { s.close(); } catch (Exception ignored) {}
        }
    }

    /** 一键网络诊断：让音箱自检 IP 获取、DNS 解析、到 Bose 云端连通性 */
    public static String netAnalysis(String host) {
        String script =
            "printf 'net analysis\\nexit\\n' | busybox nc -w 2 127.0.0.1 17000 >/dev/null 2>&1; " +
            "sleep 3; logread | grep -E 'Do we have an IP|Can we|Network Analysis:' | tail -5; echo __NA_END__\n";
        String out = runTelnetScript(host, script);
        if (out == null) return "诊断失败：telnet 无响应";
        StringBuilder sb = new StringBuilder();
        if (out.contains("Do we have an IP address? Yes")) sb.append("✔ IP 地址获取正常\n"); else sb.append("✘ IP 地址异常\n");
        if (out.contains("resolve Marge's IP address? Yes")) sb.append("✔ 外网域名解析 (DNS) 正常\n"); else sb.append("✘ DNS 域名解析失败\n");
        if (out.contains("ping Marge? Yes")) sb.append("✔ 外网网络连通 (Ping) 正常\n"); else sb.append("✘ 外网 Ping 不通\n");
        if (out.contains("connect to Marge? Yes")) sb.append("✔ 云端服务器连接正常"); else sb.append("✘ 云端服务器连接失败");
        return sb.toString();
    }

    /** 安装（从 APK assets 写入）并启动连播/消噪守护，并设置开机自启；若已安装则重启守护 */
    public static String manageDaemon(android.content.Context ctx, String host, String action) {
        // 安全保护：Mac 端修复的 QPlay v5.1（进度条跳转 + 长地址下一曲修复）复用了同一个守护脚本路径
        // /mnt/nv/qplay_fix_daemon.sh，旧版 APP 若继续写入 v4 脚本会把 v5.1 覆盖降级。这里先检测 v5.1。
        String probe = runTelnetScript(host, "test -s /mnt/nv/qplay51/wave-bridge && echo V51_PRESENT || echo V51_ABSENT\n");
        if (probe != null && probe.contains("V51_PRESENT")) {
            return "检测到本机已安装 QPlay v5.1（进度条跳转 + 长地址下一曲修复 + 连播守护）。\n" +
                   "为避免把 v5.1 覆盖回 v4，旧版守护的「安装/修复」与「停止」按钮已自动禁用。\n" +
                   "v5.1 由 /mnt/nv/qplay_fix_daemon.sh 开机自动拉起，可用仓库 qplay-v5.1/ 目录下的 wave.py status/install/restore 管理。";
        }
        StringBuilder script = new StringBuilder();
        if ("stop".equals(action)) {
            script.append("pkill -f qplay_fix_daemon.sh 2>/dev/null || kill $(cat /tmp/qplay_fix/daemon.pid 2>/dev/null) 2>/dev/null; rm -f /tmp/qplay_fix/daemon.pid; echo __DAEMON_STOPPED__\n");
            String r = runTelnetScript(host, script.toString());
            return r != null && r.contains("__DAEMON_STOPPED__") ? "已停止连播与消噪守护" : "停止失败";
        }

        // 推入最新守护脚本
        try {
            byte[] b64 = base64Encode(readAssetBytes(ctx, "qplay_daemon.sh").getBytes("UTF-8")).getBytes("UTF-8");
            String b64str = new String(b64, "UTF-8");
            script.append("rm -f /tmp/dm.b64 /mnt/nv/qplay_fix_daemon.sh\n");
            for (int i = 0; i < b64str.length(); i += 512) {
                script.append("echo -n '").append(b64str.substring(i, Math.min(b64str.length(), i + 512))).append("' >> /tmp/dm.b64\n");
            }
            script.append("busybox base64 -d /tmp/dm.b64 > /mnt/nv/qplay_fix_daemon.sh && chmod 755 /mnt/nv/qplay_fix_daemon.sh\n");
        } catch (Exception e) {
            return "读取内置守护脚本失败：" + e.getMessage();
        }
        script.append(
            "rm -f /tmp/qplay_fix/daemon.pid; pkill -f qplay_fix_daemon.sh 2>/dev/null; " +
            "mount -o remount,rw / ; " +
            "grep -q qplay_fix_daemon /etc/init.d/shelby_local || echo '    /mnt/nv/qplay_fix_daemon.sh >/dev/null 2>&1 &' >> /etc/init.d/shelby_local ; " +
            "sync ; mount -o remount,ro / ; " +
            "setsid /mnt/nv/qplay_fix_daemon.sh >/dev/null 2>&1 < /dev/null & " +
            "sleep 2; ps | grep qplay_fix_daemo | grep -v grep && echo __DAEMON_OK__\n"
        );
        String r = runTelnetScript(host, script.toString());
        return r != null && r.contains("__DAEMON_OK__") ? "✔ 连播与消噪守护已安装/重启成功（开机自动启动）" : "安装异常，请重试";
    }

    private static String readAssetBytes(android.content.Context ctx, String name) throws Exception {
        InputStream in = ctx.getAssets().open(name);
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[4096]; int n;
        while ((n = in.read(b)) > 0) bos.write(b, 0, n);
        in.close();
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static String base64Encode(byte[] data) {
        String alpha = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder sb = new StringBuilder((data.length + 2) / 3 * 4);
        for (int i = 0; i < data.length; i += 3) {
            int b0 = data[i] & 0xFF;
            int b1 = (i + 1 < data.length) ? (data[i + 1] & 0xFF) : 0;
            int b2 = (i + 2 < data.length) ? (data[i + 2] & 0xFF) : 0;
            sb.append(alpha.charAt(b0 >> 2));
            sb.append(alpha.charAt(((b0 & 3) << 4) | (b1 >> 4)));
            sb.append(i + 1 < data.length ? alpha.charAt(((b1 & 15) << 2) | (b2 >> 6)) : '=');
            sb.append(i + 2 < data.length ? alpha.charAt(b2 & 63) : '=');
        }
        return sb.toString();
    }

    private static void drainAvailable(InputStream in) {
        try {
            byte[] b = new byte[1024];
            while (in.available() > 0) {
                if (in.read(b) < 0) break;
            }
        } catch (Exception ignored) {}
    }

    private static void readUntilContains(InputStream in, String token, long ms) {
        StringBuilder sb = new StringBuilder();
        long end = System.currentTimeMillis() + ms;
        byte[] b = new byte[1024];
        try {
            while (System.currentTimeMillis() < end) {
                if (in.available() > 0) {
                    int n = in.read(b);
                    if (n < 0) return;
                    sb.append(new String(b, 0, n, "UTF-8"));
                    if (sb.indexOf(token) >= 0) return;
                } else Thread.sleep(25);
            }
        } catch (Exception ignored) {}
    }

    private static String readUntilMarkerLine(InputStream in, String marker, long ms) {
        StringBuilder sb = new StringBuilder();
        long end = System.currentTimeMillis() + ms;
        byte[] b = new byte[2048];
        try {
            while (System.currentTimeMillis() < end) {
                if (in.available() > 0) {
                    int n = in.read(b);
                    if (n < 0) break;
                    sb.append(new String(b, 0, n, "UTF-8"));
                    // 检查是否有独占一行的 marker（前面是 \n 后面是 \r 或 \n）
                    String cur = sb.toString();
                    int idx = cur.indexOf("\n" + marker);
                    if (idx >= 0) {
                        return cur.substring(0, idx);
                    }
                } else Thread.sleep(40);
            }
        } catch (Exception ignored) {}
        String cur = sb.toString();
        int p = cur.lastIndexOf("===MARK_SYS===");
        return p >= 0 ? cur : null;
    }
}
