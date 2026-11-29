package vn.ballsortbot;

import android.content.Context;
import android.content.SharedPreferences;

final class LastReport {
    private static final String KEY = "latest";

    static String read(Context context) {
        return store(context).getString(KEY, null);
    }

    static void save(Context context, String report) {
        store(context).edit().putString(KEY, report).apply();
    }

    private static SharedPreferences store(Context context) {
        return context.getSharedPreferences("diagnostics", Context.MODE_PRIVATE);
    }
}
