package local.scribe.livetranscript;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

final class TranscriptStore extends SQLiteOpenHelper {
    private static final String COVERAGE = "coverage";
    private static final String CAPTURED = "captured_audio";
    private static final String WORDS = "words";
    private static final String SENTENCE_BREAKS = "sentence_breaks";
    private static final String EPISODE = "episode_id";
    private static final String START = "start_ms";
    private static final String END = "end_ms";
    private static final String POSITION = "position_ms";
    private static final String TEXT = "text";

    private final Context context;

    TranscriptStore(Context context) {
        super(context, new File(context.getNoBackupFilesDir(), "transcripts.db").getAbsolutePath(), null, 11);
        this.context = context.getApplicationContext();
    }

    @Override public void onCreate(SQLiteDatabase db) {
        for (String table : List.of(COVERAGE, CAPTURED)) {
            db.execSQL("CREATE TABLE " + table + " (episode_id TEXT NOT NULL, start_ms INTEGER NOT NULL,"
                    + " end_ms INTEGER NOT NULL, PRIMARY KEY (episode_id, start_ms)) WITHOUT ROWID");
        }
        db.execSQL("CREATE TABLE words (episode_id TEXT NOT NULL, position_ms INTEGER NOT NULL,"
                + " text TEXT NOT NULL, end_ms INTEGER NOT NULL DEFAULT -1, engine INTEGER NOT NULL DEFAULT 1,"
                + " PRIMARY KEY (episode_id, position_ms)) WITHOUT ROWID");
        createSounds(db);
        createSentenceBreaks(db);
        createSpaceRuns(db);
        createSpaceLinks(db);
        addSpaceTitles(db);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (newVersion != 11 || oldVersion < 1 || oldVersion >= newVersion) {
            throw new IllegalStateException("Unsupported transcript database upgrade " + oldVersion + " to " + newVersion);
        }
        if (oldVersion < 10) upgradeToSounds(db, oldVersion);
        addSpaceTitles(db);
    }

    private void addSpaceTitles(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE space_runs ADD COLUMN title TEXT");
    }

    private void upgradeToSounds(SQLiteDatabase db, int oldVersion) {
        createSounds(db);
        if (oldVersion == 9) return;
        if (oldVersion < 7) db.execSQL("ALTER TABLE words ADD COLUMN engine INTEGER NOT NULL DEFAULT 1");
        if (oldVersion == 1) createSentenceBreaks(db);
        if (oldVersion < 3) db.execSQL("ALTER TABLE words ADD COLUMN end_ms INTEGER NOT NULL DEFAULT -1");
        if (oldVersion < 4) createSpaceRuns(db);
        else if (oldVersion < 6) {
            if (oldVersion == 4) db.execSQL("ALTER TABLE space_runs ADD COLUMN media_key TEXT NOT NULL DEFAULT 'space'");
            db.execSQL("ALTER TABLE space_runs ADD COLUMN language TEXT");
            // Older versions only remembered the most recent language for each player.
            db.execSQL("UPDATE space_runs SET language=CASE WHEN media_key='space' THEN ? ELSE ? END",
                    new Object[]{context.getSharedPreferences("space", Context.MODE_PRIVATE).getString("language", "JAPANESE"),
                            context.getSharedPreferences("youtube", Context.MODE_PRIVATE).getString("language", "ENGLISH")});
        }
        if (oldVersion == 8) {
            createPendingLinks(db);
            db.execSQL("INSERT INTO pending_links SELECT 'space',duration_ms,url FROM pending_space_links");
            db.execSQL("DROP TABLE pending_space_links");
            return;
        }
        createSpaceLinks(db);
        // v1.90 encoded the optional link in the lookup key. Keep every group intact.
        db.execSQL("INSERT OR IGNORE INTO space_links(group_id,url) SELECT group_id,"
                + " 'https://x.com/i/spaces/' || substr(media_key,7) FROM space_runs"
                + " WHERE media_key GLOB 'space:?*' ORDER BY created_ms DESC");
        db.execSQL("UPDATE space_runs SET media_key='space' WHERE media_key GLOB 'space:*'");
    }

