package com.vaultix.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.os.SystemClock;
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
import java.io.File;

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
                File dataDir = Environment.getDataDirectory();
                StatFs stat = new StatFs(dataDir.getPath());
                long total = stat.getTotalBytes();
                long free = stat.getAvailableBytes();
                long used = Math.max(0L, total - free);
                return "{\"total\":" + total + ",\"used\":" + used + ",\"free\":" + free + "}";
            } catch (Exception e) {
                return "{\"total\":0,\"used\":0,\"free\":0}";
            }
        }
    }
}
