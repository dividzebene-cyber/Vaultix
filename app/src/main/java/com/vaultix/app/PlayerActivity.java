package com.vaultix.app;

import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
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

/**
 * Plays video and audio inside Vaultix (no other app is opened).
 * - Controls: play/pause, seek bar, rewind/forward (built-in MediaController)
 * - Speed button: 0.5x, 1x, 1.5x, 2x, 3x
 * - Video: Fit/Fill button, pinch to zoom, drag when zoomed, double-tap Fit/Fill
 * - Rotate button forces landscape/portrait; system bars are hidden (full screen)
 */
public class PlayerActivity extends AppCompatActivity {

    public static final String EXTRA_URI = "uri";
    public static final String EXTRA_KIND = "kind";
    public static final String EXTRA_TITLE = "title";

    private static final float[] SPEEDS = {0.5f, 1f, 1.5f, 2f, 3f};
    private static final String[] SPEED_LABELS = {"0.5x", "1x", "1.5x", "2x", "3x"};

    private VideoView video;
    private MediaController controller;
    private MediaPlayer player;
    private TextView speedBtn;
    private TextView zoomBtn;
    private boolean isAudio;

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

        String uriText = getIntent().getStringExtra(EXTRA_URI);
        String kind = getIntent().getStringExtra(EXTRA_KIND);
        String title = getIntent().getStringExtra(EXTRA_TITLE);
        if (uriText == null) {
            finish();
            return;
        }
        isAudio = "audio".equals(kind);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        video = new VideoView(this);
        root.addView(video, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        if (isAudio) {
            TextView label = new TextView(this);
            label.setText("\uD83C\uDFB5\n" + (title == null ? "" : title));
            label.setTextColor(Color.WHITE);
            label.setTextSize(18);
            label.setGravity(Gravity.CENTER);
            label.setPadding(48, 48, 48, 48);
            root.addView(label, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        }

        // Close button (top left)
        TextView close = chip("\u2715");
        close.setOnClickListener(v -> finish());
        root.addView(close, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START));

        // Speed / zoom / rotate buttons (top right)
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);

        speedBtn = chip(SPEED_LABELS[speedIdx]);
        speedBtn.setOnClickListener(v -> {
            speedIdx = (speedIdx + 1) % SPEEDS.length;
            applySpeed();
        });
        bar.addView(speedBtn);

        if (!isAudio) {
            zoomBtn = chip("Fit");
            zoomBtn.setOnClickListener(v -> toggleFill());
            bar.addView(zoomBtn);
        }

        TextView rotate = chip("\u27F3");
        rotate.setOnClickListener(v -> rotateScreen());
        bar.addView(rotate);

        root.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END));

        setContentView(root);

        controller = new MediaController(this);
        video.setMediaController(controller);

        if (!isAudio) setupZoomGestures();

        video.setOnPreparedListener(mp -> {
            player = mp;
            video.start();
            if (speedIdx != 1) applySpeed();
            if (isAudio) controller.show(0); // audio: keep the controls always visible
        });
        video.setOnErrorListener((mp, what, extra) -> {
            Toast.makeText(this, "Cannot play this file", Toast.LENGTH_LONG).show();
            finish();
            return true;
        });

        video.setVideoURI(Uri.parse(uriText));
    }

    /* ---------- Small helpers ---------- */

    private TextView chip(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(16);
        t.setPadding(32, 24, 32, 24);
        t.setBackgroundColor(0x66000000);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 8, 0);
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
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        setRequestedOrientation(landscape
                ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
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
            if (!playing) video.pause(); // setPlaybackParams can start playback by itself
        } catch (Exception e) {
            Toast.makeText(this, "This speed is not supported on this phone", Toast.LENGTH_LONG).show();
            speedIdx = 1;
            speedBtn.setText(SPEED_LABELS[speedIdx]);
        }
    }

    /* ---------- Video zoom (Fit / Fill / pinch) ---------- */

    private void setupZoomGestures() {
        scaleDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                zoom = Math.max(1f, Math.min(6f, zoom * d.getScaleFactor()));
                applyZoom();
                return true;
            }
        });
        gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                if (zoom <= 1f || scaleDetector.isInProgress()) return false;
                panX -= dx;
                panY -= dy;
                applyZoom();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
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
            scaleDetector.onTouchEvent(e);
            gestureDetector.onTouchEvent(e);
            return true;
        });
    }

    // The zoom level at which the video fills the whole screen (edges cropped).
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
        zoom = 1f;
        panX = 0f;
        panY = 0f;
        if (video != null) video.post(this::applyZoom);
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
    }

    @Override
    protected void onDestroy() {
        if (video != null) video.stopPlayback();
        super.onDestroy();
    }
}
