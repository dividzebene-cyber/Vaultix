package com.vaultix.app;

import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;
import androidx.appcompat.app.AppCompatActivity;
import java.util.ArrayList;

/**
 * Plays video and audio inside Vaultix (no other app is opened).
 * - Controls: play/pause, seek bar, prev/next playlist items, built-in MediaController
 * - Speed button: 0.5x, 1x, 1.5x, 2x, 3x
 * - Video: Fit/Fill button (auto-fills on video open), pinch to zoom, drag when zoomed, double-tap Fit/Fill
 * - Rotate button toggles sensor landscape/portrait; system bars are hidden (full screen)
 */
public class PlayerActivity extends AppCompatActivity {

    public static final String EXTRA_URI = "uri";
    public static final String EXTRA_KIND = "kind";
    public static final String EXTRA_TITLE = "title";

    // Optional playlist extras for switching between videos/audio inside Vaultix.
    public static final String EXTRA_URIS = "uris";
    public static final String EXTRA_KINDS = "kinds";
    public static final String EXTRA_TITLES = "titles";
    public static final String EXTRA_INDEX = "index";

    private static final float[] SPEEDS = {0.5f, 1f, 1.5f, 2f, 3f};
    private static final String[] SPEED_LABELS = {"0.5x", "1x", "1.5x", "2x", "3x"};

    private FrameLayout root;
    private VideoView video;
    private TextView audioLabel;
    private MediaController controller;
    private MediaPlayer player;

    private TextView speedBtn;
    private TextView zoomBtn;
    private TextView prevBtn;
    private TextView nextBtn;

    private ArrayList<String> playlistUris = new ArrayList<>();
    private ArrayList<String> playlistKinds = new ArrayList<>();
    private ArrayList<String> playlistTitles = new ArrayList<>();
    private int currentIndex = 0;

    private boolean isAudio;
    private boolean autoFillApplied = false;
    private boolean manualOrientationLock = false;

    private int speedIdx = 1;
    private int resumePos = 0;
    private boolean wasPlaying = false;

    private float zoom = 1f;
    private float panX = 0f;
    private float panY = 0f;
    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Same protection as the main screen: no screenshots, no preview in recent apps.
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        initPlaylistFromIntent();
        if (playlistUris.isEmpty()) {
            finish();
            return;
        }

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        video = new VideoView(this);
        root.addView(video, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        audioLabel = new TextView(this);
        audioLabel.setTextColor(Color.WHITE);
        audioLabel.setTextSize(18);
        audioLabel.setGravity(Gravity.CENTER);
        audioLabel.setPadding(48, 48, 48, 48);
        audioLabel.setVisibility(View.GONE);
        root.addView(audioLabel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Close button (top left)
        TextView close = chip("\u2715");
        close.setOnClickListener(v -> finish());
        FrameLayout.LayoutParams closeLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        closeLp.setMargins(24, 36, 0, 0);
        root.addView(close, closeLp);

        // Speed / zoom / rotate buttons (top right)
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);

        speedBtn = chip(SPEED_LABELS[speedIdx]);
        speedBtn.setOnClickListener(v -> {
            speedIdx = (speedIdx + 1) % SPEEDS.length;
            applySpeed();
        });
        bar.addView(speedBtn);

        zoomBtn = chip("Fill");
        zoomBtn.setOnClickListener(v -> toggleFill());
        bar.addView(zoomBtn);

        TextView rotate = chip("\u27F3");
        rotate.setOnClickListener(v -> rotateScreen());
        bar.addView(rotate);

        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        barLp.setMargins(0, 36, 24, 0);
        root.addView(bar, barLp);

        // Previous / Next playlist switcher (bottom center-ish above controller)
        LinearLayout navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setGravity(Gravity.CENTER);

        prevBtn = chip("\u23EE Prev");
        prevBtn.setOnClickListener(v -> switchTrack(-1));
        navBar.addView(prevBtn);

        nextBtn = chip("Next \u23ED");
        nextBtn.setOnClickListener(v -> switchTrack(1));
        navBar.addView(nextBtn);

        FrameLayout.LayoutParams navLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        navLp.setMargins(0, 0, 0, 170);
        root.addView(navBar, navLp);

        setContentView(root);

        controller = new MediaController(this);
        controller.setAnchorView(root);
        video.setMediaController(controller);

        setupZoomGestures();
        setupVideoCallbacks();
        loadCurrentTrack(0, true);
        updateNavButtons();
        hideSystemBars();
    }

