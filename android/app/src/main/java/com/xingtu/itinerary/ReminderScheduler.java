package com.xingtu.itinerary;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;

public final class ReminderScheduler {
    private static final String PREFS = "xingtu_native";
    private static final String KEY_REMINDERS = "reminders_json";
    private static final String CHANNEL_ID = "trip_reminders";
    private static final String ACTION_REMIND = "com.xingtu.itinerary.REMIND";
    private static final String ACTIVE_NOTIFICATION_ID = "__xingtu_active_reminder__";
    private static final String KEY_ACTIVE_FLAG = "active_reminder_flag";
    private static final String KEY_ACTIVE_TRIP_ID = "active_reminder_trip_id";
    private static final String KEY_ACTIVE_TITLE = "active_reminder_title";
    private static final String KEY_ACTIVE_BODY = "active_reminder_body";

    private ReminderScheduler() {
    }

    public static void sync(Context context, String json) {
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String previous = preferences.getString(KEY_REMINDERS, "[]");
        cancelStoredAlarms(context, previous);
        cancelStoredNotifications(context, previous);
        preferences.edit().putString(KEY_REMINDERS, json).apply();
        scheduleAll(context, json);
    }

    public static void reschedule(Context context) {
        String json = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_REMINDERS, "[]");
        cancelStoredAlarms(context, json);
        scheduleAll(context, json);
    }

    public static void setActive(Context context, boolean active, String tripId, String title, String body) {
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (active) {
            preferences.edit()
                    .putBoolean(KEY_ACTIVE_FLAG, true)
                    .putString(KEY_ACTIVE_TRIP_ID, tripId == null ? "" : tripId)
                    .putString(KEY_ACTIVE_TITLE, (title == null || title.isEmpty()) ? "行程提醒" : title)
                    .putString(KEY_ACTIVE_BODY, body == null ? "" : body)
                    .apply();
        } else {
            preferences.edit()
                    .remove(KEY_ACTIVE_FLAG)
                    .remove(KEY_ACTIVE_TRIP_ID)
                    .remove(KEY_ACTIVE_TITLE)
                    .remove(KEY_ACTIVE_BODY)
                    .apply();
            cancelNotification(context, ACTIVE_NOTIFICATION_ID.hashCode());
        }
    }

    public static void showActiveOnBackground(Context context) {
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!preferences.getBoolean(KEY_ACTIVE_FLAG, false)) return;
        String tripId = preferences.getString(KEY_ACTIVE_TRIP_ID, "");
        String title = preferences.getString(KEY_ACTIVE_TITLE, "行程提醒");
        String body = preferences.getString(KEY_ACTIVE_BODY, "");
        postReminder(context, ACTIVE_NOTIFICATION_ID, tripId, title, body, true);
    }

    public static void hideActiveOnForeground(Context context) {
        cancelNotification(context, ACTIVE_NOTIFICATION_ID.hashCode());
    }

    private static void cancelNotification(Context context, int id) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) manager.cancel(id);
    }

    private static void scheduleAll(Context context, String json) {
        createNotificationChannel(context);
        try {
            JSONArray items = new JSONArray(json);
            long now = System.currentTimeMillis();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                long triggerAt = item.optLong("triggerAt", 0);
                if (item.optBoolean("repeatDaily", false) || triggerAt > now) {
                    scheduleOne(context, item, triggerAt);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void scheduleOne(Context context, JSONObject item, long triggerAt) {
        String id = item.optString("id", "trip");
        String tripId = item.optString("tripId", id);
        String title = item.optString("title", "行程提醒");
        String body = item.optString("body", title);
        boolean repeatDaily = item.optBoolean("repeatDaily", false);
        int hour = item.optInt("hour", 0);
        int minute = item.optInt("minute", 0);
        int reminderMinutes = item.optInt("reminderMinutes", 0);
        String startDate = item.optString("startDate", "");
        if (repeatDaily) {
            triggerAt = nextDailyTrigger(hour, minute, reminderMinutes, startDate);
        }
        int requestCode = id.hashCode();

        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) return;

        Intent intent = new Intent(context, ReminderReceiver.class)
                .setAction(ACTION_REMIND)
                .putExtra("id", id)
                .putExtra("trip_id", tripId)
                .putExtra("title", title)
                .putExtra("body", body)
                .putExtra("repeatDaily", repeatDaily)
                .putExtra("hour", hour)
                .putExtra("minute", minute)
                .putExtra("reminderMinutes", reminderMinutes);
        PendingIntent pendingIntent = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        try {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent);
        } catch (SecurityException exception) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent);
        }
    }

    private static long nextDailyTrigger(int hour, int minute, int reminderMinutes, String startDate) {
        Calendar calendar = Calendar.getInstance();
        if (startDate != null && !startDate.isEmpty()) {
            try {
                SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
                format.setLenient(false);
                calendar.setTime(format.parse(startDate));
            } catch (ParseException ignored) {
            }
        }
        calendar.set(Calendar.HOUR_OF_DAY, hour);
        calendar.set(Calendar.MINUTE, minute);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        calendar.add(Calendar.MINUTE, -reminderMinutes);
        while (calendar.getTimeInMillis() <= System.currentTimeMillis()) {
            calendar.add(Calendar.DAY_OF_YEAR, 1);
        }
        return calendar.getTimeInMillis();
    }

    private static void scheduleNextDaily(Context context, String id, String tripId, String title, String body, int hour, int minute, int reminderMinutes) {
        try {
            JSONObject item = new JSONObject();
            item.put("id", id);
            item.put("tripId", tripId);
            item.put("title", title);
            item.put("body", body);
            item.put("repeatDaily", true);
            item.put("hour", hour);
            item.put("minute", minute);
            item.put("reminderMinutes", reminderMinutes);
            scheduleOne(context, item, 0);
        } catch (Exception ignored) {
        }
    }

    private static void cancelStoredAlarms(Context context, String json) {
        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) return;
        try {
            JSONArray items = new JSONArray(json);
            for (int i = 0; i < items.length(); i++) {
                String id = items.getJSONObject(i).optString("id", "");
                if (id.isEmpty()) continue;
                Intent intent = new Intent(context, ReminderReceiver.class).setAction(ACTION_REMIND);
                PendingIntent pendingIntent = PendingIntent.getBroadcast(
                        context,
                        id.hashCode(),
                        intent,
                        PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE
                );
                if (pendingIntent != null) {
                    alarmManager.cancel(pendingIntent);
                    pendingIntent.cancel();
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void cancelStoredNotifications(Context context, String json) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        try {
            JSONArray items = new JSONArray(json);
            for (int i = 0; i < items.length(); i++) {
                String id = items.getJSONObject(i).optString("id", "");
                if (!id.isEmpty()) manager.cancel(id.hashCode());
            }
        } catch (Exception ignored) {
        }
    }

    private static void createNotificationChannel(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL_ID);
        if (channel == null) {
            channel = new NotificationChannel(
                    CHANNEL_ID,
                    "行程提醒",
                    NotificationManager.IMPORTANCE_HIGH
            );
            channel.setDescription("在行程开始前全屏提醒你");
            channel.enableVibration(true);
            channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            channel.setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
            );
            manager.createNotificationChannel(channel);
        }
    }

    public static void handleReminder(Context context, Intent intent) {
        if (intent == null || !ACTION_REMIND.equals(intent.getAction())) return;
        String id = intent.getStringExtra("id");
        String tripId = intent.getStringExtra("trip_id");
        String title = intent.getStringExtra("title");
        String body = intent.getStringExtra("body");
        showNotification(context, id, tripId, title, body);
        if (intent.getBooleanExtra("repeatDaily", false)) {
            scheduleNextDaily(
                    context,
                    id,
                    tripId,
                    title,
                    body,
                    intent.getIntExtra("hour", 0),
                    intent.getIntExtra("minute", 0),
                    intent.getIntExtra("reminderMinutes", 0)
            );
        }
    }

    private static void showNotification(Context context, String id, String tripId, String title, String body) {
        postReminder(context, id, tripId, title, body, false);
    }

    private static void postReminder(Context context, String id, String tripId, String title, String body, boolean activeReminder) {
        createNotificationChannel(context);
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;

        String reminderTripId = (tripId == null || tripId.isEmpty()) ? id : tripId;
        Intent launchIntent = new Intent(context, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("trip_id", reminderTripId);
        PendingIntent contentIntent = PendingIntent.getActivity(
                context,
                id == null ? 0 : id.hashCode(),
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(context, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(context);
        }
        builder.setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(title == null ? "行程提醒" : title)
                .setContentText(body == null ? "请查看你的行程安排" : body)
                .setStyle(new Notification.BigTextStyle().bigText(body == null ? title : body))
                .setAutoCancel(!activeReminder)
                .setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setPriority(Notification.PRIORITY_HIGH)
                .setCategory(Notification.CATEGORY_ALARM)
                .setDefaults(Notification.DEFAULT_ALL)
                .setFullScreenIntent(contentIntent, true)
                .setContentIntent(contentIntent);

        try {
            builder.setLargeIcon(BitmapFactory.decodeStream(context.getAssets().open("www/icons/icon-192.png")));
        } catch (Exception ignored) {
        }

        manager.notify(id == null ? (int) Calendar.getInstance().getTimeInMillis() : id.hashCode(), builder.build());
    }
}
