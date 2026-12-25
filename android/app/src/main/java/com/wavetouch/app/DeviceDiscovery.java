package com.wavetouch.app;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class DeviceDiscovery {
    public interface OnFound {
        void onSpeaker(String ip, String name);
    }

    /** 获取手机当前所有 IPv4 网段前缀（适配不同家庭路由器网段，不写死 192.168.10.x） */
    public static List<String> localSubnets() {
        Set<String> subs = new LinkedHashSet<>();
        try {
            java.util.Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (ni.isLoopback() || !ni.isUp()) continue;
                java.util.Enumeration<java.net.InetAddress> ad = ni.getInetAddresses();
                while (ad.hasMoreElements()) {
                    java.net.InetAddress a = ad.nextElement();
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) {
                        String ip = a.getHostAddress();
                        if (ip != null && ip.contains(".")) {
                            subs.add(ip.substring(0, ip.lastIndexOf('.')) + ".");
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        if (subs.isEmpty()) {
            subs.add("192.168.1.");
            subs.add("192.168.10.");
        }
        return new ArrayList<>(subs);
    }

    /** 方法 1：SSDP 组播搜索 MediaRenderer（兼容任何网段，只要同一广播域） */
    public static List<String> ssdpDiscover(int waitMs) {
        Set<String> ips = new LinkedHashSet<>();
        DatagramSocket s = null;
        try {
            s = new DatagramSocket(0);
            s.setBroadcast(true);
            s.setSoTimeout(500);
            String q = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n";
            byte[] b = q.getBytes("ISO-8859-1");
            String[] targets = {"239.255.255.250", "255.255.255.255"};
            for (String t : targets) {
                try { s.send(new DatagramPacket(b, b.length, InetAddress.getByName(t), 1900)); } catch (Exception ignored) {}
            }
            long end = System.currentTimeMillis() + waitMs;
            byte[] buf = new byte[4096];
            while (System.currentTimeMillis() < end) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    s.receive(p);
                    String ip = p.getAddress().getHostAddress();
                    String txt = new String(p.getData(), p.getOffset(), p.getLength(), "ISO-8859-1");
                    if (txt.contains("BO5EBO5E") || txt.contains("SoundTouch") || txt.contains("MediaRenderer") || isOpen(ip, 8090)) {
                        ips.add(ip);
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {
        } finally {
            if (s != null) s.close();
        }
        return new ArrayList<>(ips);
    }

    /** 方法 2：按手机当前 Wi-Fi 所在子网并发扫描 8090 端口并请求 /info 验证是不是 Bose */
    public static String findFirstBose(OnFound cb, boolean scanFallbackSubnets) {
        // 先 SSDP
        List<String> ssdp = ssdpDiscover(2200);
        for (String ip : ssdp) {
            if (verifyBose(ip)) {
                if (cb != null) cb.onSpeaker(ip, readName(ip));
                return ip;
            }
        }

        List<String> prefixes = localSubnets();
        if (scanFallbackSubnets) {
            for (String extra : new String[]{"192.168.1.", "192.168.0.", "192.168.31.", "192.168.10.", "10.0.0.", "192.168.100."}) {
                if (!prefixes.contains(extra)) prefixes.add(extra);
            }
        }

        for (String pre : prefixes) {
            ExecutorService pool = Executors.newFixedThreadPool(48);
            final Set<String> hits = Collections.synchronizedSet(new LinkedHashSet<String>());
            List<java.util.concurrent.Future<?>> futs = new ArrayList<>();
            for (int i = 1; i <= 254; i++) {
                final String ip = pre + i;
                futs.add(pool.submit(() -> {
                    if (isOpen(ip, 8090) && verifyBose(ip)) hits.add(ip);
                }));
            }
            pool.shutdown();
            try { pool.awaitTermination(4, TimeUnit.SECONDS); } catch (Exception ignored) {}
            if (!hits.isEmpty()) {
                String ip = hits.iterator().next();
                if (cb != null) cb.onSpeaker(ip, readName(ip));
                return ip;
            }
        }
        return null;
    }

    public static boolean isOpen(String ip, int port) {
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress(ip, port), 450);
            s.close();
            return true;
        } catch (Exception e) { return false; }
    }

    private static String readName(String ip) {
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("http://" + ip + ":8090/info").openConnection();
            c.setConnectTimeout(2000); c.setReadTimeout(2000);
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder(); String l;
            while ((l = br.readLine()) != null) sb.append(l);
            br.close();
            String xml = sb.toString();
            int a = xml.indexOf("<name>"), b = xml.indexOf("</name>");
            if (a >= 0 && b > a) return xml.substring(a + 6, b);
        } catch (Exception ignored) {}
        return "Bose SoundTouch";
    }

    private static boolean verifyBose(String ip) {
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("http://" + ip + ":8090/info").openConnection();
            c.setConnectTimeout(1000); c.setReadTimeout(1200);
            int code = c.getResponseCode();
            java.io.InputStream is = c.getInputStream();
            byte[] b = new byte[256]; int n = is.read(b);
            is.close(); c.disconnect();
            if (code != 200 || n <= 0) return false;
            String s = new String(b, 0, n, "UTF-8");
            return s.contains("info") || s.contains("Bose") || s.contains("SoundTouch");
        } catch (Exception e) { return false; }
    }
}
