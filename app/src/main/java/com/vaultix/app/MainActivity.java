package com.vaultix.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Base64;
import android.view.ViewGroup;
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
import com.google.android.gms.ads.interstitial.InterstitialAd;
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends AppCompatActivity {

    private static final String ASSET_BASE = "file:///android_asset/";
    private static final String ASSET_HOME = ASSET_BASE + "index.html";

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;

    private AppOpenAd appOpenAd;
    private InterstitialAd interstitialAd;

    private boolean isShowingAd = false;
    private boolean appOpenShownThisSession = false;

    private int fileOpenCount = 0;
    private long lastInterstitialTimeMs = 0L;

    private static final long INTERSTITIAL_COOLDOWN_MS = 3 * 60 * 1000L;
    private static final int FILE_OPEN_THRESHOLD = 5;

    private static final String APP_OPEN_ID = "ca-app-pub-3940256099942544/9257395921";
    private static final String INTERSTITIAL_ID = "ca-app-pub-3940256099942544/1033173712";

    private final ActivityResultLauncher<Intent> fileChooserLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (filePathCallback == null) return;
                Uri[] results = null;
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    String dataString = result.getData().getDataString();
                    if (dataString != null) {
                        results = new Uri[]{Uri.parse(dataString)};
                    }
                }
                filePathCallback.onReceiveValue(results);
                filePathCallback = null;
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        MobileAds.initialize(this, status -> {
            loadAppOpenAd();
            loadInterstitialAd();
        });

        FrameLayout root = new FrameLayout(this);

        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                return !url.startsWith(ASSET_BASE);
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(
                    WebView view,
                    ValueCallback<Uri[]> callback,
                    FileChooserParams fileChooserParams
            ) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                Intent intent = fileChooserParams.createIntent();
                try {
                    fileChooserLauncher.launch(intent);
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
                return true;
            }
        });

        webView.addJavascriptInterface(new AdBridge(), "VaultixAds");
        webView.addJavascriptInterface(new StorageBridge(), "VaultixStorage");
        webView.loadUrl(ASSET_HOME);

        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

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

    private void loadAppOpenAd() {
        AppOpenAd.load(
                this,
                APP_OPEN_ID,
                new AdRequest.Builder().build(),
                new AppOpenAd.AppOpenAdLoadCallback() {
                    @Override
                    public void onAdLoaded(@NonNull AppOpenAd ad) {
                        appOpenAd = ad;
                        if (!appOpenShownThisSession && !isShowingAd) {
                            showAppOpenAdOnce();
                        }
                    }

                    @Override
                    public void onAdFailedToLoad(@NonNull LoadAdError error) {
                        appOpenAd = null;
                    }
                }
        );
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

    private void loadInterstitialAd() {
        InterstitialAd.load(
                this,
                INTERSTITIAL_ID,
                new AdRequest.Builder().build(),
                new InterstitialAdLoadCallback() {
                    @Override
                    public void onAdLoaded(@NonNull InterstitialAd ad) {
                        interstitialAd = ad;
                    }

                    @Override
                    public void onAdFailedToLoad(@NonNull LoadAdError error) {
                        interstitialAd = null;
                    }
                }
        );
    }

    public class AdBridge {
        @JavascriptInterface
        public void onFileOpened() {
            runOnUiThread(() -> {
                fileOpenCount++;
                long now = SystemClock.elapsedRealtime();
                boolean cooldownPassed = (now - lastInterstitialTimeMs) >= INTERSTITIAL_COOLDOWN_MS;

                if (!isShowingAd
                        && interstitialAd != null
                        && fileOpenCount >= FILE_OPEN_THRESHOLD
                        && cooldownPassed) {

                    fileOpenCount = 0;
                    lastInterstitialTimeMs = now;

                    interstitialAd.setFullScreenContentCallback(new FullScreenContentCallback() {
                        @Override
                        public void onAdShowedFullScreenContent() {
                            isShowingAd = true;
                        }

                        @Override
                        public void onAdDismissedFullScreenContent() {
                            isShowingAd = false;
                            interstitialAd = null;
                            loadInterstitialAd();
                        }

                        @Override
                        public void onAdFailedToShowFullScreenContent(@NonNull AdError error) {
                            isShowingAd = false;
                            interstitialAd = null;
                            loadInterstitialAd();
                        }
                    });

                    interstitialAd.show(MainActivity.this);
                }
            });
        }
    }

    public class StorageBridge {
        @JavascriptInterface
        public String getStorageJson() {
            try {
                File dataDir = Environment.getExternalStorageDirectory();
                StatFs stat = new StatFs(dataDir.getPath());
                long total = stat.getTotalBytes();
                long free = stat.getAvailableBytes();
                long used = Math.max(0L, total - free);
                return "{\"total\":" + total + ",\"used\":" + used + ",\"free\":" + free + ",\"hasAccess\":" + hasAllFilesAccess() + "}";
            } catch (Exception e) {
                return "{\"total\":0,\"used\":0,\"free\":0,\"hasAccess\":false}";
            }
        }

        @JavascriptInterface
        public boolean hasAllFilesAccess() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                return Environment.isExternalStorageManager();
            }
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
                    } catch (Exception ignored2) {}
                }
            });
        }

        @JavascriptInterface
        public String scanMediaFiles(String filterCat) {
            JSONArray arr = new JSONArray();
            if (!hasAllFilesAccess()) return "[]";

            File root = Environment.getExternalStorageDirectory();
            List<File> found = new ArrayList<>();
            walkFiles(root, found, 0, 450);
            found.sort(Comparator.comparingLong(File::lastModified).reversed());

            for (File f : found) {
                String cat = detectCat(f.getName());
                if (!"all".equals(filterCat) && !filterCat.equals(cat)) continue;
                try {
                    JSONObject o = new JSONObject();
                    o.put("path", f.getAbsolutePath());
                    o.put("name", f.getName());
                    o.put("cat", cat);
                    o.put("size", f.length());
                    o.put("modified", f.lastModified());
                    arr.put(o);
                } catch (Exception ignored) {}
            }
            return arr.toString();
        }

        private void walkFiles(File dir, List<File> out, int depth, int maxItems) {
            if (dir == null || !dir.exists() || !dir.canRead() || out.size() >= maxItems || depth > 5) return;
            File[] list = dir.listFiles();
            if (list == null) return;
            for (File f : list) {
                if (out.size() >= maxItems) break;
                if (f.getName().startsWith(".")) continue;
                if (f.isDirectory()) {
                    walkFiles(f, out, depth + 1, maxItems);
                } else if (f.isFile() && f.length() > 0) {
                    String cat = detectCat(f.getName());
                    if (!"other".equals(cat)) {
                        out.add(f);
                    }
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
        public boolean moveToVaultAndDeleteSource(String sourcePath, String vaultId, String fileName) {
            File src = new File(sourcePath);
            if (!src.exists() || !src.canRead()) return false;
            File vaultDir = new File(getFilesDir(), "vault_store");
            if (!vaultDir.exists() && !vaultDir.mkdirs()) return false;
            File dst = new File(vaultDir, vaultId + "_" + fileName.replaceAll("[^a-zA-Z0-9._-]", "_"));

            try (InputStream in = new FileInputStream(src); FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[32768];
                int r;
                while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
                out.flush();
            } catch (Exception e) {
                if (dst.exists()) dst.delete();
                return false;
            }
            return src.delete();
        }

        @JavascriptInterface
        public String readVaultFileBase64(String vaultId, String fileName) {
            File vaultDir = new File(getFilesDir(), "vault_store");
            File f = new File(vaultDir, vaultId + "_" + fileName.replaceAll("[^a-zA-Z0-9._-]", "_"));
            if (!f.exists()) return "";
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
        public boolean restoreFromVault(String vaultId, String fileName, String targetPath) {
            File vaultDir = new File(getFilesDir(), "vault_store");
            File src = new File(vaultDir, vaultId + "_" + fileName.replaceAll("[^a-zA-Z0-9._-]", "_"));
            if (!src.exists()) return false;
            File dst = new File(targetPath);
            if (dst.getParentFile() != null && !dst.getParentFile().exists()) dst.getParentFile().mkdirs();

            try (InputStream in = new FileInputStream(src); FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[32768];
                int r;
                while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
                out.flush();
            } catch (Exception e) {
                return false;
            }
            return src.delete();
        }

        @JavascriptInterface
        public boolean deleteVaultFile(String vaultId, String fileName) {
            File vaultDir = new File(getFilesDir(), "vault_store");
            File f = new File(vaultDir, vaultId + "_" + fileName.replaceAll("[^a-zA-Z0-9._-]", "_"));
            return !f.exists() || f.delete();
        }
    }
}
