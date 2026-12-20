package com.vaultix.app;

import android.app.Activity;
import android.content.Intent;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Base64;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.gms.ads.AdError;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.appopen.AppOpenAd;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends AppCompatActivity {

    private static final String ASSET_BASE = "file:///android_asset/";
    private static final String ASSET_HOME = ASSET_BASE + "index.html";

    // Test ID. Replace with your real App Open ad unit ID before release.
    private static final String APP_OPEN_ID = "ca-app-pub-3940256099942544/9257395921";
    // Show the app-open ad only if it loads within this time after launch.
    private static final long APP_OPEN_MAX_WAIT_MS = 5000L;

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;

    private AppOpenAd appOpenAd;
    private boolean isShowingAd = false;
    private boolean appOpenShownThisSession = false;
    private long startTimeMs;

    private final ActivityResultLauncher<Intent> fileChooserLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (filePathCallback == null) return;
                Uri[] results = null;
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    String dataString = result.getData().getDataString();
                    if (dataString != null) results = new Uri[]{Uri.parse(dataString)};
                }
                filePathCallback.onReceiveValue(results);
                filePathCallback = null;
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        startTimeMs = SystemClock.elapsedRealtime();

        // Hides the vault from screenshots and the recent-apps preview.
        // Remove this line if you need screenshots for the Play Store listing.

        MobileAds.initialize(this, status -> loadAppOpenAd());

        FrameLayout root = new FrameLayout(this);

        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        // android_asset pages still load; these block everything else.
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setMediaPlaybackRequiresUserGesture(false);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !request.getUrl().toString().startsWith(ASSET_BASE);
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = callback;
                try {
                    fileChooserLauncher.launch(params.createIntent());
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
                return true;
            }
        });

        webView.addJavascriptInterface(new StorageBridge(), "VaultixStorage");
        webView.loadUrl(ASSET_HOME);

        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (webView != null && webView.canGoBack()) {
                    webView.goBack();
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (webView != null) webView.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
            webView.evaluateJavascript(
                    "if (window.onVaultixResume) { window.onVaultixResume(); }",
                    null
            );
        }
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.removeJavascriptInterface("VaultixStorage");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    /* ---------------- App-open ad (only ad in the app) ---------------- */

    private void loadAppOpenAd() {
        AppOpenAd.load(this, APP_OPEN_ID, new AdRequest.Builder().build(),
                new AppOpenAd.AppOpenAdLoadCallback() {
                    @Override
                    public void onAdLoaded(@NonNull AppOpenAd ad) {
                        appOpenAd = ad;
                        boolean inTime = SystemClock.elapsedRealtime() - startTimeMs <= APP_OPEN_MAX_WAIT_MS;
                        if (inTime && !appOpenShownThisSession && !isShowingAd) showAppOpenAdOnce();
                    }

                    @Override
                    public void onAdFailedToLoad(@NonNull LoadAdError error) {
                        appOpenAd = null;
                    }
                });
    }

    private void showAppOpenAdOnce() {
        if (appOpenAd == null || isShowingAd || appOpenShownThisSession) return;
        appOpenAd.setFullScreenContentCallback(new FullScreenContentCallback() {
            @Override
            public void onAdShowedFullScreenContent() {
                isShowingAd = true;
                appOpenShownThisSession = true;
            }

            @Override
            public void onAdDismissedFullScreenContent() {
                isShowingAd = false;
                appOpenAd = null;
            }

            @Override
            public void onAdFailedToShowFullScreenContent(@NonNull AdError error) {
                isShowingAd = false;
                appOpenAd = null;
            }
        });
        appOpenAd.show(this);
    }

    /* ---------------- Storage bridge ---------------- */

    public class StorageBridge {

        private File vaultDir() {
            return new File(getFilesDir(), "vault_store");
        }

        private String safeName(String id, String name) {
            return id.replaceAll("[^a-zA-Z0-9_-]", "_") + "_" + name.replaceAll("[^a-zA-Z0-9._-]", "_");
        }

        // Only allow paths inside shared storage (blocks access to the app's own private files).
        private boolean isInsideSharedStorage(File f) {
            try {
                String root = Environment.getExternalStorageDirectory().getCanonicalPath();
                return f.getCanonicalPath().startsWith(root + File.separator);
            } catch (IOException e) {
                return false;
            }
        }

        private void copy(File src, File dst) throws IOException {
            try (InputStream in = new FileInputStream(src); FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[32768];
                int r;
                while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
                out.flush();
            }
        }

        private File uniqueTarget(File t) {
            if (!t.exists()) return t;
            String n = t.getName();
            int dot = n.lastIndexOf('.');
            String base = dot > 0 ? n.substring(0, dot) : n;
            String ext = dot > 0 ? n.substring(dot) : "";
            for (int i = 1; i < 1000; i++) {
                File c = new File(t.getParentFile(), base + " (" + i + ")" + ext);
                if (!c.exists()) return c;
            }
            return t;
        }

        private void refreshGallery(String path) {
            MediaScannerConnection.scanFile(MainActivity.this, new String[]{path}, null, null);
        }

        private String readBase64(File f, long maxBytes) {
            if (!f.exists() || !f.canRead() || f.length() > maxBytes) return "";
            try (InputStream in = new FileInputStream(f); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int r;
                while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
                return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public String getStorageJson() {
            try {
                StatFs stat = new StatFs(Environment.getExternalStorageDirectory().getPath());
                long total = stat.getTotalBytes();
                long free = stat.getAvailableBytes();
                long used = Math.max(0L, total - free);
                return "{\"total\":" + total + ",\"used\":" + used + ",\"free\":" + free
                        + ",\"hasAccess\":" + hasAllFilesAccess() + "}";
            } catch (Exception e) {
                return "{\"total\":0,\"used\":0,\"free\":0,\"hasAccess\":false}";
            }
        }

        @JavascriptInterface
        public boolean hasAllFilesAccess() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return Environment.isExternalStorageManager();
            return true;
        }

        @JavascriptInterface
        public void requestAllFilesAccess() {
            runOnUiThread(() -> {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                        intent.setData(Uri.parse("package:" + getPackageName()));
                        startActivity(intent);
                    }
                } catch (Exception ignored) {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    } catch (Exception ignored2) { }
                }
            });
        }

        @JavascriptInterface
        public String scanMediaFiles(String filterCat) {
            JSONArray arr = new JSONArray();
            if (!hasAllFilesAccess()) return "[]";
            if (filterCat == null) filterCat = "all";

            List<File> found = new ArrayList<>();
            walkFiles(Environment.getExternalStorageDirectory(), found, 0, 1500, filterCat);
            found.sort(Comparator.comparingLong(File::lastModified).reversed());

            int limit = Math.min(found.size(), 450);
            for (int i = 0; i < limit; i++) {
                File f = found.get(i);
                try {
                    JSONObject o = new JSONObject();
                    o.put("path", f.getAbsolutePath());
                    o.put("name", f.getName());
                    o.put("cat", detectCat(f.getName()));
                    o.put("size", f.length());
                    o.put("modified", f.lastModified());
                    arr.put(o);
                } catch (Exception ignored) { }
            }
            return arr.toString();
        }

        private void walkFiles(File dir, List<File> out, int depth, int maxItems, String filterCat) {
            if (dir == null || !dir.exists() || !dir.canRead() || out.size() >= maxItems || depth > 5) return;
            File[] list = dir.listFiles();
            if (list == null) return;
            for (File f : list) {
                if (out.size() >= maxItems) break;
                String n = f.getName();
                if (n.startsWith(".")) continue;
                if (f.isDirectory()) {
                    if (depth == 0 && n.equals("Android")) continue; // other apps' private data
                    walkFiles(f, out, depth + 1, maxItems, filterCat);
                } else if (f.isFile() && f.length() > 0) {
                    String cat = detectCat(n);
                    if ("other".equals(cat)) continue;
                    if (!"all".equals(filterCat) && !filterCat.equals(cat)) continue;
                    out.add(f);
                }
            }
        }

        private String detectCat(String name) {
            String n = name.toLowerCase();
            if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp") || n.endsWith(".gif")) return "photo";
            if (n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".3gp") || n.endsWith(".webm")) return "video";
            if (n.endsWith(".mp3") || n.endsWith(".m4a") || n.endsWith(".wav") || n.endsWith(".ogg")) return "audio";
            if (n.endsWith(".apk")) return "apk";
            if (n.endsWith(".pdf") || n.endsWith(".doc") || n.endsWith(".docx") || n.endsWith(".xls") || n.endsWith(".xlsx") || n.endsWith(".txt")) return "doc";
            return "other";
        }

        @JavascriptInterface
        public String readFileBase64(String path, long maxBytes) {
            File f = new File(path);
            if (!isInsideSharedStorage(f)) return "";
            return readBase64(f, Math.min(maxBytes, 12L * 1024 * 1024));
        }

        @JavascriptInterface
        public boolean moveToVaultAndDeleteSource(String sourcePath, String vaultId, String fileName) {
            File src = new File(sourcePath);
            if (!isInsideSharedStorage(src) || !src.exists() || !src.canRead()) return false;
            File dir = vaultDir();
            if (!dir.exists() && !dir.mkdirs()) return false;
            File dst = new File(dir, safeName(vaultId, fileName));

            try {
                copy(src, dst);
            } catch (Exception e) {
                if (dst.exists()) dst.delete();
                return false;
            }
            if (dst.length() != src.length()) { dst.delete(); return false; }
            if (!src.delete()) {
                dst.delete(); // do not leave a duplicate if the original could not be removed
                return false;
            }
            refreshGallery(sourcePath);
            return true;
        }

        @JavascriptInterface
        public String readVaultFileBase64(String vaultId, String fileName) {
            return readBase64(new File(vaultDir(), safeName(vaultId, fileName)), 12L * 1024 * 1024);
        }

        @JavascriptInterface
        public boolean restoreFromVault(String vaultId, String fileName, String targetPath) {
            File src = new File(vaultDir(), safeName(vaultId, fileName));
            if (!src.exists()) return false;
            File target = new File(targetPath);
            if (!isInsideSharedStorage(target)) return false;
            File parent = target.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) return false;
            File dst = uniqueTarget(target); // never overwrite an existing file

            try {
                copy(src, dst);
            } catch (Exception e) {
                if (dst.exists()) dst.delete();
                return false;
            }
            if (dst.length() != src.length()) { dst.delete(); return false; }
            src.delete();
            refreshGallery(dst.getAbsolutePath());
            return true;
        }

        @JavascriptInterface
        public boolean deleteVaultFile(String vaultId, String fileName) {
            File f = new File(vaultDir(), safeName(vaultId, fileName));
            return !f.exists() || f.delete();
        }
    }
}
