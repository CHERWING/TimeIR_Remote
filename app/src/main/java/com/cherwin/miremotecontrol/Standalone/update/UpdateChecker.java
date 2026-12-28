package com.cherwin.miremotecontrol.Standalone.update;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.cherwin.miremotecontrol.Standalone.ui.Miuix;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 在线升级：查 GitHub Releases 最新版，有新版弹窗 → 下载 APK 到 cacheDir/updates/
 * → 经自实现 ApkFileProvider 调起系统安装器。纯 Java、无新依赖。
 *
 * check(activity, silent)：silent=true 时无新版/失败都不打扰用户，只在有新版时弹窗；
 * silent=false（设置页手动检查）时各种结果都 toast 说明。
 */
public final class UpdateChecker {

    private static final String RELEASES_URL =
            "https://api.github.com/repos/CHERWING/TimeIR_Remote/releases/latest";
    private static final String USER_AGENT = "TimeIR-Remote";
    private static final int TIMEOUT_MS = 10000;
    private static final int BODY_MAX_CHARS = 1500;

    /** 防止重复点/启动检查与手动检查并发。 */
    private static final AtomicBoolean IN_PROGRESS = new AtomicBoolean(false);

    private UpdateChecker() {}

    public static void check(final Activity activity, final boolean silent) {
        if (activity == null) return;
        if (!IN_PROGRESS.compareAndSet(false, true)) {
            if (!silent) toast(activity, "正在检查更新…");
            return;
        }
        if (!silent) toast(activity, "正在检查更新…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    doCheck(activity, silent);
                } finally {
                    IN_PROGRESS.set(false);
                }
            }
        }, "update-check").start();
    }

    // ---------- 检查 ----------

    private static void doCheck(final Activity activity, final boolean silent) {
        String json;
        try {
            HttpURLConnection conn = open(RELEASES_URL);
            int code = conn.getResponseCode();
            if (code == 404) {
                conn.disconnect();
                if (!silent) toast(activity, "暂无发布版本");
                return;
            }
            if (code != 200) {
                conn.disconnect();
                if (!silent) toast(activity, "检查更新失败：HTTP " + code);
                return;
            }
            json = readAll(conn.getInputStream(), 1024 * 1024);
            conn.disconnect();
        } catch (Exception e) {
            if (!silent) toast(activity, "检查更新失败：" + brief(e));
            return;
        }

        final String tag;
        final String body;
        final String apkUrl;
        try {
            JSONObject o = new JSONObject(json);
            tag = o.optString("tag_name", "").trim();
            body = o.optString("body", "");
            apkUrl = findApkUrl(o.optJSONArray("assets"));
        } catch (Exception e) {
            if (!silent) toast(activity, "检查更新失败：发布信息解析出错");
            return;
        }
        if (tag.isEmpty()) {
            if (!silent) toast(activity, "暂无发布版本");
            return;
        }

        final String current = currentVersionName(activity);
        if (compareVersions(tag, current) <= 0) {
            if (!silent) toast(activity, "已是最新版本（" + displayVersion(current) + "）");
            return;
        }
        // 有新版：无论 silent 与否都弹窗
        runOnUi(activity, new Runnable() {
            @Override public void run() {
                showUpdateDialog(activity, tag, current, body, apkUrl);
            }
        });
    }

    private static String findApkUrl(JSONArray assets) {
        if (assets == null) return null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.optJSONObject(i);
            if (a == null) continue;
            String name = a.optString("name", "");
            String url = a.optString("browser_download_url", "");
            if (name.toLowerCase().endsWith(".apk") && !url.isEmpty()) return url;
        }
        return null;
    }

    private static void showUpdateDialog(final Activity activity, final String tag,
                                         String current, String body, final String apkUrl) {
        String notes = body == null ? "" : body.trim();
        if (notes.isEmpty()) notes = "暂无更新说明";
        if (notes.length() > BODY_MAX_CHARS) {
            notes = notes.substring(0, BODY_MAX_CHARS) + "\n…（更新说明过长，已截断）";
        }
        String message = "当前版本：" + displayVersion(current)
                + "\n最新版本：" + displayVersion(tag)
                + "\n\n更新说明：\n" + notes;
        if (apkUrl == null) {
            message += "\n\n该版本暂未提供可下载的 APK，请稍后再试。";
        }
        AlertDialog.Builder builder = Miuix.dialogBuilder(activity)
                .setTitle("发现新版本 " + displayVersion(tag))
                .setMessage(message)
                .setNegativeButton(apkUrl == null ? "知道了" : "稍后", null);
        if (apkUrl != null) {
            builder.setPositiveButton("下载更新", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    startDownload(activity, tag, apkUrl);
                }
            });
        }
        AlertDialog dialog = builder.create();
        dialog.show();
        try { Miuix.styleDialog(dialog, activity); } catch (Throwable ignored) {}
    }

    // ---------- 下载与安装 ----------

    private static void startDownload(final Activity activity, final String tag,
                                      final String apkUrl) {
        // Android 8+ 需要「安装未知应用」授权；下载前先引导，避免下完才发现装不了
        if (Build.VERSION.SDK_INT >= 26
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            AlertDialog dialog = Miuix.dialogBuilder(activity)
                    .setTitle("需要安装权限")
                    .setMessage("安装更新需要先允许「时控红外遥控」安装未知应用。"
                            + "点「去设置」开启后，回到设置页再次点「检查更新」即可。")
                    .setPositiveButton("去设置", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            try {
                                Intent i = new Intent(
                                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:" + activity.getPackageName()));
                                activity.startActivity(i);
                            } catch (Throwable t) {
                                toast(activity, "打开设置失败：" + brief(t));
                            }
                        }
                    })
                    .setNegativeButton("取消", null)
                    .create();
            dialog.show();
            try { Miuix.styleDialog(dialog, activity); } catch (Throwable ignored) {}
            return;
        }

        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final ProgressBar bar = new ProgressBar(
                activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setIndeterminate(true);
        final TextView label = new TextView(activity);
        label.setText("正在连接…");
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (activity.getResources().getDisplayMetrics().density * 20);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(label);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = pad / 2;
        box.addView(bar, barLp);

        final AlertDialog progress = Miuix.dialogBuilder(activity)
                .setTitle("下载更新 " + displayVersion(tag))
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        cancelled.set(true);
                    }
                })
                .create();
        progress.show();
        try { Miuix.styleDialog(progress, activity); } catch (Throwable ignored) {}

        new Thread(new Runnable() {
            @Override public void run() {
                File apk = null;
                String error = null;
                try {
                    apk = downloadApk(activity, tag, apkUrl, cancelled,
                            new ProgressCb() {
                                @Override public void onProgress(
                                        final int percent, final long done, final long total) {
                                    runOnUi(activity, new Runnable() {
                                        @Override public void run() {
                                            if (percent >= 0) {
                                                bar.setIndeterminate(false);
                                                bar.setProgress(percent);
                                                label.setText("已下载 " + percent + "%（"
                                                        + mb(done) + " / " + mb(total) + " MB）");
                                            } else {
                                                label.setText("已下载 " + mb(done) + " MB…");
                                            }
                                        }
                                    });
                                }
                            });
                } catch (Exception e) {
                    error = brief(e);
                }
                final File result = apk;
                final String err = error;
                runOnUi(activity, new Runnable() {
                    @Override public void run() {
                        try { progress.dismiss(); } catch (Throwable ignored) {}
                        if (cancelled.get()) {
                            toast(activity, "已取消下载");
                        } else if (result != null) {
                            install(activity, result);
                        } else {
                            toast(activity, "下载更新失败：" + err);
                        }
                    }
                });
            }
        }, "update-download").start();
    }

    private interface ProgressCb {
        /** percent 为 -1 表示总大小未知。 */
        void onProgress(int percent, long done, long total);
    }

    private static File downloadApk(Activity activity, String tag, String apkUrl,
                                    AtomicBoolean cancelled, ProgressCb cb) throws Exception {
        File dir = new File(activity.getCacheDir(), "updates");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IllegalStateException("无法创建下载目录");
        }
        String safeTag = tag.replaceAll("[^A-Za-z0-9._-]", "_");
        File target = new File(dir, "TimeIR-Remote-" + safeTag + ".apk");
        File part = new File(dir, target.getName() + ".part");

        HttpURLConnection conn = open(apkUrl);
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new IllegalStateException("HTTP " + code);
            long total = conn.getContentLength(); // 可能为 -1（未知）
            InputStream in = conn.getInputStream();
            FileOutputStream out = new FileOutputStream(part);
            try {
                byte[] buf = new byte[64 * 1024];
                long done = 0;
                int lastPercent = -2;
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (cancelled.get()) throw new IllegalStateException("cancelled");
                    out.write(buf, 0, n);
                    done += n;
                    int percent = total > 0 ? (int) (done * 100 / total) : -1;
                    if (percent != lastPercent) {
                        lastPercent = percent;
                        cb.onProgress(percent, done, total);
                    }
                }
                out.flush();
                if (done == 0) throw new IllegalStateException("下载文件为空");
                if (total > 0 && done != total) {
                    throw new IllegalStateException("下载不完整（" + done + "/" + total + "）");
                }
            } finally {
                try { out.close(); } catch (Exception ignored) {}
                try { in.close(); } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            // 失败/取消不留半截文件
            try { part.delete(); } catch (Throwable ignored) {}
            throw e;
        } finally {
            conn.disconnect();
        }
        if (target.exists()) target.delete();
        if (!part.renameTo(target)) {
            part.delete();
            throw new IllegalStateException("保存更新包失败");
        }
        return target;
    }

    private static void install(Activity activity, File apk) {
        try {
            Uri uri = ApkFileProvider.uriFor(activity, apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, ApkFileProvider.APK_MIME);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            // 部分安装器靠 ClipData 传递 URI 授权
            i.setClipData(ClipData.newRawUri("", uri));
            activity.startActivity(i);
        } catch (Throwable t) {
            toast(activity, "调起安装失败：" + brief(t));
        }
    }

    // ---------- 工具 ----------

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(TIMEOUT_MS);
        conn.setReadTimeout(TIMEOUT_MS);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        return conn;
    }

    private static String readAll(InputStream in, int maxBytes) throws Exception {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                if (out.size() > maxBytes) break;
            }
            return out.toString("UTF-8");
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }

    private static String currentVersionName(Activity activity) {
        try {
            String v = activity.getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0).versionName;
            return v == null ? "0" : v;
        } catch (Throwable t) {
            return "0";
        }
    }

    /** 比较 vX.Y.Z 形式版本号（容忍无 v 前缀、段数不同、段内后缀如 1.7.0-beta）。 */
    static int compareVersions(String a, String b) {
        int[] pa = parseVersion(a);
        int[] pb = parseVersion(b);
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int x = i < pa.length ? pa[i] : 0;
            int y = i < pb.length ? pb[i] : 0;
            if (x != y) return x < y ? -1 : 1;
        }
        return 0;
    }

    private static int[] parseVersion(String v) {
        if (v == null) return new int[0];
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        String[] parts = s.split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            StringBuilder digits = new StringBuilder();
            for (int j = 0; j < parts[i].length(); j++) {
                char c = parts[i].charAt(j);
                if (c >= '0' && c <= '9') digits.append(c);
                else break;
            }
            try {
                out[i] = digits.length() == 0 ? 0 : Integer.parseInt(digits.toString());
            } catch (NumberFormatException e) {
                out[i] = 0;
            }
        }
        return out;
    }

    private static String displayVersion(String v) {
        if (v == null || v.isEmpty()) return "未知版本";
        return (v.startsWith("v") || v.startsWith("V")) ? v : "v" + v;
    }

    private static String mb(long bytes) {
        return String.format(java.util.Locale.US, "%.1f", bytes / 1048576.0);
    }

    private static String brief(Throwable t) {
        String m = t.getMessage();
        if (m == null || m.isEmpty()) m = t.getClass().getSimpleName();
        return m.length() > 120 ? m.substring(0, 120) + "…" : m;
    }

    private static void runOnUi(final Activity activity, final Runnable r) {
        activity.runOnUiThread(new Runnable() {
            @Override public void run() {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                r.run();
            }
        });
    }

    private static void toast(final Activity activity, final String s) {
        runOnUi(activity, new Runnable() {
            @Override public void run() {
                Toast.makeText(activity, s, Toast.LENGTH_LONG).show();
            }
        });
    }
}
