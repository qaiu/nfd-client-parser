# 在线解析（189 API）

[返回首页](../README.md) · [使用与排障](usage.md) · [网盘支持与登录](providers.md)

NFD Client 默认在本机解析分享链接。如果本机解析器不支持某个网盘、或设备性能有限，可以改用
[189.qaiu.top](https://189.qaiu.top) 的「云盘解析专业版」接口：在设置里填自己的 API Key，解析、目录浏览和直链获取都交给该服务。

## 两种解析方式

| | 本机解析（默认） | 在线解析（189 API） |
| --- | --- | --- |
| 解析位置 | 设备上运行 `cn.qaiu:parser` | 189.qaiu.top |
| 分享链接是否外发 | 不外发 | 提交给该服务 |
| API Key | 不需要 | 必填，由用户自行申请 |
| 额度 | 无 | 目录/详情不消耗，解析文件每次 1 次 |
| 需要登录的网盘 | 支持（设置 → 网盘账号） | 不支持 Cookie，需登录的网盘请用本机解析 |
| 适用平台 | 桌面、Android 内置版、Termux 版 | 同上 |

## 开启方式

1. 打开 <https://189.qaiu.top>，注册后在用户面板复制 API Key。
2. 桌面端：`设置 → 在线解析`，勾选「使用 189 在线解析」，粘贴 Key，可先点「测试 Key」确认可用，再点「保存」。
3. Android：`设置 → 在线解析（189 API）`，点「填写 Key」保存，然后打开开关。
4. 之后在解析页粘贴链接，行为与之前一致；关闭开关即恢复本机解析。

「测试 Key」使用一个公开示例链接调用 `/v2/linkInfo`，该接口不消耗额度，因此可以随时检查 Key 是否有效。

## 接口与额度

| 用途 | 接口 | 消耗额度 |
| --- | --- | --- |
| 链接详情、网盘名称、下载所需 Header | `GET /v2/linkInfo` | 否 |
| 目录文件列表 | `GET /v2/getFileList` | 否 |
| 解析单文件分享 | `GET /json/parser` | 是 |
| 目录内文件下载 | `GET /d/{type}/{key}`（302） | 是 |

直链有过期时间，过期后客户端会自动重新解析，无需手动处理。Key 通过请求头 `X-API-Key` 发送，不会写进 URL、
解析历史或下载任务。

## 常见错误

| 提示 | 处理 |
| --- | --- |
| 请先在「设置 → 在线解析」中填写 API Key | 开关已打开但没有 Key，填写后保存 |
| API Key 无效或额度不足 | 到用户面板确认 Key 与剩余额度 |
| 解析失败：分享已失效 / 需要提取码 | 检查链接、提取码，或改用本机解析 |
| 连接 189 解析接口失败 | 检查网络或代理设置 |

## 开发说明

- `shared/.../ApiSettings.java` 保存运行时的 Key 与 Base URL，`use(Supplier)` 注入后即时生效。
- `shared/.../ApiShareSession.java` 实现 `ShareBrowser`，负责列表、文件夹递归、302 直链与 `/json/parser`。
- `shared/.../ShareSessions.java` 按 Key 是否存在返回 API 会话或本机会话，界面层只依赖 `ShareBrowser`。
- 下载任务的 `source` 会带 `mode=api`，直链过期时用同样的方式重新解析。
- 守护进程设置项：`GET /api/settings` 返回 `apiMode`、`apiKeySet`；`POST /api/settings` 接受 `apiMode`（布尔）与
  `apiKey`（省略表示保持不变，空串表示清除并关闭）。Key 保存在 `~/.nfd/daemon.properties`。