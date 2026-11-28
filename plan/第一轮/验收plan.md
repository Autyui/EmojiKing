# 第一轮验收计划 · 导入诊断与重复校验

**通过。** 2026-11-28 在 Pixel 3a x86_64 只读模拟器（Android 16，API 36）上定向运行 `EmojiFileStoreInstrumentedTest`。最终 AndroidJUnitRunner 报告 2 项通过、0 项失败、0 项跳过。构建使用项目 Gradle Wrapper 和 Android Studio 随附 JDK 11。范围见[实施计划](plan.md)，断言见[设备测试](../../app/src/androidTest/java/com/example/myapplication/EmojiFileStoreInstrumentedTest.java)。

## 验收条件与实测

| 场景 | 通过条件 | 实测结果 |
| --- | --- | --- |
| 混合批次 | 同一 JPEG 的 URI 传两次，再传入坏图。成功项可读，失败提示可操作。 | 新增 1、重复 1、失败 1。最后新增项保留原 JPEG 的名和 MIME，托管字节与源文件一致。坏图提示重选可读取的图片。 |
| 文件入口 | 用同一源文件调用 `importFile`，检查返回条目、托管副本和源文件。 | 命中同包重复项，条目 ID 和托管文件的规范路径均相同。包内只有一个托管文件，源 JPEG 内容不变。跨图库引用和共享选择断言通过。 |
| 目录和授权 | 畸形 tree URI 归入输入无效，包装的授权异常归入授权不足。 | 目录入口抛出 `IOException` 子类并保留 `IllegalArgumentException` 原因。分类逻辑能识别 `IOException` 包装的 `SecurityException`，保留原因链。授权项验证的是异常归因。 |
| 日志 | 按本次运行的进程及测试起止时间过滤 `Import`。单项可跳过写 WARN，目录枚举中止写 ERROR。 | **WARN 1 条**，操作 `inspectImage`、原因“输入无效”，带测试包 ID。**ERROR 1 条**，操作 `listImageDocuments`、原因“输入无效”，类型链为 `ImportException/IllegalArgumentException`。两条均未包含文件名、路径、完整 URI 或原始异常消息。重复导入的故障日志为 0 条。 |
| 清理 | 测试创建的源文件、临时副本、图库、包和书签变更全部清理。 | 用例比较了导入前后的暂存文件集合。设备复核 `cache/emoji-import`、`cache/emoji` 与 `emoji-library/.trash` 均为空。清单仅有默认图库、包和条目，书签恢复为空。 |

源码核对确认，URI 声明大小预检和实际复制字节上限仍各自生效。文件入口独立检查源文件和长度，两种入口共用 MIME 检查、名称规范化与仓库提交。批量初始化、目录枚举和单项跳过各有对应的日志出口，界面只显示结果。测试范围涵盖本轮改动，未触及仓库判重算法、清单协议或分享流程。

## 最小复验命令

在仓库根目录 PowerShell 中操作。Android Studio 位于 `E:\Tools\android\bin`，SDK 位于 `E:\Tools\SDK`。以下命令使用一台已就绪的测试模拟器，设备序列号按 `adb devices -l` 的结果填写。

```powershell
$env:JAVA_HOME = 'E:\Tools\android\jre'
$adbTool = 'E:\Tools\SDK\platform-tools\adb.exe'
& $adbTool devices -l
$testDevice = 'emulator-5554'
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
& $adbTool -s $testDevice install -t -r 'app/build/outputs/apk/debug/EmojiKing.apk'
& $adbTool -s $testDevice install -t -r 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'
& $adbTool -s $testDevice shell am instrument -w -e class com.example.myapplication.EmojiFileStoreInstrumentedTest com.example.myapplication.test/androidx.test.runner.AndroidJUnitRunner
& $adbTool -s $testDevice logcat -d 'Import:V' 'TestRunner:I' '*:S'
```

按最新一对 `TestRunner` 开始和结束记录核对同一进程的日志即可。当前环境的 `connectedDebugAndroidTest` 返回 `ABORTED`，其报告包含 0 个用例。表中结论取自直接运行同一测试类的 AndroidJUnitRunner 输出和同次 Logcat。零用例报告已清理，验收使用的只读模拟器已关闭。
