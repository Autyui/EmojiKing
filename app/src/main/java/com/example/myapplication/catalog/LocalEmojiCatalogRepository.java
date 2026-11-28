package com.example.myapplication.catalog;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** 负责目录清单和 images的读写、缓存、校验和事务性更新。*/
// 类作用：定义 LocalEmojiCatalogRepository，承载所在模块的主要职责。
public final class LocalEmojiCatalogRepository {
    public static final String DEFAULT_GALLERY_ID = "gallery-local";
    public static final String DEFAULT_PACK_ID = "pack-default";
    public static final String DEFAULT_ITEM_ID = "emoji-default";

    private static final String DEFAULT_ITEM_NAME = "默认表情";
    private static final String LIBRARY_DIRECTORY = "emoji-library";
    private static final String CATALOG_FILE = "catalog.json";

    private final File libraryDirectory;
    private final File imagesDirectory;
    private final EmojiCatalogJsonCodec codec;
    private final AtomicTextFile catalogFile;
    private EmojiCatalog cachedCatalog;

// 方法作用：初始化 LocalEmojiCatalogRepository 对象并建立其运行所需状态。
    public LocalEmojiCatalogRepository(File applicationFilesDirectory) {
        this(new File(applicationFilesDirectory, LIBRARY_DIRECTORY),
                new EmojiCatalogJsonCodec(), null);
    }

    LocalEmojiCatalogRepository(
            File libraryDirectory,
            EmojiCatalogJsonCodec codec,
            AtomicTextFile catalogFile) {
        this.libraryDirectory = libraryDirectory;
        this.imagesDirectory = new File(libraryDirectory, "images");
        this.codec = codec;
        this.catalogFile = catalogFile == null
                ? new AtomicTextFile(new File(libraryDirectory, CATALOG_FILE))
                : catalogFile;
    }

// 方法作用：从文件、网络或内存加载数据（loadDefaultEmoji）。
    public synchronized StoredEmoji loadDefaultEmoji(
            File legacyImage,
            String legacyMimeType) throws IOException {
        EmojiCatalog catalog = loadCatalogOrNull();
        if (catalog == null) {
            catalog = migrateLegacyImage(legacyImage, legacyMimeType);
        }
        EmojiCatalog.Item item = findCurrentItem(catalog);
        return new StoredEmoji(item, resolveImageFile(item));
    }

// 方法作用：替换已有图片或目录记录并保持索引一致（replaceDefaultEmoji）。
    public synchronized StoredEmoji replaceDefaultEmoji(File source, String mimeType)
            throws IOException {
        return replaceDefaultEmoji(source, source == null ? null : source.getName(), mimeType);
    }

// 方法作用：替换已有图片或目录记录并保持索引一致（replaceDefaultEmoji）。
    public synchronized StoredEmoji replaceDefaultEmoji(
            File source,
            String displayName,
            String mimeType) throws IOException {
        EmojiCatalog current = loadCatalogOrNull();
        if (current == null) {
            EmojiCatalog migrated = migrateLegacyImage(source, mimeType);
            EmojiCatalog.Item item = findCurrentItem(migrated);
            return new StoredEmoji(item, resolveImageFile(item));
        }
        EmojiCatalog.Item previousItem = findCurrentItem(current);
        File previousFile = resolveImageFile(previousItem);
        String packId = findPackId(current, previousItem.getId());
        ManagedImage replacement = copyManagedImage(
                source, mimeType, packId, previousItem.getId());
        EmojiCatalog.Item replacementItem = new EmojiCatalog.Item(
                previousItem.getId(),
                normalizeDisplayName(displayName),
                previousItem.getNote(),
                mimeType,
                replacement.relativePath,
                previousItem.getSortOrder());
        commitWithNewFile(
                EmojiCatalogEditor.replaceItem(current, previousItem.getId(), replacementItem),
                replacement.file);
        deleteQuietly(previousFile);
        return new StoredEmoji(replacementItem, replacement.file);
    }

// 方法作用：校验并导入外部数据（importEmoji）。
    public synchronized ImportResult importEmoji(
            String packId,
            File source,
            String displayName,
            String mimeType) throws IOException {
        EmojiCatalog current = requireCatalog();
        EmojiCatalog.Pack pack = requirePack(current, packId);
        validateSource(source, mimeType);
        String digest = sha256(source);
        StoredEmoji duplicate = findByDigest(pack, digest);
        if (duplicate != null) {
            return ImportResult.duplicate(duplicate);
        }

        EmojiCatalog.Item placeholder = findReplaceablePlaceholder(current, packId);
        String itemId = placeholder == null
                ? "emoji-" + UUID.randomUUID()
                : placeholder.getId();
        ManagedImage managed = copyManagedImage(source, mimeType, packId, itemId);
        EmojiCatalog.Item item = new EmojiCatalog.Item(
                itemId,
                normalizeDisplayName(displayName),
                "",
                mimeType,
                managed.relativePath,
                placeholder == null ? nextItemOrder(pack) : placeholder.getSortOrder());
        EmojiCatalog updated = placeholder == null
                ? EmojiCatalogEditor.addItem(current, packId, item)
                : EmojiCatalogEditor.replaceItem(current, placeholder.getId(), item);
        File replacedFile = placeholder == null ? null : resolveImageFile(placeholder);
        commitWithNewFile(updated, managed.file);
        deleteQuietly(replacedFile);
        return ImportResult.imported(new StoredEmoji(item, managed.file));
    }

// 方法作用：创建并返回新的业务对象或界面对象（createGallery）。
    public synchronized EmojiCatalog.Gallery createGallery(String name) throws IOException {
        EmojiCatalog current = requireCatalog();
        EmojiCatalog.Gallery gallery = new EmojiCatalog.Gallery(
                "gallery-" + UUID.randomUUID(),
                name,
                nextGalleryOrder(current),
                Collections.emptyList());
        writeCatalog(EmojiCatalogEditor.addGallery(current, gallery));
        return gallery;
    }

// 方法作用：修改目标图库或表情包的名称并保存变更（renameGallery）。
    public synchronized void renameGallery(String galleryId, String name) throws IOException {
        EmojiCatalog current = requireCatalog();
        writeCatalog(EmojiCatalogEditor.renameGallery(current, galleryId, name));
    }

