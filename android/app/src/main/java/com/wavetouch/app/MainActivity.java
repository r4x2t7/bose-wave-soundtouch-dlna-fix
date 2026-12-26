package com.wavetouch.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.InputStream;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private static final int BG = Color.rgb(18, 18, 18);
    private static final int CARD = Color.rgb(30, 30, 30);
    private static final int CARD2 = Color.rgb(40, 40, 40);
    private static final int GREEN = Color.rgb(29, 185, 84);
    private static final int BLUE = Color.rgb(25, 118, 210);
    private static final int TEXT = Color.rgb(244, 244, 244);
    private static final int SUB = Color.rgb(175, 175, 175);
    private static final int AMBER = Color.rgb(235, 170, 40);

    private SharedPreferences prefs;
    private SoundTouchApi api;
    private String host = "";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newCachedThreadPool();
    private final ExecutorService cmdIo = Executors.newSingleThreadExecutor(); // 所有控制命令严格单线程串行下发
    private volatile boolean polling = true;
    private volatile boolean discovering = false;
    private boolean muteBusy = false;
    private boolean seekTouching = false;
    private String loadedArtUrl = "";

    // 控件
    private LinearLayout root, content, unlockTab, detailTabContent;
    private View playTabView, detailTabView;
    private TextView tvHeaderName, tvConn, tvIpLabel, tabPlayBtn, tabUnlockBtn, tabDetailBtn;
    private TextView tvStreamUrl, detailStatusTv;
    private boolean detailLoading = false;
    private boolean detailAutoLoaded = false;
    private ImageView ivArt;
    private TextView tvTrack, tvArtist, tvSource, tvQuality, tvQualitySrc, tvCurTime, tvTotTime, tvPlayBtn, tvMute, tvVolLabel, tvBassLabel, toastLabel;
    private SeekBar sbProgress, sbVolume, sbBass;
    private TextView stTelnet, stDlna, stFw, unlockLog;
    private ProgressBar pbUnlock;
    private ScrollView unlockScroll;
    private AtomicBoolean qualityBusy = new AtomicBoolean(false);
    private AtomicBoolean pollBusy = new AtomicBoolean(false);
    private AudioInfoProbe.Quality lastGoodQuality = null;
    private long lastQualityChange = 0;

    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    private GradientDrawable bg(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private TextView tv(String s, float sp, int color, int style) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.DEFAULT, style);
        return t;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.rgb(12, 12, 12));
        getWindow().setNavigationBarColor(Color.rgb(12, 12, 12));
        prefs = getSharedPreferences("wt", Context.MODE_PRIVATE);
        // 首次启动不硬编码 192.168.10.5，先看有没有保存的 IP，再自动发现
        host = prefs.getString("host", "");
        api = new SoundTouchApi(host);

        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            WifiManager.MulticastLock ml = wm.createMulticastLock("wt-mdns");
            ml.setReferenceCounted(true);
            ml.acquire();
        } catch (Exception ignored) {}

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        setContentView(root);

        buildHeader();
        buildTabs();

        toastLabel = tv("", 12, GREEN, Typeface.BOLD);
        toastLabel.setGravity(Gravity.CENTER);
        toastLabel.setPadding(0, dp(2), 0, dp(4));
        toastLabel.setVisibility(View.GONE);
        root.addView(toastLabel);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));

        buildPlayTab();
        buildUnlockTab();
        buildDetailTab();
        showTab(0);

        if (host.isEmpty()) {
            autoDiscover(true);
        } else {
            startPolling();
        }
    }

    private void buildHeader() {
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.VERTICAL);
        h.setPadding(dp(20), dp(34), dp(20), dp(10));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        tvHeaderName = tv("WaveTouch", 20, TEXT, Typeface.BOLD);
        tvConn = tv("● 搜索音箱中...", 12, SUB, Typeface.NORMAL);
        tvIpLabel = tv(host.isEmpty() ? "未绑定 IP" : "IP " + host, 11, SUB, Typeface.NORMAL);
        left.addView(tvHeaderName);
        left.addView(tvConn);
        left.addView(tvIpLabel);
        top.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));

        Button bScan = new Button(this);
        bScan.setText("自动搜索");
        bScan.setTextColor(Color.BLACK);
        bScan.setTextSize(12);
        bScan.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        bScan.setBackground(bg(GREEN, 20));
        bScan.setOnClickListener(v -> autoDiscover(false));
        top.addView(bScan, lpMarginRight(8));

        Button bSet = new Button(this);
        bSet.setText("IP");
        bSet.setTextColor(TEXT);
        bSet.setTextSize(12);
        bSet.setBackground(bg(CARD2, 20));
        bSet.setOnClickListener(v -> showHostDialog());
        top.addView(bSet);

        h.addView(top);
        root.addView(h);
    }

    private void buildTabs() {
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(dp(16), dp(2), dp(16), dp(8));

        tabPlayBtn = makeTab("正在播放", true, () -> showTab(0));
        tabUnlockBtn = makeTab("QPlay 解锁工具", false, () -> showTab(1));
        tabDetailBtn = makeTab("参数与设置", false, () -> showTab(2));
        tabs.addView(tabPlayBtn, lpWeight(1));
        tabs.addView(tabUnlockBtn, lpWeight(1));
        tabs.addView(tabDetailBtn, lpWeight(1));
        root.addView(tabs);
    }

    private LinearLayout.LayoutParams lpWeight(float w) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), w);
        lp.setMargins(dp(4), 0, dp(4), 0);
        return lp;
    }

    private TextView makeTab(String s, boolean on, Runnable r) {
        TextView t = tv(s, 13, on ? Color.BLACK : TEXT, Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(bg(on ? GREEN : CARD, 21));
        t.setOnClickListener(v -> r.run());
        return t;
    }

    private void showTab(int idx) {
        content.removeAllViews();
        tabPlayBtn.setBackground(bg(idx == 0 ? GREEN : CARD, 21));
        tabPlayBtn.setTextColor(idx == 0 ? Color.BLACK : TEXT);
        tabUnlockBtn.setBackground(bg(idx == 1 ? GREEN : CARD, 21));
        tabUnlockBtn.setTextColor(idx == 1 ? Color.BLACK : TEXT);
        tabDetailBtn.setBackground(bg(idx == 2 ? GREEN : CARD, 21));
        tabDetailBtn.setTextColor(idx == 2 ? Color.BLACK : TEXT);

        if (idx == 0) {
            content.addView(playTabView, new LinearLayout.LayoutParams(-1, -1));
        } else if (idx == 1) {
            content.addView(unlockTab, new LinearLayout.LayoutParams(-1, -1));
            refreshUnlockStatus();
        } else {
            content.addView(detailTabView, new LinearLayout.LayoutParams(-1, -1));
            if (!detailAutoLoaded) {
                detailAutoLoaded = true;
                loadDeviceDetails();
            }
        }
    }

    // ================= 播放页 =================

    private void buildPlayTab() {
        LinearLayout playTab = new LinearLayout(this);
        playTab.setOrientation(LinearLayout.VERTICAL);
        playTab.setPadding(dp(18), dp(4), dp(18), dp(24));

        FrameLayout artWrap = new FrameLayout(this);
        artWrap.setPadding(dp(4), dp(4), dp(4), dp(12));
        ivArt = new ImageView(this);
        ivArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable artBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{Color.rgb(45, 125, 75), Color.rgb(22, 48, 36)});
        artBg.setCornerRadius(dp(16));
        ivArt.setBackground(artBg);
        ivArt.setImageResource(android.R.drawable.ic_media_play);
        artWrap.addView(ivArt, new FrameLayout.LayoutParams(-1, dp(250)));
        playTab.addView(artWrap, new LinearLayout.LayoutParams(-1, -2));

        tvTrack = tv("连接音箱中...", 22, TEXT, Typeface.BOLD);
        tvTrack.setSingleLine(true);
        tvTrack.setEllipsize(android.text.TextUtils.TruncateAt.END);
        playTab.addView(tvTrack);

        tvArtist = tv("--", 14, SUB, Typeface.NORMAL);
        tvArtist.setPadding(0, dp(4), 0, dp(8));
        playTab.addView(tvArtist);

        LinearLayout badgeRow = new LinearLayout(this);
        badgeRow.setOrientation(LinearLayout.HORIZONTAL);
        tvQuality = tv("-- kHz · -- kbps", 13, GREEN, Typeface.BOLD);
        tvQuality.setBackground(bg(Color.rgb(22, 50, 32), 8));
        tvQuality.setPadding(dp(10), dp(5), dp(10), dp(5));
        tvSource = tv("音源: --", 12, TEXT, Typeface.BOLD);
        tvSource.setBackground(bg(CARD2, 8));
        tvSource.setPadding(dp(10), dp(5), dp(10), dp(5));
        badgeRow.addView(tvQuality, lpMarginRight(8));
        badgeRow.addView(tvSource);
        playTab.addView(badgeRow);

        tvQualitySrc = tv("音质: 实时检测中", 11, SUB, Typeface.NORMAL);
        tvQualitySrc.setPadding(0, dp(5), 0, dp(4));
        playTab.addView(tvQualitySrc);

        // 当前播放流地址（可长按复制）
        tvStreamUrl = tv("", 11, Color.rgb(110, 190, 140), Typeface.NORMAL);
        tvStreamUrl.setPadding(0, dp(2), 0, dp(4));
        tvStreamUrl.setSingleLine(true);
        tvStreamUrl.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        tvStreamUrl.setOnLongClickListener(v -> {
            CharSequence u = tvStreamUrl.getText();
            if (u != null && u.length() > 0) {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("stream_url", u.toString().replace("当前流: ", "")));
                toast("已复制当前音频流地址");
            }
            return true;
        });
        playTab.addView(tvStreamUrl);

        // 进度条
        LinearLayout timeRow = new LinearLayout(this);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        tvCurTime = tv("0:00", 11, SUB, Typeface.NORMAL);
        tvTotTime = tv("0:00", 11, SUB, Typeface.NORMAL);
        sbProgress = new SeekBar(this);
        sbProgress.setMax(1000);
        sbProgress.setProgressTintList(android.content.res.ColorStateList.valueOf(GREEN));
        timeRow.addView(tvCurTime);
        timeRow.addView(sbProgress, new LinearLayout.LayoutParams(0, -2, 1f));
        timeRow.addView(tvTotTime);
        playTab.addView(timeRow);

        // 播放控制按钮行
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        controls.setPadding(0, dp(8), 0, dp(14));

        TextView bStop = roundBtn("■", 20, CARD2, TEXT);
        TextView bPrev = roundBtn("⏮", 26, CARD2, TEXT);
        tvPlayBtn = roundBtn("▶", 30, GREEN, Color.BLACK);
        TextView bNext = roundBtn("⏭", 26, CARD2, TEXT);

        bStop.setOnClickListener(v -> sendKey("STOP", "停止"));
        bPrev.setOnClickListener(v -> sendKey("PREV_TRACK", "上一曲"));
        tvPlayBtn.setOnClickListener(v -> sendKey("PLAY_PAUSE", "播放/暂停"));
        bNext.setOnClickListener(v -> sendKey("NEXT_TRACK", "下一曲"));

        controls.addView(bStop, roundLp(48, 48, 8));
        controls.addView(bPrev, roundLp(60, 60, 8));
        controls.addView(tvPlayBtn, roundLp(76, 76, 8));
        controls.addView(bNext, roundLp(60, 60, 8));
        playTab.addView(controls);

        // 音量 / Bass 卡片
        LinearLayout vcard = new LinearLayout(this);
        vcard.setOrientation(LinearLayout.VERTICAL);
        vcard.setBackground(bg(CARD, 16));
        vcard.setPadding(dp(16), dp(12), dp(16), dp(12));

        LinearLayout vr1 = new LinearLayout(this);
        tvVolLabel = tv("音量 --", 14, TEXT, Typeface.BOLD);
        tvMute = tv("点我静音/取消", 12, AMBER, Typeface.BOLD);
        tvMute.setBackground(bg(CARD2, 14));
        tvMute.setPadding(dp(12), dp(6), dp(12), dp(6));
        vr1.addView(tvVolLabel, new LinearLayout.LayoutParams(0, -2, 1f));
        vr1.addView(tvMute);
        tvMute.setOnClickListener(v -> sendKey("MUTE", "静音切换"));
        vcard.addView(vr1);

        LinearLayout volBtns = new LinearLayout(this);
        volBtns.setPadding(0, dp(8), 0, dp(4));
        Button bVolDown = smallBtn("音量 -", CARD2);
        Button bVolUp = smallBtn("音量 +", CARD2);
        bVolDown.setOnClickListener(v -> sendKey("VOLUME_DOWN", "音量 -"));
        bVolUp.setOnClickListener(v -> sendKey("VOLUME_UP", "音量 +"));
        volBtns.addView(bVolDown, lpWeight(1));
        volBtns.addView(bVolUp, lpWeight(1));
        vcard.addView(volBtns);

        sbVolume = new SeekBar(this);
        sbVolume.setMax(100);
        sbVolume.setProgressTintList(android.content.res.ColorStateList.valueOf(GREEN));
        sbVolume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (fromUser) tvVolLabel.setText("音量 " + p);
            }
            public void onStartTrackingTouch(SeekBar sb) { muteBusy = true; }
            public void onStopTrackingTouch(SeekBar sb) {
                final int p = sb.getProgress();
                cmdIo.execute(() -> {
                    api.setVolume(p);
                    refreshSoon();
                });
                muteBusy = false;
            }
        });
        vcard.addView(sbVolume);

        tvBassLabel = tv("低音 Bass 0", 13, TEXT, Typeface.BOLD);
        tvBassLabel.setPadding(0, dp(8), 0, 0);
        vcard.addView(tvBassLabel);
        sbBass = new SeekBar(this);
        sbBass.setMax(9);
        sbBass.setProgressTintList(android.content.res.ColorStateList.valueOf(GREEN));
        sbBass.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (fromUser) tvBassLabel.setText("低音 Bass " + (p - 9));
            }
            public void onStartTrackingTouch(SeekBar sb) { muteBusy = true; }
            public void onStopTrackingTouch(SeekBar sb) {
                final int b = sb.getProgress() - 9;
                cmdIo.execute(() -> api.setBass(b));
                muteBusy = false;
            }
        });
        vcard.addView(sbBass);
        playTab.addView(vcard, lpBottomMargin(14));

        // 音源快捷切换
        TextView srcTitle = tv("音源与电源（已避开慢响应接口）", 13, SUB, Typeface.BOLD);
        srcTitle.setPadding(0, 0, 0, dp(8));
        playTab.addView(srcTitle);

        LinearLayout srcRow = new LinearLayout(this);
        srcRow.setOrientation(LinearLayout.HORIZONTAL);
        addChip(srcRow, "唤醒 / 待机", CARD2, v -> sendKey("POWER", "电源唤醒/待机"));
        addChip(srcRow, "AirPlay 音源", GREEN, v -> switchSourceAirplay());
        addChip(srcRow, "AUX 线路", CARD2, v -> switchSourceAux());
        playTab.addView(srcRow);

        LinearLayout srcRow2 = new LinearLayout(this);
        srcRow2.setOrientation(LinearLayout.HORIZONTAL);
        srcRow2.setPadding(0, dp(8), 0, dp(8));
        addChip(srcRow2, "随机播放", CARD2, v -> sendKey("SHUFFLE_ON", "随机播放"));
        addChip(srcRow2, "单曲循环", CARD2, v -> sendKey("REPEAT_ONE", "单曲循环"));
        addChip(srcRow2, "关闭循环", CARD2, v -> sendKey("REPEAT_OFF", "关闭循环"));
        playTab.addView(srcRow2);

        TextView preTitle = tv("预设电台 (1–6)", 13, SUB, Typeface.BOLD);
        preTitle.setPadding(0, dp(4), 0, dp(6));
        playTab.addView(preTitle);
        LinearLayout pr1 = new LinearLayout(this);
        LinearLayout pr2 = new LinearLayout(this);
        pr2.setPadding(0, dp(6), 0, 0);
        for (int i = 1; i <= 3; i++) {
            final int n = i;
            addChip(pr1, "预设 " + n, CARD2, v -> sendKey("PRESET_" + n, "预设 " + n));
        }
        for (int i = 4; i <= 6; i++) {
            final int n = i;
            addChip(pr2, "预设 " + n, CARD2, v -> sendKey("PRESET_" + n, "预设 " + n));
        }
        playTab.addView(pr1);
        playTab.addView(pr2);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(playTab, new ScrollView.LayoutParams(-1, -2));
        this.playTabView = sv;
    }

    private Button smallBtn(String s, int color) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextColor(TEXT);
        b.setTextSize(12);
        b.setBackground(bg(color, 16));
        return b;
    }

    private void addChip(LinearLayout row, String label, int bgCol, View.OnClickListener onClick) {
        TextView b = tv(label, 12, bgCol == GREEN ? Color.BLACK : TEXT, Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setBackground(bg(bgCol, 20));
        b.setPadding(dp(8), dp(12), dp(8), dp(12));
        b.setOnClickListener(onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(0, 0, dp(6), 0);
        row.addView(b, lp);
    }

    private LinearLayout.LayoutParams lpMarginRight(int m) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(0, 0, dp(m), 0);
        return lp;
    }

    private LinearLayout.LayoutParams lpBottomMargin(int m) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, dp(m));
        return lp;
    }

    private TextView roundBtn(String s, float sp, int bgCol, int fg) {
        TextView t = tv(s, sp, fg, Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(bg(bgCol, 50));
        return t;
    }

    private LinearLayout.LayoutParams roundLp(int w, int h, int m) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(w), dp(h));
        lp.setMargins(dp(m), 0, dp(m), 0);
        return lp;
    }

    // ================= 控制动作 =================

    private void toast(String msg) {
        ui.post(() -> {
            toastLabel.setText(msg);
            toastLabel.setVisibility(View.VISIBLE);
            toastLabel.removeCallbacks(hideToast);
            toastLabel.postDelayed(hideToast, 1800);
        });
    }

    private final Runnable hideToast = () -> toastLabel.setVisibility(View.GONE);

    private void sendKey(String key, String label) {
        toast("已发送: " + label);
        cmdIo.execute(() -> {
            boolean ok = api.key(key);
            if (!ok) {
                // 兼容部分固件只需 press 即可
                api.keyPressOnly(key);
            }
            try { Thread.sleep(250); } catch (Exception ignored) {}
            refreshNow();
        });
    }

    private void switchSourceAirplay() {
        toast("正在切换 AirPlay...");
        cmdIo.execute(() -> {
            // /select 在这台固件上同步响应慢（4秒左右），放在独立后台线程发，不占用控制队列
            Thread t = new Thread(() -> api.selectSourceAsync("AIRPLAY", ""));
            t.start();
            try { t.join(4500); } catch (Exception ignored) {}
            refreshNow();
            try { Thread.sleep(2000); } catch (Exception ignored) {}
            refreshNow();
        });
    }

    private void switchSourceAux() {
        toast("已发送 AUX 按键（提示：无音频线时 AUX 有底噪）");
        cmdIo.execute(() -> {
            // 用按键 AUX_INPUT 切换，0.08s 完成，不会像 /select 那样卡 60 秒
            api.keyPressOnly("AUX_INPUT");
            try { Thread.sleep(400); } catch (Exception ignored) {}
            refreshNow();
        });
    }

    private void refreshNow() {
        try {
            SoundTouchApi.State s = api.pollState();
            applyState(s);
        } catch (Exception ignored) {}
    }

    private void refreshSoon() {
        try { Thread.sleep(200); } catch (Exception ignored) {}
        refreshNow();
    }

    // ================= 自动发现 =================

    private void autoDiscover(boolean initial) {
        if (discovering) {
            toast("正在自动搜索音箱，请稍候...");
            return;
        }
        discovering = true;
        toast("正在通过 SSDP 和网段扫描自动发现音箱...");
        tvConn.setText("● 自动搜索局域网音箱中...");
        tvConn.setTextColor(AMBER);

        io.execute(() -> {
            try {
                String found = DeviceDiscovery.findFirstBose(null, true);
                ui.post(() -> {
                    discovering = false;
                    if (found != null) {
                        bindHost(found);
                        toast("已自动找到音箱: " + found);
                        startPollingIfNeeded();
                    } else {
                        tvConn.setText("● 未找到音箱（请确认手机与音箱同一 Wi-Fi）");
                        tvConn.setTextColor(AMBER);
                        toast("未搜到音箱，可点【IP】手动输入");
                        if (!initial) showHostDialog();
                    }
                });
            } catch (Exception e) {
                ui.post(() -> {
                    discovering = false;
                    tvConn.setText("● 搜索出错: " + e.getMessage());
                });
            }
        });
    }

    private void bindHost(String ip) {
        host = ip;
        api.host = ip;
        prefs.edit().putString("host", ip).apply();
        tvIpLabel.setText("IP " + host);
        AudioInfoProbe.resetSession();
        lastGoodQuality = null;
        refreshNow();
        refreshUnlockStatus();
    }

    private boolean pollStarted = false;
    private void startPollingIfNeeded() {
        if (!pollStarted) {
            pollStarted = true;
            startPolling();
        }
    }

    // ================= 解锁工具页 =================

    private void buildUnlockTab() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(6), dp(18), dp(24));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(bg(CARD, 16));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));

        stTelnet = tv("telnet 23 (Root): 检测中", 14, TEXT, Typeface.BOLD);
        stDlna = tv("DLNA 45678 (QPlay): 检测中", 14, TEXT, Typeface.BOLD);
        stFw = tv("固件版本: --", 12, SUB, Typeface.NORMAL);
        stTelnet.setPadding(0, 0, 0, dp(6));
        stDlna.setPadding(0, dp(4), 0, dp(6));
        card.addView(stTelnet);
        card.addView(stDlna);
        card.addView(stFw);
        col.addView(card, lpBottomMargin(12));

        Button b1 = bigBtn("阶段 1：解锁 Root Telnet\n自动下载固件 -> 打补丁 -> 刷入 17008", GREEN);
        b1.setOnClickListener(v -> confirmRunStage(1));
        col.addView(b1, lpBottomMargin(10));

        Button b2 = bigBtn("阶段 2：开启 QQ 音乐 QPlay / DLNA\n改端口 45678 + 修复空地址 bug + 写备用槽", BLUE);
        b2.setOnClickListener(v -> confirmRunStage(2));
        col.addView(b2, lpBottomMargin(10));

        Button bFile = makeOutlineBtn("手动选择官方 Update.stu（下载失败时用）");
        bFile.setOnClickListener(v -> {
            Intent it = new Intent(Intent.ACTION_GET_CONTENT);
            it.setType("*/*");
            it.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(Intent.createChooser(it, "选择官方 7.2.21 Update.stu"), 1001);
        });
        col.addView(bFile, lpBottomMargin(12));

        pbUnlock = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pbUnlock.setMax(100);
        pbUnlock.setProgressTintList(android.content.res.ColorStateList.valueOf(GREEN));
        col.addView(pbUnlock, lpBottomMargin(10));

        unlockLog = tv("日志输出...\n", 11, Color.rgb(170, 230, 180), Typeface.NORMAL);
        unlockLog.setTypeface(Typeface.MONOSPACE);
        unlockLog.setBackground(bg(Color.rgb(12, 18, 14), 12));
        unlockLog.setPadding(dp(12), dp(12), dp(12), dp(12));
        unlockScroll = new ScrollView(this);
        unlockScroll.addView(unlockLog);
        col.addView(unlockScroll, new LinearLayout.LayoutParams(-1, dp(240)));

        ScrollView unlockWrap = new ScrollView(this);
        unlockWrap.setFillViewport(true);
        unlockWrap.addView(col, new ScrollView.LayoutParams(-1, -2));
        LinearLayout wrapHolder = new LinearLayout(this);
        wrapHolder.addView(unlockWrap, new LinearLayout.LayoutParams(-1, -1));
        unlockTab = wrapHolder;
    }

    private Button bigBtn(String s, int color) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextColor(Color.WHITE);
        b.setTextSize(13);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setBackground(bg(color, 14));
        b.setPadding(dp(12), dp(14), dp(12), dp(14));
        return b;
    }

    private Button makeOutlineBtn(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextColor(TEXT);
        b.setTextSize(12);
        b.setBackground(bg(CARD2, 14));
        return b;
    }

    private void logUnlock(String s) {
        ui.post(() -> {
            unlockLog.append(s + "\n");
            unlockScroll.post(() -> unlockScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    private void setPb(int p) { ui.post(() -> pbUnlock.setProgress(p)); }

    private void refreshUnlockStatus() {
        if (host.isEmpty()) return;
        io.execute(() -> {
            boolean t = DeviceDiscovery.isOpen(host, 23);
            boolean d = DeviceDiscovery.isOpen(host, 45678);
            String ver = "--";
            try {
                SoundTouchApi.State s = api.pollState();
                ver = s.fwVersion.isEmpty() ? "--" : s.fwVersion;
            } catch (Exception ignored) {}
            final String fv = ver;
            ui.post(() -> {
                stTelnet.setText("telnet 23 (Root): " + (t ? "✔ 已开启" : "✘ 未开启"));
                stTelnet.setTextColor(t ? GREEN : SUB);
                stDlna.setText("DLNA 45678 (QPlay): " + (d ? "✔ 已开启（QQ 音乐可发现）" : "✘ 未开启"));
                stDlna.setTextColor(d ? GREEN : SUB);
                stFw.setText("固件版本: " + fv + "   IP: " + host);
            });
        });
    }

    private void confirmRunStage(int stage) {
        if (host.isEmpty()) {
            toast("请先搜索或输入音箱 IP");
            autoDiscover(false);
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle(stage == 1 ? "阶段 1：解锁 Root Telnet" : "阶段 2：开启 QQ 音乐 QPlay / DLNA")
            .setMessage("设备 IP：" + host + "\n\n刷机期间请保持音箱通电、手机连接同一 Wi-Fi 不要锁屏。" +
                (stage == 2 ? "\n\n程序会写入备用 A/B 分区并切换启动，当前运行的系统不受影响。" : "\n\n上传固件约 5 分钟，之后音箱会自动重启。"))
            .setPositiveButton("开始", (d, w) -> {
                showTab(1);
                unlockLog.setText("");
                runUnlockStage(stage);
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void runUnlockStage(int stage) {
        io.execute(() -> {
            Unlocker.Cb cb = new Unlocker.Cb() {
                public void log(String s) { logUnlock(s); }
                public void progress(int pct) { setPb(pct); }
                public void state(String s) {}
            };
            try {
                if (stage == 1) Unlocker.stage1(this, host, cb);
                else Unlocker.stage2(this, host, cb);
                refreshUnlockStatus();
            } catch (Exception e) {
                logUnlock("✘ 失败：" + e.getMessage());
                logUnlock("提示：若固件自动下载失败，可点上方【手动选择官方 Update.stu】指定官方 7.2.21 Update.stu。");
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 1001 && resultCode == RESULT_OK && data != null && data.getData() != null) {
            io.execute(() -> {
                try {
                    InputStream in = getContentResolver().openInputStream(data.getData());
                    java.io.File out = new java.io.File(getFilesDir(), "official_7.2.21_Update.stu");
                    java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
                    byte[] b = new byte[65536]; int n;
                    while ((n = in.read(b)) > 0) fos.write(b, 0, n);
                    fos.close(); in.close();
                    new java.io.File(getFilesDir(), "stage1_update.stu").delete();
                    logUnlock("已导入本地 Update.stu（" + out.length() + " 字节）。");
                } catch (Exception e) {
                    logUnlock("导入失败：" + e.getMessage());
                }
            });
        }
    }

    // ================= 轮询与状态刷新 =================

    private void startPolling() {
        Thread t = new Thread(() -> {
            int ticks = 0;
            while (polling) {
                ticks++;
                if (host != null && !host.isEmpty()) {
                    // 保证任意时刻最多 1 个轮询任务在执行，绝不堆积
                    if (pollBusy.compareAndSet(false, true)) {
                        try {
                            SoundTouchApi.State s = api.pollState();
                            applyState(s);
                            // 每 3 次轮询检查一次连接，如果持续掉线自动重新搜索
                            if (!s.online) {
                                offlineCount++;
                                if (offlineCount >= 4 && !discovering) {
                                    offlineCount = 0;
                                    autoDiscover(true);
                                }
                            } else {
                                offlineCount = 0;
                            }

                            // 音质探测（独立线程，避免阻塞状态轮询）
                            if (qualityBusy.compareAndSet(false, true)) {
                                final SoundTouchApi.State fs = s;
                                io.execute(() -> {
                                    try {
                                        AudioInfoProbe.Quality q = probeQualitySafe(fs);
                                        if (q != null) applyQuality(q);
                                    } finally {
                                        qualityBusy.set(false);
                                    }
                                });
                            }
                        } catch (Exception ignored) {
                        } finally {
                            pollBusy.set(false);
                        }
                    }
                }
                try { Thread.sleep(2200); } catch (Exception ignored) {}
            }
        });
        t.setDaemon(true);
        pollStarted = true;
        t.start();
    }

    private volatile int offlineCount = 0;

    private void applyQuality(AudioInfoProbe.Quality q) {
        if (q == null) return;
        long now = System.currentTimeMillis();
        ui.post(() -> {
            String srcText;
            if ("telnet".equals(q.source)) {
                srcText = "来源: 音箱解码器实测 (Root telnet)" + (q.codec != null && !q.codec.isEmpty() ? "  ·  " + q.codec : "");
            } else if ("stream".equals(q.source) || "mp3-parsed".equals(q.source)) {
                srcText = "来源: 音频流文件头解析" + (q.codec != null && !q.codec.isEmpty() ? "  ·  " + q.codec : "");
            } else if ("cache".equals(q.source) || "telnet-cache".equals(q.source) || "stream-cache".equals(q.source)) {
                if (q.sampleRate <= 0) return;
                srcText = "来源: 最近实测采样率" + (q.codec != null && !q.codec.isEmpty() ? "  ·  " + q.codec : "");
            } else {
                srcText = "来源: 自动检测";
            }
            if (q.sampleRate > 0) {
                tvQuality.setText(q.summary());
                tvQualitySrc.setText(srcText);
                lastGoodQuality = q;
                lastQualityChange = now;
            }
        });
    }

    private AudioInfoProbe.Quality probeQualitySafe(SoundTouchApi.State s) {
        // 1. Root telnet 读 APServer 解码器实测采样率/码率（最准，QQ 音乐无缝更新）
        if (AudioInfoProbe.hasTelnetHost(host)) {
            AudioInfoProbe.Quality qt = AudioInfoProbe.probeTelnet(host);
            if (qt != null && qt.sampleRate > 0) return qt;
        } else if (DeviceDiscovery.isOpen(host, 23)) {
            AudioInfoProbe.Quality qt = AudioInfoProbe.probeTelnet(host);
            if (qt != null && qt.sampleRate > 0) return qt;
        }
        // 2. 从 UPnP 当前流 URL 抓 MP3/FLAC 帧头解析
        if (s.uri != null && !s.uri.isEmpty()) {
            AudioInfoProbe.Quality qs = AudioInfoProbe.probeStream(s.uri, s.formatHint);
            if (qs != null && qs.sampleRate > 0) return qs;
        }
        return lastGoodQuality;
    }

    private void applyState(SoundTouchApi.State s) {
        ui.post(() -> {
            if (!s.online) {
                tvConn.setText("● 离线 (尝试重连中...)");
                tvConn.setTextColor(AMBER);
                return;
            }
            tvHeaderName.setText(s.name.isEmpty() ? "Bose SoundTouch" : s.name);
            tvIpLabel.setText("IP " + host);
            String srcLabel = SoundTouchApi.sourceLabel(s.source);
            boolean playing = "PLAY_STATE".equals(s.playStatus) || "PLAYING".equals(s.playStatus) || "BUFFERING".equals(s.playStatus);
            tvConn.setText("● 已连接   " + srcLabel);
            tvConn.setTextColor(GREEN);

            if (!"STANDBY".equals(s.source)) {
                tvTrack.setText(s.track == null || s.track.isEmpty() ? s.name : s.track);
                tvArtist.setText(s.artist == null || s.artist.isEmpty() ? srcLabel : s.artist);
            } else {
                tvTrack.setText("待机中 Standby");
                tvArtist.setText("点【唤醒/待机】或【AirPlay 音源】或去 QQ 音乐投歌");
            }
            tvSource.setText("音源: " + srcLabel);
            if (s.uri != null && !s.uri.isEmpty()) {
                tvStreamUrl.setText("当前流: " + s.uri + "  （长按复制）");
            } else {
                tvStreamUrl.setText("");
            }
            tvPlayBtn.setText(playing ? "❚❚" : "▶");

            if (!muteBusy) {
                sbVolume.setProgress(s.volume);
                tvVolLabel.setText(s.mute ? "音量 " + s.volume + "（已静音）" : "音量 " + s.volume);
                sbBass.setProgress(Math.min(9, Math.max(0, s.bass + 9)));
                tvBassLabel.setText("低音 Bass " + s.bass);
            }

            if (s.totalSec > 0) {
                tvCurTime.setText(fmtTime(s.offsetSec));
                tvTotTime.setText(fmtTime(s.totalSec));
                sbProgress.setProgress((int) Math.min(1000, s.offsetSec * 1000 / s.totalSec));
            } else {
                tvCurTime.setText(s.location != null && !s.location.isEmpty() ? "LIVE" : "--:--");
                tvTotTime.setText("");
                sbProgress.setProgress(0);
            }

            String art = s.artUrl;
            if (art != null && art.startsWith("http") && !art.equals(loadedArtUrl)) {
                loadArt(art);
            }
        });
    }

    private String fmtTime(long s) {
        return (s / 60) + ":" + String.format(java.util.Locale.US, "%02d", s % 60);
    }

    private void loadArt(String url) {
        loadedArtUrl = url;
        io.execute(() -> {
            try {
                InputStream in = new URL(url).openStream();
                Bitmap b = BitmapFactory.decodeStream(in);
                in.close();
                if (b != null) {
                    ui.post(() -> ivArt.setImageBitmap(b));
                }
            } catch (Exception ignored) {}
        });
    }

    private void showHostDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(10), dp(20), 0);
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        et.setHint("如 192.168.1.88");
        et.setText(host);
        et.setTextSize(16);
        box.addView(et);

        new AlertDialog.Builder(this)
            .setTitle("音箱 IP（通常自动搜索即可）")
            .setView(box)
            .setPositiveButton("保存并连接", (d, w) -> {
                String v = et.getText().toString().trim();
                if (!v.isEmpty()) {
                    bindHost(v);
                    startPollingIfNeeded();
                }
            })
            .setNeutralButton("自动搜索", (d, w) -> autoDiscover(false))
            .setNegativeButton("取消", null)
            .show();
    }

    // ================= 第三个标签页：全部有用参数与设置 =================

    private void buildDetailTab() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(6), dp(18), dp(24));

        // 顶部刷新按钮与状态
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        detailStatusTv = tv("参数加载中...", 12, SUB, Typeface.BOLD);
        topBar.addView(detailStatusTv, new LinearLayout.LayoutParams(0, -2, 1f));
        Button bRefresh = smallBtn("刷新全部参数", GREEN);
        bRefresh.setTextColor(Color.BLACK);
        bRefresh.setOnClickListener(v -> loadDeviceDetails());
        topBar.addView(bRefresh);
        col.addView(topBar, lpBottomMargin(10));

        // 参数表格容器（动态填充）
        detailTabContent = new LinearLayout(this);
        detailTabContent.setOrientation(LinearLayout.VERTICAL);
        col.addView(detailTabContent);

        // 实用设置区
        TextView setTitle = tv("实用设置与维护", 14, TEXT, Typeface.BOLD);
        setTitle.setPadding(0, dp(14), 0, dp(8));
        col.addView(setTitle);

        // 1. 音箱改名
        LinearLayout renameRow = new LinearLayout(this);
        renameRow.setOrientation(LinearLayout.HORIZONTAL);
        renameRow.setPadding(0, dp(4), 0, dp(8));
        Button bRename = makeOutlineBtn("给音箱改名（同步到 QQ 音乐/AirPlay）");
        bRename.setOnClickListener(v -> showRenameDialog());
        renameRow.addView(bRename, new LinearLayout.LayoutParams(-1, -2));
        col.addView(renameRow);

        // 2. 屏幕语言设置
        LinearLayout langRow = new LinearLayout(this);
        langRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] langBtns = {"简体中文", "English", "繁体中文"};
        String[] langCodes = {"10", "3", "11"};
        for (int i = 0; i < langBtns.length; i++) {
            final String lc = langCodes[i];
            Button b = smallBtn(langBtns[i], CARD2);
            b.setOnClickListener(v -> setLanguage(lc));
            langRow.addView(b, lpWeight(1));
        }
        col.addView(langRow, lpBottomMargin(10));

        // 3. 网络诊断
        LinearLayout diagRow = new LinearLayout(this);
        diagRow.setOrientation(LinearLayout.HORIZONTAL);
        Button bNetDiag = smallBtn("一键网络自检（IP/DNS/外网/云端）", BLUE);
        bNetDiag.setTextColor(Color.WHITE);
        bNetDiag.setOnClickListener(v -> runNetDiag());
        diagRow.addView(bNetDiag, new LinearLayout.LayoutParams(-1, -2));
        col.addView(diagRow, lpBottomMargin(10));

        // 4. 连播与消噪守护管理
        TextView guardTitle = tv("QPlay 旧版 v4 守护（仅未安装 v5.1 的设备；v5.1 设备会自动保护不覆盖）", 12, SUB, Typeface.BOLD);
        guardTitle.setPadding(0, dp(6), 0, dp(6));
        col.addView(guardTitle);
        LinearLayout gRow = new LinearLayout(this);
        gRow.setOrientation(LinearLayout.HORIZONTAL);
        Button bInstallGuard = smallBtn("安装旧版 v4 守护", GREEN);
        bInstallGuard.setTextColor(Color.BLACK);
        bInstallGuard.setOnClickListener(v -> manageGuard("install"));
        Button bStopGuard = smallBtn("停止旧版守护", CARD2);
        bStopGuard.setOnClickListener(v -> manageGuard("stop"));
        gRow.addView(bInstallGuard, lpWeight(2));
        gRow.addView(bStopGuard, lpWeight(1));
        col.addView(gRow, lpBottomMargin(12));

        // 输出信息框
        TextView infoTitle = tv("诊断与操作结果", 12, SUB, Typeface.NORMAL);
        col.addView(infoTitle);
        resultBox = tv("点击上方按钮查看结果。\n提示：没有 Root Telnet 时也能看到固件版本、序列号、MAC、语言、音源等参数；Root 后可看到 Wi-Fi SSID/信号强度/网关/DNS/CPU/内存等全部参数。", 12, Color.rgb(190, 220, 200), Typeface.NORMAL);
        resultBox.setBackground(bg(Color.rgb(14, 22, 18), 12));
        resultBox.setPadding(dp(12), dp(12), dp(12), dp(12));
        resultBox.setTextIsSelectable(true);
        col.addView(resultBox);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(col, new ScrollView.LayoutParams(-1, -2));
        detailTabView = sv;
    }

    private TextView resultBox;

    private void loadDeviceDetails() {
        if (detailLoading) return;
        if (host == null || host.isEmpty()) {
            detailStatusTv.setText("请先连接音箱（点右上角【自动搜索】）");
            return;
        }
        detailLoading = true;
        detailStatusTv.setText("正在读取参数（约 5 秒）...");
        detailStatusTv.setTextColor(AMBER);

        io.execute(() -> {
            final DeviceInfoProbe.Info in = DeviceInfoProbe.readBasic(host);
            DeviceInfoProbe.fillRootDetails(in, host);
            ui.post(() -> {
                detailLoading = false;
                detailStatusTv.setText("已更新（无需 Root 的项直接来自 8090）");
                detailStatusTv.setTextColor(GREEN);
                renderDetailRows(in);
            });
        });
    }

    private void renderDetailRows(DeviceInfoProbe.Info in) {
        detailTabContent.removeAllViews();
        java.util.List<String[]> rows = in.rows(in.telnetOpen);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(bg(CARD, 14));
        card.setPadding(dp(14), dp(6), dp(14), dp(6));

        for (int i = 0; i < rows.size(); i++) {
            String[] kv = rows.get(i);
            if (kv[1] == null || kv[1].isEmpty()) continue;
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setPadding(0, dp(9), 0, dp(9));
            if (i % 2 == 0) r.setBackgroundColor(Color.rgb(34, 34, 34));

            TextView k = tv(kv[0], 12, SUB, Typeface.NORMAL);
            k.setPadding(dp(6), 0, dp(6), 0);
            TextView v = tv(kv[1], 12, TEXT, Typeface.BOLD);
            v.setGravity(Gravity.RIGHT);
            v.setTextIsSelectable(true);
            v.setPadding(dp(6), 0, dp(6), 0);

            r.addView(k, new LinearLayout.LayoutParams(0, -2, 0.42f));
            r.addView(v, new LinearLayout.LayoutParams(0, -2, 0.58f));
            card.addView(r);
        }
        detailTabContent.addView(card);
    }

    private void showRenameDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(10), dp(20), 0);
        final EditText et = new EditText(this);
        et.setHint("新音箱名称（如 客厅音箱）");
        et.setText(host != null ? "" : "");
        box.addView(et);

        new AlertDialog.Builder(this)
            .setTitle("修改音箱显示名称")
            .setMessage("修改后 QQ 音乐投放列表、AirPlay 列表里显示的名字会同步更新。")
            .setView(box)
            .setPositiveButton("确认修改", (d, w) -> {
                String newName = et.getText().toString().trim();
                if (newName.isEmpty()) return;
                io.execute(() -> {
                    String res = DeviceInfoProbe.httpPostXml(host, 8090, "/name", "<name>" + escapeXml(newName) + "</name>", 3500);
                    ui.post(() -> {
                        resultBox.setText("改名返回：" + (res.startsWith("200") ? "成功 ✔" : res));
                        if (res.startsWith("200")) loadDeviceDetails();
                    });
                });
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private static String escapeXml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private void setLanguage(String code) {
        toast("正在切换屏幕语言...");
        io.execute(() -> {
            String res = DeviceInfoProbe.httpPostXml(host, 8090, "/language", "<sysLanguage>" + code + "</sysLanguage>", 3500);
            ui.post(() -> {
                resultBox.setText("设置语言 (" + code + ") 结果：\n" + (res.startsWith("200") ? "已生效 ✔" : res));
                loadDeviceDetails();
            });
        });
    }

    private void runNetDiag() {
        if (!DeviceInfoProbe.open(host, 23, 1000)) {
            resultBox.setText("网络自检需要 Root Telnet 支持（当前 23 端口未开启）。");
            return;
        }
        toast("正在让音箱自检网络，约 5 秒...");
        resultBox.setText("正在测试 IP 获取、DNS 解析、外网 Ping、云端连接...");
        io.execute(() -> {
            String r = DeviceInfoProbe.netAnalysis(host);
            ui.post(() -> resultBox.setText("【音箱网络自检结果】\n" + r));
        });
    }

    private void manageGuard(String action) {
        if (!DeviceInfoProbe.open(host, 23, 1000)) {
            resultBox.setText("该功能需要 Root Telnet（请先在【QPlay 解锁工具】执行阶段 1 和 2）。");
            return;
        }
        resultBox.setText("正在执行操作...");
        io.execute(() -> {
            String r = DeviceInfoProbe.manageDaemon(this, host, action);
            ui.post(() -> {
                resultBox.setText(r);
                loadDeviceDetails();
            });
        });
    }

    @Override
    protected void onDestroy() {
        polling = false;
        super.onDestroy();
    }
}