    private void createSpaceLinks(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE space_links(group_id TEXT PRIMARY KEY, url TEXT NOT NULL)");
        createPendingLinks(db);
    }

    private void createPendingLinks(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE pending_links(media_key TEXT NOT NULL, duration_ms INTEGER NOT NULL,"
                + " url TEXT NOT NULL, PRIMARY KEY(media_key,duration_ms))");
    }

    private void createSpaceRuns(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE space_runs (episode_id TEXT PRIMARY KEY, group_id TEXT NOT NULL,"
                + " duration_ms INTEGER NOT NULL, created_ms INTEGER NOT NULL, media_key TEXT NOT NULL, language TEXT NOT NULL)");
        db.execSQL("CREATE INDEX space_duration ON space_runs(duration_ms, group_id)");
    }

    static final class SpaceChoice {
        final String group;
        final String url;
        final long created;
        final long duration;
        final String title;
        final String preview;

        final SpeechLanguage language;

        SpaceChoice(String group, String url, long created, long duration, String title, String preview, SpeechLanguage language) {
            this.language = language;
            this.group = group;
            this.url = url;
            this.created = created;
            this.duration = duration;
            this.title = title;
            this.preview = preview;
        }
    }

    void beginSpaceRun(String run, String group, long duration, String mediaKey, SpeechLanguage language, String title) {
        if (!LiveSpace.stored(mediaKey, duration)) return;
        getWritableDatabase().execSQL("INSERT INTO space_runs"
                + " (episode_id,group_id,duration_ms,created_ms,media_key,language,title) VALUES (?,?,?,?,?,?,?)",
                new Object[]{run, group, Math.max(0, duration), System.currentTimeMillis(), mediaKey, language.name(), title});
    }