    /** 将来源移到目标原来的位置；按 ID 在最新清单上完成一次写入。 */
    public synchronized void reorder(EmojiCatalog.Level level, String parentId, String fromId, String toId)
            throws IOException {
        if (fromId.equals(toId)) return;
        EmojiCatalog current = requireCatalog();
        List<EmojiCatalog.Gallery> galleries = new ArrayList<>(current.getGalleries());
        List<EmojiCatalog.Pack> packs = new ArrayList<>(current.getPacks());
        switch (level) {
            case GALLERY:
                move(galleries, requireGallery(current, fromId), requireGallery(current, toId));
                for (int i = 0; i < galleries.size(); i++) {
                    EmojiCatalog.Gallery g = galleries.get(i);
                    galleries.set(i, new EmojiCatalog.Gallery(g.getId(), g.getName(), i, g.getPackIds()));
                }
                break;
            case PACK:
                EmojiCatalog.Gallery gallery = requireGallery(current, parentId);
                List<String> ids = new ArrayList<>(gallery.getPackIds());
                move(ids, fromId, toId);
                galleries.set(galleries.indexOf(gallery), new EmojiCatalog.Gallery(
                        parentId, gallery.getName(), gallery.getSortOrder(), ids));
                break;
            case ITEM:
                EmojiCatalog.Pack pack = requirePack(current, parentId);
                List<EmojiCatalog.Item> items = new ArrayList<>(pack.getItems());
                move(items, requireItem(current, fromId), requireItem(current, toId));
                for (int i = 0; i < items.size(); i++) {
                    EmojiCatalog.Item item = items.get(i);
                    items.set(i, new EmojiCatalog.Item(item.getId(), item.getName(), item.getNote(),
                            item.getMimeType(), item.getRelativePath(), i));
                }
                packs.set(packs.indexOf(pack), new EmojiCatalog.Pack(parentId, pack.getName(), pack.getSortOrder(), items));
                break;
        }
        writeCatalog(new EmojiCatalog(current.getVersion(), galleries, packs));
    }

