package com.redtv.redskip;

import android.app.Activity;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Settings screen: status, one-press enable, per-app and per-button switches, Learn mode. */
public class MainActivity extends Activity {
    private TextView status;
    private TextView count;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Prefs.initDefaults(this);
        int pad = dp(24);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad * 2, pad, pad * 2, pad);
        box.setBackgroundColor(Color.parseColor("#121212"));

        TextView title = text("RedSkip", 30);
        title.setTextColor(Color.parseColor("#E53935"));
        box.addView(title);
        box.addView(text("Skips intros, recaps and credits, goes to the next episode, and answers \"Still watching?\" for you.", 15));

        status = text("", 18);
        status.setPadding(0, dp(12), 0, dp(4));
        box.addView(status);

        Button enable = new Button(this);
        enable.setText("Enable service in app");
        enable.setOnClickListener(v -> {
            if (!selfEnable()) status.setText("Status: OFF. Run RedSkip-Setup.bat on your PC once, then press this again.");
            else refresh();
        });
        box.addView(enable);
        Button settings = new Button(this);
        settings.setText("Open Accessibility settings");
        settings.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        box.addView(settings);

        box.addView(header("Apps"));
        for (String[] app : Targets.APPS) {
            String pkg = app[0];
            String name = app[1];
            if (Targets.CRUNCHYROLL.equals(pkg) && Prefs.installed(this, Targets.CRUNCHYSKIP)) name += "  (CrunchySkip also installed)";
            else if (!Prefs.installed(this, pkg) && !(Targets.CRUNCHYROLL.equals(pkg) && Prefs.installed(this, "com.crunchyroll.tv"))) name += "  (not installed)";
            box.addView(toggle(name, "app_" + pkg, Prefs.appOn(this, pkg)));
        }

        box.addView(header("Buttons to press"));
        box.addView(toggle("Skip Intro / Opening", Prefs.INTRO, Prefs.on(this, Prefs.INTRO)));
        box.addView(toggle("Skip Recap", Prefs.RECAP, Prefs.on(this, Prefs.RECAP)));
        box.addView(toggle("Skip Credits / Next Episode", Prefs.CREDITS, Prefs.on(this, Prefs.CREDITS)));
        box.addView(toggle("Answer \"Still watching?\"", Prefs.STILL, Prefs.on(this, Prefs.STILL)));

        box.addView(header("Tuning"));
        box.addView(toggle("Learn mode (logs on-screen button text so Claude can tune RedSkip)", Prefs.LEARN, Prefs.on(this, Prefs.LEARN)));
        count = text("", 15);
        box.addView(count);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        setContentView(scroll);
        enable.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        status.setText(enabled() ? "Status: ON - ready" : "Status: OFF - press Enable service in app");
        status.setTextColor(enabled() ? Color.parseColor("#66BB6A") : Color.parseColor("#FFA726"));
        count.setText("Buttons pressed so far: " + Prefs.sp(this).getInt(Prefs.COUNT, 0));
    }

    private String component() {
        return new ComponentName(this, SkipService.class).flattenToString();
    }

    private boolean enabled() {
        String cur = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return cur != null && cur.toLowerCase().contains(getPackageName().toLowerCase() + "/");
    }

    /** Needs WRITE_SECURE_SETTINGS, granted once from the PC (RedSkip-Setup.bat). */
    private boolean selfEnable() {
        try {
            ContentResolver cr = getContentResolver();
            String cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (cur == null || "null".equals(cur)) cur = "";
            if (!cur.toLowerCase().contains(getPackageName().toLowerCase() + "/")) {
                cur = cur.isEmpty() ? component() : cur + ":" + component();
            }
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, cur);
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            return true;
        } catch (SecurityException e) {
            return false;
        }
    }

    private CheckBox toggle(String label, String key, boolean value) {
        CheckBox box = new CheckBox(this);
        box.setText(label);
        box.setTextSize(16);
        box.setTextColor(Color.WHITE);
        box.setChecked(value);
        box.setOnCheckedChangeListener((b, checked) -> Prefs.set(this, key, checked));
        return box;
    }

    private TextView header(String label) {
        TextView t = text(label, 20);
        t.setPadding(0, dp(18), 0, dp(4));
        t.setTextColor(Color.parseColor("#E53935"));
        return t;
    }

    private TextView text(String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(Color.WHITE);
        t.setFocusable(false);
        t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        return t;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
