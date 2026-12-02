package com.example.myapplication;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.DragEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ScrollView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.bottomsheet.BottomSheetDialog;

import com.example.myapplication.catalog.EmojiCatalog;
import com.example.myapplication.catalog.LocalEmojiCatalogRepository;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 图库管理主界面：全宽卡片网格、顶部分类胶囊栏与快捷操作底座。 */
public class MainActivity extends AppCompatActivity {
    private static final int REQUEST_PICK_IMAGES = 1001;
    private static final int REQUEST_PICK_DIRECTORY = 1002;
    private static final int REQUEST_PICK_KEYBOARD_BACKGROUND = 1004;

    private final ExecutorService importExecutor = Executors.newSingleThreadExecutor();
    private final List<Button> busyControls = new ArrayList<>();
    private final Set<String> selectedItemIds = new LinkedHashSet<>();

    private LinearLayout galleryStrip;
    private LinearLayout packStrip;
    private GridView emojiGrid;
    private EmojiGridAdapter gridAdapter;
    private LinearLayout batchDeleteBar;
    private LinearLayout bottomDock;
    private TextView batchDeleteCount;
    private Button batchDeleteButton;
    private Button batchToggleButton;
    private TextView emptyState;
    private TextView status;
    private TextView headerSummary;
    private EmojiCatalog catalog;
    private String selectedGalleryId;
    private String selectedPackId;
    private String lastTapKey;
    private long lastTapAt;
    private boolean batchDeleteMode;
    private String batchDeletePackId;
    private boolean importBusy;
    private String pendingImportPackId;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            pendingImportPackId = savedInstanceState.getString("pendingImportPackId");
        }
        setContentView(buildMainLayout());
        reloadCatalog(null, null);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("pendingImportPackId", pendingImportPackId);
    }

    private View buildMainLayout() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(UiSupport.surfaceColor(this));

        // 顶部现代应用栏：图标、标题摘要及云端/批量/设置入口。
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(UiSupport.toolbarColor(this));
        topBar.setPadding(dp(14), dp(8), dp(12), dp(8));

        ImageView appIcon = new ImageView(this);
        appIcon.setImageResource(R.mipmap.emoji_king_icon);
        appIcon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(34), dp(34));
        iconParams.rightMargin = dp(10);
        topBar.addView(appIcon, iconParams);

        LinearLayout titleGroup = new LinearLayout(this);
        titleGroup.setOrientation(LinearLayout.VERTICAL);
        TextView appTitle = UiSupport.makeLabel(
                this, getString(R.string.app_name), 18,
                UiSupport.primaryTextColor(this), Gravity.START | Gravity.CENTER_VERTICAL);
        appTitle.setTypeface(null, Typeface.BOLD);
        titleGroup.addView(appTitle, UiSupport.matchWrap());

        headerSummary = UiSupport.makeLabel(
                this, "本地图库", 11,
                UiSupport.secondaryTextColor(this), Gravity.START | Gravity.CENTER_VERTICAL);
        headerSummary.setSingleLine(true);
        headerSummary.setEllipsize(TextUtils.TruncateAt.END);
        titleGroup.addView(headerSummary, UiSupport.matchWrap());
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.rightMargin = dp(8);
        topBar.addView(titleGroup, titleParams);

        batchToggleButton = headerChip("批量", "批量管理当前表情包", view -> toggleBatchDeleteAction());
        Button cloudButton = headerChip("云端", "打开云端图片管理",
                view -> startActivity(new Intent(this, CloudActivity.class)));
        Button settingsButton = headerChip("设置", "图库与输入法设置", view -> showSettings());
        busyControls.add(batchToggleButton);
        busyControls.add(cloudButton);
        busyControls.add(settingsButton);

        LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
        chipParams.leftMargin = dp(6);
        topBar.addView(batchToggleButton, new LinearLayout.LayoutParams(chipParams));
        topBar.addView(cloudButton, new LinearLayout.LayoutParams(chipParams));
        topBar.addView(settingsButton, new LinearLayout.LayoutParams(chipParams));
        page.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        // 图库与分类标签支持拖动排序和双击管理。
        HorizontalScrollView galleryScroll = new HorizontalScrollView(this);
        galleryScroll.setHorizontalScrollBarEnabled(false);
        galleryScroll.setBackgroundColor(UiSupport.toolbarColor(this));
        galleryStrip = new LinearLayout(this);
        galleryStrip.setOrientation(LinearLayout.HORIZONTAL);
        galleryStrip.setGravity(Gravity.CENTER_VERTICAL);
        galleryStrip.setPadding(dp(12), dp(2), dp(12), dp(6));
        galleryScroll.addView(galleryStrip, UiSupport.wrapMatch());
        enableSorting(galleryScroll, galleryStrip, EmojiCatalog.Level.GALLERY);
        page.addView(galleryScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));

        HorizontalScrollView packScroll = new HorizontalScrollView(this);
        packScroll.setHorizontalScrollBarEnabled(false);
        packScroll.setBackgroundColor(UiSupport.toolbarColor(this));
        packStrip = new LinearLayout(this);
        packStrip.setOrientation(LinearLayout.HORIZONTAL);
        packStrip.setGravity(Gravity.CENTER_VERTICAL);
        packStrip.setPadding(dp(12), dp(2), dp(12), dp(8));
        packScroll.addView(packStrip, UiSupport.wrapMatch());
        enableSorting(packScroll, packStrip, EmojiCatalog.Level.PACK);
        page.addView(packScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));

        page.addView(UiSupport.makeDivider(this), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        // 主体全宽卡片网格。
        FrameLayout gridFrame = new FrameLayout(this);
        emojiGrid = new GridView(this);
        emojiGrid.setNumColumns(UiSupport.isLandscape(this) ? 6 : 4);
        emojiGrid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        emojiGrid.setHorizontalSpacing(dp(10));
        emojiGrid.setVerticalSpacing(dp(10));
        emojiGrid.setPadding(dp(12), dp(12), dp(12), dp(12));
        emojiGrid.setClipToPadding(false);
        gridAdapter = new EmojiGridAdapter(this, 96, 76);
        emojiGrid.setAdapter(gridAdapter);
        enableSorting(emojiGrid, emojiGrid, EmojiCatalog.Level.ITEM);
        emojiGrid.setOnItemLongClickListener((parent, view, position, id) ->
                startSorting(view, EmojiCatalog.Level.ITEM, gridAdapter.getItem(position).getId()));
        emojiGrid.setOnItemClickListener((parent, view, position, id) -> {
            EmojiCatalog.Item item = gridAdapter.getItem(position);
            if (batchDeleteMode) {
                toggleBatchDeleteItem(item);
            } else {
                showItemPreviewDialog(item);
            }
        });
        gridFrame.addView(emojiGrid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyState = UiSupport.makeLabel(
                this, "", 14, UiSupport.secondaryTextColor(this), Gravity.CENTER);
        emptyState.setPadding(dp(24), dp(24), dp(24), dp(24));
        gridFrame.addView(emptyState, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        emojiGrid.setEmptyView(emptyState);
        page.addView(gridFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 批量删除模式上下文操作栏。
        batchDeleteBar = new LinearLayout(this);
        batchDeleteBar.setGravity(Gravity.CENTER_VERTICAL);
        batchDeleteBar.setBackgroundColor(UiSupport.selectedColor(this));
        batchDeleteBar.setPadding(dp(14), dp(8), dp(12), dp(8));
        batchDeleteCount = UiSupport.makeLabel(
                this, "已选择 0 项", 13, UiSupport.selectedTextColor(this),
                Gravity.START | Gravity.CENTER_VERTICAL);
        batchDeleteCount.setTypeface(null, Typeface.BOLD);
        batchDeleteBar.addView(batchDeleteCount, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        Button selectAllBtn = headerChip("全选", "全选当前表情包", view -> selectAllBatchItems());
        Button cancelBatchDelete = headerChip("取消", "退出批量删除模式", view -> exitBatchDeleteMode());
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        actionParams.rightMargin = dp(6);
        batchDeleteBar.addView(selectAllBtn, new LinearLayout.LayoutParams(actionParams));
        batchDeleteBar.addView(cancelBatchDelete, new LinearLayout.LayoutParams(actionParams));

        batchDeleteButton = UiSupport.makeButton(
                this, "删除", "删除已勾选表情包", view -> confirmBatchDeleteItems());
        batchDeleteButton.setTextSize(13);
        batchDeleteButton.setTypeface(null, Typeface.BOLD);
        batchDeleteButton.setTextColor(UiSupport.dangerTextColor(this));
        batchDeleteButton.setPadding(dp(14), 0, dp(14), 0);
        batchDeleteButton.setBackground(UiSupport.roundedRipple(
                this, UiSupport.dangerSurfaceColor(this), Color.TRANSPARENT, 0, dp(18)));
        batchDeleteBar.addView(batchDeleteButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        busyControls.add(selectAllBtn);
        busyControls.add(cancelBatchDelete);
        busyControls.add(batchDeleteButton);
        batchDeleteBar.setVisibility(View.GONE);
        page.addView(batchDeleteBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58)));

        // 常规模式底部操作底座。
        bottomDock = new LinearLayout(this);
        bottomDock.setOrientation(LinearLayout.HORIZONTAL);
        bottomDock.setGravity(Gravity.CENTER_VERTICAL);
        bottomDock.setBackgroundColor(UiSupport.toolbarColor(this));
        bottomDock.setElevation(dp(4));
        bottomDock.setPadding(dp(14), dp(8), dp(14), dp(10));

        status = UiSupport.makeLabel(
                this, "", 12, UiSupport.secondaryTextColor(this),
                Gravity.START | Gravity.CENTER_VERTICAL);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        statusParams.rightMargin = dp(10);
        bottomDock.addView(status, statusParams);

        Button addImages = UiSupport.makeButton(
                this, "+ 导入图片", "向当前表情包添加图片", view -> showImageSources(false));
        addImages.setTextSize(14);
        addImages.setTypeface(null, Typeface.BOLD);
        addImages.setTextColor(Color.WHITE);
        addImages.setPadding(dp(18), 0, dp(18), 0);
        addImages.setElevation(dp(3));
        addImages.setBackground(UiSupport.gradientRipple(
                this, UiSupport.accentColor(this), UiSupport.accentEndColor(this), dp(21)));
        busyControls.add(addImages);
        bottomDock.addView(addImages, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)));
        page.addView(bottomDock, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(60)));

        return page;
    }

    private Button headerChip(String text, String description, View.OnClickListener listener) {
        Button button = UiSupport.makeButton(this, text, description, listener);
        button.setTextSize(12);
        button.setSingleLine(true);
        button.setPadding(dp(11), 0, dp(11), 0);
        button.setTextColor(UiSupport.primaryTextColor(this));
        button.setBackground(UiSupport.roundedRipple(
                this, UiSupport.subtleFillColor(this), Color.TRANSPARENT, 0, dp(16)));
        return button;
    }

    @Override
    protected void onDestroy() {
        importExecutor.shutdownNow();
        if (gridAdapter != null) {
            gridAdapter.release();
        }
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (status != null && !importBusy) {
            reloadCatalog(selectedGalleryId, selectedPackId);
        }
    }

    private void reloadCatalog(String preferredGalleryId, String preferredPackId) {
        clearBatchDeleteState();
        lastTapKey = null;
        lastTapAt = 0L;
        try {
            catalog = EmojiFileStore.getCatalog(this);
            EmojiSelectionStore.Selection saved = EmojiSelectionStore.resolve(this, catalog);
            String galleryId = findGallery(preferredGalleryId) != null
                    ? preferredGalleryId
                    : saved.getGallery() == null ? null : saved.getGallery().getId();
            selectGallery(galleryId, preferredPackId == null
                    ? (saved.getPack() == null ? null : saved.getPack().getId())
                    : preferredPackId);
        } catch (Exception exception) {
            UiSupport.logFailure(Log.ERROR, UiSupport.TAG_CATALOG, "reloadCatalog", exception, null);
            catalog = null;
            selectedGalleryId = null;
            selectedPackId = null;
            galleryStrip.removeAllViews();
            packStrip.removeAllViews();
            gridAdapter.setItems(Collections.emptyList());
            emptyState.setText("表情库读取失败");
            headerSummary.setText("读取失败");
            status.setText(getString(R.string.catalog_load_failure, UiSupport.readableMessage(exception)));
        }
    }

    private void selectGallery(String galleryId, String preferredPackId) {
        if (catalog == null || catalog.getGalleries().isEmpty()) {
            return;
        }
        EmojiCatalog.Gallery gallery = findGallery(galleryId);
        if (gallery == null) {
            gallery = catalog.getGalleries().get(0);
        }
        selectedGalleryId = gallery.getId();
        List<EmojiCatalog.Pack> packs = catalog.getPacksForGallery(selectedGalleryId);
        EmojiCatalog.Pack pack = findPack(packs, preferredPackId);
        if (pack == null && !packs.isEmpty()) {
            pack = packs.get(0);
        }
        selectedPackId = pack == null ? null : pack.getId();
        EmojiSelectionStore.save(this, selectedGalleryId, selectedPackId);
        renderGalleries();
        renderPacks();
        renderGrid();
    }

    private void selectPack(String packId) {
        if (catalog == null || !catalog.galleryContainsPack(selectedGalleryId, packId)) {
            return;
        }
        selectedPackId = packId;
        EmojiSelectionStore.save(this, selectedGalleryId, selectedPackId);
        renderPacks();
        renderGrid();
    }

    private void renderGalleries() {
        galleryStrip.removeAllViews();
        for (EmojiCatalog.Gallery gallery : catalog.getGalleries()) {
            boolean selected = gallery.getId().equals(selectedGalleryId);
            Button button = UiSupport.makeButton(
                    this,
                    gallery.getName(),
                    "选择图库" + gallery.getName() + "，长按拖动，双击管理",
                    view -> handleGalleryTap(gallery));
            button.setTag(gallery.getId());
            button.setOnLongClickListener(view -> startSorting(view, EmojiCatalog.Level.GALLERY, gallery.getId()));
            button.setSingleLine(true);
            button.setEllipsize(TextUtils.TruncateAt.END);
            button.setTextSize(12);
            button.setMaxWidth(dp(128));
            button.setPadding(dp(12), 0, dp(12), 0);
            if (selected) {
                button.setTypeface(null, Typeface.BOLD);
                button.setTextColor(Color.WHITE);
                button.setBackground(UiSupport.gradientRipple(
                        this, UiSupport.accentColor(this), UiSupport.accentEndColor(this), dp(16)));
            } else {
                button.setTypeface(null, Typeface.NORMAL);
                button.setTextColor(UiSupport.secondaryTextColor(this));
                button.setBackground(UiSupport.roundedRipple(
                        this, UiSupport.railColor(this), Color.TRANSPARENT, 0, dp(16)));
            }
            button.setEnabled(!importBusy);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
            params.rightMargin = dp(6);
            galleryStrip.addView(button, params);
        }
        Button addGallery = headerChip("+ 图库", "新建图库", view -> showCreateGalleryDialog());
        addGallery.setEnabled(!importBusy);
        galleryStrip.addView(addGallery, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));
    }

    private void renderPacks() {
        packStrip.removeAllViews();
        List<EmojiCatalog.Pack> packs = catalog.getPacksForGallery(selectedGalleryId);
        for (EmojiCatalog.Pack pack : packs) {
            boolean selected = pack.getId().equals(selectedPackId);
            Button button = UiSupport.makeButton(
                    this,
                    pack.getName() + " · " + pack.getItems().size(),
                    "选择表情包" + pack.getName() + "，长按拖动，双击管理",
                    view -> handlePackTap(pack));
            button.setTag(pack.getId());
            button.setOnLongClickListener(view -> startSorting(view, EmojiCatalog.Level.PACK, pack.getId()));
            button.setSingleLine(true);
            button.setEllipsize(TextUtils.TruncateAt.END);
            button.setTextSize(12);
            button.setMaxWidth(dp(156));
            button.setPadding(dp(12), 0, dp(12), 0);
            UiSupport.stylePillTab(this, button, selected, UiSupport.cardColor(this));
            button.setEnabled(!importBusy);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
            params.rightMargin = dp(6);
            packStrip.addView(button, params);
        }
        if (packs.isEmpty()) {
            TextView empty = UiSupport.makeLabel(
                    this, "暂无表情包", 12, UiSupport.secondaryTextColor(this), Gravity.CENTER);
            empty.setPadding(dp(6), 0, dp(8), 0);
            packStrip.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)));
        }
        Button addPack = headerChip("+ 表情包", "添加表情包", view -> showAddPackMenu());
        addPack.setEnabled(!importBusy);
        packStrip.addView(addPack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)));
    }

    private void renderGrid() {
        EmojiCatalog.Pack pack = selectedPack();
        if (pack == null) {
            gridAdapter.setItems(Collections.emptyList());
            gridAdapter.setSelectionMode(false, Collections.emptySet());
            updateBatchDeleteBar();
            emptyState.setText("当前图库没有表情包\n点击上方“+ 表情包”添加");
            headerSummary.setText(getString(R.string.catalog_empty_status, selectedGalleryName()));
            status.setText("长按拖动排序，双击标签管理");
            return;
        }
        gridAdapter.setItems(pack.getItems());
        boolean selectionActive = batchDeleteMode && pack.getId().equals(batchDeletePackId);
        gridAdapter.setSelectionMode(selectionActive,
                selectionActive ? selectedItemIds : Collections.emptySet());
        updateBatchDeleteBar();
        emptyState.setText("当前表情包为空\n点击右下角“+ 导入图片”导入");
        String summary = getString(
                R.string.catalog_pack_status,
                selectedGalleryName(),
                pack.getName(),
                pack.getItems().size());
        headerSummary.setText(summary);
        status.setText("长按拖动排序，双击标签管理");
    }

    private static final class SortMove {
        final EmojiCatalog.Level level;
        final String parentId, itemId;

        SortMove(EmojiCatalog.Level level, String parentId, String itemId) {
            this.level = level;
            this.parentId = parentId;
            this.itemId = itemId;
        }
    }

    private boolean startSorting(View source, EmojiCatalog.Level level, String id) {
        if (batchDeleteMode || importBusy) return false;
        String parent = level == EmojiCatalog.Level.PACK ? selectedGalleryId : selectedPackId;
        SortMove move = new SortMove(level, parent, id);
        return source.startDrag(null, new View.DragShadowBuilder(source), move, 0);
    }

    private void enableSorting(View viewport, ViewGroup entries, EmojiCatalog.Level level) {
        class DropTarget implements View.OnDragListener, Runnable {
            final boolean grid = level == EmojiCatalog.Level.ITEM;
            int x, y, step;
            View hovered;

            View target() {
                int column = x + (grid ? 0 : viewport.getScrollX());
                for (int i = 0; i < entries.getChildCount(); i++) {
                    View child = entries.getChildAt(i);
                    if (child.getTag() != null && column >= child.getLeft() && column < child.getRight()
                            && (!grid || y >= child.getTop() && y < child.getBottom())) return child;
                }
                return null;
            }

            void highlight(View next) {
                if (hovered != null) hovered.setAlpha(1f);
                hovered = next;
                if (next != null) next.setAlpha(0.6f);
            }

            @Override public void run() {
                if (grid) emojiGrid.scrollListBy(step);
                else viewport.scrollBy(step, 0);
                highlight(target());
                viewport.postOnAnimation(this);
            }

            @Override public boolean onDrag(View view, DragEvent event) {
                if (!(event.getLocalState() instanceof SortMove)) return false;
                SortMove move = (SortMove) event.getLocalState();
                if (move.level != level) return false;
                switch (event.getAction()) {
                    case DragEvent.ACTION_DRAG_LOCATION:
                        x = (int) event.getX();
                        y = (int) event.getY();
                        highlight(target());
                        int pos = grid ? y : x;
                        int size = grid ? view.getHeight() : view.getWidth();
                        int speed = pos < dp(24) ? -dp(5) : pos > size - dp(24) ? dp(5) : 0;
                        if (step != speed) {
                            viewport.removeCallbacks(this);
                            step = speed;
                            if (step != 0) viewport.postOnAnimation(this);
                        }
                        break;
                    case DragEvent.ACTION_DROP:
                        x = (int) event.getX();
                        y = (int) event.getY();
                        View result = target();
                        if (result != null && !move.itemId.equals(result.getTag())) {
                            try {
                                EmojiFileStore.reorder(MainActivity.this, level, move.parentId, move.itemId, (String) result.getTag());
                                reloadCatalog(selectedGalleryId, selectedPackId);
                            } catch (Exception e) {
                                operationFailed(UiSupport.TAG_CATALOG, "reorder", "排序保存失败", e);
                            }
                        }
                        break;
                    case DragEvent.ACTION_DRAG_EXITED:
                    case DragEvent.ACTION_DRAG_ENDED:
                        step = 0;
                        viewport.removeCallbacks(this);
                        highlight(null);
                        break;
                }
                return true;
            }
        }
        viewport.setOnDragListener(new DropTarget());
    }

    private void toggleBatchDeleteAction() {
        if (batchDeleteMode) {
            exitBatchDeleteMode();
            return;
        }
        EmojiCatalog.Pack pack = selectedPack();
        if (pack == null) {
            UiSupport.toast(this, "请先选择表情包");
            return;
        }
        enterBatchDeleteMode(pack);
    }

    private void selectAllBatchItems() {
        EmojiCatalog.Pack pack = selectedPack();
        if (!batchDeleteMode || pack == null) {
            return;
        }
        if (selectedItemIds.size() == pack.getItems().size()) {
            selectedItemIds.clear();
        } else {
            for (EmojiCatalog.Item item : pack.getItems()) {
                selectedItemIds.add(item.getId());
            }
        }
        gridAdapter.setSelectionMode(true, selectedItemIds);
        updateBatchDeleteBar();
    }

    private void showAddPackMenu() {
        if (catalog == null) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("添加表情包")
                .setItems(new String[]{"新建表情包", "将已有表情包加入当前图库"},
                        (dialog, which) -> {
                            if (which == 0) {
                                showCreatePacksDialog();
                            } else {
                                showLinkExistingPacksDialog();
                            }
                        })
                .show();
    }

    private void showCreatePacksDialog() {
        EditText input = dialogInput("输入表情包名称（换行可一次建多个）", "", true);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(10), dp(20), dp(4));

        TextView helper = UiSupport.makeLabel(
                this,
                "每行输入一个名称，可直接创建单个或多个表情包",
                12,
                UiSupport.secondaryTextColor(this),
                Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams helperParams = UiSupport.matchWrap();
        helperParams.bottomMargin = dp(8);
        body.addView(helper, helperParams);
        body.addView(input, UiSupport.matchWrap());

        List<EmojiCatalog.Gallery> galleries = catalog.getGalleries();
        List<android.widget.CheckBox> galleryChecks = new ArrayList<>();
        if (galleries.size() > 1) {
            TextView targetLabel = UiSupport.makeLabel(
                    this, "添加到图库", 12, UiSupport.secondaryTextColor(this),
                    Gravity.START | Gravity.CENTER_VERTICAL);
            targetLabel.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams labelParams = UiSupport.matchWrap();
            labelParams.topMargin = dp(12);
            labelParams.bottomMargin = dp(4);
            body.addView(targetLabel, labelParams);

            for (EmojiCatalog.Gallery gallery : galleries) {
                android.widget.CheckBox check = new android.widget.CheckBox(this);
                check.setText(gallery.getName());
                check.setTextSize(13);
                check.setTextColor(UiSupport.primaryTextColor(this));
                check.setChecked(gallery.getId().equals(selectedGalleryId));
                galleryChecks.add(check);
                body.addView(check, UiSupport.matchWrap());
            }
        }

        new AlertDialog.Builder(this)
                .setTitle("新建表情包")
                .setView(body)
                .setNegativeButton("取消", null)
                .setPositiveButton("创建", (dialog, which) -> {
                    List<String> names = nonEmptyLines(input.getText().toString());
                    if (names.isEmpty()) {
                        UiSupport.toast(this, "请至少输入一个名称");
                        return;
                    }
                    List<String> targetIds = new ArrayList<>();
                    if (galleries.size() <= 1) {
                        if (selectedGalleryId != null) {
                            targetIds.add(selectedGalleryId);
                        }
                    } else {
                        for (int index = 0; index < galleryChecks.size(); index++) {
                            if (galleryChecks.get(index).isChecked()) {
                                targetIds.add(galleries.get(index).getId());
                            }
                        }
                    }
                    if (targetIds.isEmpty()) {
                        UiSupport.toast(this, "请至少选择一个图库");
                        return;
                    }
                    try {
                        List<EmojiCatalog.Pack> created = EmojiFileStore.createPacks(
                                this, targetIds, names);
                        String preferred = created.isEmpty() ? null : created.get(0).getId();
                        reloadCatalog(selectedGalleryId, preferred);
                    } catch (Exception exception) {
                        operationFailed(UiSupport.TAG_CATALOG, "createPacks", "创建失败", exception);
                    }
                })
                .show();
    }

    private void showLinkExistingPacksDialog() {
        List<EmojiCatalog.Pack> candidates = new ArrayList<>();
        for (EmojiCatalog.Pack pack : catalog.getPacks()) {
            if (!catalog.galleryContainsPack(selectedGalleryId, pack.getId())) {
                candidates.add(pack);
            }
        }
        if (candidates.isEmpty()) {
            UiSupport.toast(this, "没有可加入的其他表情包");
            return;
        }
        String[] labels = new String[candidates.size()];
        boolean[] checked = new boolean[candidates.size()];
        for (int index = 0; index < candidates.size(); index++) {
            labels[index] = candidates.get(index).getName();
        }
        new AlertDialog.Builder(this)
                .setTitle("加入已有表情包")
                .setMultiChoiceItems(labels, checked, (dialog, which, value) -> checked[which] = value)
                .setNegativeButton("取消", null)
                .setPositiveButton("加入", (dialog, which) -> {
                    List<String> ids = new ArrayList<>();
                    for (int index = 0; index < checked.length; index++) {
                        if (checked[index]) {
                            ids.add(candidates.get(index).getId());
                        }
                    }
                    if (ids.isEmpty()) {
                        UiSupport.toast(this, "请至少选择一个表情包");
                        return;
                    }
                    try {
                        EmojiFileStore.linkPacksToGallery(this, selectedGalleryId, ids);
                        reloadCatalog(selectedGalleryId, ids.get(0));
                    } catch (Exception exception) {
                        operationFailed(UiSupport.TAG_CATALOG, "linkPacks", "加入失败", exception);
                    }
                })
                .show();
    }

    private void showCreateGalleryDialog() {
        showTextDialog("新建图库", "图库名称", "", value -> {
            try {
                EmojiCatalog.Gallery gallery = EmojiFileStore.createGallery(this, value);
                reloadCatalog(gallery.getId(), null);
            } catch (Exception exception) {
                operationFailed(UiSupport.TAG_CATALOG, "createGallery", "新建失败", exception);
            }
        });
    }

    private void handleGalleryTap(EmojiCatalog.Gallery gallery) {
        if (batchDeleteMode) {
            exitBatchDeleteMode();
        }
        boolean doubleTap = isDoubleTap("g:" + gallery.getId());
        selectGallery(gallery.getId(), null);
        if (doubleTap) {
            showGalleryMenu(gallery);
        }
    }

    private void handlePackTap(EmojiCatalog.Pack pack) {
        if (batchDeleteMode) {
            exitBatchDeleteMode();
        }
        boolean doubleTap = isDoubleTap("p:" + pack.getId());
        selectPack(pack.getId());
        if (doubleTap) {
            showPackMenu(pack);
        }
    }

    private boolean isDoubleTap(String tapKey) {
        long now = SystemClock.uptimeMillis();
        boolean matched = tapKey.equals(lastTapKey)
                && now >= lastTapAt
                && now - lastTapAt <= ViewConfiguration.getDoubleTapTimeout();
        lastTapKey = matched ? null : tapKey;
        lastTapAt = matched ? 0L : now;
        return matched;
    }

    private void showGalleryMenu(EmojiCatalog.Gallery gallery) {
        new AlertDialog.Builder(this)
                .setTitle(gallery.getName())
                .setItems(new String[]{"重命名" + gallery.getName(), "删除图库"}, (dialog, which) -> {
                    if (which == 0) {
                        showTextDialog("重命名图库", "图库名称", gallery.getName(), value -> {
                            try {
                                EmojiFileStore.renameGallery(this, gallery.getId(), value);
                                reloadCatalog(gallery.getId(), selectedPackId);
                            } catch (Exception exception) {
                                operationFailed(UiSupport.TAG_CATALOG, "renameGallery", "重命名失败", exception);
                            }
                        });
                    } else {
                        confirmDeleteGallery(gallery);
                    }
                })
                .show();
    }

    private void confirmDeleteGallery(EmojiCatalog.Gallery gallery) {
        new AlertDialog.Builder(this)
                .setTitle("删除图库")
                .setMessage("只删除图库入口，不删除共享表情包；至少保留一个图库。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> {
                    try {
                        EmojiFileStore.deleteGallery(this, gallery.getId());
                        reloadCatalog(null, null);
                    } catch (Exception exception) {
                        operationFailed(UiSupport.TAG_CATALOG, "deleteGallery", "删除失败", exception);
                    }
                })
                .show();
    }

    private void showPackMenu(EmojiCatalog.Pack pack) {
        new AlertDialog.Builder(this)
                .setTitle(pack.getName())
                .setItems(new String[]{"重命名" + pack.getName(), "批量删除表情包", "删除该类"},
                        (dialog, which) -> {
                            if (which == 0) {
                                showRenamePackDialog(pack);
                            } else if (which == 1) {
                                enterBatchDeleteMode(pack);
                            } else {
                                confirmDeletePack(pack);
                            }
                        })
                .show();
    }

    private void enterBatchDeleteMode(EmojiCatalog.Pack pack) {
        if (pack.getItems().isEmpty()) {
            UiSupport.toast(this, "当前类没有可删除的表情包");
            return;
        }
        batchDeleteMode = true;
        batchDeletePackId = pack.getId();
        selectedItemIds.clear();
        renderGrid();
    }

    private void toggleBatchDeleteItem(EmojiCatalog.Item item) {
        if (!selectedItemIds.add(item.getId())) {
            selectedItemIds.remove(item.getId());
        }
        gridAdapter.setSelectionMode(true, selectedItemIds);
        updateBatchDeleteBar();
    }

    private void updateBatchDeleteBar() {
        if (batchDeleteBar == null || bottomDock == null) {
            return;
        }
        batchDeleteBar.setVisibility(batchDeleteMode ? View.VISIBLE : View.GONE);
        bottomDock.setVisibility(batchDeleteMode ? View.GONE : View.VISIBLE);
        batchDeleteCount.setText("已选择 " + selectedItemIds.size() + " 项");
        batchDeleteButton.setEnabled(!selectedItemIds.isEmpty() && !importBusy);
        if (batchToggleButton != null) {
            batchToggleButton.setText(batchDeleteMode ? "完成" : "批量");
        }
    }

    private void exitBatchDeleteMode() {
        if (!batchDeleteMode) {
            return;
        }
        clearBatchDeleteState();
        renderGrid();
    }

    private void clearBatchDeleteState() {
        batchDeleteMode = false;
        batchDeletePackId = null;
        selectedItemIds.clear();
        if (gridAdapter != null) {
            gridAdapter.setSelectionMode(false, Collections.emptySet());
        }
        updateBatchDeleteBar();
    }

    private void confirmBatchDeleteItems() {
        if (selectedItemIds.isEmpty() || batchDeletePackId == null) {
            UiSupport.toast(this, "请至少选择一个表情包");
            return;
        }
        String packId = batchDeletePackId;
        List<String> itemIds = new ArrayList<>(selectedItemIds);
        new AlertDialog.Builder(this)
                .setTitle("删除已勾选表情包")
                .setMessage("只从当前类移除勾选项，不删除手机相册中的源文件，也不影响其他类。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> {
                    try {
                        EmojiFileStore.deleteItems(this, packId, itemIds);
                        exitBatchDeleteMode();
                        reloadCatalog(selectedGalleryId, packId);
                    } catch (Exception exception) {
                        operationFailed(UiSupport.TAG_CATALOG, "deleteItems", "批量删除失败", exception);
                    }
                })
                .show();
    }

    private void showRenamePackDialog(EmojiCatalog.Pack pack) {
        showTextDialog("重命名表情包", "表情包名称", pack.getName(), value -> {
            try {
                EmojiFileStore.renamePack(this, pack.getId(), value);
                reloadCatalog(selectedGalleryId, pack.getId());
            } catch (Exception exception) {
                operationFailed(UiSupport.TAG_CATALOG, "renamePack", "重命名失败", exception);
            }
        });
    }

    private void confirmDeletePack(EmojiCatalog.Pack pack) {
        new AlertDialog.Builder(this)
                .setTitle("删除该类")
                .setMessage("只删除该类及应用托管副本，不删除手机相册源文件，也不影响其他类中的同图；此操作无法撤销。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> {
                    try {
                        EmojiFileStore.deletePack(this, pack.getId());
                        reloadCatalog(selectedGalleryId, null);
                    } catch (Exception exception) {
                        operationFailed(UiSupport.TAG_CATALOG, "deletePack", "删除类失败", exception);
                    }
                })
                .show();
    }

    private void showItemPreviewDialog(EmojiCatalog.Item item) {
        try {
            LocalEmojiCatalogRepository.StoredEmoji stored = EmojiFileStore.getStoredEmoji(
                    this, item.getId());
            Bitmap bitmap = decodeDetailBitmap(stored.getFile());
            if (bitmap == null) {
                throw new IOException("图片无法解码");
            }
            ZoomableImageView preview = new ZoomableImageView(this);
            preview.setImageBitmap(bitmap);
            preview.setContentDescription(item.getName() + "详情");

            FrameLayout previewFrame = new FrameLayout(this);
            previewFrame.setBackground(UiSupport.roundedRect(
                    0xff111827, UiSupport.dividerColor(this), Math.max(1, dp(1)), dp(12)));
            previewFrame.setPadding(dp(4), dp(4), dp(4), dp(4));
            previewFrame.addView(preview, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            LinearLayout zoomBar = new LinearLayout(this);
            zoomBar.setGravity(Gravity.CENTER);
            zoomBar.setPadding(dp(6), dp(4), dp(6), dp(4));
            Button zoomOut = headerChip("－", "缩小图片", view -> preview.zoomBy(0.8f));
            Button reset = headerChip("重置", "恢复图片适合窗口大小", view -> preview.resetZoom());
            Button zoomIn = headerChip("＋", "放大图片", view -> preview.zoomBy(1.25f));
            LinearLayout.LayoutParams zoomBtn = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
            zoomBtn.rightMargin = dp(6);
            zoomBar.addView(zoomOut, new LinearLayout.LayoutParams(zoomBtn));
            zoomBar.addView(reset, new LinearLayout.LayoutParams(zoomBtn));
            zoomBar.addView(zoomIn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));

            LinearLayout noteRow = new LinearLayout(this);
            noteRow.setOrientation(LinearLayout.HORIZONTAL);
            noteRow.setGravity(Gravity.CENTER_VERTICAL);
            noteRow.setPadding(dp(12), dp(8), dp(10), dp(8));
            noteRow.setBackground(UiSupport.roundedRect(
                    UiSupport.railColor(this), Color.TRANSPARENT, 0, dp(10)));
            TextView noteView = UiSupport.makeLabel(
                    this,
                    item.getNote().isEmpty() ? "暂无备注" : "备注：" + item.getNote(),
                    13,
                    item.getNote().isEmpty()
                            ? UiSupport.secondaryTextColor(this) : UiSupport.primaryTextColor(this),
                    Gravity.START | Gravity.CENTER_VERTICAL);
            noteRow.addView(noteView, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout panel = new LinearLayout(this);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setPadding(dp(16), dp(8), dp(16), dp(4));
            panel.addView(previewFrame, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(290)));
            LinearLayout.LayoutParams zoomParams = UiSupport.matchWrap();
            zoomParams.topMargin = dp(8);
            panel.addView(zoomBar, zoomParams);
            LinearLayout.LayoutParams noteParams = UiSupport.matchWrap();
            noteParams.topMargin = dp(6);
            panel.addView(noteRow, noteParams);

            AlertDialog dialog = new AlertDialog.Builder(this)
                    .setTitle(item.getName())
                    .setView(panel)
                    .setNeutralButton("移除", (d, which) -> confirmDeleteItem(item))
                    .setNegativeButton(item.getNote().isEmpty() ? "添加备注" : "修改备注",
                            (d, which) -> showEditNoteDialog(item))
                    .setPositiveButton("关闭", null)
                    .create();
            Button editNoteBtn = headerChip(item.getNote().isEmpty() ? "添加" : "编辑", "编辑备注",
                    view -> {
                        dialog.dismiss();
                        showEditNoteDialog(item);
                    });
            noteRow.addView(editNoteBtn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)));
            dialog.show();
        } catch (Exception exception) {
            operationFailed(UiSupport.TAG_CATALOG, "showItemPreviewDialog", "查看失败", exception);
        }
    }

    private void showEditNoteDialog(EmojiCatalog.Item item) {
        showTextDialog(item.getNote().isEmpty() ? "增加备注" : "修改备注",
                "备注可留空", item.getNote(), value -> {
                    try {
                        EmojiFileStore.updateItemNote(this, item.getId(), value);
                        reloadCatalog(selectedGalleryId, selectedPackId);
                    } catch (Exception exception) {
                        operationFailed(UiSupport.TAG_CATALOG, "updateItemNote", "保存失败", exception);
                    }
                });
    }

    private static Bitmap decodeDetailBitmap(File file) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        int sample = 1;
        int largest = Math.max(bounds.outWidth, bounds.outHeight);
        while (largest / sample > 2048) {
            sample *= 2;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeFile(file.getAbsolutePath(), options);
    }

    private void confirmDeleteItem(EmojiCatalog.Item item) {
        new AlertDialog.Builder(this)
                .setTitle("移除表情")
                .setMessage("只从当前类移除“" + item.getName() + "”，不删除手机相册源文件，也不影响其他类中的同图。")
                .setNegativeButton("取消", null)
                .setPositiveButton("移除", (dialog, which) -> {
                    try {
                        EmojiFileStore.deleteItem(this, item.getId());
                        reloadCatalog(selectedGalleryId, selectedPackId);
                    } catch (Exception exception) {
                        operationFailed(UiSupport.TAG_CATALOG, "deleteItem", "移除失败", exception);
                    }
                })
                .show();
    }

    private LinearLayout sheetContent(BottomSheetDialog sheet, String heading) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(12), dp(20), dp(20));
        panel.setBackground(UiSupport.roundedRect(UiSupport.toolbarColor(this), Color.TRANSPARENT, 0, dp(20)));
        scroll.addView(panel);
        View handle = new View(this);
        handle.setBackground(UiSupport.roundedRect(UiSupport.dividerColor(this), Color.TRANSPARENT, 0, dp(2)));
        LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(dp(36), dp(4));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.bottomMargin = dp(14);
        panel.addView(handle, handleParams);
        TextView title = UiSupport.makeLabel(this, heading, 22, UiSupport.primaryTextColor(this), Gravity.START);
        title.setTypeface(null, Typeface.BOLD);
        panel.addView(title);
        sheet.setContentView(scroll);
        ((View) scroll.getParent()).setBackgroundColor(Color.TRANSPARENT);
        sheet.getBehavior().setState(com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED);
        return panel;
    }

    private void showImageSources(boolean background) {
        EmojiCatalog.Pack pack = selectedPack();
        if (!background && pack == null) {
            UiSupport.toast(this, "请先添加并选择一个表情包");
            return;
        }
        String packId = background ? null : pack.getId();
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        LinearLayout panel = sheetContent(sheet, background ? "选择键盘背景" : "添加图片");
        TextView destination = UiSupport.makeLabel(this, background ? "选择一张图片作为键盘背景" : "添加到 · " + pack.getName(), 14,
                UiSupport.secondaryTextColor(this), Gravity.START);
        destination.setSingleLine();
        destination.setEllipsize(TextUtils.TruncateAt.END);
        destination.setPadding(0, dp(3), 0, dp(14));
        panel.addView(destination);

        addSheetRow(panel, sheet, "手机相册", background ? "按照片或相册选择" : "按照片或相册多选", android.R.drawable.ic_menu_gallery,
                true, () -> openAlbum(packId));
        addSheetSection(panel, "常用位置");
        addSheetRow(panel, sheet, "QQ 图片", "Pictures/QQ", android.R.drawable.ic_menu_gallery,
                false, () -> openDocuments(packId, "Pictures/QQ"));
        addSheetRow(panel, sheet, "相机照片", "DCIM/Camera", android.R.drawable.ic_menu_camera,
                false, () -> openDocuments(packId, "DCIM/Camera"));
        panel.addView(UiSupport.makeDivider(this), new LinearLayout.LayoutParams(-1, dp(1)));
        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(0, dp(10), 0, 0);
        for (String action : background ? new String[]{"浏览文件"} : new String[]{"浏览文件", "导入整个文件夹"}) {
            Button button = headerChip(action, action, view -> {
                sheet.dismiss();
                if (action.equals("浏览文件")) openDocuments(packId, null);
                else launchImport(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_PICK_DIRECTORY, packId);
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(46), 1);
            if (actions.getChildCount() > 0) params.leftMargin = dp(10);
            actions.addView(button, params);
        }
        panel.addView(actions);
        sheet.show();
    }

    private void addSheetSection(LinearLayout panel, String name) {
        TextView heading = UiSupport.makeLabel(this, name, 13, UiSupport.secondaryTextColor(this), Gravity.START);
        heading.setPadding(dp(4), dp(16), 0, dp(3));
        panel.addView(heading);
    }

    private void addSheetRow(LinearLayout panel, BottomSheetDialog sheet, String name, String detail,
            int icon, boolean featured, Runnable open) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(13), dp(8), dp(13), dp(8));
        row.setBackground(UiSupport.roundedRipple(this, featured ? UiSupport.selectedColor(this)
                : UiSupport.toolbarColor(this), Color.TRANSPARENT, 0, dp(14)));
        row.setFocusable(true);
        row.setContentDescription(name + "，" + detail);
        row.setOnClickListener(view -> { sheet.dismiss(); open.run(); });
        ImageView image = new ImageView(this);
        image.setImageResource(icon);
        image.setColorFilter(UiSupport.accentColor(this));
        row.addView(image, new LinearLayout.LayoutParams(dp(26), dp(26)));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(14), 0, dp(8), 0);
        TextView label = UiSupport.makeLabel(this, name, 16, UiSupport.primaryTextColor(this), Gravity.START);
        label.setTypeface(null, Typeface.BOLD);
        labels.addView(label);
        labels.addView(UiSupport.makeLabel(this, detail, 13, UiSupport.secondaryTextColor(this), Gravity.START));
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(UiSupport.makeLabel(this, "›", 23, UiSupport.secondaryTextColor(this), Gravity.CENTER));
        row.setMinimumHeight(dp(featured ? 70 : 60));
        panel.addView(row, UiSupport.matchWrap());
    }

    private void openAlbum(String packId) {
        // 新版及回移的系统照片选择器都通过这个公开 action 提供逐项读授权。
        Intent photos = new Intent("android.provider.action.PICK_IMAGES").setType("image/*");
        int request = packId == null ? REQUEST_PICK_KEYBOARD_BACKGROUND : REQUEST_PICK_IMAGES;
        if (packId != null) photos.putExtra("android.provider.extra.PICK_IMAGES_MAX", 20);
        pendingImportPackId = packId;
        try {
            startActivityForResult(photos, request);
        } catch (ActivityNotFoundException unavailable) {
            Intent gallery = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*");
            gallery.addCategory(Intent.CATEGORY_OPENABLE);
            gallery.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, packId != null);
            launchImport(gallery, request, packId);
        }
    }

    private void openDocuments(String packId, @Nullable String relativePath) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, packId != null);
        if (relativePath != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents", "primary:" + relativePath));
        } else if (relativePath != null) {
            UiSupport.toast(this, "请选择 " + relativePath);
        }
        launchImport(intent, packId == null ? REQUEST_PICK_KEYBOARD_BACKGROUND : REQUEST_PICK_IMAGES, packId);
    }

    private void launchImport(Intent intent, int request, String packId) {
        pendingImportPackId = packId;
        try {
            startActivityForResult(intent, request);
        } catch (ActivityNotFoundException unavailable) {
            pendingImportPackId = null;
            UiSupport.toast(this, "未找到可用的系统选择器");
        }
    }

    private void saveKeyboardBackground(Uri source) {
        setImportBusy(true, "正在保存键盘背景…");
        importExecutor.execute(() -> {
            try {
                KeyboardBackgroundStore.save(this, source);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    setImportBusy(false, null);
                    UiSupport.toast(this, "键盘背景已更新，重新打开输入法后生效");
                });
            } catch (Exception exception) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    setImportBusy(false, null);
                    operationFailed(UiSupport.TAG_IME, "saveKeyboardBackground", "保存键盘背景失败", exception);
                });
            }
        });
    }

    private void clearKeyboardBackground() {
        try {
            boolean removed = KeyboardBackgroundStore.clear(this);
            UiSupport.toast(this, removed ? "已恢复默认键盘背景" : "当前已经是默认键盘背景");
        } catch (Exception exception) {
            operationFailed(UiSupport.TAG_IME, "clearKeyboardBackground", "恢复默认背景失败", exception);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_PICK_IMAGES || requestCode == REQUEST_PICK_DIRECTORY) {
            String packId = pendingImportPackId;
            pendingImportPackId = null;
            if (packId == null || resultCode != RESULT_OK || data == null) return;
            if (requestCode == REQUEST_PICK_DIRECTORY) {
                if (data.getData() != null) runDirectoryImport(data.getData(), packId);
            } else {
                List<Uri> sources = extractUris(data);
                if (!sources.isEmpty()) runImport(sources, packId);
            }
        } else if (requestCode == REQUEST_PICK_KEYBOARD_BACKGROUND && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            saveKeyboardBackground(data.getData());
        }
    }

    private void runDirectoryImport(Uri treeUri, String packId) {
        setImportBusy(true, "正在读取授权目录…");
        importExecutor.execute(() -> {
            try {
                List<Uri> sources = EmojiFileStore.listImageDocuments(this, treeUri);
                if (sources.isEmpty()) {
                    showImportMessage("所选目录中没有可导入的图片，请选择其他目录");
                    return;
                }
                showImportResult(
                        EmojiFileStore.importImages(this, sources, packId),
                        packId);
            } catch (Exception exception) {
                showImportMessage("导入失败：" + UiSupport.readableMessage(exception));
            }
        });
    }

    private void runImport(List<Uri> sources, String packId) {
        setImportBusy(true, "正在校验并导入图片…");
        importExecutor.execute(() -> {
            try {
                showImportResult(EmojiFileStore.importImages(this, sources, packId), packId);
            } catch (Exception exception) {
                showImportMessage("导入失败：" + UiSupport.readableMessage(exception));
            }
        });
    }

    private void showImportResult(EmojiFileStore.BatchImportResult result, String packId) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            setImportBusy(false, null);
            reloadCatalog(selectedGalleryId, packId);
            List<EmojiFileStore.ImportFailure> failures = result.getFailures();
            String message = "已导入 " + result.getImportedCount()
                    + "，重复 " + result.getDuplicateCount()
                    + "，失败 " + failures.size();
            if (!failures.isEmpty()) {
                EmojiFileStore.ImportFailure failure = failures.get(0);
                message += "\n" + failure.getDisplayName() + "：" + failure.getReason();
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        });
    }

    private void showImportMessage(String message) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            setImportBusy(false, null);
            UiSupport.toast(this, message);
        });
    }

    private void setImportBusy(boolean busy, String message) {
        importBusy = busy;
        for (Button button : busyControls) {
            button.setEnabled(!busy);
        }
        UiSupport.setChildrenEnabled(galleryStrip, !busy);
        UiSupport.setChildrenEnabled(packStrip, !busy);
        emojiGrid.setEnabled(!busy);
        if (message != null) {
            status.setText(message);
        } else if (!busy) {
            renderGrid();
        }
    }

    private void showSettings() {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        LinearLayout panel = sheetContent(sheet, "设置与工具");
        addSheetSection(panel, "输入法与扩展");
        addSheetRow(panel, sheet, "领域词库", "导入和管理本地专业词汇", android.R.drawable.ic_menu_agenda,
                false, () -> startActivity(new Intent(this, com.example.myapplication.ime.LexiconActivity.class)));
        addSheetRow(panel, sheet, "回复建议服务", "配置个人 HTTPS 回复草稿服务", android.R.drawable.ic_menu_edit,
                false, () -> startActivity(new Intent(this, com.example.myapplication.ime.ReplyActivity.class)));
        addSheetRow(panel, sheet, "打开系统输入法设置", "管理已启用的键盘", android.R.drawable.ic_menu_preferences,
                false, () -> startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)));
        addSheetRow(panel, sheet, "弹出输入法选择器", "切换当前键盘", android.R.drawable.ic_menu_more,
                false, () -> ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showInputMethodPicker());
        addSheetSection(panel, "键盘外观");
        addSheetRow(panel, sheet, "选择键盘背景", "使用本地图片装饰键盘", android.R.drawable.ic_menu_gallery,
                false, () -> showImageSources(true));
        addSheetRow(panel, sheet, "恢复默认键盘背景", "恢复跟随系统日夜模式的配色", android.R.drawable.ic_menu_revert,
                false, this::clearKeyboardBackground);
        addSheetSection(panel, "图库与诊断");
        addSheetRow(panel, sheet, "添加图片", "导入到当前表情包", android.R.drawable.ic_menu_add,
                false, () -> showImageSources(false));
        addSheetRow(panel, sheet, "云端", "上传或下载表情包图片", android.R.drawable.ic_menu_upload,
                false, () -> startActivity(new Intent(this, CloudActivity.class)));
        addSheetRow(panel, sheet, "应用内接收诊断", "测试当前输入法提交图片", android.R.drawable.ic_menu_info_details,
                false, this::showReceiveDiagnostics);
        sheet.show();
    }

    private void showReceiveDiagnostics() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(8), dp(18), dp(12));
        TextView result = new TextView(this);
        result.setText("等待输入法提交图片");
        result.setPadding(0, dp(6), 0, dp(6));
        RichContentEditText input = new RichContentEditText(this);
        input.setHint("点击此处并切换到本地表情输入法");
        input.setMinLines(3);
        ImageView received = new ImageView(this);
        received.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        input.setListener(new RichContentEditText.Listener() {
            @Override
            public void onImageReceived(Bitmap bitmap, String mimeType) {
                received.setImageBitmap(bitmap);
                result.setText(getString(R.string.local_receive_success, mimeType));
            }

            @Override
            public void onImageRejected(String reason) {
                result.setText(getString(R.string.local_receive_failure, reason));
            }
        });
        panel.addView(input, UiSupport.matchWrap());
        panel.addView(result, UiSupport.matchWrap());
        panel.addView(received, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(160)));
        new AlertDialog.Builder(this)
                .setTitle("应用内接收诊断")
                .setView(panel)
                .setPositiveButton("关闭", null)
                .show();
    }

    private void showTextDialog(
            String title,
            String hint,
            String initial,
            TextConsumer consumer) {
        EditText input = dialogInput(hint, initial, false);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(wrapDialogInput(input))
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (dialog, which) ->
                        consumer.accept(input.getText().toString()))
                .show();
    }

    private EditText dialogInput(String hint, String initial, boolean multiline) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setText(initial);
        input.setTextSize(14);
        input.setTextColor(UiSupport.primaryTextColor(this));
        input.setHintTextColor(UiSupport.secondaryTextColor(this));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        input.setBackground(UiSupport.roundedRect(
                UiSupport.railColor(this), UiSupport.dividerColor(this),
                Math.max(1, dp(1)), dp(10)));
        input.setSelection(input.length());
        if (multiline) {
            input.setMinLines(3);
            input.setGravity(Gravity.TOP | Gravity.START);
            input.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        } else {
            input.setSingleLine(true);
        }
        return input;
    }

    private View wrapDialogInput(EditText input) {
        LinearLayout holder = new LinearLayout(this);
        holder.setPadding(dp(20), dp(12), dp(20), dp(4));
        holder.addView(input, UiSupport.matchWrap());
        return holder;
    }

    private EmojiCatalog.Gallery selectedGallery() {
        return findGallery(selectedGalleryId);
    }

    private EmojiCatalog.Pack selectedPack() {
        return catalog == null ? null : catalog.getPack(selectedPackId);
    }

    private EmojiCatalog.Gallery findGallery(String galleryId) {
        if (catalog != null && galleryId != null) {
            for (EmojiCatalog.Gallery gallery : catalog.getGalleries()) {
                if (galleryId.equals(gallery.getId())) {
                    return gallery;
                }
            }
        }
        return null;
    }

    private static EmojiCatalog.Pack findPack(List<EmojiCatalog.Pack> packs, String packId) {
        if (packId != null) {
            for (EmojiCatalog.Pack pack : packs) {
                if (packId.equals(pack.getId())) {
                    return pack;
                }
            }
        }
        return null;
    }

    private String selectedGalleryName() {
        EmojiCatalog.Gallery gallery = selectedGallery();
        return gallery == null ? "无图库" : gallery.getName();
    }

    private static List<String> nonEmptyLines(String text) {
        List<String> result = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            if (!line.trim().isEmpty()) {
                result.add(line.trim());
            }
        }
        return result;
    }

    private static List<Uri> extractUris(Intent data) {
        List<Uri> sources = new ArrayList<>();
        ClipData clipData = data.getClipData();
        if (clipData != null) {
            for (int index = 0; index < clipData.getItemCount(); index++) {
                Uri uri = clipData.getItemAt(index).getUri();
                if (uri != null && !sources.contains(uri)) {
                    sources.add(uri);
                }
            }
        } else if (data.getData() != null) {
            sources.add(data.getData());
        }
        return sources;
    }

    private void operationFailed(String tag, String operation, String prefix, Exception exception) {
        UiSupport.logFailure(Log.WARN, tag, operation, exception, null);
        UiSupport.toast(this, prefix + "：" + UiSupport.readableMessage(exception));
    }

    private int dp(int value) {
        return UiSupport.dp(this, value);
    }

    private interface TextConsumer {
        void accept(String value);
    }
}
