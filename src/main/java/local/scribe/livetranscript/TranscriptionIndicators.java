package local.scribe.livetranscript;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;

final class TranscriptionIndicators extends LinearLayout {
    private static final int BEATS = 2 * SoundScanIcon.COUNT;
    private static final int ACCENT = 0xff008577;

    private boolean space;
    private boolean spinning;
    private final ProgressBar ring;
    private final StageIcon ringIcon;
    private final ValueAnimator pulse;
    private boolean visible;
    private boolean downloading;
    private boolean scanning;

    TranscriptionIndicators(Context context) {
        super(context);
        setGravity(Gravity.CENTER);
        setContentDescription("Transcribing episode");
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);

        FrameLayout circle = new FrameLayout(context);
        circle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        LayoutParams circleParams = new LayoutParams(dp(28), dp(28));
        addView(circle, circleParams);

        ring = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        ring.setProgressDrawable(context.getDrawable(R.drawable.transcription_progress_ring));
        ring.setPadding(0, 0, 0, 0);
        ring.setMax(100);
        ring.setVisibility(GONE);
        circle.addView(ring, new FrameLayout.LayoutParams(-1, -1));

        ringIcon = new StageIcon(context);
        circle.addView(ringIcon, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));

        pulse = ValueAnimator.ofFloat(0f, 1f);
        pulse.setDuration(900L * BEATS);
        pulse.setInterpolator(new LinearInterpolator());
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.addUpdateListener(animation -> {
            float phase = animation.getAnimatedFraction() * BEATS;
            if (spinning) ring.setRotation(360f * (phase % 1f));
            ringIcon.setPhase(phase);
        });
        setVisibility(GONE);
    }

    void showProgress(boolean active, boolean download, int percent, boolean forSpace, boolean scan) {
        if (space != forSpace) {
            space = forSpace;
            ring.setProgressDrawable(getContext().getDrawable(space
                    ? R.drawable.space_capture_ring : R.drawable.transcription_progress_ring));
            ring.setVisibility(GONE);
        }
        boolean wasMeasured = !spinning && scanning == scan && downloading == download && ring.getVisibility() == VISIBLE;
        boolean measured = active && percent >= 0;
        if (downloading != download || scanning != scan) {
            if (scan && !scanning) {
                if (pulse.isStarted()) pulse.setCurrentPlayTime(0);
                ringIcon.setPhase(0);
            }
            scanning = scan;
            downloading = download;
            ringIcon.invalidate();
        }
        setTooltipText(scan ? "Stop sound scan" : "Stop transcription");
        setContentDescription((scan ? "Scanning sounds" : space ? "Transcribing live playback" :
                download ? "Downloading episode" : "Transcribing episode") + ". Tap to stop.");
        if (!active) setVisibility(GONE);
        ring.setVisibility(active ? VISIBLE : GONE);
        if (spinning != (active && !measured && !space)) {
            spinning = active && !measured && !space;
            ring.setRotation(0f);
            if (spinning) ring.setProgress(25, false);
        }
        if (measured && (!wasMeasured || ring.getProgress() != percent)) {
            ring.setProgress(percent, wasMeasured);
            String label = percent + "%";
            setStateDescription(label);
        } else if (!measured && getStateDescription() != null) {
            setStateDescription(null);
        }
        if (active) setVisibility(VISIBLE);
        updatePulse();
    }

    @Override public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        visible = isVisible;
        updatePulse();
    }

    @Override protected void onDetachedFromWindow() {
        visible = false;
        pulse.cancel();
        super.onDetachedFromWindow();
    }

    private void updatePulse() {
        boolean animate = visible && ValueAnimator.areAnimatorsEnabled();
        if (animate && !pulse.isStarted()) pulse.start();
        else if (!animate && pulse.isStarted()) pulse.cancel();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final class StageIcon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final SoundScanIcon scanIcon = new SoundScanIcon(ACCENT);
        private float phase;

        StageIcon(Context context) {
            super(context);
            paint.setColor(ACCENT);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(1.8f);
        }

        void setPhase(float phase) {
            this.phase = phase;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.scale(getWidth() / 16f, getHeight() / 16f);
            double angle = phase * 2 * Math.PI;
            if (scanning) {
                scanIcon.draw(canvas, phase);
            } else if (downloading) {
                float tip = 10f - (float) Math.cos(angle);
                canvas.drawLine(8, tip - 7, 8, tip, paint);
                canvas.drawLine(4, tip - 4, 8, tip, paint);
                canvas.drawLine(12, tip - 4, 8, tip, paint);
                canvas.drawLine(3, 14, 13, 14, paint);
            } else {
                for (int i = -2; i <= 2; i++) {
                    float x = 8 + 3 * i;
                    float height = 1 + (5 - 2 * Math.abs(i))
                            * (0.64f + 0.36f * (float) Math.cos(angle - i * 1.5));
                    canvas.drawLine(x, 8 - height, x, 8 + height, paint);
                }
            }
        }
    }
}
