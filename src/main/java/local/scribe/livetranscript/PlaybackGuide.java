package local.scribe.livetranscript;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.function.Consumer;

final class PlaybackGuide extends ScrollView {
    private final LinearLayout content;
    private final Consumer<String> open;
    private final Runnable settings;

    PlaybackGuide(Context context, Consumer<String> open, Runnable settings) {
        super(context);
        this.open = open;
        this.settings = settings;
        setVisibility(GONE);
        setFillViewport(true);
        var center = new LinearLayout(context);
        center.setGravity(Gravity.CENTER);
        center.setPadding(dp(24), dp(18), dp(24), dp(28));
        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        center.addView(content, new LinearLayout.LayoutParams(-1, -2));
        addView(center, new LayoutParams(-1, -2));
    }

    @Override protected void onMeasure(int width, int height) {
        super.onMeasure(MeasureSpec.makeMeasureSpec(Math.min(dp(392), MeasureSpec.getSize(width)),
                MeasureSpec.EXACTLY), height);
    }

    // Chrome remains the media-session owner. The installed X launcher varies by device.
    static String launcherPackage(PackageManager pm, String source) {
        if (!SourcePager.CHROME.equals(source)) return source;
        var link = new Intent(Intent.ACTION_VIEW, Uri.parse("https://x.com/home"))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        for (var match : pm.queryIntentActivities(link, PackageManager.ResolveInfoFlags.of(0))) {
            String name = match.activityInfo.packageName;
            if (name.startsWith("org.chromium.webapk.") && pm.getLaunchIntentForPackage(name) != null) {
                return name;
            }
        }
        return source;
    }

    void refresh(boolean allowed) {
        content.removeAllViews();
        var icon = new ImageView(getContext());
        icon.setImageResource(R.drawable.ic_x_audio);
        icon.setColorFilter(0xff00796c);
        icon.setBackground(background(0xffe0f3ef, 32));
        content.addView(icon, new LinearLayout.LayoutParams(dp(60), dp(60)));
        var title = text("Choose a player", 23, 0xff203633);
        title.setTypeface(Typeface.create("sans-serif-medium", 0));
        title.setAccessibilityHeading(true);
        title.setPadding(0, dp(16), 0, dp(8));
        content.addView(title);
        var hint = text("Start playback, then return to Audia and tap Transcribe.", 16, 0xff536661);
        hint.setPadding(dp(6), 0, dp(6), dp(16));
        content.addView(hint);

        var pm = getContext().getPackageManager();
        boolean external = false;
        int count = 0;
        for (String name : SourcePager.ORDER) {
            String launcher = launcherPackage(pm, name);
            if (pm.getLaunchIntentForPackage(launcher) == null) continue;
            android.graphics.drawable.Drawable logo;
            try {
                logo = pm.getApplicationIcon(launcher);
            } catch (PackageManager.NameNotFoundException missing) {
                continue;
            }
            count++;
            external |= !SourcePager.PODCAST.equals(name);
            String label = SourcePager.CHROME.equals(launcher) ? "X Spaces in Chrome" : SourcePager.label(name);
            var row = new LinearLayout(getContext());
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(56));
            row.setPadding(dp(16), dp(8), dp(16), dp(8));
            row.setBackground(background(0xffffffff, 14));
            var image = new ImageView(getContext());
            image.setImageDrawable(logo);
            row.addView(image, new LinearLayout.LayoutParams(dp(32), dp(32)));
            var nameView = text(label, 16, 0xff203633);
            nameView.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            nameView.setPaddingRelative(dp(14), 0, dp(6), 0);
            row.addView(nameView, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(text("›", 24, 0xff54706a));
            row.setContentDescription("Open " + label);
            row.setOnClickListener(v -> open.accept(name));
            var ripple = new TypedValue();
            if (getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                row.setForeground(getContext().getDrawable(ripple.resourceId));
                row.setClipToOutline(true);
            }
            var params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = dp(8);
            content.addView(row, params);
        }
        if (count == 0) {
            title.setText("Install a player");
            hint.setText("Play audio in AntennaPod, YouTube, NotebookLM or X Spaces in Chrome. Then return to Audia.");
        } else if (external && !allowed) {
            var access = text("Allow notification access to detect playback outside AntennaPod.", 14, 0xff00695c);
            access.setPadding(dp(6), dp(18), dp(6), dp(8));
            access.setOnClickListener(v -> settings.run());
            content.addView(access);
        }
    }

    private TextView text(String value, int size, int color) {
        var label = new TextView(getContext());
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setGravity(Gravity.CENTER);
        return label;
    }

    private GradientDrawable background(int color, int radius) {
        var bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        return bg;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
