package com.example.myapplication.ime;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

/** 公共词频用于全拼、组句和简拼，个人记录只调整当前输入的候选。 */
final class PinyinDictionary {
    private static final String ASSET = "pinyin.tsv";
    private static final String RECENT = "recent";
    private static final String LEGACY_PREFIX = "candidate_";
    static final int HISTORY_LIMIT = 256;
    private static final int SENTENCE_CHOICES = 3;
    private static final Comparator<Entry> BY_FREQUENCY = (left, right) -> {
        int order = Integer.compare(right.frequency, left.frequency);
        return order != 0 ? order : left.text.compareTo(right.text);
    };
    private static PinyinDictionary shared;

    private final NavigableMap<String, List<Entry>> words = new TreeMap<>();
    private final Map<String, List<Entry>> initials = new HashMap<>();
    private final Set<String> syllables = new HashSet<>();
    private final List<String> recent = new ArrayList<>();
    private final SharedPreferences preferences;
    private int maxSpellingLength;
    private int maxInitialsLength;
    private double logTotalFrequency;
    private double logTopInitialFrequency;
    private String cachedSpelling;
    private List<String> cachedCandidates;

    private PinyinDictionary(SharedPreferences preferences) {
        this.preferences = preferences;
    }

    static synchronized PinyinDictionary load(Context context) {
        if (shared == null) {
            SharedPreferences prefs = context.getSharedPreferences("pinyin_usage", Context.MODE_PRIVATE);
            try (Reader input = new InputStreamReader(context.getAssets().open(ASSET), StandardCharsets.UTF_8)) {
                shared = read(input, prefs);
            } catch (IOException error) {
                Log.e("IME", "loadDictionary failed type=" + error.getClass().getSimpleName());
                shared = new PinyinDictionary(prefs);
            }
        }
        return shared;
    }

    static PinyinDictionary read(Reader input, SharedPreferences prefs) throws IOException {
        PinyinDictionary dictionary = new PinyinDictionary(prefs);
        BufferedReader lines = new BufferedReader(input);
        String line;
        long total = 0;
        int topInitialFrequency = 1;
        while ((line = lines.readLine()) != null) {
            int first = line.indexOf('\t');
            int last = line.lastIndexOf('\t');
            if (first < 1 || last <= first + 1) {
                throw new IOException("Invalid dictionary row");
            }
            String pronunciation = line.substring(first + 1, last);
            int frequency;
            try {
                frequency = Integer.parseInt(line.substring(last + 1));
            } catch (NumberFormatException error) {
                throw new IOException("Invalid dictionary frequency", error);
            }
            if (frequency <= 0) {
                throw new IOException("Nonpositive dictionary frequency");
            }
            Entry entry = new Entry(line.substring(0, first), frequency);
            String spelling = pronunciation.replace(" ", "");
            add(dictionary.words, spelling, entry);
            if (pronunciation.indexOf(' ') >= 0) {
                StringBuilder abbreviation = new StringBuilder();
                for (int i = 0; i < pronunciation.length(); i++) {
                    if (i == 0 || pronunciation.charAt(i - 1) == ' ') {
                        abbreviation.append(pronunciation.charAt(i));
                    }
                }
                add(dictionary.initials, abbreviation.toString(), entry);
                dictionary.maxInitialsLength = Math.max(dictionary.maxInitialsLength, abbreviation.length());
                topInitialFrequency = Math.max(topInitialFrequency, frequency);
            } else {
                dictionary.syllables.add(spelling);
            }
            dictionary.maxSpellingLength = Math.max(dictionary.maxSpellingLength, spelling.length());
            total += frequency;
        }
        for (List<Entry> group : dictionary.words.values()) {
            Collections.sort(group, BY_FREQUENCY);
        }
        for (List<Entry> group : dictionary.initials.values()) {
            Collections.sort(group, BY_FREQUENCY);
        }
        dictionary.logTotalFrequency = Math.log(Math.max(1L, total));
        dictionary.logTopInitialFrequency = Math.log(topInitialFrequency);
        if (prefs != null) {
            dictionary.restoreHistory();
        }
        return dictionary;
    }

    private static void add(Map<String, List<Entry>> index, String key, Entry entry) {
        List<Entry> group = index.get(key);
        if (group == null) {
            group = new ArrayList<>();
            index.put(key, group);
        }
        group.add(entry);
    }

    boolean isEmpty() {
        return words.isEmpty();
    }

    synchronized List<String> query(String pinyin, int limit) {
        if (limit <= 0) {
            return Collections.emptyList();
        }
        List<String> all = queryAll(pinyin);
        return all.subList(0, Math.min(limit, all.size()));
    }

    synchronized List<String> queryAll(String pinyin) {
        String key = normalize(pinyin);
        if (key.isEmpty()) {
            return Collections.emptyList();
        }
        if (key.equals(cachedSpelling)) {
            return cachedCandidates;
        }
        LinkedHashSet<String> base = new LinkedHashSet<>();
        append(base, words.get(key));
        append(base, initials.get(key));
        boolean hasDirectMatch = !base.isEmpty();
        if (key.length() > 1 && !syllables.contains(key)) {
            compose(key, words, maxSpellingLength, logTotalFrequency, base);
            if (base.isEmpty()) {
                // 简拼歧义多，按可简拼词中的最高频率计分，减轻对连续常用短词的惩罚。
                compose(key, initials, maxInitialsLength, logTopInitialFrequency, base);
            }
        }
        if (!hasDirectMatch) {
            List<Entry> completions = new ArrayList<>();
            for (Map.Entry<String, List<Entry>> group : words.tailMap(key, true).entrySet()) {
                if (!group.getKey().startsWith(key)) {
                    break;
                }
                completions.addAll(group.getValue());
            }
            Collections.sort(completions, BY_FREQUENCY);
            append(base, completions);
        }
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        String prefix = key + '\t';
        for (String selection : recent) {
            if (selection.startsWith(prefix)) {
                ordered.add(selection.substring(prefix.length()));
            } else if (selection.startsWith("\t") && base.contains(selection.substring(1))) {
                // 旧记录只有词面，只在该词已经是候选时沿用偏好。
                ordered.add(selection.substring(1));
            }
        }
        ordered.addAll(base);
        cachedSpelling = key;
        cachedCandidates = Collections.unmodifiableList(new ArrayList<>(ordered));
        return cachedCandidates;
    }

