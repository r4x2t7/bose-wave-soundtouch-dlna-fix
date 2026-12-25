package com.wavetouch.app;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
    }

    public String host;
    public int httpPort = 8090;

    public SoundTouchApi(String host) {
        this.host = host;
    }

    private String http(String method, int port, String path, String body) throws Exception {
        URL u = new URL("http://" + host + ":" + port + path);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setConnectTimeout(3500);
        c.setReadTimeout(4500);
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
        return sb.toString();
    }

    private Element parseXml(String xml) throws Exception {
        if (xml == null || xml.trim().isEmpty()) return null;
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(false);
        return dbf.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(xml.getBytes("UTF-8"))).getDocumentElement();
    }

    private String tag(Element root, String name) {
        if (root == null) return "";
        NodeList nl = root.getElementsByTagName(name);
        if (nl.getLength() > 0) return nl.item(0).getTextContent().trim();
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

    public State pollState() {
        State s = new State();
        try {
            String info = http("GET", httpPort, "/info", null);
            Element ir = parseXml(info);
            s.name = tag(ir, "name");
            s.deviceId = ir != null && ir.getAttribute("deviceID") != null ? ir.getAttribute("deviceID") : "";
            s.fwVersion = tag(ir, "softwareVersion");
            if (s.fwVersion.length() > 10) s.fwVersion = s.fwVersion.substring(0, 10);
        } catch (Exception ignored) {}

        try {
            String v = http("GET", httpPort, "/volume", null);
            Element vr = parseXml(v);
            String tv = vr != null && vr.getAttribute("deviceID") != null ? "" : "";
            s.volume = safeInt(tag(vr, "targetvolume"), 0);
            s.mute = "true".equalsIgnoreCase(tag(vr, "muteenabled"));
        } catch (Exception ignored) {}

        try {
            String b = http("GET", httpPort, "/bass", null);
            Element br = parseXml(b);
            s.bass = safeInt(tag(br, "targetbass"), 0);
        } catch (Exception ignored) {}

        try {
            String np = http("GET", httpPort, "/now_playing", null);
            Element nr = parseXml(np);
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
                    s.formatHint = ci.getAttribute("source");
                }
            }
        } catch (Exception ignored) {}

        // UPnP AVTransport GetPositionInfo / GetMediaInfo 取流地址与总时长
        try {
            String avtResp = soap("GetMediaInfo");
            if (avtResp != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("<(?:CurrentURI|TrackURI)>(.*?)</(?:CurrentURI|TrackURI)>").matcher(avtResp);
                while (m.find()) {
                    String u = decodeXml(m.group(1));
                    if (u.startsWith("http")) { s.uri = u; break; }
                }
            }
            String pos = soap("GetPositionInfo");
            if (pos != null) {
                int kd = pos.indexOf("<TrackDuration>");
                if (kd >= 0) {
                    int e = pos.indexOf("</TrackDuration>", kd);
                    s.totalSec = parseHms(pos.substring(kd + 14, e));
                }
                int kr = pos.indexOf("<RelTime>");
                if (kr >= 0) {
                    int e = pos.indexOf("</RelTime>", kr);
                    long rt = parseHms(pos.substring(kr + 8, e));
                    if (rt >= 0) s.offsetSec = rt;
                }
            }
        } catch (Exception ignored) {}

        if (s.track.isEmpty()) s.track = !s.stationName.isEmpty() ? s.stationName : !s.description.isEmpty() ? s.description : s.name;
        if (s.artist.isEmpty()) s.artist = !s.album.isEmpty() ? s.album : sourceLabel(s.source);
        s.updatedAt = System.currentTimeMillis();
        return s;
    }

    private static String decodeXml(String s) {
        return s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"");
    }

    private long parseHms(String s) {
        try {
            s = s.trim();
            if (s.startsWith("NOT_IMPLEMENTED") || s.startsWith("00:00:00")) return 0;
            String[] p = s.split(":");
            if (p.length == 3) return Long.parseLong(p[0]) * 3600 + Long.parseLong(p[1]) * 60 + Long.parseLong(p[2].split("\\.")[0]);
            return 0;
        } catch (Exception e) { return 0; }
    }

    private String soap(String action) {
        String env = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + action +
                " xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID></u:" + action + "></s:Body></s:Envelope>";
        try {
            URL u = new URL("http://" + host + ":45678/UD/BO5EBO5E-F00D-F00D-FEED-000C8ADBE1B2?2");
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(1500);
            c.setReadTimeout(1800);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
            c.setRequestProperty("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#" + action + "\"");
            c.setDoOutput(true);
            c.getOutputStream().write(env.getBytes("UTF-8"));
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (is == null) return null;
            BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) sb.append(l);
            br.close();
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
            case "INTERNET_RADIO": return "网络电台 vTuner";
            case "SPOTIFY": return "Spotify";
            case "DLNA": return "DLNA / QPlay 推送";
            case "UPDNAME": return src;
            default: return src;
        }
    }

    public void key(String key) {
        try {
            http("POST", httpPort, "/key", "<key state=\"press\" sender=\"Gabbo\">" + key + "</key>");
            Thread.sleep(80);
            http("POST", httpPort, "/key", "<key state=\"release\" sender=\"Gabbo\">" + key + "</key>");
        } catch (Exception ignored) {}
    }

    public void setVolume(int v) {
        if (v < 0) v = 0;
        if (v > 100) v = 100;
        try {
            http("POST", httpPort, "/volume", "<volume>" + v + "</volume>");
        } catch (Exception ignored) {}
    }

    public void setBass(int b) {
        if (b < -9) b = -9;
        if (b > 0) b = 0;
        try {
            http("POST", httpPort, "/bass", "<bass>" + b + "</bass>");
        } catch (Exception ignored) {}
    }

    public void selectSource(String source, String location) {
        try {
            String loc = location == null ? "" : location;
            String xml = "<ContentItem source=\"" + source + "\" location=\"" + loc + "\" sourceAccount=\"\"/>";
            http("POST", httpPort, "/select", xml);
        } catch (Exception ignored) {}
    }

    public String getSourcesXml() {
        try { return http("GET", httpPort, "/sources", null); } catch (Exception e) { return ""; }
    }
}
