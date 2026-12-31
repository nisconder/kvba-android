# 安卓阅读器开发与验证

[回到使用说明](../README.md)

## 构建

使用 JDK 17 或 21、Android SDK 36，设置 `JAVA_HOME` 和 `ANDROID_HOME`。以下命令从本仓库根目录执行。Linux 和 macOS 用 `./gradlew`。

```powershell
.\gradlew.bat :app:lintReader :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
```

调试包为 `app/build/outputs/apk/debug/app-debug.apk`。调试应用带 `.lab` 后缀，与正式配对隔离。CI 核对调试和正式应用的清单，只构建调试包和对应的测试包。发布前另行执行 `:app:assembleRelease` 并用本机独立密钥和 `apksigner` 签名。同签名覆盖安装才能保留配对。禁止提交密钥、口令、个人简报、APK 或签名配置。

### 阅读器专项检查

单独运行 `:app:lintReader` 可以在安装前核对以下约定。CI 还会单独运行 Android 自带的 `:app:lintDebug`。

- 检查合并后的清单。调试应用使用 `dev.kvba.reader.lab`，正式应用使用 `dev.kvba.reader`。两者都关闭应用备份，且不向其他应用导出 `FeedService`。若有冲突，请修改源清单或对应的构建配置，保留正常导出的启动页。
- 检查各构建变体的资源目录。即使没有生成样本，`app/build/reader-fixture` 也只能作为设备测试的 assets 目录。此检查不扫描任意目录中被复制或改名的文件。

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

与桌面端联调时需要包含项目简报的 [Keep-Vibe-Brot-Away](https://github.com/InfiniteScope/Keep-Vibe-Brot-Away/tree/21adc0555f614031c0aef689d6cd1b97d272d9a8) 源码。下例假设两个仓库并排放置。可自行设置 `$desktop` 指向桌面仓库。桌面测试生成一个虚构配对码和十份密文。下例在独立目录生成样本，保留桌面端原有的测试配对。请在干净的安卓检出中运行，已有样本时可直接复用原测试包或换一个检出目录。

```powershell
$desktop = (Resolve-Path ..\Keep-Vibe-Brot-Away).Path
$source = Join-Path $desktop ('.kvba/verification/reader-' + [guid]::NewGuid().ToString('N'))
$previous = $env:KVBA_READER_FIXTURE
try {
    $env:KVBA_READER_FIXTURE = $source
    cargo test --manifest-path "$desktop/src-tauri/Cargo.toml" --locked --lib briefing::pages::tests::android_editions -- --ignored --exact
    if ($LASTEXITCODE) { throw '样本生成失败' }
} finally {
    $env:KVBA_READER_FIXTURE = $previous
}
$names = @('example.code') + (1..10 | ForEach-Object { "example-$_.json" })
foreach ($name in $names) {
    if (!(Test-Path -LiteralPath "$source/$name" -PathType Leaf)) { throw "缺少样本 $name" }
}
$fixtures = New-Item -ItemType Directory -Path app/build/reader-fixture -ErrorAction Stop
foreach ($name in $names) {
    Copy-Item -LiteralPath "$source/$name" -Destination $fixtures.FullName -ErrorAction Stop
}
.\gradlew.bat :app:assembleDebugAndroidTest
```

先完成上面的设备准备，样本更新后重新安装测试 APK。样本仅打入 `androidTest`。在安卓仓库执行 `clean` 会清除复制的样本。桌面端的独立目录仍保留本次生成的文件，请勿提交。该流程不连接 Pages，也不需要真实频道。

```powershell
if ($env:ANDROID_SERIAL -notmatch '^emulator-\d+$') { throw '请指定测试模拟器' }
.\gradlew.bat :app:installDebug :app:installDebugAndroidTest
adb -s $env:ANDROID_SERIAL shell am instrument -w -e editions yes dev.kvba.reader.lab.test/dev.kvba.reader.NoticeChecks
```

预期输出包含 `staleRefresh=blocked decrypted=10 retained=2 pending=1 regression=1 restored=2 mixed=1 rollback=blocked workflows=1 captured=21`。可用同批样本复跑。覆盖通知跳转、标题截断、已读保留、部分复查、再失败、恢复、加密版本回退和配对移除后的迟到请求。测试界面保存在调试应用缓存中。

## 源码入口

- [配对和加密订阅](../app/src/main/java/dev/kvba/reader/Feed.kt) 与 [本机数据](../app/src/main/java/dev/kvba/reader/Library.kt)
- [文章解析](../app/src/main/java/dev/kvba/reader/Issue.kt) 与 [原生阅读页](../app/src/main/java/dev/kvba/reader/MainActivity.kt)
- [后台检查](../app/src/main/java/dev/kvba/reader/FeedService.kt) 与 [本机 RSS](../app/src/main/java/dev/kvba/reader/Loopback.kt)
- [单元测试](../app/src/test/java/dev/kvba/reader/) 与 [设备测试](../app/src/androidTest/java/dev/kvba/reader/)
