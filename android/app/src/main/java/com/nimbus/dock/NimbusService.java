package com.nimbus.dock;

import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.Manifest;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The dock: a small pill at the top of the screen (tap = open, hold = talk),
 * the panel (a web page drawn over other apps), screen reading, speech and timers.
 */
public class NimbusService extends Service {
    static final String ACT_SCREEN = "com.nimbus.dock.SCREEN", ACT_STOP_SCREEN = "com.nimbus.dock.STOP_SCREEN", ACT_REFRESH = "com.nimbus.dock.REFRESH";
    static volatile boolean running = false, projecting = false;
    private static final int NOTIF_ID = 7;

    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private FrameLayout tabWin;
    private LinearLayout pill; // the visible tab on the right edge
    private TextView pillText;
    private View pillDot;
    private GradientDrawable tabBg;
    private WindowManager.LayoutParams pillLp, panelLp;
    private FrameLayout panelRoot;
    private WebView web;
    private boolean panelShown = false, webReady = false;
    private final List<String> pendingJs = new ArrayList<>();
    private long pillTouchAt = 0;

    // screen reading
    private MediaProjection projection;
    private VirtualDisplay vd;
    private ImageReader reader;
    private HandlerThread capThread;
    private volatile Bitmap lastFrame;
    private volatile long lastFrameAt = 0;
    private volatile String panelShot = "";

    // speech (on the phone, like Nimbus on PC)
    private volatile String listenMode = "";
    private boolean holdTalk = false, micFgs = false;
    private volatile boolean recOn = false;
    private Thread recThread;
    private final Runnable unloadVoice = () -> new Thread(SttEngine::release).start();

    // timer
    private long timerEnd = 0, timerLeft = 0, timerTotal = 0;
    private boolean timerPaused = false;
    private String timerLabel = "";
    private final Runnable timerTick = this::tickTimer;

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @Override
    public IBinder onBind(Intent i) { return null; }

