package local.scribe.livetranscript;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.Spannable;
import java.util.function.Supplier;
import android.text.style.ReplacementSpan;
import android.util.LruCache;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class Furigana {
    private final LruCache<String, List<JapaneseReadings.Reading>> cache = new LruCache<>(512);
    private final Set<String> pending = new HashSet<>();

    private final Mecari mecari;

    Furigana(android.content.Context context) {
        mecari = new Mecari(context);
    }

    void close() { mecari.close(); }

    void apply(Spannable text, String sentence, Supplier<EpisodeTranscript.WordSpan> spoken, Runnable refresh) {
        var readings = cache.get(sentence);
        if (readings == null) {
            if (!pending.add(sentence)) return;
            mecari.lookup(sentence, result -> {
                cache.put(sentence, result);
                pending.remove(sentence);
                // The row already displays the original text without annotations.
                if (!result.isEmpty()) refresh.run();
            });
            return;
        }
        for (var r : readings) {
            text.setSpan(new Ruby(r.kana, spoken), r.start, r.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private static final class Ruby extends ReplacementSpan {
        private final String kana;
        private final Supplier<EpisodeTranscript.WordSpan> spoken;

        Ruby(String kana, Supplier<EpisodeTranscript.WordSpan> spoken) {
            this.kana = kana;
            this.spoken = spoken;
        }

        private Paint annotation(Paint base) {
            Paint small = new Paint(base);
            small.setTextSize(base.getTextSize() * 0.52f);
            small.setColor(0xff586368);
            return small;
        }

        @Override public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            Paint small = annotation(paint);
            if (fm != null) {
                paint.getFontMetricsInt(fm);
                int extra = (int) Math.ceil(small.descent() - small.ascent());
                fm.ascent -= extra;
                fm.top -= extra;
            }
            return (int) Math.ceil(Math.max(paint.measureText(text, start, end),
                    small.measureText(kana) + paint.getTextSize() * 0.12f));
        }

        @Override public void draw(Canvas canvas, CharSequence text, int start, int end,
                float x, int top, int y, int bottom, Paint paint) {
            Paint small = annotation(paint);
            float center = x + getSize(paint, text, start, end, null) / 2f;
            float rubyWidth = small.measureText(kana);
            float rubyLeft = center - rubyWidth / 2f;
            float rubyBaseline = y + paint.ascent() - small.descent();
            float left = center - paint.measureText(text, start, end) / 2f;
            canvas.drawText(text, start, end, left, y, paint);
            var active = spoken.get();
            if (active != null && active.start < end && active.end > start) {
                float x1 = left + paint.measureText(text, start, Math.max(start, active.start));
                float x2 = left + paint.measureText(text, start, Math.min(end, active.end));
                Paint word = new Paint(paint);
                word.setColor(TranscriptActivity.SPOKEN_WORD_BACKGROUND);
                canvas.drawRect(x1, y + paint.ascent(), x2, y + paint.descent(), word);
                // A shared reading has no individual kana timestamps.
                canvas.drawRect(Math.min(x1, rubyLeft), rubyBaseline + small.ascent(),
                        Math.max(x2, rubyLeft + rubyWidth), y + paint.ascent(), word);
                word.setColor(TranscriptActivity.SPOKEN_WORD_TEXT);
                small.setColor(word.getColor());
                int save = canvas.save();
                canvas.clipRect(x1, top, x2, bottom);
                canvas.drawText(text, start, end, left, y, word);
                canvas.restoreToCount(save);
            }
            canvas.drawText(kana, rubyLeft, rubyBaseline, small);
        }
    }
}
