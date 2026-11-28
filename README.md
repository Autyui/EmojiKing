# EmojiKing

EmojiKing 是一款面向 Android 的本地表情图库和中文输入法。它让用户在手机本地整理表情包，并在聊天应用中快速发送图片或输入中文。

## v1.1.0 安装与使用

EmojiKing 支持 Android 5.0 及以上系统，正式签名 APK 通过 [GitHub Releases](https://github.com/Autyui/EmojiKing/releases) 分发。首次使用时，在系统输入法设置中启用 EmojiKing，再切换到该键盘。

**从 v1.0.0 迁移：** v1.1.0 更换了发布签名，Android 会拒绝直接覆盖安装。卸载旧版会清除应用私有图库、分类、备注和个人选词。请先确认要保留的图片在系统相册或其他位置有副本，再卸载旧版并安装 [v1.1.0 APK](https://github.com/Autyui/EmojiKing/releases/download/v1.1.0/EmojiKing-v1.1.0.apk)。

输入 `woshishi` 可以整句选“我试试”，也可以先输入 `wo` 选“我”，再点联想词“试试”。键盘左侧的正脸头像可打开表情包，点 `ABC` 返回打字。

遇到词库里没有的名字，可以在同一次输入中逐字选。比如输入 `xier`，先看到整词“希尔”。展开候选，点 `xi` 找到“希”，此时还剩 `er`，再选“儿”就会上屏“希儿”。选错首字可以按退格重选。下次输入 `xier`，就能直接选“希儿”。

## 当前功能

- 在目标表情包点“+ 导入图片”，可从手机相册多选，或从“QQ 图片”（`Pictures/QQ`）、“相机照片”（`DCIM/Camera`）选图。保存位置不同时可点“浏览文件”。“导入整个文件夹”由系统单独确认目录。支持 PNG、JPEG、WebP 和 GIF。
- 创建多个图库和表情包，同一表情包可以加入多个图库。
- 重命名、删除图库和表情包；在单个类中多选删除表情。
- 为表情添加备注，查看图片详情并支持放大、缩小。
- 删除只影响应用内记录和托管副本，不会删除手机相册中的源文件。
- 中文支持全拼、简拼和按音节混拼。例如输入 `nhao` 可选“你好”，输入 `womenjt` 可选“我们今天”。键盘也支持英文直输和长按退格连续删除。
- 组句结合词频和常用搭配。同一输入下，最近选择优先。上屏后可点联想词继续输入，空格键仍输入空格。键盘在本机分别保留最近 256 组选词（含逐字组成的新词）和 256 对相邻选词。候选栏显示前 15 项，展开可查看全部候选。
- 支持标准图片提交；目标应用不支持时自动降级为图片分享。
- 支持从系统相册选择键盘背景，图片保存在应用私有目录。

## 后续更新

1. 增加更多联想词、短语和上下文候选，继续优化候选排序和响应速度。
2. 增加九宫格、双拼等输入方式。
3. 优化表情包使用体验，加入最近使用、收藏、搜索、排序和更快捷的发送流程。
4. 完善图库与表情包的批量管理、跨图库选择和备注数据联动。
5. 保留 GitHub 图床和云端同步接口，后续再实现正式服务、鉴权和数据同步；本地功能不依赖云端。
6. 持续扩大主流聊天应用、Android 版本和横竖屏场景的兼容性验证。

## 隐私与数据

拼音词库随应用离线提供，包含 AOSP PinyinIME 的 65,105 条带读音和词频的记录，以及 12 条日常聊天补充词。个人选词记录保存在应用私有偏好中，排除系统备份与设备迁移。密码框和明确要求关闭个性化学习的编辑器会跳过选词记录。[词库上游](https://android.googlesource.com/platform/packages/inputmethods/PinyinIME/+/refs/heads/main/jni/data/rawdict_utf16_65105_freq.txt) · [随包许可声明](app/src/main/assets/pinyin-NOTICE.txt)

图片默认保存在应用私有目录。导入、整理、删除和发送均不会主动删除手机相册源文件。云端功能为可选接口，正式版本不内置个人账号、密钥或 GitHub 凭据。

## 构建

项目使用 Android Gradle Plugin 7.3.1 和 JDK 11：

```powershell
$env:JAVA_HOME = 'E:\Tools\android\jre'
.\gradlew.bat :app:assembleDebug
```

生成 release 构建后，使用 v1.1.0 的发布密钥签名。用 Android SDK 的 `apksigner verify --print-certs` 核对发布证书 SHA-256 指纹 `23a6c860b644466f261c7930fe50ae055828f5f474a72cdc49a05fc563a57498`。

```powershell
.\gradlew.bat :app:assembleRelease
```
