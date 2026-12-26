package com.xingtu.itinerary;

import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class UpdateDownloadReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) return;
        long downloadId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
        long expectedId = context.getSharedPreferences("xingtu_update", Context.MODE_PRIVATE)
                .getLong("download_id", -1);
        if (downloadId >= 0 && downloadId == expectedId) {
            UpdateManager.installDownloaded(context, downloadId);
        }
    }
}
