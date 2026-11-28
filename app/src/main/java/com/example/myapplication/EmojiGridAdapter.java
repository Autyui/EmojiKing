package com.example.myapplication;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.util.LruCache;

import com.example.myapplication.catalog.EmojiCatalog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 表情网格适配器，把表情条目渲染成圆角卡片并管理缩略图异步解码与缓存。 */
public final class EmojiGridAdapter extends BaseAdapter {
    private final Context context;
    private final int cellHeight;
    private final int targetPixels;
    private final LruCache<String, Bitmap> thumbnails;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService decodeExecutor = Executors.newFixedThreadPool(2);
    private final Set<String> pendingKeys = new HashSet<>();
    private final Set<String> brokenKeys = new HashSet<>();
    private List<EmojiCatalog.Item> items = new ArrayList<>();
    private boolean selectionMode;
    private Set<String> selectedIds = Collections.emptySet();
    private boolean refreshScheduled;
    private boolean released;

    public EmojiGridAdapter(Context context, int cellHeightDp, int targetSizeDp) {
        this.context = context;
        this.cellHeight = UiSupport.dp(context, cellHeightDp);
        this.targetPixels = UiSupport.dp(context, targetSizeDp);
        int cacheKilobytes = (int) Math.min(
                Integer.MAX_VALUE,
                Runtime.getRuntime().maxMemory() / 1024L / 16L);
        this.thumbnails = new LruCache<String, Bitmap>(cacheKilobytes) {
            @Override
            protected int sizeOf(String key, Bitmap bitmap) {
                return Math.max(1, bitmap.getByteCount() / 1024);
            }
        };
    }

    public void setItems(List<EmojiCatalog.Item> items) {
        this.items = new ArrayList<>(items);
        notifyDataSetChanged();
    }

    public void release() {
        released = true;
        decodeExecutor.shutdownNow();
        mainHandler.removeCallbacksAndMessages(null);
        pendingKeys.clear();
    }

    public void setSelectionMode(boolean enabled, Set<String> selectedIds) {
        selectionMode = enabled;
        this.selectedIds = enabled
                ? new HashSet<>(selectedIds)
                : Collections.emptySet();
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public EmojiCatalog.Item getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).getId().hashCode();
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        FrameLayout cell = convertView instanceof FrameLayout
                ? (FrameLayout) convertView
                : createCell();
        ImageView image = (ImageView) cell.getChildAt(0);
        CheckBox checkBox = (CheckBox) cell.getChildAt(1);
        TextView noteBadge = (TextView) cell.getChildAt(2);
        EmojiCatalog.Item item = getItem(position);
        cell.setTag(item.getId());
        image.setContentDescription(item.getName());
        image.setImageDrawable(null);
        String cacheKey = item.getId() + ":" + item.getRelativePath() + ":" + targetPixels;
        Bitmap bitmap = thumbnails.get(cacheKey);
        if (bitmap != null) {
            image.setImageBitmap(bitmap);
        } else if (brokenKeys.contains(cacheKey)) {
            image.setImageResource(android.R.drawable.ic_menu_report_image);
            image.setContentDescription(item.getName() + "，图片不可用");
        } else {
            image.setImageResource(android.R.drawable.ic_menu_gallery);
            scheduleThumbnail(item, cacheKey);
        }

        boolean selected = selectionMode && selectedIds.contains(item.getId());
        checkBox.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
        checkBox.setChecked(selected);
        checkBox.setContentDescription(item.getName() + (selected ? "，已勾选" : "，未勾选"));

        boolean hasNote = !selectionMode && !item.getNote().isEmpty();
        noteBadge.setVisibility(hasNote ? View.VISIBLE : View.GONE);
        if (hasNote) {
            noteBadge.setText(item.getNote());
        }

        int radius = UiSupport.dp(context, 14);
        int borderWidth = Math.max(1, UiSupport.dp(context, selected ? 2 : 1));
        int fill = selected ? UiSupport.selectedColor(context) : UiSupport.cardColor(context);
        int border = selected ? UiSupport.selectedBorderColor(context) : UiSupport.dividerColor(context);
        cell.setBackground(UiSupport.roundedRect(fill, border, borderWidth, radius));
        cell.setElevation(UiSupport.dp(context, selected ? 4 : 1));
        cell.setContentDescription(item.getName() + (selectionMode ? "，点击切换勾选" : ""));
        return cell;
    }

    private void scheduleThumbnail(EmojiCatalog.Item item, String cacheKey) {
        if (released || !pendingKeys.add(cacheKey)) {
            return;
        }
        decodeExecutor.execute(() -> {
            Bitmap bitmap = null;
            try {
                bitmap = decodeThumbnail(
                        EmojiFileStore.getManagedFile(context, item).getAbsolutePath(),
                        targetPixels);
            } catch (Exception error) {
                UiSupport.logFailure(Log.WARN, UiSupport.TAG_CATALOG,
                        "decodeThumbnail", error, "itemId=" + item.getId());
            }
            Bitmap result = bitmap;
            mainHandler.post(() -> completeThumbnail(cacheKey, result));
        });
    }

    private void completeThumbnail(String cacheKey, Bitmap bitmap) {
        pendingKeys.remove(cacheKey);
        if (released) {
            if (bitmap != null) {
                bitmap.recycle();
            }
            return;
        }
        if (bitmap == null) {
            brokenKeys.add(cacheKey);
        } else {
            thumbnails.put(cacheKey, bitmap);
        }
        if (!refreshScheduled) {
            refreshScheduled = true;
            mainHandler.postDelayed(() -> {
                refreshScheduled = false;
                if (!released) {
                    notifyDataSetChanged();
                }
            }, 16L);
        }
    }

    private FrameLayout createCell() {
        FrameLayout cell = new FrameLayout(context);
        cell.setLayoutParams(new AbsListView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                cellHeight));

        ImageView image = new ImageView(context);
        image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = UiSupport.dp(context, 8);
        image.setPadding(pad, pad, pad, pad);
        image.setBackgroundColor(Color.TRANSPARENT);
        cell.addView(image, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        CheckBox checkBox = new CheckBox(context);
        checkBox.setClickable(false);
        checkBox.setFocusable(false);
        checkBox.setVisibility(View.GONE);
        int boxSize = UiSupport.dp(context, 32);
        cell.addView(checkBox, new FrameLayout.LayoutParams(
                boxSize, boxSize, Gravity.TOP | Gravity.END));

        TextView noteBadge = new TextView(context);
        noteBadge.setTextSize(10);
        noteBadge.setSingleLine(true);
        noteBadge.setEllipsize(android.text.TextUtils.TruncateAt.END);
        noteBadge.setTypeface(null, Typeface.BOLD);
        noteBadge.setTextColor(UiSupport.selectedTextColor(context));
        int hPad = UiSupport.dp(context, 6);
        int vPad = UiSupport.dp(context, 2);
        noteBadge.setPadding(hPad, vPad, hPad, vPad);
        noteBadge.setBackground(UiSupport.roundedRect(
                UiSupport.isNightMode(context) ? 0xd91e3a5f : 0xe6dbeafe,
                Color.TRANSPARENT, 0, UiSupport.dp(context, 8)));
        noteBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        int margin = UiSupport.dp(context, 5);
        badgeParams.setMargins(margin, 0, margin, margin);
        cell.addView(noteBadge, badgeParams);
        return cell;
    }

    private static Bitmap decodeThumbnail(String path, int targetPixels) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= targetPixels
                && bounds.outHeight / (sample * 2) >= targetPixels) {
            sample *= 2;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        return BitmapFactory.decodeFile(path, options);
    }
}
