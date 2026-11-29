package com.example.myapplication.ime;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Layout;
import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.example.myapplication.UiSupport;

/** 光标只在未选定的拼音字母间移动，宿主继续持有输入焦点。 */
final class PinyinBar extends LinearLayout {
    static final int EXPANDED_HEIGHT = 48;
    private final TextView label;
    private final HorizontalScrollView scroll;
    private final Button left, right, end;
    private int fixedChars, separator;
    int cursor = -1;

    PinyinBar(Context context, Runnable clear, Runnable showKeys) {
        super(context);
        setGravity(Gravity.CENTER_VERTICAL);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setPadding(dp(8), 0, dp(4), 0);
        setElevation(dp(2));
        setBackground(UiSupport.roundedRect(0xf01e293b, 0x33ffffff, dp(1), dp(8)));
        scroll = new HorizontalScrollView(context);
        scroll.setFillViewport(true);
        scroll.setHorizontalScrollBarEnabled(false);
        label = new TextView(context) {
            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                if (cursor < 0) return;
                Layout line = getLayout();
                float x = caretX();
                int top = getTotalPaddingTop();
                canvas.drawRect(x, top, x + dp(2), top + line.getLineBottom(0), getPaint());
            }
        };
        label.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        label.setTextDirection(TEXT_DIRECTION_LTR);
        label.setTypeface(null, Typeface.BOLD);
        label.setTextColor(Color.WHITE);
        label.setSingleLine(true);
        label.setPadding(dp(2), 0, dp(3), 0);
        label.setContentDescription("编辑拼音");
        label.setOnClickListener(v -> {
            if (cursor < 0) moveTo(length());
            showKeys.run();
        });
        label.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                int offset = label.getOffsetForPosition(event.getX(), event.getY()) - fixedChars;
                moveTo(offset - (separator >= 0 && offset > separator ? 1 : 0));
                v.performClick();
            }
            return true;
        });
        scroll.addView(label, new HorizontalScrollView.LayoutParams(-2, -1));
        addView(scroll, new LayoutParams(-2, -1, 1));
        left = button("‹", "拼音光标左移", v -> moveTo(cursor - 1));
        right = button("›", "拼音光标右移", v -> moveTo(cursor + 1));
        left.setTextSize(26);
        right.setTextSize(26);
        end = button("×", "清空拼音", v -> {
            if (cursor >= 0) collapse();
            else clear.run();
        });
        updateSize();
        setVisibility(GONE);
    }

    private int dp(int value) { return UiSupport.dp(getContext(), value); }

    private Button button(String text, String description, OnClickListener action) {
        Button key = UiSupport.makeButton(getContext(), text, description, action);
        key.setTextColor(Color.WHITE);
        key.setPadding(0, 0, 0, 0);
        key.setBackground(UiSupport.roundedRipple(getContext(), Color.TRANSPARENT, Color.TRANSPARENT, 0, dp(6)));
        addView(key, new LayoutParams(dp(40), -1));
        return key;
    }

    private void updateSize() {
        boolean expanded = cursor >= 0;
        left.setVisibility(expanded ? VISIBLE : GONE);
        right.setVisibility(expanded ? VISIBLE : GONE);
        end.setText(expanded ? "−" : "×");
        end.setContentDescription(expanded ? "收起拼音编辑" : "清空拼音");
        end.setTextSize(expanded ? 21 : 14);
        end.setLayoutParams(new LayoutParams(dp(expanded ? 36 : 24), -1));
        label.setTextSize(expanded ? 24 : 13);
        LayoutParams size = new LayoutParams(expanded ? -1 : -2, dp(expanded ? EXPANDED_HEIGHT - 2 : 24));
        size.setMargins(dp(8), 0, dp(8), dp(2));
        setLayoutParams(size);
    }

    void collapse() {
        if (cursor < 0) return;
        cursor = -1;
        updateSize();
        scroll.scrollTo(0, 0);
        label.invalidate();
    }

    void display(String fixed, String spelling) {
        fixedChars = fixed.length();
        separator = spelling.indexOf('\'');
        label.setText(fixed + spelling);
        if (fixed.isEmpty() && spelling.isEmpty()) collapse();
        else if (cursor >= 0) moveTo(cursor);
    }

    private int length() {
        return label.length() - fixedChars - (separator >= 0 ? 1 : 0);
    }

    private float caretX() {
        int offset = fixedChars + cursor + (separator >= 0 && cursor > separator ? 1 : 0);
        return label.getCompoundPaddingLeft() + label.getLayout().getPrimaryHorizontal(offset);
    }

    private void moveTo(int position) {
        boolean opening = cursor < 0;
        cursor = Math.max(0, Math.min(length(), position));
        if (opening) updateSize();
        label.invalidate();
        if (!isLayoutRequested() && !label.isLayoutRequested()) revealCaret();
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (cursor >= 0) revealCaret();
        else scroll.scrollTo(label.getWidth(), 0);
    }

    private void revealCaret() {
        int x = Math.round(caretX());
        int start = scroll.getScrollX();
        if (x < start + dp(3)) scroll.scrollTo(x - dp(3), 0);
        else if (x > start + scroll.getWidth() - dp(3)) scroll.scrollTo(x - scroll.getWidth() + dp(3), 0);
    }
}
