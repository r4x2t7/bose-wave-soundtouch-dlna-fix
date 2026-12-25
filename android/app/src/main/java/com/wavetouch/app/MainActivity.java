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
import android.os.PowerManager;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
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
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int BG = Color.rgb(18, 18, 18);
    private static final int CARD = Color.rgb(30, 30, 30);
    private static final int CARD2 = Color.rgb(40, 40, 40);
    private static final int GREEN = Color.rgb(29, 185, 84);
    private static final int TEXT = Color.rgb(244, 244, 244);
    private static final int SUB = Color.rgb(175, 175, 175);
    private static final int AMBER = Color.rgb(235, 170, 40);

    private SharedPreferences prefs;
    private SoundTouchApi api;
    private String host = "192.168.10.5";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newCachedThreadPool();
    private boolean polling = true;
    private boolean muteBusy = false;
    private String lastTrackKey = "";

    // Main UI widgets
    private LinearLayout root, content, playCol, unlockTab;
    private View playTabView;
    private TextView tvHeaderName, tvConn, tabPlayBtn, tabUnlockBtn;
    private ImageView ivArt;
    private TextView tvTrack, tvArtist, tvSource, tvQuality, tvQualitySrc, tvCurTime, tvTotTime, tvPlayBtn, tvMute, tvVolLabel, tvBassLabel;
    private SeekBar sbProgress, sbVolume, sbBass;
    private boolean seekTouching = false;
    private Bitmap curArtBitmap = null;
    private String loadedArtUrl = "";

    // Unlock UI widgets
    private TextView stTelnet, stDlna, stFw;
    private TextView unlockLog;
    private ProgressBar pbUnlock;
    private ScrollView unlockScroll;
    private int lastQualityProbe = 0;

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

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
        host = prefs.getString("host", "192.168.10.5");
        api = new SoundTouchApi(host);

        // MulticastLock 方便局域网发现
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

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, 0, 1f);
        root.addView(content, clp);

        buildPlayTab();
        buildUnlockTab();
        showTab(0);

        startPolling();
    }

    private void buildHeader() {
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.VERTICAL);
        h.setPadding(dp(20), dp(36), dp(20), dp(10));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        tvHeaderName = tv("WaveTouch", 20, TEXT, Typeface.BOLD);
        tvConn = tv("● 连接中...", 12, SUB, Typeface.NORMAL);
        left.addView(tvHeaderName);
        left.addView(tvConn);
        top.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));

        Button bSet = new Button(this);
        bSet.setText("设备 IP");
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
        tabs.addView(tabPlayBtn, lpWeight(1));
        tabs.addView(tabUnlockBtn, lpWeight(1));
        root.addView(tabs);
    }

    private LinearLayout.LayoutParams lpWeight(float w) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), w);
        lp.setMargins(dp(4), 0, dp(4), 0);
        return lp;
    }

    private TextView makeTab(String s, boolean on, Runnable r) {
        TextView t = tv(s, 14, on ? Color.BLACK : TEXT, Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(bg(on ? GREEN : CARD, 21));
        t.setOnClickListener(v -> r.run());
        return t;
    }

    private void showTab(int idx) {
        content.removeAllViews();
        if (idx == 0) {
            content.addView(playTabView, new LinearLayout.LayoutParams(-1, -1));
            tabPlayBtn.setBackground(bg(GREEN, 21));
            tabPlayBtn.setTextColor(Color.BLACK);
            tabUnlockBtn.setBackground(bg(CARD, 21));
            tabUnlockBtn.setTextColor(TEXT);
        } else {
            content.addView(unlockTab, new LinearLayout.LayoutParams(-1, -1));
            tabUnlockBtn.setBackground(bg(GREEN, 21));
            tabUnlockBtn.setTextColor(Color.BLACK);
            tabPlayBtn.setBackground(bg(CARD, 21));
            tabPlayBtn.setTextColor(TEXT);
            refreshUnlockStatus();
        }
    }

    // ================= 播放页 =================

    private void buildPlayTab() {
        LinearLayout playTab = new LinearLayout(this);
        this.playCol = playTab;
        playTab.setOrientation(LinearLayout.VERTICAL);
        playTab.setPadding(dp(18), dp(4), dp(18), dp(24));

        // 封面卡片
        FrameLayout artWrap = new FrameLayout(this);
        artWrap.setPadding(dp(4), dp(4), dp(4), dp(12));
        ivArt = new ImageView(this);
        ivArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable artBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{Color.rgb(45, 125, 75), Color.rgb(22, 48, 36)});
        artBg.setCornerRadius(dp(16));
        ivArt.setBackground(artBg);
        ivArt.setImageResource(android.R.drawable.ic_media_play);
        artWrap.addView(ivArt, new FrameLayout.LayoutParams(-1, dp(270)));
        LinearLayout.LayoutParams awLp = new LinearLayout.LayoutParams(-1, -2);
        playTab.addView(artWrap, awLp);

        tvTrack = tv("等待音箱响应...", 23, TEXT, Typeface.BOLD);
        tvTrack.setSingleLine(true);
        tvTrack.setEllipsize(android.text.TextUtils.TruncateAt.END);
        playTab.addView(tvTrack);

        tvArtist = tv("--", 15, SUB, Typeface.NORMAL);
        tvArtist.setPadding(0, dp(4), 0, dp(8));
        playTab.addView(tvArtist);

        // 音质徽标行
        LinearLayout badgeRow = new LinearLayout(this);
        badgeRow.setOrientation(LinearLayout.HORIZONTAL);
        tvQuality = tv("44.1 kHz · -- kbps", 12, GREEN, Typeface.BOLD);
        tvQuality.setBackground(bg(Color.rgb(22, 50, 32), 8));
        tvQuality.setPadding(dp(10), dp(5), dp(10), dp(5));
        tvSource = tv("音源: --", 12, TEXT, Typeface.BOLD);
        tvSource.setBackground(bg(CARD2, 8));
        tvSource.setPadding(dp(10), dp(5), dp(10), dp(5));
        badgeRow.addView(tvQuality, lpMarginRight(8));
        badgeRow.addView(tvSource);
        playTab.addView(badgeRow);

        tvQualitySrc = tv("采样率/码率来源：自动检测", 11, SUB, Typeface.NORMAL);
        tvQualitySrc.setPadding(0, dp(5), 0, dp(4));
        playTab.addView(tvQualitySrc);

        // 进度条
        LinearLayout timeRow = new LinearLayout(this);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        tvCurTime = tv("0:00", 11, SUB, Typeface.NORMAL);
        tvTotTime = tv("0:00", 11, SUB, Typeface.NORMAL);
        sbProgress = new SeekBar(this);
        sbProgress.setMax(1000);
        sbProgress.setProgressTintList(android.content.res.ColorStateList.valueOf(GREEN));
        timeRow.addView(tvCurTime);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, -2, 1f);
        timeRow.addView(sbProgress, slp);
        timeRow.addView(tvTotTime);
        playTab.addView(timeRow);
        sbProgress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {}
            public void onStartTrackingTouch(SeekBar sb) { seekTouching = true; }
            public void onStopTrackingTouch(SeekBar sb) {
                seekTouching = false; // 老款固件不支持任意 seek，进度条只读显示
            }
        });

        // 播放控制大按钮行
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        controls.setPadding(0, dp(6), 0, dp(14));

        TextView bPrev = roundBtn("⏮", 26, CARD2, TEXT);
        tvPlayBtn = roundBtn("▶", 30, GREEN, Color.BLACK);
        TextView bNext = roundBtn("⏭", 26, CARD2, TEXT);
        TextView bStop = roundBtn("■", 20, CARD2, TEXT);

        bPrev.setOnClickListener(v -> runKey("PREVIOUS"));
        tvPlayBtn.setOnClickListener(v -> runKey("PLAY_PAUSE"));
        bNext.setOnClickListener(v -> runKey("NEXT"));
        bStop.setOnClickListener(v -> runKey("STOP"));

        controls.addView(bStop, roundLp(44, 44, 8));
        controls.addView(bPrev, roundLp(56, 56, 8));
        controls.addView(tvPlayBtn, roundLp(74, 74, 8));
        controls.addView(bNext, roundLp(56, 56, 8));
        playTab.addView(controls);

        // 音量 / Bass 卡片
        LinearLayout vcard = new LinearLayout(this);
        vcard.setOrientation(LinearLayout.VERTICAL);
        vcard.setBackground(bg(CARD, 16));
        vcard.setPadding(dp(16), dp(12), dp(16), dp(12));

        LinearLayout vr1 = new LinearLayout(this);
        tvVolLabel = tv("音量 0", 13, TEXT, Typeface.BOLD);
        tvMute = tv("静音", 12, AMBER, Typeface.BOLD);
        vr1.addView(tvVolLabel, new LinearLayout.LayoutParams(0, -2, 1f));
        vr1.addView(tvMute);
        tvMute.setOnClickListener(v -> {
            io.execute(() -> {
                api.key("MUTE");
                try { Thread.sleep(300); } catch (Exception ignored) {}
                runAsyncRefresh();
            });
        });
        vcard.addView(vr1);

        sbVolume = new SeekBar(this);
        sbVolume.setMax(100);
        sbVolume.setProgressTintList(android.content.res.ColorStateList.valueOf(GREEN));
        sbVolume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (fromUser) tvVolLabel.setText("音量 " + p);
            }
            public void onStartTrackingTouch(SeekBar sb) { muteBusy = true; }
            public void onStopTrackingTouch(SeekBar sb) {
                int p = sb.getProgress();
                io.execute(() -> api.setVolume(p));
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
                int b = sb.getProgress() - 9;
                io.execute(() -> api.setBass(b));
                muteBusy = false;
            }
        });
        vcard.addView(sbBass);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, -2);
        vlp.setMargins(0, 0, 0, dp(14));
        playTab.addView(vcard, vlp);

        // 音源快捷切换
        TextView srcTitle = tv("音源切换", 14, SUB, Typeface.BOLD);
        srcTitle.setPadding(0, 0, 0, dp(8));
        playTab.addView(srcTitle);

        LinearLayout srcRow = new LinearLayout(this);
        srcRow.setOrientation(LinearLayout.HORIZONTAL);
        addSrcChip(srcRow, "CD / 本地", "LOCAL", "");
        addSrcChip(srcRow, "AirPlay 1", "AIRPLAY", "");
        addSrcChip(srcRow, "AUX 线路", "AUX", "");
        playTab.addView(srcRow);

        LinearLayout srcRow2 = new LinearLayout(this);
        srcRow2.setOrientation(LinearLayout.HORIZONTAL);
        srcRow2.setPadding(0, dp(8), 0, 0);
        addSrcChip(srcRow2, "唤醒 / 待机", "POWER_TOGGLE", "");
        addSrcChip(srcRow2, "网络电台", "INTERNET_RADIO", "");
        addSrcChip(srcRow2, "重新扫描", "RESCAN", "");
        playTab.addView(srcRow2);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(playTab, new ScrollView.LayoutParams(-1, -2));
        this.playTabView = sv;
    }

    private LinearLayout.LayoutParams lpMarginRight(int m) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(0, 0, dp(m), 0);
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

    private void addSrcChip(LinearLayout row, String label, String src, String loc) {
        TextView b = tv(label, 12, TEXT, Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setBackground(bg(CARD2, 20));
        b.setPadding(dp(10), dp(10), dp(10), dp(10));
        b.setOnClickListener(v -> {
            if ("POWER_TOGGLE".equals(src)) {
                io.execute(() -> { api.key("POWER"); runAsyncRefresh(); });
            } else if ("RESCAN".equals(src)) {
                rescanSpeaker();
            } else {
                io.execute(() -> { api.selectSource(src, loc); runAsyncRefresh(); });
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(0, 0, dp(6), 0);
        row.addView(b, lp);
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

        Button b1 = bigGreenBtn("阶段 1：解锁 Root Telnet\n自动下载固件 -> 打补丁 -> 刷入 17008");
        b1.setOnClickListener(v -> confirmRunStage(1));
        col.addView(b1, lpBottomMargin(10));

        Button b2 = bigGreenBtn("阶段 2：开启 QQ 音乐 QPlay / DLNA\n改端口 45678 + 修复空地址 bug + 写备用槽");
        b2.setBackground(bg(Color.rgb(25, 118, 210), 14));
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

    private LinearLayout.LayoutParams lpBottomMargin(int m) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, dp(m));
        return lp;
    }

    private Button bigGreenBtn(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextColor(Color.WHITE);
        b.setTextSize(13);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setBackground(bg(GREEN, 14));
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

    private void setPb(int p) {
        ui.post(() -> pbUnlock.setProgress(p));
    }

    private void refreshUnlockStatus() {
        io.execute(() -> {
            boolean t = probePort(host, 23);
            boolean d = probePort(host, 45678);
            String ver = "--";
            try { ver = api.pollState().fwVersion; } catch (Exception ignored) {}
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
                    logUnlock("已导入本地 Update.stu（" + out.length() + " 字节）。阶段 1 下次执行将使用它。");
                } catch (Exception e) {
                    logUnlock("导入失败：" + e.getMessage());
                }
            });
        }
    }

    // ================= 轮询与状态刷新 =================

    private void runAsyncRefresh() {
        io.execute(() -> {
            try {
                SoundTouchApi.State s = api.pollState();
                applyState(s);
            } catch (Exception ignored) {}
        });
    }

    private void startPolling() {
        Thread t = new Thread(() -> {
            while (polling) {
                try {
                    SoundTouchApi.State s = api.pollState();
                    applyState(s);

                    // 音质（采样率/码率）探测
                    final AudioInfoProbe.Quality q = probeQuality(s);
                    if (q != null) {
                        ui.post(() -> {
                            if (q.sampleRate > 0) tvQuality.setText(q.summary());
                            tvQualitySrc.setText("音频格式: " + (q.codec.isEmpty() ? "--" : q.codec) +
                                "   来源: " + ("telnet".equals(q.source) ? "音箱解码器实测" : "estimate".equals(q.source) ? "估算" : "音频流头解析"));
                        });
                    }
                    if (q == null) {
                        ui.post(() -> {
                            tvQuality.setText("音质: " + s.formatHint + " 流");
                            tvQualitySrc.setText("提示：解锁 Root 后可显示精确 kHz/kbps");
                        });
                    }
                } catch (Exception ignored) {}
                try { Thread.sleep(3000); } catch (Exception ignored) {}
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private AudioInfoProbe.Quality probeQuality(SoundTouchApi.State s) {
        lastQualityProbe++;
        // 优先 root telnet 读取 APServer 解码器真实采样率与码率（每 12 秒查一次）
        if (probePort(host, 23) && (lastQualityProbe <= 2 || lastQualityProbe % 4 == 0 || "PLAYING".equalsIgnoreCase(s.playStatus) || "BUFFERING".equalsIgnoreCase(s.playStatus))) {
            AudioInfoProbe.Quality qt = AudioInfoProbe.probeTelnet(host);
            if (qt != null && qt.sampleRate > 0) return qt;
        }
        // 其次用流 URL 解析文件头
        if (s.uri != null && !s.uri.isEmpty() && (s.playStatus != null && !s.playStatus.contains("STOP") || s.playStatus == null)) {
            AudioInfoProbe.Quality qs = AudioInfoProbe.probeStream(s.uri, s.formatHint);
            if (qs != null && qs.sampleRate > 0) return qs;
        }
        // 缓存
        return null;
    }

    private void applyState(SoundTouchApi.State s) {
        ui.post(() -> {
            tvHeaderName.setText(s.name.isEmpty() ? "Bose SoundTouch" : s.name);
            String srcLabel = SoundTouchApi.sourceLabel(s.source);
            boolean playing = "PLAY_STATE".equals(s.playStatus) || "PLAYING".equals(s.playStatus);
            tvConn.setText("● 已连接 " + host + "   " + srcLabel);
            tvConn.setTextColor(GREEN);

            if (!"STANDBY".equals(s.source)) {
                tvTrack.setText(s.track == null || s.track.isEmpty() ? s.name : s.track);
                tvArtist.setText(s.artist == null || s.artist.isEmpty() ? srcLabel : s.artist);
            } else {
                tvTrack.setText("待机中 Standby");
                tvArtist.setText("点击 ▶ 唤醒音箱或选择音源");
            }
            tvSource.setText("音源: " + srcLabel);
            tvPlayBtn.setText(playing ? "❚❚" : "▶");

            if (!muteBusy) {
                sbVolume.setProgress(s.volume);
                tvVolLabel.setText(s.mute ? "音量 " + s.volume + "（已静音）" : "音量 " + s.volume);
                sbBass.setProgress(Math.min(9, Math.max(0, s.bass + 9)));
                tvBassLabel.setText("低音 Bass " + s.bass);
            }

            if (!seekTouching && s.totalSec > 0) {
                tvCurTime.setText(fmtTime(s.offsetSec));
                tvTotTime.setText(fmtTime(s.totalSec));
                sbProgress.setProgress((int) Math.min(1000, s.offsetSec * 1000 / s.totalSec));
            } else if (s.totalSec == 0) {
                tvCurTime.setText(s.location != null && !s.location.isEmpty() ? "LIVE / PUSH" : "--:--");
                tvTotTime.setText("");
                sbProgress.setProgress(0);
            }

            // 封面加载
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
                    curArtBitmap = b;
                    ui.post(() -> ivArt.setImageBitmap(b));
                }
            } catch (Exception ignored) {}
        });
    }

    private void runKey(String key) {
        io.execute(() -> {
            api.key(key);
            try { Thread.sleep(400); } catch (Exception ignored) {}
            runAsyncRefresh();
        });
    }

    private void showHostDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(10), dp(20), 0);
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        et.setText(host);
        et.setTextSize(16);
        box.addView(et);

        new AlertDialog.Builder(this)
            .setTitle("音箱 IP 设置")
            .setView(box)
            .setPositiveButton("保存", (d, w) -> {
                String v = et.getText().toString().trim();
                if (!v.isEmpty()) {
                    host = v;
                    api.host = v;
                    prefs.edit().putString("host", host).apply();
                    rescanSpeaker();
                }
            })
            .setNeutralButton("自动搜索", (d, w) -> { rescanSpeaker(); })
            .setNegativeButton("取消", null)
            .show();
    }

    private void rescanSpeaker() {
        io.execute(() -> {
            runAsyncRefresh();
            refreshUnlockStatus();
        });
    }

    private static boolean probePort(String h, int p) {
        try { java.net.Socket s = new java.net.Socket(); s.connect(new java.net.InetSocketAddress(h, p), 1200); s.close(); return true; }
        catch (Exception e) { return false; }
    }

    @Override
    protected void onDestroy() {
        polling = false;
        super.onDestroy();
    }
}
