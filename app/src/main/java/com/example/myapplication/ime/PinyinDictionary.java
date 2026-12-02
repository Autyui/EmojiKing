package com.example.myapplication.ime;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

/** 按音节解码全拼及简拼，词频和本地相邻词共同参与排序。 */
final class PinyinDictionary {
    private static final String ASSET = "pinyin.tsv";
    private static final String RECENT = "recent";
    private static final String LEGACY_PREFIX = "candidate_";
    static final int HISTORY_LIMIT = 256;
    private static final int SENTENCE_CHOICES = 8;
    private static final String PAIRS = "pinyin-pairs.tsv";
    private static final String RECENT_PAIRS = "pairs";
    private static final Comparator<Entry> BY_FREQUENCY = (left, right) -> {
        int order = Integer.compare(right.frequency, left.frequency);
        return order != 0 ? order : left.text.compareTo(right.text);
    };
    private static PinyinDictionary shared;

    private final NavigableMap<String, List<Entry>> words = new TreeMap<>();
    final PinyinCorrection correction = new PinyinCorrection(words);
    PinyinCorrection search = correction;
    volatile PinyinCorrection.Ranker ranker = (input, previous, hits) -> correction.rank(hits);
    private final Map<String, List<Entry>> initials = new HashMap<>();
    private final Set<String> syllables = new HashSet<>();
    private final List<String> recent = new ArrayList<>();
    private final SharedPreferences preferences;
    private final Node root = new Node("");
    private final Map<String, List<String>> commonNext = new HashMap<>();
    private final Map<String, List<String>> personalNext = new HashMap<>();
    private final List<String> recentPairs = new ArrayList<>();
    private final Map<String, Path> segments = new HashMap<>();
    private String cachedPrevious;
    private boolean cachedPersonal;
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
                try (Reader weights = new InputStreamReader(context.getAssets().open("pinyin-correction.txt"), StandardCharsets.UTF_8)) {
                    shared.correction.read(weights);
                } catch (IOException error) {
                    Log.w("IME", "loadCorrection failed type=" + error.getClass().getSimpleName());
                }
                try (Reader pairs = new InputStreamReader(context.getAssets().open(PAIRS), StandardCharsets.UTF_8)) {
                    shared.readPairs(pairs);
                } catch (IOException error) {
                    Log.w("IME", "loadPairs failed type=" + error.getClass().getSimpleName());
                }
                PinyinGapCorrection.enable(shared, context.getAssets());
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
            Node node = dictionary.root;
            for (String syllable : pronunciation.split(" ")) {
                node = node.child(syllable);
            }
            if (node.entries == null) {
                node.entries = new ArrayList<>();
            }
            node.entries.add(entry);
            if (pronunciation.indexOf(' ') >= 0) {
                StringBuilder abbreviation = new StringBuilder();
                for (int i = 0; i < pronunciation.length(); i++) {
                    if (i == 0 || pronunciation.charAt(i - 1) == ' ') {
                        abbreviation.append(pronunciation.charAt(i));
                    }
                }
                add(dictionary.initials, abbreviation.toString(), entry);
                topInitialFrequency = Math.max(topInitialFrequency, frequency);
            } else {
                dictionary.syllables.add(spelling);
            }
            total += frequency;
        }
        for (List<Entry> group : dictionary.words.values()) {
            Collections.sort(group, BY_FREQUENCY);
        }
        for (List<Entry> group : dictionary.initials.values()) {
            Collections.sort(group, BY_FREQUENCY);
        }
        dictionary.root.sortEntries();
        dictionary.logTotalFrequency = Math.log(Math.max(1L, total));
        dictionary.logTopInitialFrequency = Math.log(topInitialFrequency);
        if (prefs != null) {
            dictionary.restoreHistory();
        }
        return dictionary;
    }

    private static <T> void add(Map<String, List<T>> index, String key, T entry) {
        List<T> group = index.get(key);
        if (group == null) {
            group = new ArrayList<>();
            index.put(key, group);
        }
        group.add(entry);
    }

    boolean isEmpty() {
        return words.isEmpty();
    }

    boolean hasSound(String sound) {
        if (sound.isEmpty() || root.children == null) return false;
        List<Node> group = root.children.get(sound.charAt(0));
        if (group != null) for (Node node : group) if (node.syllable.equals(sound)) return true;
        return false;
    }

    synchronized List<String> query(String pinyin, int limit) {
        if (limit <= 0) {
            return Collections.emptyList();
        }
        List<String> all = queryAll(pinyin);
        return all.subList(0, Math.min(limit, all.size()));
    }

    synchronized List<String> queryAll(String pinyin) {
        return queryAll(pinyin, "", true);
    }

    static final class Choice {
        final String spelling;
        final String text;
        final PinyinCorrection.Hit correction;
        final boolean domainOnly;

        Choice(String spelling, String text, PinyinCorrection.Hit correction, boolean domainOnly) {
            this.spelling = spelling;
            this.text = text;
            this.correction = correction;
            this.domainOnly = domainOnly;
        }

        String label() {
            return correction == null ? text : text + " · " + correction.reading;
        }
    }

    /** 按消耗的拼音分组，候选条和展开网格共享顺序，只为可见项构造 Choice。 */
    static final class Candidates extends AbstractList<Choice> {
        final Map<String, List<String>> groups = new LinkedHashMap<>();
        final List<Choice> suggestions = new ArrayList<>(2);
        List<String> originalWords = Collections.emptyList();
        private List<String> domainGroup;
        private int insertAt;

        @Override public int size() {
            int count = 0;
            for (List<String> words : groups.values()) count += words.size();
            return count + suggestions.size();
        }

        @Override public Choice get(int index) {
            if (index >= insertAt && index < insertAt + suggestions.size()) return suggestions.get(index - insertAt);
            if (index >= insertAt) index -= suggestions.size();
            return original(index);
        }

        Choice defaultChoice() {
            return size() == suggestions.size() ? null : original(0);
        }

        int displayOffset(int original) {
            return original >= insertAt ? original + suggestions.size() : original;
        }

        /** 补全词已在整词列表内，只移动位置，沿用普通选词与原首选。 */
        private void promoteCompletions(String key, List<PinyinCorrection.Hit> hits) {
            List<String> display = originalWords;
            int slot = 1;
            for (PinyinCorrection.Hit hit : hits) {
                int index = display.indexOf(hit.text);
                if (index < slot) continue;
                if (index > slot) {
                    if (display == originalWords) {
                        display = new ArrayList<>(originalWords);
                        groups.put(key, display);
                    }
                    display.add(slot, display.remove(index));
                }
                if (++slot == 3) break;
            }
        }

        private Choice original(int index) {
            for (Map.Entry<String, List<String>> group : groups.entrySet()) {
                List<String> words = group.getValue();
                if (index < words.size()) {
                    String text = words.get(index);
                    boolean domainOnly = words == domainGroup && !originalWords.contains(text);
                    return new Choice(group.getKey(), text, null, domainOnly);
                }
                index -= words.size();
            }
            throw new IndexOutOfBoundsException();
        }
    }

    synchronized Candidates choices(String key, String previous, boolean personal) {
        return choices(key, previous, personal, true);
    }

    synchronized Candidates choices(String key, String previous, boolean personal,
            boolean correct) {
        Candidates result = publicChoices(key, previous, personal, correct);
        DomainLexicons.Index domain = DomainLexicons.active;
        if (!personal || domain.words.isEmpty()) return result;
        List<Entry> terms = domain.words.get(key);
        if (terms != null) {
            LinkedHashSet<String> merged = new LinkedHashSet<>();
            List<String> ordinary = result.groups.get(key);
            if (!ordinary.isEmpty() && (words.containsKey(key) || initials.containsKey(key)
                    || recent.contains(key + '\t' + ordinary.get(0)))) merged.add(ordinary.get(0));
            append(merged, terms);
            merged.addAll(ordinary);
            result.domainGroup = new ArrayList<>(merged);
            result.groups.put(key, result.domainGroup);
            result.suggestions.clear();
        } else if (correct && key.length() >= 4 && key.length() <= 16 && !words.containsKey(key) && !initials.containsKey(key)) {
            List<PinyinCorrection.Hit> candidates = new ArrayList<>();
            domain.correction.addMissing(candidates, key, following(previous, true), 0, key.length() + 1);
            for (PinyinCorrection.Hit hit : candidates) {
                if (result.groups.get(key).contains(hit.text)) continue;
                boolean duplicate = false;
                for (Choice choice : result.suggestions) if (choice.text.equals(hit.text)) duplicate = true;
                if (duplicate) continue;
                result.insertAt = result.defaultChoice() == null ? 0 : 1;
                result.suggestions.add(0, new Choice(key, hit.text, hit, true));
                if (result.suggestions.size() > 2) result.suggestions.remove(2);
                break;
            }
        }
        return result;
    }

    private Candidates publicChoices(String key, String previous, boolean personal, boolean correct) {
        Candidates result = originalChoices(key, previous, personal);
        PinyinCorrection.Ranker model = ranker;
        if (!correct || model == null) return result;
        List<PinyinCorrection.Hit> hits = correctionHits(key, previous, personal);
        applyCorrections(result, key, previous, personal, hits, model);
        return result;
    }

    void applyCorrections(Candidates result, String key, String previous, boolean personal,
            List<PinyinCorrection.Hit> hits, PinyinCorrection.Ranker model) {
        if (hits.isEmpty()) return;
        if (hits.get(0).reading.startsWith(key)) {
            result.promoteCompletions(key, hits);
            return;
        }
        model.rank(key, previous, hits);
        for (PinyinCorrection.Hit hit : hits) {
            if (personal && preferences != null && hit.feedback != null) {
                int count = preferences.getInt("edit_" + hit.feedback, 0);
                hit.score += Math.min(1.5, Math.log1p(count) * 0.4);
            }
        }
        PinyinCorrection.sort(hits);
        result.insertAt = result.isEmpty() ? 0 : 1;
        for (PinyinCorrection.Hit hit : hits) {
            if (hit.score < correction.threshold) break;
            if (result.groups.get(key).contains(hit.text)) continue;
            result.suggestions.add(new Choice(key, hit.text, hit, false));
            if (result.suggestions.size() == 2) break;
        }
    }

    enum CorrectionRoute { LENGTH, INITIALS, EXACT, PREFIX, FREE }

    CorrectionRoute correctionRoute(String key) {
        if (key.length() < 4 || key.length() > 16) return CorrectionRoute.LENGTH;
        if (initials.containsKey(key)) return CorrectionRoute.INITIALS;
        String next = words.ceilingKey(key);
        if (key.equals(next)) return CorrectionRoute.EXACT;
        return next != null && next.startsWith(key) ? CorrectionRoute.PREFIX : CorrectionRoute.FREE;
    }

    List<PinyinCorrection.Hit> correctionHits(String key, String previous, boolean personal) {
        return correctionHits(search, correctionRoute(key), key, previous, personal);
    }

    int syllableBoundaries(String reading, String word) {
        return syllableBoundaries(root, reading, word, 0, 0);
    }

    private static int syllableBoundaries(Node node, String reading, String word, int from, int mask) {
        if (from == reading.length()) {
            if (node.entries != null) {
                for (Entry entry : node.entries) if (entry.text.equals(word)) return mask;
            }
            return -1;
        }
        List<Node> next = node.children == null ? null : node.children.get(reading.charAt(from));
        if (next != null) for (Node child : next) {
            if (!reading.startsWith(child.syllable, from)) continue;
            int bits = from == 0 ? mask : mask | (1 << from);
            int result = syllableBoundaries(child, reading, word, from + child.syllable.length(), bits);
            if (result >= 0) return result;
        }
        return -1;
    }

    List<PinyinCorrection.Hit> correctionHits(PinyinCorrection search, CorrectionRoute route,
            String key, String previous, boolean personal) {
        if (route != CorrectionRoute.FREE && route != CorrectionRoute.PREFIX) return Collections.emptyList();
        return search.shortlist(key, following(previous, personal), route == CorrectionRoute.PREFIX);
    }

    private Candidates originalChoices(String key, String previous, boolean personal) {
        Candidates result = new Candidates();
        result.originalWords = queryAll(key, previous, personal);
        result.groups.put(key, result.originalWords);
        if (key.length() < 2) return result;

        // 后缀可完整拼读时优先全拼；同样可行的切分都保留，如 xin+gan 与 xing+an。
        int end = key.length();
        int impossible = end + 1;
        int[] cost = new int[end + 1];
        int[] first = new int[end];
        Arrays.fill(first, impossible);
        for (int i = end - 1; i >= 0; i--) {
            cost[i] = impossible;
            List<Node> sounds = root.children == null ? null : root.children.get(key.charAt(i));
            if (sounds == null) continue;
            for (Node sound : sounds) {
                if (sound.entries == null) continue;
                int next = i + sound.syllable.length();
                if (key.startsWith(sound.syllable, i) && (i > 0 || next < end)) {
                    cost[i] = Math.min(cost[i], cost[next]);
                    if (i == 0) first[next] = cost[next];
                }
                if (sound.syllable.length() > 1) {
                    int abbreviated = 1 + cost[i + 1];
                    cost[i] = Math.min(cost[i], abbreviated);
                    if (i == 0) first[1] = Math.min(first[1], abbreviated);
                }
            }
        }
        if (cost[0] >= impossible || (syllables.contains(key) && cost[0] > 0)) return result;
        for (int length = end - 1; length > 0; length--) {
            if (first[length] != cost[0]) continue;
            String prefix = key.substring(0, length);
            List<Entry> entries = new ArrayList<>();
            boolean shortForm = length == 1 && "aeo".indexOf(key.charAt(0)) < 0;
            for (Node sound : root.children.get(key.charAt(0))) {
                if (sound.entries != null && (sound.syllable.equals(prefix) || shortForm)) {
                    entries.addAll(sound.entries);
                }
            }
            Collections.sort(entries, BY_FREQUENCY);
            Set<String> characters = new LinkedHashSet<>();
            for (Entry entry : entries) {
                if (entry.text.codePointCount(0, entry.text.length()) == 1) characters.add(entry.text);
            }
            if (!characters.isEmpty()) result.groups.put(prefix, new ArrayList<>(characters));
        }
        return result;
    }

    synchronized List<String> queryAll(String pinyin, String previous, boolean personal) {
        String key = normalize(pinyin);
        if (key.isEmpty()) {
            return Collections.emptyList();
        }
        if (key.equals(cachedSpelling) && previous.equals(cachedPrevious) && personal == cachedPersonal) {
            return cachedCandidates;
        }
        segments.clear();
        LinkedHashSet<String> base = new LinkedHashSet<>();
        append(base, words.get(key));
        append(base, initials.get(key));
        boolean hasDirectMatch = !base.isEmpty();
        if (hasDirectMatch && !previous.isEmpty()) {
            LinkedHashSet<String> preferred = new LinkedHashSet<>(following(previous, personal));
            preferred.retainAll(base);
            preferred.addAll(base);
            base = preferred;
        }
        if (key.length() > 1 && !syllables.contains(key)) {
            compose(key, previous, personal, base);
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
        for (String selection : personal ? recent : Collections.<String>emptyList()) {
            if (selection.startsWith(prefix)) {
                ordered.add(selection.substring(prefix.length()));
            } else if (selection.startsWith("\t") && base.contains(selection.substring(1))) {
                // 旧记录只有词面，只在该词已经是候选时沿用偏好。
                ordered.add(selection.substring(1));
            }
        }
        ordered.addAll(base);
        cachedPrevious = previous;
        cachedPersonal = personal;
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

    private void compose(String key, String previous, boolean personal, LinkedHashSet<String> candidates) {
        List<List<Path>> paths = new ArrayList<>();
        for (int i = 0; i <= key.length(); i++) paths.add(new ArrayList<>());
        paths.get(0).add(new Path("", "", previous, 0));
        for (int start = 0; start < key.length(); start++) {
            if (!paths.get(start).isEmpty()) {
                match(root, key, start, start, 0, 0, paths, personal, new HashMap<>());
                paths.get(start).clear();
            }
        }
        for (Path path : paths.get(key.length())) {
            if (candidates.add(path.text)) segments.put(path.text, path);
        }
    }

    /** 一个分支代表词典中的一个音节，完整读音和首字母都能到达同一子节点。 */
    private void match(Node node, String key, int start, int offset, int depth, int shortCount,
            List<List<Path>> paths, boolean personal, Map<Integer, Map<Node, Integer>> visited) {
        if (shortCount > 0 && depth > 1) {
            Map<Node, Integer> counts = visited.get(offset);
            if (counts == null) {
                counts = new HashMap<>();
                visited.put(offset, counts);
            }
            Integer best = counts.get(node);
            if (best != null && best <= shortCount) return;
            counts.put(node, shortCount);
        }
        if (node.entries != null) {
            boolean initialsOnly = shortCount > 0 && shortCount == depth && depth > 1;
            double reference = initialsOnly ? logTopInitialFrequency : logTotalFrequency;
            double penalty = shortCount * 3.0 + (shortCount == 1 && depth == 1 ? 4.0 : 0);
            for (Path prefix : paths.get(start)) {
                List<String> common = commonNext.get(prefix.last);
                List<String> learned = personal ? personalNext.get(prefix.last) : null;
                for (int i = 0; i < node.entries.size(); i++) {
                    Entry entry = node.entries.get(i);
                    double bonus = Math.max(bonus(common, entry.text, 5), bonus(learned, entry.text, 7));
                    if (i >= SENTENCE_CHOICES && bonus == 0) {
                        if (common == null && learned == null) break;
                        continue;
                    }
                    double score = prefix.cost + reference - entry.logFrequency + penalty - bonus;
                    Path.offer(paths.get(offset), prefix, entry.text, score, offset == key.length());
                }
            }
        }
        if (offset == key.length() || node.children == null) return;
        List<Node> next = node.children.get(key.charAt(offset));
        if (next == null) return;
        for (Node child : next) {
            if (key.startsWith(child.syllable, offset)) {
                match(child, key, start, offset + child.syllable.length(), depth + 1, shortCount, paths, personal, visited);
            }
            if (child.syllable.length() > 1) {
                match(child, key, start, offset + 1, depth + 1, shortCount + 1, paths, personal, visited);
            }
        }
    }

    private static double bonus(List<String> next, String word, int weight) {
        int index = next == null ? -1 : next.indexOf(word);
        return index < 0 ? 0 : weight / (1.0 + index * 0.15);
    }

    synchronized void readPairs(Reader input) throws IOException {
        Map<String, List<String>> pairs = new HashMap<>();
        BufferedReader reader = new BufferedReader(input);
        String line;
        while ((line = reader.readLine()) != null) {
            String[] words = line.split("\t", -1);
            if (words.length < 2) throw new IOException("Invalid association row");
            pairs.put(words[0], Arrays.asList(words).subList(1, words.length));
        }
        commonNext.putAll(pairs);
        cachedSpelling = null;
    }

    synchronized List<String> following(String previous, boolean personal) {
        LinkedHashSet<String> next = new LinkedHashSet<>();
        if (personal && personalNext.containsKey(previous)) next.addAll(personalNext.get(previous));
        if (commonNext.containsKey(previous)) next.addAll(commonNext.get(previous));
        return new ArrayList<>(next);
    }

    /** 返回本次成功提交的末词。多词候选的内部切分只用于衔接相邻的两次提交。 */
    synchronized String selected(String spelling, String text, String previous, boolean personal) {
        return selected(spelling, text, previous, personal, null);
    }

    synchronized String selected(String spelling, String text, String previous, boolean personal,
            PinyinCorrection.Hit correction) {
        Path path = spelling.equals(cachedSpelling) && previous.equals(cachedPrevious)
                && personal == cachedPersonal ? segments.get(text) : null;
        String first = path == null ? text : path.first;
        if (personal) {
            SharedPreferences.Editor editor = preferences == null ? null : preferences.edit();
            if (!previous.isEmpty()) {
                String edge = previous + '\t' + first;
                recentPairs.remove(edge);
                recentPairs.add(0, edge);
                if (recentPairs.size() > HISTORY_LIMIT) recentPairs.remove(HISTORY_LIMIT);
                indexRecentPairs();
                cachedSpelling = null;
                if (editor != null) editor.putString(RECENT_PAIRS, join(recentPairs));
            }
            if (!spelling.isEmpty()) {
                String selection = spelling + '\t' + text;
                recent.remove("\t" + text);
                boolean repeated = recent.remove(selection);
                if (!repeated && editor != null && correction != null && correction.feedback != null) {
                    String key = "edit_" + correction.feedback;
                    int count = preferences.getInt(key, 0);
                    if (count < 64) editor.putInt(key, count + 1);
                }
                recent.add(0, selection);
                if (recent.size() > HISTORY_LIMIT) recent.remove(HISTORY_LIMIT);
                if (editor != null) editor.putString(RECENT, join(recent));
                cachedSpelling = null;
            }
            if (editor != null) editor.apply();
        }
        return path == null ? text : path.last;
    }

    private void indexRecentPairs() {
        personalNext.clear();
        for (String pair : recentPairs) {
            int split = pair.indexOf('\t');
            if (split > 0) add(personalNext, pair.substring(0, split), pair.substring(split + 1));
        }
    }

    synchronized void recordSelection(String pinyin, String text) {
        String key = normalize(pinyin);
        if (key.isEmpty() || text == null || text.isEmpty()) {
            return;
        }
        selected(key, text, "", true);
    }

    private void restoreHistory() {
        String links = preferences.getString(RECENT_PAIRS, "");
        if (!links.isEmpty()) {
            recentPairs.addAll(Arrays.asList(links.split("\n")));
            indexRecentPairs();
        }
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

        editor.putString(RECENT, join(recent)).apply();
    }

    private static String join(List<String> selections) {
        StringBuilder value = new StringBuilder();
        for (String selection : selections) {
            if (value.length() > 0) {
                value.append('\n');
            }
            value.append(selection);
        }
        return value.toString();
    }

    private static String normalize(String pinyin) {
        return pinyin == null ? "" : pinyin.trim().toLowerCase(Locale.ROOT).replace('ü', 'v');
    }

    static final class Entry {
        final String text;
        final int frequency;
        final double logFrequency;

        Entry(String text, int frequency) {
            this.text = text;
            this.frequency = frequency;
            this.logFrequency = Math.log(frequency);
        }
    }

    private static final class Node {
        final String syllable;
        Map<Character, List<Node>> children;
        List<Entry> entries;

        Node(String syllable) {
            this.syllable = syllable;
        }

        Node child(String sound) {
            if (children == null) children = new HashMap<>();
            char initial = sound.charAt(0);
            List<Node> group = children.get(initial);
            if (group == null) {
                group = new ArrayList<>();
                children.put(initial, group);
            }
            for (Node child : group) {
                if (sound.equals(child.syllable)) return child;
            }
            Node child = new Node(sound);
            group.add(child);
            return child;
        }

        void sortEntries() {
            if (entries != null) Collections.sort(entries, BY_FREQUENCY);
            if (children != null) {
                for (List<Node> group : children.values()) {
                    for (Node child : group) child.sortEntries();
                }
            }
        }
    }

    private static final class Path {
        final String text;
        final String first;
        final String last;
        final double cost;

        Path(String text, String first, String last, double cost) {
            this.text = text;
            this.first = first;
            this.last = last;
            this.cost = cost;
        }

        static void offer(List<Path> paths, Path prefix, String word, double cost, boolean complete) {
            if (paths.size() == SENTENCE_CHOICES && paths.get(SENTENCE_CHOICES - 1).cost <= cost) return;
            String text = prefix.text + word;
            for (int i = 0; i < paths.size(); i++) {
                Path old = paths.get(i);
                if (text.equals(old.text) && (complete || word.equals(old.last))) {
                    if (old.cost <= cost) return;
                    paths.remove(i);
                    break;
                }
            }
            int index = 0;
            while (index < paths.size() && paths.get(index).cost <= cost) index++;
            paths.add(index, new Path(text, prefix.text.isEmpty() ? word : prefix.first, word, cost));
            if (paths.size() > SENTENCE_CHOICES) paths.remove(SENTENCE_CHOICES);
        }
    }
}
