package com.fc.freer.work;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.VideoView;

import androidx.activity.OnBackPressedCallback;
import androidx.core.content.FileProvider;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.fc.fc_ajdk.data.feipData.Work;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.freer.BaseCryptoActivity;
import com.fc.freer.R;
import com.fc.freer.data.DataSyncManager;
import com.fc.freer.manager.TokenLogoManager;
import com.fc.freer.manager.WorkManager;
import com.fc.freer.ui.DownloadProgressDialog;
import com.fc.freer.ui.ZoomImageView;
import com.fc.freer.utils.ToastUtils;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

/**
 * One work's content on a page of its own: an Image's picture, a Video or a Sound (playing,
 * a Sound over its cover), a Text's body, or a Text's, Sound's or Video's cover. Opening it is the request to download: a card's
 * thumbnail and the detail page's open icons lead here, and nothing else fetches these bytes
 * unasked. The bytes are kept only when they hash to the did; the download shows its progress.
 * A picture or a video can fill the whole screen (the corner button, or a tap on a picture);
 * a picture can be pinched and dragged.
 */
public class WorkViewerActivity extends BaseCryptoActivity {
    /** The work, as JSON. */
    public static final String EXTRA_WORK = WorkDetailActivity.EXTRA_WORK;
    /** Set to the work's cover (an Image id) to show that picture instead of the work. */
    public static final String EXTRA_COVER = "cover";

    /** Larger texts are opened in another app rather than drawn in a TextView. */
    private static final long MAX_INLINE_TEXT = 1L << 20;

