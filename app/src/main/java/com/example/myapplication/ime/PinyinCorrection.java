package com.example.myapplication.ime;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;

/** 在现有完整拼音索引中查一次编辑的候选，保留至多八个不同词面。 */
final class PinyinCorrection {
    static final int LIMIT = 8;
    static final int FEATURES = 10;
    private static final String[] ROWS = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
    private static final int SWAP = 0, EXTRA = 1, MISSING = 2, NEAR = 3, FAR = 4;
    private static final Comparator<Hit> ORDER = (a, b) -> {
        int c = Double.compare(b.score, a.score);
        if (c == 0) c = a.text.compareTo(b.text);
        return c == 0 ? a.reading.compareTo(b.reading) : c;
    };
    private final NavigableMap<String, List<PinyinDictionary.Entry>> words;
    private float[] weights = {0, 1, 0, 0, 0, 2, 0, 0, 1, -2};
    float threshold = 0;

    PinyinCorrection(NavigableMap<String, List<PinyinDictionary.Entry>> words) {
        this.words = words;
    }

    void read(Reader input) throws IOException {
        String line = new BufferedReader(input).readLine();
        String[] values = line == null ? new String[0] : line.trim().split("\\s+");
        if (values.length != FEATURES + 1) throw new IOException("Invalid correction weights");
        float[] coefficients = new float[FEATURES];
        try {
            for (int i = 0; i < values.length; i++) {
                float value = Float.parseFloat(values[i]);
                if (Float.isNaN(value) || Float.isInfinite(value)) throw new NumberFormatException();
                if (i == FEATURES) threshold = value;
                else coefficients[i] = value;
            }
        } catch (NumberFormatException error) {
            throw new IOException("Invalid correction coefficient", error);
        }
        weights = coefficients;
    }

    static final class Hit {
        final String reading, text;
        final float[] features;
        final String feedback;
        double score;

        Hit(String reading, String text, float[] features, String feedback, double score) {
            this.reading = reading;
            this.text = text;
            this.features = features;
            this.feedback = feedback;
            this.score = score;
        }
    }

    static boolean near(char a, char b) {
        int rowA = row(a), rowB = row(b);
        double dx = ROWS[rowA].indexOf(a) + rowA * 0.4 - ROWS[rowB].indexOf(b) - rowB * 0.4;
        return Math.abs(rowA - rowB) <= 1 && Math.abs(dx) <= 1.1;
    }

    private static int row(char c) {
        return ROWS[0].indexOf(c) >= 0 ? 0 : ROWS[1].indexOf(c) >= 0 ? 1 : 2;
    }

    List<Hit> shortlist(String key, List<String> following, boolean completePrefix) {
        ArrayList<Hit> best = new ArrayList<>(LIMIT + 1);
        StringBuilder edit = new StringBuilder(key);
        for (int i = completePrefix ? key.length() : 0; i <= key.length(); i++) {
            if (i < key.length()) {
                char old = key.charAt(i);
                if (i + 1 < key.length() && old != key.charAt(i + 1)) {
                    char next = key.charAt(i + 1);
                    edit.setCharAt(i, next);
                    edit.setCharAt(i + 1, old);
                    offer(best, edit, key, i, SWAP, old, next, false, following);
                    edit.setCharAt(i, old);
                    edit.setCharAt(i + 1, next);
                }
                if (i == 0 || old != key.charAt(i - 1)) {
                    edit.deleteCharAt(i);
                    offer(best, edit, key, i, EXTRA, old, '-', i + 1 < key.length() && old == key.charAt(i + 1), following);
                    edit.insert(i, old);
                }
                for (char c = 'a'; c <= 'z'; c++) {
                    if (old == c) continue;
                    edit.setCharAt(i, c);
                    offer(best, edit, key, i, near(old, c) ? NEAR : FAR, old, c, false, following);
                }
                edit.setCharAt(i, old);
            }
            edit.insert(i, 'a');
            for (char c = 'a'; c <= 'z'; c++) {
                if (!completePrefix && i > 0 && key.charAt(i - 1) == c) continue;
                edit.setCharAt(i, c);
                offer(best, edit, key, i, MISSING, '-', c, i < key.length() && c == key.charAt(i), following);
            }
            edit.deleteCharAt(i);
        }
        if (completePrefix && best.isEmpty()) {
            double strongestCompletion = 0;
            for (Map.Entry<String, List<PinyinDictionary.Entry>> group : words.tailMap(key, true).entrySet()) {
                if (!group.getKey().startsWith(key)) break;
                strongestCompletion = Math.max(strongestCompletion, group.getValue().get(0).logFrequency);
            }
            addMissing(best, key, following, 1, key.length());
            // 前缀也是正常输入。内部补字需有足够的词频或前词搭配支持。
            double minimum = strongestCompletion + 2 + Math.log(3);
            while (!best.isEmpty() && best.get(best.size() - 1).score < minimum) best.remove(best.size() - 1);
        }
        return best;
    }

    void addMissing(List<Hit> best, String key, List<String> following, int start, int end) {
        StringBuilder edit = new StringBuilder(key);
        for (int i = start; i < end; i++) {
            edit.insert(i, 'a');
            for (char c = 'a'; c <= 'z'; c++) {
                edit.setCharAt(i, c);
                offer(best, edit, key, i, MISSING, '-', c,
                        i > 0 && c == key.charAt(i-1) || i < key.length() && c == key.charAt(i), following);
            }
            edit.deleteCharAt(i);
        }
    }

    private void offer(List<Hit> best, StringBuilder edit, String key, int pos, int op,
            char from, char to, boolean ambiguous, List<String> following) {
        String reading = edit.toString();
        List<PinyinDictionary.Entry> entries = words.get(reading);
        if (entries == null) return;
        for (PinyinDictionary.Entry entry : entries) {
            int next = following.indexOf(entry.text);
            float context = next < 0 ? 0 : 1f / (1 + next);
            double priority = entry.logFrequency + (op == SWAP || op == MISSING ? 2 : op == FAR ? -2 : 0) + 3 * context;
            if (best.size() == LIMIT && priority < best.get(LIMIT - 1).score) continue;
            Hit same = null;
            for (Hit hit : best) if (hit.text.equals(entry.text)) { same = hit; break; }
            if (same != null && same.score >= priority) continue;
            if (same != null) best.remove(same);
            float[] f = {1, (float)entry.logFrequency / 12, (float)pos / key.length(),
                    (float)key.length() / 16, context, 0, 0, 0, 0, 0};
            f[5 + op] = 1;
            String feedback = ambiguous ? null : "" + op + from + to;
            best.add(new Hit(reading, entry.text, f, feedback, priority));
            Collections.sort(best, ORDER);
            if (best.size() > LIMIT) best.remove(LIMIT);
        }
    }

    interface Ranker {
        void rank(String input, String previous, List<Hit> hits);
    }

    void rank(List<Hit> hits) {
        for (Hit hit : hits) {
            double score = 0;
            for (int i = 0; i < FEATURES; i++) score += weights[i] * hit.features[i];
            hit.score = score;
        }
    }

    static void sort(List<Hit> hits) {
        Collections.sort(hits, ORDER);
    }
}
