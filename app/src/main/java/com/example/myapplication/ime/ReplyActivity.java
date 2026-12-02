package com.example.myapplication.ime;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.ResultReceiver;
import android.text.InputFilter;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.util.Log;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.example.myapplication.BuildConfig;
import com.example.myapplication.UiSupport;

import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ReplyActivity extends AppCompatActivity {
    private static final ExecutorService SETTINGS_IO = Executors.newSingleThreadExecutor();
    private EditText field;
    private EditText token;

    static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("reply_service", MODE_PRIVATE);
    }

    static boolean blank(String text) {
        return text.matches("[\\s\\p{Z}]*");
    }

    static URL endpoint(String address) throws MalformedURLException {
        URL url = new URL(address);
        try {
            url.toURI();
        } catch (URISyntaxException e) {
            MalformedURLException invalid = new MalformedURLException("请输入有效的服务地址");
            invalid.initCause(e);
            throw invalid;
        }
        boolean local = BuildConfig.DEBUG && "http".equals(url.getProtocol()) && "127.0.0.1".equals(url.getHost());
        if ((!local && !"https".equals(url.getProtocol())) || url.getHost().isEmpty()
                || url.getPort() > 65535 || url.getUserInfo() != null || url.getQuery() != null
                || url.getRef() != null || !"/replies".equals(url.getPath())) {
            throw new MalformedURLException("请输入以 /replies 结尾的 HTTPS 地址");
        }
        return url;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        ResultReceiver receiver = getIntent().getParcelableExtra("edited");
        String title = receiver == null ? "回复建议服务" : "修改参考文字";
        setTitle(title);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(UiSupport.surfaceColor(this));
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(page);
        page.addView(UiSupport.buildTopBar(this, title, this::finish), UiSupport.matchWrap());
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(14), dp(16), dp(16));
        page.addView(body, UiSupport.matchWrap());
        setContentView(scroll);

        if (receiver == null) {
            TextView privacy = UiSupport.makeLabel(this,
                    "仅在点击「生成」时提交当前预览片段。访问令牌保存在本机，不随系统备份。",
                    14, UiSupport.secondaryTextColor(this), Gravity.START);
            UiSupport.styleCard(this, privacy);
            LinearLayout.LayoutParams info = UiSupport.matchWrap();
            info.bottomMargin = dp(12);
            body.addView(privacy, info);
        }
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        UiSupport.styleCard(this, form);
        body.addView(form, UiSupport.matchWrap());
        field = addField(form, receiver == null ? "服务地址" : "参考片段");
        field.setId(android.R.id.edit);
        String[] retained = (String[]) getLastCustomNonConfigurationInstance();
        if (receiver != null) {
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            field.setGravity(Gravity.TOP | Gravity.START);
            field.setMinLines(4);
            field.setMaxLines(8);
            field.setHint("输入或粘贴对方的消息");
            field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2000)});
            field.setText(retained == null ? getIntent().getStringExtra("draft") : retained[0]);
            TextView limit = UiSupport.makeLabel(this, "最多 2000 字", 12,
                    UiSupport.secondaryTextColor(this), Gravity.END);
            form.addView(limit, UiSupport.matchWrap());
        } else {
            SharedPreferences prefs = settings(this);
            field.setSingleLine();
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
            field.setHint("https://example.com/replies");
            field.setText(retained == null ? prefs.getString("url", "") : retained[0]);
            token = addField(form, "访问令牌");
            token.setSingleLine();
            token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            token.setHint("自有服务访问令牌");
            token.setText(retained == null ? prefs.getString("token", "") : retained[1]);
            Button reveal = UiSupport.makeButton(this, "显示令牌", "显示访问令牌", v -> toggleToken((Button) v));
            UiSupport.styleSecondaryButton(this, reveal);
            LinearLayout.LayoutParams atEnd = new LinearLayout.LayoutParams(-2, dp(36));
            atEnd.gravity = Gravity.END;
            atEnd.topMargin = dp(6);
            form.addView(reveal, atEnd);
        }
        LinearLayout actions = new LinearLayout(this);
        LinearLayout.LayoutParams actionRow = UiSupport.matchWrap();
        actionRow.topMargin = dp(14);
        body.addView(actions, actionRow);
        Button cancel = UiSupport.makeButton(this, "取消", "取消", v -> finish());
        UiSupport.styleSecondaryButton(this, cancel);
        actions.addView(cancel, new LinearLayout.LayoutParams(0, dp(46), 1));
        Button save = UiSupport.makeButton(this, receiver == null ? "保存" : "使用这段文字",
                receiver == null ? "保存回复建议服务" : "使用这段文字", v -> {
                    if (receiver != null) useDraft(receiver);
                    else saveSettings((Button) v);
                });
        UiSupport.stylePrimaryButton(this, save);
        LinearLayout.LayoutParams submit = new LinearLayout.LayoutParams(0, dp(46), 1);
        submit.leftMargin = dp(10);
        actions.addView(save, submit);
    }

    private EditText addField(LinearLayout form, String title) {
        TextView label = UiSupport.makeLabel(this, title, 15, UiSupport.primaryTextColor(this), Gravity.START);
        label.setPadding(0, form.getChildCount() == 0 ? 0 : dp(12), 0, dp(6));
        form.addView(label, UiSupport.matchWrap());
        EditText input = new EditText(this);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setSaveEnabled(false);
        input.setTextSize(15);
        UiSupport.styleInputField(this, input);
        form.addView(input, UiSupport.matchWrap());
        return input;
    }

    private void toggleToken(Button reveal) {
        boolean show = token.getTransformationMethod() != null;
        int cursor = token.getSelectionEnd();
        token.setTransformationMethod(show ? null : PasswordTransformationMethod.getInstance());
        token.setSelection(Math.max(0, cursor));
        reveal.setText(show ? "隐藏令牌" : "显示令牌");
        reveal.setContentDescription(show ? "隐藏访问令牌" : "显示访问令牌");
    }

    @Override public Object onRetainCustomNonConfigurationInstance() {
        // 旋转时在内存中移交未提交内容，敏感文本不进入系统保存的窗口状态。
        return new String[]{field.getText().toString(), token == null ? null : token.getText().toString()};
    }

    private void useDraft(ResultReceiver receiver) {
        String value = field.getText().toString();
        if (blank(value)) {
            showFieldError(field, "请输入有效的参考文字");
            return;
        }
        Bundle data = new Bundle();
        data.putString("draft", value);
        receiver.send(RESULT_OK, data);
        UiSupport.toast(this, "回到原输入框，点「回复」即可预览和生成");
        finish();
    }

    private void saveSettings(Button save) {
        String address = field.getText().toString().trim();
        String secret = token.getText().toString().trim();
        boolean clear = address.isEmpty() && secret.isEmpty();
        if (!clear) {
            if (address.isEmpty()) {
                showFieldError(field, "请输入服务地址");
                return;
            }
            try {
                endpoint(address);
            } catch (MalformedURLException e) {
                showFieldError(field, "请输入有效的 HTTPS 服务地址，以 /replies 结尾");
                return;
            }
            if (secret.isEmpty() || !secret.matches("[!-~]+")) {
                showFieldError(token, secret.isEmpty() ? "请输入访问令牌" : "令牌仅支持可见 ASCII 字符，不能包含空格");
                return;
            }
        }

        save.setEnabled(false);
        field.setEnabled(false);
        token.setEnabled(false);
        SharedPreferences.Editor prefs = settings(this).edit();
        if (clear) prefs.remove("url").remove("token");
        else prefs.putString("url", address).putString("token", secret);
        SETTINGS_IO.execute(() -> {
            boolean saved = prefs.commit();
            if (!saved) Log.e(UiSupport.TAG_IME, "saveReplySettings reason=读写失败");
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (saved) {
                    UiSupport.toast(this, clear ? "已清空回复建议服务配置" : "已保存回复建议服务配置");
                    finish();
                } else {
                    save.setEnabled(true);
                    field.setEnabled(true);
                    token.setEnabled(true);
                    UiSupport.toast(this, "配置未写入本机，请检查存储空间后重试");
                }
            });
        });
    }

    private void showFieldError(EditText input, String message) {
        input.requestFocus();
        input.setError(message);
    }

    private int dp(int value) { return UiSupport.dp(this, value); }
}
