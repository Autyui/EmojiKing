package com.example.myapplication.ime;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import com.example.myapplication.ime.PinyinCorrection.Hit;
import com.example.myapplication.ime.PinyinDictionary.Candidates;

/** 在真实词典与显示合并逻辑间，对照不同候选池和离线评分。TSV 使用 UTF-8。 */
public final class GapStudy extends PinyinCorrection {
    private static final Path ASSETS = Paths.get("app/src/main/assets");
    private final PinyinDictionary dict;

    private GapStudy(PinyinDictionary dict) {
        super(dict.correction.words);
        this.dict = dict;
    }

    @Override boolean reserve(List<Hit> all, String text, double priority) {
        return true;
    }

    @Override void insert(List<Hit> all, Hit hit) {
        all.add(hit);
    }

    @Override void pruneBelow(List<Hit> all, double minimum) {
        all.removeIf(hit -> hit.score < minimum);
    }

    private static String id(Hit hit) {
        return hit.reading + '\t' + hit.text;
    }

    private void export(BufferedWriter out, int row, String raw, List<Hit> all) throws IOException {
        // 同一读音和词面可以来自多个相邻的相同字母。训练端从读音还原所有等价间隙。
        Map<String,Hit> unique = new LinkedHashMap<>();
        for (Hit hit : all) unique.putIfAbsent(id(hit), hit);
        List<Hit> ordered = new ArrayList<>(unique.values());
        sort(ordered);
        for (Hit hit : ordered) {
            double priority = hit.score;
            dict.correction.rank(Collections.singletonList(hit));
            out.write(row + "\t" + raw + "\t" + id(hit) + "\t" + priority + "\t" + hit.score);
            for (float feature : hit.features) out.write("\t" + feature);
            out.newLine();
        }
    }

    private static final class Scores {
        final double bonus, rank;
        Scores(String bonus, String rank) {
            this.bonus = Double.parseDouble(bonus);
            this.rank = Double.parseDouble(rank);
            if (!Double.isFinite(this.bonus) || !Double.isFinite(this.rank))
                throw new IllegalArgumentException("Non-finite prediction");
        }
    }

    private static Map<Integer,Map<String,Scores>> predictions(Path path) throws IOException {
        Map<Integer,Map<String,Scores>> rows = new HashMap<>();
        try (BufferedReader in = Files.newBufferedReader(path, UTF_8)) {
            for (String line; (line = in.readLine()) != null;) {
                String[] f = line.split("\t", -1);
                if (f.length != 5) throw new IOException("Expected five prediction columns");
                Map<String,Scores> row = rows.computeIfAbsent(Integer.valueOf(f[0]), n -> new HashMap<>());
                if (row.put(f[1] + '\t' + f[2], new Scores(f[3], f[4])) != null)
                    throw new IOException("Duplicate prediction at row " + f[0]);
            }
        }
        return rows;
    }

    private static List<Hit> pool(List<Hit> all, int width, Map<String,Scores> scores, boolean early) {
        Map<String,Hit> best = new LinkedHashMap<>();
        for (Hit hit : all) {
            Scores prediction = early ? scores.get(id(hit)) : null;
            double priority = hit.score + (prediction == null ? 0 : prediction.bonus);
            Hit prior = best.get(hit.text);
            if (prior == null || priority > prior.score)
                best.put(hit.text, new Hit(hit.reading, hit.text, hit.features, hit.feedback, priority));
        }
        List<Hit> sorted = new ArrayList<>(best.values());
        sort(sorted);
        return sorted.subList(0, Math.min(width, sorted.size()));
    }

    private static String top(Candidates result) {
        StringJoiner words = new StringJoiner(",");
        for (int i = 0; i < Math.min(3, result.size()); i++) words.add(result.get(i).text);
        return words.toString();
    }

    private void report(BufferedWriter out, int row, String key, String prev, String route, String base,
            String variant, List<Hit> hits, Map<String,Scores> scores) throws IOException {
        StringJoiner words = new StringJoiner(",");
        for (Hit hit : hits) words.add(hit.text);
        Candidates result = dict.choices(key, prev, false, false);
        dict.applyCorrections(result, key, prev, false, hits, (k, p, pool) -> {
            dict.correction.rank(pool);
            for (Hit hit : pool) {
                Scores prediction = scores.get(id(hit));
                if (prediction != null) hit.score = prediction.rank;
            }
        });
        out.write(row + "\t" + variant + "\t" + route + "\t" + base + "\t" + top(result)
                + "\t" + result.suggestions.size() + "\t" + words);
        out.newLine();
    }