    private void initPlaylistFromIntent() {
        ArrayList<String> uris = getIntent().getStringArrayListExtra(EXTRA_URIS);
        ArrayList<String> kinds = getIntent().getStringArrayListExtra(EXTRA_KINDS);
        ArrayList<String> titles = getIntent().getStringArrayListExtra(EXTRA_TITLES);

        if (uris != null && !uris.isEmpty()) {
            playlistUris.addAll(uris);
            for (int i = 0; i < playlistUris.size(); i++) {
                String k = (kinds != null && i < kinds.size()) ? kinds.get(i) : "video";
                String t = (titles != null && i < titles.size()) ? titles.get(i) : "";
                playlistKinds.add(k);
                playlistTitles.add(t);
            }
            currentIndex = Math.max(0, Math.min(playlistUris.size() - 1, getIntent().getIntExtra(EXTRA_INDEX, 0)));
            return;
        }

        String singleUri = getIntent().getStringExtra(EXTRA_URI);
        if (singleUri != null) {
            playlistUris.add(singleUri);
            playlistKinds.add(getIntent().getStringExtra(EXTRA_KIND));
            playlistTitles.add(getIntent().getStringExtra(EXTRA_TITLE));
            currentIndex = 0;
        }
    }

    private void loadCurrentTrack(int seekToMs, boolean autoStart) {
        String uriText = playlistUris.get(currentIndex);
        String kind = playlistKinds.get(currentIndex);
        String title = playlistTitles.get(currentIndex);

        isAudio = "audio".equals(kind);
        autoFillApplied = false;
        player = null;
        resetZoomState();

        if (isAudio) {
            audioLabel.setText("\uD83C\uDFB5\n" + (title == null ? "" : title));
            audioLabel.setVisibility(View.VISIBLE);
            zoomBtn.setVisibility(View.GONE);
            if (!manualOrientationLock) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            }
        } else {
            audioLabel.setVisibility(View.GONE);
            zoomBtn.setVisibility(View.VISIBLE);
            if (!manualOrientationLock) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR);
            }
        }

        resumePos = seekToMs;
        wasPlaying = autoStart;
        video.setVideoURI(Uri.parse(uriText));
        updateNavButtons();
    }

    private void switchTrack(int delta) {
        if (playlistUris.size() <= 1) return;
        int next = currentIndex + delta;
        if (next < 0 || next >= playlistUris.size()) {
            Toast.makeText(this, delta < 0 ? "First file" : "Last file", Toast.LENGTH_SHORT).show();
            return;
        }
        currentIndex = next;
        loadCurrentTrack(0, true);
    }

    private void updateNavButtons() {
        boolean hasMany = playlistUris.size() > 1;
        int vis = hasMany ? View.VISIBLE : View.GONE;
        prevBtn.setVisibility(vis);
        nextBtn.setVisibility(vis);
        prevBtn.setAlpha(currentIndex > 0 ? 1f : 0.4f);
        nextBtn.setAlpha(currentIndex < playlistUris.size() - 1 ? 1f : 0.4f);
    }

    private void setupVideoCallbacks() {
        video.setOnPreparedListener(mp -> {
            player = mp;
            if (resumePos > 0) {
                video.seekTo(resumePos);
                resumePos = 0;
            }
            if (wasPlaying) video.start();
            if (speedIdx != 1) applySpeed();

            if (isAudio) {
                controller.show(0);
            } else {
                video.post(() -> {
                    if (!autoFillApplied) {
                        autoFillApplied = true;
                        float fill = computeFill();
                        if (fill > 1.05f) {
                            zoom = fill;
                            panX = 0f;
                            panY = 0f;
                            applyZoom();
                        }
                    }
                });
            }
        });

        video.setOnCompletionListener(mp -> {
            if (playlistUris.size() > 1 && currentIndex < playlistUris.size() - 1) {
                switchTrack(1);
            }
        });

        video.setOnErrorListener((mp, what, extra) -> {
            Toast.makeText(this, "Cannot play this file", Toast.LENGTH_LONG).show();
            if (playlistUris.size() > 1 && currentIndex < playlistUris.size() - 1) {
                switchTrack(1);
            } else {
                finish();
            }
            return true;
        });
    }

    /* ---------- Small helpers ---------- */

    private TextView chip(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(15);
        t.setPadding(28, 18, 28, 18);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x88000000);
        bg.setCornerRadius(24f);
        t.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(6, 0, 6, 0);
        t.setLayoutParams(lp);
        return t;
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    private void rotateScreen() {
        manualOrientationLock = true;
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        setRequestedOrientation(landscape
                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    /* ---------- Speed ---------- */

    private void applySpeed() {
        speedBtn.setText(SPEED_LABELS[speedIdx]);
        if (player == null) return;
        if (Build.VERSION.SDK_INT < 23) {
            Toast.makeText(this, "Speed control needs Android 6 or newer", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            boolean playing = video.isPlaying();
            PlaybackParams params = new PlaybackParams();
            params.setSpeed(SPEEDS[speedIdx]);
            player.setPlaybackParams(params);
            if (!playing) video.pause();
        } catch (Exception e) {
            Toast.makeText(this, "This speed is not supported on this phone", Toast.LENGTH_LONG).show();
            speedIdx = 1;
            speedBtn.setText(SPEED_LABELS[speedIdx]);
        }
    }

    /* ---------- Video zoom (Fit / Fill / pinch) ---------- */

    private void resetZoomState() {
        zoom = 1f;
        panX = 0f;
        panY = 0f;
        if (video != null) {
            video.setScaleX(1f);
            video.setScaleY(1f);
            video.setTranslationX(0f);
            video.setTranslationY(0f);
        }
        if (zoomBtn != null) zoomBtn.setText("Fit");
    }

    private void setupZoomGestures() {
        scaleDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                if (isAudio) return false;
                zoom = Math.max(1f, Math.min(6f, zoom * d.getScaleFactor()));
                applyZoom();
                return true;
            }
        });
        gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                if (isAudio || zoom <= 1f || scaleDetector.isInProgress()) return false;
                panX -= dx;
                panY -= dy;
                applyZoom();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (isAudio) return false;
                toggleFill();
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (controller.isShowing()) controller.hide();
                else controller.show(4000);
                return true;
            }
        });
        video.setOnTouchListener((v, e) -> {
            if (isAudio) return false;
            scaleDetector.onTouchEvent(e);
            gestureDetector.onTouchEvent(e);
            return true;
        });
    }

    private float computeFill() {
        if (player == null || video.getWidth() == 0 || video.getHeight() == 0) return 1f;
        float vw = player.getVideoWidth();
        float vh = player.getVideoHeight();
        if (vw <= 0 || vh <= 0) return 1f;
        float w = video.getWidth();
        float h = video.getHeight();
        float aspect = vw / vh;
        float dispW;
        float dispH;
        if (w / h > aspect) {
            dispH = h;
            dispW = h * aspect;
        } else {
            dispW = w;
            dispH = w / aspect;
        }
        return Math.max(w / dispW, h / dispH);
    }

    private void toggleFill() {
        if (zoom > 1.01f) {
            zoom = 1f;
        } else {
            zoom = Math.max(1f, computeFill());
        }
        panX = 0f;
        panY = 0f;
        applyZoom();
    }

    private void applyZoom() {
        if (video == null) return;
        float w = video.getWidth();
        float h = video.getHeight();
        float maxX = Math.max(0f, (w * zoom - w) / 2f);
        float maxY = Math.max(0f, (h * zoom - h) / 2f);
        panX = Math.max(-maxX, Math.min(maxX, panX));
        panY = Math.max(-maxY, Math.min(maxY, panY));
        if (zoom <= 1f) {
            panX = 0f;
            panY = 0f;
        }
        video.setScaleX(zoom);
        video.setScaleY(zoom);
        video.setTranslationX(panX);
        video.setTranslationY(panY);
        if (zoomBtn != null) {
            float fill = computeFill();
            if (zoom <= 1.01f) zoomBtn.setText("Fit");
            else if (Math.abs(zoom - fill) < 0.03f) zoomBtn.setText("Fill");
            else zoomBtn.setText("Zoom");
        }
    }

    /* ---------- Lifecycle ---------- */

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        resetZoomState();
        if (video != null && !isAudio) {
            video.post(() -> {
                float fill = computeFill();
                if (fill > 1.05f) {
                    zoom = fill;
                    applyZoom();
                }
            });
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (video != null) {
            wasPlaying = video.isPlaying();
            resumePos = video.getCurrentPosition();
            video.pause();
        }
        if (controller != null) controller.hide();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (video != null && resumePos > 0) {
            video.seekTo(resumePos);
            if (wasPlaying) video.start();
        }
        hideSystemBars();
    }

    @Override
    protected void onDestroy() {
        if (controller != null) controller.hide();
        if (video != null) video.stopPlayback();
        super.onDestroy();
    }
}
