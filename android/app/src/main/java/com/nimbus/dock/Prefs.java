package com.nimbus.dock;

import android.content.Context;
import android.content.SharedPreferences;

/** Small settings store. Everything stays in this app's private storage on the phone. */
final class Prefs {
    private Prefs() {}

    static SharedPreferences of(Context c) {
        return c.getSharedPreferences("nimbus", Context.MODE_PRIVATE);
    }

    static String get(Context c, String k, String def) {
        return of(c).getString(k, def);
    }

    static void put(Context c, String k, String v) {
        of(c).edit().putString(k, v).apply();
    }

    static String key(Context c) {
        return get(c, "apiKey", "");
    }

    static String lang(Context c) {
        return get(c, "lang", "en");
    }
}
