package com.wavetouch.app;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

public class SoundTouchApi {
    public static class State {
        public String deviceId = "";
        public String name = "Bose Wave SoundTouch";
        public String fwVersion = "";
        public String source = "STANDBY";
        public String track = "";
        public String artist = "";
        public String album = "";
        public String stationName = "";
        public String description = "";
        public String artUrl = "";
        public String playStatus = "STOP_STATE";
        public int volume = 0;
        public boolean mute = false;
        public int bass = 0;
        public long offsetSec = 0;
        public long totalSec = 0;
        public String uri = "";
        public String formatHint = "";
        public String location = "";
        public long updatedAt = 0;
        public boolean online = false;
    }

    public volatile String host;
    public int httpPort = 8090;
    public int upnpPort = 45678;
    private volatile long lastInfoFetch = 0;
    private volatile String cachedName = "";
    private volatile String cachedFw = "";
    private volatile String cachedDeviceId = "";

    // 串行化 8090 请求：避免多线程同时打到单线程的 BoseApp HTTP 服务导致连接排队堵死按键
    private final Object apiLock = new Object();

    public SoundTouchApi(String host) {
        this.host = host;
    }

    private String http(String method, int port, String path, String body, int timeoutMs) throws Exception {
        synchronized (apiLock) { return httpInner(method, port, path, body, timeoutMs); }
    }
    private String httpInner(String method, int port, String path, String body, int timeoutMs) throws Exception {
        URL u = new URL("http://" + host + ":" + port + path);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setUseCaches(false);
        c.setRequestProperty("Connection", "close"); // 强制每次短连接，避免 Keep-Alive 占住 BoseApp 连接槽
        c.setRequestMethod(method);
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/xml");
            byte[] b = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(b.length);
            OutputStream os = c.getOutputStream();
            os.write(b);
            os.close();
        }
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
        }
        c.disconnect();
        if (code >= 400 && sb.toString().isEmpty()) {
            throw new Exception("HTTP " + code);
        }
        return sb.toString();
    }

    private Element parseXml(String xml) throws Exception {
        if (xml == null || xml.trim().isEmpty()) return null;
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(false);
        dbf.setExpandEntityReferences(false);
        return dbf.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(xml.getBytes("UTF-8"))).getDocumentElement();
    }

    private String tag(Element root, String name) {
        if (root == null) return "";
        NodeList nl = root.getElementsByTagName(name);
        if (nl.getLength() > 0) {
            String t = nl.item(0).getTextContent();
            return t == null ? "" : t.trim();
        }
        return "";
    }

    private Element child(Element root, String name) {
        if (root == null) return null;
        NodeList nl = root.getElementsByTagName(name);
        if (nl.getLength() > 0) return (Element) nl.item(0);
        return null;
    }

    private int safeInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    /**
     * 轮询音箱状态：串行访问 8090，绝不让慢请求堆积阻塞按键。
     * 若前一次轮询还没完成则直接跳过本轮（通过 tryLock 在调用层实现）。
     */
    public State pollState() {
        State s = new State();
        {
            // 1. 现在播放（最重要）
            String np = null;
            try {
                np = http("GET", httpPort, "/now_playing", null, 2500);
                Element nr = parseXml(np);
                s.online = true;
                if (nr != null) {
                    s.source = nr.getAttribute("source");
                    s.track = tag(nr, "track");
                    s.artist = tag(nr, "artist");
                    s.album = tag(nr, "album");
                    s.stationName = tag(nr, "stationName");
                    s.description = tag(nr, "description");
                    s.artUrl = tag(nr, "art");
                    s.playStatus = tag(nr, "playStatus");
                    s.formatHint = tag(nr, "format");
                    String off = tag(nr, "offset");
                    s.offsetSec = safeInt(off, 0);
                    Element ci = child(nr, "ContentItem");
                    if (ci != null) {
                        s.location = ci.getAttribute("location");
                        if (s.formatHint.isEmpty()) s.formatHint = ci.getAttribute("source");
                    }
                }
            } catch (Exception ignored) {}

            if (!s.online) {
                s.track = "未连接音箱";
                s.artist = "点击右上角【设备 IP】→【自动搜索】查找局域网音箱";
                return s;
            }

            // 2. 音量（每次都取，保证拖动音量反馈快）
            try {
                String v = http("GET", httpPort, "/volume", null, 2000);
                Element vr = parseXml(v);
                s.volume = safeInt(tag(vr, "targetvolume"), 0);
                s.mute = "true".equalsIgnoreCase(tag(vr, "muteenabled"));
            } catch (Exception ignored) {}

            // 3. 设备名 / 固件 / Bass（低频缓存更新，减少请求数）
            long now = System.currentTimeMillis();
            if (now - lastInfoFetch > 15000 || cachedName.isEmpty()) {
                lastInfoFetch = now;
                try {
                    Element ir = parseXml(http("GET", httpPort, "/info", null, 2000));
                    if (ir != null) {
                        String nm = tag(ir, "name");
                        if (!nm.isEmpty()) cachedName = nm;
                        cachedDeviceId = ir.getAttribute("deviceID");
                        String fw = tag(ir, "softwareVersion");
                        if (fw.length() > 10) fw = fw.substring(0, 10);
                        cachedFw = fw;
                    }
                } catch (Exception ignored) {}
                try {
                    Element br = parseXml(http("GET", httpPort, "/bass", null, 1500));
                    s.bass = safeInt(tag(br, "targetbass"), 0);
                } catch (Exception ignored) {}
            }
            s.name = cachedName.isEmpty() ? "Bose SoundTouch" : cachedName;
            s.fwVersion = cachedFw;
            s.deviceId = cachedDeviceId;

            // 4. UPnP 45678 媒体信息（独立于 BoseApp 进程，永不卡 8090！）
            try {
                String mi = soap("GetMediaInfo");
                if (mi != null) {
                    Matcher m = Pattern.compile("<(?:CurrentURI|TrackURI)>(.*?)</(?:CurrentURI|TrackURI)>").matcher(mi);
                    while (m.find()) {
                        String u = decodeXml(m.group(1));
                        if (u.startsWith("http")) { s.uri = u; break; }
                    }
                    Matcher mt = Pattern.compile("<CurrentURIMetaData>(.*?)</CurrentURIMetaData>").matcher(mi);
                    if (mt.find() && s.track.isEmpty()) {
                        String meta = decodeXml(mt.group(1));
                        Matcher tt = Pattern.compile("<dc:title>(.*?)</dc:title>").matcher(meta);
                        if (tt.find()) s.track = tt.group(1);
                        Matcher at = Pattern.compile("<dc:creator>(.*?)</dc:creator>").matcher(meta);
                        if (at.find()) s.artist = at.group(1);
                    }
                }
                String pos = soap("GetPositionInfo");
                if (pos != null) {
                    Matcher kd = Pattern.compile("<TrackDuration>(.*?)</TrackDuration>").matcher(pos);
                    if (kd.find()) s.totalSec = parseHms(kd.group(1));
                    Matcher kr = Pattern.compile("<RelTime>(.*?)</RelTime>").matcher(pos);
                    if (kr.find()) {
                        long rt = parseHms(kr.group(1));
                        if (rt >= 0) s.offsetSec = rt;
                    }
                }
                String ti = soap("GetTransportInfo");
                if (ti != null) {
                    Matcher ms = Pattern.compile("<CurrentTransportState>(.*?)</CurrentTransportState>").matcher(ti);
                    if (ms.find()) {
                        String st = ms.group(1);
                        // 若 BoseApp 报 INVALID_SOURCE 但 UPnP 正在播 QPlay，把 UI 状态对齐为 QPlay 播放中
                        if ("PLAYING".equals(st)) {
                            s.playStatus = "PLAY_STATE";
                            if (s.source == null || s.source.equals("INVALID_SOURCE") || s.source.equals("STANDBY")) {
                                s.source = "DLNA";
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}

            // QPlay 曲名兜底：UPnP 在播但 BoseApp 没给 track 时，从 URL 文件名或缓存解析
            if ((s.track.isEmpty() || s.source.equals("DLNA")) && s.uri != null && !s.uri.isEmpty()) {
                String u = s.uri;
                int q = u.indexOf('?');
                String path = q > 0 ? u.substring(0, q) : u;
                int sl = path.lastIndexOf('/');
                String fn = sl >= 0 ? path.substring(sl + 1) : path;
                if (s.track.isEmpty() || s.track.equals(s.name)) {
                    s.track = fn.isEmpty() ? "QQ 音乐 QPlay 推送" : fn;
                    if (s.artist.isEmpty()) s.artist = "DLNA / QPlay 推送";
                }
            }
        }

        if (s.track == null || s.track.isEmpty()) {
            s.track = !s.stationName.isEmpty() ? s.stationName : !s.description.isEmpty() ? s.description : s.name;
        }
        if (s.artist == null || s.artist.isEmpty()) {
            s.artist = !s.album.isEmpty() ? s.album : sourceLabel(s.source);
        }
        s.updatedAt = System.currentTimeMillis();
        return s;
    }

    private static String decodeXml(String s) {
        return s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"");
    }

    private long parseHms(String s) {
        try {
            s = s.trim();
            if (s.startsWith("NOT_IMPLEMENTED")) return 0;
            String[] p = s.split(":");
            if (p.length == 3) {
                long h = Long.parseLong(p[0]);
                long m = Long.parseLong(p[1]);
                long sec = Long.parseLong(p[2].split("\\.")[0]);
                return h * 3600 + m * 60 + sec;
            }
            return 0;
        } catch (Exception e) { return 0; }
    }

    private String soap(String action) {
        String env = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + action +
                " xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID></u:" + action + "></s:Body></s:Envelope>";
        return soapRaw(action, env, 1500);
    }

    public String soapRaw(String action, String fullEnvelope, int timeoutMs) {
        try {
            URL u = new URL("http://" + host + ":" + upnpPort + "/UD/BO5EBO5E-F00D-F00D-FEED-000C8ADBE1B2?2");
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setUseCaches(false);
            c.setRequestProperty("Connection", "close");
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
            c.setRequestProperty("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#" + action + "\"");
            c.setDoOutput(true);
            byte[] b = fullEnvelope.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(b.length);
            OutputStream os = c.getOutputStream();
            os.write(b);
            os.close();
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (is == null) { c.disconnect(); return null; }
            BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) sb.append(l);
            br.close();
            c.disconnect();
            return sb.toString();
        } catch (Exception e) { return null; }
    }

    public static String sourceLabel(String src) {
        if (src == null) return "";
        switch (src) {
            case "STANDBY": return "待机 Standby";
            case "LOCAL": return "本地 CD / 媒体";
            case "AUX": return "AUX 线路输入";
            case "AIRPLAY": return "AirPlay 1";
            case "INTERNET_RADIO": return "网络电台";
            case "SPOTIFY": return "Spotify";
            case "DLNA": return "QQ 音乐 QPlay / DLNA";
            case "INVALID_SOURCE": return "网络推流播放中";
            default: return src;
        }
    }

    /**
     * 发送实体按键：press + release（实测这台 BoseApp 0.07s 响应）
     */
    public boolean key(String key) {
        synchronized (apiLock) {
            boolean ok1 = false;
            try {
                http("POST", httpPort, "/key", "<key state=\"press\" sender=\"Gabbo\">" + key + "</key>", 2500);
                ok1 = true;
            } catch (Exception ignored) {}
            try { Thread.sleep(60); } catch (Exception ignored) {}
            try {
                http("POST", httpPort, "/key", "<key state=\"release\" sender=\"Gabbo\">" + key + "</key>", 1500);
            } catch (Exception ignored) {}
            return ok1;
        }
    }

    /** 仅发送 press（实测音箱最快响应方式，0.06 秒） */
    public boolean keyPressOnly(String key) {
        synchronized (apiLock) {
            try {
                http("POST", httpPort, "/key", "<key state=\"press\" sender=\"Gabbo\">" + key + "</key>", 2500);
                return true;
            } catch (Exception e) {
                return false;
            }
        }
    }

    public void setVolume(int v) {
        if (v < 0) v = 0;
        if (v > 100) v = 100;
        synchronized (apiLock) {
            try { http("POST", httpPort, "/volume", "<volume>" + v + "</volume>", 2500); } catch (Exception ignored) {}
        }
    }

    public void volumeStep(int delta) {
        // 用按键加减音量，不怕并发覆盖目标值
        keyPressOnly(delta > 0 ? "VOLUME_UP" : "VOLUME_DOWN");
    }

    public void setBass(int b) {
        if (b < -9) b = -9;
        if (b > 0) b = 0;
        synchronized (apiLock) {
            try { http("POST", httpPort, "/bass", "<bass>" + b + "</bass>", 2500); } catch (Exception ignored) {}
        }
    }

    /**
     * 切源说明：这台固件的 POST /select 会同步等待音频通道切换（AUX 可达 60 秒，AirPlay 约 4 秒），
     * 因此调用方必须在独立后台线程执行，且这里把 HTTP 读超时设为 8 秒防止永久占用资源。
     * 仅对 AIRPLAY / INTERNET_RADIO 推荐用 /select；其他场景优先按键。
     */
    public void selectSourceAsync(String source, String location) {
        String loc = location == null ? "" : location;
        String xml = "<ContentItem source=\"" + source + "\" location=\"" + loc + "\" sourceAccount=\"\"/>";
        try {
            // 不走 apiLock，避免 /select 慢响应把按键锁死！
            httpNoLock("POST", httpPort, "/select", xml, 1500, 8000);
        } catch (Exception ignored) {}
    }

    private String httpNoLock(String method, int port, String path, String body, int connTimeout, int readTimeout) throws Exception {
        URL u = new URL("http://" + host + ":" + port + path);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setConnectTimeout(connTimeout);
        c.setReadTimeout(readTimeout);
        c.setUseCaches(false);
        c.setRequestProperty("Connection", "close");
        c.setRequestMethod(method);
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/xml");
            byte[] b = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(b.length);
            OutputStream os = c.getOutputStream();
            os.write(b);
            os.close();
        }
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
        }
        c.disconnect();
        return sb.toString();
    }

    public String getSourcesXml() {
        try { return http("GET", httpPort, "/sources", null, 2500); } catch (Exception e) { return ""; }
    }
}
