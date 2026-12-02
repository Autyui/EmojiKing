package com.example.myapplication.ime;

import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 各词包持有自己的词条，键盘只使用已启用词包的只读索引。 */
final class DomainLexicons extends SQLiteOpenHelper {
    private static final int ACTIVE_LIMIT = 60000;
    private static DomainLexicons store;
    static volatile Index active = new Index();
    private boolean loaded;
    private final Context context;

    static synchronized DomainLexicons get(Context ctx) {
        if (store == null) store = new DomainLexicons(ctx.getApplicationContext());
        return store;
    }
    private DomainLexicons(Context ctx) {
        super(ctx, new File(ctx.getNoBackupFilesDir(), "lexicons.db").getPath(), null, 1);
        context = ctx;
    }
    @Override public void onConfigure(SQLiteDatabase db) { db.setForeignKeyConstraintsEnabled(true); }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE packs(name TEXT PRIMARY KEY, enabled INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE terms(pack TEXT REFERENCES packs(name) ON DELETE CASCADE, word TEXT, sound TEXT, freq INTEGER, PRIMARY KEY(pack,word,sound))");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int old, int next) { throw new IllegalStateException("词库格式不兼容"); }

    static final class Index {
        final TreeMap<String,List<PinyinDictionary.Entry>> words = new TreeMap<>();
        final PinyinCorrection correction = new PinyinCorrection(words);
    }
    private Index build(SQLiteDatabase db) {
        Index index = new Index();
        String sql = "SELECT word,replace(sound,' ','') AS spelling,max(freq) AS weight FROM terms JOIN packs ON pack=name WHERE enabled=1 GROUP BY word,spelling ORDER BY weight DESC,word";
        try (Cursor rows = db.rawQuery(sql, null)) {
            checkActiveSize(rows.getCount());
            while (rows.moveToNext()) {
                String word = rows.getString(0), key = rows.getString(1);
                List<PinyinDictionary.Entry> entries = index.words.get(key);
                if (entries == null) { entries = new ArrayList<>(); index.words.put(key, entries); }
                entries.add(new PinyinDictionary.Entry(word, rows.getInt(2)));
            }
        }
        return index;
    }
    synchronized void load() {
        if (!loaded) { active = build(getReadableDatabase()); loaded = true; }
    }
    static final class Pack {
        final String name;
        final boolean enabled;
        final int count;

        Pack(String name, boolean enabled, int count) {
            this.name = name;
            this.enabled = enabled;
            this.count = count;
        }
    }

    List<Pack> packs() {
        List<Pack> packs = new ArrayList<>();
        String sql = "SELECT name,enabled,count(terms.pack) FROM packs LEFT JOIN terms ON pack=name GROUP BY name ORDER BY name";
        try (Cursor c = getReadableDatabase().rawQuery(sql, null)) {
            while (c.moveToNext()) packs.add(new Pack(c.getString(0), c.getInt(1) != 0, c.getInt(2)));
        }
        return packs;
    }
    synchronized String importPack(String name, InputStream stream) throws IOException {
        if (stream == null) throw new IOException("所选文件无法读取");
        // 在拆行前限制文档大小，单行畸大的文件也不会占满输入法堆。
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = stream.read(buf)) != -1) {
            if (bytes.size() + n > 4 * 1024 * 1024) throw new IllegalArgumentException("每个词包最多 4 MiB");
            bytes.write(buf, 0, n);
        }
        SQLiteDatabase db = getWritableDatabase();
        PinyinDictionary base = PinyinDictionary.load(context);
        byte[] tsv = bytes.toByteArray();
        Counts counts;
        Index next = null;
        db.beginTransaction();
        try (SQLiteStatement insert = db.compileStatement("INSERT OR IGNORE INTO terms VALUES(?,?,?,?)")) {
            checkImportCapacity(db, name, tsv, base);
            db.execSQL("INSERT OR IGNORE INTO packs VALUES(?,1)", new Object[]{name});
            insert.bindString(1, name);
            counts = parse(tsv, base, (word, reading, frequency) -> {
                insert.bindString(2, word);
                insert.bindString(3, reading);
                insert.bindLong(4, frequency);
                return insert.executeInsert() != -1;
            });
            if (counts.added + counts.duplicate == 0) throw new IllegalArgumentException("没有有效词条，无效行 " + counts.invalid);
            if (counts.added > 0) next = build(db);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        if (next != null) { active = next; loaded = true; }
        return "新增 " + counts.added + " 条，重复 " + counts.duplicate + " 条，无效 " + counts.invalid + " 行";
    }

