package com.example.usbvideoplayer;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.os.Environment;
import android.content.pm.PackageManager;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import java.io.File;
import java.io.FileInputStream;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;
import android.util.Log;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.webkit.WebViewAssetLoader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {
    private static final int REQUEST_STORAGE = 4103;
    private static final String TAG = "USBVideoPlayer";
    private WebView webView;
    private FrameLayout rootLayout;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private int savedSystemUiVisibility;
    private WebViewAssetLoader assetLoader;
    private final Map<String, Uri> mediaUris = new ConcurrentHashMap<>();
    private final List<File> usbRoots = new ArrayList<>();
    private JSONArray currentVideos = new JSONArray();
    private final ExecutorService scanExecutor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        rootLayout = new FrameLayout(this);
        webView = new WebView(this);
        rootLayout.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(rootLayout);
        assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this)).build();

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        webView.addJavascriptInterface(new AndroidBridge(), "Android");
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customViewCallback = callback;
                savedSystemUiVisibility = getWindow().getDecorView().getSystemUiVisibility();
                webView.setVisibility(View.GONE);
                rootLayout.addView(customView, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_FULLSCREEN |
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            }

            @Override
            public void onHideCustomView() {
                if (customView == null) return;
                rootLayout.removeView(customView);
                customView = null;
                webView.setVisibility(View.VISIBLE);
                getWindow().getDecorView().setSystemUiVisibility(savedSystemUiVisibility);
                if (customViewCallback != null) {
                    customViewCallback.onCustomViewHidden();
                    customViewCallback = null;
                }
            }
        });
        webView.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if ("appassets.androidplatform.net".equals(url.getHost()) && url.getPath() != null && url.getPath().startsWith("/media/")) {
                    String rangeHeader = null;
                    for (Map.Entry<String, String> header : request.getRequestHeaders().entrySet()) {
                        if ("Range".equalsIgnoreCase(header.getKey())) {
                            rangeHeader = header.getValue();
                            break;
                        }
                    }
                    return serveMedia(url.getLastPathSegment(), rangeHeader);
                }
                return assetLoader.shouldInterceptRequest(url);
            }
        });
        webView.loadUrl("https://appassets.androidplatform.net/assets/index.html");
    }

    private WebResourceResponse serveMedia(String id, String rangeHeader) {
        Uri uri = mediaUris.get(id);
        if (uri == null || uri.getPath() == null) {
            return new WebResourceResponse("text/plain", "UTF-8", null);
        }

        File file = new File(uri.getPath());
        if (!file.isFile() || !file.canRead()) {
            return new WebResourceResponse("text/plain", "UTF-8", null);
        }

        // Keep all byte positions as long: USB movies can easily exceed 2 GB.
        final long length = file.length();
        if (length <= 0) {
            Map<String, String> headers = new HashMap<>();
            headers.put("Content-Range", "bytes */" + length);
            headers.put("Accept-Ranges", "bytes");
            return new WebResourceResponse("text/plain", null, 416, "Range Not Satisfiable", headers, null);
        }
        long start = 0L;
        long end = length - 1L;
        boolean partial = false;

        if (rangeHeader != null && rangeHeader.toLowerCase(Locale.US).startsWith("bytes=")) {
            try {
                String value = rangeHeader.substring(rangeHeader.indexOf('=') + 1).split(",", 2)[0].trim();
                String[] parts = value.split("-", 2);
                if (parts.length != 2) throw new IllegalArgumentException("Malformed byte range");

                if (parts[0].isEmpty()) {
                    long suffixLength = Long.parseLong(parts[1]);
                    if (suffixLength <= 0) throw new IllegalArgumentException("Invalid suffix range");
                    start = Math.max(0L, length - suffixLength);
                } else {
                    start = Long.parseLong(parts[0]);
                    if (!parts[1].isEmpty()) end = Math.min(end, Long.parseLong(parts[1]));
                }

                if (start < 0L || start >= length || end < start) {
                    Map<String, String> headers = new HashMap<>();
                    headers.put("Content-Range", "bytes */" + length);
                    headers.put("Accept-Ranges", "bytes");
                    return new WebResourceResponse(
                            "text/plain", null, 416, "Range Not Satisfiable", headers, null);
                }
                partial = true;
            } catch (Exception e) {
                Log.w(TAG, "Invalid Range header: " + rangeHeader, e);
                Map<String, String> headers = new HashMap<>();
                headers.put("Content-Range", "bytes */" + length);
                headers.put("Accept-Ranges", "bytes");
                return new WebResourceResponse(
                        "text/plain", null, 416, "Range Not Satisfiable", headers, null);
            }
        }

        long bytesToSend = end - start + 1;
        try {
            FileInputStream input = new FileInputStream(file);
            input.getChannel().position(start);

            Map<String, String> headers = new HashMap<>();
            headers.put("Accept-Ranges", "bytes");
            headers.put("Content-Length", String.valueOf(bytesToSend));
            headers.put("Content-Type", mimeFor(uri));
            headers.put("Cache-Control", "no-store, no-cache, must-revalidate");
            headers.put("Access-Control-Allow-Origin", "*");
            headers.put("Connection", "keep-alive");

            if (partial) {
                headers.put("Content-Range", "bytes " + start + "-" + end + "/" + length);
            }

            return new WebResourceResponse(
                    mimeFor(uri),
                    null,
                    partial ? 206 : 200,
                    partial ? "Partial Content" : "OK",
                    headers,
                    new BoundedInputStream(input, bytesToSend)
            );
        } catch (Exception e) {
            Log.e(TAG, "Media open failed: " + uri, e);
            return new WebResourceResponse("text/plain", "UTF-8", null);
        }
    }

    private static String mimeFor(Uri uri) {
        String n = uri.getLastPathSegment(); if (n == null) return "video/mp4"; n = n.toLowerCase(Locale.US);
        if (n.endsWith(".mkv")) return "video/x-matroska";
        if (n.endsWith(".avi")) return "video/x-msvideo";
        if (n.endsWith(".mov")) return "video/quicktime";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".m4v")) return "video/x-m4v";
        if (n.endsWith(".mpeg") || n.endsWith(".mpg")) return "video/mpeg";
        if (n.endsWith(".ts")) return "video/mp2t";
        return "video/mp4";
    }

    private class AndroidBridge {
        @JavascriptInterface public void chooseFolder() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 23 && ContextCompat.checkSelfPermission(MainActivity.this,
                        android.Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    ActivityCompat.requestPermissions(MainActivity.this,
                            new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE}, REQUEST_STORAGE);
                } else showUsbRoots();
            });
        }
        @JavascriptInterface public String getFolderEntries(String path) { return listFolder(path).toString(); }
        @JavascriptInterface public void selectFolder(String path) { scanSelectedFolder(path); }
        @JavascriptInterface public String getMediaUrl(String id) { return "https://appassets.androidplatform.net/media/" + id; }
        @JavascriptInterface public void showMessage(String message) {
            runOnUiThread(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show());
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_STORAGE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) showUsbRoots();
            else Toast.makeText(this, "برای خواندن فلش، مجوز دسترسی به حافظه لازم است", Toast.LENGTH_LONG).show();
        }
    }

    private void discoverUsbRoots() {
        usbRoots.clear();
        Set<String> roots = new LinkedHashSet<>();
        // Primary shared storage (internal memory) is offered separately.
        File internal = Environment.getExternalStorageDirectory();
        if (internal != null && internal.isDirectory() && internal.canRead()) {
            roots.add(internal.getAbsolutePath());
        }

        // Removable volumes commonly appear under /storage/<UUID>.
        File storage = new File("/storage");
        File[] volumes = storage.listFiles();
        if (volumes != null) for (File volume : volumes) {
            String n = volume.getName().toLowerCase(Locale.US);
            if (volume.isDirectory() && volume.canRead()
                    && !n.equals("emulated") && !n.equals("self")) {
                roots.add(volume.getAbsolutePath());
            }
        }
        File[] appDirs = getExternalFilesDirs(null);
        if (appDirs != null) for (File appDir : appDirs) {
            if (appDir == null) continue;
            String path = appDir.getAbsolutePath(); int marker = path.indexOf("/Android/");
            if (marker > 0) {
                String root = path.substring(0, marker);
                if (!root.equals(Environment.getExternalStorageDirectory().getAbsolutePath())) roots.add(root);
            }
        }
        for (String path : roots) { File f = new File(path); if (f.isDirectory() && f.canRead()) usbRoots.add(f); }
    }

    private void showUsbRoots() {
        discoverUsbRoots();
        JSONArray result = new JSONArray();
        for (File root : usbRoots) {
            JSONObject o = new JSONObject();
            try {
                boolean isInternal = root.getAbsolutePath().equals(
                        Environment.getExternalStorageDirectory().getAbsolutePath());
                o.put("name", isInternal ? "حافظه داخلی" : displayName(root));
                o.put("path", root.getAbsolutePath());
                o.put("type", isInternal ? "internal" : "usb");
                result.put(o);
            }
            catch (Exception ignored) { }
        }
        final String json = result.toString();
        webView.post(() -> webView.evaluateJavascript("window.onUsbRootsLoaded && window.onUsbRootsLoaded(" + JSONObject.quote(json) + ")", null));
        if (usbRoots.isEmpty()) Toast.makeText(this, "فلش قابل‌دسترسی پیدا نشد", Toast.LENGTH_LONG).show();
    }

    private JSONArray listFolder(String path) {
        JSONArray result = new JSONArray();
        File folder = safeFile(path);
        if (folder == null || !folder.isDirectory() || !folder.canRead()) return result;
        File[] children = folder.listFiles();
        if (children == null) return result;
        List<File> entries = new ArrayList<>();
        for (File f : children) if (!f.getName().startsWith(".") && (f.isDirectory() || (f.isFile() && isVideo(f.getName()) && f.canRead()))) entries.add(f);
        Collections.sort(entries, (a,b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        });
        for (File f : entries) {
            try {
                JSONObject o = new JSONObject(); o.put("name", f.getName()); o.put("path", f.getAbsolutePath());
                o.put("type", f.isDirectory() ? "folder" : "video"); if (f.isFile()) o.put("size", f.length());
                result.put(o);
            } catch (Exception ignored) { }
        }
        return result;
    }

    private File safeFile(String path) {
        if (path == null || path.trim().isEmpty()) return null;
        try {
            File candidate = new File(path).getCanonicalFile();
            for (File root : usbRoots) {
                String base = root.getCanonicalPath(); String p = candidate.getCanonicalPath();
                if (p.equals(base) || p.startsWith(base + File.separator)) return candidate;
            }
        } catch (Exception e) { Log.w(TAG, "Invalid folder path", e); }
        return null;
    }

    private void scanSelectedFolder(String path) {
        File selected = safeFile(path);
        if (selected == null || !selected.isDirectory() || !selected.canRead()) {
            runOnUiThread(() -> Toast.makeText(this, "این پوشه قابل خواندن نیست", Toast.LENGTH_LONG).show()); return;
        }
        scanExecutor.execute(() -> {
            mediaUris.clear(); currentVideos = new JSONArray();
            scanFileFolder(selected, 0);
            final String json = currentVideos.toString(); final int count = currentVideos.length();
            runOnUiThread(() -> {
                webView.evaluateJavascript("window.onNativeFilesLoaded && window.onNativeFilesLoaded(" + JSONObject.quote(json) + ")", null);
                Toast.makeText(this, count > 0 ? "ویدیوهای پوشه انتخاب‌شده: " + count : "در این پوشه ویدیویی پیدا نشد", Toast.LENGTH_LONG).show();
            });
        });
    }

    private void scanFileFolder(File folder, int depth) {
        if (depth > 20 || folder == null || !folder.canRead()) return;
        File[] children = folder.listFiles(); if (children == null) return;
        java.util.Arrays.sort(children, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        for (File file : children) {
            try {
                if (file.isDirectory()) {
                    if (!file.getName().equalsIgnoreCase("Android") && !file.getName().startsWith(".")) scanFileFolder(file, depth + 1);
                } else if (file.isFile() && isVideo(file.getName()) && file.canRead()) {
                    String id = UUID.randomUUID().toString().replace("-", ""); mediaUris.put(id, Uri.fromFile(file));
                    JSONObject item = new JSONObject(); item.put("id", id); item.put("name", file.getName()); item.put("size", file.length());
                    item.put("path", file.getAbsolutePath()); currentVideos.put(item);
                }
            } catch (Exception e) { Log.w(TAG, "Cannot read: " + file, e); }
        }
    }

    private String displayName(File file) { String n = file.getName(); return n == null || n.isEmpty() ? file.getAbsolutePath() : n; }
    private boolean isVideo(String name) {
        if (name == null) return false; String n = name.toLowerCase(Locale.US);
        return n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".avi") || n.endsWith(".mov") || n.endsWith(".webm") ||
                n.endsWith(".m4v") || n.endsWith(".mpeg") || n.endsWith(".mpg") || n.endsWith(".3gp") || n.endsWith(".ts");
    }

    private static class BoundedInputStream extends InputStream {
        private final InputStream source; private long remaining;
        BoundedInputStream(InputStream source, long length) { this.source = source; this.remaining = length; }
        @Override public int read() throws IOException { if (remaining <= 0) return -1; int v = source.read(); if (v != -1) remaining--; return v; }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (b == null) throw new NullPointerException("buffer");
            if (off < 0 || len < 0 || len > b.length - off) throw new IndexOutOfBoundsException();
            if (len == 0) return 0;
            if (remaining <= 0) return -1;
            int n = source.read(b, off, (int)Math.min((long)len, remaining));
            if (n > 0) remaining -= n;
            return n;
        }
        @Override public long skip(long amount) throws IOException {
            if (amount <= 0 || remaining <= 0) return 0;
            long skipped = source.skip(Math.min(amount, remaining));
            remaining -= skipped;
            return skipped;
        }
        @Override public int available() throws IOException {
            return (int)Math.min((long)source.available(), Math.min(remaining, (long)Integer.MAX_VALUE));
        }
        @Override public void close() throws IOException { source.close(); }
    }

    @Override protected void onDestroy() { scanExecutor.shutdownNow(); if (webView != null) webView.destroy(); super.onDestroy(); }
    @Override public void onBackPressed() {
        if (customView != null) {
            rootLayout.removeView(customView);
            customView = null;
            webView.setVisibility(View.VISIBLE);
            getWindow().getDecorView().setSystemUiVisibility(savedSystemUiVisibility);
            if (customViewCallback != null) {
                customViewCallback.onCustomViewHidden();
                customViewCallback = null;
            }
            return;
        }
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }
}
