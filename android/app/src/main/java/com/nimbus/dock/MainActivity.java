package com.nimbus.dock;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Set-up screen: API key, permissions, screen reading, language, start/stop. */
public class MainActivity extends Activity {
    static final int REQ_SCREEN = 41, REQ_PERMS = 42;
    private EditText keyIn;
    private Button overlayBtn, micBtn, notifBtn, screenBtn, startBtn, enBtn, koBtn, voiceBtn;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable poll = new Runnable() { @Override public void run() { refreshVoice(); if (!ModelDownloader.busyLang.isEmpty()) ui.postDelayed(this, 500); } };
    private TextView status;

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private GradientDrawable round(int color, float r, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(r));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private Button button(String s, boolean primary) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(s);
        b.setTextSize(15);
        b.setTextColor(primary ? Color.BLACK : Color.WHITE);
        b.setBackground(round(primary ? 0xFFF5F3F7 : 0x1FFFFFFF, 14, primary ? 0 : 0x33FFFFFF));
        b.setStateListAnimator(null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(50));
        lp.topMargin = dp(10);
        b.setLayoutParams(lp);
        return b;
    }

    private void section(LinearLayout root, String title, String note) {
        TextView h = text(title, 13, 0xFF9A97A3, true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(26);
        h.setLayoutParams(lp);
        root.addView(h);
        if (note != null) {
            TextView n = text(note, 14, 0xFFB9B6C0, false);
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(-1, -2);
            lp2.topMargin = dp(4);
            n.setLayoutParams(lp2);
            root.addView(n);
        }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.BLACK);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(40), dp(24), dp(40));
        sv.addView(root);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        root.addView(logo, new LinearLayout.LayoutParams(dp(64), dp(64)));
        TextView title = text("Nimbus", 34, Color.WHITE, true);
        root.addView(title);
        root.addView(text("A small tab on the right edge of your screen. Swipe it left to ask Claude about what's on your screen, or hold it and speak.", 15, 0xFFB9B6C0, false));

        section(root, "CLAUDE API KEY", "Make one at console.anthropic.com. It stays on this phone.");
        keyIn = new EditText(this);
        keyIn.setHint("sk-ant-...");
        keyIn.setHintTextColor(0xFF6E6B76);
        keyIn.setTextColor(Color.WHITE);
        keyIn.setSingleLine(true);
        keyIn.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyIn.setBackground(round(0x14FFFFFF, 12, 0x33FFFFFF));
        keyIn.setPadding(dp(14), 0, dp(14), 0);
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(-1, dp(50));
        klp.topMargin = dp(10);
        root.addView(keyIn, klp);
        if (!Prefs.key(this).isEmpty()) keyIn.setHint("Saved. Paste a new key to change it.");
        Button save = button("Save key", false);
        save.setOnClickListener(v -> {
            String k = keyIn.getText().toString().trim();
            if (!k.startsWith("sk-ant-")) { toast("That doesn't look like a Claude API key."); return; }
            Prefs.put(this, "apiKey", k);
            keyIn.setText("");
            keyIn.setHint("Saved. Paste a new key to change it.");
            toast("Key saved");
            refresh();
        });
        root.addView(save);

        section(root, "PERMISSIONS", null);
        overlayBtn = button("", false);
        overlayBtn.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))));
        root.addView(overlayBtn);
        micBtn = button("", false);
        micBtn.setOnClickListener(v -> requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERMS));
        root.addView(micBtn);
        notifBtn = button("", false);
        notifBtn.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERMS);
        });
        root.addView(notifBtn);

        section(root, "SCREEN", "Lets Nimbus see what's on your screen when you ask. Android shows a screen-sharing notice while this is on. You'll need to turn it on again after the phone restarts.");
        screenBtn = button("", false);
        screenBtn.setOnClickListener(v -> {
            if (NimbusService.projecting) {
                startService(new Intent(this, NimbusService.class).setAction(NimbusService.ACT_STOP_SCREEN));
                screenBtn.postDelayed(this::refresh, 400);
            } else {
                if (!NimbusService.running) { toast("Start Nimbus first."); return; }
                MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
                // Always the whole screen: sharing just one app would hide everything else from Nimbus.
                Intent ask = Build.VERSION.SDK_INT >= 34
                        ? mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
                        : mpm.createScreenCaptureIntent();
                startActivityForResult(ask, REQ_SCREEN);
            }
        });
        root.addView(screenBtn);

        section(root, "VOICE LANGUAGE", null);
        LinearLayout langRow = new LinearLayout(this);
        langRow.setOrientation(LinearLayout.HORIZONTAL);
        enBtn = button("English", false);
        koBtn = button("한국어", false);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(46), 1);
        half.topMargin = dp(10);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, dp(46), 1);
        half2.topMargin = dp(10);
        half2.leftMargin = dp(8);
        langRow.addView(enBtn, half);
        langRow.addView(koBtn, half2);
        enBtn.setOnClickListener(v -> { Prefs.put(this, "lang", "en"); refresh(); });
        koBtn.setOnClickListener(v -> { Prefs.put(this, "lang", "ko"); refresh(); });
        root.addView(langRow);
        TextView vnote = text("Speech is turned into text on this phone, with the same models as Nimbus on PC: Parakeet for English, SenseVoice for Korean. Each is downloaded once (use Wi-Fi). It only uses memory while you're talking.", 14, 0xFFB9B6C0, false);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, -2);
        vlp.topMargin = dp(10);
        root.addView(vnote, vlp);
        voiceBtn = button("", false);
        voiceBtn.setOnClickListener(v -> {
            String lang = Prefs.lang(this);
            if (SttEngine.ready(ModelDownloader.root(this), lang)) return;
            if (ModelDownloader.start(this, lang)) ui.post(poll);
            refreshVoice();
        });
        root.addView(voiceBtn);

        startBtn = button("", true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, dp(54));
        slp.topMargin = dp(30);
        startBtn.setLayoutParams(slp);
        startBtn.setOnClickListener(v -> {
            if (NimbusService.running) {
                Prefs.put(this, "running", "0");
                stopService(new Intent(this, NimbusService.class));
            } else {
                if (Prefs.key(this).isEmpty()) { toast("Save your API key first."); return; }
                if (!Settings.canDrawOverlays(this)) { toast("Allow \"Display over other apps\" first."); return; }
                Prefs.put(this, "running", "1");
                startForegroundService(new Intent(this, NimbusService.class));
            }
            startBtn.postDelayed(this::refresh, 500);
        });
        root.addView(startBtn);

        status = text("", 13, 0xFF8E8B96, false);
        status.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(-1, -2);
        stlp.topMargin = dp(14);
        root.addView(status, stlp);

        setContentView(sv);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void mark(Button b, String label, boolean done) {
        b.setText((done ? "✓  " : "") + label);
        b.setTextColor(done ? 0xFF9FE0B4 : Color.WHITE);
        b.setEnabled(!done);
    }

    private void refreshVoice() {
        String lang = Prefs.lang(this), name = "ko".equals(lang) ? "Korean" : "English";
        boolean ready = SttEngine.ready(ModelDownloader.root(this), lang);
        String busy = ModelDownloader.busyLang;
        if (!busy.isEmpty()) {
            long d = ModelDownloader.done, t = ModelDownloader.total;
            String bn = "ko".equals(busy) ? "Korean" : "English";
            voiceBtn.setText(t > 0 ? String.format(java.util.Locale.UK, "Downloading %s voice… %d%% of %d MB", bn, d * 100 / t, t / 1000000) : "Downloading " + bn + " voice…");
            voiceBtn.setTextColor(Color.WHITE);
            voiceBtn.setEnabled(false);
        } else if (ready) {
            voiceBtn.setText("✓  " + name + " voice is ready");
            voiceBtn.setTextColor(0xFF9FE0B4);
            voiceBtn.setEnabled(false);
        } else {
            voiceBtn.setText(ModelDownloader.error.isEmpty() ? "Download the " + name + " voice" : "Download failed (" + ModelDownloader.error + "). Try again");
            voiceBtn.setTextColor(Color.WHITE);
            voiceBtn.setEnabled(true);
        }
    }

    private void refresh() {
        mark(overlayBtn, "Allow \"Display over other apps\"", Settings.canDrawOverlays(this));
        mark(micBtn, "Allow microphone (for talking to Nimbus)", checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED);
        boolean notif = Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        mark(notifBtn, "Allow notifications (reminders and timers)", notif);
        screenBtn.setText(NimbusService.projecting ? "✓  Nimbus can see your screen (tap to stop)" : "Let Nimbus see your screen");
        screenBtn.setTextColor(NimbusService.projecting ? 0xFF9FE0B4 : Color.WHITE);
        boolean ko = "ko".equals(Prefs.lang(this));
        enBtn.setBackground(round(ko ? 0x1FFFFFFF : 0xFFF5F3F7, 14, 0));
        enBtn.setTextColor(ko ? Color.WHITE : Color.BLACK);
        koBtn.setBackground(round(ko ? 0xFFF5F3F7 : 0x1FFFFFFF, 14, 0));
        koBtn.setTextColor(ko ? Color.BLACK : Color.WHITE);
        refreshVoice();
        if (!ModelDownloader.busyLang.isEmpty()) { ui.removeCallbacks(poll); ui.post(poll); }
        startBtn.setText(NimbusService.running ? "Turn Nimbus off" : "Start Nimbus");
        status.setText(NimbusService.running ? "Nimbus is on. Swipe the tab on the right edge to ask, or hold it to talk." : "Nimbus is off.");
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        if (NimbusService.running) startService(new Intent(this, NimbusService.class).setAction(NimbusService.ACT_REFRESH));
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        refresh();
        if (NimbusService.running) startService(new Intent(this, NimbusService.class).setAction(NimbusService.ACT_REFRESH));
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_SCREEN) {
            if (res == RESULT_OK && data != null) {
                Intent i = new Intent(this, NimbusService.class).setAction(NimbusService.ACT_SCREEN);
                i.putExtra("code", res);
                i.putExtra("data", data);
                startForegroundService(i);
            } else toast("Screen reading not turned on.");
            screenBtn.postDelayed(this::refresh, 600);
        }
    }
}
