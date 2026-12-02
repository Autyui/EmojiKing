# 回复建议服务

此服务供个人或同一受信任设备组使用。手机持有服务访问令牌，模型 API 密钥由服务端保管。普通打字、纠错、领域词库和剪贴板均可离线使用。

## 启动

需要 Python 3.10 或更高版本，仅使用标准库。在服务运行环境设置以下变量。建议通过部署环境的密钥配置注入凭据。

| 变量 | 用途 |
| --- | --- |
| `OPENAI_API_KEY` | 服务端的 OpenAI API 凭据 |
| `OPENAI_MODEL` | 账号可调用且支持 Responses API 结构化输出的模型 ID |
| `REPLY_TOKEN` | 自行生成的随机服务访问令牌，可用 `python -c "import secrets; print(secrets.token_urlsafe(32))"` 生成 |
| `REPLY_PORT` | 本机监听端口，默认 8765 |

在项目根目录执行 `python tools/replies/server.py`。服务监听 `127.0.0.1`。让已有的 HTTPS 反向代理将手机可访问的 `/replies` 转发到本机服务，保留 Authorization 请求头。远程部署应配置有效证书、连接限速和请求体上限，访问日志中应排除请求正文及凭据。

打开 EmojiKing 图库的「设置 → 回复建议服务」，填入完整的 `https://你的域名/replies` 和 `REPLY_TOKEN`，点「保存」。手机调用接口使用 `POST /replies`、Bearer 认证和 JSON 请求体 `{"text":"明天几点见？"}`。成功返回 `{"replies":["明天上午方便吗？"]}`。鉴权失败返回 401，文本无效返回 400，服务繁忙返回 429，上游故障或超时返回 502 或 504。

## 在键盘上使用

复制对方的一条消息，或在输入框中选中要参考的文字。在主键盘快捷栏点「回复」，窄屏可横向滑动快捷栏。确认预览，或点「修改」编辑，回到原输入框后再点「回复」。点「生成」才会提交预览中的文字，最多 2000 个 UTF-16 单元。点选草稿将它写入当前输入框，用户可继续修改并自行发送。键盘关闭或切换输入框会使原请求的结果失效。

## 本地联调

`python tools/replies/test_server.py` 会通过本机 HTTP 验证访问令牌、输入校验、模型请求和上游故障。使用合成数据，没有模型费用。要在 Android 模拟器联调，运行 `python tools/replies/test_server.py --device-fixture`，执行 `adb reverse tcp:8765 tcp:8765`，在 Debug 包配置 `http://127.0.0.1:8765/replies` 和测试令牌 `device-test`。测试服务的回复仅用于验证界面和协议。正式 APK 使用 HTTPS。[模型接口文档](https://developers.openai.com/api/reference/resources/responses/methods/create)
