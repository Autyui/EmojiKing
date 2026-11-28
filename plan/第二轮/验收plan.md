# 第二轮验收 · 中文拼音输入

**通过。** 2026-11-28，调试 APK 构建成功。定向 JVM 测试 7 项通过，Android 16（API 36）设备测试 1 项通过，并使用屏幕键盘在真实 Android 文本框验证上屏。

| 场景 | 验收结果 |
| --- | --- |
| 公共词频和读音 | 新用户输入 `shijian` 首选“时间”，`xiexie` 首选“谢谢”。`yinhang`、`yinyue`、`weixin` 分别首选“银行”“音乐”“微信”。 |
| 日常短句 | `womenjintianyiqichifan`、`womashangdaole`、`mingtianjian` 分别首选“我们今天一起吃饭”“我马上到了”“明天见”。第一句已在屏幕键盘逐键输入并按空格上屏。 |
| 首字母简拼 | `nh`、`wm`、`ewm` 的首选分别为“你好”“我们”“二维码”。`wmjtyqcf` 可连续组出“我们今天一起吃饭”。已实际输入 `nh` 并按空格上屏。 |
| 选词与重启 | 在空白设备输入 `shijian`，点选第二项“事件”。同一输入的空格首选随即变为“事件”，强制停止并重新打开应用后仍然有效。独立测试验证该选择不改变 `sj` 的排序。 |
| 兼容与容量 | 使用真实 SharedPreferences 验证旧选词计数迁移及重载。最近记录超过 256 组时，最久未选的组合失去优先位置，该词仍可从公共词库找到。 |
| 候选一致性 | 首屏为展开列表的前 15 项。完整单音节、尚未拼完的前缀和空输入均通过定向测试。 |

公共词库资产为 1,394,584 字节，包含 65,105 条上游记录与 12 条本地补充。APK 内附词库来源及许可。设备测试使用独立偏好文件，键盘实测使用临时模拟器中的未保存文本框。

复验使用 `E:\Tools\android\jre` 和项目 Gradle Wrapper。运行 `:app:testDebugUnitTest --tests "*PinyinDictionaryTest"` 验证排序和组句，再用 AndroidJUnitRunner 定向运行 `com.example.myapplication.ime.PinyinHistoryInstrumentedTest` 验证持久化。见[词库测试](../../app/src/test/java/com/example/myapplication/ime/PinyinDictionaryTest.java)和[设备测试](../../app/src/androidTest/java/com/example/myapplication/ime/PinyinHistoryInstrumentedTest.java)。
