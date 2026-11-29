package com.example.myapplication.ime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.EditorInfo;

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
            dictionary.selected("", "开会", "我", true);
            InputConnectionWrapper rejectingEditor = new InputConnectionWrapper(null, false) {
                @Override public boolean commitText(CharSequence text, int position) { return false; }
            };
            assertNull(EmojiInputMethodService.submitWord(rejectingEditor, new EditorInfo(), dictionary,
                    "我", "shijian", "事件", null));
            PinyinDictionary reopened = load(target, prefs);
            assertFalse(reopened.following("我", true).contains("事件"));
            assertEquals("开会", reopened.following("我", true).get(0));
            assertEquals("试试", reopened.following("我", false).get(0));
            assertFalse(reopened.following("开会", true).contains("我"));
            assertEquals("实践", reopened.query("shijian", 1).get(0));
            assertEquals("时间", reopened.query("sj", 1).get(0));
            assertEquals("我们今天一起吃饭", reopened.query("womenjintianyiqichifan", 1).get(0));
        } finally {
            prefs.edit().clear().commit();
        }
    }

    @Test public void correctionCountsOnlyConfirmedUnambiguousPersonalSelections() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences prefs = InstrumentationRegistry.getInstrumentation().getContext()
                .getSharedPreferences("correction-test", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        try {
            PinyinDictionary dict = load(target, prefs);
            PinyinDictionary.Choice choice = dict.choices("weixn", "", false).suggestions.get(0);
            assertEquals("微信", choice.text);
            String key = "edit_" + choice.correction.feedback;
            InputConnectionWrapper yes = new InputConnectionWrapper(null,false) {
                @Override public boolean commitText(CharSequence text,int pos) { return true; }
            };
            InputConnectionWrapper no = new InputConnectionWrapper(null,false) {
                @Override public boolean commitText(CharSequence text,int pos) { return false; }
            };
            EditorInfo editor = new EditorInfo();
            editor.inputType = android.text.InputType.TYPE_CLASS_TEXT;
            assertNull(EmojiInputMethodService.submitWord(no, editor, dict, "", choice.spelling, choice.text, choice.correction));
            editor.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
            EmojiInputMethodService.submitWord(yes, editor, dict, "", choice.spelling, choice.text, choice.correction);
            assertFalse(prefs.contains(key));
            editor.imeOptions = 0;
            EmojiInputMethodService.submitWord(yes, editor, dict, "", choice.spelling, choice.text, choice.correction);
            PinyinDictionary reopened = load(target, prefs);
            assertEquals(1, prefs.getInt(key,0));
            assertEquals("微信", reopened.choices("weixn","",true).defaultChoice().text);
            assertFalse(reopened.choices("weixn","",true).suggestions.stream().anyMatch(c -> c.text.equals("微信")));
            PinyinDictionary.Choice repeated = reopened.choices("shanghaai","",false).suggestions.get(0);
            assertNull(repeated.correction.feedback);
        } finally {
            prefs.edit().clear().commit();
        }
    }

    static PinyinDictionary load(Context target, SharedPreferences prefs) throws Exception {
        try (Reader reader = new InputStreamReader(target.getAssets().open("pinyin.tsv"), StandardCharsets.UTF_8);
             Reader pairs = new InputStreamReader(target.getAssets().open("pinyin-pairs.tsv"), StandardCharsets.UTF_8)) {
            PinyinDictionary dictionary = PinyinDictionary.read(reader, prefs);
            dictionary.readPairs(pairs);
            try (Reader weights = new InputStreamReader(target.getAssets().open("pinyin-correction.txt"), StandardCharsets.UTF_8)) {
                dictionary.correction.read(weights);
            }
            return dictionary;
        }
    }
}
