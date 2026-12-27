package com.xingtu.itinerary;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Saves exported itinerary backups as real .json files that the import picker can read back. */
public final class BackupExporter {
    private static final String BACKUP_FOLDER = "星途备份";

    private BackupExporter() {
    }

    public static String saveBackup(Context context, String json, String filename) {
        JSONObject result = new JSONObject();
        try {
            String content = json == null ? "{}" : json;
            String safeName = sanitizeFilename(filename);
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return saveToDownloads(context, safeName, bytes, result);
            }
            return saveToAppFolder(context, safeName, bytes, result);
        } catch (Exception exception) {
            return error(result, "导出失败，请稍后再试");
        }
    }

    private static String saveToDownloads(Context context, String safeName, byte[] bytes, JSONObject result) {
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, safeName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + BACKUP_FOLDER);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);

        Uri uri;
        try {
            uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        } catch (Exception exception) {
            return error(result, "无法在下载目录创建备份文件");
        }
        if (uri == null) return error(result, "无法在下载目录创建备份文件");

        OutputStream output = null;
        try {
            output = resolver.openOutputStream(uri);
            if (output == null) throw new IOException("openOutputStream returned null");
            output.write(bytes);
            output.flush();
        } catch (Exception exception) {
            closeQuietly(output);
            try {
                resolver.delete(uri, null, null);
            } catch (Exception ignored) {
            }
            return error(result, "写入备份文件失败，请检查存储空间");
        } finally {
            closeQuietly(output);
        }

        try {
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
        } catch (Exception ignored) {
        }

        String displayName = queryDisplayName(resolver, uri, safeName);
        try {
            result.put("status", "ok");
            result.put("location", "下载/" + BACKUP_FOLDER + "/" + displayName);
            result.put("uri", uri.toString());
            return result.toString();
        } catch (Exception exception) {
            return "{\"status\":\"ok\",\"location\":\"下载/" + BACKUP_FOLDER + "/" + displayName + "\"}";
        }
    }

    private static String saveToAppFolder(Context context, String safeName, byte[] bytes, JSONObject result) {
        File directory = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (directory == null) directory = new File(context.getFilesDir(), "backups");
        if (!directory.exists() && !directory.mkdirs()) return error(result, "无法创建备份目录");
        File file = new File(directory, safeName);
        FileOutputStream output = null;
        try {
            output = new FileOutputStream(file);
            output.write(bytes);
            output.flush();
        } catch (Exception exception) {
            return error(result, "写入备份文件失败，请检查存储空间");
        } finally {
            closeQuietly(output);
        }
        try {
            result.put("status", "ok");
            result.put("location", "应用专属目录/" + safeName);
            result.put("uri", Uri.fromFile(file).toString());
            return result.toString();
        } catch (Exception exception) {
            return "{\"status\":\"ok\",\"location\":\"应用专属目录/" + safeName + "\"}";
        }
    }

    private static String queryDisplayName(ContentResolver resolver, Uri uri, String fallback) {
        Cursor cursor = null;
        try {
            cursor = resolver.query(uri, new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Exception ignored) {
                }
            }
        }
        return fallback;
    }

    private static String sanitizeFilename(String filename) {
        String name = filename == null ? "" : filename.trim();
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (name.isEmpty()) name = "星途行程备份.json";
        if (!name.toLowerCase(Locale.ROOT).endsWith(".json")) name = name + ".json";
        if (name.length() > 100) name = name.substring(0, 95) + ".json";
        return name;
    }

    private static String error(JSONObject result, String message) {
        try {
            result.put("status", "error");
            result.put("message", message);
            return result.toString();
        } catch (Exception exception) {
            return "{\"status\":\"error\",\"message\":\"导出失败，请稍后再试\"}";
        }
    }

    private static void closeQuietly(OutputStream output) {
        if (output == null) return;
        try {
            output.close();
        } catch (Exception ignored) {
        }
    }
}