package com.medbox.app;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;

import androidx.core.content.FileProvider;

import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * 对账卡片图片落地原生桥。
 *
 * WebView 不支持 <a download> 的 blob 下载（点保存只会静默失败，相册里没有图），
 * 因此保存统一走 MediaStore 写入系统相册；分享走 FileProvider + 系统分享面板。
 * Android 10 起走分区存储无需权限，Android 9 及以下补申请一次写入权限。
 */
@CapacitorPlugin(
    name = "MedboxImageSaver",
    permissions = {
        @Permission(alias = "storage", strings = { Manifest.permission.WRITE_EXTERNAL_STORAGE })
    }
)
public final class MedboxImageSaverPlugin extends Plugin {

    private static final String ALBUM_NAME = "小药盒";

    @PluginMethod
    public void saveImage(PluginCall call) {
        if (!hasPayload(call)) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
            && getPermissionState("storage") != PermissionState.GRANTED) {
            requestPermissionForAlias("storage", call, "storagePermissionCallback");
            return;
        }
        saveNow(call);
    }

    @PermissionCallback
    private void storagePermissionCallback(PluginCall call) {
        if (getPermissionState("storage") == PermissionState.GRANTED) {
            saveNow(call);
            return;
        }
        call.reject("需要存储权限才能保存图片");
    }

    private void saveNow(PluginCall call) {
        byte[] bytes;
        try {
            bytes = decode(call);
        } catch (Throwable error) {
            call.reject("图片数据无效，请重新生成");
            return;
        }
        String fileName = resolveFileName(call);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Uri uri = insertToMediaStore(bytes, fileName);
                JSObject result = new JSObject();
                result.put("saved", true);
                result.put("uri", uri.toString());
                call.resolve(result);
                return;
            }
            File saved = writeToPublicPictures(bytes, fileName);
            MediaScannerConnection.scanFile(
                getContext(),
                new String[] { saved.getAbsolutePath() },
                new String[] { "image/png" },
                null
            );
            JSObject result = new JSObject();
            result.put("saved", true);
            result.put("uri", Uri.fromFile(saved).toString());
            call.resolve(result);
        } catch (Throwable error) {
            call.reject("保存图片失败：" + safeMessage(error));
        }
    }

    @PluginMethod
    public void shareImage(PluginCall call) {
        if (!hasPayload(call)) return;
        byte[] bytes;
        try {
            bytes = decode(call);
        } catch (Throwable error) {
            call.reject("图片数据无效，请重新生成");
            return;
        }
        String fileName = resolveFileName(call);
        try {
            File dir = new File(getContext().getCacheDir(), "restock-share");
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IllegalStateException("无法创建临时目录");
            }
            File file = new File(dir, fileName);
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(bytes);
            }
            Uri uri = FileProvider.getUriForFile(
                getContext(),
                getContext().getPackageName() + ".fileprovider",
                file
            );
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("image/png");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, call.getString("title", "小药盒·购药对账单"));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(send, "分享购药对账单");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(chooser);
            JSObject result = new JSObject();
            result.put("shared", true);
            call.resolve(result);
        } catch (Throwable error) {
            call.reject("打开分享失败：" + safeMessage(error));
        }
    }

    private boolean hasPayload(PluginCall call) {
        String base64 = call.getString("base64", "");
        if (base64 == null || base64.isEmpty()) {
            call.reject("缺少图片数据");
            return false;
        }
        return true;
    }

    private byte[] decode(PluginCall call) {
        String base64 = call.getString("base64", "");
        int comma = base64.indexOf(',');
        if (base64.startsWith("data:") && comma >= 0) {
            base64 = base64.substring(comma + 1);
        }
        return Base64.decode(base64, Base64.DEFAULT);
    }

    private String resolveFileName(PluginCall call) {
        String raw = call.getString("fileName", "小药盒-购药对账单.png");
        String name = raw == null ? "" : raw.trim().replaceAll("[\\\\/:*?\"<>|\\r\\n]", "-");
        if (name.isEmpty()) name = "小药盒-购药对账单.png";
        if (!name.toLowerCase().endsWith(".png")) name = name + ".png";
        return name;
    }

    private Uri insertToMediaStore(byte[] bytes, String fileName) throws Exception {
        ContentResolver resolver = getContext().getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + ALBUM_NAME);
        values.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IllegalStateException("系统相册未返回写入位置");
        try (OutputStream out = resolver.openOutputStream(uri)) {
            if (out == null) throw new IllegalStateException("无法打开相册写入流");
            out.write(bytes);
            out.flush();
        } catch (Throwable error) {
            try {
                resolver.delete(uri, null, null);
            } catch (Throwable ignored) {
                /* 清理失败不影响错误上报 */
            }
            throw error;
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.Images.Media.IS_PENDING, 0);
        resolver.update(uri, done, null, null);
        return uri;
    }

    @SuppressWarnings("deprecation")
    private File writeToPublicPictures(byte[] bytes, String fileName) throws Exception {
        if (getContext().checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("缺少存储权限");
        }
        File album = new File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            ALBUM_NAME
        );
        if (!album.exists() && !album.mkdirs()) {
            throw new IllegalStateException("无法创建相册目录");
        }
        File file = new File(album, fileName);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
            out.flush();
        }
        return file;
    }

    private String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isEmpty() ? error.getClass().getSimpleName() : message;
    }
}
