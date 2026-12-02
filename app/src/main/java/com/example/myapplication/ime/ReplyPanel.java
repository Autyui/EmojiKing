package com.example.myapplication.ime;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputConnection;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Space;
import android.widget.TextView;

import com.example.myapplication.UiSupport;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class ReplyPanel extends LinearLayout {
    private final EmojiInputMethodService ime;
    private final InputConnection editor;
    private final String draft;
    private final LinearLayout draftList;
    private final TextView status;
    private final Button generate;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private volatile HttpURLConnection request;
    private volatile boolean closed;

    ReplyPanel(EmojiInputMethodService ime, String draft) {
        super(ime);
        this.ime = ime;
        this.draft = draft;
        editor = ime.getCurrentInputConnection();
        setOrientation(VERTICAL);
        setBackgroundColor(UiSupport.imeSurfaceColor(ime));

        LinearLayout actions = new LinearLayout(ime);
        actions.setPadding(dp(10), dp(4), dp(10), dp(4));
        actions.setGravity(Gravity.CENTER_VERTICAL);
        addView(actions, new LayoutParams(-1, dp(44)));
        Button back = UiSupport.makeButton(ime, "返回", "取消回复建议", v -> ime.closeReplies());
        UiSupport.styleSecondaryButton(ime, back);
        actions.addView(back, UiSupport.wrapMatch());
        actions.addView(new Space(ime), new LayoutParams(0, 1, 1));
        Button modify = UiSupport.makeButton(ime, "修改", "修改参考文字", v -> edit());
        UiSupport.styleSecondaryButton(ime, modify);
        actions.addView(modify, UiSupport.wrapMatch());
        generate = UiSupport.makeButton(ime, "生成", "生成回复建议", v -> generate());
        generate.setEnabled(!ReplyActivity.blank(draft));
        UiSupport.stylePrimaryButton(ime, generate);
        LayoutParams primary = UiSupport.wrapMatch();
        primary.leftMargin = dp(8);
        actions.addView(generate, primary);

        ScrollView scroll = new ScrollView(ime);
        addView(scroll, new LayoutParams(-1, 0, 1));
        LinearLayout rows = new LinearLayout(ime);
        rows.setOrientation(VERTICAL);
        rows.setPadding(dp(10), dp(6), dp(10), dp(10));
        scroll.addView(rows);
        LinearLayout card = new LinearLayout(ime);
        card.setOrientation(VERTICAL);
        card.setPadding(dp(12), dp(8), dp(12), dp(8));
        card.setBackground(UiSupport.roundedRipple(ime, UiSupport.cardColor(ime),
                UiSupport.dividerColor(ime), dp(1), dp(12)));
        card.setOnClickListener(v -> edit());
        rows.addView(card, UiSupport.matchWrap());
        card.addView(UiSupport.makeLabel(ime, "参考片段（点击可修改）", 11,
                UiSupport.secondaryTextColor(ime), Gravity.START));
        TextView preview = UiSupport.makeLabel(ime, generate.isEnabled() ? draft : "复制对方消息，或点此输入参考文字",
                14, UiSupport.primaryTextColor(ime), Gravity.START);
        preview.setMaxLines(4);
        preview.setEllipsize(TextUtils.TruncateAt.END);
        preview.setOnClickListener(v -> edit());
        card.addView(preview, UiSupport.matchWrap());

        status = UiSupport.makeLabel(ime, "点「生成」将当前参考片段提交给配置的回复服务。", 12,
                UiSupport.secondaryTextColor(ime), Gravity.START);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(dp(6), dp(5), dp(6), dp(5));
        LayoutParams statusParams = UiSupport.matchWrap();
        statusParams.setMargins(0, dp(4), 0, dp(4));
        rows.addView(status, statusParams);
        draftList = new LinearLayout(ime);
        draftList.setOrientation(VERTICAL);
        rows.addView(draftList, UiSupport.matchWrap());
    }

    private void edit() {
        String target = EmojiInputMethodService.replyTarget(ime.getCurrentInputEditorInfo());
        ResultReceiver edited = new ResultReceiver(main) {
            @Override protected void onReceiveResult(int result, Bundle data) {
                if (result == Activity.RESULT_OK) ime.acceptReplyDraft(target, data.getString("draft", ""));
            }
        };
        ime.startActivity(new Intent(ime, ReplyActivity.class).putExtra("edited", edited)
                .putExtra("draft", draft).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void setStatus(String message, boolean error) {
        status.setText(message);
        status.setTextColor(error ? UiSupport.dangerTextColor(ime) : UiSupport.secondaryTextColor(ime));
        status.setBackground(error ? UiSupport.roundedRect(UiSupport.dangerSurfaceColor(ime),
                Color.TRANSPARENT, 0, dp(8)) : null);
    }

    private void generate() {
        draftList.removeAllViews();
        SharedPreferences prefs = ReplyActivity.settings(ime);
        String address = prefs.getString("url", ""), token = prefs.getString("token", "");
        if (address.isEmpty() || token.isEmpty()) {
            setStatus("请先在图库设置中配置「回复建议服务」", true);
            return;
        }
        generate.setEnabled(false);
        setStatus("正在生成回复建议…", false);
        network.execute(() -> fetch(address, token));
    }

    private void fetch(String address, String token) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) ReplyActivity.endpoint(address).openConnection();
            request = connection;
            if (closed) return;
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(25000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream out = connection.getOutputStream()) {
                out.write(new JSONObject().put("text", draft).toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                if (!closed) Log.w(UiSupport.TAG_IME, "requestReplies reason=服务响应错误 status=" + code);
                showFailure(code == 401 || code == 403 ? "服务拒绝授权，请检查访问令牌" :
                        code == 504 ? "模型响应超时，可重试" : "回复服务暂时不可用（HTTP " + code + "）");
                return;
            }
            String[] replies;
            try (InputStream in = connection.getInputStream()) {
                replies = readReplies(in);
            }
            main.post(() -> {
                if (!ime.isCurrentReply(this, editor)) return;
                generate.setEnabled(true);
                setStatus("选择一条填入输入框", false);
                draftList.removeAllViews();
                for (String reply : replies) addDraft(reply);
            });
        } catch (IOException | JSONException e) {
            if (!closed) {
                UiSupport.logFailure(Log.WARN, UiSupport.TAG_IME, "requestReplies", e, null);
                showFailure(e instanceof MalformedURLException ? "服务地址无效，请到图库设置修改" :
                        e instanceof SocketTimeoutException ? "请求超时，可重试" :
                        e instanceof JSONException || e instanceof ProtocolException ? "回复服务返回了无效数据" : "无法连接回复服务");
            }
        } finally {
            if (connection != null) connection.disconnect();
            request = null;
        }
    }

    private String[] readReplies(InputStream in) throws IOException, JSONException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        byte[] buffer = new byte[2048];
        int count;
        while ((count = in.read(buffer)) != -1) {
            if (data.size() + count > 16384) throw new ProtocolException();
            data.write(buffer, 0, count);
        }
        JSONArray items = new JSONObject(data.toString("UTF-8")).getJSONArray("replies");
        if (items.length() < 1 || items.length() > 3) throw new ProtocolException();
        String[] replies = new String[items.length()];
        for (int i = 0; i < replies.length; i++) {
            Object item = items.get(i);
            if (!(item instanceof String) || ((String) item).length() > 480 || ReplyActivity.blank((String) item)) {
                throw new ProtocolException();
            }
            replies[i] = (String) item;
        }
        return replies;
    }

    private void addDraft(String reply) {
        Button button = UiSupport.makeButton(ime, reply, reply, v -> {
            if (!ime.isCurrentReply(this, editor)) return;
            if (editor.commitText(reply, 1)) ime.closeReplies();
            else setStatus("输入框未接受这条回复，请重新定位输入框后重试", true);
        });
        button.setBackground(UiSupport.roundedRipple(ime, UiSupport.cardColor(ime),
                UiSupport.dividerColor(ime), dp(1), dp(12)));
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setTextColor(UiSupport.primaryTextColor(ime));
        button.setSingleLine(false);
        button.setMaxLines(4);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setTextSize(14);
        button.setPadding(dp(14), dp(10), dp(14), dp(10));
        LayoutParams params = UiSupport.matchWrap();
        params.bottomMargin = dp(8);
        draftList.addView(button, params);
    }

    private void showFailure(String message) {
        main.post(() -> {
            if (!ime.isCurrentReply(this, editor)) return;
            generate.setEnabled(true);
            setStatus(message, true);
        });
    }

    void cancel() {
        closed = true;
        HttpURLConnection pending = request;
        if (pending != null) pending.disconnect();
        network.shutdownNow();
    }

    @Override protected void onDetachedFromWindow() {
        cancel();
        super.onDetachedFromWindow();
    }

    private int dp(int value) { return UiSupport.dp(ime, value); }
}
