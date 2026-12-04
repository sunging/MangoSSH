# 参与 MangoSSH 贡献

[English](CONTRIBUTING.md)

## 报告问题或建议功能

提交前先搜索[已有 Issue](https://github.com/sunging/MangoSSH/issues)。报告问题时，请尽量提供以下信息。

- 「关于」页面显示的应用版本和发行渠道（GitHub 或 F-Droid）
- 设备型号和 Android 版本
- 复现步骤、预期行为和实际行为
- 已脱敏的相关日志或截图

建议功能时，请说明使用场景以及现有流程遇到的困难。分享诊断信息前，请去除 SSH 配置、凭据、主机指纹等敏感信息。发现安全漏洞时，请到仓库的 [Security advisories](https://github.com/sunging/MangoSSH/security/advisories) 页面选择 **Report a vulnerability**，私下提交报告。

## 准备开发环境

先 Fork 仓库，将下列命令中的 `YOUR-USERNAME` 替换为你的 GitHub 用户名。从上游 `develop` 创建工作分支。

```sh
git clone https://github.com/YOUR-USERNAME/MangoSSH.git
cd MangoSSH
git remote add upstream https://github.com/sunging/MangoSSH.git
git fetch upstream
git switch --no-track -c my-change upstream/develop
git submodule update --init --recursive
```

安装完整的 JDK 17 和 Android SDK，并在构建或进行 Android Studio 同步前[准备锁定版本的原生依赖](docs/building.md#prepare-inputs-network-enabled)。在 Windows 上，Mosh 和 tsnet 的构建工具需要在 WSL 的 x86_64 Linux 环境中运行。工具链路径见 [Windows 构建说明](docs/building.md#build)。

阅读 [AGENTS.md](AGENTS.md)，了解架构、Kotlin 和 Compose 约定，以及敏感信息处理规则。新增面向平台或会话的文案时，请同时更新默认英文和简体中文字符串资源，并保持资源名称和占位符一致。

## 验证改动

修改文档时，预览 Markdown、打开改动涉及的链接，并运行 `git diff --check`。修改应用代码时，运行相关单元测试和 lint。修改共享代码时，检查两个发行渠道。在仓库根目录执行以下命令。在 Windows PowerShell 中，将 `./gradlew` 换成 `.\gradlew.bat`。

```sh
./gradlew :app:testGithubDebugUnitTest :app:testFdroidDebugUnitTest
./gradlew :app:lintGithubDebug :app:lintFdroidDebug
```

修改 Compose 或设备测试覆盖的代码时，编译两个发行渠道的测试 APK。

```sh
./gradlew :app:assembleGithubDebugAndroidTest
./gradlew :app:assembleFdroidDebugAndroidTest
```

这些任务会编译设备测试代码并打包测试 APK。要验证运行时行为，请在一次性模拟器上执行相关测试。[验证命令与设备安全规则](AGENTS.md#verification)列出了连接设备运行测试的命令和各模块的检查项。涉及原生代码时，还需按[原生验证步骤](docs/building.md#verification)检查 APK，以及 ZIP 和 ELF 的 16 KiB 对齐。

## 提交 Pull Request

让每次改动聚焦于一个目标。提交消息采用 Conventional Commits，例如 `docs: add contributor guidance`。把分支推送到自己的 Fork，再向 `sunging/MangoSSH:develop` 提交 PR。

```sh
git push -u origin my-change
```

在 PR 中说明改动内容和原因，有相关 Issue 时附上链接，并列出执行过的检查及其结果。注明哪些相关检查未能运行。界面有可见变化时，如果截图有助于审阅，请附上脱敏后的截图。
