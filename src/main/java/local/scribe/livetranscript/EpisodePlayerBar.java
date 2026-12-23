package local.scribe.livetranscript;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.media3.common.Player;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.util.Arrays;
import android.view.MotionEvent;
import java.util.function.IntConsumer;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

final class EpisodePlayerBar extends LinearLayout {
    static final int SURFACE_COLOR = 0xfffafafa;
    private static final int PODCAST_COLOR = 0xff008577;
    private static final int TITLE_COLOR = 0xff202424;
    private static final int MUTED_TEXT_COLOR = 0xff525b5a;
    private static final int DIVIDER_COLOR = 0xffdbdfde;
    private static final int PROGRESS_MAX = 1000;
    private static final int MAX_ARTWORK_BYTES = 4 * 1024 * 1024;
    private static final ExecutorService ARTWORK = Executors.newSingleThreadExecutor();

    private final ImageView cover;
    private final TextView title;
    private final TextView show;
    private final View dots;
    private int rightDotInset;
    private int timeInset;
    private long elapsedSeconds = -1;
    private long totalSeconds = -1;
    private String timestamps = "";
    private final LinearLayout row;
    private final int[] colors = new int[SourcePager.ORDER.size()];
    private final float[] emphasis = new float[colors.length];
    private final float[] initial = new float[colors.length];
    private final ValueAnimator halo = ValueAnimator.ofFloat(0f, 1f);
    private final IntConsumer swipe;
    private int count;
    private int selected = -1;
    private String selectedPackage;
    private float downX, downY;
    private boolean dragging;
    private final ImageButton share;
    private final ImageButton playPause;
    private final ProgressBar progress;
    private AntennaPodPlayback.EpisodeDetails episode = AntennaPodPlayback.EpisodeDetails.EMPTY;
    private Future<?> artworkLoad;
    private int artworkVersion;
    private boolean showingPause;
    private boolean showingX;

