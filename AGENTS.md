# KVBA 安卓阅读器

先读 [使用说明](README.md) 和 [开发与验证](docs/development.md)。本仓负责手机阅读、通知和本机 RSS。桌面端负责发布和项目决策。手机已读只改本机记录，待确认状态随新版简报变化。

## 改动边界

- 修改 `Feed.kt` 或 `Loopback.kt` 时，保留 GitHub Pages HTTPS 来源限制、禁止重定向、响应上限、版本校验和仅本机访问的 RSS 入口。用 `FeedTest` 覆盖拒绝路径。
- 修改 `Library.kt` 时，复核写入失败后保留上一版、解除配对后迟到刷新无效。持久化成功后再替换内存版本。不要为消除风格警告而丢弃 `commit()` 的返回值。
- 修改 `Issue.kt`、提醒或筛选逻辑时，区分已读、待确认、复查和再次失败。先跑 `IssueTest`，真实通知与跨版回放按开发指南另验。
- 调试应用保持 `.lab` 隔离。配对样本仅供 `androidTest` 使用，联调时在独立目录生成虚构样本。不要提交个人简报、配对码、本机 RSS 地址、签名配置或安装包。

## 验证

从仓库根目录用 JDK 17 或 21、Android SDK 36 和 Gradle Wrapper。Windows 使用 `.\gradlew.bat`，其他平台使用 `./gradlew`。

- 改构建、清单或资源目录先跑 `:app:lintReader`。提交前按开发指南复跑单测、Android Lint 和两种调试 APK 构建。
- 设备测试仅在指定的空白 Android 13+ 模拟器执行。分别报告静态检查、单元测试、构建和设备实测。编译测试 APK 不能证明通知、离线刷新或升级正常。