    private static <T> void move(List<T> list, T from, T to) throws IOException {
        int index = list.indexOf(to);
        if (index < 0 || !list.remove(from)) throw new IOException("排序对象已不在当前列表");
        list.add(index, from);
    }

// 方法作用：删除目标数据并清理相关引用或临时文件（deleteGallery）。
    public synchronized void deleteGallery(String galleryId) throws IOException {
        EmojiCatalog current = requireCatalog();
        if (current.getGalleries().size() <= 1) {
            throw new IOException("At least one gallery must remain");
        }
        writeCatalog(EmojiCatalogEditor.removeGallery(current, galleryId));
    }

// 方法作用：创建并返回新的业务对象或界面对象（createPack）。
    public synchronized EmojiCatalog.Pack createPack(String galleryId, String name)
            throws IOException {
        return createPacks(
                Collections.singletonList(galleryId),
                Collections.singletonList(name)).get(0);
    }

// 方法作用：创建并返回新的业务对象或界面对象（createPacks）。
    public synchronized List<EmojiCatalog.Pack> createPacks(
            List<String> galleryIds,
            List<String> names) throws IOException {
        EmojiCatalog updated = requireCatalog();
        List<String> targets = uniqueRequiredIds(galleryIds, "target gallery");
        for (String galleryId : targets) {
            requireGallery(updated, galleryId);
        }
        List<String> normalizedNames = normalizeNames(names);
        List<EmojiCatalog.Pack> created = new ArrayList<>();
        int order = nextPackOrder(updated);
        for (String name : normalizedNames) {
            EmojiCatalog.Pack pack = new EmojiCatalog.Pack(
                    "pack-" + UUID.randomUUID(),
                    name,
                    order++,
                    Collections.emptyList());
            updated = EmojiCatalogEditor.addPack(updated, pack, targets);
            created.add(pack);
        }
        writeCatalog(updated);
        return Collections.unmodifiableList(created);
    }

// 方法作用：建立图库与表情包之间的关联并校验引用（linkPacksToGallery）。
    public synchronized void linkPacksToGallery(
            String galleryId,
            List<String> packIds) throws IOException {
        EmojiCatalog updated = requireCatalog();
        requireGallery(updated, galleryId);
        for (String packId : uniqueRequiredIds(packIds, "emoji pack")) {
            requirePack(updated, packId);
            updated = EmojiCatalogEditor.linkPack(
                    updated,
                    packId,
                    Collections.singletonList(galleryId));
        }
        writeCatalog(updated);
    }

// 方法作用：解除图库与表情包之间的关联并保存变更（unlinkPackFromGallery）。
    public synchronized void unlinkPackFromGallery(String galleryId, String packId)
            throws IOException {
        unlinkPacksFromGallery(galleryId, Collections.singletonList(packId));
    }

// 方法作用：解除图库与表情包之间的关联并保存变更（unlinkPacksFromGallery）。
    public synchronized void unlinkPacksFromGallery(
            String galleryId, List<String> packIds) throws IOException {
        EmojiCatalog current = requireCatalog();
        requireGallery(current, galleryId);
        EmojiCatalog updated = current;
        for (String packId : uniqueRequiredIds(packIds, "emoji pack")) {
            requirePack(updated, packId);
            updated = EmojiCatalogEditor.unlinkPack(updated, galleryId, packId);
        }
        writeCatalog(updated);
    }

// 方法作用：修改目标图库或表情包的名称并保存变更（renamePack）。
    public synchronized void renamePack(String packId, String name) throws IOException {
        EmojiCatalog current = requireCatalog();
        writeCatalog(EmojiCatalogEditor.renamePack(current, packId, name));
    }

// 方法作用：删除目标数据并清理相关引用或临时文件（deletePack）。
    public synchronized void deletePack(String packId) throws IOException {
        if (DEFAULT_PACK_ID.equals(packId)) {
            throw new IOException("The default emoji pack cannot be deleted");
        }
        EmojiCatalog current = requireCatalog();
        EmojiCatalog.Pack pack = requirePack(current, packId);
        if (countItems(current) - pack.getItems().size() <= 0) {
            throw new IOException("At least one emoji must remain in the catalog");
        }
        EmojiCatalog updated = EmojiCatalogEditor.removePack(current, packId);
        List<StagedFile> staged = stageFiles(pack.getItems());
        try {
            writeCatalog(updated);
        } catch (IOException exception) {
            restoreStaged(staged, exception);
            throw exception;
        }
        discardStaged(staged);
    }

// 方法作用：重新计算并刷新当前显示或缓存状态（updateItemNote）。
    public synchronized void updateItemNote(String itemId, String note) throws IOException {
        EmojiCatalog current = requireCatalog();
        EmojiCatalog.Item item = requireItem(current, itemId);
        EmojiCatalog.Item updatedItem = new EmojiCatalog.Item(
                item.getId(), item.getName(), note, item.getMimeType(),
                item.getRelativePath(), item.getSortOrder());
        writeCatalog(EmojiCatalogEditor.replaceItem(current, itemId, updatedItem));
    }

// 方法作用：删除目标数据并清理相关引用或临时文件（deleteItem）。
    public synchronized void deleteItem(String itemId) throws IOException {
        EmojiCatalog current = requireCatalog();
        if (countItems(current) <= 1) {
            throw new IOException("At least one emoji must remain in the catalog");
        }
        EmojiCatalog.Item item = requireItem(current, itemId);
        EmojiCatalog updated = EmojiCatalogEditor.removeItem(current, itemId);
        StagedFile staged = stageFile(resolveImageFile(item));
        try {
            writeCatalog(updated);
        } catch (IOException exception) {
            restoreStaged(Collections.singletonList(staged), exception);
            throw exception;
        }
        discardStaged(Collections.singletonList(staged));
    }

// 方法作用：删除目标数据并清理相关引用或临时文件（deleteItems）。
    public synchronized void deleteItems(String packId, List<String> itemIds) throws IOException {
        EmojiCatalog current = requireCatalog();
        EmojiCatalog.Pack pack = requirePack(current, packId);
        List<String> ids = uniqueRequiredIds(itemIds, "emoji");
        List<EmojiCatalog.Item> selectedItems = new ArrayList<>();
        for (String itemId : ids) {
            EmojiCatalog.Item selected = null;
            for (EmojiCatalog.Item item : pack.getItems()) {
                if (itemId.equals(item.getId())) {
                    selected = item;
                    break;
                }
            }
            if (selected == null) {
                throw new IOException("Emoji does not exist in the selected emoji pack: " + itemId);
            }
            selectedItems.add(selected);
        }
        if (countItems(current) - selectedItems.size() <= 0) {
            throw new IOException("At least one emoji must remain in the catalog");
        }

        EmojiCatalog updated = EmojiCatalogEditor.removeItems(current, packId, ids);
        List<StagedFile> staged = stageFiles(selectedItems);
        try {
            writeCatalog(updated);
        } catch (IOException exception) {
            restoreStaged(staged, exception);
            throw exception;
        }
        discardStaged(staged);
    }

// 方法作用：从文件、网络或内存加载数据（loadCatalog）。
    public synchronized EmojiCatalog loadCatalog() throws IOException {
        return requireCatalog();
    }

// 方法作用：读取并返回持久化或运行时状态（getStoredEmoji）。
    public synchronized StoredEmoji getStoredEmoji(String itemId) throws IOException {
        EmojiCatalog.Item item = requireItem(requireCatalog(), itemId);
        return new StoredEmoji(item, resolveImageFile(item));
    }

// 方法作用：处理 resolveImageFile 对应的输入并返回或更新相关结果（resolveImageFile）。
    public File resolveImageFile(EmojiCatalog.Item item) throws IOException {
        File libraryRoot = libraryDirectory.getCanonicalFile();
        File imageRoot = imagesDirectory.getCanonicalFile();
        File resolved = new File(libraryRoot, item.getRelativePath()).getCanonicalFile();
        String imagePrefix = imageRoot.getPath() + File.separator;
        if (!resolved.getPath().startsWith(imagePrefix)) {
            throw new IOException("Emoji image path escapes the library");
        }
        if (!resolved.isFile()) {
            throw new IOException("Emoji image is missing");
        }
        return resolved;
    }

// 方法作用：校验前置条件并在不满足时报告明确错误（requireCatalog）。
    private EmojiCatalog requireCatalog() throws IOException {
        EmojiCatalog catalog = loadCatalogOrNull();
        if (catalog == null) {
            throw new IOException("Emoji catalog has not been initialized");
        }
        return catalog;
    }

// 方法作用：从文件、网络或内存加载数据（loadCatalogOrNull）。
    private EmojiCatalog loadCatalogOrNull() throws IOException {
        if (cachedCatalog != null) {
            return cachedCatalog;
        }
        String json = catalogFile.readOrNull();
        if (json == null) {
            return null;
        }
        EmojiCatalog catalog = codec.decode(json);
        validateCatalogFiles(catalog);
        cachedCatalog = catalog;
        return cachedCatalog;
    }

// 方法作用：把旧版本数据迁移到当前目录和清单格式（migrateLegacyImage）。
    private EmojiCatalog migrateLegacyImage(File legacyImage, String mimeType) throws IOException {
        validateSource(legacyImage, mimeType);
        ManagedImage managed = copyManagedImage(
                legacyImage, mimeType, DEFAULT_PACK_ID, DEFAULT_ITEM_ID);
        EmojiCatalog.Item item = new EmojiCatalog.Item(
                DEFAULT_ITEM_ID, DEFAULT_ITEM_NAME, "", mimeType, managed.relativePath, 0);
        EmojiCatalog.Pack pack = new EmojiCatalog.Pack(
                DEFAULT_PACK_ID, "默认表情包", 0, Collections.singletonList(item));
        EmojiCatalog.Gallery gallery = new EmojiCatalog.Gallery(
                DEFAULT_GALLERY_ID,
                "本地图库",
                0,
                Collections.singletonList(DEFAULT_PACK_ID));
        EmojiCatalog catalog = new EmojiCatalog(
                EmojiCatalog.CURRENT_VERSION,
                Collections.singletonList(gallery),
                Collections.singletonList(pack));
        commitWithNewFile(catalog, managed.file);
        return catalog;
    }

// 方法作用：把文本或富内容提交到当前输入连接（commitWithNewFile）。
    private void commitWithNewFile(EmojiCatalog catalog, File newFile) throws IOException {
        try {
            writeCatalog(catalog);
        } catch (IOException exception) {
            deleteQuietly(newFile);
            throw exception;
        }
    }

// 方法作用：将对象转换后写入目标存储（writeCatalog）。
    private void writeCatalog(EmojiCatalog catalog) throws IOException {
        catalogFile.write(codec.encode(catalog));
        cachedCatalog = catalog;
    }

// 方法作用：在受控范围内复制输入数据（copyManagedImage）。
    private ManagedImage copyManagedImage(
            File source,
            String mimeType,
            String packId,
            String itemId) throws IOException {
        validateSource(source, mimeType);
        File destinationDirectory = new File(imagesDirectory, "packs" + File.separator + packId);
        if (!destinationDirectory.exists() && !destinationDirectory.mkdirs()) {
            throw new IOException("Cannot create the managed image directory");
        }
        String fileName = itemId + "-" + UUID.randomUUID() + "." + extensionForMime(mimeType);
        File destination = new File(destinationDirectory, fileName);
        File temporary = File.createTempFile("import-", ".tmp", destinationDirectory);
        try {
            copyFile(source, temporary);
            // 先写入同目录临时文件，再原子改名，避免目录中出现半写入图片。
            if (!temporary.renameTo(destination)) {
                throw new IOException("Cannot activate the managed image");
            }
        } catch (IOException exception) {
            deleteQuietly(temporary);
            deleteQuietly(destination);
            throw exception;
        }
        try {
            return new ManagedImage(destination, toRelativePath(destination));
        } catch (IOException exception) {
            deleteQuietly(destination);
            throw exception;
        }
    }

// 方法作用：在受控范围内复制输入数据（copyFile）。
    private static void copyFile(File source, File destination) throws IOException {
        try (FileInputStream input = new FileInputStream(source);
             FileOutputStream output = new FileOutputStream(destination)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            output.flush();
            output.getFD().sync();
        }
    }

// 方法作用：校验前置条件并在不满足时报告明确错误（validateSource）。
    private static void validateSource(File source, String mimeType) throws IOException {
        if (source == null || !source.isFile() || source.length() <= 0) {
            throw new IOException("Emoji source image is missing or empty");
        }
        if (mimeType == null || !mimeType.startsWith("image/") || mimeType.length() <= 6) {
            throw new IOException("Emoji source MIME type is invalid");
        }
        extensionForMime(mimeType);
    }

// 方法作用：处理 extensionForMime 对应的输入并返回或更新相关结果（extensionForMime）。
    private static String extensionForMime(String mimeType) throws IOException {
        String normalized = mimeType.toLowerCase(Locale.US);
        if ("image/png".equals(normalized)) {
            return "png";
        }
        if ("image/jpeg".equals(normalized)) {
            return "jpg";
        }
        if ("image/webp".equals(normalized)) {
            return "webp";
        }
        if ("image/gif".equals(normalized)) {
            return "gif";
        }
        throw new IOException("Unsupported emoji image MIME type: " + mimeType);
    }

// 方法作用：在相关数据表示之间进行转换（toRelativePath）。
    private String toRelativePath(File file) throws IOException {
        String root = libraryDirectory.getCanonicalPath() + File.separator;
        String path = file.getCanonicalPath();
        if (!path.startsWith(root)) {
            throw new IOException("Managed image is outside the library");
        }
        return path.substring(root.length()).replace(File.separatorChar, '/');
    }

// 方法作用：根据输入条件查询并返回匹配结果（findByDigest）。
    private StoredEmoji findByDigest(EmojiCatalog.Pack pack, String digest) throws IOException {
        for (EmojiCatalog.Item item : pack.getItems()) {
            File file = resolveImageFile(item);
            if (digest.equals(sha256(file))) {
                return new StoredEmoji(item, file);
            }
        }
        return null;
    }

// 方法作用：计算文件内容的 SHA-256 摘要用于去重（sha256）。
    private static String sha256(File file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        StringBuilder result = new StringBuilder(64);
        for (byte value : digest.digest()) {
            result.append(String.format(Locale.US, "%02x", value & 0xff));
        }
        return result.toString();
    }

// 方法作用：根据输入条件查询并返回匹配结果（findReplaceablePlaceholder）。
    private static EmojiCatalog.Item findReplaceablePlaceholder(
            EmojiCatalog catalog,
            String packId) {
        if (!DEFAULT_PACK_ID.equals(packId) || countItems(catalog) != 1) {
            return null;
        }
        EmojiCatalog.Item item = findItemOrNull(catalog, DEFAULT_ITEM_ID);
        return item != null && DEFAULT_ITEM_NAME.equals(item.getName()) ? item : null;
    }

// 方法作用：根据输入条件查询并返回匹配结果（findCurrentItem）。
    private static EmojiCatalog.Item findCurrentItem(EmojiCatalog catalog) throws IOException {
        EmojiCatalog.Item first = null;
        for (EmojiCatalog.Pack pack : catalog.getPacks()) {
            for (EmojiCatalog.Item item : pack.getItems()) {
                if (first == null) {
                    first = item;
                }
                if (DEFAULT_ITEM_ID.equals(item.getId())) {
                    return item;
                }
            }
        }
        if (first == null) {
            throw new IOException("Emoji catalog contains no images");
        }
        return first;
    }

// 方法作用：根据输入条件查询并返回匹配结果（findPackId）。
    private static String findPackId(EmojiCatalog catalog, String itemId) throws IOException {
        for (EmojiCatalog.Pack pack : catalog.getPacks()) {
            for (EmojiCatalog.Item item : pack.getItems()) {
                if (itemId.equals(item.getId())) {
                    return pack.getId();
                }
            }
        }
        throw new IOException("Emoji does not belong to a pack");
    }

// 方法作用：校验前置条件并在不满足时报告明确错误（validateCatalogFiles）。
    private void validateCatalogFiles(EmojiCatalog catalog) throws IOException {
        for (EmojiCatalog.Pack pack : catalog.getPacks()) {
            for (EmojiCatalog.Item item : pack.getItems()) {
                resolveImageFile(item);
            }
        }
    }

// 方法作用：把待删除文件移动到可恢复的暂存位置（stageFiles）。
    private List<StagedFile> stageFiles(List<EmojiCatalog.Item> items) throws IOException {
        List<StagedFile> staged = new ArrayList<>();
        try {
            for (EmojiCatalog.Item item : items) {
                staged.add(stageFile(resolveImageFile(item)));
            }
            return staged;
        } catch (IOException exception) {
            restoreStaged(staged, exception);
            throw exception;
        }
    }

// 方法作用：把待删除文件移动到可恢复的暂存位置（stageFile）。
    private StagedFile stageFile(File original) throws IOException {
        File trash = new File(libraryDirectory, ".trash");
        if (!trash.exists() && !trash.mkdirs()) {
            throw new IOException("Cannot create deletion staging directory");
        }
        File staged = new File(trash, UUID.randomUUID() + ".deleted");
        if (!original.renameTo(staged)) {
            throw new IOException("Cannot stage emoji image for deletion");
        }
        return new StagedFile(original, staged);
    }

// 方法作用：从暂存位置恢复文件并保留异常上下文（restoreStaged）。
    private static void restoreStaged(List<StagedFile> staged, IOException originalFailure)
            throws IOException {
        for (int index = staged.size() - 1; index >= 0; index--) {
            StagedFile file = staged.get(index);
            File parent = file.original.getParentFile();
            if ((!parent.exists() && !parent.mkdirs()) || !file.staged.renameTo(file.original)) {
                throw new IOException(
                        "Catalog update failed and a deleted image could not be restored",
                        originalFailure);
            }
        }
    }

// 方法作用：清理已完成操作留下的暂存文件（discardStaged）。
    private static void discardStaged(List<StagedFile> staged) {
        for (StagedFile file : staged) {
            deleteQuietly(file.staged);
        }
    }

// 方法作用：校验前置条件并在不满足时报告明确错误（requireGallery）。
    private static EmojiCatalog.Gallery requireGallery(
            EmojiCatalog catalog,
            String galleryId) throws IOException {
        for (EmojiCatalog.Gallery gallery : catalog.getGalleries()) {
            if (galleryId.equals(gallery.getId())) {
                return gallery;
            }
        }
        throw new IOException("Gallery does not exist: " + galleryId);
    }

// 方法作用：校验前置条件并在不满足时报告明确错误（requirePack）。
    private static EmojiCatalog.Pack requirePack(EmojiCatalog catalog, String packId)
            throws IOException {
        EmojiCatalog.Pack pack = catalog.getPack(packId);
        if (pack == null) {
            throw new IOException("Emoji pack does not exist: " + packId);
        }
        return pack;
    }

// 方法作用：校验前置条件并在不满足时报告明确错误（requireItem）。
    private static EmojiCatalog.Item requireItem(EmojiCatalog catalog, String itemId)
            throws IOException {
        EmojiCatalog.Item item = findItemOrNull(catalog, itemId);
        if (item == null) {
            throw new IOException("Emoji does not exist: " + itemId);
        }
        return item;
    }

// 方法作用：根据输入条件查询并返回匹配结果（findItemOrNull）。
    private static EmojiCatalog.Item findItemOrNull(EmojiCatalog catalog, String itemId) {
        for (EmojiCatalog.Pack pack : catalog.getPacks()) {
            for (EmojiCatalog.Item item : pack.getItems()) {
                if (itemId.equals(item.getId())) {
                    return item;
                }
            }
        }
        return null;
    }

// 方法作用：统计当前集合中的元素数量（countItems）。
    private static int countItems(EmojiCatalog catalog) {
        int count = 0;
        for (EmojiCatalog.Pack pack : catalog.getPacks()) {
            count += pack.getItems().size();
        }
        return count;
    }

// 方法作用：计算下一个可用的排序序号（nextGalleryOrder）。
    private static int nextGalleryOrder(EmojiCatalog catalog) {
        int maximum = -1;
        for (EmojiCatalog.Gallery gallery : catalog.getGalleries()) {
            maximum = Math.max(maximum, gallery.getSortOrder());
        }
        return maximum + 1;
    }

// 方法作用：计算下一个可用的排序序号（nextPackOrder）。
    private static int nextPackOrder(EmojiCatalog catalog) {
        int maximum = -1;
        for (EmojiCatalog.Pack pack : catalog.getPacks()) {
            maximum = Math.max(maximum, pack.getSortOrder());
        }
        return maximum + 1;
    }

// 方法作用：计算下一个可用的排序序号（nextItemOrder）。
    private static int nextItemOrder(EmojiCatalog.Pack pack) {
        int maximum = -1;
        for (EmojiCatalog.Item item : pack.getItems()) {
            maximum = Math.max(maximum, item.getSortOrder());
        }
        return maximum + 1;
    }

// 方法作用：生成不会与已有记录冲突的标识符集合（uniqueRequiredIds）。
    private static List<String> uniqueRequiredIds(List<String> ids, String type)
            throws IOException {
        if (ids == null || ids.isEmpty()) {
            throw new IOException("At least one " + type + " is required");
        }
        List<String> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String id : ids) {
            if (id == null || id.trim().isEmpty()) {
                throw new IOException(type + " id is required");
            }
            if (seen.add(id)) {
                result.add(id);
            }
        }
        return result;
    }

