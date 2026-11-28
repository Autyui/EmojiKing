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

    private static PinyinDictionary homophones() throws Exception {
        return PinyinDictionary.read(new StringReader(
                "时间\tshi jian\t90\n事件\tshi jian\t50\n实践\tshi jian\t10\n"), null);
    }

    private static void assertFirst(String spelling, String expected) {
        assertEquals(spelling, expected, publicDictionary.query(spelling, 1).get(0));
    }
}
