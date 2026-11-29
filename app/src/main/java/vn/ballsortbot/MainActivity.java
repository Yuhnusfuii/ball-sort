package vn.ballsortbot;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int INSTALL_PERMISSION = 1;
    private static final long UPDATE_CHECK_INTERVAL_MS = 30 * 60_000L;
    private final ExecutorService updater = Executors.newSingleThreadExecutor();
    private Button updates;
    private UpdateClient.Release pendingInstall;
    private long lastUpdateCheck;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(28 * getResources().getDisplayMetrics().density);
        content.setPadding(pad, pad, pad, pad);
        TextView title = new TextView(this);
        title.setText("Ball Sort Bot");
        title.setTextSize(32);
        title.setTextColor(Color.rgb(17, 38, 55));
        content.addView(title);

        TextView help = new TextView(this);
        help.setText("Bật Ball Sort Bot trong Trợ năng. Mở một màn Classic hoặc Adventure và bấm Chạy trên nút nổi. Bot tự dừng sau màn đó. Sang màn mới, bấm Chạy lần nữa.\n\nBot nhận dạng sức chứa từng ống và đọc lại màu khi bi dấu hỏi được lật. Ảnh màn hình chỉ được xử lý trong bộ nhớ.");
        help.setTextSize(17);
        help.setTextColor(Color.rgb(49, 67, 83));
        help.setPadding(0, pad / 2, 0, pad);
        content.addView(help);

        Button settings = new Button(this);
        settings.setText("Mở cài đặt Trợ năng");
        settings.setOnClickListener(view -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        content.addView(settings);

        SharedPreferences preferences = BotSettings.preferences(this);
        Switch overlay = new Switch(this);
        overlay.setText("Hiện nút Chạy nổi");
        overlay.setTextSize(16);
        overlay.setMinHeight(Math.round(48 * getResources().getDisplayMetrics().density));
        overlay.setChecked(preferences.getBoolean(BotSettings.SHOW_OVERLAY, true));
        overlay.setOnCheckedChangeListener((view, checked) ->
                preferences.edit().putBoolean(BotSettings.SHOW_OVERLAY, checked).apply());
        content.addView(overlay);

        Button reports = new Button(this);
        reports.setText("Báo lỗi gần nhất");
        reports.setOnClickListener(view -> showLatestReport());
        content.addView(reports);

        updates = new Button(this);
        updates.setText("Kiểm tra cập nhật");
        updates.setOnClickListener(view -> checkForUpdate(true));
        content.addView(updates);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.rgb(241, 246, 250));
        content.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(content);
        setContentView(scroll);
    }

    @Override protected void onStart() {
        super.onStart();
        if (updates.isEnabled() && (lastUpdateCheck == 0
                || SystemClock.elapsedRealtime() - lastUpdateCheck >= UPDATE_CHECK_INTERVAL_MS)) {
            checkForUpdate(false);
        }
    }

    private void showLatestReport() {
        String report = LastReport.read(this);
        new AlertDialog.Builder(this)
                .setTitle("Báo lỗi gần nhất")
                .setMessage(report == null ? "Chưa có lỗi nào được lưu." : report)
                .setPositiveButton("Đóng", null)
                .show();
    }

    private void checkForUpdate(boolean manual) {
        lastUpdateCheck = SystemClock.elapsedRealtime();
        setUpdateStatus("Đang kiểm tra…", false);
        updater.execute(() -> {
            try {
                UpdateClient.Release release = UpdateClient.check(getApplicationContext());
                finishUpdateTask(() -> {
                    if (release != null) offerUpdate(release);
                    else if (manual) notifyUpdate("Bạn đang dùng bản mới nhất.");
                });
            } catch (Exception error) {
                finishUpdateTask(() -> {
                    if (manual) notifyUpdate("Không kiểm tra được bản cập nhật trên GitHub. Thử lại sau.");
                });
            }
        });
    }

    private void offerUpdate(UpdateClient.Release release) {
        new AlertDialog.Builder(this)
                .setTitle("Đã có bản " + release.version())
                .setMessage("Tải APK từ GitHub và cài đè để giữ báo lỗi đã lưu. Android sẽ hỏi bạn xác nhận cài đặt.")
                .setNegativeButton("Để sau", null)
                .setPositiveButton("Cập nhật", (dialog, which) -> requestInstall(release))
                .show();
    }

    private void requestInstall(UpdateClient.Release release) {
        if (getPackageManager().canRequestPackageInstalls()) {
            downloadUpdate(release);
            return;
        }
        pendingInstall = release;
        try {
            startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())), INSTALL_PERMISSION);
        } catch (RuntimeException error) {
            pendingInstall = null;
            notifyUpdate("Mở Cài đặt và cho phép Ball Sort Bot cài ứng dụng từ nguồn này.");
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != INSTALL_PERMISSION || pendingInstall == null) return;
        UpdateClient.Release release = pendingInstall;
        pendingInstall = null;
        if (getPackageManager().canRequestPackageInstalls()) downloadUpdate(release);
        else notifyUpdate("Hãy cho phép Ball Sort Bot cài ứng dụng để cập nhật.");
    }

    private void downloadUpdate(UpdateClient.Release release) {
        setUpdateStatus("Đang tải bản " + release.version() + "…", false);
        updater.execute(() -> {
            try {
                UpdateClient.download(getApplicationContext(), release);
                finishUpdateTask(this::openInstaller);
            } catch (Exception error) {
                finishUpdateTask(() -> notifyUpdate("Không tải hoặc xác minh được APK cập nhật. Thử lại sau."));
            }
        });
    }

    private void openInstaller() {
        Intent install = new Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(UpdateFileProvider.APK_URI, UpdateFileProvider.MIME_TYPE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        install.setClipData(ClipData.newRawUri(UpdateClient.APK_NAME, UpdateFileProvider.APK_URI));
        try {
            startActivity(install);
        } catch (RuntimeException error) {
            notifyUpdate("Android không mở được trình cài đặt.");
        }
    }

    private void finishUpdateTask(Runnable result) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            setUpdateStatus("Kiểm tra cập nhật", true);
            result.run();
        });
    }

    private void setUpdateStatus(String text, boolean enabled) {
        updates.setText(text);
        updates.setEnabled(enabled);
    }

    private void notifyUpdate(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    @Override protected void onDestroy() {
        updater.shutdownNow();
        super.onDestroy();
    }
}
