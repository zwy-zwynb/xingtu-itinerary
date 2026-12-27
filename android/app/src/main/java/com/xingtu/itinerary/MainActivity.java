package com.xingtu.itinerary;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.List;

public class MainActivity extends Activity {
    private static final int REQUEST_NOTIFICATION_PERMISSION = 1001;
    private static final int REQUEST_FILE_CHOOSER = 1002;
    private static final String POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS";

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private volatile String pendingReminderId = null;
    private volatile boolean reminderActive = false;
    private static volatile MainActivity foregroundInstance = null;

    static boolean isForeground() {
        return foregroundInstance != null;
    }

    static void dispatchUpdateJs(final String script) {
        final MainActivity activity = foregroundInstance;
        if (activity == null) return;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (activity.webView != null) {
                    activity.webView.evaluateJavascript(script, null);
                }
            }
        });
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        webView.setBackgroundColor(0xFFF3F5F9);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);

        webView.addJavascriptInterface(new NativeBridge(), "XingtuNative");
        // WebView does not render JavaScript confirm()/alert() dialogs without a WebChromeClient.
        // Delete, clear-completed and the update prompt all depend on confirm() working.
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsAlert(WebView view, String url, String message, final JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("星途")
                        .setMessage(message)
                        .setPositiveButton("知道了", (dialog, which) -> result.confirm())
                        .setOnCancelListener(dialog -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, final JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("星途")
                        .setMessage(message)
                        .setPositiveButton("确定", (dialog, which) -> result.confirm())
                        .setNegativeButton("取消", (dialog, which) -> result.cancel())
                        .setOnCancelListener(dialog -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams fileChooserParams) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/plain", "application/octet-stream"});
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    startActivityForResult(Intent.createChooser(intent, "选择星途备份文件"), REQUEST_FILE_CHOOSER);
                } catch (Exception exception) {
                    filePathCallback = null;
                    Toast.makeText(MainActivity.this, "没有可用的文件选择器", Toast.LENGTH_SHORT).show();
                    return false;
                }
                return true;
            }
        });
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return false;
            }
        });
        webView.loadUrl("file:///android_asset/www/index.html");
        setContentView(webView);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String tripId = intent.getStringExtra("trip_id");
        if (tripId != null && !tripId.isEmpty()) {
            pendingReminderId = tripId;
            wakeForReminder();
            if (webView != null) {
                webView.evaluateJavascript("window.xingtuOnReminderIntent && window.xingtuOnReminderIntent();", null);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void wakeForReminder() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        getWindow().addFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
        );
    }

    @SuppressWarnings("deprecation")
    private void clearWakeFlags() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(false);
            setTurnScreenOn(false);
        }
        getWindow().clearFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
        );
    }

    @Override
    protected void onResume() {
        super.onResume();
        foregroundInstance = this;
        ReminderScheduler.hideActiveOnForeground(getApplicationContext());
        if (webView != null) {
            webView.evaluateJavascript("window.xingtuOnResume && window.xingtuOnResume();", null);
        }
        UpdateManager.resumePendingInstall(this);
    }

    @Override
    protected void onPause() {
        if (foregroundInstance == this) foregroundInstance = null;
        if (reminderActive) {
            // 用户按 Home 或切到其他应用时保留不可滑除的提醒通知；锁屏/熄屏会全屏弹出，亮屏会再次横幅提示。
            ReminderScheduler.showActiveOnBackground(getApplicationContext());
        }
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (reminderActive) {
            Toast.makeText(this, "请先完成行程或选择稍后提醒", Toast.LENGTH_SHORT).show();
            return;
        }
        if (webView == null) {
            performDefaultBack();
            return;
        }
        webView.evaluateJavascript(
                "(function(){try{return window.xingtuHandleBack ? window.xingtuHandleBack() : false;}catch(e){return false;}})()",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        boolean handled = "true".equals(value) || "\"true\"".equals(value);
                        if (!handled) performDefaultBack();
                    }
                }
        );
    }

    private void performDefaultBack() {
        if (isFinishing()) return;
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATION_PERMISSION) {
            boolean granted = grantResults != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!granted && Build.VERSION.SDK_INT >= 33) {
                Toast.makeText(this, "请在这里打开「星途」通知，到点才能全屏提醒", Toast.LENGTH_LONG).show();
                if (webView != null) {
                    webView.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                openNotificationSettingsPage();
                            } catch (Exception ignored) {
                            }
                        }
                    }, 350);
                }
            }
            notifyPermissionStateChanged();
        }
    }

    private void openNotificationSettingsPage() {
        Intent intent;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
        } else {
            intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.parse("package:" + getPackageName()));
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    private void notifyPermissionStateChanged() {
        if (webView != null) {
            webView.evaluateJavascript(
                    "window.xingtuOnPermissionResult && window.xingtuOnPermissionResult();"
                            + " window.xingtuOnResume && window.xingtuOnResume();",
                    null
            );
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQUEST_FILE_CHOOSER) {
            ValueCallback<Uri[]> callback = filePathCallback;
            filePathCallback = null;
            if (callback == null) {
                super.onActivityResult(requestCode, resultCode, data);
                return;
            }
            Uri[] results = null;
            if (resultCode == Activity.RESULT_OK && data != null) {
                ClipData clipData = data.getClipData();
                if (clipData != null && clipData.getItemCount() > 0) {
                    results = new Uri[clipData.getItemCount()];
                    for (int i = 0; i < clipData.getItemCount(); i++) {
                        results[i] = clipData.getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            callback.onReceiveValue(results);
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    protected void onDestroy() {
        if (filePathCallback != null) {
            filePathCallback.onReceiveValue(null);
            filePathCallback = null;
        }
        if (foregroundInstance == this) foregroundInstance = null;
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    private final class NativeBridge {
        @JavascriptInterface
        public void syncReminders(String json) {
            ReminderScheduler.sync(getApplicationContext(), json);
        }

        @JavascriptInterface
        public String getPendingReminder() {
            String id = pendingReminderId;
            pendingReminderId = null;
            return id == null ? "" : id;
        }

        @JavascriptInterface
        public void setReminderActive(final boolean active) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    reminderActive = active;
                    if (active) {
                        wakeForReminder();
                    } else {
                        clearWakeFlags();
                    }
                }
            });
        }

        @JavascriptInterface
        public void setActiveReminder(final boolean active, final String tripId, final String title, final String body) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    reminderActive = active;
                    ReminderScheduler.setActive(getApplicationContext(), active, tripId, title, body);
                    if (active) {
                        wakeForReminder();
                    } else {
                        clearWakeFlags();
                    }
                }
            });
        }

        @JavascriptInterface
        public boolean areNotificationsEnabled() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true;
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            return manager == null || manager.areNotificationsEnabled();
        }

        @JavascriptInterface
        public void requestNotificationPermission() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT >= 33) {
                        if (checkSelfPermission(POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                            notifyPermissionStateChanged();
                            return;
                        }
                        SharedPreferences prefs = getSharedPreferences("xingtu_native", MODE_PRIVATE);
                        boolean asked = prefs.getBoolean("notif_permission_asked", false);
                        if (!asked || shouldShowRequestPermissionRationale(POST_NOTIFICATIONS)) {
                            prefs.edit().putBoolean("notif_permission_asked", true).apply();
                            requestPermissions(new String[]{POST_NOTIFICATIONS}, REQUEST_NOTIFICATION_PERMISSION);
                        } else {
                            openNotificationSettings();
                        }
                    } else if (!areNotificationsEnabled()) {
                        openNotificationSettings();
                    }
                }
            });
        }

        @JavascriptInterface
        public boolean canScheduleExactAlarms() {
            if (Build.VERSION.SDK_INT < 31) return true;
            try {
                AlarmManager manager = (AlarmManager) getSystemService(ALARM_SERVICE);
                if (manager == null) return true;
                Object value = AlarmManager.class.getMethod("canScheduleExactAlarms").invoke(manager);
                return Boolean.TRUE.equals(value);
            } catch (Exception exception) {
                return true;
            }
        }

        @JavascriptInterface
        public void openNotificationSettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        openNotificationSettingsPage();
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        @JavascriptInterface
        public void openExactAlarmSettings() {
            if (Build.VERSION.SDK_INT >= 31) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Intent intent = new Intent("android.settings.REQUEST_SCHEDULE_EXACT_ALARM")
                                .setData(Uri.parse("package:" + getPackageName()))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(intent);
                    }
                });
            }
        }

        @JavascriptInterface
        public boolean canUseFullScreenIntent() {
            if (Build.VERSION.SDK_INT < 34) return true;
            try {
                NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (manager == null) return true;
                Object value = NotificationManager.class.getMethod("canUseFullScreenIntent").invoke(manager);
                return Boolean.TRUE.equals(value);
            } catch (Exception exception) {
                return true;
            }
        }

        @JavascriptInterface
        public void openFullScreenIntentSettings() {
            if (Build.VERSION.SDK_INT >= 34) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Intent intent = new Intent("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT")
                                    .setData(Uri.parse("package:" + getPackageName()))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(intent);
                        } catch (Exception ignored) {
                        }
                    }
                });
            }
        }

        @JavascriptInterface
        public String getAppVersion() {
            try {
                PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
                return info.versionName == null || info.versionName.isEmpty() ? BuildConfig.VERSION_NAME : info.versionName;
            } catch (Exception exception) {
                return BuildConfig.VERSION_NAME;
            }
        }

        @JavascriptInterface
        public int getAndroidSdk() {
            return Build.VERSION.SDK_INT;
        }

        @JavascriptInterface
        public String saveBackup(String json, String filename) {
            return BackupExporter.saveBackup(getApplicationContext(), json, filename);
        }

        @JavascriptInterface
        public void shareBackup(final String json, final String filename) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        String backup = json == null ? "{}" : json;
                        Intent send = new Intent(Intent.ACTION_SEND);
                        send.setType("text/plain");
                        send.putExtra(Intent.EXTRA_SUBJECT, filename == null ? "星途行程备份" : filename);
                        send.putExtra(Intent.EXTRA_TEXT, backup);
                        List<ResolveInfo> targets = getPackageManager().queryIntentActivities(send, 0);
                        if (targets == null || targets.isEmpty()) {
                            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                            if (clipboard != null) {
                                clipboard.setPrimaryClip(ClipData.newPlainText("星途行程备份", backup));
                            }
                            Toast.makeText(MainActivity.this, "没有可分享的应用，备份内容已复制到剪贴板", Toast.LENGTH_LONG).show();
                            return;
                        }
                        startActivity(Intent.createChooser(send, "导出行程备份"));
                    } catch (Exception exception) {
                        Toast.makeText(MainActivity.this, "无法打开导出面板", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }

        @JavascriptInterface
        public String checkForUpdates(String repository) {
            return UpdateManager.checkForUpdates(getApplicationContext(), repository, getAppVersion());
        }

        @JavascriptInterface
        public void checkForUpdatesAsync(final String repository) {
            final String version = getAppVersion();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final String result = UpdateManager.checkForUpdates(getApplicationContext(), repository, version);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (webView != null) {
                                webView.evaluateJavascript(
                                        "window.xingtuOnUpdateResult && window.xingtuOnUpdateResult(" + JSONObject.quote(result) + ");",
                                        null
                                );
                            }
                        }
                    });
                }
            }).start();
        }

        @JavascriptInterface
        public String downloadUpdate(String url, String version, String sha256) {
            return UpdateManager.downloadUpdate(getApplicationContext(), url, version, sha256);
        }

        @JavascriptInterface
        public void showToast(final String message) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                }
            });
        }
    }
}