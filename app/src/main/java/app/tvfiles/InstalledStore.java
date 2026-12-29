package app.tvfiles;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Packages installed through File Manager: package name -> install time. */
final class InstalledStore {
    private InstalledStore() {}

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("installed", Context.MODE_PRIVATE); }

    static void add(Context c, String pkg) { prefs(c).edit().putLong(pkg, System.currentTimeMillis()).apply(); }

    static void remove(Context c, String pkg) { prefs(c).edit().remove(pkg).apply(); }

    /** Newest first. */
    static List<Map.Entry<String, Long>> all(Context c) {
        List<Map.Entry<String, Long>> out = new ArrayList<>();
        for (Map.Entry<String, ?> e : prefs(c).getAll().entrySet()) {
            if (e.getValue() instanceof Long) out.add(new java.util.AbstractMap.SimpleEntry<>(e.getKey(), (Long) e.getValue()));
        }
        out.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        return out;
    }
}
