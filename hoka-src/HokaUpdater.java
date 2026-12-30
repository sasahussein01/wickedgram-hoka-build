package org.telegram.messenger.hoka;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;

import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Forced in-app updates, checked on every app open.
 *
 * Server: the public GitHub repo sasahussein01/wickedgram-hoka-build is the
 * update server (same pattern as Naqaa). CI publishes each release's APKs as
 * GitHub Release assets and writes updates/latest.json LAST; that file is
 * what this class fetches:
 *   https://api.github.com/repos/sasahussein01/wickedgram-hoka-build/contents/updates/latest.json
 *
 * Flow when a newer hokaVersion exists for this device's ABI:
 *   1. FIRST ask for the "install unknown apps" permission
 *      (REQUEST_INSTALL_PACKAGES / canRequestPackageInstalls), sending the
 *      user to the system settings screen if it is not granted yet.
 *   2. Then show a forced dialog that cannot be dismissed (no cancel, no
 *      outside touch, back button does not close it) with what's new and
 *      the download size, and a single "تحديث" button.
 *   3. Download inside the app with progress, verify SHA-256, then open the
 *      Android package installer. Android still asks the user to confirm
 *      the install itself; silent install is not possible for a normal app.
 */
public final class HokaUpdater {
    private HokaUpdater() {}

    private static JSONObject pendingUpdate;   // manifest entry waiting for permission
    private static AlertDialog showingDialog;
    private static boolean checking;
    private static boolean checkedThisProcess;

    /** Call on every app open (LaunchActivity / HokaChatsActivity onCreate). */
    public static void check(Activity activity) {
        // Once per process (= every app open); onResume only continues a
        // pending forced update, so the GitHub API is not spammed.
        if (checking || pendingUpdate != null || checkedThisProcess) return;
        checking = true;
        checkedThisProcess = true;
        HokaApi.IO.execute(() -> {
            JSONObject update = fetchUpdate();
            activity.runOnUiThread(() -> {
                checking = false;
                if (update != null && !activity.isFinishing()) {
                    pendingUpdate = update;
                    showNextStep(activity);
                }
            });
        });
    }

    /** Call from onResume: after returning from permission settings, continue. */
    public static void onResume(Activity activity) {
        if (pendingUpdate != null && showingDialog == null && !activity.isFinishing()) {
            showNextStep(activity);
        }
    }

