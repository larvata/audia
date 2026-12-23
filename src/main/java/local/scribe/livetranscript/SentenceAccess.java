package local.scribe.livetranscript;

import android.app.Activity;
import com.google.mlkit.genai.common.FeatureStatus;
import com.google.mlkit.genai.prompt.Generation;
import com.google.mlkit.genai.prompt.GenerativeModel;
import com.google.mlkit.genai.prompt.java.GenerativeModelFutures;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

enum SentenceAccess {
    DISABLED, SETUP, READY;

    static SentenceAccess forStatus(int status) {
        switch (status) {
            case FeatureStatus.AVAILABLE: return READY;
            case FeatureStatus.DOWNLOADABLE:
            case FeatureStatus.DOWNLOADING: return SETUP;
            default: return DISABLED;
        }
    }

    static void check(Activity activity, Consumer<SentenceAccess> result) {
        GenerativeModel model;
        try {
            model = Generation.INSTANCE.getClient();
        } catch (RuntimeException unavailable) {
            result.accept(DISABLED);
            return;
        }
        try {
            var task = GenerativeModelFutures.from(model).checkStatus();
            task.addListener(() -> {
                SentenceAccess access = DISABLED;
                try {
                    access = forStatus(task.get());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException | RuntimeException unavailable) {
                    // A later foreground check can recover from a temporary AICore failure.
                } finally {
                    model.close();
                }
                if (!activity.isDestroyed() && !activity.isFinishing()) result.accept(access);
            }, activity.getMainExecutor());
        } catch (RuntimeException unavailable) {
            model.close();
            result.accept(DISABLED);
        }
    }
}
