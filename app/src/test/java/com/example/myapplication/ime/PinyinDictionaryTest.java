package com.example.myapplication.ime;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.HashSet;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PinyinDictionaryTest {
    private static PinyinDictionary publicDictionary;

    @BeforeClass
    public static void loadBundledWords() throws Exception {
        try (Reader reader = new InputStreamReader(
                new FileInputStream("src/main/assets/pinyin.tsv"), StandardCharsets.UTF_8)) {
            publicDictionary = PinyinDictionary.read(reader, null);
        }
        try (Reader pairs = Files.newBufferedReader(Paths.get("src/main/assets/pinyin-pairs.tsv"))) {
            publicDictionary.readPairs(pairs);
        }
        try (Reader weights = Files.newBufferedReader(Paths.get("src/main/assets/pinyin-correction.txt"))) {
            publicDictionary.correction.read(weights);
        }
    }

    @Test
    public void fullPinyinUsesPublicFrequencyAndPhrasePronunciation() {
        assertFirst("ni", "你");
        assertFirst("nihao", "你好");
        assertFirst("xiexie", "谢谢");
        assertFirst("shijian", "时间");
        assertFirst("meiguanxi", "没关系");
        assertFirst("yinhang", "银行");
        assertFirst("yinyue", "音乐");
        assertFirst("weixin", "微信");
        assertEquals(publicDictionary.query("lv", 15), publicDictionary.query("lü", 15));
        assertTrue(publicDictionary.query("niha", 15).contains("你好"));
    }

    @Test
    public void composesPreviouslyUnlistedSentencesFromWords() {
        assertFirst("womenjintianyiqichifan", "我们今天一起吃饭");
        assertFirst("womashangdaole", "我马上到了");
        assertFirst("mingtianjian", "明天见");
        assertTrue(publicDictionary.queryAll("womenjintianyiqichifan").size() > 1);
    }

    @Test
    public void initialsFindWordsAndCanComposeMultipleWords() {
        assertFirst("nh", "你好");
        assertFirst("wm", "我们");
        assertFirst("sj", "时间");
        assertFirst("ewm", "二维码");
        assertTrue(publicDictionary.query("wx", 15).contains("微信"));
        assertFirst("wmjtyqcf", "我们今天一起吃饭");
    }

    @Test
    public void recentChoiceOverridesFrequencyOnlyForThatInput() throws Exception {
        PinyinDictionary dictionary = homophones();
        assertEquals("时间", dictionary.query("shijian", 1).get(0));
        dictionary.recordSelection("shijian", "事件");
        dictionary.recordSelection("shijian", "实践");
        assertEquals(Arrays.asList("实践", "事件", "时间"), dictionary.query("shijian", 3));
        assertEquals("时间", dictionary.query("sj", 1).get(0));
        dictionary.recordSelection("shijian", "事件");
        assertEquals(Arrays.asList("事件", "实践", "时间"), dictionary.queryAll("shijian"));
        dictionary.recordSelection("sj", "实践");
        assertEquals("实践", dictionary.query("sj", 1).get(0));
        assertEquals("事件", dictionary.query("shijian", 1).get(0));
    }

    @Test
    public void usageEvictsLeastRecentlySelectedAndRetainsDictionaryWord() throws Exception {
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i <= PinyinDictionary.HISTORY_LIMIT; i++) {
            rows.append("候选").append(i).append("\tshi jian\t").append(1000 - i).append('\n');
        }
        PinyinDictionary dictionary = PinyinDictionary.read(new StringReader(rows.toString()), null);
        for (int i = 0; i < PinyinDictionary.HISTORY_LIMIT; i++) {
            dictionary.recordSelection("sj", "候选" + i);
        }
        dictionary.recordSelection("sj", "候选0");
        dictionary.recordSelection("sj", "候选" + PinyinDictionary.HISTORY_LIMIT);
        List<String> all = dictionary.queryAll("sj");
        assertEquals(PinyinDictionary.HISTORY_LIMIT + 1, all.size());
        assertEquals("候选0", all.get(1));
        assertEquals("候选1", all.get(all.size() - 1));
    }

    @Test
    public void expandedListStartsWithTheSameFifteenCandidates() {
        List<String> all = publicDictionary.queryAll("shi");
        assertTrue(all.size() > 15);
        assertEquals(all.subList(0, 15), publicDictionary.query("shi", 15));
        assertFalse(publicDictionary.isEmpty());
        assertTrue(publicDictionary.query("", 15).isEmpty());
        assertTrue(publicDictionary.query("ni", 0).isEmpty());
    }

    @Test
    public void completeSyllablesAndIncompletePrefixesKeepTheirOwnMatches() throws Exception {
        PinyinDictionary dictionary = PinyinDictionary.read(new StringReader(
                "如\tru\t100\n人\tr\t90\n有\tu\t80\n较低\tna\t10\n最高\tni\t100\n次高\tning\t90\n"), null);
        assertEquals(Collections.singletonList("如"), dictionary.queryAll("ru"));
        assertEquals(Arrays.asList("最高", "次高"), dictionary.query("n", 2));
    }

    @Test
    public void ranksSentencesAndMixedSpellingsWithBundledWords() {
        String[][] cases = {{"woshishi", "我试试"}, {"nishishi", "你试试"}, {"woqushishi", "我去试试"},
                {"nih", "你好"}, {"nhao", "你好"}, {"womenjt", "我们今天"},
                {"wmjintian", "我们今天"}, {"woss", "我试试"}};
        for (String[] example : cases) {
            List<String> all = publicDictionary.queryAll(example[0]);
            assertEquals(example[0], example[1], all.get(0));
            assertEquals(all.size(), new HashSet<>(all).size());
            assertEquals(all.subList(0, Math.min(15, all.size())), publicDictionary.query(example[0], 15));
        }
        assertEquals("试试", publicDictionary.queryAll("shishi", "我", false).get(0));
        assertEquals("实施", publicDictionary.queryAll("shishi", "", false).get(0));
    }

    @Test
    public void matchesWholeMixedInputAndLearnsOnlyAdjacentSubmissions() throws Exception {
        PinyinDictionary d = PinyinDictionary.read(new StringReader(
                "你\tni\t90\n好\thao\t60\n你好\tni hao\t110\n我\two\t120\n试试\tshi shi\t60\n"), null);
        d.readPairs(new StringReader("我\t试试\n"));
        assertTrue(d.queryAll("nhaox").isEmpty());
        assertTrue(d.queryAll("woshishi").contains("我试试"));
        assertEquals("试试", d.selected("woshishi", "我试试", "", true));
        assertEquals("我试试", d.query("woshishi", 1).get(0));
        assertTrue(d.following("试试", true).isEmpty());
        for (int i = 0; i <= PinyinDictionary.HISTORY_LIMIT; i++) d.selected("", "词" + i, "我", true);
        assertEquals("词256", d.following("我", true).get(0));
        assertFalse(d.following("我", true).contains("词0"));
        assertTrue(d.following("词256", true).isEmpty());
        assertEquals(Collections.singletonList("试试"), d.following("我", false));
        d.selected("", "未记录", "我", false);
        assertFalse(d.following("我", true).contains("未记录"));
        assertTrue(d.following("我", true).contains("试试"));
    }

    @Test
    public void wholeWordsPrecedeCharactersForViableFirstSyllables() {
        List<PinyinDictionary.Choice> choices = publicDictionary.choices("xier", "", false);
        assertEquals("希尔", choices.get(0).text);
        boolean prefixStarted = false;
        boolean foundXi = false;
        for (PinyinDictionary.Choice choice : choices) {
            if (choice.spelling.equals("xier")) {
                assertFalse(prefixStarted);
            } else {
                prefixStarted = true;
                assertEquals("xi", choice.spelling);
                if (choice.text.equals("希")) foundXi = true;
            }
        }
        assertTrue(foundXi);
        HashSet<String> readings = new HashSet<>();
        for (PinyinDictionary.Choice choice : publicDictionary.choices("xingan", "", false)) {
            readings.add(choice.spelling);
        }
        assertTrue(readings.containsAll(Arrays.asList("xin", "xing")));
        assertTrue(publicDictionary.choices("nhao", "", false).stream()
                .anyMatch(c -> c.spelling.equals("n") && c.text.equals("你")));
    }

    @Test
    public void bundledAssociationEndpointsExistInTheDictionary() throws Exception {
        HashSet<String> words = new HashSet<>();
        for (String row : Files.readAllLines(Paths.get("src/main/assets/pinyin.tsv"))) {
            words.add(row.substring(0, row.indexOf('\t')));
        }
        for (String row : Files.readAllLines(Paths.get("src/main/assets/pinyin-pairs.tsv"))) {
            for (String word : row.split("\t", -1)) assertTrue(word, words.contains(word));
        }
    }

    private static PinyinDictionary homophones() throws Exception {
        return PinyinDictionary.read(new StringReader(
                "时间\tshi jian\t90\n事件\tshi jian\t50\n实践\tshi jian\t10\n"), null);
    }

    @Test public void correctionsKeepOriginalDefaultAndConsumeExactlyTheTypedSpelling() {
        for (String[] sample : new String[][] {{"xieixe", "谢谢"}, {"nihap", "你好"},
                {"weixni", "微信"}, {"weixn", "微信"}, {"shanghaai", "上海"}}) {
            PinyinDictionary.Candidates original = publicDictionary.choices(sample[0], "", false, false);
            PinyinDictionary.Candidates result = publicDictionary.choices(sample[0], "", false);
            assertEquals(original.get(0).text, result.defaultChoice().text);
            assertEquals(original.get(0).text, result.get(0).text);
            assertTrue(result.subList(0, Math.min(3, result.size())).stream().anyMatch(
                    c -> c.correction != null && c.text.equals(sample[1]) && c.spelling.equals(sample[0])));
            assertEquals(original.groups, result.groups);
        }
        for (String key : new String[]{"ni", "xi", "weixi", "xiexie", "12345678901234567"}) {
            assertTrue(publicDictionary.choices(key, "", false).suggestions.isEmpty());
        }
        PinyinDictionary.Candidates blank = new PinyinDictionary.Candidates();
        assertTrue(blank.defaultChoice() == null);
    }

    @Test public void oneLetterCompletionsKeepTheDefaultAndOriginalNoteWords() {
        String key = "diliuga";
        PinyinDictionary.Candidates base = publicDictionary.choices(key, "", false, false);
        PinyinDictionary.Candidates shown = publicDictionary.choices(key, "", false);
        assertFalse(base.subList(0, 3).stream().anyMatch(c -> c.text.equals("第六感")));
        assertTrue(shown.subList(0, 3).stream().anyMatch(c -> c.text.equals("第六感") && c.correction == null));
        assertEquals(base.defaultChoice().text, shown.defaultChoice().text);
        assertEquals(base.groups.get(key), shown.originalWords);
        assertEquals(base.size(), shown.size());
        assertEquals(1, Collections.frequency(shown.groups.get(key), "第六感"));
        assertTrue(shown.suggestions.isEmpty());
        assertTrue(publicDictionary.correctionHits("tiao", "", false).isEmpty());
        assertTrue(publicDictionary.correctionHits("ifu", "", false).isEmpty());
        assertTrue(publicDictionary.choices("lirn", "", false).subList(0, 3).stream()
                .anyMatch(c -> c.text.equals("历任") && c.correction != null));
    }

    private static void assertFirst(String spelling, String expected) {
        assertEquals(spelling, expected, publicDictionary.query(spelling, 1).get(0));
    }
}
