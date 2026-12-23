package local.scribe.livetranscript;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

// Decorative cycle, independent of the classified audio and the measured ring.
final class SoundScanIcon {
    static final int COUNT = 5;
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    SoundScanIcon(int color) {
        ink.setColor(color);
        ink.setStrokeWidth(1.55f);
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStrokeJoin(Paint.Join.ROUND);
    }

    // One icon lasts two beats. Cross-fade during the final third of a beat.
    void draw(Canvas canvas, float beats) {
        int index = (int) (beats / 2);
        float phase = beats - 2 * index;
        float blend = Math.max(0, 3 * phase - 5);
        blend = blend * blend * (3 - 2 * blend);
        double angle = phase * 2 * Math.PI;
        glyph(canvas, index % COUNT, angle, 1 - blend, -1);
        if (blend > 0) glyph(canvas, (index + 1) % COUNT, angle, blend, 1);
    }

    private void glyph(Canvas c, int index, double angle, float alpha, int direction) {
        int save = c.save();
        float scale = .72f + .28f * alpha;
        c.translate(0, direction * 3 * (1 - alpha));
        c.scale(scale, scale, 8, 8);
        ink.setAlpha(Math.round(255 * alpha));
        ink.setStyle(Paint.Style.STROKE);
        float pulse = (float) Math.sin(angle);
        switch (index) {
            case 0: music(c, pulse); break;
            case 1: speech(c, angle); break;
            case 2: laughter(c, pulse); break;
            case 3: bird(c, pulse); break;
            case 4: waves(c, angle); break;
        }
        c.restoreToCount(save);
    }

    private void music(Canvas c, float pulse) {
        c.rotate(6 * pulse, 8, 8);
        c.translate(0, -.55f * pulse);
        path.rewind();
        path.moveTo(5.4f, 12);
        path.lineTo(5.4f, 4);
        path.lineTo(12.9f, 2.4f);
        path.lineTo(12.9f, 10.5f);
        c.drawPath(path, ink);
        ink.setStyle(Paint.Style.FILL);
        c.drawOval(1, 10, 6.2f, 14.3f, ink);
        c.drawOval(8.5f, 8.5f, 13.7f, 12.8f, ink);
    }

    private void speech(Canvas c, double angle) {
        path.rewind();
        path.moveTo(4, 11.6f);
        path.quadTo(1.3f, 11, 1.3f, 7);
        path.cubicTo(1.3f, .5f, 14.7f, .5f, 14.7f, 7);
        path.quadTo(14.7f, 12.3f, 7.4f, 12.3f);
        path.lineTo(3.3f, 14.3f);
        path.close();
        c.drawPath(path, ink);
        ink.setStyle(Paint.Style.FILL);
        for (int i = -1; i <= 1; i++) {
            float lift = (float) Math.sin(angle - i * 1.6);
            c.drawCircle(8 + i * 3.3f, 7.4f - lift, 1, ink);
        }
    }

    private void laughter(Canvas c, float pulse) {
        c.translate(0, -.5f * pulse);
        c.drawCircle(8, 8, 6.6f, ink);
        for (int x = 5; x <= 11; x += 6) {
            c.drawArc(x - 1.2f, 5, x + 1.2f, 8, 195, 150, false, ink);
        }
        path.rewind();
        path.moveTo(4.6f, 8.7f);
        path.cubicTo(5, 13 + pulse, 11, 13 + pulse, 11.4f, 8.7f);
        path.close();
        ink.setStyle(Paint.Style.FILL);
        c.drawPath(path, ink);
    }

    private void bird(Canvas c, float pulse) {
        path.rewind();
        path.moveTo(1.4f, 9.7f);
        path.quadTo(5, 9.7f, 6.3f, 5.5f);
        path.cubicTo(7.6f, 1.4f, 13.4f, 2.3f, 13.1f, 6);
        path.lineTo(15, 7);
        path.lineTo(12.8f, 7.7f);
        path.quadTo(10.7f, 16.6f, 1.4f, 12.8f);
        path.lineTo(3, 11.6f);
        path.close();
        c.drawPath(path, ink);
        c.drawCircle(10.4f, 5.8f, .25f, ink);
        path.rewind();
        path.moveTo(8.8f, 9);
        path.quadTo(6, 13, 2.5f, 4.5f + 2 * pulse);
        path.lineTo(7.5f, 7.3f);
        ink.setStyle(Paint.Style.FILL);
        c.drawPath(path, ink);
    }

    private void waves(Canvas c, double angle) {
        for (int row = 0; row < 3; row++) {
            path.rewind();
            for (int i = 0; i <= 24; i++) {
                float x = 2 + i * .5f;
                float y = 4 + row * 4 + 1.15f * (float) Math.sin(i * Math.PI / 12 - angle + row * .55);
                if (i == 0) path.moveTo(x, y);
                else path.lineTo(x, y);
            }
            c.drawPath(path, ink);
        }
    }
}
