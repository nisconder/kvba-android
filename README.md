# KVBA 安卓阅读器

在手机上读加密的项目简报，也可给同一部手机上的 RSS 阅读器提供订阅。Android 8 及以上可用。源码、Gradle Wrapper、单元测试和设备测试都在本仓库，日常构建不需要桌面端或 GitHub 账号。

## 使用

1. 在 KVBA 桌面端的「项目简报 → 获取 RSS」确认目标和预览，开启已授权的加密同步，显示配对码。只用虚构内容验证测试站。
2. 手机首次配对时联网，扫码或手动输入。配对码包含密钥，请勿分享或提交到 Git。手机本地解密，断网时可读上次成功验证的缓存。
3. 在「待确认」查看尚未解除的失败、风险和决策，在「进展」读同一轮工作安静 15 分钟后的成果汇总。单发和汇总由桌面生成，手机保留已读状态。
4. 要后台更新，请点「开启订阅」。运行期间约每 5 分钟检查一次。系统通知默认关闭，可在「管理」开启。手机重启或应用更新后检查订阅状态。
5. 如需另一款阅读器，点「获取 RSS → 复制地址」。使用本机账户，关闭云端代抓和订阅同步。地址带凭证，只在该手机回环接口有效。发布后手机不需要连电脑。

## 构建

使用 JDK 17 或 21、Android SDK 36，设置 `JAVA_HOME` 和 `ANDROID_HOME`。以下命令从本仓库根目录执行。Linux 和 macOS 用 `./gradlew`。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
```

调试包为 `app/build/outputs/apk/debug/app-debug.apk`。调试应用带 `.lab` 后缀，与正式配对隔离。CI 仅校验和构建调试包。发布前另行执行 `:app:assembleRelease` 并用本机独立密钥和 `apksigner` 签名。同签名覆盖安装才能保留配对。禁止提交密钥、口令、个人简报、APK 或签名配置。

## 设备测试

仅在专用且空白的 Android 13 及以上模拟器执行。先将环境变量 `ANDROID_SERIAL` 设为该模拟器的序列号。

```powershell
if ($env:ANDROID_SERIAL -notmatch '^emulator-\d+$') { throw '请指定测试模拟器' }
.\gradlew.bat :app:installDebug :app:installDebugAndroidTest
adb -s $env:ANDROID_SERIAL shell pm grant dev.kvba.reader.lab android.permission.POST_NOTIFICATIONS
adb -s $env:ANDROID_SERIAL shell am instrument -w dev.kvba.reader.lab.test/dev.kvba.reader.NoticeChecks
```

通知测试预期输出 `alerts=1 digests=1 silent=2 closed=1 cleared=true`。发布前还需分别验证同签名升级、首次配对、离线阅读和后台更新。

### 与桌面端联调

只在测试加密格式、提醒修订或阅读行为时需要 `Keep-Vibe-Brot-Away`。下例假设两个仓库并排放置。可自行设置 `$desktop` 指向桌面仓库。桌面测试生成一个虚构配对码和十份密文。只将这些文件复制到 Android 测试资源目录。

```powershell
$desktop = (Resolve-Path ..\Keep-Vibe-Brot-Away).Path
cargo test --manifest-path "$desktop/src-tauri/Cargo.toml" --locked --lib briefing::pages::tests::android_editions -- --ignored --exact
if ($LASTEXITCODE) { throw '样本生成失败' }
$fixtures = New-Item -ItemType Directory -Force -Path app/build/reader-fixture
$names = @('example.code') + (1..10 | ForEach-Object { "example-$_.json" })
foreach ($name in $names) {
    Copy-Item -LiteralPath "$desktop/src-tauri/target/reader-fixture/$name" -Destination $fixtures.FullName -ErrorAction Stop
}
.\gradlew.bat :app:assembleDebugAndroidTest
```

先完成上面的设备准备，样本更新后重新安装测试 APK。样本仅打入 `androidTest`。执行 `clean` 会清除样本。该流程不连接 Pages，也不需要真实频道。

```powershell
if ($env:ANDROID_SERIAL -notmatch '^emulator-\d+$') { throw '请指定测试模拟器' }
.\gradlew.bat :app:installDebug :app:installDebugAndroidTest
adb -s $env:ANDROID_SERIAL shell am instrument -w -e editions yes dev.kvba.reader.lab.test/dev.kvba.reader.NoticeChecks
```

预期输出包含 `staleRefresh=blocked decrypted=10 retained=2 pending=1 regression=1 restored=2 mixed=1 rollback=blocked workflows=1 captured=21`。可用同批样本复跑。覆盖通知跳转、标题截断、已读保留、部分复查、再失败、恢复、加密版本回退和配对移除后的迟到请求。测试界面保存在调试应用缓存中。

## 源码入口

- [配对和加密订阅](app/src/main/java/dev/kvba/reader/Feed.kt) 与 [本机数据](app/src/main/java/dev/kvba/reader/Library.kt)
- [文章解析](app/src/main/java/dev/kvba/reader/Issue.kt) 与 [原生阅读页](app/src/main/java/dev/kvba/reader/MainActivity.kt)
- [后台检查](app/src/main/java/dev/kvba/reader/FeedService.kt) 与 [本机 RSS](app/src/main/java/dev/kvba/reader/Loopback.kt)
- [单元测试](app/src/test/java/dev/kvba/reader/) 与 [设备测试](app/src/androidTest/java/dev/kvba/reader/)
