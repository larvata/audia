package local.scribe.livetranscript;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

final class ChatGptShare {
    static Intent prepare(Context context, String text, String filename) throws IOException {
        File directory = new File(context.getCacheDir(), "chatgpt");
        Files.createDirectories(directory.toPath());
        File[] old = directory.listFiles();
        long cutoff = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(24);
        if (old != null) for (File file : old) {
            if (file.lastModified() < cutoff) file.delete();
        }
        File file = File.createTempFile("audia-", ".txt", directory);
        Files.write(file.toPath(), text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".transcripts",
                file, filename);
        return new Intent(Intent.ACTION_SEND)
                .setPackage("com.openai.chatgpt")
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }
}
