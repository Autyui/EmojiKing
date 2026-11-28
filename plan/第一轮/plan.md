# 第一轮重构计划 · 导入诊断与重复校验

**目标**是让一次导入失败能追溯到具体操作和原因，同时收拢 URI 导入与文件导入共用的代码。全项目先盘点，首轮代码范围集中在 `EmojiFileStore` 和 `MainActivity` 的导入路径。两条导入入口都写入同一个本地仓库，一次设备测试即可验证真实 URI、图片解码和文件入口。对应约束见[工程约束](../../restrict/restrict.md)、[调用接口](../../restrict/interface.md)和[数据协议](../../restrict/protocol.md)。

## 现有报错和日志

`app/src/main` 中，本地批量导入与目录枚举已使用 `Import` 标签记录分类结果。其余模块主要通过异常、返回值和界面提示传递失败。下表列出各入口的行为与对应的日志归属。

| 建议标签 | 现有入口及处理结果 | 怎样分类、在哪里记录 |
| --- | --- | --- |
| `Import` | `EmojiFileStore.importImages` 跳过失败项并保留分类、提示及异常原因。`MainActivity.showImportResult` 展示计数及首个失败。`listImageDocuments` 区分非法目录 URI、授权不足和读取失败。 | 跳过一张时由批处理记一次 WARN。枚举目录或初始化失败使整个操作终止时，最外层对应操作记一次 ERROR。 |
| `Catalog` | `EmojiCatalogJsonCodec.decode` 报清单结构或版本错误。仓库也用 `IOException` 表达托管文件缺失、删除限制、写盘或恢复失败。`MainActivity.operationFailed` 多数只弹文案，`EmojiGridAdapter.scheduleThumbnail` 捕获异常后标记缩略图不可用。 | 分别归为协议不符、资源缺失、业务限制、读写失败。由决定显示失败或降级的调用方记录。回滚与重抛保留原始原因。业务拒绝给用户说明，单张预览降级可记 WARN，整库加载或提交故障记 ERROR。 |
| `IME` | `PinyinDictionary.load` 读取离线词库失败时记录异常类型并返回空词库。`EmojiInputMethodService.reloadCatalogAsync` 失败只刷新状态。键盘背景缺省时按默认背景显示，保存或替换失败则由管理页提示。 | 区分正常缺省与词库解析或加载故障。词库整体加载失败用 ERROR。输入法读取图库失败沿用 Catalog 归因。 |
| `Share` | `sendEmoji` 将标准提交异常视为未接受并尝试分享。`ImageShareSender.send` 将部分启动异常归为 `FAILED`。`RichContentEditText.onCommitContent` 通过监听器回报授权、读取或解码失败。 | 普通回退保留为结果，需要追踪时用 DEBUG。最终启动失败区分目标不可用、授权与参数问题。接收方单独标明接收操作。路径依据见[发送流程图](../../restrict/image-send.svg)。 |
| `Cloud` | `ImageHostingClient` 检查 HTTP 状态、响应体、字段与流大小。`CloudActivity` 上传和删除逐张捕获后只累加失败数，下载或本地导入失败会中断同步。`currentSelection` 还会把读取失败转为无选择。 | 区分连接或超时、HTTP 状态、响应协议、本地读取或导入。HTTP 有响应时保留状态码。批内跳过用 WARN，整次中止且需排查用 ERROR。客户端发送的机器码及服务端原文不进入日志。 |

选图取消、包内重复、空目录都可以直接给出结果。Provider 缺少显示名或大小时，分别用已有的显示名兜底和流式计数。未取得持久授权但临时授权仍能读取时继续导入。这些路径都无需记故障。

## 首轮实施顺序

1. **先在导入边界分类。** 在目录解析、打开源、校验图片、提交仓库时保留操作上下文。畸形 tree URI 归为输入无效，底层 `SecurityException` 归为授权不足，解码无效与大小限制分别归类。有明确事实才报告文件缺失。对仓库抛出的普通 `IOException`，仅凭类型无法区分坏清单与磁盘故障，此时保留操作和异常类型，不猜原因。分类依据使用抛出点、异常类型及 cause，避免解析中英文报错字符串。
2. **只在决定结果的位置写日志。** `importImages` 在加入单项失败结果时写 `W/Import`，在开始逐项处理前遇到整批故障时写 `E/Import`。`listImageDocuments` 在枚举整体失败返回给调用方前写 `E/Import`。私有递归、暂存清理和界面展示沿用同一故障，不重复输出。日志使用固定操作名、原因、必要时的现有包 ID 及异常类型链。面向用户的原因给出可执行提示，例如文件损坏时提示重选图片。保留原始 cause 供代码处理，Logcat 中只输出安全摘要，避免原始异常消息夹带文件名、URI 或路径。批量结果和兼容单图入口继续遵守现有返回或抛错语义。
3. **合并共用的文件导入步骤。** `importDocument` 和 `importFile` 共用 `importLocalImage` 识别实际 MIME、规范显示名并提交仓库。URI 入口负责复制并在 `finally` 清理自己创建的文件，文件入口由调用方管理源文件。保留逐项计数、最后新增项和同包判重。依据见[文件入口](../../app/src/main/java/com/example/myapplication/EmojiFileStore.java)和[界面结果处理](../../app/src/main/java/com/example/myapplication/MainActivity.java)。
4. **移除已经有上游保证的检查与字段。** `querySize` 的唯一调用点位于 URI 空值检查之后。`queryDisplayName` 在这项检查之前被调用，仍须能处理空 URI。宽高只参与本次像素上限检查，校验后只返回 MIME。文件、名称与目标包直接传给共享的文件导入方法。

## 合并边界与其他候选

| 位置 | 处理意见与依据 |
| --- | --- |
| 文件大小与授权 | 保留 URI 声明大小的快速拒绝和复制时的实际字节上限。提供方可省略或误报大小。外部传入的文件还需独立检查存在性和长度。下载上限 20 MiB、上传上限 3 MiB 各有用途。 |
| 仓库源校验 | `importEmoji`、`migrateLegacyImage` 已调用 `validateSource`，随后 `copyManagedImage` 再校验，扩展名也被重复计算。可将已校验的扩展名传给私有复制函数。另行改动时须覆盖已有清单的 `replaceDefaultEmoji` 分支，它直接调用复制函数。保留判重前的源校验。 |
| 仓库删除 | `deleteItem`、`deleteItems`、`deletePack` 可在仓库内共用“暂存文件、写清单、失败恢复、成功清理”。各入口分别保留包归属、默认包和全库至少一张图的检查。与首轮导入分开验收。 |
| 异常文案 | `MainActivity.readableMessage` 和 `CloudActivity.readableMessage` 实现相同，后续调整云端诊断时可共用格式化部分。导入提示来自已分类的异常。 |

其他模块保留上述盘点供后续选题。首轮按[验收计划](验收plan.md)检查诊断和导入结果，使用现有设备测试类，无需改动持久化格式、云端接口或发送流程图。