    private static JSONObject fetchUpdate() {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(HokaConfig.UPDATE_MANIFEST_URL + "?t=" + System.currentTimeMillis());
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("Accept", "application/vnd.github.raw+json");
            if (conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
            }
            JSONObject manifest = new JSONObject(sb.toString());
            int remoteVersion = manifest.optInt("hokaVersion", 0);
            if (remoteVersion <= HokaConfig.VERSION) {
                Log.d(HokaApi.TAG, "Update check: up to date (installed v" + HokaConfig.VERSION
                        + ", server v" + remoteVersion + ")");
                return null;
            }
            JSONObject apks = manifest.optJSONObject("apks");
            if (apks == null) return null;
            JSONObject entry = null;
            for (String abi : Build.SUPPORTED_ABIS) {
                entry = apks.optJSONObject(abi);
                if (entry != null) break;
            }
            if (entry == null || entry.optString("url").isEmpty()) {
                Log.d(HokaApi.TAG, "Update v" + remoteVersion + " exists but not for this ABI");
                return null;
            }
            JSONObject update = new JSONObject();
            update.put("hokaVersion", remoteVersion);
            update.put("versionName", manifest.optString("versionName", ""));
            update.put("notesAr", manifest.optString("notesAr", ""));
            update.put("url", entry.optString("url"));
            update.put("sha256", entry.optString("sha256", ""));
            update.put("size", entry.optLong("size", 0));
            Log.d(HokaApi.TAG, "Forced update available: v" + remoteVersion);
            return update;
        } catch (Exception e) {
            // Offline or server unreachable: stay silent, app works as-is.
            Log.w(HokaApi.TAG, "Update check failed: " + e.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean canInstall(Activity activity) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                || activity.getPackageManager().canRequestPackageInstalls();
    }

    private static void showNextStep(Activity activity) {
        if (pendingUpdate == null || showingDialog != null) return;
        if (!canInstall(activity)) {
            showPermissionDialog(activity);
        } else {
            showForcedUpdateDialog(activity);
        }
    }

    /** Step 1 (before the update dialog/download): install permission first. */
    private static void showPermissionDialog(Activity activity) {
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("إذن التثبيت مطلوب أولًا")
                .setMessage("يوجد تحديث إجباري للبرنامج.\n\nقبل ظهور التحديث وتنزيله، لازم تسمح للبرنامج بتثبيت التحديثات من مصادر غير معروفة. اضغط «فتح الإعدادات» وفعّل السماح، وبعدين ارجع هنا وسيظهر التحديث مباشرة.")
                .setCancelable(false)
                .setPositiveButton("فتح الإعدادات", (d, w) -> {
                    showingDialog = null;
                    try {
                        Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + activity.getPackageName()));
                        activity.startActivity(intent);
                    } catch (Exception e) {
                        Log.w(HokaApi.TAG, "Cannot open unknown-sources settings: " + e.getMessage());
                        showNextStep(activity);
                    }
                })
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnKeyListener((d, keyCode, event) -> keyCode == KeyEvent.KEYCODE_BACK);
        showingDialog = dialog;
        dialog.show();
    }

    /** Step 2: the forced update dialog. It does not go away until updated. */
    private static void showForcedUpdateDialog(Activity activity) {
        JSONObject update = pendingUpdate;
        long size = update.optLong("size", 0);
        String sizeText = size > 0
                ? String.format(Locale.US, "%.1f MB", size / 1024.0 / 1024.0)
                : "غير معروف";
        String notes = update.optString("notesAr", "");
        String message = "إصدار جديد إجباري: " + update.optString("versionName", "")
                + " (v" + update.optInt("hokaVersion") + ")\n"
                + "حجم التنزيل: " + sizeText
                + (notes.isEmpty() ? "" : "\n\nالجديد:\n" + notes)
                + "\n\nهذا التحديث إجباري ولن يختفي حتى يتم التحديث.";
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("تحديث إجباري")
                .setMessage(message)
                .setCancelable(false)
                .setPositiveButton("تحديث", (d, w) -> {
                    showingDialog = null;
                    downloadAndInstall(activity, update);
                })
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnKeyListener((d, keyCode, event) -> keyCode == KeyEvent.KEYCODE_BACK);
        showingDialog = dialog;
        dialog.show();
    }

    /** Step 3: download inside the app with progress, verify SHA-256, install. */
    private static void downloadAndInstall(Activity activity, JSONObject update) {
        AlertDialog progress = new AlertDialog.Builder(activity)
                .setTitle("جارٍ تنزيل التحديث…")
                .setMessage("0%")
                .setCancelable(false)
                .create();
        progress.setCanceledOnTouchOutside(false);
        progress.setOnKeyListener((d, keyCode, event) -> keyCode == KeyEvent.KEYCODE_BACK);
        showingDialog = progress;
        progress.show();

        HokaApi.IO.execute(() -> {
            try {
                File out = new File(activity.getCacheDir(), "hoka-update.apk");
                download(update.optString("url"), out, percent ->
                        activity.runOnUiThread(() -> progress.setMessage(percent + "%")));
                String expected = update.optString("sha256", "");
                if (!expected.isEmpty() && !expected.equalsIgnoreCase(sha256(out))) {
                    out.delete();
                    throw new Exception("بصمة SHA-256 غير مطابقة، تم رفض التحديث");
                }
                Log.d(HokaApi.TAG, "Update downloaded and verified, opening installer");
                activity.runOnUiThread(() -> {
                    progress.dismiss();
                    showingDialog = null;
                    pendingUpdate = null;
                    Uri uri = FileProvider.getUriForFile(activity,
                            activity.getPackageName() + ".provider", out);
                    Intent intent = new Intent(Intent.ACTION_VIEW);
                    intent.setDataAndType(uri, "application/vnd.android.package-archive");
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_ACTIVITY_NEW_TASK);
                    activity.startActivity(intent);
                });
            } catch (Exception e) {
                Log.w(HokaApi.TAG, "Update download failed: " + e.getMessage());
                activity.runOnUiThread(() -> {
                    progress.dismiss();
                    showingDialog = null;
                    // Still forced: show the update dialog again with the error.
                    AlertDialog retry = new AlertDialog.Builder(activity)
                            .setTitle("فشل تنزيل التحديث")
                            .setMessage(e.getMessage() + "\n\nالتحديث إجباري، حاول مرة أخرى.")
                            .setCancelable(false)
                            .setPositiveButton("حاول مرة أخرى", (d, w) -> {
                                showingDialog = null;
                                showNextStep(activity);
                            })
                            .create();
                    retry.setCanceledOnTouchOutside(false);
                    retry.setOnKeyListener((d, keyCode, event) -> keyCode == KeyEvent.KEYCODE_BACK);
                    showingDialog = retry;
                    retry.show();
                });
            }
        });
    }

    private interface ProgressCallback { void onProgress(int percent); }

    private static void download(String urlString, File out, ProgressCallback callback) throws Exception {
        String url = urlString;
        for (int redirect = 0; redirect < 6; redirect++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            int code = conn.getResponseCode();
            if (code >= 300 && code < 400) {
                url = conn.getHeaderField("Location");
                conn.disconnect();
                if (url == null) throw new Exception("تحويل تنزيل غير صالح");
                continue;
            }
            if (code != 200) {
                conn.disconnect();
                throw new Exception("خادم التحديث رد بـ " + code);
            }
            long total = conn.getContentLengthLong();
            long done = 0;
            int lastPercent = -1;
            try (InputStream in = conn.getInputStream();
                 FileOutputStream fos = new FileOutputStream(out)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                    done += n;
                    if (total > 0) {
                        int percent = (int) (done * 100 / total);
                        if (percent != lastPercent) {
                            lastPercent = percent;
                            callback.onProgress(percent);
                        }
                    }
                }
            } finally {
                conn.disconnect();
            }
            return;
        }
        throw new Exception("تحويلات تنزيل كثيرة جدًا");
    }

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new java.io.FileInputStream(file)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) digest.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : digest.digest()) sb.append(String.format(Locale.US, "%02x", b));
        return sb.toString();
    }
}
