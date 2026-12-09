<p align="center">
  <img src="docs/assets/nfd-client-logo.png" width="190" alt="NFD Client">
</p>

<h1 align="center">NFD Client</h1>

<p align="center"><a href="README.md">简体中文</a> · <strong>English</strong></p>

<p align="center">Resolve cloud storage share links, browse folders, and download files on your device.</p>

<p align="center">
  <a href="https://github.com/qaiu/nfd-client-parser/releases/latest"><img src="https://img.shields.io/github/v/release/qaiu/nfd-client-parser" alt="Latest release"></a>
  <a href="https://github.com/qaiu/nfd-client-parser/actions/workflows/build.yml"><img src="https://github.com/qaiu/nfd-client-parser/actions/workflows/build.yml/badge.svg" alt="Build status"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue" alt="MIT license"></a>
</p>

## Download

Installers and SHA-256 checksums are available in the [latest GitHub release](https://github.com/qaiu/nfd-client-parser/releases/latest).

| Platform | Package |
| --- | --- |
| Android 8.0+ | Use the **embedded arm64-v8a APK** on most phones. An embedded x86_64 APK is also available. Use the [Termux edition](docs/termux.md) on 32-bit devices. |
| Windows | Use the x64 MSI installer or portable ZIP. Windows on Arm also uses the x64 package. |
| macOS | Use arm64 for Apple Silicon or x64 for Intel Macs. |
| Linux | Choose the DEB installer or portable tar.gz for your architecture, x64 or arm64. |

If you are upgrading from a debug-signed APK, see the [Android signing and upgrade instructions](docs/installation.md#android-签名与覆盖安装).

## Quick start

1. Paste a share link or the full share message into **Parse** and enter the access code if required.
2. Open the folder and select the files you want. Select **Load more** to see the next page of a large folder.
3. Open **Downloads** to see progress and transfer speed, or to pause and resume. For providers that require a login, open **Settings → Cloud accounts**.

NFD Client uses the same parser as [netdisk-fast-download](https://github.com/qaiu/netdisk-fast-download). Parsing and downloads run locally. The client can resume downloads, refresh expired direct links, and keep a history of parsed shares.

## Documentation

The following guides are in Simplified Chinese.

| Guide | Covers |
| --- | --- |
| [Installation and upgrades](docs/installation.md) | Packages, architectures, signing, and first launch |
| [Online parsing (189 API)](docs/api-mode.md) | Parse through the hosted API with your own key |
| [Usage and troubleshooting](docs/usage.md) | Folder pagination, download locations, logs, and transfer speed |
| [Supported providers and login](docs/providers.md) | Share types, browser sign-in, and manual credentials |
| [Android Termux edition](docs/termux.md) | Setup, mirrors, permissions, and daemon commands |
| [Architecture and source builds](docs/development.md) | Components, builds, self-tests, and CI |
| [Release process](docs/release.md) | Versioning, Android signing, and GitHub Releases |

[MIT license](LICENSE) · [Logo attribution](docs/assets/NOTICE.md) · [Embedded runtime notices](android/runtime/NOTICE.md)
