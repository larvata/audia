package local.scribe.livetranscript;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;

import java.util.function.Consumer;

public final class TranscriptActivity extends Activity {
    private static final long PLAYHEAD_REFRESH_MS = 100;
    private static final int FOLLOW_SCROLL_MS = 450;
    private static final long FOLLOW_SCROLL_TIMEOUT_MS = 1_500;
    private static final int GAP_MARKER_COLOR = 0xffffd587;
    private static final int GAP_BACKGROUND = 0xfffff1d6;
    private static final int ACTIVE_ROW_BACKGROUND = 0xffe5f3f0;
    static final int SPOKEN_WORD_BACKGROUND = 0xffb7e5de;
    static final int SPOKEN_WORD_TEXT = 0xff0b534d;

    private SentenceSheet sentenceSheet;
    private SentenceAccess sentenceAccess = SentenceAccess.DISABLED;
    private int accessCheck;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Consumer<PlaybackTranscriptService.Snapshot> transcriptListener = this::render;
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((PlaybackTranscriptService.LocalBinder) binder).service();
            service.addListener(transcriptListener);
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            service = null;
            render(PlaybackTranscriptService.latest());
        }
    };

    private PlaybackTranscriptService service;
    private boolean bound;
    private final TranscriptRows transcriptRows = new TranscriptRows();
    private ListView transcriptList;
    private FrameLayout transcriptArea;
    private ImageButton catchUp;
    private TextView scrollTime;
    private boolean browsing;
    private long scrollSecond = -1;
    private final Runnable fadeScrollTime = () -> {
        browsing = false;
        scrollTime.animate().alpha(0).setDuration(180)
                .withEndAction(() -> scrollTime.setVisibility(View.INVISIBLE)).start();
    };
    private boolean followPaused;
    private boolean touchingTranscript;
    private long followAnimationUntilMs;
    private int lastFollowedRow = -1;
    private String selectedSource;
    private boolean jumpToSource;
    private final java.util.Map<String, String> lastWarnings = new java.util.HashMap<>();
    private android.content.res.ColorStateList promptColors;
    private EpisodePlayerBar playerBar;
    private XPlayback xPlayback;
    private boolean showingX;
    private PlaybackGuide playbackGuide;
    private LinearLayout emptyTranscript;
    private TextView emptyPrompt;
    private AlertDialog languageDialog;
    private Button transcribe;
    private Intent pendingX;
    private LinearLayout languageRow;
    private LinearLayout resumeRow;
    private LinearLayout scanRow;
    private TextView scanQuestion;
    private Button scanButton;
    private Button resumeButton;
    private String languageSource;
    private TextView resumeQuestion;
    private android.widget.Spinner languageSpinner;
    private AlertDialog spaceDialog;
    private static final int X_AUDIO = 81;
    private static final int X_CAPTURE = 82;
    private PlaybackTranscriptService.XLive displayedLive;
    // The Space still on screen after its player went away.
    private PlaybackTranscriptService.XLive endedSpace;
    private TranscriptionIndicators transcriptionIndicators;
    private ImageButton sourceLink;
    private final Runnable refreshProgress = new Runnable() {
        @Override public void run() {
            updatePlaybackProgress();
            offerAudio();
            if (sharedLink != null) offerSourceLink();
            main.postDelayed(this, PLAYHEAD_REFRESH_MS);
        }
    };

    @Override
    public void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        // Retire the old speech selector without touching language preferences.
        var legacy = getSharedPreferences("recognition", MODE_PRIVATE);
        if (legacy.contains("mode")) legacy.edit().remove("mode").apply();
        xPlayback = new XPlayback(this);
        if (savedState == null) receiveShare(getIntent());
        else {
            sharedLink = SourceLink.parse(savedState.getString("sharedLink"));
            linkCaption = savedState.getString("linkCaption");
            pendingAudio = savedState.getParcelable("pendingAudio", android.net.Uri.class);
        }
        waitForDuration = savedState != null && savedState.getBoolean("deferredLink");
        if (savedState != null) pendingX = savedState.getParcelable("pendingX", Intent.class);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        setContentView(root);
        int lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        WindowInsetsController insetsController = getWindow().getInsetsController();
        if (insetsController != null) insetsController.setSystemBarsAppearance(lightBars, lightBars);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        root.addView(layout, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), dp(6), dp(20), dp(6));
        layout.addView(header, new LinearLayout.LayoutParams(-1, -2));

        TextView title = new TextView(this);
        title.setText(R.string.app_name);
        title.setTextSize(26);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(title, new LinearLayout.LayoutParams(-2, -2));
        sourceLink = new ImageButton(this);
        sourceLink.setBackground(null);
        sourceLink.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        sourceLink.setOnClickListener(view -> explainSourceLink());
        sourceLink.setVisibility(View.GONE);
        var linkParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        header.addView(sourceLink, linkParams);
        header.addView(new android.widget.Space(this), new LinearLayout.LayoutParams(0, 0, 1));

        transcriptionIndicators = new TranscriptionIndicators(this);
        transcriptionIndicators.setOnClickListener(view -> confirmStop());
        LinearLayout.LayoutParams indicatorParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        header.addView(transcriptionIndicators, indicatorParams);

        ImageButton options = new ImageButton(this);
        options.setImageResource(R.drawable.ic_transcript_options);
        options.setContentDescription("Transcript options");
        options.setTooltipText("Transcript options");
        TypedValue background = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, background, true)) {
            options.setBackgroundResource(background.resourceId);
            sourceLink.setBackgroundResource(background.resourceId);
        }
        options.setOnClickListener(this::showTranscriptOptions);
        header.addView(options, new LinearLayout.LayoutParams(dp(48), dp(48)));

        languageRow = new LinearLayout(this);
        languageRow.setGravity(Gravity.CENTER_VERTICAL);
        languageRow.setPaddingRelative(dp(20), 0, dp(12), 0);
        TextView languageLabel = new TextView(this);
        languageLabel.setText("Spoken language");
        languageLabel.setTextSize(14);
        languageRow.addView(languageLabel, new LinearLayout.LayoutParams(0, -2, 1));
        languageSpinner = new android.widget.Spinner(this, android.widget.Spinner.MODE_DROPDOWN);
        languageSpinner.setId(View.generateViewId());
        languageLabel.setLabelFor(languageSpinner.getId());
        languageRow.addView(languageSpinner, new LinearLayout.LayoutParams(-2, dp(48)));
        layout.addView(languageRow, new LinearLayout.LayoutParams(-1, -2));

        resumeRow = new LinearLayout(this);
        resumeRow.setGravity(Gravity.CENTER_VERTICAL);
        resumeRow.setPaddingRelative(dp(20), 0, dp(12), dp(4));
        resumeRow.setVisibility(View.GONE);
        resumeQuestion = new TextView(this);
        resumeRow.addView(resumeQuestion, new LinearLayout.LayoutParams(0, -2, 1));
        resumeButton = new Button(this);
        resumeButton.setText("Resume");
        resumeButton.setAllCaps(false);
        resumeButton.setOnClickListener(view -> {
            if (showingX) {
                requestXCapture(false);
                return;
            }
            var display = transcriptRows.display;
            var remaining = display.remainingAudio();
            if (remaining != null) requestLocalTranscript(display.episodeId, remaining);
        });
        resumeRow.addView(resumeButton);
        layout.addView(resumeRow, new LinearLayout.LayoutParams(-1, -2));

        scanRow = new LinearLayout(this);
        scanRow.setGravity(Gravity.CENTER_VERTICAL);
        scanRow.setPaddingRelative(dp(20), 0, dp(12), dp(4));
        scanRow.setVisibility(View.GONE);
        scanQuestion = new TextView(this);
        scanRow.addView(scanQuestion, new LinearLayout.LayoutParams(0, -2, 1));
        scanButton = new Button(this);
        scanButton.setAllCaps(false);
        scanButton.setOnClickListener(v -> {
            if (showingX || service == null) return;
            String id = transcriptRows.display.episodeId;
            if (!service.hasCachedAudio(id) && !service.hasEpisodeAudio()) openSourceApp();
            else if (!service.scanSounds(id, null)) toast("Can’t scan this episode.");
        });
        scanRow.addView(scanButton);
        layout.addView(scanRow, new LinearLayout.LayoutParams(-1, -2));


        transcriptList = new ListView(this) {
            private final android.graphics.Paint marker = new android.graphics.Paint();

            // Draw above the rows but below the native fading scrollbar thumb.
            @Override protected void dispatchDraw(android.graphics.Canvas canvas) {
                super.dispatchDraw(canvas);
                if (transcriptRows.gapRows.isEmpty() || !(canScrollVertically(-1) || canScrollVertically(1))) return;
                int width = getScrollBarSize();
                int left = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? 0 : getWidth() - width;
                int height = getHeight();
                float step = (float) height / transcriptRows.getCount();
                float size = Math.min(height, Math.max(dp(10), step));
                marker.setColor(GAP_MARKER_COLOR);
                for (int i = 0; i < transcriptRows.gapRows.size(); i++) {
                    float center = (transcriptRows.gapRows.get(i) + 0.5f) * step;
                    float top = Math.max(0, Math.min(height - size, center - size / 2));
                    canvas.drawRect(left, top, left + width, top + size, marker);
                }
            }
        };
        transcriptList.setDivider(null);
        transcriptList.setForeground(getDrawable(R.drawable.transcript_header_shadow));
        var thumb = new android.graphics.drawable.GradientDrawable();
        thumb.setColor(0x99607674);
        thumb.setCornerRadius(dp(4));
        thumb.setSize(dp(8), dp(24));
        transcriptList.setScrollBarSize(dp(8));
        transcriptList.setVerticalScrollbarThumbDrawable(thumb);
        transcriptList.setScrollBarDefaultDelayBeforeFade(1200);
        transcriptList.setDrawSelectorOnTop(true);
        transcriptList.setAdapter(transcriptRows);
        transcriptList.setOnItemClickListener((parent, row, index, id) -> {
            EpisodeTranscript.Section section = transcriptRows.getItem(index);
            long positionMs = section.playbackPositionMs();
            if (positionMs < 0) return;
            if (showingX) {
                if (endedSpace != null) toast("This Space has ended.");
                else if (displayedLive != null && displayedLive.detached) toast("Live transcripts can’t control this recording.");
                else if (!xPlayback.replay(displayedLive, positionMs)) toast("Seeking unavailable.");
            } else replay(transcriptRows.display.episodeId, positionMs, section.gap);
        });
        transcriptList.setOnItemLongClickListener((parent, row, index, id) -> {
            EpisodeTranscript.Section section = transcriptRows.getItem(index);
            EpisodeTranscript.Range gap = section.gap;
            if (gap == null) {
                if (section.replayPositionMs < 0 || section.text.isBlank()) return false;
                // Consume a disabled hold so releasing it cannot seek the player.
                if (sentenceAccess == SentenceAccess.DISABLED) return true;
                if (sentenceAccess == SentenceAccess.SETUP) {
                    showOfflineAi();
                    return true;
                }
                sentenceSheet = new SentenceSheet(this, section.text);
                sentenceSheet.show();
                return true;
            }
            if (showingX) return false;
            String episodeId = transcriptRows.display.episodeId;
            PopupMenu gapOptions = new PopupMenu(this, row);
            addOption(gapOptions, section.unfinished ? "Transcribe remaining audio" : "Transcribe this gap", canTranscribe(PlaybackTranscriptService.latest()), () -> {
                requestLocalTranscript(episodeId, gap);
            });
            gapOptions.show();
            return true;
        });
        transcriptList.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int scrollState) {
                if (scrollState == SCROLL_STATE_TOUCH_SCROLL) {
                    setFollowPaused(true);
                    beginBrowsing();
                } else if (scrollState == SCROLL_STATE_IDLE) {
                    followAnimationUntilMs = 0;
                    if (browsing) scheduleTimeFade();
                }
            }

            @Override public void onScroll(AbsListView view, int first, int visible, int total) {
                if (browsing && visible > 0) updateScrollTime(first);
            }
        });
        transcriptList.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    touchingTranscript = true;
                    stopFollowAnimation();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    touchingTranscript = false;
                    break;
            }
            return false;
        });
        transcriptList.setOnGenericMotionListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_SCROLL) {
                setFollowPaused(true);
                beginBrowsing();
                scheduleTimeFade();
            }
            return false;
        });
        transcriptArea = new FrameLayout(this);
        transcriptArea.addView(transcriptList, new FrameLayout.LayoutParams(-1, -1));
        scrollTime = new TextView(this);
        scrollTime.setVisibility(View.INVISIBLE);
        scrollTime.setTextColor(Color.WHITE);
        scrollTime.setTextSize(14);
        scrollTime.setTypeface(android.graphics.Typeface.create("sans-serif-medium", 0));
        scrollTime.setFontFeatureSettings("tnum");
        scrollTime.setTextDirection(View.TEXT_DIRECTION_LTR);
        scrollTime.setPadding(dp(12), dp(5), dp(12), dp(5));
        scrollTime.setElevation(dp(3));
        var timePill = new android.graphics.drawable.GradientDrawable();
        timePill.setColor(0xf0224945);
        timePill.setCornerRadius(dp(24));
        scrollTime.setBackground(timePill);
        var timeParams = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        timeParams.setMarginEnd(dp(16));
        timeParams.topMargin = dp(10);
        transcriptArea.addView(scrollTime, timeParams);
        catchUp = new ImageButton(this);
        catchUp.setImageResource(R.drawable.ic_catch_up);
        catchUp.setContentDescription("Jump to playback");
        catchUp.setTooltipText("Catch up");
        catchUp.setPadding(dp(3), dp(3), dp(3), dp(3));
        catchUp.setElevation(dp(3));
        var circle = new android.graphics.drawable.GradientDrawable();
        circle.setColor(Color.WHITE);
        circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        catchUp.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x30008577), circle, null));
        catchUp.setVisibility(View.GONE);
        catchUp.setOnClickListener(view -> catchUpToPlayback());
        var catchParams = new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.BOTTOM | Gravity.RIGHT);
        catchParams.rightMargin = dp(16);
        catchParams.bottomMargin = dp(16);
        transcriptArea.addView(catchUp, catchParams);
        layout.addView(transcriptArea, new LinearLayout.LayoutParams(-1, 0, 1));

        emptyTranscript = new LinearLayout(this);
        emptyTranscript.setOrientation(LinearLayout.VERTICAL);
        emptyTranscript.setGravity(Gravity.CENTER);
        emptyTranscript.setPadding(dp(36), dp(16), dp(36), dp(16));
        emptyPrompt = new TextView(this);
        promptColors = emptyPrompt.getTextColors();
        emptyPrompt.setGravity(Gravity.CENTER);
        emptyPrompt.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        emptyTranscript.addView(emptyPrompt, new LinearLayout.LayoutParams(-1, -2));

        transcribe = new Button(this);
        transcribe.setText("Transcribe");
        transcribe.setAllCaps(false);
        transcribe.setMinWidth(dp(136));
        transcribe.setOnClickListener(view -> {
            if (showingX && displayedLive != null && displayedLive.choose) showSpaceChoices(displayedLive);
            else if (showingX) requestXCapture(false);
            else requestLocalTranscript();
        });
        LinearLayout.LayoutParams transcribeParams = new LinearLayout.LayoutParams(-2, -2);
        transcribeParams.topMargin = dp(12);
        emptyTranscript.addView(transcribe, transcribeParams);
        layout.addView(emptyTranscript, new LinearLayout.LayoutParams(-1, 0, 1));

        playbackGuide = new PlaybackGuide(this, this::launchPlayer, this::openMediaAccess);
        var guideParams = new LinearLayout.LayoutParams(-1, 0, 1);
        guideParams.gravity = Gravity.CENTER_HORIZONTAL;
        layout.addView(playbackGuide, guideParams);

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setBackgroundColor(EpisodePlayerBar.SURFACE_COLOR);
        playerBar = new EpisodePlayerBar(this, () -> {
            if (showingX) xPlayback.toggle();
            else if (service != null) service.togglePlayback();
            updatePlaybackProgress();
        }, this::shareTranscript, this::openSourceApp, direction -> {
            var pager = xPlayback.pager;
            int index = pager.index() + direction;
            if (index >= 0 && index < pager.size()) switchSource(pager.at(index), direction);
        });
        footer.addView(playerBar);
        root.addView(footer, new LinearLayout.LayoutParams(-1, -2));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            int top = bars.top;
            var cutout = insets.getDisplayCutout();
            if (cutout != null && top > dp(48)) {
                // Tall center camera insets leave space above both ends of the header.
                // Only use it if the title and both controls clear the camera.
                var camera = cutout.getBoundingRectTop();
                int width = getWindowManager().getCurrentWindowMetrics().getBounds().width();
                int titleWidth = (int) Math.ceil(title.getPaint().measureText(title.getText().toString()));
                int clearance = dp(20 + 8) + Math.max(titleWidth + dp(48), dp(96));
                if (!camera.isEmpty() && camera.left >= bars.left + clearance
                        && width - camera.right >= bars.right + clearance) {
                    top = Math.max(dp(48), top - dp(12));
                }
            }
            view.setPadding(bars.left, top, bars.right, 0);
            // Use the gesture strip for source dots, but stay above navigation buttons.
            boolean buttons = insets.getInsets(WindowInsets.Type.tappableElement()).bottom > 0;
            footer.setMinimumHeight(bars.bottom);
            footer.setPadding(0, 0, 0, buttons ? bars.bottom : 0);
            var left = insets.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_LEFT);
            var right = insets.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_RIGHT);
            playerBar.setGestureInset(buttons ? 0 : bars.bottom, footer.getPaddingBottom(),
                    bars.left, left == null ? 0 : left.getRadius(),
                    bars.right, right == null ? 0 : right.getRadius());
            return insets;
        });
        render(PlaybackTranscriptService.latest());
    }

    @Override
    protected void onStart() {
        super.onStart();
        int check = ++accessCheck;
        SentenceAccess.check(this, access -> {
            if (check == accessCheck) setSentenceAccess(access);
        });
        bound = bindService(new Intent(this, PlaybackTranscriptService.class),
                connection, BIND_AUTO_CREATE);
        main.post(refreshProgress);
    }

    private void setSentenceAccess(SentenceAccess access) {
        android.util.Log.d("AudiaNano", "Sentence access " + access);
        if (sentenceAccess == access) return;
        sentenceAccess = access;
        transcriptRows.notifyDataSetChanged();
    }

    void showOfflineAi() {
        int check = ++accessCheck;
        new OfflineAiDialog(this, access -> {
            if (check == accessCheck) setSentenceAccess(access);
        }).show();
    }

    private SourceLink sharedLink;
    private String linkCaption;
    private AlertDialog linkPrompt;
    private boolean resumed;

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            if (linkPrompt != null) linkPrompt.dismiss();
            receiveShare(intent);
        }
    }

    private android.net.Uri pendingAudio;
    private AlertDialog audioPrompt;
    private int audioWait;

    private void offerAudio() {
        if (!resumed || service == null || accessPrompt != null || audioPrompt != null) return;
        var state = PlaybackTranscriptService.latest();
        String id = state.transcript.episodeId;
        if (pendingAudio == null) {
            if (!showingX && state.fileMessage != null && service.takeMismatch(id)) {
                audioPrompt = new AlertDialog.Builder(this)
                        .setTitle("Audio lengths differ")
                        .setMessage(state.fileMessage)
                        .setPositiveButton("Open AntennaPod", (dialog, which) -> openSourceApp())
                        .setNegativeButton("Cancel", null)
                        .setOnDismissListener(dialog -> audioPrompt = null).show();
            }
            return;
        }
        var sample = service.playbackSample();
        boolean needsScan = id != null && service.needsSoundScan(id);
        if (id == null || sample == null || !id.equals(sample.episodeId) || sample.durationMs <= 0
                || state.active || state.finishing || state.fileRunning || state.clearing
                || PlaybackTranscriptService.capturing() || (!needsScan && !service.hasEpisodeAudio())) {
            if (++audioWait < 1 + 5000 / PLAYHEAD_REFRESH_MS) return;
            pendingAudio = null;
            toast(state.fileRunning || state.active ? "Stop transcription, then share again."
                    : "Load the episode in AntennaPod, then share again.");
            return;
        }
        if (showingX) {
            xPlayback.pager.choose(SourcePager.PODCAST);
            render(state);
            return;
        }
        var file = pendingAudio;
        var remaining = state.transcript.remainingAudio();
        audioPrompt = new AlertDialog.Builder(this)
                .setTitle("Use shared audio?")
                .setMessage(file.getLastPathSegment() + "\n\nIs this file for “" + state.episode.episodeTitle
                        + "”?")
                .setPositiveButton(needsScan ? "Scan sounds" : remaining == null ? "Transcribe" : "Resume", (dialog, which) -> {
                    if (service == null || showingX || !id.equals(transcriptRows.display.episodeId)
                            || !(needsScan ? service.scanSounds(id, file)
                                : service.transcribeLocally(id, remaining, podcastLanguage(), file))) {
                        toast("Episode changed. Share again.");
                    }
                })
                .setNegativeButton("Cancel", null)
                .setOnDismissListener(dialog -> {
                    audioPrompt = null;
                    if (pendingAudio == file) pendingAudio = null;
                }).show();
    }

    private void receiveShare(Intent intent) {
        if (!Intent.ACTION_SEND.equals(intent.getAction())) return;
        if (audioPrompt != null) audioPrompt.dismiss();
        pendingAudio = null;
        if (intent.getType() != null && intent.getType().startsWith("audio/")) {
            sharedLink = null;
            var uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri.class);
            var data = intent.getClipData();
            if (uri == null && data != null && data.getItemCount() == 1) uri = data.getItemAt(0).getUri();
            if (uri == null || !"content".equals(uri.getScheme())
                    || !(SourcePager.PODCAST + ".provider").equals(uri.getAuthority())) {
                toast("In AntennaPod, choose Share → Media file → Audia.");
                return;
            }
            pendingAudio = uri;
            audioWait = 0;
            return;
        }
        CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        var clip = intent.getClipData();
        if (text == null && clip != null && clip.getItemCount() == 1) {
            var item = clip.getItemAt(0);
            text = item.getText() != null ? item.getText() : String.valueOf(item.getUri());
        }
        waitForDuration = false;
        sharedLink = SourceLink.parse(text);
        linkCaption = SpaceTitle.clean(intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT));
        if (linkCaption == null) linkCaption = SpaceTitle.clean(intent.getCharSequenceExtra(Intent.EXTRA_TITLE));
        if (linkCaption == null) linkCaption = SpaceTitle.caption(text);
        if (sharedLink == null) toast("Share a NotebookLM, YouTube or X link.");
    }

    private void explainSourceLink() {
        if (!showingX) {
            toast(AntennaPodPlayback.hasEpisodeId(transcriptRows.display.episodeId)
                    ? "Linked by AntennaPod episode ID."
                    : "Missing AntennaPod episode ID.");
        } else if (displayedLive != null && displayedLive.pendingLink) {
            toast(xPlayback.notebook() ? "NotebookLM link saved for next transcript."
                    : xPlayback.youtube() ? "YouTube link saved for next transcript."
                    : "Space link saved for the next duration match.");
        } else if (displayedLive != null && displayedLive.hasSourceLink()) {
            toast(xPlayback.notebook() ? "NotebookLM link saved."
                    : xPlayback.youtube() ? "YouTube link saved."
                    : "X Space link saved.");
        } else if (SourcePager.NOTEBOOK.equals(selectedSource)) {
            toast("Share the NotebookLM link with Audia.");
        } else if (SourcePager.YOUTUBE.equals(selectedSource)) {
            toast("Share the YouTube link with Audia.");
        } else if (SourcePager.CHROME.equals(selectedSource)) {
            toast("Share the Space link with Audia.");
        } else {
            toast("No source link saved.");
        }
    }

    private void toast(String text) {
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show();
    }

    private boolean checkingLinks;
    private boolean waitForDuration;

    private void offerSourceLink() {
        if (!resumed || service == null || pendingX != null || accessPrompt != null
                || linkPrompt != null || checkingLinks) return;
        SourceLink link = sharedLink;
        String url = link.url();
        String source = link.source();
        if (!source.equals(xPlayback.pager.current())) {
            if (waitForDuration) return;
            for (int i = 0; i < xPlayback.pager.size(); i++) {
                if (source.equals(xPlayback.pager.at(i))) {
                    switchSource(source, 0);
                    return;
                }
            }
        }
        var target = showingX && endedSpace == null && source.equals(xPlayback.pager.current()) ? currentLive() : null;
        if (target != null && (target.loading || target.stopping)) return;
        if (target == null || target.duration <= 0) {
            if (waitForDuration) return;
            boolean allowed = xPlayback.allowed();
            var prompt = linkDialog()
                    .setMessage("To match by duration, "
                            + (link.notebook() ? "play the overview in NotebookLM, then return."
                                    : link.youtube() ? "play the video in YouTube, then return."
                                    : "play the Space in Chrome, then return."))
                    .setNeutralButton("Save for later", (d, w) -> deferSourceLink(link))
                    .setPositiveButton(allowed ? (link.notebook() ? "Open notebook" : link.youtube() ? "Open video" : "Open Space") : "Open settings", (d, w) -> {
                        deferSourceLink(link);
                        if (!allowed) openMediaAccess();
                        else try {
                            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
                        } catch (android.content.ActivityNotFoundException missing) {
                            toast("No app can open this link.");
                        }
                    });
            showLinkPrompt(prompt, link, "Save link for later?");
            return;
        }
        if (link.youtube()) {
            String playingUrl = xPlayback.videoUrl();
            if (playingUrl != null && !playingUrl.equals(url)) {
                if (!waitForDuration) {
                    deferSourceLink(link);
                    toast("Play the shared video to link it.");
                }
                return;
            }
        }
        checkingLinks = true;
        service.matchingTranscripts(target.duration, target.mediaKey, matches -> {
            checkingLinks = false;
            if (!resumed || link != sharedLink || target != currentLive()) return;
            if (matches == null) {
                clearSourceLink();
                toast("Can’t check transcripts.");
                return;
            }
            dismissSpaceChoices();
            String time = android.text.format.DateUtils.formatElapsedTime(target.duration / 1000);
            var prompt = linkDialog();
            String subtitle = time;
            if (!target.running && matches.size() > 1) {
                String[] labels = new String[matches.size() + 1];
                for (int i = 0; i < matches.size(); i++) labels[i] = spaceLabel(matches.get(i));
                labels[matches.size()] = "Save for a new transcript";
                subtitle = "Which " + time + " transcript?";
                if (link.notebook()) subtitle = target.title + "\n" + subtitle;
                prompt.setItems(labels, (d, i) -> saveLink(target, i < matches.size() ? matches.get(i).group : null, url));
            } else {
                String group = target.running ? target.text.episodeId : matches.isEmpty() ? null : matches.get(0).group;
                String question = target.running ? "Link to this recording?"
                        : group == null ? "Save link for the next match?"
                        : "Link to this transcript?\n\n" + spaceLabel(matches.get(0));
                if (!link.space()) question = "Playing in " + SourcePager.label(source) + "\n" + target.title + "\n\n" + question;
                prompt.setMessage(question)
                        .setPositiveButton("Save link", (d, w) -> saveLink(target, group, url));
                if (!target.running && group != null) {
                    prompt.setNeutralButton("For a new transcript", (d, w) -> saveLink(target, null, url));
                }
            }
            showLinkPrompt(prompt, link, subtitle);
        });
    }

    private void showLinkPrompt(AlertDialog.Builder prompt, SourceLink link, String subtitle) {
        var names = getSharedPreferences("spaceTitles", MODE_PRIVATE);
        String url = link.url();
        String cached = names.getString(url, null);
        String name = cached != null ? cached : linkCaption != null ? linkCaption : link.label();
        AlertDialog dialog = prompt.setTitle(name + "\n" + subtitle).show();
        linkPrompt = dialog;
        if (cached != null || !link.space()) return;
        SpaceTitle.WORKER.execute(() -> {
            String title = SpaceTitle.lookup(SpaceLink.id(url));
            if (title == null) return;
            names.edit().putString(url, title).apply();
            main.post(() -> {
                if (dialog == linkPrompt && dialog.isShowing()) dialog.setTitle(title + "\n" + subtitle);
            });
        });
    }

    private AlertDialog.Builder linkDialog() {
        return new AlertDialog.Builder(this)
                .setNegativeButton("Cancel", (d, w) -> clearSourceLink())
                .setOnCancelListener(d -> clearSourceLink())
                .setOnDismissListener(d -> { if (linkPrompt == d) linkPrompt = null; });
    }

    private void deferSourceLink(SourceLink link) {
        getPreferences(MODE_PRIVATE).edit().putString(SourceLink.preference(link.source()), link.url()).apply();
        waitForDuration = true;
    }

    private void restoreDeferredLink(String source) {
        if (sharedLink != null && !waitForDuration) return;
        String preference = SourceLink.preference(source);
        if (preference == null || (sharedLink != null && sharedLink.source().equals(source))) return;
        String raw = getPreferences(MODE_PRIVATE).getString(preference, null);
        if (raw == null) return;
        // Earlier versions saved only the X Space ID.
        if (SourcePager.CHROME.equals(source) && raw.matches("[a-zA-Z0-9]{8,32}")) raw = SpaceLink.url(raw);
        sharedLink = SourceLink.parse(raw);
        linkCaption = null;
        waitForDuration = sharedLink != null;
    }

    private void clearSourceLink() {
        if (sharedLink != null) getPreferences(MODE_PRIVATE).edit().remove(SourceLink.preference(sharedLink.source())).apply();
        sharedLink = null;
        waitForDuration = false;
        if (displayedLive != null && displayedLive.choose) {
            main.post(() -> {
                if (resumed && displayedLive != null && displayedLive.choose && sharedLink == null)
                    showSpaceChoices(displayedLive);
            });
        }
    }

    private void saveLink(PlaybackTranscriptService.XLive target, String group, String url) {
        xPlayback.refresh();
        if (service == null || target != currentLive()) {
            toast("Playback changed. Check the new duration.");
            return;
        }
        clearSourceLink();
        service.saveSourceLink(target.duration, target.mediaKey, group, url, saved -> {
            if (saved && (target.mediaKey.startsWith("youtube:") || url.contains("?artifactId="))) {
                getSharedPreferences("spaceTitles", MODE_PRIVATE).edit().putString(url, target.title).apply();
            }
            toast(!saved ? "Could not save link."
                    : group == null ? "Link saved for a new transcript" : "Transcript link saved");
        });
    }

    private String spaceLabel(TranscriptStore.SpaceChoice choice) {
        var date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT);
        String name = LiveSpace.title(choice.title);
        return date.format(new java.util.Date(choice.created)) + "  ·  "
                + (choice.duration <= 0 ? "Live" : android.text.format.DateUtils.formatElapsedTime(choice.duration / 1000))
                + (name == null ? "" : "\n" + name) + "\n" + choice.preview
                + (choice.url == null ? "" : "\n" + getSharedPreferences("spaceTitles", MODE_PRIVATE)
                        .getString(choice.url, "Source link saved"));
    }

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    private AlertDialog accessPrompt;

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (playbackGuide.getVisibility() == View.VISIBLE) playbackGuide.refresh(xPlayback.allowed());
        var preferences = getSharedPreferences("mediaAccess", MODE_PRIVATE);
        if (xPlayback.allowed()) {
            if (accessPrompt != null) accessPrompt.dismiss();
            preferences.edit().remove("promptDismissed").apply();
        } else if (pendingX == null && accessPrompt == null
                && !preferences.getBoolean("promptDismissed", false)) {
            accessPrompt = new AlertDialog.Builder(this)
                    .setTitle("Detect playback in other apps?")
                    .setMessage("Notification access lets Audia detect X Spaces, YouTube and NotebookLM. "
                            + "Enable Silent for X. Android can share silent notifications. Audia checks media sessions and Chrome’s playback site.\n\n"
                            + "AntennaPod works without it.")
                    .setPositiveButton("Open settings", (dialog, which) -> openMediaAccess())
                    .setNegativeButton("Not now", null)
                    .setOnDismissListener(dialog -> {
                        accessPrompt = null;
                        if (!isChangingConfigurations() && !xPlayback.allowed()) {
                            preferences.edit().putBoolean("promptDismissed", true).apply();
                        }
                    }).show();
        }
    }

    private void openMediaAccess() {
        Intent details = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        new ComponentName(this, MediaAccess.class).flattenToString());
        try {
            startActivity(details);
        } catch (android.content.ActivityNotFoundException unavailable) {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        }
    }

    @Override protected void onDestroy() {
        if (accessPrompt != null) accessPrompt.dismiss();
        if (audioPrompt != null) audioPrompt.dismiss();
        transcriptRows.furigana.close();
        super.onDestroy();
    }

    @Override
    protected void onStop() {
        accessCheck++;
        sentenceAccess = SentenceAccess.DISABLED;
        if (sentenceSheet != null) {
            sentenceSheet.dismiss();
            sentenceSheet = null;
        }
        dismissLanguagePicker();
        dismissSpaceChoices();
        main.removeCallbacks(refreshProgress);
        hideScrollTime();
        xPlayback.reset();
        stopFollowAnimation();
        touchingTranscript = false;
        if (service != null) {
            service.removeListener(transcriptListener);
            service = null;
        }
        if (bound) {
            unbindService(connection);
            bound = false;
        }
        if (linkPrompt != null) linkPrompt.dismiss();
        super.onStop();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void openSourceApp() {
        String name = xPlayback.pager.current();
        if (name == null) return;
        android.app.PendingIntent shortcut = showingX ? xPlayback.sessionActivity()
                : service == null ? null : service.podcastActivity();
        if (shortcut != null && shortcut.isActivity() && name.equals(shortcut.getCreatorPackage())) {
            try {
                android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
                options.setPendingIntentBackgroundActivityStartMode(
                        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                shortcut.send(this, 0, null, null, null, null, options.toBundle());
                return;
            } catch (android.app.PendingIntent.CanceledException | SecurityException ignored) {
                // A player can replace its session while the bar is visible.
            }
        }
        launchPlayer(name);
    }

    private void launchPlayer(String name) {
        String launcher = PlaybackGuide.launcherPackage(getPackageManager(), name);
        Intent launch = SourcePager.CHROME.equals(launcher)
                ? new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://x.com/")).setPackage(launcher)
                : getPackageManager().getLaunchIntentForPackage(launcher);
        if (launch != null) {
            try {
                startActivity(launch);
                return;
            } catch (android.content.ActivityNotFoundException | SecurityException ignored) {}
        }
        android.widget.Toast.makeText(this, "Could not open " + SourcePager.label(name),
                android.widget.Toast.LENGTH_SHORT).show();
    }

    private void confirmStop() {
        if (service == null) return;
        Runnable stop = service.stopAction(displayedLive, transcriptRows.display.episodeId);
        if (stop == null) return;
        boolean scan = !showingX && PlaybackTranscriptService.latest().scanPercent >= 0;
        new AlertDialog.Builder(this)
                .setTitle(scan ? "Stop sound scan?" : "Stop transcription?")
                .setMessage(scan ? "Your transcript won’t change." : "Your progress is saved.")
                .setNegativeButton(scan ? "Keep scanning" : "Keep transcribing", null)
                .setPositiveButton("Stop", (dialog, which) -> stop.run())
                .show();
    }

    private void switchSource(String name, int direction) {
        if (pendingX != null) return;
        stopFollowAnimation();
        setFollowPaused(false);
        lastFollowedRow = -1;
        xPlayback.pager.choose(name);
        render(PlaybackTranscriptService.latest());
        if (SourcePager.ANIMATE_SWITCH) playerBar.animateSwitch(direction);
    }

    private boolean selectSource(AntennaPodPlayback.Sample sample) {
        boolean external = xPlayback.select(sample != null && sample.episodeId != null,
                sample != null && sample.playing, PlaybackTranscriptService.keepsSpace());
        String source = xPlayback.pager.current();
        endedSpace = SourcePager.CHROME.equals(source) ? PlaybackTranscriptService.endedSpace(xPlayback) : null;
        if (!java.util.Objects.equals(source, selectedSource)) restoreDeferredLink(source);
        if (source != null && !source.equals(selectedSource)) {
            jumpToSource = !SourcePager.ANIMATE_SWITCH;
            selectedSource = source;
            if (jumpToSource) {
                stopFollowAnimation();
                setFollowPaused(false);
                lastFollowedRow = -1;
            }
        }
        playerBar.showSources(xPlayback.pager);
        return external || endedSpace != null;
    }

    private void shareTranscript() {
        var state = PlaybackTranscriptService.latest();
        var display = transcriptRows.display;
        var page = displayedLive;
        if (!display.hasSpeech) return;
        String source, title;
        long duration;
        if (showingX) {
            if (page == null || page != currentLive() || page.loading || page.choose) return;
            source = xPlayback.notebook() ? "NotebookLM" : !xPlayback.youtube() ? "X Spaces"
                    : xPlayback.channel().isBlank() ? "YouTube" : "YouTube · " + xPlayback.channel();
            title = endedSpace != null ? page.title : xPlayback.title();
            duration = endedSpace != null ? page.duration : page.detached ? 0 : xPlayback.duration();
        } else {
            if (state.clearing || display != state.transcript) return;
            source = state.episode.podcastName;
            title = state.episode.episodeTitle;
            var sample = service == null ? null : service.playbackSample();
            duration = sample != null && display.episodeId.equals(sample.episodeId) ? sample.durationMs : 0;
        }
        var selectedText = page == null ? null : page.text;
        playerBar.setShareEnabled(false);
        new Thread(() -> {
            try {
                String text = TranscriptExport.format(source, title, duration, display, page != null);
                Intent share = ChatGptShare.prepare(getApplicationContext(), text,
                        TranscriptExport.filename(source, title));
                runOnUiThread(() -> {
                    playerBar.setShareEnabled(true);
                    if (!hasWindowFocus() || page != displayedLive
                            || !display.episodeId.equals(transcriptRows.display.episodeId)) return;
                    if (page != null && (page != currentLive() || page.text != selectedText
                            || page.loading || page.choose)) return;
                    try {
                        startActivity(share);
                    } catch (android.content.ActivityNotFoundException missing) {
                        shareError("Install ChatGPT to continue.");
                    } catch (SecurityException denied) {
                        shareError("Can’t share with ChatGPT.");
                    }
                });
            } catch (java.io.IOException | RuntimeException error) {
                runOnUiThread(() -> {
                    playerBar.setShareEnabled(true);
                    shareError("Can’t prepare transcript.");
                });
            }
        }, "Audia transcript export").start();
    }

    private void shareError(String message) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
    }

    private void showTranscriptOptions(View anchor) {
        PlaybackTranscriptService.Snapshot state = PlaybackTranscriptService.latest();
        PopupMenu options = new PopupMenu(this, anchor);
        if (!showingX && service != null && state.transcript.hasSpeech) {
            String scanStatus = service.soundScanStatus();
            if (scanStatus != null) options.getMenu().add(scanStatus).setEnabled(false);
        }
        boolean otherCapture = PlaybackTranscriptService.capturing() && (displayedLive == null || !displayedLive.running);
        if (otherCapture) {
            addOption(options, "Stop transcription", service != null, () -> {
                if (service != null) service.requestStop();
            });
        }
        if (showingX) {
            if (displayedLive != null && displayedLive.running) {
                addOption(options, "Stop transcription", service != null && !displayedLive.stopping, () -> {
                    if (service != null) service.requestStop();
                });
            } else {
                boolean ready = service != null && !state.fileRunning && displayedLive != null && !displayedLive.loading;
                addOption(options, "Transcribe live", endedSpace == null && !otherCapture && ready && !displayedLive.choose, () -> requestXCapture(false));
                addOption(options, "Saved transcripts", ready && (displayedLive.duration > 0 || "space".equals(displayedLive.mediaKey)),
                        () -> service.findSpaces(displayedLive, true));
            }
            var target = displayedLive;
            if (target != null && endedSpace == null && (target.running || target.text.hasFinalizedCoverage() || target.choose)) {
                addOption(options, "Start fresh transcript",
                        !otherCapture && service != null && !state.fileRunning && !target.loading && !target.stopping, () -> {
                    if (target != currentLive() || service == null) return;
                    if (target.running) service.freshSpace(target);
                    else requestXCapture(true);
                });
            }
        }
        MenuItem keepOn = options.getMenu().add("Keep screen on while transcribing");
        keepOn.setCheckable(true).setChecked(keepsScreenOn());
        keepOn.setOnMenuItemClickListener(ignored -> {
            getSharedPreferences("display", MODE_PRIVATE).edit().putBoolean("keepScreenOn", !keepsScreenOn()).apply();
            updateScreenLock(PlaybackTranscriptService.latest());
            return true;
        });
        addOption(options, "Offline AI", true, this::showOfflineAi);
        addOption(options, "Media playback access", true, this::openMediaAccess);
        if (showingX) {
            options.show();
            return;
        }
        boolean available = canTranscribe(state);
        if (state.transcript.hasSpeech) {
            addOption(options, "Transcribe on device", available, this::requestLocalTranscript);
        }
        addOption(options, "Transcribe with Gemini", available, this::requestGeminiTranscript);
        addOption(options, "Clear transcript", service != null && state.canClear, this::confirmClearTranscript);
        addOption(options, "Gemini API key", !state.fileRunning, () -> askForGeminiKey(false));
        options.show();
    }

    private boolean keepsScreenOn() {
        return getSharedPreferences("display", MODE_PRIVATE).getBoolean("keepScreenOn", true);
    }

    // Android only honors this while Audia is visible, and clears it with the window.
    private void updateScreenLock(PlaybackTranscriptService.Snapshot state) {
        boolean transcribing = state.active || PlaybackTranscriptService.capturing()
                || (state.fileRunning && state.scanPercent < 0);
        getWindow().getDecorView().setKeepScreenOn(transcribing && keepsScreenOn());
    }

    private static void addOption(PopupMenu options, String label, boolean enabled, Runnable action) {
        MenuItem item = options.getMenu().add(label);
        item.setEnabled(enabled);
        item.setOnMenuItemClickListener(ignored -> {
            action.run();
            return true;
        });
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putParcelable("pendingX", pendingX);
        out.putParcelable("pendingAudio", pendingAudio);
        out.putString("sharedLink", sharedLink == null ? null : sharedLink.url());
        out.putBoolean("deferredLink", waitForDuration);
        out.putString("linkCaption", linkCaption);
    }

    private void dismissSpaceChoices() {
        if (spaceDialog != null) spaceDialog.dismiss();
        spaceDialog = null;
    }

    private void showSpaceChoices(PlaybackTranscriptService.XLive target) {
        if (spaceDialog != null || service == null || isFinishing() || isDestroyed()) return;
        String[] labels = new String[target.choices.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = spaceLabel(target.choices.get(i));
        var choices = new AlertDialog.Builder(this)
                .setTitle(target.offered ? "Is this one of your saved Spaces?"
                        : "space".equals(target.mediaKey) ? "Saved X Spaces" : "Saved transcripts for this " + xPlayback.itemName())
                .setItems(labels, (dialog, index) -> {
                    if (service != null && currentLive() == target) service.chooseSpace(target, target.choices.get(index));
                })
                .setNegativeButton(target.offered ? "No" : "Cancel", null)
                .setOnDismissListener(dialog -> {
                    if (spaceDialog == dialog) spaceDialog = null;
                    if (target.offered || target.text.hasFinalizedCoverage()) target.choose = false;
                    if (target.offered && resumed) render(PlaybackTranscriptService.latest());
                });
        if (endedSpace == null) choices.setPositiveButton("Start fresh", (dialog, which) -> {
            if (currentLive() == target) requestXCapture(true);
        });
        spaceDialog = choices.show();
    }

    private void bindLanguageSource(boolean x) {
        String source = x ? xPlayback.preferenceName() : "antennapod";
        if (source.equals(languageSource)) return;
        languageSource = source;
        resumeQuestion.setText("Continue transcribing this " + (x ? xPlayback.itemName() : "episode") + "?");
        var preferences = getSharedPreferences(source, MODE_PRIVATE);
        SpeechLanguage[] choices = SpeechLanguage.values();
        int offset = x ? 0 : 1;
        String[] labels = new String[choices.length + offset];
        if (!x) labels[0] = "Auto";
        String last = preferences.getString("language", !x ? "AUTO" : "space".equals(source) ? SpeechLanguage.JAPANESE.name() : SpeechLanguage.ENGLISH.name());
        int selected = 0;
        for (int i = 0; i < choices.length; i++) {
            labels[i + offset] = choices[i].label;
            if (choices[i].name().equals(last)) selected = i + offset;
        }
        var adapter = new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        languageSpinner.setOnItemSelectedListener(null);
        languageSpinner.setAdapter(adapter);
        languageSpinner.setSelection(selected, false);
        languageSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int index, long id) {
                if (parent.getAdapter() != adapter || index != parent.getSelectedItemPosition()) return;
                String name = index < offset ? "AUTO" : choices[index - offset].name();
                preferences.edit().putString("language", name).apply();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
    }

    private SpeechLanguage podcastLanguage() {
        int index = languageSpinner.getSelectedItemPosition();
        return showingX || index <= 0 ? null : SpeechLanguage.values()[index - 1];
    }

    private void requestXCapture(boolean fresh) {
        if (!showingX || endedSpace != null || !xPlayback.available() || pendingX != null || PlaybackTranscriptService.capturing()) return;
        var target = currentLive();
        if (target == null || target != displayedLive) return;
        SpeechLanguage[] languages = SpeechLanguage.values();
        if (fresh) {
            String[] labels = new String[languages.length];
            for (int i = 0; i < labels.length; i++) labels[i] = languages[i].label;
            new AlertDialog.Builder(this).setTitle("Spoken language")
                    .setItems(labels, (dialog, index) -> {
                        if (target != currentLive() || pendingX != null || !showingX) return;
                        languageSpinner.setSelection(index);
                        beginCaptureRequest(true, languages[index]);
                    }).setNegativeButton("Cancel", null).show();
            return;
        }
        SpeechLanguage language = target.text.hasSpeech() && target.language != null
                ? target.language : languages[languageSpinner.getSelectedItemPosition()];
        beginCaptureRequest(false, language);
    }

    private void beginCaptureRequest(boolean fresh, SpeechLanguage language) {
        var request = xPlayback.captureRequest().putExtra("fresh", fresh);
        pendingX = request.putExtra("xLanguage", language.name());
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) askXCapture();
        else requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, X_AUDIO);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != X_AUDIO || pendingX == null) return;
        if (results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) askXCapture();
        else {
            pendingX = null;
            render(PlaybackTranscriptService.latest());
            toast("Allow audio access to capture playback.");
        }
    }

    private void askXCapture() {
        var manager = getSystemService(android.media.projection.MediaProjectionManager.class);
        startActivityForResult(manager.createScreenCaptureIntent(), X_CAPTURE);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != X_CAPTURE || pendingX == null) return;
        Intent request = pendingX;
        pendingX = null;
        if (result != RESULT_OK || data == null) {
            render(PlaybackTranscriptService.latest());
            return;
        }
        startForegroundService(PlaybackTranscriptService.startIntent(this, data, "x-live")
                .putExtras(request));
    }

    private void requestLocalTranscript() {
        requestLocalTranscript(transcriptRows.display.episodeId, null);
    }

    private void requestLocalTranscript(String episodeId, EpisodeTranscript.Range target) {
        if (showingX || episodeId == null || !episodeId.equals(transcriptRows.display.episodeId)) return;
        if (service == null || !service.transcribeLocally(episodeId, target, podcastLanguage())) {
            toast("Local transcription unavailable.");
        }
    }

    private void requestGeminiTranscript() {
        String key;
        try {
            key = new GeminiCredentials(this).load();
        } catch (java.security.GeneralSecurityException | java.io.IOException failure) {
            key = "";
        }
        if (key.isEmpty()) askForGeminiKey(true);
        else startGemini(key);
    }

    private void askForGeminiKey(boolean startAfterSave) {
        EditText keyInput = new EditText(this);
        keyInput.setSingleLine(true);
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyInput.setHint("Gemini API key");
        keyInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        LinearLayout form = new LinearLayout(this);
        form.setPadding(dp(20), 0, dp(20), 0);
        form.addView(keyInput, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Gemini API key")
                .setView(form)
                .setNegativeButton("Cancel", null)
                .setPositiveButton(startAfterSave ? "Transcribe" : "Save", null)
                .create();
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = keyInput.getText().toString().strip();
            if (value.isEmpty()) {
                keyInput.setError("Enter an API key");
                return;
            }
            try {
                new GeminiCredentials(this).save(value);
                dialog.dismiss();
                if (startAfterSave) startGemini(value);
            } catch (java.security.GeneralSecurityException | java.io.IOException failure) {
                keyInput.setError("Could not save the API key.");
            }
        }));
        dialog.show();
    }

    private void startGemini(String key) {
        if (service == null || !service.transcribeWithGemini(key, podcastLanguage())) {
            toast("Gemini unavailable for this episode.");
        }
    }

    private void confirmClearTranscript() {
        String episodeId = transcriptRows.display.episodeId;
        if (episodeId == null || service == null) return;
        new AlertDialog.Builder(this)
                .setTitle("Clear this transcript?")
                .setMessage("This can’t be undone.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear", (dialog, button) -> {
                    if (service != null) service.clearTranscript(episodeId);
                })
                .show();
    }

    private boolean canTranscribe(PlaybackTranscriptService.Snapshot state) {
        return service != null && !PlaybackTranscriptService.capturing() && !state.active && !state.finishing && !state.clearing
                && !state.fileRunning && service.hasEpisodeAudio();
    }

    // Playback updates repeatedly publish the same snapshot.
    private void warnOnce(String message) {
        if (!resumed) return;
        if (TextUtils.isEmpty(message)) {
            lastWarnings.remove(selectedSource);
        } else if (!message.equals(lastWarnings.put(selectedSource, message))) {
            toast(message);
        }
    }

    private void dismissLanguagePicker() {
        if (languageDialog != null) languageDialog.dismiss();
        languageDialog = null;
    }

    private void showLanguagePicker(String episodeId) {
        var choice = PlaybackTranscriptService.languageChoice(episodeId);
        if (choice == null || choice.isDone()) {
            dismissLanguagePicker();
            return;
        }
        if (languageDialog != null || isFinishing()) return;
        SpeechLanguage[] languages = SpeechLanguage.values();
        String[] labels = new String[languages.length];
        for (int i = 0; i < labels.length; i++) labels[i] = languages[i].label;
        languageDialog = new AlertDialog.Builder(this)
                .setTitle("Spoken language?")
                .setItems(labels, (dialog, index) -> choice.complete(languages[index]))
                .setNegativeButton("Cancel", (dialog, which) -> choice.complete(null))
                .setOnCancelListener(dialog -> choice.complete(null))
                .show();
    }

    private void render(PlaybackTranscriptService.Snapshot state) {
        updateScreenLock(state);
        AntennaPodPlayback.Sample current = service == null ? null : service.playbackSample();
        showingX = selectSource(current);
        boolean idle = !showingX && (current == null || current.episodeId == null)
                && state.transcript.episodeId == null && !state.active && !state.clearing;
        if (idle && playbackGuide.getVisibility() != View.VISIBLE && resumed) {
            playbackGuide.refresh(xPlayback.allowed());
        }
        playbackGuide.setVisibility(idle ? View.VISIBLE : View.GONE);
        bindLanguageSource(showingX);
        if (showingX && endedSpace == null && service != null) service.prepareSpace(xPlayback);
        var previous = displayedLive;
        displayedLive = showingX ? currentLive() : null;
        if (previous != displayedLive || !showingX) dismissSpaceChoices();
        if (showingX) {
            scanRow.setVisibility(View.GONE);
            dismissLanguagePicker();
            boolean running = displayedLive != null && displayedLive.running;
            boolean detached = displayedLive != null && displayedLive.detached;
            var display = displayedLive == null ? EpisodeTranscript.Display.EMPTY
                    : displayedLive.text.display(endedSpace != null || detached ? 0 : xPlayback.duration(), true);
            String hint = displayedLive == null ? "" : displayedLive.message;
            boolean loading = displayedLive == null || displayedLive.loading;
            boolean choose = !loading && displayedLive.choose;
            playerBar.showShare(display.hasSpeech && !loading && !choose);
            boolean offerCapture = endedSpace == null && !running && !loading && !choose
                    && (!display.hasSpeech || detached || displayedLive.text.needsSpaceCapture(xPlayback.duration()));
            resumeQuestion.setText(detached ? "Transcribe this recording separately?"
                    : "Continue transcribing this " + xPlayback.itemName() + "?");
            resumeRow.setVisibility(offerCapture && display.hasSpeech ? View.VISIBLE : View.GONE);
            // The permission dialog can open while onStart's service binding is in flight.
            boolean busy = PlaybackTranscriptService.capturing() && !running;
            resumeButton.setEnabled(!busy && !state.fileRunning && pendingX == null);
            String warning = busy ? "Transcribing another source." : displayedLive == null ? "" : displayedLive.warning;
            warnOnce(!warning.isEmpty() ? warning : !running && !"Capture stopped.".equals(hint) ? hint : "");
            transcriptionIndicators.showProgress(running, false, -1, true, false);
            String prompt = loading ? "Checking saved transcripts…"
                    : choose ? "Choose a saved transcript."
                    : state.fileRunning ? "Finish podcast transcription first." 
                    : xPlayback.notebook() ? "Transcribe this overview?"
                    : xPlayback.youtube() ? "Transcribe this video?" : "Transcribe this Space?";
            transcribe.setText(choose ? "Choose transcript" : "Transcribe");
            showTranscript(display, displayedLive == null ? null : displayedLive.draft, running,
                    true, !loading && (choose || (!busy && !state.fileRunning)) && service != null, !loading && !choose, prompt, hint);
            if (loading) transcribe.setVisibility(View.GONE);
            if (choose && pendingX == null && (sharedLink == null || !sharedLink.source().equals(selectedSource))) showSpaceChoices(displayedLive);
            return;
        }
        transcribe.setText("Transcribe");
        playerBar.showShare(state.transcript.hasSpeech && !state.clearing);
        boolean canResume = !state.active && !state.clearing && !state.fileRunning
                && state.transcript.remainingAudio() != null;
        resumeRow.setVisibility(canResume ? View.VISIBLE : View.GONE);
        if (canResume) {
            var sections = state.transcript.sections;
            resumeQuestion.setText(sections.get(sections.size() - 1).text);
        }
        resumeButton.setEnabled(canTranscribe(state));
        String id = state.transcript.episodeId;
        boolean offerScan = service != null && id != null && !state.fileRunning && !state.clearing
                && !state.active && !state.finishing && !PlaybackTranscriptService.capturing()
                && service.needsSoundScan(id);
        scanRow.setVisibility(offerScan ? View.VISIBLE : View.GONE);
        if (offerScan) {
            boolean cached = service.hasCachedAudio(id);
            boolean share = !cached && !service.hasEpisodeAudio();
            scanQuestion.setText(cached ? "Scan for sounds?" : share ? "Share the media file to scan."
                    : "Download audio to scan for sounds?");
            scanButton.setText(share ? "AntennaPod" : "Scan");
            scanButton.setEnabled(current != null && current.durationMs > 0);
        }
        showLanguagePicker(state.transcript.episodeId);
        boolean transcribingEpisode = state.active || (state.fileRunning && state.fileMessage != null);
        String warning = "";
        if (!state.clearing && !idle) {
            if (state.saveFailed) warning = "Some text wasn’t saved.";
            else if (!transcribingEpisode) {
                warning = state.fileMessage != null ? state.fileMessage : state.status;
                if ("Loading saved transcript…".equals(warning)
                        || (service != null && service.hasMismatch(id))) warning = "";
            }
        }
        warnOnce(warning);
        boolean scan = state.scanPercent >= 0;
        transcriptionIndicators.showProgress(transcribingEpisode || scan, state.downloading,
                scan ? state.scanPercent : state.fileProgressPercent, false, scan);
        playerBar.setEpisode(state.episode);
        boolean noAudio = service != null && !service.hasEpisodeAudio();
        showTranscript(state.transcript, state.draft, transcribingEpisode, state.transcript.episodeId != null,
                canTranscribe(state), !state.fileRunning && !state.clearing,
                noAudio ? "Missing episode audio URL."
                        : "Transcribe this episode?",
                state.downloading ? "Downloading audio…" : state.fileMessage);
    }

    private void showTranscript(EpisodeTranscript.Display display, EpisodeTranscript.Draft draft,
            boolean running, boolean loaded, boolean available, boolean allowLanguage, String prompt, String hint) {
        boolean linked = showingX ? displayedLive != null && displayedLive.hasSourceLink()
                : AntennaPodPlayback.hasEpisodeId(display.episodeId);
        String description = !linked ? "No source link saved"
                : showingX ? "Source link saved" : "Linked to AntennaPod episode";
        sourceLink.setVisibility(loaded ? View.VISIBLE : View.GONE);
        if (loaded && !description.equals(sourceLink.getContentDescription())) {
            sourceLink.setImageResource(linked ? R.drawable.ic_source_link : R.drawable.ic_source_unlinked);
            sourceLink.setContentDescription(description);
            sourceLink.setTooltipText(description);
        }
        boolean hasText = display.hasText(draft);
        boolean waiting = running && !hasText;
        boolean ask = loaded && !hasText && !running;
        languageRow.setVisibility(ask && allowLanguage ? View.VISIBLE : View.GONE);
        transcriptArea.setVisibility(hasText ? View.VISIBLE : View.GONE);
        if (!hasText) setFollowPaused(false);
        emptyTranscript.setVisibility(ask || waiting ? View.VISIBLE : View.GONE);
        transcribe.setVisibility(ask ? View.VISIBLE : View.GONE);
        if (waiting) {
            emptyPrompt.setTextSize(16);
            emptyPrompt.setTextColor(0xff696969);
            String text = TextUtils.isEmpty(hint) ? "Waiting for speech…" : hint;
            if (!text.contentEquals(emptyPrompt.getText())) emptyPrompt.setText(text);
        } else if (ask) {
            emptyPrompt.setTextSize(20);
            emptyPrompt.setTextColor(promptColors);
            emptyPrompt.setText(prompt);
            transcribe.setEnabled(available);
        }
        if (!hasText) stopFollowAnimation();
        // Set the mode before notifying ListView so inserting a gap draft cannot
        // queue a scroll to the end using the previous playback position.
        setBottomPinned(showingX && running && display.atBottom(livePosition(), draft));
        transcriptRows.show(display, draft, running);
        updatePlaybackProgress();
    }

    private void setBottomPinned(boolean pinned) {
        int mode = pinned && !followPaused ? AbsListView.TRANSCRIPT_MODE_ALWAYS_SCROLL : AbsListView.TRANSCRIPT_MODE_DISABLED;
        if (transcriptList.getTranscriptMode() != mode) {
            stopFollowAnimation();
            transcriptList.setTranscriptMode(mode);
            lastFollowedRow = -1;
        }
    }

    private PlaybackTranscriptService.XLive currentLive() {
        return endedSpace != null ? endedSpace : PlaybackTranscriptService.pageFor(xPlayback);
    }

    // Negative when the displayed text does not follow the player.
    private long livePosition() {
        return endedSpace != null || displayedLive == null || displayedLive.detached ? -1 : xPlayback.position();
    }

    private boolean canReplay() {
        return !showingX || (endedSpace == null && displayedLive != null && !displayedLive.detached && xPlayback.canSeek());
    }

    private void updatePlaybackProgress() {
        AntennaPodPlayback.Sample sample = service == null ? null : service.playbackSample();
        var previousEnded = endedSpace;
        if (showingX != selectSource(sample) || previousEnded != endedSpace) {
            render(PlaybackTranscriptService.latest());
            return;
        }
        if (showingX) {
            if (displayedLive != currentLive()) {
                render(PlaybackTranscriptService.latest());
                return;
            }
            if (endedSpace != null) playerBar.setEndedSpace(endedSpace.title);
            else playerBar.setXPlayback(xPlayback);
            if (displayedLive != null) {
                long position = livePosition();
                setBottomPinned(displayedLive.running && transcriptRows.display.atBottom(position, transcriptRows.draft));
                followPlayhead(transcriptRows.setPlayhead(displayedLive.text.episodeId, position));
            }
            return;
        }
        boolean loaded = sample != null && sample.episodeId != null;
        playerBar.setPlayback(sample);
        if (!loaded) {
            transcriptRows.setPlayhead(null, -1);
            lastFollowedRow = -1;
            return;
        }

        long position = Math.max(0, sample.positionMs);
        if (sample.durationMs > 0) position = Math.min(position, sample.durationMs);
        followPlayhead(transcriptRows.setPlayhead(sample.episodeId, position));
    }

    private void followPlayhead(int row) {
        if (followPaused) return;
        if (transcriptList.getTranscriptMode() == AbsListView.TRANSCRIPT_MODE_ALWAYS_SCROLL) {
            if (touchingTranscript || transcriptRows.getCount() == 0) return;
            // Partial drafts can grow in place without notifying the adapter.
            if (jumpToSource || transcriptList.canScrollVertically(1)) {
                jumpToSource = false;
                transcriptList.setSelectionFromTop(transcriptRows.getCount() - 1, 0);
            }
            return;
        }
        if (jumpToSource) {
            if (row < 0 || transcriptArea.getVisibility() != View.VISIBLE) return;
            // Discard ListView's remembered stable IDs and scroll anchor from the previous source.
            // Set the playhead before the first layout so no intermediate rows are drawn.
            jumpToSource = false;
            transcriptList.setAdapter(transcriptRows);
            transcriptList.setSelectionFromTop(row, transcriptList.getHeight() / 3);
            lastFollowedRow = row;
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (followAnimationUntilMs != 0 && now >= followAnimationUntilMs) stopFollowAnimation();
        int height = transcriptList.getHeight();
        if (row < 0 || transcriptArea.getVisibility() != View.VISIBLE
                || height <= 0 || transcriptList.getChildCount() == 0
                || touchingTranscript
                || followAnimationUntilMs != 0) return;
        View visible = transcriptList.getChildAt(row - transcriptList.getFirstVisiblePosition());
        boolean outside = visible == null || visible.getBottom() <= 0 || visible.getTop() >= height;
        if (outside || (row != lastFollowedRow && visible.getTop() > height * 2 / 3)) {
            int offset = height / 3;
            if (ValueAnimator.areAnimatorsEnabled()) {
                followAnimationUntilMs = now + FOLLOW_SCROLL_TIMEOUT_MS;
                if (visible == null) {
                    transcriptList.smoothScrollToPositionFromTop(row, offset, FOLLOW_SCROLL_MS);
                } else {
                    transcriptList.smoothScrollBy(
                            visible.getTop() - transcriptList.getPaddingTop() - offset, FOLLOW_SCROLL_MS);
                }
            } else {
                transcriptList.setSelectionFromTop(row, offset);
            }
        }
        lastFollowedRow = row;
    }

    private void beginBrowsing() {
        main.removeCallbacks(fadeScrollTime);
        scrollTime.animate().cancel();
        browsing = true;
        updateScrollTime(transcriptList.getFirstVisiblePosition());
    }

    private void updateScrollTime(int first) {
        if (first < 0 || first >= transcriptRows.getCount()) return;
        long ms = first == transcriptRows.draftIndex ? transcriptRows.draft.positionMs
                : transcriptRows.getItem(first).playbackPositionMs();
        if (ms < 0) return;
        if (scrollSecond != ms / 1000) {
            scrollSecond = ms / 1000;
            scrollTime.setText(EpisodeTranscript.clockTime(ms));
        }
        scrollTime.setAlpha(1f);
        scrollTime.setVisibility(View.VISIBLE);
    }

    private void scheduleTimeFade() {
        main.removeCallbacks(fadeScrollTime);
        main.postDelayed(fadeScrollTime, 1200);
    }

    private void hideScrollTime() {
        browsing = false;
        main.removeCallbacks(fadeScrollTime);
        scrollTime.animate().cancel();
        scrollTime.setVisibility(View.INVISIBLE);
    }

    private void setFollowPaused(boolean paused) {
        if (!paused) hideScrollTime();
        if (followPaused == paused) return;
        followPaused = paused;
        // ListView can scroll on a draft update before the next playback tick.
        if (paused) setBottomPinned(false);
        catchUp.setVisibility(paused ? View.VISIBLE : View.GONE);
        lastFollowedRow = -1;
    }

    private void catchUpToPlayback() {
        transcriptList.smoothScrollBy(0, 0);
        followAnimationUntilMs = 0;
        setFollowPaused(false);
        updatePlaybackProgress();
        if (transcriptList.getTranscriptMode() == AbsListView.TRANSCRIPT_MODE_ALWAYS_SCROLL) return;
        int row = transcriptRows.activeRow;
        if (row < 0) return;
        stopFollowAnimation();
        transcriptList.setSelectionFromTop(row, transcriptList.getHeight() / 3);
        lastFollowedRow = row;
    }

    private void stopFollowAnimation() {
        if (followAnimationUntilMs == 0) return;
        transcriptList.smoothScrollBy(0, 0);
        followAnimationUntilMs = 0;
    }

    private void replay(String episodeId, long positionMs, EpisodeTranscript.Range gap) {
        if (service == null || !service.replay(episodeId, positionMs, gap)) {
            toast("Can’t seek in this episode.");
        }
    }

    private final class TranscriptRow extends TextView {
        private final android.graphics.Paint divider = new android.graphics.Paint();
        boolean gap;
        private final android.graphics.Paint marker = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        SoundKind sound = SoundKind.UNKNOWN;
        boolean joinsPrevious;
        boolean joinsNext;
        boolean highlightGap;
        boolean beforeGap;

        String boundText;
        boolean boundRuby;
        EpisodeTranscript.WordSpan spoken;
        private final android.graphics.Path selection = new android.graphics.Path();

        // Redraw the original glyphs under a clip. Changing style spans mid-word
        // can split a shaping run and move the glyphs that follow it.
        private void drawSpoken(android.graphics.Canvas canvas) {
            var layout = getLayout();
            var paint = layout.getPaint();
            int color = paint.getColor();
            int save = canvas.save();
            try {
                canvas.translate(getCompoundPaddingLeft(), getTotalPaddingTop());
                paint.setColor(SPOKEN_WORD_TEXT);
                Spanned styled = getText() instanceof Spanned ? (Spanned) getText() : null;
                for (int start = spoken.start; start < spoken.end; ) {
                    int end = styled == null ? spoken.end :
                            styled.nextSpanTransition(start, spoken.end, ReplacementSpan.class);
                    // Ruby draws its own partial selections and shared reading.
                    if (styled == null || styled.getSpans(start, end, ReplacementSpan.class).length == 0) {
                        layout.getSelectionPath(start, end, selection);
                        int clip = canvas.save();
                        canvas.clipPath(selection);
                        canvas.drawColor(SPOKEN_WORD_BACKGROUND);
                        layout.draw(canvas);
                        canvas.restoreToCount(clip);
                    }
                    start = end;
                }
            } finally {
                paint.setColor(color);
                canvas.restoreToCount(save);
            }
        }

        TranscriptRow() {
            super(TranscriptActivity.this);
            marker.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                    11, getResources().getDisplayMetrics()));
            marker.setTypeface(android.graphics.Typeface.create("sans-serif-medium", 0));
            divider.setColor(0xffdbdfde);
            divider.setStrokeWidth(getResources().getDisplayMetrics().density);
        }

        @Override protected void onDraw(android.graphics.Canvas canvas) {
            if (highlightGap && !isActivated()) canvas.drawColor(GAP_BACKGROUND);
            super.onDraw(canvas);
            if (sound != SoundKind.SPEECH) {
                marker.setColor(sound.color);
                // Extend the rounded ends beyond the row clip at shared boundaries.
                float top = joinsPrevious ? -dp(3) : dp(7);
                float bottom = getHeight() + (joinsNext ? dp(3) : -dp(7));
                canvas.drawRoundRect(dp(5), top, dp(8), bottom, dp(3) / 2f, dp(3) / 2f, marker);
                if (!joinsPrevious) canvas.drawText(sound.label, dp(15), dp(7) - marker.ascent(), marker);
            }
            if (spoken != null && getLayout() != null) drawSpoken(canvas);
            if (gap && getLayout() != null && getLineCount() == 1) {
                float inset = dp(16);
                float end = (getWidth() - getLayout().getLineWidth(0)) / 2f - dp(12);
                float y = (getHeight() + getPaddingTop() - getPaddingBottom()) / 2f;
                if (end > inset) {
                    canvas.drawLine(inset, y, end, y, divider);
                    canvas.drawLine(getWidth() - end, y, getWidth() - inset, y, divider);
                }
            } else if (!gap && !beforeGap) {
                canvas.drawRect(joinsNext ? dp(15) : 0, getHeight() - dp(1), getWidth(), getHeight(), divider);
            }
        }
    }

    private final class TranscriptRows extends BaseAdapter {
        private final Furigana furigana = new Furigana(TranscriptActivity.this);
        private EpisodeTranscript.Display display = EpisodeTranscript.Display.EMPTY;
        private EpisodeTranscript.Draft draft;
        private final java.util.ArrayList<Integer> gapRows = new java.util.ArrayList<>();
        private int draftIndex = -1;
        private int activeRow = -1;
        private EpisodeTranscript.WordSpan activeWord;

        private boolean wasTranscribing;
        private EpisodeTranscript.Display beforeInsert;

        void show(EpisodeTranscript.Display updated, EpisodeTranscript.Draft updatedDraft, boolean running) {
            boolean sameEpisode = updated.episodeId != null && updated.episodeId.equals(display.episodeId);
            boolean animate = sameEpisode && (running || wasTranscribing) && draft == null;
            if (!sameEpisode) {
                setFollowPaused(false);
                lastFollowedRow = -1;
            }
            wasTranscribing = running;
            if (!sameEpisode || !updated.hasSpeech) beforeInsert = null;
            if (animate && updated.hasSpeech && updated != display && beforeInsert == null
                    && ValueAnimator.areAnimatorsEnabled()) {
                beforeInsert = display;
                // Compare only visible rows after ListView has rebound its recycled children.
                transcriptList.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                    @Override public boolean onPreDraw() {
                        transcriptList.getViewTreeObserver().removeOnPreDrawListener(this);
                        if (beforeInsert != null) animateNewSentences(beforeInsert);
                        beforeInsert = null;
                        return true;
                    }
                });
            }
            if (display == updated && draft == updatedDraft) return;
            if (display == updated && draft != null && updatedDraft != null
                    && draft.positionMs == updatedDraft.positionMs) {
                draft = updatedDraft;
                if (transcriptList.getTranscriptMode() == AbsListView.TRANSCRIPT_MODE_ALWAYS_SCROLL) {
                    notifyDataSetChanged();
                    return;
                }
                View visible = transcriptList.getChildAt(draftIndex - transcriptList.getFirstVisiblePosition());
                if (visible != null) getView(draftIndex, visible, transcriptList);
                return;
            }
            display = updated;
            draft = updatedDraft;
            draftIndex = draft == null ? -1 : display.draftIndex(draft.positionMs);
            gapRows.clear();
            for (int i = 0; i < getCount(); i++) {
                var section = getItem(i);
                if (section.showScrollbarMarker()) gapRows.add(i);
            }
            activeRow = -1;
            activeWord = null;
            notifyDataSetChanged();
        }

        private void animateNewSentences(EpisodeTranscript.Display previous) {
            int order = 0;
            for (int i = 0; i < transcriptList.getChildCount(); i++) {
                View row = transcriptList.getChildAt(i);
                EpisodeTranscript.Section sentence = (EpisodeTranscript.Section) row.getTag();
                if (sentence == null || sentence.gap != null || sentence.replayPositionMs < 0) continue;
                int old = previous.sectionAt(sentence.replayPositionMs);
                if (old >= 0 && previous.sections.get(old).replayPositionMs == sentence.replayPositionMs) continue;
                row.setAlpha(0f);
                row.setTranslationY(dp(8));
                row.animate().alpha(1f).translationY(0f).setDuration(240)
                        .setStartDelay(Math.min(order++, 4) * 35L)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
            }
        }

        int setPlayhead(String episodeId, long positionMs) {
            int row = -1;
            EpisodeTranscript.WordSpan word = null;
            if (episodeId != null && episodeId.equals(display.episodeId)) {
                int sectionIndex = display.sectionAt(positionMs);
                if (draft != null && positionMs >= draft.positionMs
                        && (sectionIndex <= draftIndex && (sectionIndex < draftIndex
                        || display.sections.get(sectionIndex).gap != null))) {
                    row = draftIndex;
                } else if (sectionIndex >= 0) {
                    row = draftIndex >= 0 && sectionIndex >= draftIndex ? sectionIndex + 1 : sectionIndex;
                    word = display.sections.get(sectionIndex).wordAt(positionMs);
                }
            }
            if (row == activeRow && word == activeWord) return row;
            int previousRow = activeRow;
            activeRow = row;
            activeWord = word;
            if (previousRow != row) refreshVisibleRow(previousRow);
            refreshVisibleRow(row);
            return row;
        }

        private void refreshVisibleRow(int index) {
            if (index < 0 || index >= getCount()) return;
            View visible = transcriptList.getChildAt(index - transcriptList.getFirstVisiblePosition());
            if (visible instanceof TranscriptRow && visible.getTag() == getItem(index)) {
                showText((TranscriptRow) visible, index, getItem(index).text);
            }
        }

        @Override public int getCount() {
            return display.sections.size() + (draft == null ? 0 : 1);
        }

        @Override public EpisodeTranscript.Section getItem(int index) {
            if (index == draftIndex) return draft.section;
            return display.sections.get(draftIndex >= 0 && index > draftIndex ? index - 1 : index);
        }

        @Override public long getItemId(int index) {
            EpisodeTranscript.Section section = getItem(index);
            if (index == draftIndex) return Long.MIN_VALUE + 1;
            return section.playbackPositionMs() * 2 + (section.gap == null ? 0 : 1);
        }

        @Override public boolean hasStableIds() {
            return true;
        }

        @Override public boolean areAllItemsEnabled() {
            return false;
        }

        @Override public boolean isEnabled(int index) {
            var section = getItem(index);
            return index != draftIndex && (section.gap == null
                    || (canReplay() && section.playbackPositionMs() >= 0));
        }

        @Override public View getView(int index, View recycled, ViewGroup parent) {
            TranscriptRow row = (TranscriptRow) recycled;
            if (row == null) {
                row = new TranscriptRow();
                row.setMinHeight(dp(48));
                StateListDrawable background = new StateListDrawable();
                background.addState(new int[]{android.R.attr.state_activated},
                        new ColorDrawable(ACTIVE_ROW_BACKGROUND));
                background.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
                row.setBackground(background);
            }

            EpisodeTranscript.Section section = getItem(index);
            if (row.getTag() != section && recycled != null) {
                row.animate().cancel();
                row.setAlpha(1f);
                row.setTranslationY(0f);
            }
            boolean isDraft = index == draftIndex;
            boolean isGap = section.gap != null;
            row.gap = isGap && !section.unfinished;
            row.highlightGap = section.highlightGap();
            EpisodeTranscript.Section next = index + 1 < getCount() ? getItem(index + 1) : null;
            row.beforeGap = next != null && next.gap != null && !next.unfinished;
            row.setGravity(isGap ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
            row.sound = section.sound;
            row.joinsPrevious = index > 0 && row.sound.joins(getItem(index - 1).sound);
            row.joinsNext = next != null && row.sound.joins(next.sound);
            int labelHeight = (int) Math.ceil(row.marker.descent() - row.marker.ascent());
            if (row.sound == SoundKind.SPEECH) row.setPadding(dp(12), dp(12), dp(12), dp(12));
            else row.setPadding(dp(15), dp(9) + (row.joinsPrevious ? 0 : labelHeight), dp(12), dp(9));
            row.invalidate();
            row.setTextSize(section.unfinished ? 14 : isGap ? 13 : 18);

            row.setTag(section);
            showText(row, index, section.text);
            String action = isDraft ? "Transcribing. " : isGap ? "" :
                    (canReplay() ? "Play sentence. " : "")
                    + (sentenceAccess == SentenceAccess.READY ? "Hold for translation and grammar. "
                    : sentenceAccess == SentenceAccess.SETUP ? "Hold to set up Gemini Nano. " : "");
            String prefix = row.sound == SoundKind.SPEECH || row.joinsPrevious ? "" : row.sound.label + ". ";
            row.setContentDescription(prefix + (isGap && isEnabled(index)
                    ? section.text + ". Play from here." : action + section.text));

            return row;
        }

        private void showText(TranscriptRow row, int index, String text) {
            boolean current = index == activeRow && !getItem(index).unfinished;
            if (current != row.isActivated()) {
                row.setActivated(current);
                row.setStateDescription(current ? "Current playback" : null);
            }
            EpisodeTranscript.Section section = getItem(index);
            if (section.gap != null) {
                row.boundText = null;
                row.spoken = null;
                String label = section.unfinished ? text : EpisodeTranscript.gapLabel(section.gap);
                SpannableString footer = new SpannableString(label);
                footer.setSpan(new ForegroundColorSpan(!section.highlightGap() || current ? 0xff696969 : 0xff785621), 0, label.length(),
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                row.setText(footer);
                return;
            }
            boolean ruby = index != draftIndex && display.japanese && JapaneseReadings.hasKanji(text);
            row.spoken = current ? activeWord : null;
            row.invalidate();
            if (text.equals(row.boundText) && ruby == row.boundRuby) return;
            row.boundText = text;
            row.boundRuby = ruby;
            if (!ruby) {
                row.setText(text);
                return;
            }
            SpannableString annotated = new SpannableString(text);
            furigana.apply(annotated, text, () -> row.spoken, () -> {
                if (isDestroyed()) return;
                for (int i = 0; i < transcriptList.getChildCount(); i++) {
                    int position = transcriptList.getFirstVisiblePosition() + i;
                    if (position < getCount() && text.equals(getItem(position).text)) {
                        ((TranscriptRow) transcriptList.getChildAt(i)).boundText = null;
                        refreshVisibleRow(position);
                    }
                }
            });
            row.setText(annotated);
        }
    }
}