    void saveSourceLink(long duration, String key, String group, String url) {
        SourceLink link = SourceLink.parse(url);
        if (duration <= 0 || link == null || !link.url().equals(url)
                || !link.matchesKey(key)) {
            throw new IllegalArgumentException("Invalid source link");
        }
        int tolerance = link.space() ? 1 : 0;
        SQLiteDatabase db = getWritableDatabase();
        if (group == null) {
            db.beginTransaction();
            try {
                db.execSQL("DELETE FROM pending_links WHERE media_key=? AND duration_ms BETWEEN ? AND ?",
                        new Object[]{key, duration - tolerance, duration + tolerance});
                db.execSQL("INSERT INTO pending_links VALUES (?,?,?)", new Object[]{key, duration, url});
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            return;
        }
        db.execSQL("INSERT OR REPLACE INTO space_links SELECT group_id, ? FROM space_runs"
                + " WHERE media_key=? AND group_id=? AND duration_ms BETWEEN ? AND ? LIMIT 1",
                new Object[]{url, key, group, duration - tolerance, duration + tolerance});
        if (android.database.DatabaseUtils.longForQuery(db, "SELECT changes()", null) != 1) {
            throw new IllegalArgumentException("Source or duration changed");
        }
    }

    boolean hasPendingLink(String key, long duration) {
        if (duration <= 0) return false;
        int tolerance = "space".equals(key) ? 1 : 0;
        // Match the same unambiguous candidate that attachPendingLink can consume.
        return android.database.DatabaseUtils.longForQuery(getReadableDatabase(),
                "SELECT COUNT(*) FROM pending_links WHERE media_key=? AND duration_ms BETWEEN ? AND ?",
                new String[]{key, Long.toString(duration - tolerance), Long.toString(duration + tolerance)}) == 1;
    }

    // Consume a pending link only after speech is saved. Cancelled captures keep it pending.
    private boolean attachPendingLink(SQLiteDatabase db, String run) {
        try (Cursor row = db.rawQuery("SELECT r.group_id,p.duration_ms,p.url,p.media_key FROM space_runs r"
                + " JOIN pending_links p ON p.media_key=r.media_key AND p.duration_ms BETWEEN r.duration_ms-1 AND r.duration_ms+1"
                + " WHERE (r.media_key='space' OR p.duration_ms=r.duration_ms) AND r.episode_id=? AND r.group_id=r.episode_id"
                + " AND NOT EXISTS (SELECT 1 FROM space_links l WHERE l.group_id=r.group_id)"
                + " AND EXISTS (SELECT 1 FROM words WHERE episode_id=r.episode_id)"
                + " ORDER BY abs(p.duration_ms-r.duration_ms) LIMIT 2", new String[]{run})) {
            if (row.getCount() != 1 || !row.moveToFirst()) return false;
            db.execSQL("INSERT INTO space_links VALUES (?,?)", new Object[]{row.getString(0), row.getString(2)});
            db.execSQL("DELETE FROM pending_links WHERE media_key=? AND duration_ms=?", new Object[]{row.getString(3), row.getLong(1)});
            return true;
        }
    }

    boolean hasSpaceLink(String group) {
        return android.database.DatabaseUtils.longForQuery(getReadableDatabase(),
                "SELECT EXISTS(SELECT 1 FROM space_links WHERE group_id=?)", new String[]{group}) != 0;
    }

    void separateSpaceRun(String run) {
        getWritableDatabase().execSQL("UPDATE space_runs SET group_id=episode_id WHERE episode_id=?",
                new Object[]{run});
    }

    List<SpaceChoice> spaces(long duration, String mediaKey, boolean browse) {
        boolean generic = "space".equals(mediaKey);
        boolean byDuration = !(browse && generic);
        if (byDuration && duration <= 0) return new ArrayList<>();
        // Chrome rounds the same duration to adjacent milliseconds.
        long tolerance = generic ? 1 : 0;
        String[] args = byDuration ? new String[]{mediaKey,
                Long.toString(duration - tolerance), Long.toString(duration + tolerance)} : new String[]{mediaKey};
        return choices(byDuration ? " AND duration_ms BETWEEN ? AND ?" : "", args);
    }

    List<SpaceChoice> liveSpaces(long sinceMs) {
        return choices(" AND duration_ms<=0 AND created_ms>=?", new String[]{LiveSpace.KEY, Long.toString(sinceMs)});
    }

    private List<SpaceChoice> choices(String filter, String[] args) {
        List<SpaceChoice> result = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor rows = db.rawQuery("SELECT group_id, MAX(created_ms), language, duration_ms,"
                + " (SELECT url FROM space_links l WHERE l.group_id=r.group_id), title FROM space_runs r"
                + " WHERE media_key=?" + filter
                + " AND EXISTS (SELECT 1 FROM words WHERE episode_id=r.episode_id)"
                + " GROUP BY group_id ORDER BY MAX(created_ms) DESC", args)) {
            while (rows.moveToNext()) {
                String group = rows.getString(0);
                StringBuilder preview = new StringBuilder();
                try (Cursor words = db.rawQuery("SELECT w.text FROM words w JOIN space_runs r"
                        + " ON w.episode_id=r.episode_id WHERE group_id=? ORDER BY created_ms,position_ms LIMIT 14",
                        new String[]{group})) {
                    while (words.moveToNext()) {
                        String word = words.getString(0);
                        if (preview.length() > 0 && !EpisodeTranscript.isCjk(word.codePointAt(0))) preview.append(' ');
                        preview.append(word);
                        if (preview.length() >= 50) break;
                    }
                }
                result.add(new SpaceChoice(group, rows.getString(4), rows.getLong(1), rows.getLong(3), rows.getString(5), preview.toString(), SpeechLanguage.valueOf(rows.getString(2))));
            }
        }
        return result;
    }

    EpisodeTranscript loadSpace(String group) {
        EpisodeTranscript merged = new EpisodeTranscript(group);
        try (Cursor runs = getReadableDatabase().rawQuery(
                "SELECT episode_id FROM space_runs WHERE group_id=? ORDER BY created_ms, rowid", new String[]{group})) {
            while (runs.moveToNext()) merged.include(load(runs.getString(0)));
        }
        return merged;
    }

