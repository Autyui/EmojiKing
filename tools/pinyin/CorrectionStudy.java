package com.example.myapplication.ime;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Exports the Android shortlists and replays final, visible candidate positions on the JVM. */
public final class CorrectionStudy {
    public static void main(String[] args) throws Exception {
        Path assets = Paths.get("app/src/main/assets");
        PinyinDictionary dict;
        try (Reader lexicon = Files.newBufferedReader(assets.resolve("pinyin.tsv"), UTF_8);
             Reader pairs = Files.newBufferedReader(assets.resolve("pinyin-pairs.tsv"), UTF_8)) {
            dict = PinyinDictionary.read(lexicon, null);
            dict.readPairs(pairs);
        }
        if (args.length == 4) {
            try (Reader weights = Files.newBufferedReader(Paths.get(args[2]), UTF_8)) {
                dict.correction.read(weights);
            }
        }
        PinyinCorrection.Ranker statistical = dict.ranker;
        QuantizedCorrection neural = args.length == 4
                ? new QuantizedCorrection(Files.newInputStream(Paths.get(args[3]))) : null;
        try (BufferedReader samples = Files.newBufferedReader(Paths.get(args[0]), UTF_8);
             BufferedWriter out = Files.newBufferedWriter(Paths.get(args[1]), UTF_8)) {
            String line;
            while ((line = samples.readLine()) != null) {
                String[] fields = line.split("\t", -1);
                String key = fields[2], prev = fields[4];
                PinyinDictionary.Candidates base = dict.choices(key, prev, false, false);
                List<PinyinCorrection.Hit> hits = dict.correctionHits(key, prev, false);
                dict.ranker = statistical;
                PinyinDictionary.Candidates stat = dict.choices(key, prev, false, true);
                dict.ranker = neural;
                PinyinDictionary.Candidates modelResult = neural == null ? base : dict.choices(key, prev, false, true);
                out.write(line + "\t" + top(base) + "\t" + top(stat) + "\t" + top(modelResult)
                        + "\t" + stat.suggestions.size() + "\t" + modelResult.suggestions.size());
                for (PinyinCorrection.Hit hit : hits) {
                    out.write("\t" + hit.reading + "|" + hit.text);
                    for (float f : hit.features) out.write("|" + f);
                }
                out.newLine();
            }
        }
    }

    private static String top(PinyinDictionary.Candidates list) {
        StringJoiner words = new StringJoiner(",");
        for (int i = 0; i < Math.min(3, list.size()); i++) words.add(list.get(i).text);
        return words.toString();
    }
}
