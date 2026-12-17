package vn.ballsortbot;

import android.content.Context;
import android.content.SharedPreferences;

final class BotSettings {
    static final String SHOW_OVERLAY = "show_overlay";
    static final String OVERLAY_X = "overlay_x";
    static final String OVERLAY_Y = "overlay_y";

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("bot_settings", Context.MODE_PRIVATE);
    }
}