    private void replay(BufferedWriter out, int row, String raw, String prev, String route, List<Hit> all,
            Map<String,Scores> scores, boolean neural) throws IOException {
        if (neural) {
            Set<String> expected = new HashSet<>();
            for (Hit hit : all)
                if (hit.features[7] == 1 && !hit.reading.startsWith(raw)) expected.add(id(hit));
            if (!expected.equals(scores.keySet())) throw new IOException("Incomplete or ineligible predictions at row " + row);
        }
        Map<String,Scores> stat = Collections.emptyMap();
        String base = top(dict.choices(raw, prev, false, false));
        report(out, row, raw, prev, route, base, "A8", dict.correctionHits(raw, prev, false), stat);
        for (int width : new int[]{16, 24}) {
            report(out, row, raw, prev, route, base, "B" + width, pool(all, width, stat, false), stat);
            if (neural) {
                report(out, row, raw, prev, route, base, "C" + width, pool(all, width, stat, false), scores);
                report(out, row, raw, prev, route, base, "D" + width, pool(all, width, scores, true), scores);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        PinyinDictionary dict;
        try (Reader lexicon = Files.newBufferedReader(ASSETS.resolve("pinyin.tsv"), UTF_8);
             Reader pairs = Files.newBufferedReader(ASSETS.resolve("pinyin-pairs.tsv"), UTF_8);
             Reader stat = Files.newBufferedReader(ASSETS.resolve("pinyin-correction.txt"), UTF_8)) {
            dict = PinyinDictionary.read(lexicon, null);
            dict.readPairs(pairs);
            dict.correction.read(stat);
        }
        if (args.length == 1 && args[0].equals("contracts")) {
            contracts(dict);
            return;
        }
        boolean export = args.length == 3 && args[0].equals("export");
        if (!export && !((args.length == 3 || args.length == 4) && args[0].equals("replay")))
            throw new IllegalArgumentException("export samples hits | replay samples report [predictions] | contracts");
        GapStudy study = new GapStudy(dict);
        Map<Integer,Map<String,Scores>> scores = args.length == 4 ? predictions(Paths.get(args[3])) : new HashMap<>();
        try (BufferedReader in = Files.newBufferedReader(Paths.get(args[1]), UTF_8);
             BufferedWriter out = Files.newBufferedWriter(Paths.get(args[2]), UTF_8)) {
            if (!export) out.write("row\tvariant\troute\tbase\ttop\thints\tpool\n");
            int row = 0;
            for (String line; (line = in.readLine()) != null; row++) {
                String[] f = line.split("\t", -1);
                if (f.length != 5) throw new IOException("Expected five sample columns at row " + row);
                String raw = f[2], prev = f[4];
                PinyinDictionary.CorrectionRoute route = dict.correctionRoute(raw);
                List<Hit> hits = dict.correctionHits(study, route, raw, prev, false);
                if (export) study.export(out, row, raw, hits);
                else {
                    Map<String,Scores> predictions = scores.remove(row);
                    study.replay(out, row, raw, prev, route.name().toLowerCase(Locale.ROOT), hits,
                            predictions == null ? Collections.emptyMap() : predictions, args.length == 4);
                }
            }
            if (!scores.isEmpty()) throw new IOException("Prediction outside sample range");
        }
    }

    private static void contracts(PinyinDictionary dict) throws IOException {
        String key = "bulongguolvqi", word = "布隆过滤器";
        for (String line : Files.readAllLines(ASSETS.resolve("IT-example.tsv"), UTF_8)) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] f = line.split("\t");
            DomainLexicons.active.words.computeIfAbsent(f[1].replace(" ", ""), k -> new ArrayList<>())
                    .add(new PinyinDictionary.Entry(f[0], Integer.parseInt(f[2])));
        }
        PinyinDictionary.Choice exact = dict.choices(key, "", true, true).get(0);
        if (!exact.text.equals(word) || !exact.domainOnly) throw new AssertionError("Domain exact choice");
        Candidates publicOnly = dict.choices(key, "", false, true);
        for (PinyinDictionary.Choice choice : publicOnly)
            if (choice.domainOnly || choice.text.equals(word)) throw new AssertionError("Domain term in public query");
        if (dict.choices("nihap", "", false, true).suggestions.isEmpty()
                || !dict.choices("nihap", "", false, false).suggestions.isEmpty())
            throw new AssertionError("Public correction switch");
        System.out.println("Domain exact choice, domainOnly, public-only and correction switch passed.");
    }
}
