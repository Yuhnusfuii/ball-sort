package vn.ballsortbot;

import android.content.Context;
import android.content.SharedPreferences;

final class BotSettings {
    static final String SHOW_OVERLAY = "show_overlay";

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("bot_settings", Context.MODE_PRIVATE);
    }
}
