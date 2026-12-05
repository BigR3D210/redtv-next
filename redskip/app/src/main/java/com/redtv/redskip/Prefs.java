package com.redtv.redskip;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

final class Prefs {
    private Prefs() {}

    static final String NAME = "redskip";
    static final String INTRO = "feat_intro", RECAP = "feat_recap", CREDITS = "feat_credits", STILL = "feat_still";
    static final String LEARN = "learn", COUNT = "count";

    static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    /** First run: Crunchyroll starts OFF if CrunchySkip is installed, so the two never fight. */
    static void initDefaults(Context c) {
        SharedPreferences sp = sp(c);
        if (sp.getBoolean("init", false)) return;
        sp.edit().putBoolean("init", true)
                .putBoolean("app_" + Targets.CRUNCHYROLL, !installed(c, Targets.CRUNCHYSKIP))
                .apply();
    }

    static boolean appOn(Context c, String pkg) {
        return sp(c).getBoolean("app_" + Targets.appKey(pkg), true);
    }

    static boolean on(Context c, String key) {
        return sp(c).getBoolean(key, !LEARN.equals(key));
    }

    static void set(Context c, String key, boolean value) {
        sp(c).edit().putBoolean(key, value).apply();
    }

    static void addSkip(Context c) {
        SharedPreferences sp = sp(c);
        sp.edit().putInt(COUNT, sp.getInt(COUNT, 0) + 1).apply();
    }

    static boolean installed(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }
}
