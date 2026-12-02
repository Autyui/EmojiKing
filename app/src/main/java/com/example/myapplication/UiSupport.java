package com.example.myapplication;

import android.animation.ObjectAnimator;
import android.animation.StateListAnimator;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.gson.JsonParseException;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

import javax.net.ssl.SSLException;

/** 共享界面样式、控件构建与边界日志分类辅助工具。 */
public final class UiSupport {
    public static final String TAG_CATALOG = "Catalog";
    public static final String TAG_IME = "IME";
    public static final String TAG_SHARE = "Share";
    public static final String TAG_CLOUD = "Cloud";

    private UiSupport() {
    }

    public static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    public static boolean isNightMode(Context context) {
        int mask = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return mask == Configuration.UI_MODE_NIGHT_YES;
    }

    public static boolean isLandscape(Context context) {
        return context.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
    }

    public static int surfaceColor(Context context) {
        return isNightMode(context) ? 0xff0f1117 : 0xfff1f5f9;
    }

    public static int imeSurfaceColor(Context context) {
        return isNightMode(context) ? 0xff14161b : 0xffe9edf4;
    }

    public static int toolbarColor(Context context) {
        return isNightMode(context) ? 0xff191c24 : 0xffffffff;
    }

    public static int railColor(Context context) {
        return isNightMode(context) ? 0xff1c202a : 0xffe8eef6;
    }

    public static int cardColor(Context context) {
        return isNightMode(context) ? 0xff1c1f28 : 0xffffffff;
    }

    public static int subtleFillColor(Context context) {
        return isNightMode(context) ? 0xff262b36 : 0xffe2e8f0;
    }

    public static int dividerColor(Context context) {
        return isNightMode(context) ? 0xff2b303c : 0xffe2e8f0;
    }

    public static int selectedColor(Context context) {
        return isNightMode(context) ? 0xff1e3a5f : 0xffdbeafe;
    }

    public static int selectedBorderColor(Context context) {
        return isNightMode(context) ? 0xff60a5fa : 0xff3b82f6;
    }

    public static int selectedTextColor(Context context) {
        return isNightMode(context) ? 0xffffffff : 0xff1d4ed8;
    }

    public static int accentColor(Context context) {
        return isNightMode(context) ? 0xff3b82f6 : 0xff2563eb;
    }

    public static int accentEndColor(Context context) {
        return isNightMode(context) ? 0xff2563eb : 0xff1d4ed8;
    }

    public static int dangerSurfaceColor(Context context) {
        return isNightMode(context) ? 0xff451a1a : 0xfffee2e2;
    }

    public static int dangerTextColor(Context context) {
        return isNightMode(context) ? 0xfffca5a5 : 0xffb91c1c;
    }

    public static int primaryTextColor(Context context) {
        return isNightMode(context) ? 0xfff1f5f9 : 0xff0f172a;
    }

    public static int secondaryTextColor(Context context) {
        return isNightMode(context) ? 0xff94a3b8 : 0xff526275;
    }

