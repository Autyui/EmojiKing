package com.example.myapplication.ime;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.database.sqlite.SQLiteException;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.example.myapplication.EmojiFileStore;
import com.example.myapplication.UiSupport;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public final class LexiconActivity extends AppCompatActivity {
    private static final int PICK_TSV = 1;
    // 新窗口的首次读取排在旧窗口已提交的词包操作之后。
    private static final Executor WORKER = Executors.newSingleThreadExecutor();
    private final List<View> packControls = new ArrayList<>();
    private LinearLayout list;
    private TextView status;
    private Button file, example;
    private DomainLexicons store;
    private int refresh;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("领域词库");
        store = DomainLexicons.get(this);
        LinearLayout root = column();
        root.setBackgroundColor(UiSupport.surfaceColor(this));
        root.addView(UiSupport.buildTopBar(this, "领域词库", this::finish));
        ScrollView scroll = new ScrollView(this);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout page = column();
        page.setPadding(dp(16), dp(14), dp(16), dp(16));
        scroll.addView(page);

        LinearLayout card = column();
        UiSupport.styleCard(this, card);
        page.addView(card, UiSupport.matchWrap());
        TextView title = UiSupport.makeLabel(this, "导入词包", 17, UiSupport.primaryTextColor(this), Gravity.START);
        title.setTypeface(null, Typeface.BOLD);
        card.addView(title);
        TextView format = UiSupport.makeLabel(this,
                "UTF-8 TSV 每行三列，用制表符分隔词面、空格分音节的拼音、正整数词频。单包最多 4 MiB，启用后合计最多 60,000 个词条。",
                14, UiSupport.secondaryTextColor(this), Gravity.START);
        format.setPadding(0, dp(6), 0, dp(12));
        card.addView(format);
        LinearLayout imports = new LinearLayout(this);
        file = UiSupport.makeButton(this, "从文件导入 TSV", "从文件导入 TSV", v -> pickFile());
        example = UiSupport.makeButton(this, "导入 IT 示例", "导入 IT 示例", v -> importSource(null));
        UiSupport.stylePrimaryButton(this, file);
        UiSupport.styleSecondaryButton(this, example);
        imports.addView(file, new LinearLayout.LayoutParams(0, dp(44), 1));
        LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(0, dp(44), 1);
        second.leftMargin = dp(10);
        imports.addView(example, second);
        card.addView(imports);
        status = UiSupport.makeLabel(this, "", 13, UiSupport.secondaryTextColor(this), Gravity.START);
        status.setPadding(dp(4), dp(8), dp(4), 0);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(status);
        list = column();
        page.addView(list);
        setContentView(root);
        loadPacks();
    }

    private void pickFile() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_TSV);
        } catch (ActivityNotFoundException error) {
            showFeedback(failure("pickLexicon", error), true);
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_TSV || result != RESULT_OK) return;
        Uri source = data == null ? null : data.getData();
        if (source == null) showFeedback("未取得文件地址，请重新选择 TSV 文件。", true);
        else importSource(source);
    }

    private void loadPacks() {
        update("listLexicons", () -> "");
    }

    private void importSource(Uri uri) {
        update("importLexicon", () -> {
            String name = uri == null ? "IT 示例" : EmojiFileStore.queryDisplayName(getContentResolver(), uri);
            try (InputStream in = uri == null ? getAssets().open("IT-example.tsv")
                    : getContentResolver().openInputStream(uri)) {
                return store.importPack(name, in);
            }
        });
    }

    private void update(String operation, Callable<String> action) {
        int requested = ++refresh;
        enableControls(false);
        WORKER.execute(() -> {
            String message;
            boolean failed = false;
            try {
                message = action.call();
            } catch (Exception error) {
                message = failure(operation, error);
                failed = true;
            }
            List<DomainLexicons.Pack> packs = null;
            try {
                packs = store.packs();
            } catch (SQLiteException | IllegalStateException error) {
                String reason = failure("listLexicons", error);
                message = message.isEmpty() ? reason : message + "。 " + reason;
                failed = true;
            }
            complete(requested, packs, message, failed);
        });
    }

    private String failure(String operation, Exception error) {
        UiSupport.logFailure(Log.WARN, UiSupport.TAG_IME, operation, error, null);
        String reason = error instanceof IllegalArgumentException ? error.getMessage() : UiSupport.classifyFailure(error);
        return ("listLexicons".equals(operation) ? "词包列表读取失败：" : "词库操作失败：") + reason;
    }

    private void complete(int requested, List<DomainLexicons.Pack> packs, String message, boolean failed) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || requested != refresh) return;
            showFeedback(message, failed);
            list.removeAllViews();
            packControls.clear();
            if (packs == null) {
                Button retry = UiSupport.makeButton(this, "重新读取词包", "重新读取词包", v -> loadPacks());
                UiSupport.styleSecondaryButton(this, retry);
                list.addView(retry);
                packControls.add(retry);
            } else if (packs.isEmpty()) {
                TextView empty = UiSupport.makeLabel(this, "暂无领域词库，导入 TSV 文件或 IT 示例即可使用。",
                        14, UiSupport.secondaryTextColor(this), Gravity.CENTER);
                UiSupport.styleCard(this, empty);
                list.addView(empty, cardParams());
            } else {
                for (DomainLexicons.Pack pack : packs) addPack(pack);
            }
            enableControls(true);
        });
    }

    private void enableControls(boolean enabled) {
        file.setEnabled(enabled);
        example.setEnabled(enabled);
        for (View control : packControls) control.setEnabled(enabled);
    }

    private void showFeedback(String message, boolean failed) {
        status.setText(message);
        status.setTextColor(failed ? UiSupport.dangerTextColor(this) : UiSupport.secondaryTextColor(this));
        status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void addPack(DomainLexicons.Pack pack) {
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        UiSupport.styleCard(this, card);
        LinearLayout labels = column();
        CheckBox toggle = new CheckBox(this);
        toggle.setText(pack.name);
        toggle.setTextColor(UiSupport.primaryTextColor(this));
        toggle.setChecked(pack.enabled);
        toggle.setOnCheckedChangeListener((v, enabled) -> update("toggleLexicon", () -> {
            store.change(pack.name, enabled, false);
            return enabled ? "已启用" : "已停用";
        }));
        labels.addView(toggle);
        labels.addView(UiSupport.makeLabel(this, (pack.enabled ? "已启用" : "已停用") + " · " + pack.count + " 词",
                13, UiSupport.secondaryTextColor(this), Gravity.START));
        card.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        Button remove = UiSupport.makeButton(this, "移除", "移除" + pack.name, v -> new AlertDialog.Builder(this)
                .setTitle("移除领域词库").setMessage("移除词包「" + pack.name + "」？").setNegativeButton("取消", null)
                .setPositiveButton("移除", (dialog, which) -> update("removeLexicon", () -> {
                    store.change(pack.name, false, true);
                    return "已移除";
                })).show());
        UiSupport.styleDangerButton(this, remove);
        card.addView(remove, new LinearLayout.LayoutParams(-2, dp(40)));
        packControls.add(toggle);
        packControls.add(remove);
        list.addView(card, cardParams());
    }

    private LinearLayout.LayoutParams cardParams() {
        LinearLayout.LayoutParams params = UiSupport.matchWrap();
        params.topMargin = dp(10);
        return params;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private int dp(int value) { return UiSupport.dp(this, value); }
}
