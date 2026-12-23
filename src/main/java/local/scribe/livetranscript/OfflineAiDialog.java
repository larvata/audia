package local.scribe.livetranscript;

import android.app.Activity;
import android.app.AlertDialog;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.genai.common.DownloadCallback;
import com.google.mlkit.genai.common.FeatureStatus;
import com.google.mlkit.genai.prompt.Generation;
import com.google.mlkit.genai.prompt.GenerativeModel;
import com.google.mlkit.genai.prompt.java.GenerativeModelFutures;

import java.util.concurrent.ExecutionException;

final class OfflineAiDialog {
    private final Activity activity;
    private final java.util.function.Consumer<SentenceAccess> onAccess;
    private final AlertDialog dialog;
    private final Handler main = new Handler(Looper.getMainLooper());
    private GenerativeModel model;
    private GenerativeModelFutures client;
    private Button action;
    private boolean busy;

    OfflineAiDialog(Activity activity, java.util.function.Consumer<SentenceAccess> onAccess) {
        this.onAccess = onAccess;
        this.activity = activity;
        dialog = new AlertDialog.Builder(activity)
                .setTitle("Offline AI")
                .setMessage("Checking Gemini Nano…")
                .setNegativeButton("Close", null)
                .setPositiveButton("Download", null)
                .create();
    }

    void show() {
        dialog.setOnDismissListener(ignored -> {
            main.removeCallbacksAndMessages(null);
            if (!busy) release();
        });
        dialog.show();
        action = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        check();
    }

    private boolean visible() {
        return dialog.isShowing() && !activity.isFinishing() && !activity.isDestroyed();
    }

    private void check() {
        if (!visible() || busy) return;
        action.setVisibility(View.GONE);
        dialog.setMessage("Checking Gemini Nano…");
        try {
            if (client == null) {
                model = Generation.INSTANCE.getClient();
                client = GenerativeModelFutures.from(model);
            }
            watch(client.checkStatus(), false);
        } catch (RuntimeException e) {
            failed(false);
        }
    }

    private void showAction(String text, String label, Runnable task) {
        dialog.setMessage(text);
        action.setText(label);
        action.setOnClickListener(v -> task.run());
        action.setVisibility(View.VISIBLE);
    }

    private void status(int status) {
        onAccess.accept(SentenceAccess.forStatus(status));
        switch (status) {
            case FeatureStatus.AVAILABLE:
                dialog.setMessage("Gemini Nano is ready offline.");
                break;
            case FeatureStatus.DOWNLOADABLE:
                showAction("Download Gemini Nano for offline use? "
                        + "Wi-Fi required. May use several GB.", "Download", this::download);
                break;
            case FeatureStatus.DOWNLOADING:
                dialog.setMessage("Downloading Gemini Nano…");
                main.postDelayed(this::check, 3000);
                break;
            default:
                showAction("Gemini Nano unavailable. Transcription still works.",
                        "Check again", this::check);
        }
    }

    private void download() {
        if (busy) return;
        var cm = activity.getSystemService(ConnectivityManager.class);
        var net = cm.getNetworkCapabilities(cm.getActiveNetwork());
        if (net == null || !net.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || !net.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            showAction("Connect to Wi-Fi to download.", "Try again", this::download);
            return;
        }
        action.setVisibility(View.GONE);
        dialog.setMessage("Preparing download…");
        try {
            watch(client.download(new DownloadCallback() {
                private volatile long total;
                @Override public void onDownloadStarted(long bytes) {
                    total = bytes;
                    onDownloadProgress(0);
                }
                @Override public void onDownloadProgress(long bytes) {
                    String progress = total > 0 ? " " + Math.min(100, (int) (100.0 * bytes / total)) + "%" : "…";
                    main.post(() -> {
                        if (visible() && busy) dialog.setMessage("Downloading Gemini Nano" + progress);
                    });
                }
            }), true);
        } catch (RuntimeException e) {
            failed(true);
        }
    }

    private void watch(ListenableFuture<?> operation, boolean download) {
        busy = true;
        operation.addListener(() -> {
            busy = false;
            if (!visible()) {
                release();
                return;
            }
            try {
                Object result = operation.get();
                if (download) check();
                else status((Integer) result);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failed(download);
            } catch (ExecutionException | RuntimeException e) {
                failed(download);
            }
        }, activity.getMainExecutor());
    }

    private void failed(boolean download) {
        release();
        showAction(download ? "Download failed. Check Wi-Fi and storage."
                : "Can’t check Gemini Nano. Update Android AICore.", "Retry", this::check);
    }

    private void release() {
        if (model != null) model.close();
        client = null;
        model = null;
    }
}
