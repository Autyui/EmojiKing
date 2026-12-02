package com.example.myapplication.ime;

import android.content.res.AssetManager;
import android.util.Log;

import java.io.BufferedReader;
import java.io.EOFException;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StreamCorruptedException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;

/** 对公共词典的 16 个候选重排，首次遇到可重排的漏键才加载模型。 */
final class PinyinGapCorrection extends PinyinCorrection implements PinyinCorrection.Ranker {
    interface Loader { PinyinGapRanker load() throws IOException; }

    private final PinyinDictionary dict;
    private final Loader loader;
    private final HashSet<String> distinct = new HashSet<>();
    private final int[] prefixHash = new int[17], power = new int[18];
    private long[] spellings;
    private PinyinGapRanker model;

    private PinyinGapCorrection(PinyinDictionary dict, Loader loader) {
        super(dict.correction.words, 16);
        this.dict = dict;
        this.loader = loader;
    }

    static void enable(PinyinDictionary dict, AssetManager assets) {
        enable(dict, () -> {
            try (InputStream weights = assets.open("pinyin-gap/gap-model.int8");
                 BufferedReader prior = new BufferedReader(new InputStreamReader(
                         assets.open("pinyin-gap/word-prior.txt"), StandardCharsets.US_ASCII))) {
                String line = prior.readLine();
                if (line == null) throw new EOFException("Missing log-share coefficient");
                float coefficient;
                try {
                    coefficient = Float.parseFloat(line);
                } catch (NumberFormatException invalid) {
                    StreamCorruptedException error = new StreamCorruptedException("Invalid log-share coefficient");
                    error.initCause(invalid);
                    throw error;
                }
                if (Float.isNaN(coefficient) || Float.isInfinite(coefficient))
                    throw new StreamCorruptedException("Non-finite log-share coefficient");
                return new PinyinGapRanker(weights, coefficient);
            }
        });
    }

    static void enable(PinyinDictionary dict, Loader loader) {
        synchronized (dict) {
            PinyinGapCorrection correction = new PinyinGapCorrection(dict, loader);
            dict.search = correction;
            dict.ranker = correction;
        }
    }

    static void disable(PinyinDictionary dict) {
        synchronized (dict) {
            dict.search = dict.correction;
            dict.ranker = (key, prev, hits) -> dict.correction.rank(hits);
        }
    }

    static boolean isLoaded(PinyinDictionary dict) {
        synchronized (dict) {
            return dict.search instanceof PinyinGapCorrection && ((PinyinGapCorrection) dict.search).model != null;
        }
    }

    @Override List<Hit> shortlist(String key, List<String> following, boolean prefix) {
        if (spellings == null) {
            spellings = new long[8192];
            for (String reading : words.keySet()) {
                int hash = reading.hashCode();
                spellings[(hash >>> 6) & (spellings.length - 1)] |= 1L << (hash & 63);
            }
            power[0] = 1;
            for (int i = 1; i < power.length; i++) power[i] = power[i - 1] * 31;
        }
        for (int i = 0; i < key.length(); i++) prefixHash[i + 1] = 31 * prefixHash[i] + key.charAt(i);
        List<Hit> pool = super.shortlist(key, following, prefix);
        if (model == null && !pool.isEmpty() && !pool.get(0).reading.startsWith(key)) {
            for (Hit hit : pool) {
                if (hit.features[7] != 1 || hit.reading.startsWith(key)) continue;
                try {
                    model = loader.load();
                } catch (IOException e) {
                    String reason = e instanceof FileNotFoundException ? "resource_missing"
                            : e instanceof StreamCorruptedException || e instanceof EOFException ? "invalid_model" : "read_failed";
                    Log.w("IME", "loadGapRanker reason=" + reason, e);
                    disable(dict);
                    return dict.correction.shortlist(key, following, prefix);
                }
                break;
            }
        }
        return pool;
    }

    /** 按一次编辑更新 String.hashCode 的对应数位；位图命中的拼法仍执行词典精确查找。 */
    @Override boolean mayContain(int length, int pos, int op, char from, char to) {
        int hash = prefixHash[length], tail = length - pos;
        if (op == MISSING) hash += (30 * prefixHash[pos] + to) * power[tail];
        else if (op == EXTRA) hash -= (30 * prefixHash[pos] + from) * power[tail - 1];
        else if (op == SWAP) hash += (to - from) * 30 * power[tail - 2];
        else hash += (to - from) * power[tail - 1];
        return (spellings[(hash >>> 6) & (spellings.length - 1)] & (1L << (hash & 63))) != 0;
    }

    @Override public void rank(String key, String previous, List<Hit> hits) {
        dict.correction.rank(hits);
        if (model == null) return;
        for (Hit hit : hits) {
            if (hit.features[7] == 1 && !hit.reading.startsWith(key))
                hit.score = model.score(key, hit, dict.syllableBoundaries(hit.reading, hit.text), logShare(hit));
        }
        model.finishQuery();
    }

    private double logShare(Hit hit) {
        List<PinyinDictionary.Entry> group = words.get(hit.reading);
        if (group.size() == 1) return 0;
        long total = 0;
        int freq = 0;
        distinct.clear();
        for (PinyinDictionary.Entry entry : group) {
            // 索引按词频降序，同音同词只使用最高频的条目。
            if (!distinct.add(entry.text)) continue;
            total += entry.frequency;
            if (entry.text.equals(hit.text)) freq = entry.frequency;
        }
        return Math.log((double) freq / total);
    }
}