    EpisodePlayerBar(Context context, Runnable togglePlayback, Runnable shareTranscript, Runnable openPlayer, IntConsumer swipe) {
        super(context);
        this.swipe = swipe;
        setOrientation(VERTICAL);
        setBackgroundColor(SURFACE_COLOR);

        View divider = new View(context);
        divider.setBackgroundColor(DIVIDER_COLOR);
        addView(divider, new LayoutParams(-1, dp(1)));

        row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        addView(row, new LayoutParams(-1, dp(56)));

        cover = new ImageView(context);
        cover.setBackgroundColor(0xffe7eceb);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setOnClickListener(view -> openPlayer.run());
        row.addView(cover, new LayoutParams(dp(56), dp(56)));

        LinearLayout labels = new LinearLayout(context);
        labels.setOrientation(VERTICAL);
        labels.setGravity(Gravity.CENTER_VERTICAL);
        labels.setPaddingRelative(dp(12), 0, dp(4), 0);
        row.addView(labels, new LayoutParams(0, -1, 1));
        title = label(12, TITLE_COLOR);
        labels.addView(title, new LayoutParams(-1, -2));

        show = label(11, MUTED_TEXT_COLOR);
        labels.addView(show, new LayoutParams(-1, -2));

        share = new ImageButton(context);
        share.setImageResource(R.drawable.ic_ask_chatgpt);
        share.setContentDescription("Share transcript with ChatGPT");
        share.setTooltipText("Share transcript with ChatGPT");
        share.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22008577),
                null, new ColorDrawable(Color.WHITE)));
        share.setOnClickListener(view -> shareTranscript.run());
        share.setVisibility(GONE);
        row.addView(share, new LayoutParams(dp(48), -1));

        playPause = new ImageButton(context);
        playPause.setImageResource(R.drawable.ic_episode_play);
        playPause.setImageTintList(ColorStateList.valueOf(TITLE_COLOR));
        playPause.setContentDescription("Play podcast");
        playPause.setTooltipText("Play podcast");
        playPause.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22008577),
                null, new ColorDrawable(Color.WHITE)));
        playPause.setOnClickListener(view -> togglePlayback.run());
        row.addView(playPause, new LayoutParams(dp(48), -1));

        progress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(PROGRESS_MAX);
        progress.setContentDescription("Playback progress");
        addView(progress, new LayoutParams(-1, dp(4)));

        rightDotInset = timeInset = dp(16);
        dots = new View(context) {
            private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                if (!timestamps.isEmpty()) {
                    paint.setColor(MUTED_TEXT_COLOR);
                    paint.setTextSize(dp(11));
                    float available = getWidth() * 0.34f - timeInset;
                    float width = paint.measureText(timestamps);
                    if (width > available) paint.setTextSize(paint.getTextSize() * Math.max(0, available) / width);
                    canvas.drawText(timestamps, timeInset, (getHeight() - paint.ascent() - paint.descent()) / 2f, paint);
                }
                for (int i = 0; i < count; i++) {
                    float x = getWidth() - rightDotInset - (count - 1 - i) * dp(18);
                    float y = getHeight() / 2f;
                    paint.setColor(colors[i]);
                    if (emphasis[i] > 0f) {
                        paint.setAlpha(Math.round(64 * emphasis[i]));
                        canvas.drawCircle(x, y, dp(8), paint);
                        paint.setAlpha(255);
                    }
                    canvas.drawCircle(x, y, (6f + emphasis[i]) * getResources().getDisplayMetrics().density / 2f, paint);
                }
            }
        };
        halo.setDuration(200);
        halo.addUpdateListener(animation -> updateHalo(animation.getAnimatedFraction()));
        addView(dots, new LayoutParams(-1, dp(24)));
        setVisibility(GONE);
    }

    void showShare(boolean visible) {
        share.setVisibility(visible ? VISIBLE : GONE);
    }

    void setShareEnabled(boolean enabled) {
        share.setEnabled(enabled);
    }

    void setGestureInset(int bottom, int belowRow, int leftInset, int leftRadius, int rightInset, int rightRadius) {
        int height = Math.max(dp(24), bottom);
        timeInset = SourceDotLayout.firstCenter(dp(16), leftRadius, leftInset,
                belowRow + height / 2f, dp(8), dp(4));
        rightDotInset = SourceDotLayout.firstCenter(dp(16), rightRadius, rightInset,
                belowRow + height / 2f, dp(8), dp(4));
        dots.getLayoutParams().height = height;
        dots.requestLayout();
        dots.invalidate();
    }

    private static int sourceColor(String name) {
        switch (name) {
            case SourcePager.YOUTUBE: return 0xffee2434;
            case SourcePager.NOTEBOOK: return 0xff4285f4;
            case SourcePager.CHROME: return 0xff303338;
            default: return PODCAST_COLOR;
        }
    }

    void animateSwitch(int direction) {
        row.animate().cancel();
        row.setTranslationX(direction * dp(24));
        row.animate().translationX(0).setDuration(180).start();
    }

    private void updateHalo(float fraction) {
        for (int i = 0; i < count; i++) {
            float target = i == selected ? 1f : 0f;
            emphasis[i] = initial[i] + (target - initial[i]) * fraction;
        }
        dots.invalidate();
    }

    void showSources(SourcePager pager) {
        boolean changed = count != pager.size();
        count = pager.size();
        for (int i = 0; i < count; i++) {
            int color = sourceColor(pager.at(i));
            changed |= colors[i] != color;
            colors[i] = color;
        }
        if (!changed && selected == pager.index() && Objects.equals(selectedPackage, pager.current())) return;
        selectedPackage = pager.current();
        halo.cancel();
        selected = pager.index();
        if (selected >= 0) {
            int color = colors[selected];
            progress.setProgressTintList(ColorStateList.valueOf(color));
            int track = androidx.core.graphics.ColorUtils.blendARGB(SURFACE_COLOR, color, 0.18f);
            progress.setProgressBackgroundTintList(ColorStateList.valueOf(track));
        }
        System.arraycopy(emphasis, 0, initial, 0, count);
        if (!SourcePager.ANIMATE_SWITCH || changed || !isShown() || !ValueAnimator.areAnimatorsEnabled()) updateHalo(1f);
        else halo.start();
        cover.setContentDescription(selected < 0 ? "Open player" : "Open " + SourcePager.label(pager.current()));
        dots.setContentDescription(selected < 0 ? null : SourcePager.label(pager.current())
                + ", source " + (selected + 1) + " of " + count);
        dots.invalidate();
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = event.getX();
            downY = event.getY();
            dragging = false;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE && count > 1) {
            float dx = Math.abs(event.getX() - downX);
            dragging = dx > dp(12) && dx > Math.abs(event.getY() - downY) * 1.5f;
        }
        return dragging;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_UP && count > 1) {
            float dx = event.getX() - downX;
            if (Math.abs(dx) >= dp(40) && Math.abs(dx) > Math.abs(event.getY() - downY) * 1.5f) {
                swipe.accept(dx < 0 ? 1 : -1);
            }
        }
        return true;
    }

    void setEpisode(AntennaPodPlayback.EpisodeDetails details) {
        if (showingX) {
            showingX = false;
            cover.setImageDrawable(null);
            cover.setBackgroundColor(0xffe7eceb);
            progress.setVisibility(VISIBLE);
            progress.setContentDescription("Playback progress");
            updateButton(showingPause, false);
        }
        updateText(title, details.episodeTitle);
        updateText(show, details.podcastName);
        boolean sameArtwork = Objects.equals(episode.artworkUri, details.artworkUri)
                && Arrays.equals(episode.artworkData, details.artworkData);
        episode = details;
        if (!sameArtwork || (artworkLoad == null && cover.getDrawable() == null
                && (details.artworkData != null || details.artworkUri != null))) {
            loadArtwork(details);
        }
    }

    private void updateTime(long position, long duration) {
        long elapsed = position < 0 ? -1 : position / 1000;
        long total = duration <= 0 ? -1 : duration / 1000;
        if (elapsedSeconds == elapsed && totalSeconds == total) return;
        elapsedSeconds = elapsed;
        totalSeconds = total;
        timestamps = elapsed < 0 ? "" : android.text.format.DateUtils.formatElapsedTime(elapsed)
                + (total < 0 ? "" : " / " + android.text.format.DateUtils.formatElapsedTime(total));
        dots.invalidate();
    }

    void setPlayback(AntennaPodPlayback.Sample sample) {
        setVisibility(sample == null || sample.episodeId == null ? GONE : VISIBLE);
        if (getVisibility() == GONE) return;

        long position = Math.max(0, sample.positionMs);
        boolean knownDuration = sample.durationMs > 0;
        if (knownDuration) position = Math.min(position, sample.durationMs);
        updateTime(position, sample.durationMs);
        progress.setProgress(knownDuration ? (int) (position * (double) PROGRESS_MAX / sample.durationMs) : 0);
        playPause.setEnabled(sample.commands.contains(Player.COMMAND_PLAY_PAUSE));
        playPause.setAlpha(playPause.isEnabled() ? 1f : 0.38f);
        if (showingPause != sample.playWhenReady) updateButton(sample.playWhenReady, false);
    }

    private String liveMediaKey;

    void setXPlayback(XPlayback source) {
        if (!showingX || !source.mediaKey().equals(liveMediaKey)) {
            liveMediaKey = source.mediaKey();
            setEpisode(AntennaPodPlayback.EpisodeDetails.EMPTY);
            showingX = true;
            setVisibility(VISIBLE);
            cover.setBackgroundColor(0xff202424);
            if (source.notebook()) {
                cover.setBackgroundColor(0xffffffff);
                try {
                    cover.setImageDrawable(getContext().getPackageManager().getApplicationIcon(source.packageName()));
                } catch (android.content.pm.PackageManager.NameNotFoundException missing) {
                    cover.setImageResource(R.drawable.ic_episode_play);
                }
            } else if (!source.youtube()) cover.setImageResource(R.drawable.ic_x_audio);
            else if (source.artwork() != null) cover.setImageBitmap(source.artwork());
            else cover.setImageResource(R.drawable.ic_episode_play);
            progress.setContentDescription("Playback progress");
            updateButton(source.playing(), true);
        }
        updateText(title, source.title());
        updateText(show, source.notebook() ? "NotebookLM" : !source.youtube()
                ? (source.channel().isEmpty() ? "x.com · Chrome" : source.channel() + " · X")
                : source.channel().isEmpty() ? "YouTube" : source.channel() + " · YouTube");
        long duration = source.duration();
        long position = source.position();
        if (duration > 0) position = Math.min(position, duration);
        updateTime(position, duration);
        boolean known = position >= 0 && duration > 0;
        progress.setVisibility(known ? VISIBLE : GONE);
        if (known) progress.setProgress((int) (position * (double) PROGRESS_MAX / duration));
        playPause.setEnabled(source.canToggle());
        playPause.setAlpha(playPause.isEnabled() ? 1f : 0.38f);
        if (showingPause != source.playing()) updateButton(source.playing(), true);
    }

    void setEndedSpace(String name) {
        if (!showingX || !"ended".equals(liveMediaKey)) {
            liveMediaKey = "ended";
            setEpisode(AntennaPodPlayback.EpisodeDetails.EMPTY);
            showingX = true;
            setVisibility(VISIBLE);
            cover.setBackgroundColor(0xff202424);
            cover.setImageResource(R.drawable.ic_x_audio);
            updateButton(false, true);
            progress.setVisibility(GONE);
            playPause.setEnabled(false);
            playPause.setAlpha(0.38f);
        }
        updateText(title, name);
        updateText(show, "X Space · Ended");
        updateTime(-1, -1);
    }

    private void updateButton(boolean pause, boolean x) {
        showingPause = pause;
        playPause.setImageResource(pause ? R.drawable.ic_episode_pause : R.drawable.ic_episode_play);
        String action = (pause ? "Pause " : "Play ") + (x ? "media" : "podcast");
        playPause.setContentDescription(action);
        playPause.setTooltipText(action);
    }

    @Override protected void onDetachedFromWindow() {
        halo.cancel();
        updateHalo(1f);
        artworkVersion++;
        if (artworkLoad != null) artworkLoad.cancel(true);
        artworkLoad = null;
        super.onDetachedFromWindow();
    }

    private void loadArtwork(AntennaPodPlayback.EpisodeDetails details) {
        int version = ++artworkVersion;
        if (artworkLoad != null) artworkLoad.cancel(true);
        cover.setImageDrawable(null);
        if (details.artworkData == null && details.artworkUri == null) {
            artworkLoad = null;
            return;
        }
        Context context = getContext().getApplicationContext();
        int size = dp(56);
        artworkLoad = ARTWORK.submit(() -> {
            Bitmap bitmap = readArtwork(context, details, size);
            context.getMainExecutor().execute(() -> {
                if (version == artworkVersion) cover.setImageBitmap(bitmap);
            });
        });
    }

    private static Bitmap readArtwork(Context context, AntennaPodPlayback.EpisodeDetails details, int size) {
        try {
            if (details.artworkData != null) {
                return decode(ImageDecoder.createSource(ByteBuffer.wrap(details.artworkData)), size);
            }
            Uri uri = details.artworkUri;
            if ("content".equals(uri.getScheme()) || "android.resource".equals(uri.getScheme())) {
                return decode(ImageDecoder.createSource(context.getContentResolver(), uri), size);
            }
            if ("https".equalsIgnoreCase(uri.getScheme())) {
                HttpURLConnection connection = (HttpURLConnection) new URL(uri.toString()).openConnection();
                connection.setConnectTimeout(6_000);
                connection.setReadTimeout(6_000);
                try (InputStream stream = connection.getInputStream()) {
                    byte[] data = stream.readNBytes(MAX_ARTWORK_BYTES + 1);
                    if (data.length <= MAX_ARTWORK_BYTES) {
                        return decode(ImageDecoder.createSource(ByteBuffer.wrap(data)), size);
                    }
                } finally {
                    connection.disconnect();
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // The controls stay available when the episode artwork cannot be loaded.
        }
        return null;
    }

    private static Bitmap decode(ImageDecoder.Source source, int size) throws IOException {
        return ImageDecoder.decodeBitmap(source, (decoder, image, ignored) -> decoder.setTargetSize(size, size));
    }

    private TextView label(int size, int color) {
        TextView view = new TextView(getContext());
        view.setTextSize(size);
        view.setTextColor(color);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    private static void updateText(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
