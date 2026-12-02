package com.example.myapplication.ime;

import android.content.ClipDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Region;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.inputmethodservice.InputMethodService;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.AbsListView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Switch;
import android.widget.Toast;
import android.widget.ViewFlipper;

import androidx.core.util.Consumer;
import androidx.core.view.inputmethod.EditorInfoCompat;
import androidx.core.view.inputmethod.InputConnectionCompat;
import androidx.core.view.inputmethod.InputContentInfoCompat;

import com.example.myapplication.EmojiFileStore;
import com.example.myapplication.EmojiGridAdapter;
import com.example.myapplication.EmojiSelectionStore;
import com.example.myapplication.ImageShareSender;
import com.example.myapplication.KeyboardBackgroundStore;
import com.example.myapplication.R;
import com.example.myapplication.UiSupport;
import com.example.myapplication.catalog.EmojiCatalog;
import com.example.myapplication.ime.PinyinDictionary.Choice;
import com.example.myapplication.ime.PinyinDictionary.Candidates;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 输入法核心服务：参考搜狗/百度 26 键、分离式拼音候选条、三栏数字盘及分类符号面板。 */
public class EmojiInputMethodService extends InputMethodService {
    private static final int CANDIDATE_LIMIT = 15;
    private static final int INPUT_HEIGHT_DP = 312;
    private static final int TOOLBAR_HEIGHT_DP = 46;
    private static final int CLIPBOARD_PAGE = 3;
    private static final int REPLY_PAGE = 4;
    private static final int STICKER_ROW_DP = 48;
    private static final String[] SYMBOL_CATEGORY_NAMES = {"常用", "中文", "英文", "特殊"};
    private static final String[][] SYMBOL_CATEGORY_ROWS = {
            {"，。？！：；“”", "、…（）【】《》", "@#%¥&*+-"},
            {"，。！？：；‘’", "“”（）【】《》", "、·…—～￥"},
            {",.!?:;'\"", "()[]{}<>", "@#$%^&*_"},
            {"+-=*/\\|~", "`^°±×÷≠≤", "≥∞√€£¢§¶"}
    };

    private LinearLayout keyboardSurface;
    private PinyinBar pinyinPill;
    private final int[] insetLocation = new int[2];
    private LinearLayout toolbar;
    private LinearLayout idleBar;
    private LinearLayout candidateBar;
    private LinearLayout contentContainer;
    private ImageView keyboardBackground;
    private Button hideButton;
    private Button idleModeChip;
    private Button candidateExpandButton;
    private Button enterKey;
    private TextView toolbarStatus;
    private View emojiPanelView;
    private LinearLayout galleryRail;
    private LinearLayout packStrip;
    private EmojiGridAdapter gridAdapter;
    private EmojiCatalog.NoteIndex noteIndex;
    private HorizontalScrollView stickerStrip;
    private GridView stickerGrid;
    private EmojiGridAdapter stickerAdapter;
    private Button stickerToggle;
    private TextView emptyState;
    private TextView compatibilityStatus;
    private EmojiCatalog catalog;
    private String selectedGalleryId;
    private String selectedPackId;
    private String selectedItemId;
    private boolean textMode = true;
    private boolean englishMode;
    private boolean uppercase;
    private int textPage;
    private ClipboardHistory clipboardHistory;
    private ClipboardManager systemClipboard;
    private ClipboardPanel clipboardPanel;
    private ReplyPanel replies;
    private String replyText = "";
    private String editedReply;
    private String editedFor;
    private long editedUntil;
    private boolean editedReplyBound;
    private long lastClipTime;
    private final ClipboardManager.OnPrimaryClipChangedListener clipListener = this::recordClipboard;
    private int symbolCategory;
    private final StringBuilder pinyinBuffer = new StringBuilder();
    private final List<Choice> fixed = new ArrayList<>();
    private HorizontalScrollView candidateScroll;
    private LinearLayout candidateStrip;
    private final List<View> candidateCells = new ArrayList<>();
    private TextView candidateMessage;
    private PinyinDictionary pinyinDictionary;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ExecutorService dictionaryExecutor;
    private ExecutorService catalogExecutor;
    private volatile int candidateGeneration;
    private volatile int catalogGeneration;
    private volatile int backgroundGeneration;
    private volatile boolean destroyed;
    private boolean customBackgroundActive;
    private long loadedBackgroundVersion = Long.MIN_VALUE;
    private Bitmap loadedBackgroundBitmap;
    private Candidates currentCandidates = new Candidates();
    private String currentCandidatePinyin = "";
    private boolean chooseFirstPending;
    private boolean candidateExpanded;
    private String previousWord = "";
    private int selectionStart;
    private int compositionStart;
    private int contextEnd;
    private Button repeatingDelete;
    private final Runnable repeatDelete = new Runnable() {
        @Override public void run() {
            Button key = repeatingDelete;
            if (key == null || !key.isPressed() || !key.isAttachedToWindow()) {
                stopRepeatingDelete();
                return;
            }
            key.performClick();
            if (key == repeatingDelete) mainHandler.postDelayed(this, 75);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        dictionaryExecutor = Executors.newSingleThreadExecutor();
        catalogExecutor = Executors.newSingleThreadExecutor();
        clipboardHistory = ClipboardHistory.get(this);
        systemClipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboardHistory.enabledSince() != 0) systemClipboard.addPrimaryClipChangedListener(clipListener);
        preloadPinyinDictionary();
    }

