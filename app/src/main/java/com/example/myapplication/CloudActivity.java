package com.example.myapplication;

import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.example.myapplication.catalog.EmojiCatalog;
import com.example.myapplication.catalog.LocalEmojiCatalogRepository;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 云端管理页面：顶部同步概览卡片、双列同步操作与云端图片卡片列表。 */
public final class CloudActivity extends AppCompatActivity {
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final List<CheckBox> imageChecks = new ArrayList<>();
    private List<ImageHostingClient.RemoteImage> remoteImages = Collections.emptyList();
    private LinearLayout actionsRow;
    private LinearLayout imageList;
    private TextView machineCodeView;
    private TextView addressView;
    private TextView packView;
    private TextView listHeaderView;
    private TextView statusView;
    private Button selectAllButton;
    private Button deleteButton;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildLayout());
        loadRemoteImages();
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }

    private View buildLayout() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(UiSupport.surfaceColor(this));

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(UiSupport.toolbarColor(this));
        topBar.setPadding(dp(10), dp(8), dp(12), dp(8));

        Button backBtn = UiSupport.makeButton(this, "← 返回", "返回图库", view -> finish());
        backBtn.setTextSize(13);
        backBtn.setTextColor(UiSupport.primaryTextColor(this));
        backBtn.setBackground(UiSupport.roundedRipple(
                this, UiSupport.subtleFillColor(this), Color.TRANSPARENT, 0, dp(16)));
        topBar.addView(backBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)));

        TextView title = UiSupport.makeLabel(
                this, "云端同步", 17, UiSupport.primaryTextColor(this), Gravity.CENTER);
        title.setTypeface(null, Typeface.BOLD);
        topBar.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button configBtn = UiSupport.makeButton(this, "修改地址", "修改云端地址",
                view -> showAddressDialog());
        configBtn.setTextSize(12);
        configBtn.setTextColor(UiSupport.selectedTextColor(this));
        configBtn.setBackground(UiSupport.roundedRipple(
                this, UiSupport.selectedColor(this), Color.TRANSPARENT, 0, dp(16)));
        topBar.addView(configBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)));
        page.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        page.addView(UiSupport.makeDivider(this), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(12));
        page.addView(root, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 渐变概览卡。
        LinearLayout heroCard = new LinearLayout(this);
        heroCard.setOrientation(LinearLayout.VERTICAL);
        heroCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        heroCard.setElevation(dp(3));
        heroCard.setBackground(UiSupport.gradientRect(
                UiSupport.accentColor(this), UiSupport.accentEndColor(this), dp(14)));

        packView = UiSupport.makeLabel(
                this, "", 16, Color.WHITE, Gravity.START | Gravity.CENTER_VERTICAL);
        packView.setTypeface(null, Typeface.BOLD);
        heroCard.addView(packView, UiSupport.matchWrap());

        machineCodeView = UiSupport.makeLabel(
                this, "", 12, 0xe6ffffff, Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams infoParams = UiSupport.matchWrap();
        infoParams.topMargin = dp(6);
        heroCard.addView(machineCodeView, infoParams);

        addressView = UiSupport.makeLabel(
                this, "", 12, 0xd9ffffff, Gravity.START | Gravity.CENTER_VERTICAL);
        addressView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        addressView.setSingleLine(true);
        heroCard.addView(addressView, infoParams);
        root.addView(heroCard, UiSupport.matchWrap());

        actionsRow = new LinearLayout(this);
        actionsRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actionsParams = UiSupport.matchWrap();
        actionsParams.topMargin = dp(12);
        actionsParams.bottomMargin = dp(12);

        Button upload = actionButton("↑ 上传当前包", true, view -> uploadCurrentPack());
        Button sync = actionButton("↓ 同步到本地", false, view -> syncToCurrentPack());
        LinearLayout.LayoutParams leftBtn = new LinearLayout.LayoutParams(0, dp(46), 1f);
        leftBtn.rightMargin = dp(10);
        actionsRow.addView(upload, leftBtn);
        actionsRow.addView(sync, new LinearLayout.LayoutParams(0, dp(46), 1f));
        root.addView(actionsRow, actionsParams);

        LinearLayout listHeader = new LinearLayout(this);
        listHeader.setGravity(Gravity.CENTER_VERTICAL);
        listHeader.setPadding(dp(2), 0, dp(2), dp(8));
        listHeaderView = UiSupport.makeLabel(
                this, "云端图片", 13, UiSupport.secondaryTextColor(this),
                Gravity.START | Gravity.CENTER_VERTICAL);
        listHeaderView.setTypeface(null, Typeface.BOLD);
        listHeader.addView(listHeaderView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        selectAllButton = UiSupport.makeButton(this, "全选", "全选或取消全选云端图片",
                view -> toggleSelectAllRemote());
        selectAllButton.setTextSize(12);
        selectAllButton.setTextColor(UiSupport.primaryTextColor(this));
        selectAllButton.setBackground(UiSupport.roundedRipple(
                this, UiSupport.subtleFillColor(this), Color.TRANSPARENT, 0, dp(14)));
        listHeader.addView(selectAllButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)));
        root.addView(listHeader, UiSupport.matchWrap());

        imageList = new LinearLayout(this);
        imageList.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(imageList, UiSupport.matchWrap());
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        deleteButton = UiSupport.makeButton(
                this, "删除已选云端图片", "批量删除已选云端图片", view -> confirmDeleteSelected());
        deleteButton.setTextSize(14);
        deleteButton.setTypeface(null, Typeface.BOLD);
        deleteButton.setTextColor(UiSupport.dangerTextColor(this));
        deleteButton.setBackground(UiSupport.roundedRipple(
                this, UiSupport.dangerSurfaceColor(this), Color.TRANSPARENT, 0, dp(12)));
        LinearLayout.LayoutParams deleteParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        deleteParams.topMargin = dp(8);
        root.addView(deleteButton, deleteParams);

        statusView = UiSupport.makeLabel(
                this, "正在读取云端…", 12, UiSupport.secondaryTextColor(this),
                Gravity.START | Gravity.CENTER_VERTICAL);
        statusView.setSingleLine(true);
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        root.addView(statusView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(30)));

        updateHeader();
        return page;
    }

    private Button actionButton(String text, boolean primary, View.OnClickListener listener) {
        Button button = UiSupport.makeButton(this, text, text, listener);
        button.setTextSize(14);
        button.setSingleLine(true);
        button.setTypeface(null, Typeface.BOLD);
        button.setElevation(dp(1));
        if (primary) {
            button.setTextColor(Color.WHITE);
            button.setBackground(UiSupport.gradientRipple(
                    this, UiSupport.accentColor(this), UiSupport.accentEndColor(this), dp(12)));
        } else {
            button.setTextColor(UiSupport.selectedTextColor(this));
            button.setBackground(UiSupport.roundedRipple(
                    this, UiSupport.cardColor(this), UiSupport.selectedBorderColor(this),
                    Math.max(1, dp(1)), dp(12)));
        }
        return button;
    }

    private void toggleSelectAllRemote() {
        if (imageChecks.isEmpty()) {
            return;
        }
        boolean allChecked = true;
        for (CheckBox box : imageChecks) {
            if (!box.isChecked()) {
                allChecked = false;
                break;
            }
        }
        boolean target = !allChecked;
        for (CheckBox box : imageChecks) {
            box.setChecked(target);
        }
    }

    private void updateHeader() {
        machineCodeView.setText("机器码：" + ImageHostingClient.getMachineCode(this));
        addressView.setText("服务地址：" + ImageHostingClient.getConfiguredBaseUrl(this));
        try {
            EmojiCatalog catalog = EmojiFileStore.getCatalog(this);
            EmojiSelectionStore.Selection selection = EmojiSelectionStore.resolve(this, catalog);
            EmojiCatalog.Pack pack = selection.getPack();
            packView.setText(pack == null
                    ? "当前同步包：未选择"
                    : "当前同步包：" + pack.getName() + "（" + pack.getItems().size() + " 张）");
        } catch (Exception exception) {
            UiSupport.logFailure(Log.WARN, UiSupport.TAG_CATALOG, "updateCloudHeader", exception, null);
            packView.setText("当前同步包：读取失败");
        }
    }

    private void loadRemoteImages() {
        if (ImageHostingClient.getConfiguredBaseUrl(this).trim().isEmpty()) {
            setBusy(false, "请先配置云端地址");
            return;
        }
        setBusy(true, "正在读取云端图片…");
        executor.execute(() -> {
            try {
                ImageHostingClient client = new ImageHostingClient(
                        ImageHostingClient.getConfiguredBaseUrl(this));
                List<ImageHostingClient.RemoteImage> images = client.list(
                        ImageHostingClient.getMachineCode(this));
                runOnUiThread(() -> {
                    remoteImages = images;
                    renderImages();
                    setBusy(false, "云端共有 " + images.size() + " 张图片");
                });
            } catch (Exception exception) {
                runOnUiThread(() -> setFailure("listRemoteImages", exception));
            }
        });
    }

    private void renderImages() {
        imageList.removeAllViews();
        imageChecks.clear();
        listHeaderView.setText("云端图片（" + remoteImages.size() + "）");
        selectAllButton.setVisibility(remoteImages.isEmpty() ? View.GONE : View.VISIBLE);
        if (remoteImages.isEmpty()) {
            TextView empty = UiSupport.makeLabel(
                    this, "当前机器码没有云端图片", 14,
                    UiSupport.secondaryTextColor(this), Gravity.CENTER);
            empty.setPadding(dp(12), dp(32), dp(12), dp(32));
            imageList.addView(empty, UiSupport.matchWrap());
            return;
        }
        int radius = dp(12);
        int border = Math.max(1, dp(1));
        for (ImageHostingClient.RemoteImage image : remoteImages) {
            CheckBox check = new CheckBox(this);
            check.setText(image.getFileName() + "  ·  " + formatBytes(image.getSize()));
            check.setTextSize(13);
            check.setTextColor(UiSupport.primaryTextColor(this));
            check.setContentDescription("选择云端图片 " + image.getFileName());
            check.setPadding(dp(10), dp(4), dp(12), dp(4));
            check.setBackground(UiSupport.roundedRect(
                    UiSupport.cardColor(this), UiSupport.dividerColor(this), border, radius));
            imageChecks.add(check);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
            params.bottomMargin = dp(8);
            imageList.addView(check, params);
        }
    }

    private void uploadCurrentPack() {
        EmojiCatalog.Pack pack = currentPack();
        if (pack == null) {
            UiSupport.toast(this, "当前没有可上传的表情包");
            return;
        }
        String baseUrl = ImageHostingClient.getConfiguredBaseUrl(this);
        if (baseUrl.trim().isEmpty()) {
            UiSupport.toast(this, "请先配置云端地址");
            return;
        }
        setBusy(true, "正在上传当前表情包…");
        executor.execute(() -> {
            int uploaded = 0;
            int failed = 0;
            try {
                ImageHostingClient client = new ImageHostingClient(baseUrl);
                String machineCode = ImageHostingClient.getMachineCode(this);
                for (EmojiCatalog.Item item : pack.getItems()) {
                    try {
                        LocalEmojiCatalogRepository.StoredEmoji stored =
                                EmojiFileStore.getStoredEmoji(this, item.getId());
                        client.upload(machineCode, stored.getFile(), item.getName(), item.getMimeType());
                        uploaded++;
                    } catch (Exception exception) {
                        UiSupport.logFailure(Log.WARN, UiSupport.TAG_CLOUD, "uploadItem",
                                exception, "itemId=" + item.getId());
                        failed++;
                    }
                }
                int finalUploaded = uploaded;
                int finalFailed = failed;
                runOnUiThread(() -> {
                    setBusy(false, "已上传 " + finalUploaded + " 张，失败 " + finalFailed + " 张");
                    loadRemoteImages();
                });
            } catch (Exception exception) {
                runOnUiThread(() -> setFailure("uploadPack", exception));
            }
        });
    }

    private void syncToCurrentPack() {
        EmojiCatalog.Pack pack = currentPack();
        if (pack == null) {
            UiSupport.toast(this, "当前没有可同步的表情包");
            return;
        }
        String baseUrl = ImageHostingClient.getConfiguredBaseUrl(this);
        if (baseUrl.trim().isEmpty()) {
            UiSupport.toast(this, "请先配置云端地址");
            return;
        }
        setBusy(true, "正在同步云端图片…");
        executor.execute(() -> {
            File directory = new File(getCacheDir(), "emoji-cloud-sync");
            int imported = 0;
            int duplicate = 0;
            try {
                if (!directory.exists() && !directory.mkdirs()) {
                    throw new IOException("无法创建云端同步目录");
                }
                ImageHostingClient client = new ImageHostingClient(baseUrl);
                List<ImageHostingClient.RemoteImage> images = client.list(
                        ImageHostingClient.getMachineCode(this));
                for (ImageHostingClient.RemoteImage image : images) {
                    File staged = File.createTempFile("remote-", ".image", directory);
                    try {
                        client.download(image, staged);
                        LocalEmojiCatalogRepository.ImportResult result =
                                EmojiFileStore.importFile(this, staged, image.getFileName(), pack.getId());
                        if (result.isDuplicate()) {
                            duplicate++;
                        } else {
                            imported++;
                        }
                    } finally {
                        staged.delete();
                    }
                }
                int finalImported = imported;
                int finalDuplicate = duplicate;
                runOnUiThread(() -> {
                    updateHeader();
                    setBusy(false, "已同步 " + finalImported + " 张，重复 " + finalDuplicate + " 张");
                });
            } catch (Exception exception) {
                runOnUiThread(() -> setFailure("syncToCurrentPack", exception));
            }
        });
    }

    private void confirmDeleteSelected() {
        List<ImageHostingClient.RemoteImage> selected = selectedImages();
        if (selected.isEmpty()) {
            UiSupport.toast(this, "请至少选择一张云端图片");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("批量删除云端图片")
                .setMessage("将删除当前机器码下的 " + selected.size()
                        + " 张云端图片，不影响本地表情包。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> deleteSelected(selected))
                .show();
    }

    private void deleteSelected(List<ImageHostingClient.RemoteImage> selected) {
        setBusy(true, "正在批量删除云端图片…");
        executor.execute(() -> {
            int deleted = 0;
            int failed = 0;
            try {
                ImageHostingClient client = new ImageHostingClient(
                        ImageHostingClient.getConfiguredBaseUrl(this));
                String machineCode = ImageHostingClient.getMachineCode(this);
                for (ImageHostingClient.RemoteImage image : selected) {
                    try {
                        client.delete(machineCode, image);
                        deleted++;
                    } catch (Exception exception) {
                        UiSupport.logFailure(Log.WARN, UiSupport.TAG_CLOUD, "deleteRemoteItem",
                                exception, null);
                        failed++;
                    }
                }
                int finalDeleted = deleted;
                int finalFailed = failed;
                runOnUiThread(() -> {
                    setBusy(false, "已删除 " + finalDeleted + " 张，失败 " + finalFailed + " 张");
                    loadRemoteImages();
                });
            } catch (Exception exception) {
                runOnUiThread(() -> setFailure("deleteSelected", exception));
            }
        });
    }

    private void showAddressDialog() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(ImageHostingClient.getConfiguredBaseUrl(this));
        input.setSelection(input.length());
        LinearLayout holder = new LinearLayout(this);
        holder.setPadding(dp(20), dp(8), dp(20), 0);
        holder.addView(input, UiSupport.matchWrap());
        new AlertDialog.Builder(this)
                .setTitle("修改云端地址")
                .setMessage("例如 https://your-project.vercel.app")
                .setView(holder)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (dialog, which) -> {
                    String value = input.getText().toString().trim();
                    try {
                        if (!value.isEmpty()) {
                            new ImageHostingClient(value);
                        }
                        ImageHostingClient.saveConfiguredBaseUrl(this, value);
                        updateHeader();
                        loadRemoteImages();
                    } catch (IllegalArgumentException exception) {
                        UiSupport.toast(this, exception.getMessage());
                    }
                })
                .show();
    }

    @Nullable
    private EmojiCatalog.Pack currentPack() {
        try {
            return EmojiSelectionStore.resolve(this, EmojiFileStore.getCatalog(this)).getPack();
        } catch (Exception exception) {
            UiSupport.logFailure(Log.WARN, UiSupport.TAG_CATALOG, "resolveCurrentPack", exception, null);
            return null;
        }
    }

    private List<ImageHostingClient.RemoteImage> selectedImages() {
        List<ImageHostingClient.RemoteImage> selected = new ArrayList<>();
        for (int index = 0; index < imageChecks.size(); index++) {
            if (imageChecks.get(index).isChecked()) {
                selected.add(remoteImages.get(index));
            }
        }
        return selected;
    }

    private void setBusy(boolean value, String message) {
        deleteButton.setEnabled(!value);
        selectAllButton.setEnabled(!value);
        imageList.setEnabled(!value);
        UiSupport.setChildrenEnabled(actionsRow, !value);
        if (message != null) {
            statusView.setText(message);
        }
    }

    private void setFailure(String operation, Exception exception) {
        UiSupport.logFailure(Log.ERROR, UiSupport.TAG_CLOUD, operation, exception, null);
        setBusy(false, "云端操作失败：" + UiSupport.readableMessage(exception));
    }

    private int dp(int value) {
        return UiSupport.dp(this, value);
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024f);
        }
        return String.format(Locale.US, "%.1f MB", bytes / (1024f * 1024f));
    }
}
