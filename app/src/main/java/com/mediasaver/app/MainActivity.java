package com.mediasaver.app;

import android.Manifest;
import android.app.Dialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.FileProvider;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends AppCompatActivity {

    private WebView webView;
    private File outDir;
    private PyObject pyModule;
    private final java.util.concurrent.ExecutorService executor = Executors.newCachedThreadPool();
    private final AtomicBoolean downloading = new AtomicBoolean(false);

    private static final String MOBILE_CHROME_UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (Build.VERSION.SDK_INT < 29 &&
                checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1001);
        }

        if (!Python.isStarted()) {
            Python.start(new AndroidPlatform(this));
        }

        outDir = new File(getExternalFilesDir(null), "MediaSaver");
        if (!outDir.exists()) outDir.mkdirs();

        pyModule = Python.getInstance().getModule("downloader");
        pyModule.callAttr("set_output_dir", outDir.getAbsolutePath());

        webView = new WebView(this);
        setContentView(webView);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        webView.setWebViewClient(new WebViewClient());
        webView.addJavascriptInterface(new Bridge(), "Android");
        webView.loadUrl("file:///android_asset/index.html");
    }

    private void sendJs(String fn, String arg) {
        String js = fn + "(" + JSONObject.quote(arg) + ")";
        webView.post(() -> webView.evaluateJavascript(js, null));
    }

    private File uniqueFile(File dir, String baseName) {
        File f = new File(dir, baseName + ".mp4");
        int i = 1;
        while (f.exists()) {
            f = new File(dir, baseName + "_" + i + ".mp4");
            i++;
        }
        return f;
    }

    // ------------------ Login Dialog + Cookie extraction ------------------

    private void openLoginDialog(final String platform) {
        runOnUiThread(() -> {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            cm.removeAllCookies(null);
            cm.flush();

            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(Color.WHITE);

            LinearLayout topBar = new LinearLayout(this);
            topBar.setOrientation(LinearLayout.HORIZONTAL);
            topBar.setPadding(16, 24, 16, 12);
            topBar.setBackgroundColor(Color.parseColor("#111827"));

            TextView title = new TextView(this);
            title.setText(platform.equals("instagram") ? "ورود به اینستاگرام" : "ورود به یوتیوب / گوگل");
            title.setTextColor(Color.WHITE);
            title.setTextSize(16);
            title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            topBar.addView(title);

            Button saveBtn = new Button(this);
            saveBtn.setText("ذخیره کوکی و بستن");
            saveBtn.setAllCaps(false);
            topBar.addView(saveBtn);

            Button closeBtn = new Button(this);
            closeBtn.setText("بستن");
            closeBtn.setAllCaps(false);
            topBar.addView(closeBtn);

            final WebView loginView = new WebView(this);
            WebSettings ls = loginView.getSettings();
            ls.setJavaScriptEnabled(true);
            ls.setDomStorageEnabled(true);
            ls.setDatabaseEnabled(true);
            ls.setUserAgentString(MOBILE_CHROME_UA);
            ls.setLoadWithOverviewMode(true);
            ls.setUseWideViewPort(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(loginView, true);
            loginView.setWebViewClient(new WebViewClient());

            root.addView(topBar, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(loginView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            final Dialog dialog = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
            dialog.setContentView(root);
            dialog.setCancelable(true);

            String startUrl;
            if (platform.equals("instagram")) {
                startUrl = "https://www.instagram.com/accounts/login/";
            } else {
                startUrl = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https://m.youtube.com/";
            }
            loginView.loadUrl(startUrl);

            saveBtn.setOnClickListener(v -> {
                CookieManager.getInstance().flush();
                String err = saveCookiesForPlatform(platform);
                dialog.dismiss();
                if (err == null) {
                    sendJs("window.onCookiesSaved", platform);
                } else {
                    sendJs("window.onCookiesSaveError", err);
                }
            });

            closeBtn.setOnClickListener(v -> dialog.dismiss());

            dialog.show();
        });
    }

    private String saveCookiesForPlatform(String platform) {
        try {
            CookieManager cm = CookieManager.getInstance();
            File cookieFile = new File(outDir, "cookies.txt");

            // خواندن کوکی‌های قبلی برای ادغام (اینستاگرام و یوتیوب همدیگر را پاک نکنند)
            Map<String, String> cookieMap = new LinkedHashMap<>();
            if (cookieFile.exists()) {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(new FileInputStream(cookieFile), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.trim().isEmpty() || line.startsWith("#")) continue;
                        String[] parts = line.split("\t");
                        if (parts.length >= 7) {
                            String key = parts[0] + "\t" + parts[2] + "\t" + parts[5];
                            cookieMap.put(key, line);
                        }
                    }
                } catch (Exception ignored) {}
            }

            long expiry = System.currentTimeMillis() / 1000L + 86400L * 30;

            if (platform.equals("instagram")) {
                List<String> urls = Arrays.asList(
                        "https://www.instagram.com",
                        "https://instagram.com",
                        "https://i.instagram.com",
                        "https://www.instagram.com/accounts/login/"
                );
                collectCookies(cm, urls, ".instagram.com", expiry, cookieMap);
            } else {
                List<String> ytUrls = Arrays.asList(
                        "https://www.youtube.com",
                        "https://m.youtube.com",
                        "https://studio.youtube.com"
                );
                collectCookies(cm, ytUrls, ".youtube.com", expiry, cookieMap);

                List<String> googleUrls = Arrays.asList(
                        "https://accounts.google.com",
                        "https://www.google.com",
                        "https://www.google.com/accounts"
                );
                collectCookies(cm, googleUrls, ".google.com", expiry, cookieMap);
            }

            try (OutputStream os = new FileOutputStream(cookieFile)) {
                StringBuilder sb = new StringBuilder();
                sb.append("# Netscape HTTP Cookie File\n");
                for (String line : cookieMap.values()) {
                    sb.append(line).append("\n");
                }
                os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
            return null;
        } catch (Exception e) {
            return e.getMessage() != null ? e.getMessage() : e.toString();
        }
    }

    private void collectCookies(CookieManager cm, List<String> urls, String domain,
                                long expiry, Map<String, String> cookieMap) {
        for (String url : urls) {
            String cookieStr = cm.getCookie(url);
            if (cookieStr == null || cookieStr.trim().isEmpty()) continue;
            String[] pairs = cookieStr.split(";");
            for (String p : pairs) {
                String pair = p.trim();
                int eq = pair.indexOf('=');
                if (eq <= 0) continue;
                String name = pair.substring(0, eq).trim().replaceAll("[\\r\\n\\t]", "");
                String value = pair.substring(eq + 1).trim().replaceAll("[\\r\\n\\t]", "");
                if (name.isEmpty()) continue;
                String line = domain + "\tTRUE\t/\tTRUE\t" + expiry + "\t" + name + "\t" + value;
                String key = domain + "\t/\t" + name;
                cookieMap.put(key, line);
            }
        }
    }

    private JSONObject getCookieStatusJson() {
        JSONObject obj = new JSONObject();
        boolean ig = false, yt = false;
        try {
            File f = new File(outDir, "cookies.txt");
            if (f.exists()) {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.contains(".instagram.com")) ig = true;
                        if (line.contains(".youtube.com") || line.contains(".google.com")) yt = true;
                    }
                }
            }
            obj.put("instagram", ig);
            obj.put("youtube", yt);
        } catch (Exception ignored) {}
        return obj;
    }

    // ------------------ JS Bridge ------------------

    public class Bridge {

        @JavascriptInterface
        public void probeAsync(final String url) {
            executor.execute(() -> {
                try {
                    String res = pyModule.callAttr("probe", url).toString();
                    sendJs("window.onProbeResult", res);
                } catch (Exception e) {
                    sendJs("window.onProbeError", e.getMessage() != null ? e.getMessage() : e.toString());
                }
            });
        }

        @JavascriptInterface
        public void startDownloadAsync(final String url, final String vFmt, final String aFmt,
                                       final String label, final String titleHint) {
            if (downloading.getAndSet(true)) return;
            try { pyModule.callAttr("clear_cancel"); } catch (Exception ignored) {}

            final ScheduledExecutorService progSched = Executors.newSingleThreadScheduledExecutor();
            progSched.scheduleAtFixedRate(() -> {
                try {
                    String st = pyModule.callAttr("get_progress").toString();
                    sendJs("window.onProgress", st);
                } catch (Exception ignored) {}
            }, 0, 500, TimeUnit.MILLISECONDS);

            executor.execute(() -> {
                try {
                    String res = pyModule.callAttr("download", url, vFmt, aFmt, label, titleHint).toString();
                    JSONObject obj = new JSONObject(res);
                    if (obj.has("error")) {
                        progSched.shutdownNow();
                        downloading.set(false);
                        sendJs("window.onDownloadError", obj.getString("error"));
                        return;
                    }
                    String vPath = obj.optString("video_file", "");
                    String aPath = obj.optString("audio_file", "");
                    String baseName = obj.optString("base_name", "video");
                    File finalFile = uniqueFile(outDir, baseName);

                    if (!aPath.isEmpty() && new File(aPath).exists()) {
                        sendJs("window.onProgress", "{\"percent\":93,\"message\":\"ادغام ویدیو و صدا...\"}");
                        muxMp4(vPath, aPath, finalFile.getAbsolutePath());
                        new File(vPath).delete();
                        new File(aPath).delete();
                    } else {
                        File vf = new File(vPath);
                        copyFile(vf, finalFile);
                        vf.delete();
                    }

                    String publicUri = copyToPublicDownloads(finalFile);

                    JSONObject r = new JSONObject();
                    r.put("label", label);
                    r.put("name", finalFile.getName());
                    r.put("path", finalFile.getAbsolutePath());
                    r.put("public_uri", publicUri != null ? publicUri : "");
                    r.put("size_mb", Math.round(finalFile.length() / 1048576.0 * 100.0) / 100.0);

                    JSONArray arr = new JSONArray();
                    arr.put(r);
                    JSONObject done = new JSONObject();
                    done.put("results", arr);

                    progSched.shutdownNow();
                    downloading.set(false);
                    sendJs("window.onDownloadDone", done.toString());

                } catch (Exception e) {
                    progSched.shutdownNow();
                    downloading.set(false);
                    sendJs("window.onDownloadError", e.getMessage() != null ? e.getMessage() : e.toString());
                }
            });
        }

        @JavascriptInterface
        public void cancelAll() {
            try { pyModule.callAttr("cancel"); } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void openLogin(final String platform) {
            openLoginDialog(platform);
        }

        @JavascriptInterface
        public void getCookieStatusAsync() {
            executor.execute(() -> {
                try {
                    sendJs("window.onCookieStatus", getCookieStatusJson().toString());
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void getHistoryAsync() {
            executor.execute(() -> {
                try {
                    JSONArray arr = new JSONArray();
                    File[] files = outDir.listFiles();
                    if (files != null) {
                        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                        for (File f : files) {
                            if (f.isFile() && f.getName().toLowerCase().endsWith(".mp4")) {
                                JSONObject o = new JSONObject();
                                o.put("name", f.getName());
                                o.put("path", f.getAbsolutePath());
                                o.put("size_mb", Math.round(f.length() / 1048576.0 * 100.0) / 100.0);
                                arr.put(o);
                            }
                        }
                    }
                    sendJs("window.onHistoryResult", arr.toString());
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void openVideo(final String path) {
            runOnUiThread(() -> {
                try {
                    File f = new File(path);
                    if (!f.exists()) return;
                    Uri uri = FileProvider.getUriForFile(MainActivity.this,
                            getPackageName() + ".fileprovider", f);
                    Intent intent = new Intent(Intent.ACTION_VIEW);
                    intent.setDataAndType(uri, "video/mp4");
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(intent);
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void shareVideo(final String path) {
            runOnUiThread(() -> {
                try {
                    File f = new File(path);
                    if (!f.exists()) return;
                    Uri uri = FileProvider.getUriForFile(MainActivity.this,
                            getPackageName() + ".fileprovider", f);
                    Intent intent = new Intent(Intent.ACTION_SEND);
                    intent.setType("video/mp4");
                    intent.putExtra(Intent.EXTRA_STREAM, uri);
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(intent, "اشتراک‌گذاری ویدیو"));
                } catch (Exception ignored) {}
            });
        }
    }

    // ------------------ File + Muxer helpers ------------------

    private String copyToPublicDownloads(File f) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, f.getName());
                values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
                values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/MediaSaver");
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) return null;
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    copyFileToStream(f, os);
                }
                return uri.toString();
            } else {
                if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                    return null;
                File pubDir = new File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "MediaSaver");
                if (!pubDir.exists()) pubDir.mkdirs();
                File pubFile = new File(pubDir, f.getName());
                copyFile(f, pubFile);
                sendBroadcast(new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(pubFile)));
                return Uri.fromFile(pubFile).toString();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            int len;
            while ((len = in.read(buf)) > 0) out.write(buf, 0, len);
        }
    }

    private static void copyFileToStream(File src, OutputStream out) throws IOException {
        try (InputStream in = new FileInputStream(src)) {
            byte[] buf = new byte[65536];
            int len;
            while ((len = in.read(buf)) > 0) out.write(buf, 0, len);
        }
    }

    private static void muxMp4(String videoPath, String audioPath, String outPath) throws IOException {
        File outF = new File(outPath);
        if (outF.exists()) outF.delete();

        MediaMuxer muxer = new MediaMuxer(outPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        MediaExtractor vEx = new MediaExtractor();
        MediaExtractor aEx = new MediaExtractor();
        try {
            vEx.setDataSource(videoPath);
            aEx.setDataSource(audioPath);

            MediaFormat vFmt = null, aFmt = null;
            for (int i = 0; i < vEx.getTrackCount(); i++) {
                MediaFormat f = vEx.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    vEx.selectTrack(i);
                    vFmt = f;
                    break;
                }
            }
            for (int i = 0; i < aEx.getTrackCount(); i++) {
                MediaFormat f = aEx.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    aEx.selectTrack(i);
                    aFmt = f;
                    break;
                }
            }
            if (vFmt == null || aFmt == null) throw new IOException("تراک ویدیو یا صدا پیدا نشد");

            int outV = muxer.addTrack(vFmt);
            int outA = muxer.addTrack(aFmt);
            muxer.start();

            ByteBuffer buffer = ByteBuffer.allocate(2 * 1024 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

            long vTime = vEx.getSampleTime();
            long aTime = aEx.getSampleTime();

            while (vTime >= 0 || aTime >= 0) {
                boolean doVideo;
                if (vTime >= 0 && aTime >= 0) doVideo = (vTime <= aTime);
                else doVideo = (vTime >= 0);

                if (doVideo) {
                    writeNextSample(vEx, outV, muxer, buffer, info);
                    vTime = vEx.getSampleTime();
                } else {
                    writeNextSample(aEx, outA, muxer, buffer, info);
                    aTime = aEx.getSampleTime();
                }
            }

            muxer.stop();
        } finally {
            try { vEx.release(); } catch (Exception ignored) {}
            try { aEx.release(); } catch (Exception ignored) {}
            try { muxer.release(); } catch (Exception ignored) {}
        }
    }

    private static void writeNextSample(MediaExtractor ex, int track, MediaMuxer muxer,
                                        ByteBuffer buffer, MediaCodec.BufferInfo info) {
        int size = ex.readSampleData(buffer, 0);
        if (size <= 0) return;
        info.offset = 0;
        info.size = size;
        info.presentationTimeUs = ex.getSampleTime();
        info.flags = ex.getSampleFlags();
        muxer.writeSampleData(track, buffer, info);
        ex.advance();
    }
}