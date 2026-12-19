package com.ludo.game;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import androidx.core.content.FileProvider;
import com.getcapacitor.BridgeActivity;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        /* ওয়েব আপডেট (OTA) ঠিকমতো না চললে নিজে থেকে মূল অ্যাপে ফিরে যাওয়া */
        SharedPreferences cap = getSharedPreferences("CapWebViewSettings", Context.MODE_PRIVATE);
        SharedPreferences my = getSharedPreferences("ludoOta", Context.MODE_PRIVATE);
        String p = cap.getString("serverBasePath", null);
        if (p != null && !p.isEmpty()) {
            int t = my.getInt("tries", 0) + 1;
            if (t > 3 || !new File(p, "index.html").exists()) {
                cap.edit().remove("serverBasePath").apply();
                my.edit().putInt("tries", 0).apply();
                UpdaterPlugin.deleteDir(new File(getFilesDir(), "ota"));
            } else {
                my.edit().putInt("tries", t).apply();
            }
        }
        registerPlugin(UpdaterPlugin.class);
        super.onCreate(savedInstanceState);
    }

    /* অ্যাপের ভেতরেই আপডেট নামানো ও ইনস্টল */
    @CapacitorPlugin(name = "Updater")
    public static class UpdaterPlugin extends Plugin {
        private static final AtomicBoolean busy = new AtomicBoolean(false);

        @PluginMethod
        public void update(final PluginCall call) {
            final String url = call.getString("url", "");
            final int build = call.getInt("build", 0);
            if (!url.startsWith("https://github.com/") || build <= 0) { call.reject("bad request"); return; }
            if (!busy.compareAndSet(false, true)) { call.reject("busy"); return; }
            new Thread(() -> {
                try {
                    File dir = getContext().getCacheDir();
                    File apk = new File(dir, "update-" + build + ".apk");
                    /* পুরনো আপডেট ফাইল মুছে শুধু সর্বশেষটা রাখা */
                    File[] old = dir.listFiles();
                    if (old != null) for (File f : old)
                        if (f.getName().startsWith("update-") && !f.equals(apk)) f.delete();
                    if (!apk.exists()) download(url, apk);
                    install(apk);
                    call.resolve();
                } catch (Exception e) {
                    call.reject(String.valueOf(e.getMessage()));
                } finally {
                    busy.set(false);
                }
            }).start();
        }

        /* শুধু ওয়েব অংশ (index.html) নামিয়ে সঙ্গে সঙ্গে চালু করা, নতুন APK লাগে না */
        @PluginMethod
        public void ota(final PluginCall call) {
            final String url = call.getString("url", "");
            final int build = call.getInt("build", 0);
            if (!url.startsWith("https://github.com/") || build <= 0) { call.reject("bad request"); return; }
            if (!busy.compareAndSet(false, true)) { call.reject("busy"); return; }
            new Thread(() -> {
                try {
                    File root = new File(getContext().getFilesDir(), "ota");
                    File dir = new File(root, "b" + build);
                    dir.mkdirs();
                    File html = new File(dir, "index.html");
                    if (html.exists()) html.delete();
                    download(url, html);
                    byte[] b = new byte[(int) html.length()];
                    try (java.io.FileInputStream in = new java.io.FileInputStream(html)) {
                        int off = 0;
                        for (int n; off < b.length && (n = in.read(b, off, b.length - off)) > 0; ) off += n;
                    }
                    String s = new String(b, "UTF-8");
                    if (b.length < 50000 || !s.contains("Ludo Rush") || !s.contains("const APP_BUILD=")) {
                        deleteDir(dir);
                        throw new Exception("bad file");
                    }
                    File[] others = root.listFiles();
                    if (others != null) for (File f : others) if (!f.equals(dir)) deleteDir(f);
                    final String path = dir.getAbsolutePath();
                    getContext().getSharedPreferences("CapWebViewSettings", Context.MODE_PRIVATE)
                        .edit().putString("serverBasePath", path).apply();
                    getContext().getSharedPreferences("ludoOta", Context.MODE_PRIVATE)
                        .edit().putInt("tries", 0).apply();
                    call.resolve();
                    getActivity().runOnUiThread(() -> getBridge().setServerBasePath(path));
                } catch (Exception e) {
                    call.reject(String.valueOf(e.getMessage()));
                } finally {
                    busy.set(false);
                }
            }).start();
        }

        /* নতুন ওয়েব অংশ ঠিকমতো চালু হয়েছে, তাই আর ফিরে যাওয়ার দরকার নেই */
        @PluginMethod
        public void confirm(PluginCall call) {
            getContext().getSharedPreferences("ludoOta", Context.MODE_PRIVATE)
                .edit().putInt("tries", 0).apply();
            call.resolve();
        }

        static void deleteDir(File f) {
            File[] c = f.listFiles();
            if (c != null) for (File x : c) deleteDir(x);
            f.delete();
        }

        private void download(String url, File apk) throws Exception {
            File part = new File(apk.getPath() + ".part");
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            try {
                if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
                long total = c.getContentLength(), done = 0;
                int last = -1;
                try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(part)) {
                    byte[] buf = new byte[16384];
                    for (int n; (n = in.read(buf)) != -1; ) {
                        out.write(buf, 0, n);
                        done += n;
                        int pct = total > 0 ? (int) (done * 100 / total) : 0;
                        if (pct != last) {
                            last = pct;
                            JSObject o = new JSObject();
                            o.put("percent", pct);
                            notifyListeners("progress", o);
                        }
                    }
                }
                if (total > 0 && done != total) throw new Exception("incomplete");
                if (!part.renameTo(apk)) throw new Exception("save failed");
            } finally {
                c.disconnect();
                part.delete();
            }
        }

        private void install(File apk) {
            Uri uri = FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".fileprovider", apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        }
    }
}