    // ---------- foreground notification ----------
    private Notification notification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel("dock") == null) {
            nm.createNotificationChannel(new NotificationChannel("dock", "Nimbus dock", NotificationManager.IMPORTANCE_MIN));
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "dock")
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Nimbus is on")
                .setContentText(projecting ? "Swipe the tab on the right to ask. Nimbus can see your screen." : "Swipe the tab on the right to ask, hold it to talk.")
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void goForeground(boolean withScreen) {
        Notification n = notification();
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        if (Build.VERSION.SDK_INT >= 34) {
            int base = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE | (withScreen ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION : 0);
            try {
                startForeground(NOTIF_ID, n, base | (mic ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0));
                micFgs = mic;
            } catch (Exception e) { // not allowed right now (e.g. started after a restart): no microphone until the app is opened
                startForeground(NOTIF_ID, n, base);
                micFgs = false;
            }
        } else if (Build.VERSION.SDK_INT >= 30) {
            int base = withScreen ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION : 0;
            try { startForeground(NOTIF_ID, n, base | (mic ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0)); micFgs = mic; }
            catch (Exception e) { startForeground(NOTIF_ID, n, base); micFgs = false; }
        } else if (Build.VERSION.SDK_INT >= 29 && withScreen) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            micFgs = true;
        } else {
            startForeground(NOTIF_ID, n);
            micFgs = true;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        goForeground(false);
        wm = getSystemService(WindowManager.class);
        addTab();
    }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        if (i != null && ACT_SCREEN.equals(i.getAction())) {
            int code = i.getIntExtra("code", 0);
            Intent data = Build.VERSION.SDK_INT >= 33 ? i.getParcelableExtra("data", Intent.class) : i.getParcelableExtra("data");
            startScreen(code, data);
        } else if (i != null && ACT_STOP_SCREEN.equals(i.getAction())) {
            stopScreen();
        } else if (i != null && ACT_REFRESH.equals(i.getAction())) {
            goForeground(projecting); // the app is open: pick up the microphone permission
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        stopScreen();
        main.removeCallbacks(timerTick);
        recOn = false;
        main.removeCallbacks(unloadVoice);
        new Thread(SttEngine::release).start();
        try { if (tabWin != null) wm.removeView(tabWin); } catch (Exception ignored) {}
        try { if (panelShown) wm.removeView(panelRoot); } catch (Exception ignored) {}
        if (web != null) web.destroy();
        super.onDestroy();
    }

    // ---------- the tab on the right edge: swipe left to open, hold to talk ----------
    @SuppressLint("ClickableViewAccessibility")
    private void addTab() {
        tabWin = new FrameLayout(this); // wider than the tab so it's easy to grab
        pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        tabBg = new GradientDrawable();
        tabBg.setColor(0xE6000000);
        float r = dp(10);
        tabBg.setCornerRadii(new float[]{r, r, 0, 0, 0, 0, r, r});
        tabBg.setStroke(dp(1), 0x33FFFFFF);
        pill.setBackground(tabBg);
        pillDot = new View(this);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(0xFFFF7A6B);
        pillDot.setBackground(dot);
        pillDot.setVisibility(View.GONE);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dlp.rightMargin = dp(7);
        pill.addView(pillDot, dlp);
        pillText = new TextView(this);
        pillText.setTextColor(Color.WHITE);
        pillText.setTextSize(12.5f);
        pillText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        pillText.setVisibility(View.GONE);
        pill.addView(pillText);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(dp(7), dp(58), Gravity.END | Gravity.CENTER_VERTICAL);
        tabWin.addView(pill, plp);

        DisplayMetrics m = getResources().getDisplayMetrics();
        pillLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, dp(70),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        pillLp.gravity = Gravity.TOP | Gravity.END;
        pillLp.y = (int) (m.heightPixels * 0.30f);
        if (Build.VERSION.SDK_INT >= 28) pillLp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        tabWin.setMinimumWidth(dp(26));

        final float[] start = new float[2];
        final boolean[] opened = {false};
        final Runnable longPress = () -> {
            holdTalk = true;
            vibrate(25);
            startListening("ask");
        };
        tabWin.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    start[0] = e.getRawX(); start[1] = e.getRawY();
                    opened[0] = false; holdTalk = false;
                    pillTouchAt = System.currentTimeMillis();
                    main.postDelayed(longPress, 420);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - start[0], dy = e.getRawY() - start[1];
                    if (!holdTalk && (Math.abs(dx) > dp(8) || Math.abs(dy) > dp(16))) main.removeCallbacks(longPress);
                    if (!holdTalk && !opened[0] && dx < -dp(28) && Math.abs(dy) < dp(60)) {
                        opened[0] = true;
                        vibrate(12);
                        showPanel("tap");
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    main.removeCallbacks(longPress);
                    pillTouchAt = System.currentTimeMillis();
                    if (holdTalk) { holdTalk = false; stopListening(); }
                    else if (!opened[0] && e.getActionMasked() == MotionEvent.ACTION_UP && Math.abs(e.getRawX() - start[0]) < dp(8)) toast("Swipe left to open Nimbus, or hold to talk.");
                    return true;
            }
            return false;
        });
        wm.addView(tabWin, pillLp);
    }

    /** Shows a short label on the tab (Listening…, the timer), or shrinks it back to a thin bar. */
    private void pillState(String text, boolean dotOn) {
        main.post(() -> {
            boolean wide = (text != null && !text.isEmpty()) || dotOn;
            pillDot.setVisibility(dotOn ? View.VISIBLE : View.GONE);
            pillText.setVisibility(text == null || text.isEmpty() ? View.GONE : View.VISIBLE);
            pillText.setText(text == null ? "" : text);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) pill.getLayoutParams();
            lp.width = wide ? FrameLayout.LayoutParams.WRAP_CONTENT : dp(7);
            lp.height = wide ? dp(36) : dp(58);
            pill.setPadding(wide ? dp(12) : 0, 0, wide ? dp(12) : 0, 0);
            pill.setLayoutParams(lp);
        });
    }

    private void refreshPill() {
        if (!listenMode.isEmpty()) return;
        if (timerTotal > 0) pillState("⏱ " + fmt(timerLeftSecs()) + (timerPaused ? "  ❚❚" : ""), false);
        else pillState("", false);
    }

    // ---------- the panel ----------
    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void buildPanel() {
        panelRoot = new FrameLayout(this) {
            @Override
            public boolean dispatchKeyEvent(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && e.getAction() == KeyEvent.ACTION_UP) { hidePanel(); return true; }
                return super.dispatchKeyEvent(e);
            }
        };
        panelRoot.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                main.postDelayed(() -> {
                    if (System.currentTimeMillis() - pillTouchAt > 400 && listenMode.isEmpty()) hidePanel();
                }, 120);
            }
            return false;
        });
        web = new WebView(this);
        web.setBackgroundColor(Color.TRANSPARENT);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setMediaPlaybackRequiresUserGesture(true);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String url) {
                webReady = true;
                for (String js : pendingJs) web.evaluateJavascript(js, null);
                pendingJs.clear();
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, android.webkit.WebResourceRequest r) {
                openUrl(r.getUrl().toString());
                return true;
            }
        });
        panelRoot.addView(web, new FrameLayout.LayoutParams(-1, -1));
        web.loadUrl("file:///android_asset/panel.html");

        DisplayMetrics m = getResources().getDisplayMetrics();
        panelLp = new WindowManager.LayoutParams(
                m.widthPixels - dp(20), (int) (m.heightPixels * 0.70f),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.CENTER_VERTICAL | Gravity.END;
        panelLp.x = dp(10);
        panelLp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        if (Build.VERSION.SDK_INT >= 28) panelLp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
    }

    private void js(String code) {
        main.post(() -> {
            if (web == null) buildPanel();
            if (webReady) web.evaluateJavascript(code, null); else pendingJs.add(code);
        });
    }

    private void showPanel(String how) {
        main.post(() -> {
            if (web == null) buildPanel();
            panelShot = frameBase64(); // what was on screen just before the panel opened
            if (!panelShown && panelRoot.isAttachedToWindow()) { // still sliding out: bring it back
                panelRoot.animate().cancel();
                panelShown = true;
                panelRoot.animate().translationX(0).alpha(1f).setDuration(180).start();
            }
            if (!panelShown) {
                try { wm.addView(panelRoot, panelLp); panelShown = true; } catch (Exception e) { return; }
                panelRoot.setTranslationX(panelLp.width);
                panelRoot.setAlpha(0.6f);
                panelRoot.animate().translationX(0).alpha(1f).setDuration(220).start();
            }
            js("NB.onOpen(" + JSONObject.quote(how) + "," + (projecting ? "true" : "false") + ")");
        });
    }

    private void hidePanel() {
        main.post(() -> {
            if (!panelShown) return;
            if ("dict".equals(listenMode) || ("ask".equals(listenMode) && !holdTalk)) stopListening();
            panelShown = false;
            js("NB.onClose()");
            final View pr = panelRoot;
            pr.animate().translationX(panelLp.width).alpha(0.6f).setDuration(180).withEndAction(() -> {
                try { wm.removeView(pr); } catch (Exception ignored) {}
            }).start();
        });
    }

    // ---------- screen reading ----------
    private void startScreen(int code, Intent data) {
        if (data == null) return;
        goForeground(true);
        MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
        try {
            projection = mpm.getMediaProjection(code, data);
        } catch (Exception e) {
            goForeground(false);
            return;
        }
        if (projection == null) { goForeground(false); return; }
        capThread = new HandlerThread("nimbus-capture");
        capThread.start();
        Handler h = new Handler(capThread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() { main.post(() -> stopScreen()); }
        }, h);
        DisplayMetrics m = getResources().getDisplayMetrics();
        float k = Math.min(1f, 1568f / Math.max(m.widthPixels, m.heightPixels));
        int w = Math.max(2, Math.round(m.widthPixels * k)), hh = Math.max(2, Math.round(m.heightPixels * k));
        reader = ImageReader.newInstance(w, hh, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(r -> {
            Image img = null;
            try {
                img = r.acquireLatestImage();
                if (img == null) return;
                long now = System.currentTimeMillis();
                if (panelShown || now - lastFrameAt < 700) return; // don't save frames of the panel itself
                Image.Plane p = img.getPlanes()[0];
                ByteBuffer buf = p.getBuffer();
                int ps = p.getPixelStride(), rs = p.getRowStride();
                Bitmap full = Bitmap.createBitmap(rs / ps, img.getHeight(), Bitmap.Config.ARGB_8888);
                full.copyPixelsFromBuffer(buf);
                Bitmap crop = Bitmap.createBitmap(full, 0, 0, img.getWidth(), img.getHeight());
                if (crop != full) full.recycle();
                lastFrame = crop;
                lastFrameAt = now;
            } catch (Exception ignored) {
            } finally {
                if (img != null) img.close();
            }
        }, h);
        vd = projection.createVirtualDisplay("nimbus", w, hh, m.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, h);
        projecting = true;
        goForeground(true);
    }

    private void stopScreen() {
        boolean was = projecting;
        projecting = false;
        try { if (vd != null) vd.release(); } catch (Exception ignored) {}
        try { if (projection != null) projection.stop(); } catch (Exception ignored) {}
        try { if (reader != null) reader.close(); } catch (Exception ignored) {}
        if (capThread != null) capThread.quitSafely();
        vd = null; projection = null; reader = null; capThread = null; lastFrame = null;
        if (was && running) goForeground(false);
    }

    private String frameBase64() {
        Bitmap b = lastFrame;
        if (!projecting || b == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, 82, out);
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
    }

    // ---------- speech: record here, turn into text with Parakeet (English) or SenseVoice (Korean) ----------
    private void startListening(String mode) {
        main.post(() -> {
            if (recOn) return;
            String lang = Prefs.lang(this);
            if (!SttEngine.ready(ModelDownloader.root(this), lang)) {
                toast(("ko".equals(lang) ? "The Korean" : "The English") + " voice model isn't downloaded yet. Open Nimbus settings to get it.");
                js("NB.onSpeech(" + JSONObject.quote(mode) + ",'nomodel','')");
                return;
            }
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                toast("Nimbus needs the microphone. Open the Nimbus app to allow it.");
                js("NB.onSpeech(" + JSONObject.quote(mode) + ",'perm','')");
                return;
            }
            if (!micFgs && !panelShown) toast("If Nimbus doesn't hear you, open the Nimbus app once so it can use the microphone.");
            main.removeCallbacks(unloadVoice);
            listenMode = mode;
            recOn = true;
            final boolean auto = !holdTalk; // buttons stop by themselves after a pause; holding stops when you let go
            pillState("ask".equals(mode) ? "Listening…" : "Dictating…", true);
            js("NB.onSpeech(" + JSONObject.quote(mode) + ",'start','')");
            new Thread(() -> { try { SttEngine.load(ModelDownloader.root(this), lang); } catch (Throwable ignored) {} }, "nimbus-voice-load").start();
            recThread = new Thread(() -> record(mode, lang, auto), "nimbus-record");
            recThread.start();
        });
    }

    private void stopListening() { recOn = false; }

    @SuppressLint("MissingPermission")
    private void record(String mode, String lang, boolean auto) {
        int rate = 16000;
        int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord ar = null;
        java.io.ByteArrayOutputStream pcm = new java.io.ByteArrayOutputStream();
        try {
            ar = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, rate));
            ar.startRecording();
            short[] buf = new short[rate / 10]; // 100 ms
            byte[] bytes = new byte[buf.length * 2];
            long startAt = System.currentTimeMillis(), lastVoice = 0;
            boolean heard = false;
            while (recOn) {
                int n = ar.read(buf, 0, buf.length);
                if (n <= 0) continue;
                double sum = 0;
                for (int k = 0; k < n; k++) { sum += buf[k] * (double) buf[k]; bytes[2 * k] = (byte) buf[k]; bytes[2 * k + 1] = (byte) (buf[k] >> 8); }
                pcm.write(bytes, 0, n * 2);
                double rms = Math.sqrt(sum / n) / 32768.0;
                final float lv = (float) Math.min(1.0, rms * 12);
                main.post(() -> { pillDot.setAlpha(0.4f + 0.6f * lv); pillDot.setScaleX(0.8f + 0.7f * lv); pillDot.setScaleY(0.8f + 0.7f * lv); });
                long now = System.currentTimeMillis();
                if (rms > 0.02) { heard = true; lastVoice = now; }
                if (auto && heard && now - lastVoice > 1600) break;      // stopped talking
                if (auto && !heard && now - startAt > 8000) break;       // never started
                if (now - startAt > 120000) break;                       // 2 minutes at most
            }
        } catch (Exception e) {
            finishSpeech(mode, "error", "");
            return;
        } finally {
            recOn = false;
            if (ar != null) { try { ar.stop(); } catch (Exception ignored) {} ar.release(); }
        }
        byte[] b = pcm.toByteArray();
        if (b.length < rate * 2 * 3 / 10) { finishSpeech(mode, "nomatch", ""); return; } // under 0.3 s
        float[] samples = new float[b.length / 2];
        for (int k = 0; k < samples.length; k++) samples[k] = (short) ((b[2 * k] & 0xff) | (b[2 * k + 1] << 8)) / 32768f;
        pillState("Writing…", true);
        js("NB.onSpeech(" + JSONObject.quote(mode) + ",'busy','')");
        String text;
        try { text = SttEngine.transcribe(ModelDownloader.root(this), lang, samples); }
        catch (Throwable t) { finishSpeech(mode, "error", ""); return; }
        finishSpeech(mode, text.isEmpty() ? "nomatch" : "final", text);
    }

    private void finishSpeech(String mode, String type, String text) {
        main.post(() -> {
            listenMode = "";
            refreshPill();
            main.removeCallbacks(unloadVoice);
            main.postDelayed(unloadVoice, 120000); // free the memory after 2 minutes without talking
            if ("final".equals(type) && "ask".equals(mode) && !panelShown) showPanel("voice");
            else if ("nomatch".equals(type) && !panelShown) toast("Didn't catch that.");
            else if ("error".equals(type)) toast("The microphone didn't work. Try again.");
            js("NB.onSpeech(" + JSONObject.quote(mode) + "," + JSONObject.quote(type) + "," + JSONObject.quote(text) + ")");
        });
    }

    // ---------- timer ----------
    private long timerLeftSecs() {
        if (timerTotal == 0) return 0;
        if (timerPaused) return timerLeft;
        return Math.max(0, (timerEnd - System.currentTimeMillis() + 999) / 1000);
    }

    private static String fmt(long s) {
        long h = s / 3600, m = (s / 60) % 60, x = s % 60;
        return h > 0 ? String.format(Locale.UK, "%d:%02d:%02d", h, m, x) : String.format(Locale.UK, "%d:%02d", m, x);
    }

    private void tickTimer() {
        main.removeCallbacks(timerTick);
        if (timerTotal == 0) { refreshPill(); return; }
        if (!timerPaused && timerLeftSecs() <= 0) {
            String label = timerLabel;
            timerTotal = 0;
            refreshPill();
            vibratePattern();
            ReminderReceiver.show(this, 2001, "⏱ Timer done", label.isEmpty() ? "Your timer has finished." : label + " is done.");
            pillState("⏱ Done", true);
            main.postDelayed(this::refreshPill, 8000);
            return;
        }
        refreshPill();
        main.postDelayed(timerTick, 500);
    }

    private String timerCmd(String action, long secs, String label) {
        switch (action) {
            case "start":
                if (secs <= 0 || secs > 86400) return "Give seconds between 1 and 86400.";
                timerTotal = secs; timerEnd = System.currentTimeMillis() + secs * 1000; timerPaused = false; timerLabel = label == null ? "" : label;
                break;
            case "pause":
                if (timerTotal == 0) return "No timer is running.";
                if (!timerPaused) { timerLeft = timerLeftSecs(); timerPaused = true; }
                break;
            case "resume":
                if (timerTotal == 0) return "No timer is running.";
                if (timerPaused) { timerEnd = System.currentTimeMillis() + timerLeft * 1000; timerPaused = false; }
                break;
            case "add":
                if (timerTotal == 0) return "No timer is running.";
                if (timerPaused) timerLeft += secs; else timerEnd += secs * 1000;
                timerTotal += secs;
                break;
            case "cancel":
                timerTotal = 0;
                break;
            case "status":
                return timerTotal == 0 ? "No timer is running." : "{\"left\":" + timerLeftSecs() + ",\"paused\":" + timerPaused + ",\"label\":" + JSONObject.quote(timerLabel) + "}";
            default:
                return "Unknown action.";
        }
        main.post(this::tickTimer);
        return "Done: the notch shows it.";
    }

    // ---------- helpers ----------
    private void toast(String s) {
        main.post(() -> Toast.makeText(this, s, Toast.LENGTH_SHORT).show());
    }

    private void vibrate(long ms) {
        Vibrator v = getSystemService(Vibrator.class);
        if (v != null && v.hasVibrator()) v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
    }

    private void vibratePattern() {
        Vibrator v = getSystemService(Vibrator.class);
        if (v != null && v.hasVibrator()) v.vibrate(VibrationEffect.createWaveform(new long[]{0, 300, 200, 300, 200, 300}, -1));
    }

    private void openUrl(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            hidePanel();
        } catch (Exception e) {
            toast("Couldn't open that.");
        }
    }

    private String openApp(String name) {
        String q = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return "";
        PackageManager pm = getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(launcher, 0);
        ResolveInfo best = null;
        int bestScore = 0;
        for (ResolveInfo r : apps) {
            String label = String.valueOf(r.loadLabel(pm)).toLowerCase(Locale.ROOT);
            int score = label.equals(q) ? 100 : label.startsWith(q) ? 80 - Math.min(30, label.length() - q.length()) : label.contains(q) ? 50 - Math.min(30, label.length() - q.length()) : 0;
            if (score > bestScore) { bestScore = score; best = r; }
        }
        if (best == null) return "";
        Intent i = pm.getLaunchIntentForPackage(best.activityInfo.packageName);
        if (i == null) return "";
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
        hidePanel();
        return String.valueOf(best.loadLabel(pm));
    }

    private void remind(String text, long at) {
        AlarmManager am = getSystemService(AlarmManager.class);
        int id = (int) (at / 1000 % 100000) + 3000;
        Intent i = new Intent(this, ReminderReceiver.class).putExtra("text", text).putExtra("id", id);
        PendingIntent pi = PendingIntent.getBroadcast(this, id, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        else am.setWindow(AlarmManager.RTC_WAKEUP, at, 5 * 60 * 1000, pi);
    }

    // ---------- talking to Claude (done here so the panel page needs no internet access of its own) ----------
    private void api(String id, String body) {
        new Thread(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL("https://api.anthropic.com/v1/messages").openConnection();
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setConnectTimeout(20000);
                c.setReadTimeout(120000);
                c.setRequestProperty("content-type", "application/json");
                c.setRequestProperty("x-api-key", Prefs.key(this));
                c.setRequestProperty("anthropic-version", "2023-06-01");
                try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
                int status = c.getResponseCode();
                InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
                if (status >= 400) {
                    StringBuilder sb = new StringBuilder();
                    if (in != null) {
                        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                        String line;
                        while ((line = r.readLine()) != null) sb.append(line);
                    }
                    js("NB.onDone(" + JSONObject.quote(id) + "," + status + "," + JSONObject.quote(sb.toString()) + ")");
                    return;
                }
                BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.startsWith("data:")) js("NB.onSSE(" + JSONObject.quote(id) + "," + JSONObject.quote(line.substring(5).trim()) + ")");
                }
                js("NB.onDone(" + JSONObject.quote(id) + ",200,'')");
            } catch (Exception e) {
                js("NB.onDone(" + JSONObject.quote(id) + ",0," + JSONObject.quote(String.valueOf(e.getMessage())) + ")");
            } finally {
                if (c != null) c.disconnect();
            }
        }).start();
    }

    /** What the panel page can ask the phone to do. */
    private class Bridge {
        @JavascriptInterface public boolean hasKey() { return !Prefs.key(NimbusService.this).isEmpty(); }
        @JavascriptInterface public String pref(String k, String def) { return Prefs.get(NimbusService.this, "p_" + k, def); }
        @JavascriptInterface public void setPref(String k, String v) { Prefs.put(NimbusService.this, "p_" + k, v); }
        @JavascriptInterface public String lang() { return Prefs.lang(NimbusService.this); }
        @JavascriptInterface public boolean canSee() { return projecting; }
        @JavascriptInterface public String shot() { return panelShot; }
        @JavascriptInterface public void api(String id, String body) { NimbusService.this.api(id, body); }
        @JavascriptInterface public void listen(String mode) { holdTalk = false; startListening(mode); }
        @JavascriptInterface public boolean voiceReady() { return SttEngine.ready(ModelDownloader.root(NimbusService.this), Prefs.lang(NimbusService.this)); }
        @JavascriptInterface public void stopListen() { stopListening(); }
        @JavascriptInterface public void copy(String text) {
            main.post(() -> {
                ClipboardManager cm = getSystemService(ClipboardManager.class);
                cm.setPrimaryClip(ClipData.newPlainText("Nimbus", text));
            });
        }
        @JavascriptInterface public void openUrl(String url) { NimbusService.this.openUrl(url); }
        @JavascriptInterface public String openApp(String name) {
            final String[] out = {""};
            final Object lock = new Object();
            main.post(() -> { synchronized (lock) { try { out[0] = NimbusService.this.openApp(name); } catch (Exception ignored) {} lock.notifyAll(); } });
            synchronized (lock) { try { lock.wait(3000); } catch (InterruptedException ignored) {} }
            return out[0];
        }
        @JavascriptInterface public void remind(String text, double at) { NimbusService.this.remind(text, (long) at); }
        @JavascriptInterface public String timer(String action, double secs, String label) { return timerCmd(action, (long) secs, label); }
        @JavascriptInterface public void close() { hidePanel(); }
        @JavascriptInterface public void openSettings() {
            hidePanel();
            startActivity(new Intent(NimbusService.this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        @JavascriptInterface public void toast(String s) { NimbusService.this.toast(s); }
        @JavascriptInterface public void tick() { vibrate(12); }
    }
}
