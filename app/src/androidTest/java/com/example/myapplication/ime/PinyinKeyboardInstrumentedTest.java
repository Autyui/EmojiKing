package com.example.myapplication.ime;

import static org.junit.Assert.*;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.myapplication.MainActivity;
import com.example.myapplication.EmojiFileStore;
import com.example.myapplication.RichContentEditText;
import com.example.myapplication.catalog.EmojiCatalog;
import org.junit.After;
import org.junit.Before;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class PinyinKeyboardInstrumentedTest {
    private final Instrumentation device = InstrumentationRegistry.getInstrumentation();
    private UiAutomation ui;
    private Activity activity;
    private EditText editor;
    private EditText other;
    private static final String DELETE = "删除拼音或前一个字符";

    @Before public void openEditor() {
        Context context = device.getTargetContext();
        String ime = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        Assume.assumeTrue("设备需要选用 EmojiKing 键盘", ime != null && ime.startsWith(context.getPackageName() + "/"));
        ui = device.getUiAutomation();
        AccessibilityServiceInfo service = ui.getServiceInfo();
        service.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        ui.setServiceInfo(service);
        activity = device.startActivitySync(new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        device.runOnMainSync(() -> {
            LinearLayout form = new LinearLayout(activity);
            form.setOrientation(LinearLayout.VERTICAL);
            editor = new EditText(activity);
            other = new EditText(activity);
            form.addView(editor);
            form.addView(other);
            activity.setContentView(form);
            editor.requestFocus();
        });
        // 测试进程也承载输入法。冷启动时等待系统重新绑定服务后再操作按键。
        long deadline = SystemClock.uptimeMillis() + 8000;
        do {
            device.runOnMainSync(() -> {
                keyboard().restartInput(editor);
                keyboard().showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT);
            });
            SystemClock.sleep(300);
            if (lookup(DELETE) != null) return;
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("测试输入框未显示 EmojiKing 键盘");
    }

    @After public void closeEditor() {
        if (activity != null) device.runOnMainSync(() -> activity.finish());
    }

    private InputMethodManager keyboard() {
        return (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
    }

    private AccessibilityNodeInfo lookup(String description) {
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null) continue;
            for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(description)) {
                CharSequence name = node.getContentDescription();
                if (name != null && (description.contentEquals(name) || name.toString().startsWith(description + "，"))) return node;
            }
        }
        return null;
    }

    private AccessibilityNodeInfo find(String description) {
        long deadline = SystemClock.uptimeMillis() + 4000;
        do {
            AccessibilityNodeInfo node = lookup(description);
            if (node != null) return node;
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("找不到按键 " + description);
    }

    private void click(String description) {
        assertTrue(description, find(description).performAction(AccessibilityNodeInfo.ACTION_CLICK));
        device.waitForIdleSync();
    }

    private void type(String pinyin) {
        for (int i = 0; i < pinyin.length(); i++) click("输入字母" + pinyin.charAt(i));
    }

    private void word(String pinyin, String expected) {
        type(pinyin);
        click("选择候选词" + expected);
    }

    private void setText(String text) {
        device.runOnMainSync(() -> {
            editor.setText(text);
            editor.setSelection(text.length());
        });
        device.waitForIdleSync();
    }

    private String text() {
        String[] result = new String[1];
        device.runOnMainSync(() -> result[0] = editor.getText().toString());
        return result[0];
    }

    private void expect(String expected) {
        for (int i = 0; i < 20 && !expected.equals(text()); i++) SystemClock.sleep(25);
        assertEquals(expected, text());
    }

    private void inputMode(int type, int options) {
        device.runOnMainSync(() -> {
            editor.setInputType(type);
            editor.setImeOptions(options);
            keyboard().restartInput(editor);
        });
        SystemClock.sleep(150);
    }

    @Test public void enterConfirmsSpellingBeforeNewlineOrEditorAction() {
        inputMode(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, EditorInfo.IME_ACTION_NONE);
        type("ce");
        click("将当前拼音上屏");
        expect("ce");
        click("回车或执行输入框操作");
        expect("ce\n");

        int[] received = {0};
        inputMode(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEND);
        device.runOnMainSync(() -> editor.setOnEditorActionListener((view, action, event) -> {
            assertEquals(EditorInfo.IME_ACTION_SEND, action);
            received[0]++;
            return true;
        }));
        setText("");
        type("xier");
        find("选择候选词希尔");
        click("展开全部候选词");
        click("按音节选字xi");
        click("选择候选词希");
        click("收起候选词");
        click("将当前拼音上屏");
        expect("希er");
        device.runOnMainSync(() -> assertEquals(0, received[0]));
        click("回车或执行输入框操作");
        device.runOnMainSync(() -> assertEquals(1, received[0]));
    }

    private Rect keyBounds(String description) {
        Rect bounds = new Rect();
        find(description).getBoundsInScreen(bounds);
        return bounds;
    }

    private int keyboardHeightInEditor() {
        int[] height = new int[1];
        device.runOnMainSync(() -> height[0] = ViewCompat.getRootWindowInsets(editor)
                .getInsets(WindowInsetsCompat.Type.ime()).bottom);
        return height[0];
    }

    @Test public void composingAndChoosingKeepTheHostKeyboardHeight() throws Exception {
        ui.waitForIdle(300, 3000);
        int idleHeight = keyboardHeightInEditor();
        assertTrue(idleHeight > 0);
        Rect q = keyBounds("输入字母q");
        type("xianshi");
        find("选择候选词显示");
        ui.waitForIdle(300, 3000);
        assertEquals(idleHeight, keyboardHeightInEditor());
        assertEquals(q, keyBounds("输入字母q"));
        click("展开全部候选词");
        assertEquals(idleHeight, keyboardHeightInEditor());
        click("收起候选词");
        click("选择候选词显示");
        expect("显示");
        assertEquals(idleHeight, keyboardHeightInEditor());
        type("x");
        Rect clear = keyBounds("清空拼音");
        tap(clear.centerX(), clear.centerY());
        expect("显示");
        assertEquals(idleHeight, keyboardHeightInEditor());
        assertEquals(q, keyBounds("输入字母q"));
    }

    @Test public void adjacentLetterTargetsStayAlignedWhileTyping() throws Exception {
        click("切换到英文");
        ui.waitForIdle(400, 3000);
        for (String pair : new String[]{"ui", "jk", "nm"}) {
            Rect left = keyBounds("输入字母" + pair.charAt(0));
            Rect right = keyBounds("输入字母" + pair.charAt(1));
            assertEquals(left.right, right.left);
            assertEquals(left.centerY(), right.centerY());
            tap(left.right - 1, left.centerY());
            tap(right.left + 1, right.centerY());
        }
        expect("uijknm");
        click("切换到中文");
        ui.waitForIdle(400, 3000);
        Rect c = keyBounds("输入字母c");
        tap(c.centerX(), c.bottom - 2);
        find("清空拼音");
        ui.waitForIdle(300, 3000);
        assertEquals(c, keyBounds("输入字母c"));
        Rect e = keyBounds("输入字母e");
        tap(e.centerX(), e.top + 2);
        expect("uijknmce");
    }

    private void tap(int x, int y) {
        Rect point = new Rect(x, y, x + 1, y + 1);
        long down = SystemClock.uptimeMillis();
        touch(down, MotionEvent.ACTION_DOWN, point);
        touch(down, MotionEvent.ACTION_UP, point);
        device.waitForIdleSync();
    }

    @Test public void notePicturesSendOnceAndYieldToTheHostAfterTextCommit() throws Exception {
        Context context = device.getTargetContext();
        EmojiCatalog catalog = EmojiFileStore.getCatalog(context);
        EmojiCatalog.Item item = catalog.getPacks().get(0).getItems().get(0);
        int[] received = {0};
        android.content.SharedPreferences prefs = context.getSharedPreferences("ime-sticker-apps", 0);
        boolean wasEnabled = prefs.getBoolean(context.getPackageName(), true);
        try {
            prefs.edit().putBoolean(context.getPackageName(), true).commit();
            EmojiFileStore.updateItemNote(context, item.getId(), "可爱");
            device.runOnMainSync(() -> {
                RichContentEditText rich = new RichContentEditText(activity);
                rich.setListener(new RichContentEditText.Listener() {
                    @Override public void onImageReceived(android.graphics.Bitmap image, String mime) { received[0]++; }
                    @Override public void onImageRejected(String reason) { fail(reason); }
                });
                activity.setContentView(rich);
                editor = rich;
                rich.requestFocus();
                keyboard().showSoftInput(rich, InputMethodManager.SHOW_IMPLICIT);
            });
            find(DELETE);
            ui.waitForIdle(300, 3000);
            int idleHeight = keyboardHeightInEditor();
            assertTrue(idleHeight > 0);
            type("keai");
            find("备注表情候选");
            ui.waitForIdle(300, 3000);
            assertEquals(idleHeight, keyboardHeightInEditor());
            click("选择候选词可爱");
            expect("可爱");
            assertNull(lookup("备注表情候选"));
            assertEquals(0, received[0]);
            type("keai");
            find("选择候选词可爱");
            ui.waitForIdle(250, 3000);
            Rect pic = new Rect();
            find(item.getName()).getBoundsInScreen(pic);
            long now = SystemClock.uptimeMillis();
            touch(now, MotionEvent.ACTION_DOWN, pic);
            touch(now, MotionEvent.ACTION_UP, pic);
            device.waitForIdleSync();
            expect("可爱");
            device.runOnMainSync(() -> assertEquals(1, received[0]));
            assertNull(lookup("备注表情候选"));

            click("切换到表情图库");
            click("关闭本应用打字荐图");
            click("返回文字键盘");
            type("keai");
            find("选择候选词可爱");
            assertNull(lookup("备注表情候选"));
            click("清空拼音");
            click("切换到表情图库");
            click("开启本应用打字荐图");
            click("返回文字键盘");
            type("keai");
            find("备注表情候选");
            click("清空拼音");
            assertNull(lookup("备注表情候选"));
            inputMode(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 0);
            type("keai");
            find("选择候选词可爱");
            assertNull(lookup("备注表情候选"));
            click("清空拼音");
            inputMode(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            type("keai");
            find("选择候选词可爱");
            assertNull(lookup("备注表情候选"));
        } finally {
            EmojiFileStore.updateItemNote(context, item.getId(), item.getNote());
            prefs.edit().putBoolean(context.getPackageName(), wasEnabled).commit();
        }
    }

    @Test public void buildsAndRemembersAWordFromSyllableChoices() throws Exception {
        type("xier");
        find("选择候选词希尔");
        click("展开全部候选词");
        click("按音节选字xi");
        click("选择候选词希");
        expect("希er");
        click("删除一个拼音字母");
        expect("xier");
        click("按音节选字xi");
        click("选择候选词希");
        click("选择候选词儿");
        expect("希儿");

        Context target = device.getTargetContext();
        PinyinDictionary reopened = PinyinHistoryInstrumentedTest.load(target,
                target.getSharedPreferences("pinyin_usage", Context.MODE_PRIVATE));
        assertEquals("希儿", reopened.query("xier", 1).get(0));
        assertEquals("希尔", reopened.queryAll("xier", "", false).get(0));

        setText("");
        type("xier");
        click("选择首个候选或输入空格");
        expect("希儿");

        inputMode(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        setText("");
        type("xier");
        find("选择候选词希尔");
        assertNull(lookup("选择候选词希儿"));
        click("展开全部候选词");
        click("按音节选字xi");
        click("选择候选词希");
        click("选择候选词耳");
        expect("希耳");
        inputMode(InputType.TYPE_CLASS_TEXT, 0);
        setText("");
        type("xier");
        click("选择首个候选或输入空格");
        expect("希儿");

        inputMode(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        type("xier");
        find("选择候选词希尔");
        assertNull(lookup("选择候选词希儿"));
        click("展开全部候选词");
        click("按音节选字xi");
        click("选择候选词希");
        click("选择候选词耳");
        expect("希儿希耳");
        inputMode(InputType.TYPE_CLASS_TEXT, 0);
        type("xier");
        click("选择首个候选或输入空格");
        expect("希儿希耳希儿");
    }

    @Test public void sentenceNextWordAndEditorBoundaries() {
        word("woshishi", "我试试");
        expect("我试试");
        click("输入逗号");
        word("wo", "我");
        click("收起联想词");
        find("切换到表情图库");
        expect("我试试，我");
        click(DELETE);
        word("wo", "我");
        click("联想词试试");
        expect("我试试，我试试");
        word("wo", "我");
        click("选择首个候选或输入空格");
        expect("我试试，我试试我 ");
        word("wo", "我");
        type("nhao");
        click("选择候选词你好");
        expect("我试试，我试试我 我你好");
        word("wo", "我");
        find("联想词试试");
        device.runOnMainSync(() -> editor.setSelection(0));
        SystemClock.sleep(150);
        assertNull(lookup("联想词试试"));

        // 连续选词产生个人边，标点断开。用公开出边中没有的词检查隔离。
        setText("");
        word("wo", "我");
        word("yinhang", "银行");
        word("wo", "我");
        find("联想词银行");
        click("输入逗号");
        word("yinyue", "音乐");
        word("wo", "我");
        assertNull(lookup("联想词音乐"));
        inputMode(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        word("wo", "我");
        find("联想词试试");
        assertNull(lookup("联想词银行"));
        word("yinyue", "音乐");
        inputMode(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 0);
        word("wo", "我");
        assertNull(lookup("联想词试试"));
        word("yinyue", "音乐");
        inputMode(InputType.TYPE_CLASS_TEXT, 0);
        word("wo", "我");
        find("联想词银行");
        assertNull(lookup("联想词音乐"));
        device.runOnMainSync(() -> other.requestFocus());
        SystemClock.sleep(150);
        assertNull(lookup("联想词银行"));
        assertNull(lookup("联想词试试"));
    }

    private void touch(long down, int action, Rect bounds) {
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                bounds.centerX(), bounds.centerY(), 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            assertTrue(ui.injectInputEvent(event, true));
        } finally {
            event.recycle();
        }
    }

    private void hold(String key, int endAction, Runnable beforeRelease) {
        Rect bounds = new Rect();
        find(key).getBoundsInScreen(bounds);
        long down = SystemClock.uptimeMillis();
        touch(down, MotionEvent.ACTION_DOWN, bounds);
        try {
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 440);
            if (beforeRelease != null) beforeRelease.run();
        } finally {
            touch(down, endAction, bounds);
        }
        String after = text();
        SystemClock.sleep(200);
        assertEquals(after, text());
    }

    @Test public void deleteRepeatsAndStopsAcrossPanels() {
        setText("甲😀");
        click(DELETE);
        expect("甲");
        setText("甲乙丙丁");
        device.runOnMainSync(() -> editor.setSelection(1, 3));
        click(DELETE);
        expect("甲丁");
        String initial = "abcdefghijklmnop";
        setText(initial);
        type("wos");
        hold(DELETE, MotionEvent.ACTION_UP, null);
        assertTrue(initial.startsWith(text()) && text().length() <= initial.length() - 1);
        for (String panel : new String[]{"打开数字键盘", "打开符号面板"}) {
            click(panel);
            setText(initial);
            hold(DELETE, MotionEvent.ACTION_CANCEL, null);
            assertTrue(initial.startsWith(text()) && text().length() <= initial.length() - 3);
            click("返回文字键盘");
        }
        setText("甲");
        type("wos");
        click("展开全部候选词");
        hold("删除一个拼音字母", MotionEvent.ACTION_UP, null);
        expect("甲");
        setText(initial);
        hold(DELETE, MotionEvent.ACTION_UP, () -> device.runOnMainSync(() -> {
            other.setText("保留");
            other.setSelection(2);
            other.requestFocus();
        }));
        device.runOnMainSync(() -> assertEquals("保留", other.getText().toString()));
    }
}
