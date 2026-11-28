package com.example.usbvideoplayer;

import android.app.Activity;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.os.Environment;
import android.content.pm.PackageManager;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import java.io.File;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import android.util.Log;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.documentfile.provider.DocumentFile;
import androidx.webkit.WebViewAssetLoader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public class MainActivity extends AppCompatActivity {
    private static final int REQUEST_FOLDER = 4102;
    private static final int REQUEST_STORAGE = 4103;
    private WebView webView;
    private WebViewAssetLoader assetLoader;
    private final Map<String, Uri> mediaUris = new HashMap<>();
    private JSONArray currentVideos = new JSONArray();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().getDecorView().setSystemUiVisibility(
                 View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        );

        webView = new WebView(this);
        setContentView(webView);

        assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);

        webView.addJavascriptInterface(new AndroidBridge(), "Android");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if ("appassets.androidplatform.net".equals(url.getHost()) && url.getPath() != null
                        && url.getPath().startsWith("/media/")) {
                    String id = url.getLastPathSegment();
                    return serveMedia(id, request.getRequestHeaders().get("Range"));
                }
                return assetLoader.shouldInterceptRequest(url);
            }
        });
        webView.loadUrl("https://appassets.androidplatform.net/assets/index.html");
    }

    private WebResourceResponse serveMedia(String id, String rangeHeader) {
        Uri uri = mediaUris.get(id);
        if (uri == null) return new WebResourceResponse("text/plain", "UTF-8", null);

        try {
            android.content.res.AssetFileDescriptor afd = getContentResolver().openAssetFileDescriptor(uri, "r");
            if (afd == null) return new WebResourceResponse("text/plain", "UTF-8", null);
            long length = afd.getLength();
            if (length < 0) {
                afd.close();
                InputStream stream = getContentResolver().openInputStream(uri);
                return new WebResourceResponse(mimeFor(uri), null, stream);
            }

            long start = 0;
            long end = length - 1;
            boolean partial = false;
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                try {
                    String spec = rangeHeader.substring(6).split(",")[0].trim();
                    String[] parts = spec.split("-", 2);
                    if (parts[0].isEmpty()) {
                        long suffix = Long.parseLong(parts[1]);
                        start = Math.max(0, length - suffix);
                    } else {
                        start = Long.parseLong(parts[0]);
                        if (parts.length > 1 && !parts[1].isEmpty()) end = Math.min(end, Long.parseLong(parts[1]));
                    }
                    if (start > end || start >= length) {
                        afd.close();
                        Map<String, String> h = new HashMap<>();
                        h.put("Content-Range", "bytes */" + length);
                        return new WebResourceResponse("text/plain", null, 416, "Range Not Satisfiable", h, null);
                    }
                    partial = true;
                } catch (Exception ignored) { start = 0; end = length - 1; }
            }

            InputStream input = afd.createInputStream();
            skipFully(input, start);
            InputStream bounded = new BoundedInputStream(input, end - start + 1);
            Map<String, String> headers = new HashMap<>();
            headers.put("Accept-Ranges", "bytes");
            headers.put("Content-Length", String.valueOf(end - start + 1));
            headers.put("Access-Control-Allow-Origin", "*");
            if (partial) headers.put("Content-Range", "bytes " + start + "-" + end + "/" + length);
            return new WebResourceResponse(mimeFor(uri), null, partial ? 206 : 200,
                    partial ? "Partial Content" : "OK", headers, bounded);
        } catch (Exception e) {
            return new WebResourceResponse("text/plain", "UTF-8", null);
        }
    }

    private static void skipFully(InputStream in, long count) throws IOException {
        long left = count;
        while (left > 0) {
            long skipped = in.skip(left);
            if (skipped <= 0) {
                if (in.read() == -1) break;
                skipped = 1;
            }
            left -= skipped;
        }
    }

    private static String mimeFor(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null) return "video/mp4";
        name = name.toLowerCase(Locale.US);
        if (name.endsWith(".mkv")) return "video/x-matroska";
        if (name.endsWith(".avi")) return "video/x-msvideo";
        if (name.endsWith(".mov")) return "video/quicktime";
        if (name.endsWith(".webm")) return "video/webm";
        if (name.endsWith(".m4v")) return "video/x-m4v";
        if (name.endsWith(".mpeg") || name.endsWith(".mpg")) return "video/mpeg";
        return "video/mp4";
    }

    private class AndroidBridge {
        @JavascriptInterface
        public void chooseFolder() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 23 &&
                        ContextCompat.checkSelfPermission(MainActivity.this,
                                android.Manifest.permission.READ_EXTERNAL_STORAGE)
                                != PackageManager.PERMISSION_GRANTED) {
                    ActivityCompat.requestPermissions(MainActivity.this,
                            new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE},
                            REQUEST_STORAGE);
                } else {
                    scanUsbStorage();
                }
            });
        }

        @JavascriptInterface
        public String getVideos() {
            return currentVideos.toString();
        }

        @JavascriptInterface
        public String getMediaUrl(String id) {
            return "https://appassets.androidplatform.net/media/" + id;
        }

        @JavascriptInterface
        public void showMessage(String message) {
            runOnUiThread(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show());
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_STORAGE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                scanUsbStorage();
            } else {
                Toast.makeText(this, "برای خواندن فلش، مجوز دسترسی به حافظه لازم است", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void scanUsbStorage() {
        mediaUris.clear();
        currentVideos = new JSONArray();
        int before = currentVideos.length();
        java.util.Set<String> roots = new java.util.LinkedHashSet<>();

        // Android normally exposes removable USB volumes under /storage/<UUID>.
        File storage = new File("/storage");
        File[] volumes = storage.listFiles();
        if (volumes != null) {
            for (File volume : volumes) {
                String n = volume.getName().toLowerCase(Locale.US);
                if (volume.isDirectory() && volume.canRead()
                        && !n.equals("emulated") && !n.equals("self")) {
                    roots.add(volume.getAbsolutePath());
                }
            }
        }

        // Fallback: derive removable volume roots from app-specific external directories.
        File[] appDirs = getExternalFilesDirs(null);
        if (appDirs != null) {
            for (File appDir : appDirs) {
                if (appDir == null) continue;
                String path = appDir.getAbsolutePath();
                int marker = path.indexOf("/Android/");
                if (marker > 0) {
                    String root = path.substring(0, marker);
                    if (!root.equals(Environment.getExternalStorageDirectory().getAbsolutePath())) {
                        roots.add(root);
                    }
                }
            }
        }

        for (String rootPath : roots) {
            File root = new File(rootPath);
            if (root.canRead()) scanFileFolder(root, 0);
        }

        final int count = currentVideos.length();
        webView.post(() -> webView.evaluateJavascript("window.onNativeFilesLoaded && window.onNativeFilesLoaded("
                + JSONObject.quote(currentVideos.toString()) + ")", null));
        String message = count > 0 ? "تعداد ویدیوهای پیدا شده: " + count
                : "فلش شناسایی شد، اما ویدیویی قابل دسترسی پیدا نشد";
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void scanFileFolder(File folder, int depth) {
        if (depth > 12 || folder == null || !folder.canRead()) return;
        File[] children = folder.listFiles();
        if (children == null) return;
        for (File file : children) {
            try {
                if (file.isDirectory()) {
                    String name = file.getName();
                    if (!name.equalsIgnoreCase("Android") && !name.startsWith(".")) {
                        scanFileFolder(file, depth + 1);
                    }
                } else if (file.isFile() && isVideo(file.getName()) && file.canRead()) {
                    String id = UUID.randomUUID().toString().replace("-", "");
                    Uri uri = Uri.fromFile(file);
                    mediaUris.put(id, uri);
                    JSONObject item = new JSONObject();
                    item.put("id", id);
                    item.put("name", file.getName());
                    item.put("size", file.length());
                    item.put("path", file.getAbsolutePath());
                    currentVideos.put(item);
                }
            } catch (Exception e) {
                Log.w("USBVideoPlayer", "Cannot read: " + file, e);
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_FOLDER && resultCode == Activity.RESULT_OK && data != null) {
            Uri treeUri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(treeUri,
                        data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
            } catch (Exception ignored) { }
            mediaUris.clear();
            currentVideos = new JSONArray();
            DocumentFile root = DocumentFile.fromTreeUri(this, treeUri);
            if (root != null) scanFolder(root, 0);
            webView.post(() -> webView.evaluateJavascript("window.onNativeFilesLoaded && window.onNativeFilesLoaded("
                    + JSONObject.quote(currentVideos.toString()) + ")", null));
        }
    }

    private void scanFolder(DocumentFile folder, int depth) {
        if (depth > 12) return;
        DocumentFile[] children = folder.listFiles();
        for (DocumentFile file : children) {
            if (file.isDirectory()) {
                scanFolder(file, depth + 1);
            } else if (file.isFile() && isVideo(file.getName())) {
                try {
                    String id = UUID.randomUUID().toString().replace("-", "");
                    mediaUris.put(id, file.getUri());
                    JSONObject item = new JSONObject();
                    item.put("id", id);
                    item.put("name", file.getName() == null ? "ویدیوی بدون نام" : file.getName());
                    item.put("size", file.length());
                    item.put("path", file.getUri().getLastPathSegment());
                    currentVideos.put(item);
                } catch (Exception ignored) { }
            }
        }
    }

    private boolean isVideo(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.US);
        return n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".avi")
                || n.endsWith(".mov") || n.endsWith(".webm") || n.endsWith(".m4v")
                || n.endsWith(".mpeg") || n.endsWith(".mpg") || n.endsWith(".3gp")
                || n.endsWith(".ts");
    }

    private static class BoundedInputStream extends InputStream {
        private final InputStream source;
        private long remaining;
        BoundedInputStream(InputStream source, long length) { this.source = source; this.remaining = length; }
        @Override public int read() throws IOException {
            if (remaining <= 0) return -1;
            int value = source.read();
            if (value != -1) remaining--;
            return value;
        }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) return -1;
            int count = source.read(b, off, (int)Math.min(len, remaining));
            if (count > 0) remaining -= count;
            return count;
        }
        @Override public void close() throws IOException { source.close(); }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }
}
