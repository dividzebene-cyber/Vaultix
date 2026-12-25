package com.vaultix.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.media.MediaScannerConnection;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Base64;
import android.util.Size;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.IntentSenderRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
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
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends AppCompatActivity {

    private static final String ASSET_BASE = "file:///android_asset/";
    private static final String ASSET_HOME = ASSET_BASE + "index.html";

    // ---- Ads ----
    // false = real ads. Set to true while testing so you never tap your own real ads.
    private static final boolean USE_TEST_ADS = false;
    private static final String APP_OPEN_TEST_ID = "ca-app-pub-3940256099942544/9257395921";
    private static final String APP_OPEN_REAL_ID = "ca-app-pub-7108393771865616/9099870948";
    // Show the app-open ad only if it finished loading within this time after launch.
    private static final long APP_OPEN_MAX_WAIT_MS = 5000L;

    private WebView webView;
    private AppOpenAd appOpenAd;
    private boolean isShowingAd = false;
    private boolean appOpenShownThisSession = false;
    private long startTimeMs;

    private final ExecutorService io = Executors.newFixedThreadPool(3);

    private static class LockItem {
        final String vid;
        final Uri uri;
        final File file;

        LockItem(String vid, Uri uri, File file) {
            this.vid = vid;
            this.uri = uri;
            this.file = file;
        }
    }

    private volatile List<LockItem> pendingLock = null;

    // ---- Activity result launchers ----
    private final ActivityResultLauncher<String[]> permLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result ->
                    js("window.onMediaAccess && window.onMediaAccess(" + hasMediaAccess() + ")"));

    private final ActivityResultLauncher<IntentSenderRequest> deleteLauncher =
            registerForActivityResult(new ActivityResultContracts.StartIntentSenderForResult(), result ->
                    finishLock(result.getResultCode() == Activity.RESULT_OK));

    private final ActivityResultLauncher<Intent> pickLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                Intent d = result.getData();
                if (result.getResultCode() != Activity.RESULT_OK || d == null) {
                    js("window.onFilesAdded && window.onFilesAdded([])");
                    return;
                }
                final List<Uri> uris = new ArrayList<>();
                if (d.getClipData() != null) {
                    for (int i = 0; i < d.getClipData().getItemCount(); i++) {
                        uris.add(d.getClipData().getItemAt(i).getUri());
                    }
                } else if (d.getData() != null) {
                    uris.add(d.getData());
                }
                io.execute(() -> addPicked(uris));
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        startTimeMs = SystemClock.elapsedRealtime();

        // Hides the vault from screenshots and the recent-apps preview.
        // Remove this line if you need screenshots for the Play Store listing.
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);

        MobileAds.initialize(this, status -> loadAppOpenAd());

        FrameLayout root = new FrameLayout(this);

        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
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
        webView.setWebChromeClient(new WebChromeClient());

        webView.addJavascriptInterface(new StorageBridge(), "VaultixStorage");
        webView.loadUrl(ASSET_HOME);

        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (webView == null) {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                    return;
                }
                webView.evaluateJavascript("window.handleBack ? window.handleBack() : false", value -> {
                    if (!"true".equals(value)) {
                        setEnabled(false);
                        getOnBackPressedDispatcher().onBackPressed();
                    }
                });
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
            js("window.onVaultixResume && window.onVaultixResume()");
        }
    }

    @Override
    protected void onDestroy() {
        io.shutdown();
        if (webView != null) {
            webView.removeJavascriptInterface("VaultixStorage");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    private void js(final String code) {
        runOnUiThread(() -> {
            if (webView != null) webView.evaluateJavascript(code, null);
        });
    }

    /* ---------------- Permissions ---------------- */

    private boolean granted(String p) {
        return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasMediaAccess() {
        if (Build.VERSION.SDK_INT >= 33) {
            return granted("android.permission.READ_MEDIA_IMAGES")
                    || granted("android.permission.READ_MEDIA_VIDEO")
                    || granted("android.permission.READ_MEDIA_AUDIO")
                    || granted("android.permission.READ_MEDIA_VISUAL_USER_SELECTED");
        }
        return granted("android.permission.READ_EXTERNAL_STORAGE");
    }

    private String[] mediaPermissions() {
        if (Build.VERSION.SDK_INT >= 34) {
            return new String[]{
                    "android.permission.READ_MEDIA_IMAGES",
                    "android.permission.READ_MEDIA_VIDEO",
                    "android.permission.READ_MEDIA_AUDIO",
                    "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"};
        }
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{
                    "android.permission.READ_MEDIA_IMAGES",
                    "android.permission.READ_MEDIA_VIDEO",
                    "android.permission.READ_MEDIA_AUDIO"};
        }
        if (Build.VERSION.SDK_INT >= 30) {
            return new String[]{"android.permission.READ_EXTERNAL_STORAGE"};
        }
        return new String[]{
                "android.permission.READ_EXTERNAL_STORAGE",
                "android.permission.WRITE_EXTERNAL_STORAGE"};
    }

    /* ---------------- Ads (app-open only) ---------------- */

    private void loadAppOpenAd() {
        String id = USE_TEST_ADS ? APP_OPEN_TEST_ID : APP_OPEN_REAL_ID;
        AppOpenAd.load(this, id, new AdRequest.Builder().build(),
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

    /* ---------------- Helpers ---------------- */

    private File vaultDir() {
        File d = new File(getFilesDir(), "vault_store");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static String safeId(String id) {
        return id.replaceAll("[^a-zA-Z0-9_-]", "_");
    }

    private String safeName(String id, String name) {
        return safeId(id) + "_" + name.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private File findVaultFile(String vid) {
        final String prefix = safeId(vid) + "_";
        File[] list = vaultDir().listFiles((dir, n) -> n.startsWith(prefix));
        return (list != null && list.length > 0) ? list[0] : null;
    }

    private static String kindOf(String name) {
        String n = name.toLowerCase();
        int dot = n.lastIndexOf('.');
        String e = dot >= 0 ? n.substring(dot + 1) : "";
        if (Arrays.asList("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif").contains(e)) return "photo";
        if (Arrays.asList("mp4", "mkv", "3gp", "webm", "mov", "avi").contains(e)) return "video";
        if (Arrays.asList("mp3", "m4a", "wav", "ogg", "aac", "flac", "opus", "amr").contains(e)) return "audio";
        return "other";
    }

    private static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[32768];
        int r;
        while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
        out.flush();
    }

    private static Uri collection(String kind) {
        if ("video".equals(kind)) return MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        if ("audio".equals(kind)) return MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        return MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
    }

    private static String toBase64(Bitmap bmp, int quality) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, out);
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
    }

    private static Bitmap shrink(Bitmap b, int max) {
        int big = Math.max(b.getWidth(), b.getHeight());
        if (big <= max) return b;
        float f = (float) max / big;
        return Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * f)),
                Math.max(1, Math.round(b.getHeight() * f)), true);
    }

    private static int sampleSize(int w, int h, int max) {
        int s = 1;
        while (Math.max(w, h) / (s * 2) >= max) s *= 2;
        return s;
    }

    @RequiresApi(28)
    private Bitmap decodeSource28(ImageDecoder.Source s, final int max) throws IOException {
        return ImageDecoder.decodeBitmap(s, (decoder, info, x) -> {
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            int w = info.getSize().getWidth();
            int h = info.getSize().getHeight();
            int big = Math.max(w, h);
            if (big > max) {
                float f = (float) max / big;
                decoder.setTargetSize(Math.max(1, Math.round(w * f)), Math.max(1, Math.round(h * f)));
            }
        });
    }

    private Bitmap decodeUri(Uri uri, int max) throws IOException {
        if (Build.VERSION.SDK_INT >= 28) {
            return decodeSource28(ImageDecoder.createSource(getContentResolver(), uri), max);
        }
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, o);
        }
        o.inSampleSize = sampleSize(o.outWidth, o.outHeight, max);
        o.inJustDecodeBounds = false;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            return BitmapFactory.decodeStream(in, null, o);
        }
    }

    private Bitmap decodeFile(File f, int max) throws IOException {
        if (Build.VERSION.SDK_INT >= 28) {
            return decodeSource28(ImageDecoder.createSource(f), max);
        }
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        o.inSampleSize = sampleSize(o.outWidth, o.outHeight, max);
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
    }

    private Bitmap videoThumb(File f) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            return ThumbnailUtils.createVideoThumbnail(f, new Size(256, 256), null);
        }
        return ThumbnailUtils.createVideoThumbnail(f.getAbsolutePath(), MediaStore.Images.Thumbnails.MINI_KIND);
    }

    private String makeThumb(String key) {
        try {
            Bitmap bmp = null;
            if (key.startsWith("m:")) {
                String[] p = key.split(":");
                if (p.length < 3) return null;
                String kind = p[1];
                long id = Long.parseLong(p[2]);
                Uri uri = ContentUris.withAppendedId(collection(kind), id);
                ContentResolver cr = getContentResolver();
                if (Build.VERSION.SDK_INT >= 29) {
                    bmp = cr.loadThumbnail(uri, new Size(256, 256), null);
                } else if ("photo".equals(kind)) {
                    bmp = MediaStore.Images.Thumbnails.getThumbnail(cr, id, MediaStore.Images.Thumbnails.MINI_KIND, null);
                } else if ("video".equals(kind)) {
                    bmp = MediaStore.Video.Thumbnails.getThumbnail(cr, id, MediaStore.Video.Thumbnails.MINI_KIND, null);
                }
            } else if (key.startsWith("v:")) {
                File f = findVaultFile(key.substring(2));
                if (f != null) {
                    String kind = kindOf(f.getName());
                    if ("photo".equals(kind)) bmp = decodeFile(f, 256);
                    else if ("video".equals(kind)) bmp = videoThumb(f);
                }
            }
            if (bmp == null) return null;
            return "data:image/jpeg;base64," + toBase64(shrink(bmp, 220), 70);
        } catch (Throwable t) {
            return null;
        }
    }

    /* ---------------- In-app player ---------------- */

    private void openPlayer(Uri uri, String kind, String title) {
        try {
            Intent i = new Intent(this, PlayerActivity.class);
            i.putExtra(PlayerActivity.EXTRA_URI, uri.toString());
            i.putExtra(PlayerActivity.EXTRA_KIND, kind);
            i.putExtra(PlayerActivity.EXTRA_TITLE, title);
            startActivity(i);
        } catch (Exception e) {
            js("window.toastMsg && window.toastMsg('Cannot open the player', true)");
        }
    }

    /* ---------------- Lock / restore flow ---------------- */

    private void startDelete(final List<LockItem> items) {
        runOnUiThread(() -> {
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    List<Uri> uris = new ArrayList<>();
                    for (LockItem it : items) uris.add(it.uri);
                    PendingIntent pi = MediaStore.createDeleteRequest(getContentResolver(), uris);
                    pendingLock = items;
                    deleteLauncher.launch(new IntentSenderRequest.Builder(pi.getIntentSender()).build());
                } catch (Exception e) {
                    for (LockItem it : items) it.file.delete();
                    js("window.onLockResult && window.onLockResult([])");
                }
                return;
            }
            // Android 9-10: direct delete (storage permission already granted).
            JSONArray ok = new JSONArray();
            for (LockItem it : items) {
                boolean deleted = false;
                try {
                    deleted = getContentResolver().delete(it.uri, null, null) > 0;
                } catch (Exception ignored) {
                }
                if (deleted) ok.put(it.vid);
                else it.file.delete();
            }
            js("window.onLockResult && window.onLockResult(" + ok + ")");
        });
    }

    private void finishLock(boolean deleted) {
        List<LockItem> items = pendingLock;
        pendingLock = null;
        if (items == null) return;
        JSONArray ok = new JSONArray();
        for (LockItem it : items) {
            if (deleted) ok.put(it.vid);
            else it.file.delete();
        }
        js("window.onLockResult && window.onLockResult(" + ok + ")");
    }

    private boolean exportToPublic(File f, String name, String kind, String rel) throws IOException {
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase() : "";
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (mime == null) {
            mime = "photo".equals(kind) ? "image/jpeg" : "video".equals(kind) ? "video/mp4"
                    : "audio".equals(kind) ? "audio/mpeg" : "application/octet-stream";
        }
        String defDir = "photo".equals(kind) ? Environment.DIRECTORY_PICTURES
                : "video".equals(kind) ? Environment.DIRECTORY_MOVIES
                : "audio".equals(kind) ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_DOWNLOADS;
        ContentResolver cr = getContentResolver();

        if (Build.VERSION.SDK_INT >= 29) {
            Uri coll = "video".equals(kind) ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : "audio".equals(kind) ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    : "photo".equals(kind) ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            String first = (rel != null && !rel.isEmpty() && !"other".equals(kind)) ? rel : defDir + "/Vaultix";
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, first);
            Uri u;
            try {
                u = cr.insert(coll, v);
            } catch (IllegalArgumentException e) {
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, defDir + "/Vaultix");
                u = cr.insert(coll, v);
            }
            if (u == null) return false;
            try (InputStream in = new FileInputStream(f); OutputStream os = cr.openOutputStream(u)) {
                if (os == null) throw new IOException("no output stream");
                copyStream(in, os);
            } catch (IOException e) {
                cr.delete(u, null, null);
                throw e;
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(u, done, null, null);
            return true;
        }

        // Android 9 and older
        File dir = new File(Environment.getExternalStoragePublicDirectory(defDir), "Vaultix");
        if (!dir.exists() && !dir.mkdirs()) return false;
        File dst = new File(dir, name);
        int n = 1;
        while (dst.exists() && n < 1000) {
            String base = dot > 0 ? name.substring(0, dot) : name;
            String suffix = dot > 0 ? name.substring(dot) : "";
            dst = new File(dir, base + " (" + n + ")" + suffix);
            n++;
        }
        try (InputStream in = new FileInputStream(f); FileOutputStream os = new FileOutputStream(dst)) {
            copyStream(in, os);
        }
        MediaScannerConnection.scanFile(this, new String[]{dst.getAbsolutePath()}, null, null);
        return true;
    }

    private void addPicked(List<Uri> uris) {
        JSONArray out = new JSONArray();
        ContentResolver cr = getContentResolver();
        for (Uri u : uris) {
            String name = "file";
            try (Cursor c = cr.query(u, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (ni >= 0 && c.getString(ni) != null) name = c.getString(ni);
                }
            } catch (Exception ignored) {
            }
            String vid = Long.toString(System.currentTimeMillis(), 36) + Integer.toString((int) (Math.random() * 46656), 36);
            File dst = new File(vaultDir(), safeName(vid, name));
            try (InputStream in = cr.openInputStream(u); FileOutputStream os = new FileOutputStream(dst)) {
                if (in == null) throw new IOException("no input stream");
                copyStream(in, os);
            } catch (Exception e) {
                dst.delete();
                continue;
            }
            boolean removed = false;
            try {
                removed = DocumentsContract.deleteDocument(cr, u);
            } catch (Exception ignored) {
            }
            try {
                JSONObject o = new JSONObject();
                o.put("id", vid);
                o.put("name", name);
                o.put("size", dst.length());
                o.put("kind", kindOf(name));
                o.put("removed", removed);
                out.put(o);
            } catch (Exception ignored) {
            }
        }
        js("window.onFilesAdded && window.onFilesAdded(" + out + ")");
    }

    /* ---------------- JavaScript bridge ---------------- */

    public class StorageBridge {

        @JavascriptInterface
        public void setVideoOrientation(boolean landscape) {
            runOnUiThread(() -> {
                if (landscape) {
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                } else {
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                }
            });
        }

        @JavascriptInterface
        public boolean hasMediaAccess() {
            return MainActivity.this.hasMediaAccess();
        }

        @JavascriptInterface
        public void requestMediaAccess() {
            runOnUiThread(() -> permLauncher.launch(mediaPermissions()));
        }

        @JavascriptInterface
        public void openAppSettings() {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception ignored) {
                }
            });
        }

        @JavascriptInterface
        public String getStorageJson() {
            try {
                StatFs stat = new StatFs(Environment.getExternalStorageDirectory().getPath());
                long total = stat.getTotalBytes();
                long free = stat.getAvailableBytes();
                long used = Math.max(0L, total - free);
                return "{\"total\":" + total + ",\"used\":" + used + ",\"free\":" + free + "}";
            } catch (Exception e) {
                return "{\"total\":0,\"used\":0,\"free\":0}";
            }
        }

        @JavascriptInterface
        public String listMedia(String cat, int offset, int limit) {
            JSONArray arr = new JSONArray();
            if (!MainActivity.this.hasMediaAccess()) return "[]";
            int need = offset + limit;
            List<JSONObject> all = new ArrayList<>();
            if ("all".equals(cat) || "photo".equals(cat)) queryKind("photo", need, all);
            if ("all".equals(cat) || "video".equals(cat)) queryKind("video", need, all);
            if ("all".equals(cat) || "audio".equals(cat)) queryKind("audio", need, all);
            Collections.sort(all, (a, b) -> Long.compare(b.optLong("t"), a.optLong("t")));
            for (int i = offset; i < Math.min(all.size(), need); i++) arr.put(all.get(i));
            return arr.toString();
        }

        private void queryKind(String kind, int max, List<JSONObject> out) {
            List<String> cols = new ArrayList<>(Arrays.asList(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED));
            boolean hasDur = !"photo".equals(kind);
            if (hasDur) cols.add("duration");
            boolean hasRel = Build.VERSION.SDK_INT >= 29;
            if (hasRel) cols.add(MediaStore.MediaColumns.RELATIVE_PATH);
            try (Cursor c = getContentResolver().query(collection(kind), cols.toArray(new String[0]),
                    MediaStore.MediaColumns.SIZE + ">0", null, MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
                if (c == null) return;
                int n = 0;
                while (n < max && c.moveToNext()) {
                    JSONObject o = new JSONObject();
                    o.put("k", kind);
                    o.put("id", c.getLong(0));
                    o.put("n", c.getString(1));
                    o.put("s", c.getLong(2));
                    o.put("t", c.getLong(3));
                    int idx = 4;
                    if (hasDur) o.put("d", c.getLong(idx++));
                    if (hasRel) o.put("r", c.getString(idx));
                    out.add(o);
                    n++;
                }
            } catch (Exception ignored) {
            }
        }

        @JavascriptInterface
        public void requestThumb(final String key) {
            io.execute(() -> {
                String data = makeThumb(key);
                if (data != null) {
                    js("window.onThumb && window.onThumb(" + JSONObject.quote(key) + "," + JSONObject.quote(data) + ")");
                }
            });
        }

        @JavascriptInterface
        public String readPhotoBase64(long id) {
            try {
                Bitmap b = decodeUri(ContentUris.withAppendedId(collection("photo"), id), 1600);
                return b == null ? "" : toBase64(b, 85);
            } catch (Throwable t) {
                return "";
            }
        }

        // Plays a video/audio from the phone gallery inside Vaultix.
        @JavascriptInterface
        public void playMedia(final String kind, final long id, final String name) {
            runOnUiThread(() -> openPlayer(ContentUris.withAppendedId(collection(kind), id), kind, name));
        }

        // Plays a video/audio stored in the vault inside Vaultix.
        @JavascriptInterface
        public void playVault(final String vid, final String kind, final String name) {
            final File f = findVaultFile(vid);
            if (f == null) {
                js("window.toastMsg && window.toastMsg('File not found', true)");
                return;
            }
            runOnUiThread(() -> openPlayer(Uri.fromFile(f), kind, name));
        }

        @JavascriptInterface
        public void lockMedia(final String itemsJson) {
            if (pendingLock != null) {
                js("window.onLockResult && window.onLockResult([])");
                return;
            }
            io.execute(() -> {
                List<LockItem> copied = new ArrayList<>();
                try {
                    JSONArray arr = new JSONArray(itemsJson);
                    File dir = vaultDir();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        String kind = o.getString("k");
                        long id = o.getLong("id");
                        String vid = o.getString("vid");
                        String name = o.getString("n");
                        Uri uri = ContentUris.withAppendedId(collection(kind), id);
                        File dst = new File(dir, safeName(vid, name));
                        try (InputStream in = getContentResolver().openInputStream(uri);
                             FileOutputStream os = new FileOutputStream(dst)) {
                            if (in == null) throw new IOException("no input stream");
                            copyStream(in, os);
                        } catch (Exception e) {
                            dst.delete();
                            continue;
                        }
                        copied.add(new LockItem(vid, uri, dst));
                    }
                } catch (Exception ignored) {
                }
                if (copied.isEmpty()) {
                    js("window.onLockResult && window.onLockResult([])");
                    return;
                }
                startDelete(copied);
            });
        }

        @JavascriptInterface
        public void pickFiles() {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    pickLauncher.launch(i);
                } catch (Exception e) {
                    js("window.onFilesAdded && window.onFilesAdded([])");
                }
            });
        }

        @JavascriptInterface
        public String readVaultPhotoBase64(String vid) {
            try {
                File f = findVaultFile(vid);
                if (f == null) return "";
                Bitmap b = decodeFile(f, 1600);
                return b == null ? "" : toBase64(b, 85);
            } catch (Throwable t) {
                return "";
            }
        }

        @JavascriptInterface
        public void restoreMedia(final String vid, final String name, final String kind, final String rel) {
            io.execute(() -> {
                boolean ok = false;
                File f = findVaultFile(vid);
                if (f != null) {
                    try {
                        ok = exportToPublic(f, name, kind, rel);
                    } catch (Exception ignored) {
                    }
                    if (ok) f.delete();
                }
                js("window.onRestoreResult && window.onRestoreResult(" + JSONObject.quote(vid) + "," + ok + ")");
            });
        }

        @JavascriptInterface
        public boolean deleteVaultFile(String vid) {
            File f = findVaultFile(vid);
            return f == null || f.delete();
        }
    }
}
