package local.scribe.livetranscript;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.genai.common.FeatureStatus;
import com.google.mlkit.genai.prompt.Generation;
import com.google.mlkit.genai.prompt.GenerativeModel;
import com.google.mlkit.genai.prompt.java.GenerativeModelFutures;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

final class SentenceSheet extends Dialog {
    private static final int TEAL = 0xff006f63;
    private static final android.util.LruCache<String,String> cache = new android.util.LruCache<>(120);
    private final TranscriptActivity host;
    private final String sentence;
    private final TextView translation, grammar, label;
    private final Button retry;
    private final ScrollView scroll;
    private final Spinner picker;
    private GenerativeModel model;
    private GenerativeModelFutures client;
    private ListenableFuture<?> pending;
    private String language;

    SentenceSheet(TranscriptActivity host, String sentence) {
        super(host, android.R.style.Theme_Material_Light_Dialog_NoActionBar);
        this.host = host;
        this.sentence = sentence;
        setOwnerActivity(host);
        var window = getWindow();
        window.setGravity(Gravity.BOTTOM);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        var root = new LinearLayout(host);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20),dp(10),dp(20),dp(20));
        var bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        float r = dp(22);
        bg.setCornerRadii(new float[]{r,r,r,r,0,0,0,0});
        root.setBackground(bg);
        var header = new LinearLayout(host);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(text("Explain in",14,0xff505956));
        picker = new Spinner(host, Spinner.MODE_DROPDOWN);
        picker.setContentDescription("Translation and explanation language");
        picker.setAdapter(new ArrayAdapter<>(host, android.R.layout.simple_spinner_dropdown_item, SentenceStudy.LANGUAGES));
        var prefs = host.getSharedPreferences("sentenceStudy", android.content.Context.MODE_PRIVATE);
        int selected = prefs.getInt("language",0);
        picker.setSelection(selected >= 0 && selected < SentenceStudy.LANGUAGES.length ? selected : 0);
        header.addView(picker,new LinearLayout.LayoutParams(0,dp(48),1));
        var close = text("×",27,0xff485450);
        close.setGravity(Gravity.CENTER);
        close.setContentDescription("Close");
        close.setOnClickListener(v -> dismiss());
        header.addView(close,dp(48),dp(48));
        root.addView(header);
        scroll = new ScrollView(host);
        var body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        var original = text(sentence,18,0xff202924);
        original.setPadding(0,dp(12),0,dp(14));
        original.setTextIsSelectable(true);
        body.addView(original);
        label = text("Translation",14,TEAL);
        body.addView(label);
        translation = result(body);
        body.addView(text("Grammar",14,TEAL));
        grammar = result(body);
        retry = new Button(host, null, android.R.attr.borderlessButtonStyle);
        retry.setAllCaps(false);
        retry.setTextColor(TEAL);
        retry.setVisibility(View.GONE);
        body.addView(retry);
        root.addView(text("Gemini Nano · On device · May make mistakes",12,0xff62706c));
        setContentView(root);
        setCanceledOnTouchOutside(true);
        setOnDismissListener(d -> stop());
        picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onNothingSelected(AdapterView<?> parent) {}
            public void onItemSelected(AdapterView<?> parent, View v, int index, long id) {
                String choice = SentenceStudy.LANGUAGES[index];
                if (choice.equals(language)) return;
                prefs.edit().putInt("language",index).apply();
                language = choice;
                start();
            }
        });
    }

    @Override public void show() {
        super.show();
        int height = host.getWindowManager().getCurrentWindowMetrics().getBounds().height();
        getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, (int)(height * 0.69));
    }

    private int dp(int n) { return Math.round(n * host.getResources().getDisplayMetrics().density); }
    private TextView text(String s,int size,int color) {
        TextView t = new TextView(host);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(size);
        t.setLineSpacing(0,1.12f);
        return t;
    }
    private TextView result(LinearLayout body) {
        var view = text("",16,0xff34413e);
        view.setPadding(0,dp(6),0,dp(20));
        view.setTextIsSelectable(true);
        body.addView(view);
        return view;
    }

    private void stop() {
        var task = pending;
        pending = null;
        if (task != null) task.cancel(true);
        if (model != null) model.close();
        model = null;
        client = null;
    }

    private void start() {
        stop();
        scroll.scrollTo(0,0);
        retry.setVisibility(View.GONE);
        boolean paraphrase = language.equals("English") && !JapaneseReadings.hasKana(sentence)
                && !JapaneseReadings.hasKanji(sentence);
        label.setText(paraphrase ? "Plain English" : "Translation");
        String translated = cache.get(SentenceStudy.prompt(sentence,language,false));
        String analysis = cache.get(SentenceStudy.prompt(sentence,language,true));
        translation.setText(translated == null ? "Translating…" : translated);
        grammar.setText(analysis == null ? "Analyzing…" : analysis);
        if (translated != null && analysis != null) return;
        try {
            model = Generation.INSTANCE.getClient();
            client = GenerativeModelFutures.from(model);
            watch(client.checkStatus(), status -> {
                if (status != FeatureStatus.AVAILABLE) failed(true);
                else generate(translated != null);
            });
        } catch (RuntimeException error) { failed(true); }
    }

    private void generate(boolean explain) {
        String prompt = SentenceStudy.prompt(sentence,language,explain);
        watch(client.generateContent(prompt), response -> {
            if (response.getCandidates().isEmpty()) { failed(false); return; }
            String answer = SentenceStudy.clean(response.getCandidates().get(0).getText());
            if (answer.isEmpty()) { failed(false); return; }
            cache.put(prompt,answer);
            (explain ? grammar : translation).setText(answer);
            if (!explain && cache.get(SentenceStudy.prompt(sentence,language,true)) == null) generate(true);
            else stop();
        });
    }

    private <T> void watch(ListenableFuture<T> task, Consumer<T> next) {
        pending = task;
        task.addListener(() -> {
            if (task != pending || !isShowing() || host.isDestroyed()) return;
            pending = null;
            try { next.accept(task.get()); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); failed(false); }
            catch (ExecutionException | RuntimeException e) { failed(false); }
        },host.getMainExecutor());
    }

    private void failed(boolean setup) {
        stop();
        String message = setup ? "Check Gemini Nano in Offline AI." : "No result. Try again.";
        if (cache.get(SentenceStudy.prompt(sentence,language,false)) == null) translation.setText(message);
        if (cache.get(SentenceStudy.prompt(sentence,language,true)) == null) grammar.setText(setup ? "" : message);
        retry.setText(setup ? "Offline AI" : "Retry");
        retry.setOnClickListener(v -> {
            if (setup) { dismiss(); host.showOfflineAi(); }
            else start();
        });
        retry.setVisibility(View.VISIBLE);
    }
}