    private void createSentenceBreaks(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE sentence_breaks (episode_id TEXT NOT NULL, position_ms INTEGER NOT NULL,"
                + " PRIMARY KEY (episode_id, position_ms)) WITHOUT ROWID");
    }

    private static void createSounds(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE sounds (episode_id TEXT NOT NULL, position_ms INTEGER NOT NULL,"
                + " kind TEXT NOT NULL, PRIMARY KEY (episode_id, position_ms)) WITHOUT ROWID");
    }

    void saveSounds(String id, java.util.Map<Long, SoundKind> labels) {
        if (labels.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try (var insert = db.compileStatement("INSERT OR REPLACE INTO sounds VALUES(?,?,?)")) {
            insert.bindString(1, id);
            for (var entry : labels.entrySet()) {
                insert.bindLong(2, entry.getKey());
                insert.bindString(3, entry.getValue().name());
                insert.execute();
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    EpisodeTranscript load(String episodeId) {
        SQLiteDatabase db = getReadableDatabase();
        List<Long> sentenceBreaks = new ArrayList<>();
        try (Cursor rows = db.query(SENTENCE_BREAKS, new String[]{POSITION}, EPISODE + "=?",
                new String[]{episodeId}, null, null, POSITION)) {
            while (rows.moveToNext()) sentenceBreaks.add(rows.getLong(0));
        }
        var transcript = EpisodeTranscript.restored(episodeId, readRanges(db, COVERAGE, episodeId),
                readRanges(db, CAPTURED, episodeId),
                readWords(episodeId, 0, Long.MAX_VALUE), sentenceBreaks);
        try (Cursor rows = db.rawQuery("SELECT position_ms,kind FROM sounds WHERE episode_id=?",
                new String[]{episodeId})) {
            while (rows.moveToNext()) transcript.sounds.put(rows.getLong(0), SoundKind.valueOf(rows.getString(1)));
        }
        return transcript;
    }

    List<EpisodeTranscript.Word> readWords(String episodeId, long startMs, long endMs) {
        List<EpisodeTranscript.Word> words = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().query(WORDS, new String[]{POSITION, END, TEXT, "engine"},
                "episode_id=? AND position_ms>=? AND position_ms<?",
                new String[]{episodeId, Long.toString(startMs), Long.toString(endMs)},
                null, null, POSITION)) {
            while (rows.moveToNext()) {
                words.add(new EpisodeTranscript.Word(rows.getLong(0), rows.getLong(1), rows.getString(2), 0, rows.getInt(3)));
            }
        }
        return words;
    }

    boolean isCovered(String episodeId, long startMs, long endMs) {
        try (Cursor rows = getReadableDatabase().query(COVERAGE, new String[]{END},
                "episode_id=? AND start_ms<=? AND end_ms>=?",
                new String[]{episodeId, Long.toString(startMs), Long.toString(endMs)},
                null, null, null, "1")) {
            return rows.moveToFirst();
        }
    }

    private List<EpisodeTranscript.Range> readRanges(SQLiteDatabase db, String table, String episodeId) {
        List<EpisodeTranscript.Range> ranges = new ArrayList<>();
        try (Cursor rows = db.query(table, new String[]{START, END}, EPISODE + "=?",
                new String[]{episodeId}, null, null, START)) {
            while (rows.moveToNext()) ranges.add(new EpisodeTranscript.Range(rows.getLong(0), rows.getLong(1)));
        }
        return ranges;
    }

    void clear(String episodeId) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (String table : List.of(WORDS, COVERAGE, CAPTURED, SENTENCE_BREAKS, "sounds")) {
                db.delete(table, EPISODE + "=?", new String[]{episodeId});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    // Return true only when this write attached a previously pending source link.
    boolean save(String episodeId, EpisodeTranscript.Change change, EpisodeTranscript.Range captured) {
        if (change == null && captured == null) return false;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            saveChange(db, episodeId, change);
            boolean attached = change != null && episodeId.startsWith("space:") && attachPendingLink(db, episodeId);
            if (captured != null) mergeRange(db, CAPTURED, episodeId, captured);
            db.setTransactionSuccessful();
            return attached;
        } finally {
            db.endTransaction();
        }
    }

    EpisodeTranscript saveLocal(String episodeId, long startMs, long endMs, List<EpisodeTranscript.Range> gaps,
            List<EpisodeTranscript.Word> words) {
        EpisodeTranscript next = load(episodeId);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            // Attempts are separate from coverage so missed speech stays retryable.
            next.recordCapturedAudio(startMs, endMs);
            mergeRange(db, CAPTURED, episodeId, new EpisodeTranscript.Range(startMs, endMs));
            boolean reopened = false;
            for (EpisodeTranscript.Range gap : gaps) {
                reopened |= next.reopenGap(gap);
            }
            List<EpisodeTranscript.Change> changes = new ArrayList<>();
            long position = startMs;
            for (EpisodeTranscript.Range gap : gaps) {
                addMergedChange(next, changes, position, gap.startMs, words);
                position = gap.endMs;
            }
            addMergedChange(next, changes, position, endMs, words);

            for (EpisodeTranscript.Range gap : gaps) {
                EpisodeTranscript.Change boundaries = next.preserveTappedGap(gap);
                if (boundaries != null) changes.add(boundaries);
            }
            for (EpisodeTranscript.Change change : changes) saveChange(db, episodeId, change);
            if (reopened) {
                db.delete(COVERAGE, EPISODE + "=?", new String[]{episodeId});
                for (EpisodeTranscript.Range range : next.finalizedRanges()) {
                    insertRange(db, COVERAGE, episodeId, range.startMs, range.endMs);
                }
            }
            db.setTransactionSuccessful();
            return next;
        } finally {
            db.endTransaction();
        }
    }

    private static void addMergedChange(EpisodeTranscript transcript, List<EpisodeTranscript.Change> changes,
            long startMs, long endMs, List<EpisodeTranscript.Word> words) {
        EpisodeTranscript.Change change = transcript.merge(startMs, endMs, words);
        if (change != null) changes.add(change);
    }

    private void saveChange(SQLiteDatabase db, String episodeId, EpisodeTranscript.Change change) {
        if (change == null) return;
        if (change.coverage != null) mergeRange(db, COVERAGE, episodeId, change.coverage);
        for (EpisodeTranscript.Word word : change.words) {
            ContentValues row = new ContentValues();
            row.put(EPISODE, episodeId);
            row.put(POSITION, word.positionMs);
            row.put(END, word.endMs);
            row.put("engine", word.engine);
            row.put(TEXT, word.text);
            db.insertWithOnConflict(WORDS, null, row, SQLiteDatabase.CONFLICT_IGNORE);
        }
        for (long positionMs : change.sentenceBreaks) {
            ContentValues row = new ContentValues();
            row.put(EPISODE, episodeId);
            row.put(POSITION, positionMs);
            db.insertWithOnConflict(SENTENCE_BREAKS, null, row, SQLiteDatabase.CONFLICT_IGNORE);
        }
    }

    private void mergeRange(SQLiteDatabase db, String table, String episodeId, EpisodeTranscript.Range range) {
        long start = range.startMs;
        long end = range.endMs;
        if (start < 0 || end <= start) return;
        String overlap = "episode_id=? AND start_ms<=? AND end_ms>=?";
        String[] selection = {episodeId, Long.toString(end), Long.toString(start)};
        try (Cursor rows = db.query(table, new String[]{START, END}, overlap, selection, null, null, null)) {
            while (rows.moveToNext()) {
                long existingStart = rows.getLong(0);
                long existingEnd = rows.getLong(1);
                if (existingStart <= start && existingEnd >= end) return;
                start = Math.min(start, existingStart);
                end = Math.max(end, existingEnd);
            }
        }
        db.delete(table, overlap, selection);
        insertRange(db, table, episodeId, start, end);
    }

    private static void insertRange(SQLiteDatabase db, String table, String episodeId, long start, long end) {
        ContentValues row = new ContentValues();
        row.put(EPISODE, episodeId);
        row.put(START, start);
        row.put(END, end);
        db.insertOrThrow(table, null, row);
    }
}