// 方法作用：清理并规范化输入值（normalizeNames）。
    private static List<String> normalizeNames(List<String> names) throws IOException {
        if (names == null || names.isEmpty()) {
            throw new IOException("At least one emoji pack name is required");
        }
        List<String> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String name : names) {
            String normalized = normalizeDisplayName(name);
            if (seen.add(normalized)) {
                result.add(normalized);
            }
        }
        if (result.isEmpty()) {
            throw new IOException("At least one emoji pack name is required");
        }
        return result;
    }

// 方法作用：清理并规范化输入值（normalizeDisplayName）。
    private static String normalizeDisplayName(String name) throws IOException {
        if (name == null || name.trim().isEmpty()) {
            throw new IOException("Display name is required");
        }
        String normalized = name.trim();
        return normalized.length() > 160 ? normalized.substring(0, 160) : normalized;
    }

// 方法作用：删除目标数据并清理相关引用或临时文件（deleteQuietly）。
    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            file.delete();
        }
    }

// 类作用：定义 ManagedImage，承载所在模块的主要职责。
    private static final class ManagedImage {
        private final File file;
        private final String relativePath;

// 方法作用：初始化 ManagedImage 对象并建立其运行所需状态。
        private ManagedImage(File file, String relativePath) {
            this.file = file;
            this.relativePath = relativePath;
        }
    }

