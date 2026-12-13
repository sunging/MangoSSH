# MangoSSH

[English](README.md) | **简体中文**

面向 Android 手机和平板电脑的自由开源 SSH 与 Mosh 客户端。连接配置和密钥保存在加密保险库中，加密备份可以存放在你自己的 WebDAV 服务器上。

<p>
  <img src="fastlane/metadata/android/zh-CN/images/phoneScreenshots/1-hosts.png" width="200" alt="主机列表">
  <img src="fastlane/metadata/android/zh-CN/images/phoneScreenshots/2-terminal.png" width="200" alt="终端会话">
  <img src="fastlane/metadata/android/zh-CN/images/phoneScreenshots/3-host-editor.png" width="200" alt="主机编辑器">
  <img src="fastlane/metadata/android/zh-CN/images/phoneScreenshots/4-files.png" width="200" alt="SFTP 文件浏览">
  <img src="fastlane/metadata/android/zh-CN/images/phoneScreenshots/5-forwarding.png" width="200" alt="端口转发">
  <img src="fastlane/metadata/android/zh-CN/images/phoneScreenshots/6-settings.png" width="200" alt="设置">
  <img src="fastlane/metadata/android/zh-CN/images/phoneScreenshots/7-authentication.png" width="200" alt="可复用认证条目">
  <img src="fastlane/metadata/android/zh-CN/images/phoneScreenshots/8-resources.png" width="200" alt="实时服务器资源">
</p>

## 功能

**会话**
- SSH 终端和原生 Mosh 终端。Mosh 会话保留一条已认证的 SSH 伴随连接，用于文件、端口转发和服务器资源信息。
- 跳板主机、SSH agent 转发，以及可选的 tmux 工作区（重连后自动重新接入）。
- 在 SSH 或 Mosh 会话中通过「终端操作 → 插入代码片段」预览并手动插入命令，也可为主机设置 Shell 打开时自动发送的片段。手动插入保留原有换行，不追加回车。
- 收藏常用主机，按星标筛选时保留原有手动排序。
- 实时连接健康状态，会话可在后台保持运行。

**认证与安全**
- 密码、私钥和键盘交互认证，支持一次性密码提示。
- 首次连接需明确确认主机密钥，已保存的密钥变化时给出明确警告。
- 生成、导入和导出 RSA、ECDSA、Ed25519 密钥。
- 连接配置、密钥和主机指纹保存在本地加密保险库中。
- 应用锁支持 PIN 和生物识别，自动锁定延迟可调。

**文件**
- 通过 SFTP 浏览目录，筛选和排序已加载的条目，上传、下载单个文件或整个文件夹。
- 用其他应用打开远程文件，或把视频、音频流式交给播放器，可拖动进度，无需完整下载。
- 查看传输速度、剩余时间、校验和最终写入进度。重新连接到同一台已验证的主机后，可继续符合条件的传输。
- 编辑文本文件并在保存前预览差异。本机草稿箱支持恢复加密草稿，主机删除后仍可另存明文副本。

**端口转发**
- 本地、远程和 SOCKS5 规则。规则会复用同一主机已打开的会话，也可以单独建立连接，无需保持终端打开。
- 对照运行配置与保存配置，取消重试，或确认后保存并重启转发。

**网络**
- 每个连接配置可选路由：直连、系统 Tailscale VPN，或仅出站的内嵌 Tailscale 节点（tsnet，无需 VPN 权限）。

**终端**
- 内置 Cascadia Mono PL、JetBrains Mono NL 和 Fira Code 字体。
- Mango Dark、Dracula、Nord、Solarized 主题，也可自定义颜色。
- 在本地搜索回滚内容，快速切换最近使用的会话。
- 按主机选择快捷栏预设，支持按可用终端行数自动折叠。可配置回滚行数、双指缩放和沉浸模式。

**备份及其他**
- 加密的文件备份与 WebDAV 备份：合并前可预览，支持本地恢复点和远程历史版本。
- 从 OpenSSH `config` 文件导入主机。
- 支持英文和简体中文；平板上使用双栏布局。

转发、传输、终端外观和网络路由的详细说明见 [Using MangoSSH](docs/usage.md)（英文）。

## 安装

需要 Android 8.0（API 26）或更高版本。

<p>
  <a href="https://f-droid.org/packages/website.sung.mangossh/">
    <img src="https://f-droid.org/badge/get-it-on.png" alt="在 F-Droid 上下载" height="80">
  </a>
</p>

- **F-Droid**：从 [F-Droid](https://f-droid.org/packages/website.sung.mangossh/) 安装。
- **GitHub Releases**：从[最新版本](https://github.com/sunging/MangoSSH/releases/latest)下载 `MangoSSH-v<版本号>.apk`。每个版本都附带 `SHA256SUMS` 文件，可用于校验下载内容。

### 发行版本

MangoSSH 由同一份源码构建出两个版本：

| | `github` | `fdroid` |
| --- | --- | --- |
| 获取渠道 | [GitHub Releases](https://github.com/sunging/MangoSSH/releases/latest) | [F-Droid](https://f-droid.org/packages/website.sung.mangossh/) |
| 应用内更新 | 检查 GitHub Releases，校验 SHA-256，交由系统安装程序安装 | 不包含，也不申请安装应用权限 |

## 隐私

- 不含广告、统计分析或跟踪器。
- 密码、私钥、密码短语、一次性密码答案、主机指纹和 Mosh 会话密钥不会写入日志，也不会出现在诊断信息中。
- `github` 版本只在你手动检查更新，或开启自动检查（最多每 24 小时一次）时访问 GitHub API，且从不发送 GitHub 令牌。
- 内嵌 Tailscale 默认关闭，需要你主动启用并登录自己的 tailnet，可使用 Tailscale 官方服务或 Headscale 等自建控制服务器。

## 从源码构建

```sh
git clone --recurse-submodules https://github.com/sunging/MangoSSH.git
cd MangoSSH
```

安装完整的 JDK 17 和 Android SDK，并[准备原生依赖](docs/building.md#prepare-inputs-network-enabled)。Mosh 和 tsnet 的构建工具需要 Linux x86_64 环境，Windows 上可使用 WSL。准备完成后，在 Linux 上运行 `./gradlew :app:assembleGithubDebug`，或在 Windows PowerShell 中运行 `.\gradlew.bat :app:assembleGithubDebug`，即可构建 GitHub 调试版 APK。

## 文档

以下文档均为英文：

- [Using MangoSSH](docs/usage.md)：转发、传输、终端外观、语言、网络路由和应用内更新
- [Backup and restore](docs/backup-and-restore.md)：合并规则、恢复点、版本兼容性、WebDAV 要求
- [Embedded tsnet](docs/embedded-tsnet.md)：功能范围、固定版本的工具链、安全边界、验证
- [Building MangoSSH](docs/building.md)：原生 Mosh、16 KiB 对齐、F-Droid 源码构建
- [Versioning and releases](docs/releasing.md)：版本号、Release Please、CI
- [CI signing isolation](docs/ci-signing.md)
- [Changelog](CHANGELOG.md)

## 参与贡献

[贡献指南](CONTRIBUTING.zh-CN.md)介绍如何反馈问题、准备开发环境、验证改动和提交 Pull Request。

## 许可证

MangoSSH 以 [GPL-3.0-or-later](LICENSE) 许可发布。应用内置的原生 Mosh 客户端基于 [mosh4android](https://github.com/connectbot/mosh4android) 构建；Mosh 源码与构建来源，以及内置字体和配色主题的许可证，见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
