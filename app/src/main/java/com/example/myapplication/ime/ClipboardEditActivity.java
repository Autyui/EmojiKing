package com.example.myapplication.ime;

import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Parcelable;
import android.text.InputType;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.example.myapplication.UiSupport;

public final class ClipboardEditActivity extends AppCompatActivity {
    private EditText editor;
    private Button save;
    private boolean loaded;

    @Override public Object onRetainCustomNonConfigurationInstance() {
        // 剪贴草稿和选区仅在旋转时由同一进程移交，避免整段文本进入系统状态包。
        return loaded ? editor.onSaveInstanceState() : null;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        supportRequestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setTitle("编辑剪贴内容");
        ClipboardHistory history = ClipboardHistory.get(this);
        long id = getIntent().getLongExtra("id", -1);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int gap = UiSupport.dp(this, 8);
        UiSupport.styleCard(this, panel);
        TextView title = UiSupport.makeLabel(this, "编辑剪贴内容", 18, UiSupport.primaryTextColor(this), Gravity.START);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(0, 0, 0, gap);
        panel.addView(title);
        editor = new EditText(this);
        editor.setId(android.R.id.edit);
        editor.setSaveEnabled(false);
        editor.setContentDescription("剪贴内容");
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        editor.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        editor.setMinLines(2);
        editor.setMaxLines(6);
        editor.setGravity(Gravity.TOP | Gravity.START);
        UiSupport.styleInputField(this, editor);
        panel.addView(editor, UiSupport.matchWrap());
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.END);
        actions.setPadding(0, gap, 0, 0);
        Button cancel = UiSupport.makeButton(this, "取消", "取消编辑", v -> finish());
        UiSupport.styleSecondaryButton(this, cancel);
        actions.addView(cancel, new LinearLayout.LayoutParams(0, UiSupport.dp(this, 44), 1));
        save = UiSupport.makeButton(this, "保存", "保存剪贴内容", v -> {
            String value = editor.getText().toString();
            if (value.isEmpty()) { editor.setError("请输入要保存的文本"); return; }
            setReady(false);
            history.submit("editClipboard", () -> history.edit(id, value), updated -> {
                if (isFinishing() || isDestroyed()) return;
                if (!updated) UiSupport.toast(this, "这条记录已被移除");
                finish();
            }, () -> {
                if (isFinishing() || isDestroyed()) return;
                setReady(true);
                UiSupport.toast(this, "保存剪贴内容失败，请重试");
            });
        });
        UiSupport.stylePrimaryButton(this, save);
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(0, UiSupport.dp(this, 44), 1);
        saveParams.leftMargin = gap;
        actions.addView(save, saveParams);
        panel.addView(actions);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        setContentView(scroll);
        Parcelable retained = (Parcelable) getLastCustomNonConfigurationInstance();
        loaded = retained != null;
        if (loaded) {
            editor.onRestoreInstanceState(retained);
        } else {
            setReady(false);
            history.submit("readClipboardEntry", () -> history.text(id), text -> {
                if (isFinishing() || isDestroyed()) return;
                if (text == null) {
                    UiSupport.toast(this, "这条记录已被移除");
                    finish();
                } else {
                    editor.setText(text);
                    editor.setSelection(text.length());
                    loaded = true;
                    setReady(true);
                    editor.requestFocus();
                }
            }, () -> {
                if (isFinishing() || isDestroyed()) return;
                UiSupport.toast(this, "读取剪贴内容失败，请重新打开这条记录");
                finish();
            });
        }
    }

    private void setReady(boolean ready) {
        editor.setEnabled(ready);
        save.setEnabled(ready);
    }
}
