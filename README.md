<p align="center">
  <img src="docs/assets/nfd-client-logo.png" width="190" alt="NFD Client">
</p>

<h1 align="center">NFD Client</h1>

<p align="center"><strong>简体中文</strong> · <a href="README.en.md">English</a></p>

<p align="center">在自己的设备上解析网盘分享链接，浏览目录并下载文件。</p>

<p align="center">
  <a href="https://github.com/qaiu/nfd-client-parser/releases/latest"><img src="https://img.shields.io/github/v/release/qaiu/nfd-client-parser" alt="最新版本"></a>
  <a href="https://github.com/qaiu/nfd-client-parser/actions/workflows/build.yml"><img src="https://github.com/qaiu/nfd-client-parser/actions/workflows/build.yml/badge.svg" alt="构建状态"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue" alt="MIT 许可"></a>
</p>

## 下载

完整安装包和 SHA-256 校验文件见 [GitHub Releases 最新版](https://github.com/qaiu/nfd-client-parser/releases/latest)。

| 平台 | 选哪个包 |
| --- | --- |
| Android 8.0+ | 多数手机选 **内置解析版 arm64-v8a**，打开即可用。x86_64 设备也有内置版。32 位设备选 [Termux 版](docs/termux.md)。 |
| Windows | x64 的 MSI 安装包或 ZIP 便携包。Windows on Arm 使用 x64 包。 |
| macOS | Apple Silicon 选 arm64，Intel 选 x64。 |
| Linux | 按 x64 或 arm64 选 DEB 安装包或 tar.gz 便携包。 |

从调试签名的旧 APK 升级前，请先查看 [安装与签名说明](docs/installation.md#android-签名与覆盖安装)。

## 快速开始

1. 在「解析」页粘贴分享链接或分享文本，必要时填写提取码。需要登录的网盘在「设置 → 网盘账号」配置。
   如果本机解析器不支持某个网盘，可在「设置 → 在线解析」填写自己的 [189 API Key](docs/api-mode.md)，改由在线接口解析。
2. 打开目录，选择要下载的文件。大目录可点「加载更多」。
3. 在「下载」页查看进度和速度，按需暂停或继续。需要登录的网盘在「设置 → 网盘账号」配置。

客户端和 [netdisk-fast-download](https://github.com/qaiu/netdisk-fast-download) 共用解析器。解析和下载在本机运行，支持断点续传、直链过期后重新解析以及解析历史。

## 文档

| 文档 | 内容 |
| --- | --- |
| [安装与升级](docs/installation.md) | 安装包与架构、签名、桌面端首次打开 |
| [使用与排障](docs/usage.md) | 目录分页、下载位置、日志和速度诊断 |
| [在线解析（189 API）](docs/api-mode.md) | 用自己的 API Key 走在线接口解析，额度与错误说明 |
| [网盘支持与登录](docs/providers.md) | 支持的分享类型、网页登录和手动凭据 |
| [Android Termux 版](docs/termux.md) | 首次安装、镜像、权限、守护进程命令 |
| [架构与源码构建](docs/development.md) | 模块分工、构建、自检和 CI |
| [发布流程](docs/release.md) | 版本号、Android 签名和 GitHub Releases |

[MIT 许可](LICENSE) · [Logo 来源](docs/assets/NOTICE.md) · [内置运行时第三方许可](android/runtime/NOTICE.md)
