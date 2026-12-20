package com.vaultix.app;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.appopen.AppOpenAd;
import com.google.android.ump.ConsentInformation;
import com.google.android.ump.ConsentRequestParameters;
import com.google.android.ump.UserMessagingPlatform;
import java.io.*;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends AppCompatActivity {

    // TEST ID: replace with your own AdMob "App open" unit ID before release
    private static final String APP_OPEN_ID = "ca-app-pub-3940256099942544/9257395921";
    private static final long AD_WINDOW_MS = 4000L;

    private WebView webView;
    private boolean adShown, resumed;
    private long launchMs;
    private SecretKey vaultKey;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        launchMs = SystemClock.elapsedRealtime();

        webView = new WebView(this);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setBlockNetworkLoads(true);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return true;
            }
        });
        webView.addJavascriptInterface(new Native(), "Native");
        webView.loadUrl("file:///android_asset/index.html");
        setContentView(webView);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                webView.evaluateJavascript("window.vxBack?vxBack():false", v -> {
                    if (!"true".equals(v)) finish();
                });
            }
        });

        initConsentThenAds();
    }

    @Override protected void onResume() { super.onResume(); resumed = true; }
    @Override protected void onPause() { resumed = false; super.onPause(); }
    @Override protected void onStop() { vaultKey = null; super.onStop(); }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            ViewGroup p = (ViewGroup) webView.getParent();
            if (p != null) p.removeView(webView);
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    // ---------- Ads: one app-open ad at launch, never inside the Vault ----------

    private void initConsentThenAds() {
        ConsentInformation ci = UserMessagingPlatform.getConsentInformation(this);
        ci.requestConsentInfoUpdate(this, new ConsentRequestParameters.Builder().build(),
                () -> UserMessagingPlatform.loadAndShowConsentFormIfRequired(this, err -> {
                    if (ci.canRequestAds()) startAds();
                }),
                err -> { if (ci.canRequestAds()) startAds(); });
    }

    private void startAds() {
        MobileAds.initialize(this, status -> AppOpenAd.load(this, APP_OPEN_ID,
                new AdRequest.Builder().build(), new AppOpenAd.AppOpenAdLoadCallback() {
                    @Override
                    public void onAdLoaded(@NonNull AppOpenAd ad) {
                        boolean inTime = SystemClock.elapsedRealtime() - launchMs <= AD_WINDOW_MS;
                        if (adShown || !resumed || isFinishing() || !inTime) return;
                        adShown = true;
                        ad.show(MainActivity.this);
                    }

                    @Override
                    public void onAdFailedToLoad(@NonNull LoadAdError error) { }
                }));
    }

    // ---------- Native bridge: file manager + encrypted vault (works offline) ----------

    public class Native {

        private File f(String p) throws IOException {
            File r = Environment.getExternalStorageDirectory().getCanonicalFile();
            File x = new File(p).getCanonicalFile();
            if (!x.getPath().startsWith(r.getPath())) throw new IOException("Path not allowed");
            return x;
        }

        private String err(Exception e) { return "error:" + e.getMessage(); }

        @JavascriptInterface
        public String root() { return Environment.getExternalStorageDirectory().getAbsolutePath(); }

        @JavascriptInterface
        public boolean hasAccess() {
            if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
            return ContextCompat.checkSelfPermission(MainActivity.this,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        }

        @JavascriptInterface
        public void requestAccess() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 30) {
                    startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + getPackageName())));
                } else {
                    ActivityCompat.requestPermissions(MainActivity.this,
                            new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
                }
            });
        }

        @JavascriptInterface
        public String list(String p) {
            try {
                File[] fs = f(p).listFiles();
                JSONArray a = new JSONArray();
                if (fs != null) {
                    Arrays.sort(fs, (x, y) -> {
                        if (x.isDirectory() != y.isDirectory()) return x.isDirectory() ? -1 : 1;
                        return x.getName().compareToIgnoreCase(y.getName());
                    });
                    for (File x : fs) {
                        if (x.isHidden()) continue;
                        a.put(new JSONObject().put("n", x.getName()).put("d", x.isDirectory())
                                .put("s", x.length()).put("m", x.lastModified()));
                    }
                }
                return a.toString();
            } catch (Exception e) { return "[]"; }
        }

        private void del(File x) {
            File[] c = x.listFiles();
            if (c != null) for (File y : c) del(y);
            x.delete();
        }

        @JavascriptInterface
        public String remove(String p) {
            try { del(f(p)); return "ok"; } catch (Exception e) { return err(e); }
        }

        @JavascriptInterface
        public void open(String p) {
            runOnUiThread(() -> {
                try {
                    File x = f(p);
                    String n = x.getName();
                    int d = n.lastIndexOf('.');
                    String ext = d < 0 ? "" : n.substring(d + 1).toLowerCase(Locale.ROOT);
                    String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                    Uri u = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", x);
                    Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(u, m == null ? "*/*" : m)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, "Open with"));
                } catch (Exception ignored) { }
            });
        }

        // ----- Vault -----

        private File vdir() { File d = new File(getFilesDir(), "vault"); d.mkdirs(); return d; }

        private void needKey() { if (vaultKey == null) throw new IllegalStateException("Vault is locked"); }

        private SecretKey derive(String pin, byte[] salt) throws Exception {
            byte[] k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(new PBEKeySpec(pin.toCharArray(), salt, 120000, 256)).getEncoded();
            return new SecretKeySpec(k, "AES");
        }

        private byte[] enc(byte[] d) throws Exception {
            needKey();
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, vaultKey, new GCMParameterSpec(128, iv));
            byte[] o = c.doFinal(d);
            byte[] r = new byte[12 + o.length];
            System.arraycopy(iv, 0, r, 0, 12);
            System.arraycopy(o, 0, r, 12, o.length);
            return r;
        }

        private byte[] dec(byte[] d) throws Exception {
            needKey();
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, vaultKey, new GCMParameterSpec(128, Arrays.copyOfRange(d, 0, 12)));
            return c.doFinal(d, 12, d.length - 12);
        }

        private void copy(InputStream in, OutputStream out) throws IOException {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }

        private void encFile(File src, File dst) throws Exception {
            needKey();
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, vaultKey, new GCMParameterSpec(128, iv));
            try (FileOutputStream raw = new FileOutputStream(dst)) {
                raw.write(iv);
                try (InputStream in = new FileInputStream(src);
                     OutputStream out = new CipherOutputStream(raw, c)) {
                    copy(in, out);
                }
            }
        }

        private void decFile(File src, File dst) throws Exception {
            needKey();
            try (FileInputStream raw = new FileInputStream(src)) {
                byte[] iv = new byte[12];
                new DataInputStream(raw).readFully(iv);
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, vaultKey, new GCMParameterSpec(128, iv));
                try (InputStream in = new CipherInputStream(raw, c);
                     OutputStream out = new FileOutputStream(dst)) {
                    copy(in, out);
                }
            }
        }

        private JSONArray idx() throws Exception {
            return new JSONArray(new String(dec(Files.readAllBytes(new File(vdir(), "index.enc").toPath())), "UTF-8"));
        }

        private void saveIdx(JSONArray a) throws Exception {
            Files.write(new File(vdir(), "index.enc").toPath(), enc(a.toString().getBytes("UTF-8")));
        }

        private void dropEntry(String id) throws Exception {
            JSONArray a = idx(), n = new JSONArray();
            for (int i = 0; i < a.length(); i++)
                if (!a.getJSONObject(i).getString("id").equals(id)) n.put(a.getJSONObject(i));
            new File(vdir(), id + ".enc").delete();
            saveIdx(n);
        }

        @JavascriptInterface
        public String vaultState() {
            if (!new File(vdir(), "salt").exists()) return "none";
            return vaultKey == null ? "locked" : "open";
        }

        @JavascriptInterface
        public String vaultCreate(String pin) {
            try {
                if (pin == null || pin.length() < 6) return "error:Use at least 6 digits";
                if (!vaultState().equals("none")) return "error:Vault already exists";
                byte[] salt = new byte[16];
                new SecureRandom().nextBytes(salt);
                vaultKey = derive(pin, salt);
                Files.write(new File(vdir(), "check").toPath(), enc("vaultix".getBytes("UTF-8")));
                saveIdx(new JSONArray());
                Files.write(new File(vdir(), "salt").toPath(), salt);
                return "ok";
            } catch (Exception e) { vaultKey = null; return err(e); }
        }

        @JavascriptInterface
        public String vaultUnlock(String pin) {
            try {
                byte[] salt = Files.readAllBytes(new File(vdir(), "salt").toPath());
                vaultKey = derive(pin, salt);
                try {
                    dec(Files.readAllBytes(new File(vdir(), "check").toPath()));
                } catch (Exception bad) {
                    vaultKey = null;
                    Thread.sleep(1500);
                    return "error:Wrong PIN";
                }
                return "ok";
            } catch (Exception e) { return err(e); }
        }

        @JavascriptInterface
        public void vaultLock() { vaultKey = null; }

        @JavascriptInterface
        public String vaultList() {
            try { needKey(); return idx().toString(); } catch (Exception e) { return "[]"; }
        }

        @JavascriptInterface
        public String vaultAdd(String p) {
            try {
                needKey();
                File src = f(p);
                if (!src.isFile()) return "error:Select a file";
                String id = UUID.randomUUID().toString();
                encFile(src, new File(vdir(), id + ".enc"));
                JSONArray a = idx();
                a.put(new JSONObject().put("id", id).put("name", src.getName()).put("size", src.length()));
                saveIdx(a);
                src.delete();
                return "ok";
            } catch (Exception e) { return err(e); }
        }

        @JavascriptInterface
        public String vaultRestore(String id) {
            try {
                needKey();
                JSONArray a = idx();
                String name = null;
                for (int i = 0; i < a.length(); i++)
                    if (a.getJSONObject(i).getString("id").equals(id)) name = a.getJSONObject(i).getString("name");
                if (name == null) return "error:File not found";
                File dir = new File(Environment.getExternalStorageDirectory(), "Vaultix Restored");
                dir.mkdirs();
                File dst = new File(dir, name);
                if (dst.exists()) dst = new File(dir, System.currentTimeMillis() + "_" + name);
                decFile(new File(vdir(), id + ".enc"), dst);
                dropEntry(id);
                return "ok";
            } catch (Exception e) { return err(e); }
        }

        @JavascriptInterface
        public String vaultRemove(String id) {
            try { needKey(); dropEntry(id); return "ok"; } catch (Exception e) { return err(e); }
        }
    }
}
