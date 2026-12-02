package com.example.myapplication.ime;

import static org.junit.Assert.*;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.*;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Rect;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.ColorDrawable;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.inspector.WindowInspector;
import android.os.Debug;
import android.os.Bundle;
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
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.graphics.ColorUtils;
import com.example.myapplication.UiSupport;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.espresso.action.ViewActions;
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
    private PinyinDictionary benchmarkDictionary;
    private String benchmark;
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
                benchmark = InstrumentationRegistry.getArguments().getString("benchmark");
                if (benchmark != null) {
                    benchmarkDictionary = PinyinDictionary.load(context);
                    if ("A8".equals(benchmark)) PinyinGapCorrection.disable(benchmarkDictionary);
                    else {
                        assertEquals("C16", benchmark);
                        assertTrue("Expected the app's default ranker",
                                benchmarkDictionary.search instanceof PinyinGapCorrection);
                    }
                }
                return;
            }
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("测试输入框未显示 EmojiKing 键盘");
    }

    @After public void closeEditor() {
        if ("A8".equals(benchmark) && benchmarkDictionary != null)
            PinyinGapCorrection.enable(benchmarkDictionary, activity.getAssets());
        if (activity != null) device.runOnMainSync(() -> activity.finish());
    }

    private InputMethodManager keyboard() {
        return (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
    }

    @Test public void informationPanelsKeepContrastAndScroll() {
        String theme = InstrumentationRegistry.getArguments().getString("panelTheme");
        Assume.assumeTrue(theme != null && android.os.Build.VERSION.SDK_INT >= 29);
        boolean custom = theme.startsWith("custom");
        assertEquals(theme.contains("night"), UiSupport.isNightMode(activity));
        assertEquals(theme.endsWith("land"), UiSupport.isLandscape(activity));
        String[] chips = {"切换中文或英文输入", "打开剪贴板", "打开回复建议", "打开数字键盘", "打开符号面板"};
        device.runOnMainSync(() -> {
            assertEquals(custom, imeView("自定义键盘背景") != null);
            int previousRight = 0;
            for (String chip : chips) {
                View button = imeView(chip);
                Rect visible = new Rect();
                assertTrue(chip, button.getGlobalVisibleRect(visible));
                assertEquals(chip, button.getWidth(), visible.width());
                if (previousRight != 0) assertEquals(UiSupport.dp(activity, 6), visible.left - previousRight);
                previousRight = visible.right;
            }
        });
        ClipboardHistory history = ClipboardHistory.get(activity);
        Assume.assumeTrue(history.entries().isEmpty() && history.enabledSince() == 0);
        android.content.SharedPreferences prefs = ReplyActivity.settings(activity);
        String url = prefs.getString("url", ""), token = prefs.getString("token", "");
        try {
            ArrayList<String> clips = new ArrayList<>();
            for (int i = 0; i < 20; ++i) clips.add("滚动条目" + i);
            history.record(clips);
            click("打开剪贴板");
            find("滚动条目19");
            device.runOnMainSync(() -> {
                View root = imeView("清空剪贴板历史").getRootView();
                TextView first = panelText(root, "滚动条目19");
                ListView list = ancestor(first, ListView.class);
                assertPanelColors(theme, "剪贴板", panelText(root, "最近 100 条 · 点按粘贴，长按编辑"), "清空剪贴板历史");
                assertTrue(list.canScrollVertically(1));
                list.setSelection(list.getCount() - 1);
            });
            find("滚动条目0");
            click("返回文字键盘");

            String reference = "滚动验证" + android.text.TextUtils.join("", java.util.Collections.nCopies(50, "用于检查长参考片段换行。"));
            setText(reference);
            device.runOnMainSync(editor::selectAll);
            prefs.edit().putString("url", "http://127.0.0.1:8765/replies").putString("token", "device-test").commit();
            click("打开回复建议");
            String last = "建议三。" + android.text.TextUtils.join("", java.util.Collections.nCopies(12, "这是一条用于验证换行的回复。"));
            View[] result = new View[1];
            for (int attempt = 0; attempt < 2; attempt++) {
                device.runOnMainSync(() -> {
                    View generate = imeView("生成回复建议");
                    assertTrue(generate.isEnabled());
                    generate.performClick();
                    assertFalse(generate.isEnabled());
                    assertNull("重新生成时清除已有草稿", imeView(last));
                });
                long deadline = SystemClock.uptimeMillis() + 5000;
                do {
                    device.runOnMainSync(() -> result[0] = imeView(last));
                    if (result[0] == null) SystemClock.sleep(40);
                } while (result[0] == null && SystemClock.uptimeMillis() < deadline);
                assertNotNull("合成服务第三条回复", result[0]);
            }
            device.runOnMainSync(() -> {
                assertEquals(3, ((LinearLayout) result[0].getParent()).getChildCount());
                View root = result[0].getRootView();
                TextView preview = panelText(root, reference);
                assertEquals(4, preview.getLayout().getLineCount());
                assertPanelColors(theme, "回复建议", panelText(root, "选择一条填入输入框"), "生成回复建议");
                ScrollView scroll = ancestor(result[0], ScrollView.class);
                assertTrue(scroll.canScrollVertically(1));
                View generate = imeView("生成回复建议");
                Rect before = new Rect(), after = new Rect();
                assertTrue(generate.getGlobalVisibleRect(before));
                scroll.scrollTo(0, scroll.getChildAt(0).getHeight());
                assertTrue(scroll.getScrollY() > 0);
                assertTrue(result[0].getGlobalVisibleRect(after));
                assertTrue(generate.getGlobalVisibleRect(after));
                assertEquals(before, after);
            });
            click("取消回复建议");
            device.runOnMainSync(() -> assertEquals(custom, imeView("自定义键盘背景") != null));
        } finally {
            history.clear();
            prefs.edit().putString("url", url).putString("token", token).commit();
        }
    }

    private static <T extends View> T ancestor(View child, Class<T> type) {
        while (!type.isInstance(child)) child = (View) child.getParent();
        return type.cast(child);
    }

    private static TextView panelText(View root, String text) {
        ArrayList<View> matches = new ArrayList<>();
        root.findViewsWithText(matches, text, View.FIND_VIEWS_WITH_TEXT);
        for (View view : matches) {
            if (view instanceof TextView && text.contentEquals(((TextView) view).getText())) return (TextView) view;
        }
        throw new AssertionError(text);
    }

    private void assertPanelColors(String theme, String title, TextView hint, String action) {
        assertNull(imeView("自定义键盘背景"));
        TextView hide = (TextView) imeView("收起键盘");
        View toolbar = (View) hide.getParent().getParent();
        int bar = ((ColorDrawable) toolbar.getBackground()).getColor();
        int surface = ((ColorDrawable) ((View) toolbar.getParent()).getBackground()).getColor();
        assertEquals(UiSupport.toolbarColor(activity), bar);
        assertEquals(UiSupport.imeSurfaceColor(activity), surface);
        double toolbarContrast = ColorUtils.calculateContrast(hide.getCurrentTextColor(), bar);
        double hintContrast = ColorUtils.calculateContrast(hint.getCurrentTextColor(), surface);
        TextView button = (TextView) imeView(action);
        Bitmap sample = Bitmap.createBitmap(button.getWidth(), button.getHeight(), Bitmap.Config.ARGB_8888);
        button.getBackground().draw(new Canvas(sample));
        double buttonContrast = Double.MAX_VALUE;
        for (int i = 2; i <= 8; i++) {
            int color = sample.getPixel(sample.getWidth() * i / 10, sample.getHeight() * i / 10);
            buttonContrast = Math.min(buttonContrast, ColorUtils.calculateContrast(button.getCurrentTextColor(), color));
        }
        sample.recycle();
        Log.i("PanelContrast", String.format(java.util.Locale.ROOT, "%s %s toolbar=%.2f hint=%.2f action=%.2f",
                theme, title, toolbarContrast, hintContrast, buttonContrast));
        assertTrue(toolbarContrast >= 4.5 && hintContrast >= 4.5 && buttonContrast >= 4.5);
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
        if ("C16".equals(benchmark)) assertTrue(PinyinGapCorrection.isLoaded(benchmarkDictionary));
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
        return lastKeyToDraw(prefix, letter, expected, true);
    }

    private long lastKeyToDraw(String prefix, char letter, String expected, boolean restart) throws Exception {
        setText("");
        if (restart) device.runOnMainSync(() -> keyboard().restartInput(editor));
        ui.waitForIdle(200, 3000);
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

    @Test public void defaultGapCorrectionLoadsOnDemandAndFallsBackOnReadFailure() {
        Assume.assumeFalse("A8".equals(benchmark));
        PinyinDictionary dict = PinyinDictionary.load(activity);
        assertTrue(dict.search instanceof PinyinGapCorrection);
        boolean alreadyLoaded = PinyinGapCorrection.isLoaded(dict);
        dict.choices("ceshi", "", false);
        dict.choices("ache", "", false, false);
        assertEquals(alreadyLoaded, PinyinGapCorrection.isLoaded(dict));
        PinyinDictionary.Candidates ranked = dict.choices("ache", "", false);
        assertTrue(PinyinGapCorrection.isLoaded(dict));
        assertTrue(ranked.subList(0, Math.min(3, ranked.size())).stream().anyMatch(c -> "马车".equals(c.text)));
        int[] reads = {0};
        PinyinGapCorrection.enable(dict, () -> {
            reads[0]++;
            throw new java.io.FileNotFoundException("test fixture");
        });
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                PinyinDictionary.Candidates result = dict.choices("ache", "", false);
                assertFalse(result.subList(0, Math.min(3, result.size())).stream().anyMatch(c -> "马车".equals(c.text)));
                assertSame(dict.correction, dict.search);
            }
            assertEquals(1, reads[0]);
        } finally {
            PinyinGapCorrection.enable(dict, activity.getAssets());
        }
    }

    /** 连续 PSS 采样在独立的内存轮启用，查询延迟轮不运行采样线程。 */
    private static final class PssSampler extends Thread implements AutoCloseable {
        final long before = Debug.getPss();
        final CountDownLatch started = new CountDownLatch(1);
        long peak = before, count, maxGapUs;
        private long phasePeak = before;
        private volatile boolean sampling = true;

        @Override public void run() {
            long last = System.nanoTime();
            started.countDown();
            while (sampling) {
                sample();
                long now = System.nanoTime();
                maxGapUs = Math.max(maxGapUs, (now - last) / 1000);
                last = now;
                count++;
                SystemClock.sleep(10);
            }
        }

        private synchronized long sample() {
            long pss = Debug.getPss();
            phasePeak = Math.max(phasePeak, pss);
            peak = Math.max(peak, pss);
            return pss;
        }

        synchronized void finishPhase(String mode, String phase) {
            long pss = sample();
            Runtime vm = Runtime.getRuntime();
            long heap = vm.totalMemory(), used = heap - vm.freeMemory();
            Log.i("CorrectionPss", "mode=" + mode + " pid=" + android.os.Process.myPid() + " phase=" + phase
                    + " endKiB=" + pss + " phasePeakKiB=" + phasePeak + " heapUsedBytes=" + used
                    + " heapTotalBytes=" + heap + " artAllocatedBytes=" + Debug.getRuntimeStat("art.gc.bytes-allocated"));
            phasePeak = pss;
        }

        @Override public void close() throws InterruptedException {
            sampling = false;
            join();
        }
    }

    /** 读取指定语料分组，候选查询与末键抬起至绘制分别计时。 */
    @Test public void measureFrozenCorrection() throws Exception {
        Bundle args = InstrumentationRegistry.getArguments();
        String corpus = args.getString("corpus");
        Assume.assumeTrue(corpus != null && android.os.Build.VERSION.SDK_INT >= 29);
        Context context = device.getTargetContext();
        ArrayList<String[]> rows = new ArrayList<>();
        String fold = args.getString("fold", "test");
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                context.openFileInput(corpus), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] row = line.split("\\t", -1);
                if (!fold.equals(row[0])) continue;
                rows.add(row);
            }
        }
        PinyinDictionary dict = PinyinDictionary.load(context);
        if (benchmark == null) {
            replayCorpus(dict, rows, null, "legacy");
            return;
        }
        String measurement = args.getString("measurement", "latency");
        assertFalse(PinyinGapCorrection.isLoaded(dict));
        if ("coldDraw".equals(measurement)) {
            inputMode(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            long draw = lastKeyToDraw("jia", 'i', "选择候选词家里 · jiali");
            assertEquals("C16".equals(benchmark), PinyinGapCorrection.isLoaded(dict));
            Log.i("CorrectionCold", "mode=" + benchmark + " pid=" + android.os.Process.myPid()
                    + " hostToKeyMs=" + openedMs + " firstEligibleDrawUs=" + draw);
        } else {
            assertTrue("Unknown measurement", Arrays.asList("latency", "memory", "profile").contains(measurement));
            replayCorpus(dict, rows, benchmark, measurement);
        }
    }

    private void replayCorpus(PinyinDictionary dict, ArrayList<String[]> rows, String mode,
            String measurement) throws Exception {
        int typos = 0, missing = 0;
        for (String[] row : rows) {
            if (!row[3].isEmpty()) typos++;
            if ("missing".equals(row[1])) missing++;
        }
        assertTrue(missing > 0 && rows.size() > typos);
        long[] normalUs = new long[rows.size()-typos], typoUs = new long[typos], missingUs = new long[missing];
        boolean legacy = mode == null;
        boolean profile = "profile".equals(measurement);
        boolean memory = profile || "memory".equals(measurement);
        boolean continuousDraw = profile && "true".equals(
                InstrumentationRegistry.getArguments().getString("continuousDraw"));
        boolean measureDraw = !profile || !"false".equals(
                InstrumentationRegistry.getArguments().getString("profileDraw", "true"));
        if (!legacy) {
            System.gc();
            SystemClock.sleep(150);
        }
        PssSampler sampler = memory ? new PssSampler() : null;
        try {
            if (memory) {
                sampler.start();
                assertTrue("PSS sampling did not start", sampler.started.await(3, TimeUnit.SECONDS));
                if (profile) sampler.finishPhase(mode, "before");
            }
            long coldUs = 0;
            if (!legacy) {
                long start = System.nanoTime();
                PinyinDictionary.Candidates first = dict.choices("jiai", "", false);
                coldUs = (System.nanoTime() - start) / 1000;
                assertTrue(first.suggestions.stream().anyMatch(c -> c.text.equals("家里")));
                assertEquals("C16".equals(mode), PinyinGapCorrection.isLoaded(dict));
            }
            long firstPss = memory ? Debug.getPss() : 0;
            if (profile) sampler.finishPhase(mode, "load");
            for (String[] row : rows.subList(0, Math.min(128, rows.size()))) dict.choices(row[2], row[4], false);
            System.gc();
            SystemClock.sleep(150);
            long loaded = memory || legacy ? Debug.getPss() : 0, peak = loaded;
            if (profile) sampler.finishPhase(mode, "warmup");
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
                if (legacy && (n+t)%32 == 0) peak = Math.max(peak, Debug.getPss());
            }
            if (profile) sampler.finishPhase(mode, "queries");
            long[] draw = new long[20];
            if (measureDraw) {
                inputMode(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
                ui.waitForIdle(300, 3000);
                for (int i = -2; i < draw.length; i++) {
                    long us = legacy ? lastKeyToDraw("diliug", 'a', "选择候选词第六噶")
                            : lastKeyToDraw("jia", 'i', "选择候选词家里 · jiali", !continuousDraw);
                    if (i >= 0) draw[i] = us;
                    if (legacy && i%4 == 0) peak = Math.max(peak, Debug.getPss());
                }
                if (profile) sampler.finishPhase(mode, "draw");
            }
            System.gc();
            SystemClock.sleep(150);
            long hot = memory || legacy ? Debug.getPss() : 0;
            if (memory) {
                if (profile) sampler.finishPhase(mode, "settled");
                sampler.close();
                peak = Math.max(Math.max(sampler.peak, firstPss), loaded);
                Log.i("CorrectionPss", "mode=" + mode + " pid=" + android.os.Process.myPid()
                        + " beforeKiB=" + sampler.before + " firstKiB=" + firstPss + " warmKiB=" + loaded
                        + " hotKiB=" + hot + " peakKiB=" + Math.max(peak, hot) + " samples=" + sampler.count
                        + " maxGapUs=" + sampler.maxGapUs);
                if (profile) {
                    long settledAt = SystemClock.elapsedRealtime();
                    Debug.MemoryInfo info = new Debug.MemoryInfo();
                    for (int afterGcMs : new int[]{150, 1000, 3000}) {
                        SystemClock.sleep(Math.max(0L, settledAt + afterGcMs - 150 - SystemClock.elapsedRealtime()));
                        Debug.getMemoryInfo(info);
                        Log.i("CorrectionPss", "mode=" + mode + " continuous=" + continuousDraw
                                + " afterGcMs=" + afterGcMs + " totalKiB=" + info.getTotalPss()
                                + " javaKiB=" + info.getMemoryStat("summary.java-heap")
                                + " nativeKiB=" + info.getMemoryStat("summary.native-heap")
                                + " graphicsKiB=" + info.getMemoryStat("summary.graphics")
                                + " codeKiB=" + info.getMemoryStat("summary.code")
                                + " gcCount=" + Debug.getRuntimeStat("art.gc.gc-count"));
                    }
                }
            }
            Log.i("CorrectionBench", "mode=" + (legacy ? "legacy" : mode) + " measurement=" + measurement
                    + " pid=" + android.os.Process.myPid() + " rows=" + rows.size() + " coldQueryUs=" + coldUs
                    + " top=" + top + "/" + t + " missingTop=" + missingTop + "/" + m
                    + " normalUs=" + percentile(normalUs,.5) + "/" + percentile(normalUs,.95)
                    + " typoUs=" + percentile(typoUs,.5) + "/" + percentile(typoUs,.95)
                    + " missingUs=" + percentile(missingUs,.5) + "/" + percentile(missingUs,.95)
                    + (measureDraw ? " drawUs=" + percentile(draw,.5) + "/" + percentile(draw,.95) : "")
                    + (legacy ? " pssKiB=" + loaded + "/" + hot + "/" + Math.max(peak, hot) : ""));
        } finally {
            if (memory && sampler.isAlive()) sampler.close();
        }
    }

    @Test public void rapidTypingDiscardsPendingCorrections() throws Exception {
        Assume.assumeTrue(benchmark != null && android.os.Build.VERSION.SDK_INT >= 29);
        inputMode(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        replacePendingInput(benchmarkDictionary, false);
        replacePendingInput(benchmarkDictionary, true);
    }

    private void replacePendingInput(PinyinDictionary dict, boolean changeEditor) throws Exception {
        PinyinCorrection.Ranker active = dict.ranker;
        CountDownLatch computed = new CountDownLatch(1), release = new CountDownLatch(1);
        boolean[] timedOut = {false}, staleFrame = {false};
        View[] root = new View[1];
        ViewTreeObserver.OnDrawListener checkFrame = () -> {
            if (imeView("选择候选词家里 · jiali") != null) staleFrame[0] = true;
        };
        dict.ranker = (key, previous, hits) -> {
            active.rank(key, previous, hits);
            if (!key.equals("jiai")) return;
            computed.countDown();
            try {
                timedOut[0] = !release.await(8, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                timedOut[0] = true;
            }
        };
        try {
            type("jiai");
            assertTrue("Old query must reach the ranker", computed.await(4, TimeUnit.SECONDS));
            device.runOnMainSync(() -> {
                root[0] = imeView(DELETE).getRootView();
                root[0].getViewTreeObserver().addOnDrawListener(checkFrame);
                if (changeEditor) {
                    other.requestFocus();
                    keyboard().restartInput(other);
                    keyboard().showSoftInput(other, InputMethodManager.SHOW_IMPLICIT);
                } else {
                    assertTrue(imeView(DELETE).performClick());
                    assertTrue(imeView("输入字母l").performClick());
                    assertTrue(imeView("输入字母i").performClick());
                }
            });
            if (changeEditor) ui.waitForIdle(100, 2000);
            release.countDown();
            if (changeEditor) {
                type("nihao");
                click("选择候选词你好");
                device.runOnMainSync(() -> assertEquals("你好", other.getText().toString()));
            } else {
                click("选择候选词家里");
                expect("家里");
            }
            device.runOnMainSync(() -> assertFalse("Superseded correction was drawn", staleFrame[0]));
            assertFalse("Old query timed out before its editor was changed", timedOut[0]);
        } finally {
            release.countDown();
            dict.ranker = active;
            device.runOnMainSync(() -> {
                if (root[0] != null && root[0].getViewTreeObserver().isAlive())
                    root[0].getViewTreeObserver().removeOnDrawListener(checkFrame);
            });
        }
    }

    @Test public void measureCorrectionOnDevice() throws Exception {
        String mode = InstrumentationRegistry.getArguments().getString("ranker");
        Assume.assumeTrue(mode != null && android.os.Build.VERSION.SDK_INT >= 29);
        Context context = device.getTargetContext();
        PinyinDictionary dict = PinyinDictionary.load(context);
        PinyinCorrection savedSearch = dict.search;
        PinyinCorrection.Ranker saved = dict.ranker;
        try {
            PinyinGapCorrection.disable(dict);
            long loadStart = System.nanoTime();
            if ("neural".equals(mode)) {
                dict.ranker = new QuantizedCorrection(device.getContext().getAssets().open("pinyin-ranker.bin"));
            } else if ("off".equals(mode)) dict.ranker = null;
            else assertEquals("stat", mode);
            long rankerLoadUs = (System.nanoTime() - loadStart)/1000;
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
            synchronized (dict) {
                dict.search = savedSearch;
                dict.ranker = saved;
            }
        }
    }

    private AccessibilityNodeInfo lookup(String description) {
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null) continue;
            for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(description)) {
                CharSequence name = node.getContentDescription();
                if (name == null) name = node.getText();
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

    @Test public void importedPackControlsExactAndMissingCandidates() throws Exception {
        DomainLexicons store = DomainLexicons.get(activity);
        String pack = "instrumented-IT-example";
        Assume.assumeTrue(store.packs().isEmpty());
        PinyinDictionary dictionary = PinyinDictionary.load(activity);
        if ("C16".equals(benchmark)) {
            dictionary.choices("jiai", "", false);
            assertTrue(PinyinGapCorrection.isLoaded(dictionary));
        }
        System.gc(); SystemClock.sleep(150);
        long before = Debug.getPss();
        try {
            long start = System.nanoTime();
            try (java.io.InputStream input = activity.getAssets().open("IT-example.tsv")) {
                assertEquals("新增 19 条，重复 0 条，无效 0 行",store.importPack(pack,input));
            }
            long micros = (System.nanoTime()-start)/1000;
            System.gc(); SystemClock.sleep(150);
            Log.i("LexiconBench","terms=19 importUs="+micros+" beforeKiB="+before+" activeKiB="+Debug.getPss());
            String rows = "布隆过滤器\tbu long guo lv qi\t200\n坏行\txxxxx\t1\n";
            assertEquals("新增 0 条，重复 1 条，无效 1 行",store.importPack(pack,
                    new java.io.ByteArrayInputStream(rows.getBytes(StandardCharsets.UTF_8))));
            String key = "bulongguolvqi", missing = "bulonguolvqi", word = "布隆过滤器";
            assertEquals(word,dictionary.choices(key,"",true).defaultChoice().text);
            assertFalse(dictionary.choices(key,"",false).groups.get(key).contains(word));
            type(missing);
            click("选择候选词布隆过滤器 · bulongguolvqi");
            expect(word);
            store.change(pack,false,false);
            assertFalse(dictionary.choices(key,"",true).groups.get(key).contains(word));
            store.change(pack,true,false);
            assertEquals(word,dictionary.choices(key,"",true).defaultChoice().text);
        } finally { store.change(pack,false,true); }
        assertTrue(store.packs().isEmpty());
    }

    @Test public void replyServicePreviewsInsertsAndDiscardsOnFocusChange() throws Exception {
        Assume.assumeTrue("需要本地合成服务",InstrumentationRegistry.getArguments().containsKey("replyFixture"));
        android.content.SharedPreferences prefs = ReplyActivity.settings(activity);
        String oldUrl=prefs.getString("url",""), oldToken=prefs.getString("token","");
        try {
            prefs.edit().putString("url","http://127.0.0.1:8765/replies").putString("token","device-test").commit();
            setText("明天有空吗？");
            device.runOnMainSync(() -> editor.selectAll());
            click("打开回复建议");
            find("明天有空吗？");
            saveReplyDraft("修改后的片段");
            device.runOnMainSync(() -> keyboard().restartInput(editor));
            ui.waitForIdle(200, 2000);
            click("打开回复建议");
            find("修改后的片段");
            click("生成回复建议");
            click("按修改后的内容回复。");
            expect("按修改后的内容回复。");
            setText("慢请求");
            device.runOnMainSync(() -> editor.selectAll());
            click("打开回复建议");
            click("生成回复建议");
            hideAndReopenIn(other);
            SystemClock.sleep(2100);
            assertNull(lookup("明天上午可以。"));
            device.runOnMainSync(() -> assertEquals("",other.getText().toString()));
        } finally { prefs.edit().putString("url",oldUrl).putString("token",oldToken).commit(); }
    }

    private void saveReplyDraft(String text) throws Exception {
        Instrumentation.ActivityMonitor monitor = device.addMonitor(ReplyActivity.class.getName(), null, false);
        try {
            click("修改参考文字");
            Activity editing = device.waitForMonitorWithTimeout(monitor, 4000);
            assertNotNull(editing);
            device.runOnMainSync(() -> {
                ((EditText) editing.findViewById(android.R.id.edit)).setText(text);
                ArrayList<View> save = new ArrayList<>();
                editing.getWindow().getDecorView().findViewsWithText(save, "使用这段文字", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                save.get(0).performClick();
            });
            long deadline = SystemClock.uptimeMillis() + 4000;
            while ((!editing.isDestroyed() || !activity.hasWindowFocus()) && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(40);
            }
            device.runOnMainSync(() -> keyboard().showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT));
            find("输入字母q");
            ui.waitForIdle(200, 2000);
        } finally {
            device.removeMonitor(monitor);
        }
    }

    @Test public void editedReplyDoesNotCrossFieldsWithSameId() throws Exception {
        assertEquals(View.NO_ID, editor.getId());
        assertEquals(editor.getId(), other.getId());
        setText("第一个输入框");
        device.runOnMainSync(() -> editor.selectAll());
        click("打开回复建议");
        saveReplyDraft("只属于第一个输入框的草稿");
        device.runOnMainSync(() -> {
            other.requestFocus();
            other.setText("第二个输入框");
            other.selectAll();
            keyboard().showSoftInput(other, InputMethodManager.SHOW_IMPLICIT);
        });
        ui.waitForIdle(200, 2000);
        click("打开回复建议");
        find("第二个输入框");
        assertNull(lookup("只属于第一个输入框的草稿"));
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
        for (String panel : new String[]{"打开符号面板", "切换到表情图库", "打开剪贴板"}) {
            click(panel);
            find("返回文字键盘");
            hideAndReopenIn(other);
        }
        word("nihao", "你好");
        device.runOnMainSync(() -> assertEquals("你好", other.getText().toString()));
        expect("12");
    }

    @Test public void clipboardCapturesEditsPastesAndClearsLocalHistory() throws Exception {
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 24);
        ClipboardHistory history = ClipboardHistory.get(activity);
        Assume.assumeTrue("需要空的测试剪贴板历史", history.enabledSince() == 0 && history.entries().isEmpty());
        ClipboardManager system = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData before = system.getPrimaryClip();
        Instrumentation.ActivityMonitor monitor = device.addMonitor(ClipboardEditActivity.class.getName(), null, false);
        try {
            click("打开剪贴板");
            system.setPrimaryClip(ClipData.newPlainText("", "关闭收录时复制"));
            click("自动收录复制文本");
            ClipData batch = ClipData.newPlainText("", "将被淘汰");
            for (int i = 1; i <= 100; i++) batch.addItem(new ClipData.Item("测试剪贴" + i));
            system.setPrimaryClip(batch);
            find("测试剪贴100");
            assertEquals(100, history.entries().size());
            assertEquals("测试剪贴1", history.entries().get(99).preview);
            system.setPrimaryClip(ClipData.newPlainText("", "测试剪贴88"));
            long orderDeadline = SystemClock.uptimeMillis() + 3000;
            while (!"测试剪贴88".equals(history.entries().get(0).preview)
                    && SystemClock.uptimeMillis() < orderDeadline) SystemClock.sleep(30);
            assertEquals("测试剪贴88", history.entries().get(0).preview);
            assertEquals(100, history.entries().size());
            ClipData secret = ClipData.newPlainText("", "不应保存");
            android.os.PersistableBundle flags = new android.os.PersistableBundle();
            flags.putBoolean("android.content.extra.IS_SENSITIVE", true);
            secret.getDescription().setExtras(flags);
            system.setPrimaryClip(secret);
            assertTrue(find("测试剪贴100").performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK));
            Activity editing = device.waitForMonitorWithTimeout(monitor, 4000);
            assertNotNull("长按打开单条编辑", editing);
            EditText field = editing.findViewById(android.R.id.edit);
            long deadline = SystemClock.uptimeMillis() + 3000;
            while (!field.isEnabled() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(30);
            device.runOnMainSync(() -> {
                assertEquals("测试剪贴100", field.getText().toString());
                field.setText("已修改\n保留换行");
                ArrayList<View> save = new ArrayList<>();
                editing.getWindow().getDecorView().findViewsWithText(save, "保存剪贴内容", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                save.get(0).performClick();
            });
            deadline = SystemClock.uptimeMillis() + 4000;
            while ((!editing.isDestroyed() || !activity.hasWindowFocus()) && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(40);
            }
            assertTrue(activity.hasWindowFocus());
            device.runOnMainSync(() -> keyboard().showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT));
            find("输入字母q");
            ui.waitForIdle(200, 2000);
            click("打开剪贴板");
            assertEquals("已修改\n保留换行", history.entries().get(1).preview);
            click("已修改\n保留换行");
            expect("已修改\n保留换行");
            click("打开剪贴板");
            click("清空剪贴板历史");
            click("取消清空");
            find("已修改\n保留换行");
            click("清空剪贴板历史");
            click("确认清空历史");
            find("自动收录复制文本");
            assertTrue(history.entries().isEmpty());
            assertEquals("不应保存", system.getPrimaryClip().getItemAt(0).getText());
            click("自动收录复制文本");
            click("返回文字键盘");
            inputMode(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 0);
            assertNull(lookup("打开剪贴板"));
        } finally {
            device.removeMonitor(monitor);
            history.setEnabled(false);
            if (before != null) system.setPrimaryClip(before);
            else if (android.os.Build.VERSION.SDK_INT >= 28) system.clearPrimaryClip();
            history.clear();
        }
    }

    @Test public void clipboardWriteFailuresRestoreControlsAndAllowRetry() throws Exception {
        ClipboardHistory history = ClipboardHistory.get(activity);
        Assume.assumeTrue(history.enabledSince() == 0 && history.entries().isEmpty());
        history.record(java.util.Collections.singletonList("待编辑样例"));
        long id = history.entries().get(0).id;
        android.database.sqlite.SQLiteDatabase db = history.getWritableDatabase();
        Instrumentation.ActivityMonitor monitor = device.addMonitor(ClipboardEditActivity.class.getName(), null, false);
        Activity opened = null;
        try {
            db.execSQL("CREATE TEMP TRIGGER reject_test_edit BEFORE UPDATE ON clips WHEN OLD.id=" + id
                    + " BEGIN SELECT RAISE(ABORT, 'test'); END");
            click("打开剪贴板");
            assertTrue(find("待编辑样例").performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK));
            Activity editing = device.waitForMonitorWithTimeout(monitor, 4000);
            opened = editing;
            assertNotNull(editing);
            awaitClipboardWork(history);
            EditText field = editing.findViewById(android.R.id.edit);
            ArrayList<View> save = new ArrayList<>();
            device.runOnMainSync(() -> {
                editing.getWindow().getDecorView().findViewsWithText(save, "保存剪贴内容", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                field.setText("可重试样例");
                save.get(0).performClick();
                assertFalse(save.get(0).isEnabled());
            });
            awaitClipboardWork(history);
            device.runOnMainSync(() -> {
                assertFalse(editing.isFinishing());
                assertTrue(field.isEnabled());
                assertTrue(save.get(0).isEnabled());
                assertEquals("可重试样例", field.getText().toString());
            });
            assertEquals("待编辑样例", history.text(id));
            db.execSQL("DROP TRIGGER reject_test_edit");
            device.runOnMainSync(() -> save.get(0).performClick());
            awaitClipboardWork(history);
            assertEquals("可重试样例", history.text(id));
            long until = SystemClock.uptimeMillis() + 4000;
            while (!activity.hasWindowFocus() && SystemClock.uptimeMillis() < until) SystemClock.sleep(30);
            device.runOnMainSync(() -> keyboard().showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT));
            click("打开剪贴板");
            db.execSQL("CREATE TEMP TRIGGER reject_test_clear BEFORE DELETE ON clips WHEN OLD.id=" + id
                    + " BEGIN SELECT RAISE(ABORT, 'test'); END");
            click("清空剪贴板历史");
            click("确认清空历史");
            find("自动收录复制文本");
            assertEquals("可重试样例", history.text(id));
            db.execSQL("DROP TRIGGER reject_test_clear");
            click("清空剪贴板历史");
            click("确认清空历史");
            find("暂无剪贴记录");
            assertTrue(history.entries().isEmpty());
        } finally {
            device.removeMonitor(monitor);
            db.execSQL("DROP TRIGGER IF EXISTS reject_test_edit");
            db.execSQL("DROP TRIGGER IF EXISTS reject_test_clear");
            db.delete("clips", "id=?", new String[]{Long.toString(id)});
            if (opened != null && !opened.isDestroyed()) device.runOnMainSync(opened::finish);
        }
    }

    private void awaitClipboardWork(ClipboardHistory history) throws InterruptedException {
        CountDownLatch idle = new CountDownLatch(1);
        history.submit("clipboardTestIdle", () -> true, value -> idle.countDown(), () -> fail("剪贴板队列未恢复"));
        assertTrue(idle.await(4, TimeUnit.SECONDS));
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
    @Test public void settingsPagesKeepValidationAndSaveReachable() {
        Context context = device.getTargetContext();
        android.content.SharedPreferences prefs = ReplyActivity.settings(context);
        String oldUrl = prefs.getString("url", null);
        String oldToken = prefs.getString("token", null);
        Activity gallery = device.startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK));
        Instrumentation.ActivityMonitor settings = device.addMonitor(ReplyActivity.class.getName(), null, false);
        try {
            onView(withContentDescription("图库与输入法设置")).perform(ViewActions.click());
            for (String group : new String[]{"输入法与扩展", "键盘外观", "图库与诊断"}) {
                onView(withText(group)).check(matches(withEffectiveVisibility(Visibility.VISIBLE)));
            }
            onView(withText("领域词库")).perform(ViewActions.scrollTo(), ViewActions.click());
            onView(withContentDescription("从文件导入 TSV")).check(matches(isClickable()));
            onView(withContentDescription("导入 IT 示例")).check(matches(isClickable()));
            onView(withContentDescription("返回")).perform(ViewActions.click());
            onView(withContentDescription("图库与输入法设置")).perform(ViewActions.click());
            onView(withText("回复建议服务")).perform(ViewActions.scrollTo(), ViewActions.click());
            Activity config = device.waitForMonitorWithTimeout(settings, 4000);
            assertNotNull(config);

            onView(withHint("自有服务访问令牌")).perform(ViewActions.scrollTo(), ViewActions.replaceText(""));
            onView(withId(android.R.id.edit)).perform(ViewActions.scrollTo(), ViewActions.click(),
                    ViewActions.replaceText("invalid"));
            find("收起键盘");
            onView(withContentDescription("保存回复建议服务")).perform(ViewActions.scrollTo())
                    .check(matches(isCompletelyDisplayed())).perform(ViewActions.click());
            onView(withId(android.R.id.edit)).check(matches(hasErrorText("请输入有效的 HTTPS 服务地址，以 /replies 结尾")));

            onView(withId(android.R.id.edit)).perform(ViewActions.scrollTo(), ViewActions.click(),
                    ViewActions.clearText(), ViewActions.typeText("https://example.invalid/replies"));
            onView(withContentDescription("保存回复建议服务")).perform(ViewActions.scrollTo(), ViewActions.click());
            onView(withHint("自有服务访问令牌")).check(matches(hasErrorText("请输入访问令牌")));
            onView(withHint("自有服务访问令牌")).perform(ViewActions.scrollTo(), ViewActions.click(),
                    ViewActions.typeText("fixture-token"));
            onView(withContentDescription("显示访问令牌")).perform(ViewActions.scrollTo(), ViewActions.click());
            onView(withContentDescription("隐藏访问令牌")).check(matches(isDisplayed()));
            onView(withContentDescription("保存回复建议服务")).perform(ViewActions.scrollTo(), ViewActions.click());
            long deadline = SystemClock.uptimeMillis() + 4000;
            while (!config.isDestroyed() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(30);
            onView(withContentDescription("图库与输入法设置")).check(matches(isDisplayed()));
            assertEquals("https://example.invalid/replies", prefs.getString("url", ""));
            assertEquals("fixture-token", prefs.getString("token", ""));
        } finally {
            device.removeMonitor(settings);
            device.runOnMainSync(gallery::finishAndRemoveTask);
            assertTrue(prefs.edit().putString("url", oldUrl).putString("token", oldToken).commit());
        }

        android.os.ResultReceiver sink = new android.os.ResultReceiver(null);
        Activity editing = device.startActivitySync(new Intent(context, ReplyActivity.class)
                .putExtra("edited", sink).putExtra("draft", "　 ").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            onView(withContentDescription("使用这段文字")).perform(ViewActions.scrollTo(), ViewActions.click());
            onView(withId(android.R.id.edit)).check(matches(hasErrorText("请输入有效的参考文字")));
        } finally {
            device.runOnMainSync(editing::finish);
        }
    }
}