    private static void append(LinkedHashSet<String> result, List<Entry> entries) {
        if (entries != null) {
            for (Entry entry : entries) {
                result.add(entry.text);
            }
        }
    }

    /** 每个拼音位置保留少量高概率路径，允许不同词长和音节边界竞争。 */
    private static void compose(String key, Map<String, List<Entry>> index, int maxLength,
            double logReferenceFrequency, LinkedHashSet<String> candidates) {
        List<List<Path>> paths = new ArrayList<>(Collections.nCopies(key.length() + 1, null));
        paths.set(0, Collections.singletonList(new Path(null, "", 0)));
        for (int start = 0; start < key.length(); start++) {
            List<Path> previous = paths.get(start);
            if (previous == null) {
                continue;
            }
            int stop = Math.min(key.length(), start + maxLength);
            for (int end = start + 1; end <= stop; end++) {
                if (start == 0 && end == key.length()) {
                    continue;
                }
                List<Entry> matches = index.get(key.substring(start, end));
                if (matches == null) {
                    continue;
                }
                List<Path> next = paths.get(end);
                if (next == null) {
                    next = new ArrayList<>(SENTENCE_CHOICES);
                    paths.set(end, next);
                }
                for (int i = 0; i < Math.min(SENTENCE_CHOICES, matches.size()); i++) {
                    Entry match = matches.get(i);
                    double cost = logReferenceFrequency - Math.log(match.frequency);
                    for (Path path : previous) {
                        Path.offer(next, path, match.text, path.cost + cost);
                    }
                }
            }
        }
        List<Path> complete = paths.get(key.length());
        if (complete != null) {
            for (Path path : complete) {
                candidates.add(path.sentence());
            }
        }
    }

    synchronized void recordSelection(String pinyin, String text) {
        String key = normalize(pinyin);
        if (key.isEmpty() || text == null || text.isEmpty()) {
            return;
        }
        String selection = key + '\t' + text;
        recent.remove("\t" + text);
        recent.remove(selection);
        recent.add(0, selection);
        if (recent.size() > HISTORY_LIMIT) {
            recent.remove(recent.size() - 1);
        }
        cachedSpelling = null;
        if (preferences != null) {
            persist(preferences.edit());
        }
    }

    private void restoreHistory() {
        String saved = preferences.getString(RECENT, null);
        if (saved != null) {
            if (!saved.isEmpty()) {
                recent.addAll(Arrays.asList(saved.split("\n")));
            }
            return;
        }
        Map<String, ?> old = preferences.getAll();
        List<String> keys = new ArrayList<>();
        for (String key : old.keySet()) {
            if (key.startsWith(LEGACY_PREFIX) && old.get(key) instanceof Integer) {
                keys.add(key);
            }
        }
        if (keys.isEmpty()) {
            return;
        }
        Collections.sort(keys, (a, b) -> {
            int order = Integer.compare((Integer) old.get(b), (Integer) old.get(a));
            return order != 0 ? order : a.compareTo(b);
        });
        SharedPreferences.Editor editor = preferences.edit();
        for (String key : keys) {
            if (recent.size() < HISTORY_LIMIT) {
                recent.add("\t" + key.substring(LEGACY_PREFIX.length()));
            }
            editor.remove(key);
        }
        persist(editor);
    }

    private void persist(SharedPreferences.Editor editor) {
        StringBuilder value = new StringBuilder();
        for (String selection : recent) {
            if (value.length() > 0) {
                value.append('\n');
            }
            value.append(selection);
        }
        editor.putString(RECENT, value.toString()).apply();
    }

    private static String normalize(String pinyin) {
        return pinyin == null ? "" : pinyin.trim().toLowerCase(Locale.ROOT).replace('ü', 'v');
    }

    private static final class Entry {
        final String text;
        final int frequency;

        Entry(String text, int frequency) {
            this.text = text;
            this.frequency = frequency;
        }
    }

    private static final class Path {
        final Path previous;
        final String word;
        final double cost;

        Path(Path previous, String word, double cost) {
            this.previous = previous;
            this.word = word;
            this.cost = cost;
        }

        static void offer(List<Path> paths, Path previous, String word, double cost) {
            int i = 0;
            while (i < paths.size() && paths.get(i).cost <= cost) {
                i++;
            }
            if (i < SENTENCE_CHOICES) {
                if (paths.size() == SENTENCE_CHOICES) {
                    paths.remove(SENTENCE_CHOICES - 1);
                }
                paths.add(i, new Path(previous, word, cost));
            }
        }

        String sentence() {
            ArrayDeque<String> words = new ArrayDeque<>();
            for (Path node = this; node.previous != null; node = node.previous) {
                words.addFirst(node.word);
            }
            StringBuilder text = new StringBuilder();
            for (String word : words) {
                text.append(word);
            }
            return text.toString();
        }
    }
}
