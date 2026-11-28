package com.example.myapplication.ime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

@RunWith(AndroidJUnit4.class)
public class PinyinHistoryInstrumentedTest {
    @Test
    public void legacyChoicesMigrateAndNewChoicesSurviveReloadBySpelling() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context tests = InstrumentationRegistry.getInstrumentation().getContext();
        SharedPreferences prefs = tests.getSharedPreferences("history-test", Context.MODE_PRIVATE);
        prefs.edit().clear().putInt("candidate_事件", 8).commit();
        try {
            PinyinDictionary dictionary = load(target, prefs);
            assertEquals("事件", dictionary.query("shijian", 1).get(0));
            assertFalse(prefs.contains("candidate_事件"));
            assertEquals("你好", dictionary.query("nihao", 1).get(0));
            dictionary.recordSelection("shijian", "事件");
            dictionary.recordSelection("shijian", "实践");
            PinyinDictionary reopened = load(target, prefs);
            assertEquals("实践", reopened.query("shijian", 1).get(0));
            assertEquals("时间", reopened.query("sj", 1).get(0));
            assertEquals("我们今天一起吃饭", reopened.query("womenjintianyiqichifan", 1).get(0));
        } finally {
            prefs.edit().clear().commit();
        }
    }

    private static PinyinDictionary load(Context target, SharedPreferences prefs) throws Exception {
        try (Reader reader = new InputStreamReader(target.getAssets().open("pinyin.tsv"),
                StandardCharsets.UTF_8)) {
            return PinyinDictionary.read(reader, prefs);
        }
    }
}