    @Override
    public boolean onEvaluateInputViewShown() {
        super.onEvaluateInputViewShown();
        return true;
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public View onCreateInputView() {
        if (getWindow() != null && getWindow().getWindow() != null) {
            getWindow().getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.TRANSPARENT);

        keyboardBackground = new ImageView(this);
        keyboardBackground.setScaleType(ImageView.ScaleType.CENTER_CROP);
        keyboardBackground.setColorFilter(0x22000000);
        keyboardBackground.setImageBitmap(loadedBackgroundBitmap);
        keyboardBackground.setContentDescription("自定义键盘背景");
        root.addView(keyboardBackground);

        LinearLayout outerColumn = new LinearLayout(this);
        outerColumn.setOrientation(LinearLayout.VERTICAL);

        LinearLayout floatingRows = new LinearLayout(this);
        floatingRows.setOrientation(LinearLayout.VERTICAL);
        floatingRows.setGravity(Gravity.BOTTOM);
        outerColumn.addView(floatingRows, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(PinyinBar.EXPANDED_HEIGHT + STICKER_ROW_DP)));

        pinyinPill = new PinyinBar(this, this::clearComposition, () -> {
            chooseFirstPending = false;
            if (candidateExpanded) setCandidateExpanded(false);
        });
        floatingRows.addView(pinyinPill);

        stickerStrip = new HorizontalScrollView(this);
        stickerStrip.setHorizontalScrollBarEnabled(false);
        stickerStrip.setBackgroundColor(UiSupport.toolbarColor(this));
        stickerStrip.setVisibility(View.GONE);
        stickerGrid = new GridView(this);
        stickerGrid.setContentDescription("备注表情候选");
        if (stickerAdapter != null) stickerAdapter.release();
        stickerAdapter = new EmojiGridAdapter(this, 48, 44);
        stickerGrid.setAdapter(stickerAdapter);
        stickerGrid.setOnItemClickListener((parent, view, position, id) -> {
            EmojiCatalog.Item item = stickerAdapter.getItem(position);
            clearComposition();
            sendEmoji(item);
        });
        stickerStrip.addView(stickerGrid, new FrameLayout.LayoutParams(dp(52), dp(STICKER_ROW_DP)));
        floatingRows.addView(stickerStrip, new LinearLayout.LayoutParams(-1, dp(STICKER_ROW_DP)));

        keyboardSurface = new LinearLayout(this);
        keyboardSurface.setOrientation(LinearLayout.VERTICAL);

        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.VERTICAL);
        keyboardSurface.addView(toolbar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(TOOLBAR_HEIGHT_DP)));

        contentContainer = new LinearLayout(this);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        keyboardSurface.addView(contentContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        outerColumn.addView(keyboardSurface);

        root.addView(outerColumn, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        refreshInputMode();
        return root;
    }

    @Override
    public void onComputeInsets(Insets insets) {
        super.onComputeInsets(insets);
        if (keyboardSurface == null || !keyboardSurface.isShown()) return;

        // 宿主按键盘主体避让。上方的拼音和表情只接收各自范围内的触摸。
        keyboardSurface.getLocationInWindow(insetLocation);
        insets.contentTopInsets = insetLocation[1];
        insets.visibleTopInsets = insetLocation[1];
        insets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION;
        insets.touchableRegion.set(insetLocation[0], insetLocation[1],
                insetLocation[0] + keyboardSurface.getWidth(), keyboardSurface.getRootView().getHeight());
        includeFloatingView(insets.touchableRegion, pinyinPill);
        includeFloatingView(insets.touchableRegion, stickerStrip);
    }

    private void includeFloatingView(Region region, View view) {
        if (!view.isShown()) return;
        view.getLocationInWindow(insetLocation);
        region.op(insetLocation[0], insetLocation[1], insetLocation[0] + view.getWidth(),
                insetLocation[1] + view.getHeight(), Region.Op.UNION);
    }

    private void refreshInputMode() {
        if (!textMode || textPage != REPLY_PAGE) {
            if (replies != null) replies.cancel();
            replies = null;
            replyText = "";
        }
        if (contentContainer == null) {
            return;
        }
        Configuration config = getResources().getConfiguration();
        int height = textMode && config.orientation == Configuration.ORIENTATION_PORTRAIT
                ? INPUT_HEIGHT_DP + 12 : INPUT_HEIGHT_DP;
        if (textMode && config.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            height = Math.min(height, Math.round(config.screenHeightDp * 0.56f));
        }
        keyboardSurface.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(height)));
        keyboardBackground.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(height), Gravity.BOTTOM));

        candidateGeneration++;
        stickerStrip.setVisibility(View.GONE);
        chooseFirstPending = false;
        candidateExpanded = false;
        pinyinPill.collapse();
        currentCandidates = new Candidates();
        currentCandidatePinyin = "";
        pinyinPill.setVisibility(View.GONE);

        applySurfaceTheme();
        rebuildToolbar();
        enterKey = null;
        clipboardPanel = null;
        contentContainer.removeAllViews();
        if (textMode) {
            contentContainer.addView(createTextPanel(), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            if (textPage == 0) {
                renderCandidates();
            }
        } else {
            if (emojiPanelView == null) {
                emojiPanelView = createEmojiPanel();
            }
            updateStickerToggle();
            contentContainer.addView(emojiPanelView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
    }

    private void rebuildToolbar() {
        clearCandidateStrip();
        candidateCells.clear();
        candidateMessage = null;
        toolbar.removeAllViews();
        idleBar = null;
        candidateBar = null;
        candidateScroll = null;
        candidateStrip = null;
        candidateExpandButton = null;
        idleModeChip = null;
        toolbarStatus = null;

        // 空闲/非拼音页面工具栏（固定 46dp）。
        idleBar = new LinearLayout(this);
        idleBar.setOrientation(LinearLayout.HORIZONTAL);
        idleBar.setGravity(Gravity.CENTER_VERTICAL);
        idleBar.setPadding(dp(8), dp(4), dp(8), dp(4));

        View.OnClickListener switchPanel = view -> {
            InputConnection connection = getCurrentInputConnection();
            if (connection != null) {
                connection.finishComposingText();
            }
            previousWord = "";
            textMode = !textMode;
            englishMode = false;
            uppercase = false;
            textPage = 0;
            candidateExpanded = false;
            resetSpelling();
            refreshInputMode();
        };
        View modeSwitch;
        if (textMode) {
            ImageButton avatar = new ImageButton(this);
            avatar.setImageResource(R.drawable.emoji_gallery_avatar);
            avatar.setContentDescription("切换到表情图库");
            avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
            avatar.setPadding(0, 0, 0, 0);
            avatar.setClipToOutline(true);
            avatar.setOnClickListener(switchPanel);
            modeSwitch = avatar;
        } else {
            modeSwitch = makeToolbarButton("ABC", "返回文字键盘", 13, switchPanel);
        }
        modeSwitch.setBackground(UiSupport.roundedRipple(
                this,
                showsCustomBackground() ? 0x55000000 : UiSupport.subtleFillColor(this),
                Color.TRANSPARENT, 0, dp(10)));
        LinearLayout.LayoutParams switchParams = new LinearLayout.LayoutParams(dp(44), dp(36));
        switchParams.rightMargin = dp(8);
        idleBar.addView(modeSwitch, switchParams);

        if (textMode && textPage == 0) {
            LinearLayout centerTools = new LinearLayout(this);
            centerTools.setGravity(Gravity.CENTER_VERTICAL);

            idleModeChip = makeQuickChip("", "切换中文或英文输入",
                    view -> toggleLanguage());
            LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
            chipParams.rightMargin = dp(6);
            centerTools.addView(idleModeChip, chipParams);

            if (allowsLearning(getCurrentInputEditorInfo())) {
                centerTools.addView(makeQuickChip("剪贴板", "打开剪贴板", view -> openTextPage(CLIPBOARD_PAGE)),
                        new LinearLayout.LayoutParams(chipParams));
                centerTools.addView(makeQuickChip("回复", "打开回复建议", view -> openReplies()),
                        new LinearLayout.LayoutParams(chipParams));
            }
            centerTools.addView(makeQuickChip("123", "打开数字键盘", view -> openTextPage(2)),
                    new LinearLayout.LayoutParams(chipParams));
            centerTools.addView(makeQuickChip("符", "打开符号面板", view -> openTextPage(1)),
                    new LinearLayout.LayoutParams(-2, dp(32)));
            HorizontalScrollView toolsScroll = new HorizontalScrollView(this);
            toolsScroll.setHorizontalScrollBarEnabled(false);
            toolsScroll.setHorizontalFadingEdgeEnabled(true);
            toolsScroll.setFadingEdgeLength(dp(16));
            toolsScroll.addView(centerTools);
            idleBar.addView(toolsScroll, new LinearLayout.LayoutParams(0, dp(38), 1f));
        } else {
            toolbarStatus = UiSupport.makeLabel(this, "", 14, toolbarTextColor(),
                    Gravity.START | Gravity.CENTER_VERTICAL);
            applyCustomShadow(toolbarStatus);
            toolbarStatus.setTypeface(null, Typeface.BOLD);
            toolbarStatus.setSingleLine(true);
            toolbarStatus.setPadding(dp(4), 0, dp(4), 0);
            idleBar.addView(toolbarStatus, new LinearLayout.LayoutParams(0, dp(38), 1f));
        }

        hideButton = makeToolbarButton("⌄", "收起键盘", 19, view -> requestHideSelf(0));
        idleBar.addView(hideButton, new LinearLayout.LayoutParams(dp(40), dp(36)));
        toolbar.addView(idleBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(TOOLBAR_HEIGHT_DP)));

        // 打字态候选栏（与 idleBar 等高 46dp，替换工具栏而非挤压 26 键区）。
        if (textMode && textPage == 0) {
            candidateBar = new LinearLayout(this);
            candidateBar.setOrientation(LinearLayout.HORIZONTAL);
            candidateBar.setGravity(Gravity.CENTER_VERTICAL);
            candidateBar.setPadding(dp(6), 0, dp(6), 0);
            candidateBar.setVisibility(View.GONE);

            candidateScroll = new HorizontalScrollView(this);
            candidateScroll.setHorizontalScrollBarEnabled(false);
            candidateStrip = new LinearLayout(this);
            candidateStrip.setGravity(Gravity.CENTER_VERTICAL);
            candidateScroll.addView(candidateStrip, UiSupport.wrapMatch());
            candidateBar.addView(candidateScroll, new LinearLayout.LayoutParams(
                    0, dp(TOOLBAR_HEIGHT_DP), 1f));

            candidateExpandButton = makeToolbarButton("∨", "展开全部候选词", 16, view -> {
                if (pinyinBuffer.length() > 0) {
                    setCandidateExpanded(!candidateExpanded);
                } else {
                    previousWord = "";
                    renderCandidates();
                }
            });
            candidateExpandButton.setEnabled(false);
            candidateExpandButton.setVisibility(View.GONE);
            candidateBar.addView(candidateExpandButton, new LinearLayout.LayoutParams(
                    dp(38), dp(38)));

            toolbar.addView(candidateBar, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(TOOLBAR_HEIGHT_DP)));
        }
        updateToolbarStatus();
    }

    private Button makeQuickChip(String text, String desc, View.OnClickListener listener) {
        Button chip = UiSupport.makeButton(this, text, desc, listener);
        chip.setTextSize(12);
        chip.setSingleLine(true);
        chip.setPadding(dp(10), 0, dp(10), 0);
        chip.setTextColor(toolbarTextColor());
        chip.setBackground(UiSupport.roundedRipple(
                this,
                showsCustomBackground() ? 0x55000000 : UiSupport.railColor(this),
                Color.TRANSPARENT, 0, dp(16)));
        applyCustomShadow(chip);
        return chip;
    }

    private Button makeToolbarButton(
            String text,
            String description,
            int textSize,
            View.OnClickListener listener) {
        Button button = UiSupport.makeButton(this, text, description, listener);
        button.setTextSize(textSize);
        button.setTextColor(toolbarTextColor());
        button.setBackground(UiSupport.roundedRipple(
                this, Color.TRANSPARENT, Color.TRANSPARENT, 0, dp(10)));
        applyCustomShadow(button);
        return button;
    }

    private boolean showsCustomBackground() {
        return customBackgroundActive && textMode && textPage != CLIPBOARD_PAGE && textPage != REPLY_PAGE;
    }

    private int toolbarTextColor() {
        return showsCustomBackground() ? Color.WHITE : UiSupport.primaryTextColor(this);
    }

    private void applySurfaceTheme() {
        boolean showBackground = showsCustomBackground();
        keyboardBackground.setVisibility(showBackground ? View.VISIBLE : View.GONE);
        keyboardSurface.setBackgroundColor(showBackground ? Color.TRANSPARENT : UiSupport.imeSurfaceColor(this));
        toolbar.setBackgroundColor(showBackground ? 0x33000000 : UiSupport.toolbarColor(this));
    }

    private void preloadPinyinDictionary() {
        dictionaryExecutor.execute(() -> {
            PinyinDictionary loaded = PinyinDictionary.load(getApplicationContext());
            try {
                DomainLexicons.get(this).load();
            } catch (android.database.sqlite.SQLiteException error) {
                UiSupport.logFailure(Log.WARN, UiSupport.TAG_IME, "loadLexicons", error, null);
                mainHandler.post(() -> {
                    if (!destroyed) UiSupport.toast(this, "领域词库读取失败，可在图库设置中查看词包");
                });
            }
            mainHandler.post(() -> {
                if (destroyed) {
                    return;
                }
                pinyinDictionary = loaded;
                updateToolbarStatus();
                if (textMode && pinyinBuffer.length() > 0) {
                    renderCandidates();
                }
            });
        });
    }

    private void loadKeyboardBackgroundAsync() {
        if (keyboardBackground == null || catalogExecutor == null) {
            return;
        }
        int generation = ++backgroundGeneration;
        long version = KeyboardBackgroundStore.version(this);
        if (version == loadedBackgroundVersion) {
            return;
        }
        if (version == 0L) {
            applyKeyboardBackground(generation, version, null);
            return;
        }
        catalogExecutor.execute(() -> {
            Bitmap bitmap = KeyboardBackgroundStore.load(getApplicationContext());
            mainHandler.post(() -> applyKeyboardBackground(generation, version, bitmap));
        });
    }

    private void applyKeyboardBackground(int generation, long version, Bitmap bitmap) {
        if (destroyed || generation != backgroundGeneration) {
            if (bitmap != null) {
                bitmap.recycle();
            }
            return;
        }
        if (version != 0L && bitmap == null) {
            Log.w(UiSupport.TAG_IME, "loadKeyboardBackground reason=读取图片失败");
            return;
        }
        boolean wasVisible = showsCustomBackground();
        loadedBackgroundBitmap = bitmap;
        loadedBackgroundVersion = version;
        customBackgroundActive = bitmap != null;
        keyboardBackground.setImageBitmap(bitmap);
        if (wasVisible != showsCustomBackground()) {
            refreshInputMode();
        } else {
            applySurfaceTheme();
        }
    }

    private void updateToolbarStatus() {
        String modeLabel;
        if (!textMode) {
            modeLabel = "表情图库";
        } else if (textPage == 1) {
            modeLabel = "符号面板";
        } else if (textPage == 2) {
            modeLabel = "数字键盘";
        } else if (textPage == CLIPBOARD_PAGE) {
            modeLabel = "剪贴板";
        } else if (textPage == REPLY_PAGE) {
            modeLabel = "回复建议";
        } else if (!englishMode && pinyinDictionary != null && pinyinDictionary.isEmpty()) {
            modeLabel = "词库异常";
        } else {
            modeLabel = englishMode ? "英文" : "拼音";
        }

        if (toolbarStatus != null) {
            toolbarStatus.setText(modeLabel);
        }
        if (idleModeChip != null) {
            idleModeChip.setText(modeLabel);
            idleModeChip.setTypeface(null, Typeface.BOLD);
            idleModeChip.setTextColor(customBackgroundActive
                    ? Color.WHITE : UiSupport.selectedTextColor(this));
            idleModeChip.setBackground(UiSupport.roundedRipple(
                    this,
                    customBackgroundActive ? 0x66000000 : UiSupport.selectedColor(this),
                    Color.TRANSPARENT, 0, dp(16)));
            applyCustomShadow(idleModeChip);
        }
    }

    @Override
    public void onDestroy() {
        stopRepeatingDelete();
        destroyed = true;
        if (replies != null) replies.cancel();
        systemClipboard.removePrimaryClipChangedListener(clipListener);
        candidateGeneration++;
        catalogGeneration++;
        backgroundGeneration++;
        if (dictionaryExecutor != null) {
            dictionaryExecutor.shutdownNow();
        }
        if (catalogExecutor != null) {
            catalogExecutor.shutdownNow();
        }
        mainHandler.removeCallbacksAndMessages(null);
        if (gridAdapter != null) {
            gridAdapter.release();
        }
        if (stickerAdapter != null) stickerAdapter.release();
        if (keyboardBackground != null) {
            keyboardBackground.setImageDrawable(null);
        }
        loadedBackgroundBitmap = null;
        super.onDestroy();
    }

    private View createEmojiPanel() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setBackgroundColor(UiSupport.railColor(this));
        rail.setPadding(dp(4), dp(6), dp(4), dp(6));

        TextView galleryLabel = UiSupport.makeLabel(
                this, "图库", 11, UiSupport.secondaryTextColor(this), Gravity.CENTER);
        galleryLabel.setTypeface(null, Typeface.BOLD);
        rail.addView(galleryLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(22)));

        ScrollView galleryScroll = new ScrollView(this);
        galleryScroll.setVerticalScrollBarEnabled(false);
        galleryRail = new LinearLayout(this);
        galleryRail.setOrientation(LinearLayout.VERTICAL);
        galleryScroll.addView(galleryRail, UiSupport.matchWrap());
        rail.addView(galleryScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(rail, new LinearLayout.LayoutParams(
                dp(62), ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(UiSupport.makeDivider(this), new LinearLayout.LayoutParams(
                Math.max(1, dp(1)), ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        root.addView(panel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        HorizontalScrollView packScroll = new HorizontalScrollView(this);
        packScroll.setHorizontalScrollBarEnabled(false);
        packScroll.setBackgroundColor(UiSupport.toolbarColor(this));
        packStrip = new LinearLayout(this);
        packStrip.setOrientation(LinearLayout.HORIZONTAL);
        packStrip.setGravity(Gravity.CENTER_VERTICAL);
        packStrip.setPadding(dp(8), dp(5), dp(8), dp(5));
        packScroll.addView(packStrip, UiSupport.wrapMatch());
        panel.addView(packScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
        panel.addView(UiSupport.makeDivider(this), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        FrameLayout gridArea = new FrameLayout(this);
        GridView grid = new GridView(this);
        grid.setNumColumns(UiSupport.isLandscape(this) ? 6 : 4);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(6));
        grid.setVerticalSpacing(dp(6));
        grid.setPadding(dp(8), dp(8), dp(8), dp(8));
        grid.setClipToPadding(false);
        gridAdapter = new EmojiGridAdapter(this, 76, 60);
        grid.setAdapter(gridAdapter);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            EmojiCatalog.Item item = gridAdapter.getItem(position);
            selectedItemId = item.getId();
            sendEmoji(item);
        });
        gridArea.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyState = label("", 13);
        emptyState.setTextColor(UiSupport.secondaryTextColor(this));
        gridArea.addView(emptyState, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        grid.setEmptyView(emptyState);
        panel.addView(gridArea, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        panel.addView(UiSupport.makeDivider(this), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setBackgroundColor(UiSupport.toolbarColor(this));
        footer.setPadding(dp(10), dp(4), dp(8), dp(4));

        compatibilityStatus = UiSupport.makeLabel(
                this, "", 11, UiSupport.secondaryTextColor(this),
                Gravity.START | Gravity.CENTER_VERTICAL);
        compatibilityStatus.setMaxLines(2);
        compatibilityStatus.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        statusParams.rightMargin = dp(8);
        footer.addView(compatibilityStatus, statusParams);

        stickerToggle = makeToolbarButton("", "本应用打字荐图", 12, v -> {
            EditorInfo editor = getCurrentInputEditorInfo();
            if (editor == null || TextUtils.isEmpty(editor.packageName)) return;
            getSharedPreferences("ime-sticker-apps", MODE_PRIVATE).edit()
                    .putBoolean(editor.packageName, !stickersEnabled(editor)).apply();
            updateStickerToggle();
        });
        footer.addView(stickerToggle, new LinearLayout.LayoutParams(-2, dp(36)));

        Button share = UiSupport.makeButton(this, "分享", "手动分享所选表情",
                view -> shareSelectedManually());
        share.setTextSize(12);
        share.setTypeface(null, Typeface.BOLD);
        share.setTextColor(Color.WHITE);
        share.setPadding(dp(14), 0, dp(14), 0);
        share.setBackground(UiSupport.gradientRipple(
                this, UiSupport.accentColor(this), UiSupport.accentEndColor(this), dp(17)));
        footer.addView(share, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));
        panel.addView(footer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));

        if (catalog != null) renderCatalog();
        else reloadCatalogAsync();
        return root;
    }

    private View createTextPanel() {
        if (textPage == REPLY_PAGE) { replies = new ReplyPanel(this,replyText); return replies; }
        if (textPage == CLIPBOARD_PAGE) {
            clipboardPanel = new ClipboardPanel();
            return clipboardPanel;
        }
        if (textPage != 0) {
            return createSpecialPanel();
        }
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(0, dp(3), 0, dp(3));

        addKeyRow(panel, "QWERTYUIOP", 0f, false, "1234567890");
        addKeyRow(panel, "ASDFGHJKL", 0.25f, false, null);
        addKeyRow(panel, "ZXCVBNM", 0f, true, null);

        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        controls.setWeightSum(10f);
        addControlKey(controls, "符", "打开符号面板", view -> openTextPage(1), 1.0f, 14);
        addControlKey(controls, "123", "打开数字键盘", view -> openTextPage(2), 1.15f, 13);
        String comma = englishMode ? "," : "，";
        String period = englishMode ? "." : "。";
        addControlKey(controls, comma, "输入逗号", view -> commitText(comma), 0.95f, 17);

        Button spaceKey = addKey(controls, englishMode ? "English" : "空格",
                "选择首个候选或输入空格", view -> chooseFirstCandidate(),
                3.4f, 13, letterKeyColor(), letterKeyShadowColor(),
                letterKeyBorderColor(), secondaryTextColor());
        spaceKey.setTypeface(null, Typeface.NORMAL);

        addControlKey(controls, period, "输入句号", view -> commitText(period), 0.95f, 17);

        Button langKey = addControlKey(controls, "",
                englishMode ? "切换到中文" : "切换到英文",
                view -> toggleLanguage(), 1.15f, 13);
        langKey.setText(buildLangSwitchLabel());

        addEnterKey(controls, 1.4f);
        panel.addView(controls, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return panel;
    }

    /** 搜狗/百度风格“中/英”双色标识：当前语言蓝色加粗高亮。 */
    private CharSequence buildLangSwitchLabel() {
        String text = englishMode ? "英/中" : "中/英";
        SpannableString span = new SpannableString(text);
        int activeColor = customBackgroundActive ? Color.WHITE : UiSupport.selectedTextColor(this);
        int mutedColor = secondaryTextColor();
        span.setSpan(new ForegroundColorSpan(activeColor), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        span.setSpan(new StyleSpan(Typeface.BOLD), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        span.setSpan(new ForegroundColorSpan(mutedColor), 1, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        span.setSpan(new RelativeSizeSpan(0.82f), 1, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return span;
    }

    private void addKeyRow(
            LinearLayout panel,
            String keys,
            float sideSpacerWeight,
            boolean withSideControls,
            String topDigits) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        if (sideSpacerWeight > 0f) {
            row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, sideSpacerWeight));
        }
        if (withSideControls) {
            int shiftFill = uppercase
                    ? (customBackgroundActive ? 0xb32563eb : UiSupport.selectedColor(this))
                    : controlKeyColor();
            int shiftText = uppercase
                    ? (customBackgroundActive ? Color.WHITE : UiSupport.selectedTextColor(this))
                    : primaryTextColor();
            String shiftAction = uppercase ? (englishMode ? "切换到小写" : "恢复拼音输入") : "切换到大写";
            addKey(row, "⇧", shiftAction,
                    view -> toggleCase(), 1.3f, 18, shiftFill,
                    controlKeyShadowColor(), Color.TRANSPARENT, shiftText);
        }
        for (int index = 0; index < keys.length(); index++) {
            String baseKey = String.valueOf(keys.charAt(index));
            String key = uppercase ? baseKey : baseKey.toLowerCase(Locale.ROOT);
            String hint = topDigits != null && index < topDigits.length()
                    ? String.valueOf(topDigits.charAt(index)) : null;
            addLetterKey(row, key, baseKey, hint);
        }
        if (withSideControls) {
            addDeleteKey(row, 1.3f, false);
        }
        if (sideSpacerWeight > 0f) {
            row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, sideSpacerWeight));
        }
        panel.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    /** 第一行支持搜狗/百度风格右上角数字角标，长按直接输入数字。 */
    private void addLetterKey(LinearLayout row, String keyText, String baseKey, String digitHint) {
        if (digitHint == null) {
            addKey(row, keyText, "输入字母" + keyText, view -> appendPinyin(baseKey),
                    1f, 21, letterKeyColor(), letterKeyShadowColor(),
                    letterKeyBorderColor(), primaryTextColor());
            return;
        }
        FrameLayout keyCell = new FrameLayout(this);
        keyCell.setClickable(true);
        keyCell.setFocusable(true);
        keyCell.setContentDescription("输入字母" + keyText + "，长按输入数字" + digitHint);
        keyCell.setBackground(UiSupport.keyDrawable(
                this, letterKeyColor(), letterKeyShadowColor(),
                letterKeyBorderColor(), dp(7), dp(2), dp(3)));
        keyCell.setOnClickListener(view -> appendPinyin(baseKey));
        keyCell.setOnLongClickListener(view -> {
            commitText(digitHint);
            return true;
        });

        TextView letter = UiSupport.makeLabel(this, keyText, 20, primaryTextColor(), Gravity.CENTER);
        applyCustomShadow(letter);
        keyCell.addView(letter, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView hintView = UiSupport.makeLabel(this, digitHint, 9, secondaryTextColor(), Gravity.CENTER);
        FrameLayout.LayoutParams hintParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        hintParams.topMargin = dp(4);
        hintParams.rightMargin = dp(5);
        keyCell.addView(hintView, hintParams);

        row.addView(keyCell, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
    }

    private View createSpecialPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(4), dp(5), dp(4), dp(5));

        if (textPage == 1) {
            // 搜狗/百度风分类符号面板：顶部分类胶囊 + 3 行宽松符号 + 底部控制栏。
            LinearLayout categoryRow = new LinearLayout(this);
            categoryRow.setGravity(Gravity.CENTER);
            categoryRow.setPadding(dp(2), 0, dp(2), dp(4));
            for (int index = 0; index < SYMBOL_CATEGORY_NAMES.length; index++) {
                int categoryIndex = index;
                Button tab = UiSupport.makeButton(this, SYMBOL_CATEGORY_NAMES[index],
                        "切换到" + SYMBOL_CATEGORY_NAMES[index] + "符号", view -> {
                            symbolCategory = categoryIndex;
                            refreshInputMode();
                        });
                tab.setTextSize(12);
                tab.setSingleLine(true);
                boolean active = symbolCategory == index;
                tab.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
                tab.setTextColor(active && !customBackgroundActive
                        ? UiSupport.selectedTextColor(this) : primaryTextColor());
                tab.setBackground(UiSupport.roundedRipple(
                        this,
                        active ? (customBackgroundActive ? 0x66000000 : UiSupport.selectedColor(this))
                                : controlKeyColor(),
                        Color.TRANSPARENT, 0, dp(8)));
                LinearLayout.LayoutParams tabParams = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                tabParams.leftMargin = dp(2);
                tabParams.rightMargin = dp(2);
                categoryRow.addView(tab, tabParams);
            }
            panel.addView(categoryRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.72f));

            String[] rows = SYMBOL_CATEGORY_ROWS[Math.max(0,
                    Math.min(symbolCategory, SYMBOL_CATEGORY_ROWS.length - 1))];
            for (String values : rows) {
                LinearLayout row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER);
                for (int index = 0; index < values.length(); index++) {
                    String value = String.valueOf(values.charAt(index));
                    addKey(row, value, "输入" + value, view -> commitText(value),
                            1f, 18, letterKeyColor(), letterKeyShadowColor(),
                            letterKeyBorderColor(), primaryTextColor());
                }
                panel.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            }

            LinearLayout controls = new LinearLayout(this);
            controls.setGravity(Gravity.CENTER);
            controls.setWeightSum(8.6f);
            addControlKey(controls, "返回", "返回文字键盘", view -> openTextPage(0), 1.5f, 13);
            addControlKey(controls, "123", "打开数字键盘", view -> openTextPage(2), 1.3f, 13);
            addKey(controls, "空格", "输入空格", view -> commitText(" "),
                    2.8f, 13, letterKeyColor(), letterKeyShadowColor(),
                    letterKeyBorderColor(), secondaryTextColor());
            addDeleteKey(controls, 1.5f, false);
            addEnterKey(controls, 1.5f);
            panel.addView(controls, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            return panel;
        }

        // 搜狗/百度三栏九宫格数字键盘：左侧常用符号、中间 3x4 大数字、右侧功能列。
        addNumpadRow(panel, "，", "1", "2", "3", "⌫", null);
        addNumpadRow(panel, "。", "4", "5", "6", "空格", null);
        addNumpadRow(panel, "：", "7", "8", "9", "返回", null);
        addNumpadRow(panel, "@", "符", "0", ".", null, "enter");
        return panel;
    }

    private void addNumpadRow(
            LinearLayout panel,
            String leftOp,
            String c1,
            String c2,
            String c3,
            String rightLabel,
            String rightAction) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        row.setWeightSum(7.1f);
        addControlKey(row, leftOp, "输入" + leftOp, view -> commitText(leftOp), 1.15f, 17);

        String[] center = {c1, c2, c3};
        for (String key : center) {
            if ("符".equals(key)) {
                addControlKey(row, "符", "打开符号面板", view -> openTextPage(1), 1.55f, 14);
            } else {
                addKey(row, key, "输入" + key, view -> commitText(key),
                        1.55f, ".".equals(key) ? 20 : 21, letterKeyColor(),
                        letterKeyShadowColor(), letterKeyBorderColor(), primaryTextColor());
            }
        }

        if ("enter".equals(rightAction)) {
            addEnterKey(row, 1.3f);
        } else if ("⌫".equals(rightLabel)) {
            addDeleteKey(row, 1.3f, false);
        } else if ("空格".equals(rightLabel)) {
            addControlKey(row, "空格", "输入空格", view -> commitText(" "), 1.3f, 13);
        } else {
            addControlKey(row, "返回", "返回文字键盘", view -> openTextPage(0), 1.3f, 13);
        }
        panel.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void openTextPage(int page) {
        commitPinyin();
        textPage = page;
        refreshInputMode();
    }

    static String replyTarget(EditorInfo editor) {
        return editor == null ? "" : editor.packageName + "\t" + editor.fieldId;
    }

    void acceptReplyDraft(String target, String text) {
        if (destroyed) return;
        editedReply = text;
        editedFor = target;
        editedUntil = android.os.SystemClock.elapsedRealtime() + 60000;
        editedReplyBound = isInputViewShown() && isDraftTarget(getCurrentInputEditorInfo());
        mainHandler.postDelayed(() -> {
            if (android.os.SystemClock.elapsedRealtime() >= editedUntil) editedReply = null;
        },60000);
    }

    private boolean isDraftTarget(EditorInfo info) {
        return info != null && replyTarget(info).equals(editedFor) && android.os.SystemClock.elapsedRealtime() < editedUntil;
    }

    private void openReplies() {
        EditorInfo info = getCurrentInputEditorInfo();
        InputConnection connection = getCurrentInputConnection();
        if (connection == null) {
            UiSupport.toast(this, "当前没有可用的输入框");
            return;
        }
        if (!allowsLearning(info)) {
            UiSupport.toast(this, "当前输入框不支持回复建议");
            return;
        }
        CharSequence selected = connection.getSelectedText(0);
        if (editedReply != null && isDraftTarget(info)) replyText = editedReply;
        else if (!TextUtils.isEmpty(selected)) replyText = selected.toString();
        else {
            replyText = "";
            try {
                ClipData clip = systemClipboard.getPrimaryClip();
                if (clip != null) {
                    List<String> texts = ClipboardHistory.plainText(clip);
                    if (!texts.isEmpty()) replyText = texts.get(0);
                }
            } catch (SecurityException error) {
                UiSupport.logFailure(Log.WARN, UiSupport.TAG_IME,"readReplySource",error,null);
                UiSupport.toast(this, "无法读取剪贴板，可点「修改」输入参考文字");
            }
        }
        editedReply = null;
        if (replyText.length() > 2000) replyText = replyText.substring(0,2000);
        openTextPage(REPLY_PAGE);
    }

    void closeReplies() { replyText = ""; openTextPage(0); }

    boolean isCurrentReply(ReplyPanel panel, InputConnection editor) {
        return !destroyed && replies == panel && panel.isAttachedToWindow()
                && editor == getCurrentInputConnection();
    }

    private void recordClipboard() {
        long enabledSince = clipboardHistory.enabledSince();
        EditorInfo editor = getCurrentInputEditorInfo();
        if (enabledSince == 0 || (editor != null && !allowsLearning(editor))) return;
        List<String> values;
        try {
            ClipData clip = systemClipboard.getPrimaryClip();
            if (clip == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                // 系统补充分类时可能再次通知同一次复制。
                long time = clip.getDescription().getTimestamp();
                if (time > 0 && (time == lastClipTime || time < enabledSince)) return;
                lastClipTime = time;
            }
            values = ClipboardHistory.plainText(clip);
        } catch (SecurityException e) {
            UiSupport.logFailure(Log.WARN, UiSupport.TAG_IME, "readSystemClipboard", e, null);
            if (isInputViewShown()) UiSupport.toast(this, "系统未允许读取这次复制的文本");
            return;
        }
        if (!values.isEmpty()) {
            ClipboardPanel panel = clipboardPanel;
            InputConnection connection = getCurrentInputConnection();
            clipboardHistory.submit("recordClipboard", () -> clipboardHistory.record(values), ignored -> {
                if (panel != null && panel.isCurrent()) panel.refresh();
            }, () -> {
                if (!destroyed && keyboardSurface != null && keyboardSurface.isShown()
                        && connection == getCurrentInputConnection()) {
                    UiSupport.toast(this, "剪贴记录保存失败，请重新复制");
                }
            });
        }
    }

    private final class ClipboardPanel extends LinearLayout {
        private final InputConnection connection = getCurrentInputConnection();
        private final ViewFlipper actions = new ViewFlipper(getContext());
        private final LinearLayout confirm = new LinearLayout(getContext());
        private final ArrayAdapter<ClipboardHistory.Entry> entries;
        private final TextView emptyTitle;
        private final TextView emptyDetail;

        ClipboardPanel() {
            super(EmojiInputMethodService.this);
            setOrientation(VERTICAL);
            setPadding(dp(8), 0, dp(8), 0);
            setBackgroundColor(UiSupport.imeSurfaceColor(getContext()));

            LinearLayout normal = new LinearLayout(getContext());
            normal.setGravity(Gravity.CENTER_VERTICAL);
            normal.addView(action("返回", "返回文字键盘", false, () -> openTextPage(0)), chipParams(0));
            Switch capture = new Switch(getContext());
            capture.setText("自动收录");
            capture.setTextColor(UiSupport.primaryTextColor(getContext()));
            capture.setContentDescription("自动收录复制文本");
            capture.setChecked(clipboardHistory.enabledSince() != 0);
            capture.setOnCheckedChangeListener((button, checked) -> {
                clipboardHistory.setEnabled(checked);
                if (checked) systemClipboard.addPrimaryClipChangedListener(clipListener);
                else systemClipboard.removePrimaryClipChangedListener(clipListener);
            });
            LayoutParams switchParams = new LayoutParams(0, -1, 1);
            switchParams.leftMargin = dp(10);
            normal.addView(capture, switchParams);
            normal.addView(action("清空", "清空剪贴板历史", true, () -> setClipboardConfirmMode(true)), chipParams(8));
            confirm.setGravity(Gravity.CENTER_VERTICAL);
            confirm.addView(UiSupport.makeLabel(getContext(), "清空全部本地记录？", 13,
                    UiSupport.primaryTextColor(getContext()), Gravity.START), new LayoutParams(0, -2, 1));
            confirm.addView(action("取消", "取消清空", false, () -> setClipboardConfirmMode(false)), chipParams(8));
            confirm.addView(action("确认清空历史", "确认清空历史", true, this::clearHistory), chipParams(8));
            actions.addView(normal);
            actions.addView(confirm);
            addView(actions, new LayoutParams(-1, dp(44)));

            TextView hint = UiSupport.makeLabel(getContext(), "最近 100 条 · 点按粘贴，长按编辑", 12,
                    UiSupport.secondaryTextColor(getContext()), Gravity.START);
            hint.setPadding(0, dp(4), 0, dp(4));
            addView(hint);
            FrameLayout body = new FrameLayout(getContext());
            addView(body, new LayoutParams(-1, 0, 1));
            ListView list = new ListView(getContext());
            list.setDivider(new ColorDrawable(Color.TRANSPARENT));
            list.setDividerHeight(dp(6));
            list.setPadding(0, 0, 0, dp(8));
            list.setClipToPadding(false);
            body.addView(list);

            LinearLayout empty = new LinearLayout(getContext());
            empty.setOrientation(VERTICAL);
            UiSupport.styleCard(getContext(), empty);
            emptyTitle = UiSupport.makeLabel(getContext(), "暂无剪贴记录", 14, UiSupport.primaryTextColor(getContext()), Gravity.CENTER);
            emptyDetail = UiSupport.makeLabel(getContext(), "", 12, UiSupport.secondaryTextColor(getContext()), Gravity.CENTER);
            empty.addView(emptyTitle);
            empty.addView(emptyDetail);
            body.addView(empty, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
            list.setEmptyView(empty);
            entries = new ArrayAdapter<ClipboardHistory.Entry>(getContext(), 0) {
                @Override public View getView(int position, View recycled, ViewGroup parent) {
                    LinearLayout row = recycled == null ? createRow() : (LinearLayout) recycled;
                    ClipboardHistory.Entry entry = getItem(position);
                    row.setTag(entry);
                    ((TextView) row.getChildAt(0)).setText(entry.preview);
                    return row;
                }
            };
            list.setAdapter(entries);
        }

        private Button action(String text, String description, boolean danger, Runnable onClick) {
            Button button = UiSupport.makeButton(getContext(), text, description, v -> onClick.run());
            if (danger) UiSupport.styleDangerButton(getContext(), button);
            else UiSupport.styleSecondaryButton(getContext(), button);
            return button;
        }

        private LayoutParams chipParams(int margin) {
            LayoutParams params = new LayoutParams(-2, dp(36));
            params.leftMargin = dp(margin);
            return params;
        }

        private void setClipboardConfirmMode(boolean showing) {
            UiSupport.setChildrenEnabled(confirm, true);
            actions.setDisplayedChild(showing ? 1 : 0);
        }

        private void clearHistory() {
            UiSupport.setChildrenEnabled(confirm, false);
            submit("clearClipboard", clipboardHistory::clear, count -> {
                setClipboardConfirmMode(false);
                refresh();
            }, () -> {
                setClipboardConfirmMode(false);
                UiSupport.toast(getContext(), "清空剪贴记录失败，请重试");
            });
        }

        private LinearLayout createRow() {
            LinearLayout row = new LinearLayout(getContext());
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setAddStatesFromChildren(true);
            row.setPadding(dp(12), dp(9), dp(12), dp(9));
            row.setBackground(UiSupport.roundedRipple(getContext(), UiSupport.cardColor(getContext()),
                    UiSupport.dividerColor(getContext()), dp(1), dp(10)));
            TextView preview = UiSupport.makeLabel(getContext(), "", 14, UiSupport.primaryTextColor(getContext()), Gravity.START);
            preview.setMaxLines(2);
            preview.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(preview, new LayoutParams(0, -2, 1));
            TextView badge = UiSupport.makeLabel(getContext(), "编辑", 11, UiSupport.secondaryTextColor(getContext()), Gravity.END);
            badge.setPadding(dp(8), 0, 0, 0);
            row.addView(badge);
            row.setOnClickListener(v -> paste((ClipboardHistory.Entry) row.getTag()));
            row.setOnLongClickListener(v -> {
                ClipboardHistory.Entry entry = (ClipboardHistory.Entry) row.getTag();
                startActivity(new Intent(getContext(), ClipboardEditActivity.class).putExtra("id", entry.id)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return true;
            });
            row.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            badge.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            preview.setOnClickListener(v -> row.performClick());
            preview.setOnLongClickListener(v -> row.performLongClick());
            return row;
        }

        private void paste(ClipboardHistory.Entry entry) {
            submit("pasteClipboard", () -> clipboardHistory.text(entry.id), text -> {
                if (connection != null && text != null && connection.commitText(text, 1)) openTextPage(0);
                else UiSupport.toast(getContext(), "未能粘贴，请重新选择文本");
            }, () -> UiSupport.toast(getContext(), "读取剪贴内容失败，请重新点按"));
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            refresh();
        }

        private boolean isCurrent() {
            return !destroyed && this == clipboardPanel && isAttachedToWindow() && connection == getCurrentInputConnection();
        }

        private <T> void submit(String operation, ClipboardHistory.Query<T> query, Consumer<T> done, Runnable failed) {
            clipboardHistory.submit(operation, query, value -> {
                if (isCurrent()) done.accept(value);
            }, () -> {
                if (isCurrent()) failed.run();
            });
        }

        private void refresh() {
            submit("listClipboard", clipboardHistory::entries, rows -> {
                emptyTitle.setText("暂无剪贴记录");
                emptyDetail.setText("开启「自动收录」后，复制的文本会保存在本机");
                entries.setNotifyOnChange(false);
                entries.clear();
                entries.addAll(rows);
                entries.notifyDataSetChanged();
            }, () -> {
                emptyTitle.setText("读取剪贴记录失败");
                emptyDetail.setText("请重新打开剪贴板重试");
                UiSupport.toast(getContext(), "读取剪贴记录失败，请重新打开剪贴板");
            });
        }
    }

    private Button addControlKey(
            LinearLayout row,
            String text,
            String description,
            View.OnClickListener listener,
            float weight,
            int textSize) {
        return addKey(row, text, description, listener, weight, textSize,
                controlKeyColor(), controlKeyShadowColor(), Color.TRANSPARENT, primaryTextColor());
    }

    private void addEnterKey(LinearLayout row, float weight) {
        int fill = customBackgroundActive ? 0xb32563eb : UiSupport.accentColor(this);
        int shadow = customBackgroundActive ? Color.TRANSPARENT : UiSupport.accentEndColor(this);
        enterKey = addKey(row, "", "回车或执行输入框操作", view -> sendEnter(),
                weight, 18, fill, shadow, Color.TRANSPARENT, Color.WHITE);
        enterKey.setTypeface(null, Typeface.BOLD);
        updateEnterKey();
    }

    private void updateEnterKey() {
        if (enterKey == null) return;
        boolean composing = pinyinBuffer.length() > 0;
        String label = composing ? "上屏" : resolveEnterLabel();
        if (TextUtils.equals(enterKey.getText(), label)) return;
        enterKey.setText(label);
        enterKey.setTextSize(label.length() > 1 ? 13 : 18);
        enterKey.setContentDescription(composing ? "将当前拼音上屏" : "回车或执行输入框操作");
    }

    private String resolveEnterLabel() {
        EditorInfo info = getCurrentInputEditorInfo();
        if (info == null || (info.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) {
            return "↵";
        }
        switch (info.imeOptions & EditorInfo.IME_MASK_ACTION) {
            case EditorInfo.IME_ACTION_SEND:
                return "发送";
            case EditorInfo.IME_ACTION_SEARCH:
                return "搜索";
            case EditorInfo.IME_ACTION_DONE:
                return "完成";
            case EditorInfo.IME_ACTION_NEXT:
                return "下一项";
            case EditorInfo.IME_ACTION_GO:
                return "前往";
            default:
                return "↵";
        }
    }

    private Button addKey(
            LinearLayout row,
            String text,
            String description,
            View.OnClickListener listener,
            float weight,
            int textSize,
            int fillColor,
            int shadowColor,
            int borderColor,
            int textColor) {
        Button key = UiSupport.makeButton(this, text, description, listener);
        key.setTextSize(textSize);
        key.setSingleLine();
        key.setPadding(0, 0, 0, 0);
        key.setTextColor(textColor);
        Drawable background = UiSupport.keyDrawable(
                this, fillColor, shadowColor, borderColor, dp(7), dp(2), dp(3));
        key.setBackground(background);
        applyCustomShadow(key);
        row.addView(key, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, weight));
        return key;
    }

    private void appendPinyin(String key) {
        if (uppercase || englishMode) {
            commitText(uppercase ? key.toUpperCase(Locale.ROOT) : key.toLowerCase(Locale.ROOT));
            return;
        }
        if (pinyinBuffer.length() == 0) compositionStart = previousWord.isEmpty() ? selectionStart : contextEnd;
        String letter = key.toLowerCase(Locale.ROOT);
        if (pinyinPill.cursor < 0) pinyinBuffer.append(letter);
        else {
            pinyinBuffer.insert(fixedLength() + pinyinPill.cursor, letter);
            pinyinPill.cursor += letter.length();
        }
        updateComposition();
    }

    private void toggleLanguage() {
        commitPinyin();
        englishMode = !englishMode;
        uppercase = false;
        refreshInputMode();
    }

    private void toggleCase() {
        uppercase = !uppercase;
        refreshInputMode();
    }

    private void addDeleteKey(LinearLayout row, float weight, boolean pinyinOnly) {
        Button key = addControlKey(row, pinyinOnly ? "⌫ 退格" : "⌫",
                pinyinOnly ? "删除一个拼音字母" : "删除拼音或前一个字符",
                view -> {
                    if (!pinyinOnly || pinyinBuffer.length() > 0) deleteLast();
                }, weight, pinyinOnly ? 13 : 18);
        key.setOnLongClickListener(view -> {
            stopRepeatingDelete();
            repeatingDelete = key;
            repeatDelete.run();
            return true;
        });
        key.setOnTouchListener((view, event) -> {
            int action = event.getActionMasked();
            boolean outside = event.getX() < 0 || event.getX() >= view.getWidth()
                    || event.getY() < 0 || event.getY() >= view.getHeight();
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || outside) {
                view.cancelLongPress();
                if (repeatingDelete == key) stopRepeatingDelete();
            }
            return false;
        });
    }

    private void stopRepeatingDelete() {
        repeatingDelete = null;
        mainHandler.removeCallbacks(repeatDelete);
    }

    private void deleteLast() {
        previousWord = "";
        if (pinyinBuffer.length() > 0) {
            if (pinyinPill.cursor > 0) {
                pinyinBuffer.deleteCharAt(fixedLength() + --pinyinPill.cursor);
            } else if (!fixed.isEmpty()) {
                Choice last = fixed.remove(fixed.size() - 1);
                if (pinyinPill.cursor == 0) pinyinPill.cursor = last.spelling.length();
            } else if (pinyinPill.cursor < 0) {
                pinyinBuffer.deleteCharAt(pinyinBuffer.length() - 1);
            } else return;
            updateComposition();
            return;
        }
        renderCandidates();
        InputConnection connection = getCurrentInputConnection();
        if (connection == null) return;
        if (!TextUtils.isEmpty(connection.getSelectedText(0))) {
            connection.commitText("", 1);
            return;
        }
        if (Build.VERSION.SDK_INT >= 24 && connection.deleteSurroundingTextInCodePoints(1, 0)) return;
        CharSequence before = connection.getTextBeforeCursor(2, 0);
        int units = before != null && before.length() == 2
                && Character.isSurrogatePair(before.charAt(0), before.charAt(1)) ? 2 : 1;
        if (!connection.deleteSurroundingText(units, 0)) {
            connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL));
            connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL));
        }
    }

    private void clearComposition() {
        previousWord = "";
        resetSpelling();
        updateComposition();
    }

    private void resetSpelling() {
        pinyinBuffer.setLength(0);
        fixed.clear();
        if (pinyinPill != null) pinyinPill.collapse();
        chooseFirstPending = false;
    }

    private int fixedLength() {
        int offset = 0;
        for (Choice part : fixed) offset += part.spelling.length();
        return offset;
    }

    private String remainingPinyin() {
        return pinyinBuffer.substring(fixedLength());
    }

    private String withFixedText(String suffix) {
        StringBuilder text = new StringBuilder();
        for (Choice part : fixed) text.append(part.text);
        return text.append(suffix).toString();
    }

    private void updateComposition() {
        chooseFirstPending = false;
        InputConnection connection = getCurrentInputConnection();
        if (connection != null) {
            if (pinyinBuffer.length() == 0) connection.commitText("", 1);
            else connection.setComposingText(withFixedText(remainingPinyin()), 1);
        }
        renderCandidates();
    }

    private void renderCandidates() {
        updateEnterKey();
        if (stickerStrip != null) stickerStrip.setVisibility(View.GONE);
        if (candidateStrip == null || pinyinPill == null) return;
        String pinyin = remainingPinyin();
        int generation = ++candidateGeneration;
        currentCandidates = new Candidates();
        currentCandidatePinyin = "";
        clearCandidateStrip();
        updateCandidateExpandButton(false);

        boolean hasPinyin = !pinyin.isEmpty();
        String previous = fixed.isEmpty() ? previousWord : fixed.get(fixed.size() - 1).text;
        EditorInfo editor = getCurrentInputEditorInfo();
        boolean personal = allowsLearning(editor);
        boolean correct = !englishMode && !uppercase && !isPassword(editor);
        List<String> following = pinyinBuffer.length() == 0 && !previous.isEmpty() && pinyinDictionary != null
                ? pinyinDictionary.following(previous, personal) : Collections.emptyList();
        boolean showWords = hasPinyin || !following.isEmpty();
        if (idleBar != null) {
            idleBar.setVisibility(showWords ? View.GONE : View.VISIBLE);
        }
        if (candidateBar != null) {
            candidateBar.setVisibility(showWords ? View.VISIBLE : View.GONE);
        }
        pinyinPill.setVisibility(pinyinBuffer.length() > 0 ? View.VISIBLE : View.GONE);
        pinyinPill.display(withFixedText(""), pinyin);

        if (!hasPinyin) {
            if (!following.isEmpty()) {
                Candidates predictions = new Candidates();
                predictions.groups.put("", following);
                renderCandidateButtons(predictions);
                candidateExpandButton.setText("×");
                candidateExpandButton.setContentDescription("收起联想词");
                candidateExpandButton.setVisibility(View.VISIBLE);
                candidateExpandButton.setEnabled(true);
            }
            chooseFirstPending = false;
            if (candidateExpanded) {
                setCandidateExpanded(false);
            }
            return;
        }
        if (pinyinDictionary == null) {
            showCandidateMessage("词库加载中");
            return;
        }
        showCandidateMessage("候选检索中");
        if (candidateExpanded) showExpandedCandidatePanel();
        dictionaryExecutor.execute(() -> {
            if (destroyed || generation != candidateGeneration) {
                return;
            }
            Candidates candidates = pinyinDictionary.choices(pinyin, previous, personal, correct);
            mainHandler.post(() -> applyCandidateResult(generation, pinyin, candidates));
        });
    }

    private void applyCandidateResult(int generation, String pinyin, Candidates candidates) {
        if (destroyed || generation != candidateGeneration
                || !textMode || !pinyin.equals(remainingPinyin())
                || candidateStrip == null) {
            return;
        }
        currentCandidates = candidates;
        currentCandidatePinyin = pinyin;
        if (fixed.isEmpty()) {
            for (String prefix : candidates.groups.keySet()) {
                if (prefix.length() < pinyin.length()) {
                    pinyinPill.display("", prefix + "'" + pinyin.substring(prefix.length()));
                    break;
                }
            }
        }
        renderCandidateButtons(candidates);
        showStickerCandidates();
        candidateScroll.scrollTo(0, 0);
        updateCandidateExpandButton(!candidates.isEmpty());
        if (candidateExpanded) {
            showExpandedCandidatePanel();
        }
        if (chooseFirstPending) {
            chooseFirstPending = false;
            commitDefault(candidates);
        }
    }

    private void showStickerCandidates() {
        if (stickerStrip == null) return;
        stickerStrip.setVisibility(View.GONE);
        EditorInfo editor = getCurrentInputEditorInfo();
        if (noteIndex == null || !textMode || textPage != 0 || currentCandidatePinyin.isEmpty()
                || !currentCandidatePinyin.equals(remainingPinyin()) || !allowsLearning(editor)
                || !stickersEnabled(editor)) return;
        List<String> words = currentCandidates.originalWords;
        List<EmojiCatalog.Item> items = noteIndex.match(withFixedText(""),
                words.subList(0, Math.min(words.size(), CANDIDATE_LIMIT)), CANDIDATE_LIMIT);
        if (items.isEmpty()) return;
        stickerGrid.setNumColumns(items.size());
        stickerGrid.setLayoutParams(new FrameLayout.LayoutParams(dp(52) * items.size(), dp(STICKER_ROW_DP)));
        stickerAdapter.setItems(items);
        stickerStrip.scrollTo(0, 0);
        stickerStrip.setVisibility(View.VISIBLE);
    }

    private boolean stickersEnabled(EditorInfo editor) {
        return editor != null && !TextUtils.isEmpty(editor.packageName)
                && getSharedPreferences("ime-sticker-apps", MODE_PRIVATE).getBoolean(editor.packageName, true);
    }

    private void updateStickerToggle() {
        EditorInfo editor = getCurrentInputEditorInfo();
        boolean enabled = stickersEnabled(editor);
        stickerToggle.setText(enabled ? "本应用荐图：开" : "本应用荐图：关");
        stickerToggle.setContentDescription(enabled ? "关闭本应用打字荐图" : "开启本应用打字荐图");
        stickerToggle.setEnabled(editor != null && !TextUtils.isEmpty(editor.packageName));
    }

    private void clearCandidateStrip() {
        if (candidateStrip == null) return;
        // 先取消待处理的点击并移除触摸目标，再允许同一位置绑定其他词。
        candidateStrip.cancelPendingInputEvents();
        candidateStrip.removeAllViews();
        for (int i = 0; i < candidateCells.size(); i += 2) {
            Button button = (Button) candidateCells.get(i);
            if (button.getTag() == null) break;
            button.setTag(null);
            button.setText(null);
            button.setContentDescription(null);
        }
    }

    private void addCandidateCell(boolean primary) {
        if (!primary) {
            View divider = new View(this);
            divider.setBackgroundColor(customBackgroundActive ? 0x44ffffff : UiSupport.dividerColor(this));
            divider.setLayoutParams(new LinearLayout.LayoutParams(Math.max(1, dp(1)), dp(16)));
            candidateCells.add(divider);
        }
        Button button = UiSupport.makeButton(this, "", "", view -> {
            Choice choice = (Choice) view.getTag();
            if (choice != null) commitCandidate(choice);
        });
        button.setTextSize(17);
        button.setSingleLine(true);
        button.setMinWidth(dp(46));
        button.setPadding(dp(14), 0, dp(14), 0);
        button.setTypeface(null, primary ? Typeface.BOLD : Typeface.NORMAL);
        button.setTextColor(primary && !customBackgroundActive
                ? UiSupport.selectedTextColor(this) : primaryTextColor());
        int fill = primary ? (customBackgroundActive ? 0x66000000 : UiSupport.selectedColor(this))
                : Color.TRANSPARENT;
        button.setBackground(UiSupport.roundedRipple(this, fill, Color.TRANSPARENT, 0, dp(10)));
        applyCustomShadow(button);
        button.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        candidateCells.add(button);
    }

    private void renderCandidateButtons(List<Choice> candidates) {
        clearCandidateStrip();
        if (candidates.isEmpty()) {
            showCandidateMessage("无候选");
            return;
        }
        String prefix = pinyinBuffer.length() == 0 ? "联想词" : "选择候选词";
        int count = Math.min(CANDIDATE_LIMIT, candidates.size());
        for (int i = 0; i < count; i++) {
            int slot = 2 * i;
            if (slot >= candidateCells.size()) addCandidateCell(i == 0);
            if (i > 0) candidateStrip.addView(candidateCells.get(slot - 1));
            Choice candidate = candidates.get(i);
            String label = candidate.label();
            Button button = (Button) candidateCells.get(slot);
            button.setTag(candidate);
            button.setText(label);
            button.setContentDescription(prefix + label);
            candidateStrip.addView(button);
        }
    }

    private void updateCandidateExpandButton(boolean hasCandidates) {
        if (candidateExpandButton == null) {
            return;
        }
        candidateExpandButton.setVisibility(hasCandidates ? View.VISIBLE : View.GONE);
        candidateExpandButton.setEnabled(hasCandidates);
        candidateExpandButton.setText(candidateExpanded ? "∧" : "∨");
        candidateExpandButton.setContentDescription(
                candidateExpanded ? "收起候选词" : "展开全部候选词");
    }

    private void setCandidateExpanded(boolean expanded) {
        boolean canExpand = textMode && textPage == 0
                && !currentCandidates.isEmpty()
                && remainingPinyin().equals(currentCandidatePinyin);
        candidateExpanded = expanded && canExpand;
        updateCandidateExpandButton(canExpand);
        if (contentContainer == null) {
            return;
        }
        contentContainer.removeAllViews();
        contentContainer.addView(
                candidateExpanded ? createExpandedCandidatePanel() : createTextPanel(),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void showExpandedCandidatePanel() {
        if (!candidateExpanded || contentContainer == null) {
            return;
        }
        LinearLayout container = (LinearLayout) contentContainer.getChildAt(0);
        if (container != null) {
            container.removeViewAt(0);
            addExpandedBody(container);
        }
    }

    private void addExpandedBody(LinearLayout container) {
        View body;
        if (currentCandidatePinyin.isEmpty()) {
            body = createExpandedCandidateMessage("正在加载全部候选");
        } else if (currentCandidates.isEmpty()) {
            body = createExpandedCandidateMessage("无更多候选");
        } else {
            Candidates candidates = currentCandidates;
            GridView grid = new GridView(this);
            grid.setNumColumns(UiSupport.isLandscape(this) ? 6 : 4);
            grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
            grid.setHorizontalSpacing(dp(6));
            grid.setVerticalSpacing(dp(6));
            grid.setPadding(dp(8), dp(8), dp(8), dp(8));
            grid.setClipToPadding(false);
            grid.setVerticalScrollBarEnabled(true);
            grid.setAdapter(new BaseAdapter() {
                @Override
                public int getCount() {
                    return candidates.size();
                }

                @Override
                public Choice getItem(int position) {
                    return candidates.get(position);
                }

                @Override
                public long getItemId(int position) {
                    return position;
                }

                @Override
                public View getView(int position, View convertView, ViewGroup parent) {
                    Button candidateButton;
                    if (convertView instanceof Button) {
                        candidateButton = (Button) convertView;
                    } else {
                        candidateButton = UiSupport.makeButton(EmojiInputMethodService.this, "", "", null);
                        candidateButton.setTextSize(16);
                        candidateButton.setSingleLine(true);
                        candidateButton.setEllipsize(TextUtils.TruncateAt.END);
                        candidateButton.setGravity(Gravity.CENTER);
                        candidateButton.setLayoutParams(new AbsListView.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
                    }
                    Choice candidate = getItem(position);
                    candidateButton.setText(candidate.label());
                    candidateButton.setContentDescription("选择候选词" + candidate.label());
                    candidateButton.setTextColor(primaryTextColor());
                    candidateButton.setBackground(UiSupport.roundedRipple(
                            EmojiInputMethodService.this, letterKeyColor(),
                            letterKeyBorderColor(), Math.max(1, dp(1)), dp(9)));
                    applyCustomShadow(candidateButton);
                    candidateButton.setOnClickListener(view -> commitCandidate(candidate));
                    return candidateButton;
                }
            });
            LinearLayout groups = new LinearLayout(this);
            if (candidates.groups.size() == 1) {
                body = grid;
            } else {
                int offset = 0;
                for (Map.Entry<String, List<String>> group : candidates.groups.entrySet()) {
                    if (group.getValue().isEmpty()) continue;
                    String spelling = group.getKey();
                    boolean whole = spelling.equals(currentCandidatePinyin);
                    int position = candidates.displayOffset(offset);
                    groups.addView(makeToolbarButton(whole ? "整词" : spelling,
                            whole ? "查看整词候选" : "按音节选字" + spelling, 13, v -> grid.setSelection(position)));
                    offset += group.getValue().size();
                }
                LinearLayout section = new LinearLayout(this);
                section.setOrientation(LinearLayout.VERTICAL);
                section.addView(groups, UiSupport.matchWrap());
                section.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
                body = section;
            }
        }
        container.addView(body, 0, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

    }

    private View createExpandedCandidatePanel() {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        addExpandedBody(container);
        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(dp(6), dp(3), dp(6), dp(5));
        footer.setWeightSum(3f);
        addDeleteKey(footer, 1f, true);
        addControlKey(footer, "清空", "清空当前拼音", view -> {
            clearComposition();
        }, 1f, 13);
        addControlKey(footer, "∧ 收起", "收起候选词", view -> setCandidateExpanded(false), 1f, 13);
        container.addView(footer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
        return container;
    }

    private View createExpandedCandidateMessage(String message) {
        TextView state = label(message, 14);
        state.setTextColor(secondaryTextColor());
        state.setPadding(dp(12), dp(8), dp(12), dp(8));
        return state;
    }

    private void showCandidateMessage(String message) {
        if (candidateMessage == null) {
            candidateMessage = label("", 13);
            candidateMessage.setTextColor(secondaryTextColor());
            candidateMessage.setPadding(dp(10), 0, dp(10), 0);
            candidateMessage.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        }
        candidateMessage.setText(message);
        candidateStrip.addView(candidateMessage);
    }

    private void chooseFirstCandidate() {
        if (pinyinBuffer.length() == 0) {
            commitText(" ");
            return;
        }
        String pinyin = remainingPinyin();
        if (pinyin.equals(currentCandidatePinyin)) {
            commitDefault(currentCandidates);
        } else {
            chooseFirstPending = true;
            renderCandidates();
        }
    }

    private void commitDefault(Candidates candidates) {
        Choice choice = candidates.defaultChoice();
        if (choice == null) commitPinyin();
        else commitCandidate(choice);
    }

    private void commitCandidate(Choice choice) {
        String spelling = pinyinBuffer.toString();
        if (choice.spelling.length() < remainingPinyin().length()) {
            fixed.add(choice);
            pinyinPill.collapse();
            updateComposition();
            return;
        }
        String candidate = withFixedText(choice.text);
        EditorInfo editor = getCurrentInputEditorInfo();
        String lastWord = submitWord(getCurrentInputConnection(), editor, pinyinDictionary,
                previousWord, spelling, candidate, choice);
        chooseFirstPending = false;
        if (lastWord == null) {
            previousWord = "";
            renderCandidates();
            return;
        }
        int start = spelling.isEmpty() ? contextEnd : compositionStart;
        contextEnd = start < 0 ? -1 : start + candidate.length();
        selectionStart = contextEnd;
        previousWord = lastWord;
        if (candidateExpanded) {
            setCandidateExpanded(false);
        }
        resetSpelling();
        renderCandidates();
    }

    /** 宿主拒绝提交返回 null，受限编辑框成功提交时返回空上下文。 */
    static String submitWord(InputConnection connection, EditorInfo editor, PinyinDictionary dictionary,
            String previous, String spelling, String candidate, Choice choice) {
        if (connection == null || !connection.commitText(candidate, 1)) return null;
        if (dictionary == null || isPassword(editor) || choice.domainOnly) return "";
        return dictionary.selected(spelling, candidate, previous, allowsLearning(editor), choice.correction);
    }

    private static boolean allowsLearning(EditorInfo editor) {
        return editor != null && !isPassword(editor)
                && (editor.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0;
    }

    private static boolean isPassword(EditorInfo editor) {
        if (editor == null) return true;
        int field = editor.inputType & (InputType.TYPE_MASK_CLASS | InputType.TYPE_MASK_VARIATION);
        return field == (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD)
                || field == (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                || field == (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
                || field == (InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
    }

    private boolean commitPinyin() {
        if (!previousWord.isEmpty()) {
            previousWord = "";
            if (pinyinBuffer.length() == 0) renderCandidates();
        }
        if (pinyinBuffer.length() == 0) {
            return false;
        }
        InputConnection connection = getCurrentInputConnection();
        if (connection != null) {
            connection.commitText(withFixedText(remainingPinyin()), 1);
        }
        chooseFirstPending = false;
        if (candidateExpanded) {
            setCandidateExpanded(false);
        }
        resetSpelling();
        renderCandidates();
        return true;
    }

    private void commitText(String text) {
        commitPinyin();
        InputConnection connection = getCurrentInputConnection();
        if (connection != null) {
            connection.commitText(text, 1);
        }
    }

    private void sendEnter() {
        if (commitPinyin()) return;
        InputConnection connection = getCurrentInputConnection();
        EditorInfo editorInfo = getCurrentInputEditorInfo();
        if (connection == null) {
            return;
        }
        int options = editorInfo == null ? EditorInfo.IME_ACTION_NONE : editorInfo.imeOptions;
        int action = options & EditorInfo.IME_MASK_ACTION;
        boolean allowAction = (options & EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0
                && action != EditorInfo.IME_ACTION_NONE
                && action != EditorInfo.IME_ACTION_UNSPECIFIED;
        if (!allowAction || !connection.performEditorAction(action)) {
            connection.commitText("\n", 1);
        }
    }

    @Override
    public void onStartInput(EditorInfo attribute, boolean restarting) {
        super.onStartInput(attribute, restarting);
        if (replies != null) {
            replies.cancel(); replies = null; replyText = "";
            if (textPage == REPLY_PAGE) textPage = 0;
        }
        if (editedReply != null) {
            // 同一应用的多个编辑器可能共用 fieldId。返回后的草稿只属于首次接收它的输入会话。
            if (!isDraftTarget(attribute) || (editedReplyBound && !restarting)) editedReply = null;
            else editedReplyBound = true;
        }
        stopRepeatingDelete();
        previousWord = "";
        selectionStart = attribute == null ? -1 : Math.min(attribute.initialSelStart, attribute.initialSelEnd);
        if (!restarting) {
            candidateGeneration++;
            chooseFirstPending = false;
            resetSpelling();
            currentCandidates = new Candidates();
            currentCandidatePinyin = "";
            if (candidateExpanded) {
                setCandidateExpanded(false);
            }
        }
        updateCompatibilityStatus(attribute);
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        if (replies != null) { replies.cancel(); replies = null; }
        replyText = "";
        clipboardPanel = null;
        stopRepeatingDelete();
        clearCandidateStrip();
        previousWord = "";
        resetSpelling();
        textMode = true;
        textPage = 0;
        candidateGeneration++;
        super.onFinishInputView(finishingInput);
    }

    @Override
    public void onUpdateSelection(int oldStart, int oldEnd, int start, int end, int composingStart, int composingEnd) {
        super.onUpdateSelection(oldStart, oldEnd, start, end, composingStart, composingEnd);
        selectionStart = Math.min(start, end);
        if (start == end && (end == composingEnd || (pinyinBuffer.length() == 0 && end == contextEnd))) return;
        if (!previousWord.isEmpty() || pinyinBuffer.length() > 0) {
            previousWord = "";
            resetSpelling();
            InputConnection connection = getCurrentInputConnection();
            if (connection != null) connection.finishComposingText();
            renderCandidates();
        }
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        if (textPage == CLIPBOARD_PAGE && !allowsLearning(info)) textPage = 0;
        loadKeyboardBackgroundAsync();
        reloadCatalogAsync();
        refreshInputMode();
        updateCompatibilityStatus(info);
    }

    private void reloadCatalogAsync() {
        int generation = ++catalogGeneration;
        noteIndex = null;
        if (stickerStrip != null) stickerStrip.setVisibility(View.GONE);
        if (emptyState != null) emptyState.setText("正在加载表情库");
        catalogExecutor.execute(() -> {
            try {
                EmojiCatalog loaded = EmojiFileStore.getCatalog(this);
                EmojiSelectionStore.Selection selection =
                        EmojiSelectionStore.resolve(this, loaded);
                EmojiCatalog.NoteIndex index = new EmojiCatalog.NoteIndex(loaded);
                mainHandler.post(() -> applyCatalogResult(generation, loaded, selection, index));
            } catch (Exception exception) {
                UiSupport.logFailure(Log.ERROR, UiSupport.TAG_CATALOG, "imeReloadCatalog", exception, null);
                mainHandler.post(() -> applyCatalogFailure(generation));
            }
        });
    }

    private void applyCatalogResult(
            int generation,
            EmojiCatalog loaded,
            EmojiSelectionStore.Selection selection,
            EmojiCatalog.NoteIndex index) {
        if (destroyed || generation != catalogGeneration) {
            return;
        }
        catalog = loaded;
        noteIndex = index;
        selectedGalleryId = selection.getGallery() == null
                ? null : selection.getGallery().getId();
        selectedPackId = selection.getPack() == null ? null : selection.getPack().getId();
        selectedItemId = firstItemId(selection.getPack());
        if (gridAdapter != null) renderCatalog();
        showStickerCandidates();
    }

    private void applyCatalogFailure(int generation) {
        if (destroyed || generation != catalogGeneration) {
            return;
        }
        catalog = null;
        noteIndex = null;
        showStickerCandidates();
        selectedGalleryId = null;
        selectedPackId = null;
        selectedItemId = null;
        if (gridAdapter == null) return;
        galleryRail.removeAllViews();
        packStrip.removeAllViews();
        gridAdapter.setItems(Collections.emptyList());
        emptyState.setText("表情库读取失败");
        setStatus("表情库读取失败");
    }

    private void renderCatalog() {
        renderGalleries();
        renderPacks();
        renderItems();
        EmojiSelectionStore.save(this, selectedGalleryId, selectedPackId);
    }

    private void renderGalleries() {
        galleryRail.removeAllViews();
        for (EmojiCatalog.Gallery gallery : catalog.getGalleries()) {
            boolean selected = gallery.getId().equals(selectedGalleryId);
            Button button = UiSupport.makeButton(
                    this,
                    gallery.getName(),
                    "选择图库" + gallery.getName(),
                    view -> selectGallery(gallery.getId()));
            button.setTextSize(11);
            button.setMaxLines(2);
            button.setEllipsize(TextUtils.TruncateAt.END);
            button.setPadding(dp(4), dp(2), dp(4), dp(2));
            if (selected) {
                button.setTypeface(null, Typeface.BOLD);
                button.setTextColor(Color.WHITE);
                button.setBackground(UiSupport.gradientRipple(
                        this, UiSupport.accentColor(this), UiSupport.accentEndColor(this), dp(10)));
            } else {
                button.setTypeface(null, Typeface.NORMAL);
                button.setTextColor(UiSupport.primaryTextColor(this));
                button.setBackground(UiSupport.roundedRipple(
                        this, Color.TRANSPARENT, Color.TRANSPARENT, 0, dp(10)));
            }
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
            params.bottomMargin = dp(4);
            galleryRail.addView(button, params);
        }
    }

    private void renderPacks() {
        packStrip.removeAllViews();
        List<EmojiCatalog.Pack> packs = catalog.getPacksForGallery(selectedGalleryId);
        for (EmojiCatalog.Pack pack : packs) {
            Button button = UiSupport.makeButton(
                    this,
                    pack.getName(),
                    "选择表情包" + pack.getName(),
                    view -> selectPack(pack.getId()));
            button.setTextSize(12);
            button.setSingleLine(true);
            button.setEllipsize(TextUtils.TruncateAt.END);
            button.setMinWidth(dp(56));
            button.setMaxWidth(dp(120));
            button.setPadding(dp(11), 0, dp(11), 0);
            UiSupport.stylePillTab(
                    this, button, pack.getId().equals(selectedPackId), UiSupport.cardColor(this));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
            params.rightMargin = dp(6);
            packStrip.addView(button, params);
        }
        if (packs.isEmpty()) {
            TextView empty = UiSupport.makeLabel(
                    this, "当前图库为空", 11, UiSupport.secondaryTextColor(this), Gravity.CENTER);
            empty.setPadding(dp(8), 0, dp(8), 0);
            packStrip.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));
        }
    }

    private void renderItems() {
        EmojiCatalog.Pack pack = selectedPack();
        if (pack == null) {
            gridAdapter.setItems(Collections.emptyList());
            emptyState.setText("当前图库没有表情包");
            setStatus("请在应用中添加表情包");
            return;
        }
        gridAdapter.setItems(pack.getItems());
        emptyState.setText("当前表情包为空");
        if (findItem(pack, selectedItemId) == null) {
            selectedItemId = firstItemId(pack);
        }
        updateCompatibilityStatus(getCurrentInputEditorInfo());
    }

    private void selectGallery(String galleryId) {
        selectedGalleryId = galleryId;
        List<EmojiCatalog.Pack> packs = catalog.getPacksForGallery(galleryId);
        selectedPackId = packs.isEmpty() ? null : packs.get(0).getId();
        selectedItemId = packs.isEmpty() ? null : firstItemId(packs.get(0));
        renderCatalog();
    }

    private void selectPack(String packId) {
        selectedPackId = packId;
        selectedItemId = firstItemId(selectedPack());
        renderPacks();
        renderItems();
        EmojiSelectionStore.save(this, selectedGalleryId, selectedPackId);
    }

    private void sendEmoji(EmojiCatalog.Item item) {
        InputConnection connection = getCurrentInputConnection();
        EditorInfo editorInfo = getCurrentInputEditorInfo();
        if (connection == null) {
            showResult("没有可用的输入框");
            return;
        }
        try {
            Uri uri = EmojiFileStore.getUri(this, item);
            String mimeType = item.getMimeType();
            if (ImageSendPolicy.initialAction(supportsMimeType(editorInfo, mimeType))
                    == ImageSendPolicy.InitialAction.COMMIT) {
                boolean committed;
                try {
                    committed = commitContent(connection, editorInfo, uri, mimeType);
                } catch (RuntimeException exception) {
                    UiSupport.logFailure(Log.DEBUG, UiSupport.TAG_SHARE,
                            "commitContentFallback", exception, "itemId=" + item.getId());
                    committed = false;
                }
                if (ImageSendPolicy.afterCommit(committed)
                        == ImageSendPolicy.AfterCommitAction.STOP) {
                    showResult("标准提交已接受");
                    return;
                }
                shareImage(editorInfo, uri, mimeType, "标准提交未接受");
            } else {
                shareImage(editorInfo, uri, mimeType, "当前输入框不支持此图片");
            }
        } catch (Exception exception) {
            UiSupport.logFailure(Log.WARN, UiSupport.TAG_SHARE,
                    "sendEmoji", exception, "itemId=" + item.getId());
            showResult("所选表情不可用");
            reloadCatalogAsync();
        }
    }

    private void shareSelectedManually() {
        EmojiCatalog.Item item = selectedItem();
        if (item == null) {
            showResult("当前没有可分享的表情");
            return;
        }
        try {
            shareImage(
                    getCurrentInputEditorInfo(),
                    EmojiFileStore.getUri(this, item),
                    item.getMimeType(),
                    null);
        } catch (Exception exception) {
            UiSupport.logFailure(Log.WARN, UiSupport.TAG_SHARE,
                    "shareSelectedManually", exception, "itemId=" + item.getId());
            showResult("所选表情不可用");
        }
    }

    private void shareImage(
            EditorInfo editorInfo,
            Uri uri,
            String mimeType,
            String pathReason) {
        String targetPackage = editorInfo == null ? null : editorInfo.packageName;
        ImageShareSender.Result result = ImageShareSender.send(
                this, targetPackage, uri, mimeType);
        if (result == ImageShareSender.Result.TARGET_STARTED) {
            showShareResult(pathReason, "已打开目标应用分享");
        } else if (result == ImageShareSender.Result.CHOOSER_STARTED) {
            Log.d(UiSupport.TAG_SHARE, "shareImage reason=目标应用不可用 fallback=chooser");
            showShareResult(pathReason, TextUtils.isEmpty(targetPackage)
                    ? "无法识别当前应用，已打开系统选择器"
                    : "目标应用不支持图片分享，已打开系统选择器");
        } else {
            Log.e(UiSupport.TAG_SHARE, "shareImage reason=目标应用不可用");
            showShareResult(pathReason, "图片分享启动失败");
        }
    }

    private void showShareResult(String pathReason, String result) {
        showResult(TextUtils.isEmpty(pathReason) ? result : pathReason + "；" + result);
    }

    private boolean commitContent(
            InputConnection connection,
            EditorInfo editorInfo,
            Uri uri,
            String mimeType) {
        ClipDescription description = new ClipDescription("本地表情", new String[]{mimeType});
        InputContentInfoCompat contentInfo = new InputContentInfoCompat(uri, description, null);
        return InputConnectionCompat.commitContent(
                connection,
                editorInfo,
                contentInfo,
                InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
                null);
    }

    private boolean supportsMimeType(EditorInfo editorInfo, String mimeType) {
        return editorInfo != null && ImageSendPolicy.supportsMimeType(
                EditorInfoCompat.getContentMimeTypes(editorInfo),
                mimeType,
                ClipDescription::compareMimeTypes);
    }

    private void updateCompatibilityStatus(EditorInfo editorInfo) {
        if (compatibilityStatus == null) {
            return;
        }
        EmojiCatalog.Item item = selectedItem();
        if (item == null) {
            setStatus("当前没有可发送的表情");
        } else if (editorInfo == null) {
            setStatus("等待输入框连接");
        } else if (supportsMimeType(editorInfo, item.getMimeType())) {
            setStatus(getString(R.string.ime_mime_supported, item.getMimeType()));
        } else {
            setStatus(getString(R.string.ime_mime_unsupported, item.getMimeType()));
        }
    }

    private EmojiCatalog.Pack selectedPack() {
        return catalog == null ? null : catalog.getPack(selectedPackId);
    }

    private EmojiCatalog.Item selectedItem() {
        return findItem(selectedPack(), selectedItemId);
    }

    private static EmojiCatalog.Item findItem(EmojiCatalog.Pack pack, String itemId) {
        if (pack != null && itemId != null) {
            for (EmojiCatalog.Item item : pack.getItems()) {
                if (itemId.equals(item.getId())) {
                    return item;
                }
            }
        }
        return null;
    }

    private static String firstItemId(EmojiCatalog.Pack pack) {
        return pack == null || pack.getItems().isEmpty()
                ? null : pack.getItems().get(0).getId();
    }

    private TextView label(String text, int size) {
        TextView label = UiSupport.makeLabel(this, text, size, primaryTextColor(), Gravity.CENTER);
        applyCustomShadow(label);
        return label;
    }

    private void applyCustomShadow(TextView view) {
        if (showsCustomBackground()) {
            view.setShadowLayer(3f, 0f, 1f, Color.BLACK);
        } else {
            view.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT);
        }
    }

    private void setStatus(String message) {
        if (compatibilityStatus != null) {
            compatibilityStatus.setText(message);
        }
    }

    private void showResult(String message) {
        setStatus(message);
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private int primaryTextColor() {
        if (textMode && customBackgroundActive) {
            return Color.WHITE;
        }
        return UiSupport.primaryTextColor(this);
    }

    private int secondaryTextColor() {
        if (textMode && customBackgroundActive) {
            return 0xddffffff;
        }
        return UiSupport.secondaryTextColor(this);
    }

    private int letterKeyColor() {
        if (customBackgroundActive) {
            return 0x78000000;
        }
        return UiSupport.isNightMode(this) ? 0xff2d3139 : Color.WHITE;
    }

    private int letterKeyBorderColor() {
        if (customBackgroundActive) {
            return 0x38ffffff;
        }
        return UiSupport.isNightMode(this) ? 0xff3b404b : 0xffdce3ed;
    }

    private int letterKeyShadowColor() {
        if (customBackgroundActive) {
            return Color.TRANSPARENT;
        }
        return UiSupport.isNightMode(this) ? 0xff0d0f12 : 0xffc2cbd8;
    }

    private int controlKeyColor() {
        if (customBackgroundActive) {
            return 0x73000000;
        }
        return UiSupport.isNightMode(this) ? 0xff21242b : 0xffd5dde8;
    }

    private int controlKeyShadowColor() {
        if (customBackgroundActive) {
            return Color.TRANSPARENT;
        }
        return UiSupport.isNightMode(this) ? 0xff0d0f12 : 0xffb3bece;
    }

    private int dp(int value) {
        return UiSupport.dp(this, value);
    }
}
