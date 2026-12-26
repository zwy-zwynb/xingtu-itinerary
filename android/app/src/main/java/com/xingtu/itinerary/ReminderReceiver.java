package com.xingtu.itinerary;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Manifest-registered receiver for scheduled trip reminders.
 *
 * <p>Keep this as a top-level class: {@code AndroidManifest.xml} declares
 * {@code .ReminderReceiver}, and {@link ReminderScheduler} creates its
 * PendingIntent for this exact class.</p>
 */
public class ReminderReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        ReminderScheduler.handleReminder(context, intent);
    }
}