// 类作用：定义 StagedFile，承载所在模块的主要职责。
    private static final class StagedFile {
        private final File original;
        private final File staged;

// 方法作用：初始化 StagedFile 对象并建立其运行所需状态。
        private StagedFile(File original, File staged) {
            this.original = original;
            this.staged = staged;
        }
    }

// 类作用：定义 ImportResult，承载所在模块的主要职责。
    public static final class ImportResult {
        private final boolean duplicate;
        private final StoredEmoji emoji;

// 方法作用：初始化 ImportResult 对象并建立其运行所需状态。
        private ImportResult(boolean duplicate, StoredEmoji emoji) {
            this.duplicate = duplicate;
            this.emoji = emoji;
        }

// 方法作用：校验并导入外部数据（imported）。
        private static ImportResult imported(StoredEmoji emoji) {
            return new ImportResult(false, emoji);
        }

// 方法作用：判断输入是否与已有内容重复（duplicate）。
        private static ImportResult duplicate(StoredEmoji emoji) {
            return new ImportResult(true, emoji);
        }

// 方法作用：判断当前对象是否满足指定条件（isDuplicate）。
        public boolean isDuplicate() {
            return duplicate;
        }

// 方法作用：读取并返回持久化或运行时状态（getEmoji）。
        public StoredEmoji getEmoji() {
            return emoji;
        }
    }

// 类作用：定义 StoredEmoji，承载所在模块的主要职责。
    public static final class StoredEmoji {
        private final EmojiCatalog.Item item;
        private final File file;

// 方法作用：初始化 StoredEmoji 对象并建立其运行所需状态。
        private StoredEmoji(EmojiCatalog.Item item, File file) {
            this.item = item;
            this.file = file;
        }

// 方法作用：读取并返回持久化或运行时状态（getItem）。
        public EmojiCatalog.Item getItem() {
            return item;
        }

// 方法作用：读取并返回持久化或运行时状态（getFile）。
        public File getFile() {
            return file;
        }
    }
}