    public static GradientDrawable roundedRect(
            int fillColor,
            int borderColor,
            int borderWidthPx,
            int radiusPx) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fillColor);
        drawable.setCornerRadius(radiusPx);
        if (borderWidthPx > 0 && borderColor != Color.TRANSPARENT) {
            drawable.setStroke(borderWidthPx, borderColor);
        }
        return drawable;
    }

    public static GradientDrawable gradientRect(int startColor, int endColor, int radiusPx) {
        GradientDrawable drawable = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{startColor, endColor});
        drawable.setCornerRadius(radiusPx);
        return drawable;
    }

    public static RippleDrawable roundedRipple(
            Context context,
            int fillColor,
            int borderColor,
            int borderWidthPx,
            int radiusPx) {
        GradientDrawable content = roundedRect(fillColor, borderColor, borderWidthPx, radiusPx);
        GradientDrawable mask = roundedRect(Color.WHITE, Color.TRANSPARENT, 0, radiusPx);
        int rippleColor = isNightMode(context) ? 0x33ffffff : 0x1f000000;
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    public static RippleDrawable gradientRipple(
            Context context,
            int startColor,
            int endColor,
            int radiusPx) {
        GradientDrawable content = gradientRect(startColor, endColor, radiusPx);
        GradientDrawable mask = roundedRect(Color.WHITE, Color.TRANSPARENT, 0, radiusPx);
        return new RippleDrawable(ColorStateList.valueOf(0x33ffffff), content, mask);
    }

    public static Drawable keyDrawable(
            Context context,
            int fillColor,
            int shadowColor,
            int borderColor,
            int radiusPx,
            int insetHorizontalPx,
            int insetVerticalPx) {
        Drawable base;
        if (shadowColor != Color.TRANSPARENT) {
            GradientDrawable lip = roundedRect(shadowColor, Color.TRANSPARENT, 0, radiusPx);
            GradientDrawable face = roundedRect(fillColor, borderColor,
                    borderColor == Color.TRANSPARENT ? 0 : 1, radiusPx);
            LayerDrawable layers = new LayerDrawable(new Drawable[]{lip, face});
            layers.setLayerInset(1, 0, 0, 0, Math.max(2, dp(context, 1)));
            base = layers;
        } else {
            base = roundedRect(fillColor, borderColor,
                    borderColor == Color.TRANSPARENT ? 0 : 1, radiusPx);
        }
        GradientDrawable mask = roundedRect(Color.WHITE, Color.TRANSPARENT, 0, radiusPx);
        int rippleColor = isNightMode(context) ? 0x33ffffff : 0x22000000;
        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(rippleColor), base, mask);
        return new InsetDrawable(ripple, insetHorizontalPx, insetVerticalPx,
                insetHorizontalPx, insetVerticalPx);
    }

    public static Button makeButton(
            Context context,
            String text,
            String description,
            View.OnClickListener listener) {
        Button button = new Button(context);
        button.setText(text);
        button.setContentDescription(description);
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinHeight(0);
        button.setMinimumWidth(0);
        button.setMinimumHeight(0);
        button.setStateListAnimator(null);
        button.setPadding(dp(context, 8), 0, dp(context, 8), 0);
        button.setOnClickListener(listener);
        return button;
    }

    public static TextView makeLabel(
            Context context,
            String text,
            int sizeSp,
            int color,
            int gravity) {
        TextView label = new TextView(context);
        label.setText(text);
        label.setTextSize(sizeSp);
        label.setTextColor(color);
        label.setGravity(gravity);
        return label;
    }

    public static View makeDivider(Context context) {
        View divider = new View(context);
        divider.setBackgroundColor(dividerColor(context));
        return divider;
    }

    public static View buildTopBar(Activity activity, String title, Runnable onBack) {
        return buildTopBar(activity, title, "返回", onBack, null);
    }

    static View buildTopBar(Activity activity, String title, String backDescription,
            Runnable onBack, View endAction) {
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(toolbarColor(activity));
        FrameLayout bar = new FrameLayout(activity);
        header.addView(bar, new LinearLayout.LayoutParams(-1, dp(activity, 52)));
        TextView heading = makeLabel(activity, title, 17, primaryTextColor(activity), Gravity.CENTER);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setSingleLine();
        heading.setEllipsize(TextUtils.TruncateAt.END);
        int side = dp(activity, 74);
        heading.setPadding(side, 0, side, 0);
        bar.addView(heading, new FrameLayout.LayoutParams(-1, -1));
        Button back = makeButton(activity, "← 返回", backDescription, v -> onBack.run());
        styleSecondaryButton(activity, back);
        back.setTextSize(13);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-2, dp(activity, 34),
                Gravity.START | Gravity.CENTER_VERTICAL);
        params.setMarginStart(dp(activity, 10));
        bar.addView(back, params);
        if (endAction != null) {
            FrameLayout.LayoutParams end = new FrameLayout.LayoutParams(-2, dp(activity, 34),
                    Gravity.END | Gravity.CENTER_VERTICAL);
            end.setMarginEnd(dp(activity, 10));
            bar.addView(endAction, end);
        }
        header.addView(makeDivider(activity), new LinearLayout.LayoutParams(-1, dp(activity, 1)));
        return header;
    }

    private static void styleButton(Button button, Drawable background, int color, int typeface) {
        button.setBackgroundTintList(null);
        button.setBackground(background);
        button.setTextColor(color);
        button.setTypeface(null, typeface);
        StateListAnimator states = new StateListAnimator();
        states.addState(new int[]{-android.R.attr.state_enabled},
                ObjectAnimator.ofFloat(button, View.ALPHA, 0.45f).setDuration(0));
        states.addState(new int[0], ObjectAnimator.ofFloat(button, View.ALPHA, 1f).setDuration(0));
        button.setStateListAnimator(states);
    }

    public static void stylePrimaryButton(Context context, Button button) {
        int start = isNightMode(context) ? 0xff326ed4 : accentColor(context);
        styleButton(button, gradientRipple(context, start, accentEndColor(context),
                dp(context, 18)), Color.WHITE, Typeface.BOLD);
    }

    public static void styleSecondaryButton(Context context, Button button) {
        styleButton(button, roundedRipple(context, subtleFillColor(context), dividerColor(context),
                dp(context, 1), dp(context, 18)), primaryTextColor(context), Typeface.NORMAL);
    }

    public static void styleDangerButton(Context context, Button button) {
        styleButton(button, roundedRipple(context, dangerSurfaceColor(context), Color.TRANSPARENT,
                0, dp(context, 18)), dangerTextColor(context), Typeface.BOLD);
    }

    public static void styleCard(Context context, View card) {
        card.setBackground(roundedRect(cardColor(context), dividerColor(context),
                dp(context, 1), dp(context, 14)));
        int pad = dp(context, 14);
        card.setPadding(pad, pad, pad, pad);
    }

    public static void styleInputField(Context context, EditText field) {
        field.setBackgroundTintList(null);
        field.setBackground(roundedRect(subtleFillColor(context), dividerColor(context),
                dp(context, 1), dp(context, 12)));
        int pad = dp(context, 12);
        field.setPadding(pad, pad, pad, pad);
        field.setTextColor(primaryTextColor(context));
        field.setHintTextColor(secondaryTextColor(context));
    }

    public static void stylePillTab(
            Context context,
            Button button,
            boolean selected,
            int unselectedFillColor) {
        int fill = selected ? selectedColor(context) : unselectedFillColor;
        int border = selected ? selectedBorderColor(context) : dividerColor(context);
        int borderWidth = Math.max(1, dp(context, 1));
        button.setBackground(roundedRipple(
                context, fill, border, borderWidth, dp(context, 18)));
        button.setTextColor(selected ? selectedTextColor(context) : primaryTextColor(context));
        button.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
    }

    public static void setChildrenEnabled(ViewGroup container, boolean enabled) {
        for (int index = 0; index < container.getChildCount(); index++) {
            container.getChildAt(index).setEnabled(enabled);
        }
    }

    public static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams wrapMatch() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    public static void toast(Context context, String message) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show();
    }

    public static String readableMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.trim().isEmpty() ? "未知错误" : message.trim();
    }

    public static String classifyFailure(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SecurityException) {
                return "授权不足";
            }
            if (cause instanceof FileNotFoundException) {
                return "资源缺失";
            }
            if (cause instanceof UnknownHostException
                    || cause instanceof SocketTimeoutException
                    || cause instanceof ConnectException
                    || cause instanceof SSLException) {
                return "网络失败";
            }
            if (cause instanceof JsonParseException || cause instanceof org.json.JSONException
                    || cause instanceof ProtocolException || cause instanceof java.nio.charset.CharacterCodingException) {
                return "协议不符";
            }
            if (cause instanceof ActivityNotFoundException) {
                return "目标应用不可用";
            }
            if (cause instanceof IllegalArgumentException) {
                return "输入无效";
            }
            if (cause instanceof IllegalStateException) {
                return "业务限制";
            }
        }
        return error instanceof IOException || error instanceof android.database.sqlite.SQLiteException
                ? "读写失败" : "业务限制";
    }

    public static void logFailure(
            int priority,
            String tag,
            String operation,
            Throwable error,
            String safeContext) {
        StringBuilder summary = new StringBuilder(operation)
                .append(" reason=").append(classifyFailure(error));
        if (!TextUtils.isEmpty(safeContext)) {
            summary.append(' ').append(safeContext);
        }
        if (error != null) {
            summary.append(" types=").append(error.getClass().getSimpleName());
            for (Throwable cause = error.getCause(); cause != null; cause = cause.getCause()) {
                summary.append('/').append(cause.getClass().getSimpleName());
            }
        }
        Log.println(priority, tag, summary.toString());
    }
}