    private WorkKind kind;
    private Work work;
    private String coverId;
    private File shown;
    private boolean loading;
    private boolean fullScreen;
    /** A Sound's player and its controls; null for every other kind. */
    private MediaPlayer soundPlayer;
    private MediaController soundControls;
    /** Leaves full screen before Back leaves the page. */
    private final OnBackPressedCallback leaveFullScreen = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            setFullScreen(false);
        }
    };

    /** Opens {@code work}'s own content. */
    public static void open(Context context, WorkKind kind, Work work) {
        context.startActivity(intent(context, kind, work));
    }

    /** The intent that opens {@code work}'s own content. */
    public static Intent intent(Context context, WorkKind kind, Work work) {
        return new Intent(context, WorkViewerActivity.class)
                .putExtra(WorkKind.EXTRA, kind.name())
                .putExtra(EXTRA_WORK, JsonUtils.toJson(work));
    }

    /** Opens the picture {@code work} names as its cover. */
    public static void openCover(Context context, WorkKind kind, Work work) {
        context.startActivity(new Intent(context, WorkViewerActivity.class)
                .putExtra(WorkKind.EXTRA, kind.name())
                .putExtra(EXTRA_WORK, JsonUtils.toJson(work))
                .putExtra(EXTRA_COVER, work.getCover()));
    }

    public static boolean validDid(String did) {
        return did != null && did.toLowerCase(Locale.ROOT).matches("[0-9a-f]{64}");
    }

    @Override
    protected int getLayoutId() {
        return R.layout.activity_work_viewer;
    }

    @Override
    protected String getActivityTitle() {
        String json = getIntent().getStringExtra(EXTRA_WORK);
        Work w = json == null ? null : JsonUtils.fromJson(json, Work.class);
        if (getIntent().getStringExtra(EXTRA_COVER) != null) return getString(R.string.work_field_cover);
        if (w != null && w.getTitle() != null && !w.getTitle().isEmpty()) return w.getTitle();
        return getString(WorkKind.from(getIntent().getStringExtra(WorkKind.EXTRA)).menuLabel);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        kind = WorkKind.from(getIntent().getStringExtra(WorkKind.EXTRA));
        String json = getIntent().getStringExtra(EXTRA_WORK);
        work = json == null ? null : JsonUtils.fromJson(json, Work.class);
        coverId = getIntent().getStringExtra(EXTRA_COVER);
        super.onCreate(savedInstanceState);
        if (isSessionRedirected()) return;
        if (work == null) {
            finish();
            return;
        }
        load();
    }

    @Override
    protected void initializeViews() {
        // Filled by load().
    }

    @Override
    protected void setupButtons() {
        findViewById(R.id.back_button).setOnClickListener(v -> finish());
        findViewById(R.id.viewer_retry).setOnClickListener(v -> load());
        findViewById(R.id.viewer_open_with).setOnClickListener(v -> openElsewhere());
        findViewById(R.id.viewer_fullscreen).setOnClickListener(v -> setFullScreen(!fullScreen));
        ((ZoomImageView) findViewById(R.id.viewer_picture)).setOnTapListener(() -> setFullScreen(!fullScreen));
        getOnBackPressedDispatcher().addCallback(this, leaveFullScreen);
    }

    @Override
    protected void handleQrScanResult(int requestCode, String qrContent) {
        // No scan fields here.
    }

    @Override
    protected void onPause() {
        super.onPause();
        VideoView video = findViewById(R.id.viewer_video);
        if (video != null && video.isPlaying()) video.pause();
        if (soundPlayer != null && soundPlayer.isPlaying()) soundPlayer.pause();
    }

    @Override
    protected void onDestroy() {
        if (soundControls != null) soundControls.hide();
        if (soundPlayer != null) {
            soundPlayer.release();
            soundPlayer = null;
        }
        super.onDestroy();
    }

    private boolean showsPicture() {
        return coverId != null || kind == WorkKind.IMAGE;
    }

    private void load() {
        if (loading) return;
        if (coverId == null && !validDid(work.getDid())) {
            failed(getString(R.string.image_no_did), false);
            return;
        }
        loading = true;
        findViewById(R.id.viewer_retry).setVisibility(View.GONE);
        status(getString(showsPicture() ? R.string.image_fetching : kind.fetching));
        ProgressBar bar = findViewById(R.id.viewer_progress);
        bar.setIndeterminate(true);
        bar.setVisibility(View.VISIBLE);
        Progress progress = new Progress();
        if (showsPicture()) loadPicture(progress);
        else loadBody(progress);
    }

    private void loadPicture(Progress progress) {
        int size = Math.max(getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels);
        TokenLogoManager logos = TokenLogoManager.getInstance(this);
        TokenLogoManager.Callback done = bitmap -> {
            loading = false;
            progress.stop();
            if (isFinishing() || isDestroyed()) return;
            if (bitmap == null) {
                failed(getString(R.string.image_not_verified), true);
                return;
            }
            ready();
            dark(true);
            ZoomImageView picture = findViewById(R.id.viewer_picture);
            picture.setImageBitmap(bitmap);
            picture.setVisibility(View.VISIBLE);
            findViewById(R.id.viewer_fullscreen).setVisibility(View.VISIBLE);
            if (coverId == null) {
                shown = logos.pictureFile(work.getDid());
                findViewById(R.id.viewer_open_with).setVisibility(shown != null ? View.VISIBLE : View.GONE);
            }
        };
        if (coverId != null) logos.loadCover(coverId, size, true, progress, done);
        else logos.loadImage(work, size, true, progress, done);
    }

    private void loadBody(Progress progress) {
        Work requested = work;
        fetchCover();
        new Thread(() -> {
            File file = WorkManager.fetch(this, kind, requested, progress);
            String inline = kind == WorkKind.TEXT && file != null ? inlineText(file, requested.getFormat()) : null;
            runOnUiThread(() -> {
                loading = false;
                progress.stop();
                if (isFinishing() || isDestroyed()) return;
                if (file == null) {
                    failed(getString(R.string.image_not_verified), true);
                    return;
                }
                shown = file;
                ready();
                findViewById(R.id.viewer_open_with).setVisibility(View.VISIBLE);
                if (kind == WorkKind.TEXT) {
                    if (inline != null) {
                        ((TextView) findViewById(R.id.viewer_text)).setText(inline);
                        findViewById(R.id.viewer_text_scroll).setVisibility(View.VISIBLE);
                    } else {
                        showState(getString(R.string.text_open_elsewhere));
                    }
                } else if (kind == WorkKind.SOUND) {
                    playSound(file);
                } else {
                    play(file);
                }
            });
        }).start();
    }

    /**
     * Playing a Video (or reading a Text) fetches its cover too, so the list's card shows the
     * cover from then on: the sign that the work is on this phone.
     */
    private void fetchCover() {
        String cover = work.getCover();
        if (cover == null || cover.equals(work.getId())) return;
        int size = (int) (56 * getResources().getDisplayMetrics().density);
        TokenLogoManager.getInstance(getApplicationContext()).loadCover(cover, size, true, bitmap -> { });
    }

    private void play(File file) {
        dark(true);
        VideoView video = findViewById(R.id.viewer_video);
        MediaController controller = new MediaController(this);
        controller.setAnchorView(video);
        video.setMediaController(controller);
        video.setVideoURI(Uri.fromFile(file));
        video.setOnPreparedListener(player -> controller.show(3000));
        video.setOnErrorListener((player, what, extra) -> {
            video.setVisibility(View.GONE);
            setFullScreen(false);
            findViewById(R.id.viewer_fullscreen).setVisibility(View.GONE);
            dark(false);
            showState(getString(R.string.video_cannot_play));
            return true;
        });
        video.setVisibility(View.VISIBLE);
        // Above the player's controls, which run along the bottom.
        View toggle = findViewById(R.id.viewer_fullscreen);
        android.widget.FrameLayout.LayoutParams lp =
                (android.widget.FrameLayout.LayoutParams) toggle.getLayoutParams();
        lp.bottomMargin = (int) (80 * getResources().getDisplayMetrics().density);
        toggle.setLayoutParams(lp);
        toggle.setVisibility(View.VISIBLE);
        video.start();
    }

    /**
     * A Sound plays over its cover (or a note, when it has none), with the player's controls
     * held up until the page closes; a tap on the picture brings them back after Back hid them.
     */
    private void playSound(File file) {
        dark(true);
        ImageView art = findViewById(R.id.viewer_sound_art);
        art.setVisibility(View.VISIBLE);
        art.setOnClickListener(v -> {
            if (soundControls != null) soundControls.show(0);
        });
        String cover = work.getCover();
        if (validDid(cover) && !cover.equals(work.getId())) {
            int size = Math.max(getResources().getDisplayMetrics().widthPixels,
                    getResources().getDisplayMetrics().heightPixels);
            TokenLogoManager.getInstance(this).loadCover(cover, size, true, bitmap -> {
                if (bitmap == null || isFinishing() || isDestroyed()) return;
                art.setPadding(0, 0, 0, 0);
                art.setImageBitmap(bitmap);
            });
        }

        MediaPlayer player = new MediaPlayer();
        soundPlayer = player;
        MediaController controls = new MediaController(this);
        soundControls = controls;
        controls.setAnchorView(findViewById(R.id.viewer_stage));
        controls.setMediaPlayer(new MediaController.MediaPlayerControl() {
            @Override public void start() { if (soundPlayer != null) soundPlayer.start(); }
            @Override public void pause() { if (soundPlayer != null) soundPlayer.pause(); }
            @Override public int getDuration() { return soundPlayer != null ? soundPlayer.getDuration() : 0; }
            @Override public int getCurrentPosition() { return soundPlayer != null ? soundPlayer.getCurrentPosition() : 0; }
            @Override public void seekTo(int pos) { if (soundPlayer != null) soundPlayer.seekTo(pos); }
            @Override public boolean isPlaying() { return soundPlayer != null && soundPlayer.isPlaying(); }
            @Override public int getBufferPercentage() { return 100; }
            @Override public boolean canPause() { return true; }
            @Override public boolean canSeekBackward() { return true; }
            @Override public boolean canSeekForward() { return true; }
            @Override public int getAudioSessionId() { return soundPlayer != null ? soundPlayer.getAudioSessionId() : 0; }
        });
        player.setOnPreparedListener(mp -> {
            if (isFinishing() || isDestroyed()) return;
            mp.start();
            controls.show(0);
        });
        player.setOnCompletionListener(mp -> controls.show(0));
        player.setOnErrorListener((mp, what, extra) -> {
            controls.hide();
            art.setVisibility(View.GONE);
            dark(false);
            showState(getString(R.string.sound_cannot_play));
            return true;
        });
        try {
            player.setDataSource(file.getAbsolutePath());
            player.prepareAsync();
        } catch (Exception e) {
            art.setVisibility(View.GONE);
            dark(false);
            showState(getString(R.string.sound_cannot_play));
        }
    }

    /**
     * Full screen: the toolbar, the button row and the system bars go away and the picture or
     * video takes all of the screen; a swipe from an edge shows the system bars for a moment.
     */
    private void setFullScreen(boolean on) {
        if (fullScreen == on) return;
        fullScreen = on;
        leaveFullScreen.setEnabled(on);
        int bars = on ? View.GONE : View.VISIBLE;
        View toolbar = findViewById(R.id.toolbar);
        if (toolbar != null) toolbar.setVisibility(bars);
        findViewById(R.id.viewer_bar).setVisibility(bars);
        WindowInsetsControllerCompat insets =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (on) {
            insets.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            insets.hide(WindowInsetsCompat.Type.systemBars());
        } else {
            insets.show(WindowInsetsCompat.Type.systemBars());
        }
        ImageButton toggle = findViewById(R.id.viewer_fullscreen);
        toggle.setImageResource(on ? R.drawable.ic_fullscreen_exit : R.drawable.ic_fullscreen);
        toggle.setContentDescription(getString(on ? R.string.viewer_exit_full_screen : R.string.viewer_full_screen));
    }

    /** Pictures and videos on black; text and messages on the page's own colour. */
    private void dark(boolean on) {
        View stage = findViewById(R.id.viewer_stage);
        if (on) stage.setBackgroundColor(Color.BLACK);
        else stage.setBackground(null);
    }

    private void status(String text) {
        View state = findViewById(R.id.viewer_state);
        state.setVisibility(View.VISIBLE);
        ((TextView) findViewById(R.id.viewer_status)).setText(text);
        findViewById(R.id.viewer_progress_detail).setVisibility(View.GONE);
    }

    /** The download is over: hide the bar and the status line. */
    private void ready() {
        findViewById(R.id.viewer_state).setVisibility(View.GONE);
        findViewById(R.id.viewer_progress).setVisibility(View.GONE);
        findViewById(R.id.viewer_progress_detail).setVisibility(View.GONE);
    }

    /** A message where the content would be, with no bar. */
    private void showState(String text) {
        status(text);
        findViewById(R.id.viewer_progress).setVisibility(View.GONE);
    }

    private void failed(String text, boolean retry) {
        showState(text);
        findViewById(R.id.viewer_retry).setVisibility(retry ? View.VISIBLE : View.GONE);
    }

    /** Hands the verified copy to another app: a PDF reader, a gallery, a player. */
    private void openElsewhere() {
        if (shown == null || !shown.exists()) return;
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", shown);
            String type = work.getFormat();
            if (type == null || type.isEmpty()) {
                type = kind == WorkKind.VIDEO ? "video/*" : kind == WorkKind.SOUND ? "audio/*"
                        : kind == WorkKind.IMAGE ? "image/*" : "text/plain";
            }
            Intent intent = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, getString(R.string.work_open_with)));
        } catch (Exception e) {
            ToastUtils.makeText(this, R.string.work_no_app);
        }
    }

    /** The body as text when it is a small plain-text file in UTF-8, else null. */
    public static String inlineText(File file, String format) {
        if (file.length() > MAX_INLINE_TEXT) return null;
        if (format != null && !format.isEmpty() && !format.startsWith("text/")) return null;
        try {
            byte[] bytes = Files.readAllBytes(file.toPath());
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** Draws a download's progress under the status line, at most five times a second. */
    private final class Progress implements DataSyncManager.TransferProgress {
        private final Handler main = new Handler(Looper.getMainLooper());
        private final long startedAt = SystemClock.elapsedRealtime();
        private volatile long total;
        private volatile long received;
        private volatile boolean stopped;
        private boolean pending;

        @Override
        public void onTotal(long totalBytes) {
            total = totalBytes;
            received = 0;
            schedule();
        }

        @Override
        public void accept(long bytes) {
            received = bytes;
            schedule();
        }

        void stop() {
            stopped = true;
            main.removeCallbacksAndMessages(null);
        }

        private void schedule() {
            main.post(() -> {
                if (pending || stopped) return;
                pending = true;
                main.postDelayed(this::draw, 200);
            });
        }

        private void draw() {
            pending = false;
            if (stopped || isFinishing()) return;
            long t = total;
            long r = received;
            ProgressBar bar = findViewById(R.id.viewer_progress);
            if (t > 0) {
                bar.setIndeterminate(false);
                bar.setProgress((int) Math.min(1000, r * 1000 / t));
            }
            TextView detail = findViewById(R.id.viewer_progress_detail);
            detail.setText(DownloadProgressDialog.describe(WorkViewerActivity.this, r, t,
                    SystemClock.elapsedRealtime() - startedAt));
            detail.setVisibility(View.VISIBLE);
        }
    }
}
