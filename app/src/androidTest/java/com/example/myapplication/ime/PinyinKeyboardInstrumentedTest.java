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
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.inspector.WindowInspector;
import android.os.Debug;
import android.util.Log;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
    private long openedMs;
    private static final String DELETE = "删除拼音或前一个字符";

    @Before public void openEditor() {
        long started = SystemClock.elapsedRealtime();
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
            if (lookup(DELETE) != null) {
                openedMs = SystemClock.elapsedRealtime() - started;
                return;
            }
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("测试输入框未显示 EmojiKing 键盘");
    }

    @After public void closeEditor() {
        if (activity != null) device.runOnMainSync(() -> activity.finish());
    }

    private InputMethodManager keyboard() {
        return (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
    }

    @Test public void measureColdKeyboardAndFirstWord() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().containsKey("cold"));
        long start = SystemClock.elapsedRealtime();
        type("nihao");
        find("选择候选词你好");
        Log.i("CorrectionCold", "hostToKeyMs=" + openedMs
                + " firstWordMs=" + (SystemClock.elapsedRealtime()-start));
    }

    @Test public void correctionTapAndRawEnterConsumeTheOriginalComposition() {
        inputMode(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        type("weixn");
        find("选择候选词微信 · weixin");
        click("选择首个候选或输入空格");
        expect("为性能");
        setText("");
        type("weixn");
        click("选择候选词微信 · weixin");
        expect("微信");
        type("shanghaai");
        click("将当前拼音上屏");
        expect("微信shanghaai");
        setText("");
        type("diliuga");
        click("选择候选词第六感");
        expect("第六感");
        inputMode(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 0);
        type("xieixe");
        find("选择候选词系诶小儿");
        assertNull(lookup("选择候选词谢谢 · xiexie"));
    }

    /** Locates a view in the IME window on the UI thread. */
    private static View imeView(String description) {
        ArrayList<View> matches = new ArrayList<>();
        for (View root : WindowInspector.getGlobalWindowViews()) {
            root.findViewsWithText(matches, description, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            for (View match : matches) {
                String label = String.valueOf(match.getContentDescription());
                if (match.isShown() && (label.equals(description) || label.startsWith(description + "，"))) return match;
            }
            matches.clear();
        }
        return null;
    }

    private long lastKeyToDraw(String prefix, char letter, String expected) throws Exception {
        final CountDownLatch frame = new CountDownLatch(1);
        long[] drawn = {0};
        int[] xy = new int[2];
        View[] root = new View[1];
        ViewTreeObserver.OnDrawListener observer = () -> {
            if (drawn[0] == 0 && imeView(expected) != null) {
                drawn[0] = System.nanoTime();
                frame.countDown();
            }
        };
        device.runOnMainSync(() -> {
            for (char c : prefix.toCharArray()) {
                assertTrue(imeView("输入字母" + c).performClick());
            }
        });
        ui.waitForIdle(150, 3000);
        device.runOnMainSync(() -> {
            assertNull("目标候选已在末键之前显示", imeView(expected));
            View key = imeView("输入字母" + letter);
            key.getLocationOnScreen(xy);
            xy[0] += key.getWidth()/2;
            xy[1] += key.getHeight()/2;
            root[0] = key.getRootView();
            root[0].getViewTreeObserver().addOnDrawListener(observer);
        });
        long down = SystemClock.uptimeMillis();
        MotionEvent press = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, xy[0], xy[1], 0);
        MotionEvent release = MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, xy[0], xy[1], 0);
        long start;
        try {
            press.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            release.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            ui.injectInputEvent(press, true);
            start = System.nanoTime();
            ui.injectInputEvent(release, true);
            if (!frame.await(3, TimeUnit.SECONDS)) {
                fail("No candidate draw: editor=" + text() + ", candidateVisible=" + (lookup(expected) != null));
            }
        } finally {
            press.recycle();
            release.recycle();
            device.runOnMainSync(() -> root[0].getViewTreeObserver().removeOnDrawListener(observer));
        }
        device.runOnMainSync(() -> imeView("将当前拼音上屏").performClick());
        return (drawn[0] - start) / 1000;
    }

    private static long percentile(long[] timings, double q) {
        Arrays.sort(timings);
        return timings[(int)Math.ceil(q*timings.length)-1];
    }

    /** 回放由 train.samples 生成的冻结集；计时只包含键盘词典的候选查询。 */
    @Test public void measureFrozenCorrection() throws Exception {
        String corpus = InstrumentationRegistry.getArguments().getString("corpus");
        Assume.assumeTrue(corpus != null && android.os.Build.VERSION.SDK_INT >= 29);
        Context context = device.getTargetContext();
        ArrayList<String[]> rows = new ArrayList<>();
        int typos = 0, missing = 0;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                context.openFileInput(corpus), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] row = line.split("\\t", -1);
                if (!"test".equals(row[0])) continue;
                rows.add(row);
                if (!row[3].isEmpty()) typos++;
                if ("missing".equals(row[1])) missing++;
            }
        }
        assertTrue(missing > 0 && rows.size() > typos);
        PinyinDictionary dict = PinyinDictionary.load(context);
        long[] normalUs = new long[rows.size()-typos], typoUs = new long[typos], missingUs = new long[missing];
        for (String[] row : rows.subList(0, Math.min(128, rows.size()))) dict.choices(row[2], row[4], false);
        System.gc();
        SystemClock.sleep(150);
        long loaded = Debug.getPss(), peak = loaded;
        int n = 0, t = 0, m = 0, top = 0, missingTop = 0;
        for (String[] row : rows) {
            long start = System.nanoTime();
            PinyinDictionary.Candidates result = dict.choices(row[2], row[4], false);
            long us = (System.nanoTime() - start) / 1000;
            if (row[3].isEmpty()) normalUs[n++] = us;
            else {
                typoUs[t++] = us;
                boolean isMissing = "missing".equals(row[1]);
                if (isMissing) missingUs[m++] = us;
                for (int i = 0; i < Math.min(3, result.size()); i++) {
                    if (row[3].equals(result.get(i).text)) {
                        top++;
                        if (isMissing) missingTop++;
                        break;
                    }
                }
            }
            if ((n+t)%32 == 0) peak = Math.max(peak, Debug.getPss());
        }
        long[] draw = new long[20];
        inputMode(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        ui.waitForIdle(300, 3000);
        for (int i = -2; i < draw.length; i++) {
            long us = lastKeyToDraw("diliug", 'a', "选择候选词第六噶");
            if (i >= 0) draw[i] = us;
            if (i%4 == 0) peak = Math.max(peak, Debug.getPss());
        }
        System.gc();
        SystemClock.sleep(150);
        long hot = Debug.getPss();
        Log.i("CorrectionBench", "top=" + top + "/" + t + " missingTop=" + missingTop + "/" + m
                + " normalUs=" + percentile(normalUs,.5) + "/" + percentile(normalUs,.95)
                + " typoUs=" + percentile(typoUs,.5) + "/" + percentile(typoUs,.95)
                + " missingUs=" + percentile(missingUs,.5) + "/" + percentile(missingUs,.95)
                + " drawUs=" + percentile(draw,.5) + "/" + percentile(draw,.95)
                + " pssKiB=" + loaded + "/" + hot + "/" + Math.max(peak, hot));
    }

    @Test public void measureCorrectionOnDevice() throws Exception {
        String mode = InstrumentationRegistry.getArguments().getString("ranker");
        Assume.assumeTrue(mode != null && android.os.Build.VERSION.SDK_INT >= 29);
        Context context = device.getTargetContext();
        PinyinDictionary dict = PinyinDictionary.load(context);
        PinyinCorrection.Ranker saved = dict.ranker;
        long loadStart = System.nanoTime();
        if ("neural".equals(mode)) {
            dict.ranker = new QuantizedCorrection(device.getContext().getAssets().open("pinyin-ranker.bin"));
        } else if ("off".equals(mode)) dict.ranker = null;
        else assertEquals("stat", mode);
        long rankerLoadUs = (System.nanoTime() - loadStart)/1000;
        try {
            String[] normal = {"nihao","weixin","nhao","womenjt","xier","shijian","xiexi","nh"};
            String[] typos = {"xieixe","weixni","nihap","weixn","shanghaai","xiexiee","shnem","womeb"};
            long[] regular = new long[256], triggered = new long[256];
            System.gc();
            SystemClock.sleep(150);
            long loadedPss = Debug.getPss(), peak = loadedPss;
            for (int i=-64; i<256; i++) {
                int n=(i+64)%normal.length;
                long tick=System.nanoTime();
                dict.choices(normal[n], "", false);
                long middle=System.nanoTime();
                dict.choices(typos[n], "", false);
                long end=System.nanoTime();
                if (i >= 0) {
                    regular[i]=(middle-tick)/1000;
                    triggered[i]=(end-middle)/1000;
                    if (i%16==0) peak=Math.max(peak, Debug.getPss());
                }
            }
            long[] draw = new long[20];
            inputMode(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            for (int i=-2; i<draw.length; i++) {
                long us = lastKeyToDraw("xieix", 'e', "选择候选词系诶小儿");
                if (i>=0) draw[i]=us;
                if (i%4==0) peak=Math.max(peak, Debug.getPss());
            }
            System.gc();
            SystemClock.sleep(150);
            Log.i("CorrectionBench", "mode="+mode+" openMs="+openedMs+" rankerLoadUs="+rankerLoadUs
                    +" normalUs="+percentile(regular,.5)+"/"+percentile(regular,.95)
                    +" typoUs="+percentile(triggered,.5)+"/"+percentile(triggered,.95)
                    +" drawUs="+percentile(draw,.5)+"/"+percentile(draw,.95)
                    +" pssKiB="+loadedPss+"/"+Debug.getPss()+"/"+peak);
        } finally {
            dict.ranker=saved;
        }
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

    private void hideAndReopenIn(EditText destination) {
        long deadline = SystemClock.uptimeMillis() + 4000;
        while (keyboardHeightInEditor() == 0 && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(40);
        assertTrue("输入法应已显示", keyboardHeightInEditor() > 0);
        click("收起键盘");
        deadline = SystemClock.uptimeMillis() + 4000;
        while (lookup("收起键盘") != null && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(40);
        assertNull("输入法窗口应已收起", lookup("收起键盘"));
        assertEquals("输入法应已收起", 0, keyboardHeightInEditor());
        device.runOnMainSync(() -> destination.requestFocus());
        device.waitForIdleSync();
        device.runOnMainSync(() -> keyboard().showSoftInput(destination, InputMethodManager.SHOW_IMPLICIT));
        find("输入字母q");
    }

    @Test public void reopeningKeyboardReturnsFromAuxiliaryPanelsToTyping() {
        click("打开数字键盘");
        click("输入1");
        click("输入2");
        expect("12");
        hideAndReopenIn(other);
        for (String panel : new String[]{"打开符号面板", "切换到表情图库"}) {
            click(panel);
            find("返回文字键盘");
            hideAndReopenIn(other);
        }
        word("nihao", "你好");
        device.runOnMainSync(() -> assertEquals("你好", other.getText().toString()));
        expect("12");
    }

    /** 由屏幕上的字形边界生成实际点击坐标，包含横向滚动和音节分隔符。 */
    private void tapSpelling(int displayOffset) throws Exception {
        ui.waitForIdle(200, 2000);
        int[] point = new int[2];
        device.runOnMainSync(() -> {
            android.widget.TextView label = (android.widget.TextView) imeView("编辑拼音");
            label.getLocationOnScreen(point);
            point[0] += label.getCompoundPaddingLeft() + Math.round(label.getLayout().getPrimaryHorizontal(displayOffset));
            point[1] += label.getHeight() / 2;
        });
        tap(point[0], point[1]);
        device.waitForIdleSync();
    }

    @Test public void editSpellingInPlaceKeepsSuffixCandidatesAndKeyboardHeight() throws Exception {
        type("ceshi");
        find("选择候选词测试");
        ui.waitForIdle(300, 3000);
        int height = keyboardHeightInEditor();
        Rect q = keyBounds("输入字母q");
        Rect small = keyBounds("编辑拼音");
        tapSpelling(2);
        find("收起拼音编辑");
        assertTrue(keyBounds("编辑拼音").height() > small.height());
        assertEquals(height, keyboardHeightInEditor());
        assertEquals(q, keyBounds("输入字母q"));
        click(DELETE);
        expect("cshi");
        type("e");
        expect("ceshi");
        find("选择候选词测试");
        tapSpelling(3); // ce'|shi
        click("拼音光标左移");
        type("a");
        expect("caeshi");
        click(DELETE);
        click("拼音光标右移");
        type("s");
        expect("cesshi");
        click(DELETE);
        tapSpelling(0);
        click(DELETE);
        expect("ceshi");
        click("收起拼音编辑");
        assertNull(lookup("拼音光标左移"));
        click("选择候选词测试");
        expect("测试");
        assertEquals(q, keyBounds("输入字母q"));
    }

    @Test public void editSpellingAfterChoosingASyllableAndAcrossEditors() throws Exception {
        type("xier");
        find("选择候选词希尔");
        click("展开全部候选词");
        click("按音节选字xi");
        click("选择候选词希");
        expect("希er");
        tapSpelling(2);
        click(DELETE);
        expect("希r");
        type("e");
        expect("希er");
        click("将当前拼音上屏");
        expect("希er");
        type("ceshi");
        click("编辑拼音");
        device.runOnMainSync(() -> other.requestFocus());
        device.waitForIdleSync();
        type("nihao");
        click("选择候选词你好");
        device.runOnMainSync(() -> assertEquals("你好", other.getText().toString()));
        assertNull(lookup("收起拼音编辑"));
    }

    @Test public void longSpellingKeepsTheEditingPositionVisible() throws Exception {
        String original = "ceshiceshiceshiceshiceshiceshi";
        type(original);
        click("编辑拼音");
        ui.waitForIdle(300, 3000);
        device.runOnMainSync(() -> {
            android.widget.TextView label = (android.widget.TextView) imeView("编辑拼音");
            android.widget.HorizontalScrollView viewport = (android.widget.HorizontalScrollView) label.getParent();
            int end = label.getCompoundPaddingLeft() + Math.round(label.getLayout().getPrimaryHorizontal(label.length()));
            assertTrue(end > viewport.getWidth());
            assertTrue("末尾光标应在可见区", end <= viewport.getScrollX() + viewport.getWidth());
        });
        click("拼音光标左移");
        click(DELETE);
        expect(original.substring(0, original.length() - 2) + "i");
        click("收起拼音编辑");
        type("a");
        click("将当前拼音上屏");
        expect(original.substring(0, original.length() - 2) + "ia");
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