    private interface AddTerm {
        boolean add(String word, String reading, int frequency);
    }

    private static final class Counts {
        int added, duplicate, invalid;
    }

    private static Counts parse(byte[] tsv, PinyinDictionary base, AddTerm terms) throws IOException {
        Counts counts = new Counts();
        try (BufferedReader rows = new BufferedReader(new InputStreamReader(new ByteArrayInputStream(tsv),
                StandardCharsets.UTF_8.newDecoder()))) {
            String line;
            for (int i = 0; (line = rows.readLine()) != null; i++) {
                if (i == 0 && line.startsWith("\uFEFF")) line = line.substring(1);
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] cols = line.split("\t", -1);
                if (cols.length != 3 || !validWord(cols[0]) || cols[1].length() > 128) { counts.invalid++; continue; }
                String reading = cols[1].trim().toLowerCase(Locale.ROOT).replace('ü','v');
                boolean known = !reading.isEmpty();
                for (String sound : reading.split(" ", -1)) known &= base.hasSound(sound);
                int frequency;
                try { frequency = Integer.parseInt(cols[2].trim()); } catch (NumberFormatException e) { frequency = 0; }
                if (!known || frequency < 1) { counts.invalid++; continue; }
                if (terms.add(cols[0], reading, frequency)) counts.added++;
                else counts.duplicate++;
            }
        }
        return counts;
    }

    private static boolean validWord(String word) {
        if (word.length() > 128) return false;
        boolean visible = false;
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (Character.isISOControl(c)) return false;
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) visible = true;
        }
        return visible;
    }

    private static void checkActiveSize(int count) {
        if (count > ACTIVE_LIMIT) throw new IllegalArgumentException("启用词条超过 60000 条，请先关闭部分词包");
    }

    private static void checkImportCapacity(SQLiteDatabase db, String name, byte[] tsv, PinyinDictionary base) throws IOException {
        // 只有启用条数与输入行数之和可能超限时，才逐词核对合并后的索引大小。
        int lines = 1;
        for (byte b : tsv) if (b == '\n' || b == '\r') lines++;
        String enabled = " FROM terms JOIN packs ON pack=name WHERE enabled=1";
        if (DatabaseUtils.longForQuery(db, "SELECT count(*)" + enabled, null) + lines <= ACTIVE_LIMIT) return;
        if (DatabaseUtils.longForQuery(db, "SELECT count(*) FROM packs WHERE name=? AND enabled=0", new String[]{name}) != 0) return;
        Set<String> keys = new HashSet<>();
        try (Cursor c = db.rawQuery("SELECT word,replace(sound,' ','')" + enabled, null)) {
            while (c.moveToNext()) keys.add(c.getString(0) + '\t' + c.getString(1));
        }
        parse(tsv, base, (word, reading, frequency) -> {
            boolean added = keys.add(word + '\t' + reading.replace(" ", ""));
            checkActiveSize(keys.size());
            return added;
        });
    }
    synchronized void change(String name, boolean enable, boolean remove) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        Index next;
        try {
            if (remove) db.delete("packs", "name=?", new String[]{name});
            else db.execSQL("UPDATE packs SET enabled=? WHERE name=?", new Object[]{enable ? 1 : 0, name});
            next = build(db);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        active = next;
        loaded = true;
    }
}
