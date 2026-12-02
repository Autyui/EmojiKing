package com.example.myapplication.ime;

import android.content.ClipData;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.core.util.Consumer;

import com.example.myapplication.UiSupport;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class ClipboardHistory extends SQLiteOpenHelper {
    private static ClipboardHistory instance;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;

    static synchronized ClipboardHistory get(Context context) {
        if (instance == null) instance = new ClipboardHistory(context.getApplicationContext());
        return instance;
    }

    private ClipboardHistory(Context context) {
        super(context, new File(context.getNoBackupFilesDir(), "clipboard.db").getPath(), null, 1);
        this.context = context;
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE clips (id INTEGER PRIMARY KEY AUTOINCREMENT, body TEXT NOT NULL UNIQUE)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported clipboard database version");
    }

    long enabledSince() {
        return context.getSharedPreferences("ime_clipboard", 0).getLong("enabledSince", 0);
    }

    void setEnabled(boolean enabled) {
        context.getSharedPreferences("ime_clipboard", 0).edit()
                .putLong("enabledSince", enabled ? System.currentTimeMillis() : 0).apply();
    }

    interface Query<T> { T run(); }

    <T> void submit(String operation, Query<T> query, Consumer<T> done, Runnable failed) {
        worker.execute(() -> {
            try {
                T result = query.run();
                main.post(() -> done.accept(result));
            } catch (SQLiteException e) {
                UiSupport.logFailure(Log.ERROR, UiSupport.TAG_IME, operation, e, null);
                main.post(failed);
            }
        });
    }

    static List<String> plainText(ClipData clip) {
        List<String> values = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 24 && clip.getDescription().getExtras() != null
                && clip.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE")) return values;
        for (int i = 0; i < clip.getItemCount(); i++) {
            CharSequence text = clip.getItemAt(i).getText();
            if (text != null && text.length() > 0) values.add(text.toString());
        }
        return values;
    }

    int record(List<String> values) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (String value : values) {
                db.execSQL("INSERT OR REPLACE INTO clips(body) VALUES (?)", new Object[]{value});
            }
            db.execSQL("DELETE FROM clips WHERE id IN (SELECT id FROM clips ORDER BY id DESC LIMIT -1 OFFSET 100)");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return values.size();
    }

    static final class Entry {
        final long id;
        final String preview;
        Entry(long id, String preview) { this.id = id; this.preview = preview; }
        @Override public String toString() { return preview; }
    }

    List<Entry> entries() {
        List<Entry> rows = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT id, substr(body,1,120) FROM clips ORDER BY id DESC", null)) {
            while (c.moveToNext()) rows.add(new Entry(c.getLong(0), c.getString(1)));
        }
        return rows;
    }

    String text(long id) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT body FROM clips WHERE id=?", new String[]{Long.toString(id)})) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    boolean edit(long id, String value) {
        ContentValues fields = new ContentValues();
        fields.put("body", value);
        return getWritableDatabase().updateWithOnConflict("clips", fields, "id=?", new String[]{Long.toString(id)},
                SQLiteDatabase.CONFLICT_REPLACE) == 1;
    }

    int clear() { return getWritableDatabase().delete("clips", null, null); }
}
