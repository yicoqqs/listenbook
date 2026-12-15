# 我爱听书

Android 文本阅读、语音朗读和离线翻译应用。包名 `com.voicetxt.reader`，版本 2.3.0（12），arm64-v8a，最低 Android 8.0。

书架分别保存阅读和听书进度。朗读时返回书架可继续播放，先暂停再退出阅读页会结束播放。普通移除支持撤销，重新导入相同正文时可以恢复保留的进度和书签。

## 构建

安装 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。设置 `JAVA_HOME` 和 `ANDROID_HOME`，或在 Android Studio 里选择本地 JDK 和 SDK。首次构建需联网获取 Gradle 和 Maven 依赖。

Windows：`gradlew.bat :app:assembleDebug`

Linux/macOS：`sh gradlew :app:assembleDebug`

调试版使用标准调试签名。默认设备测试包通过 `gradlew.bat :app:assembleDebugAndroidTest` 构建，目标包名与正式版相同。需要在装有正式版的手机上验证时，使用下方的独立包。

## 回归测试

在仓库根目录用 PowerShell 运行以下命令，依次检查 Android 组件、JVM 行为和 SQLite 查询。

```powershell
./gradlew.bat :app:readerIntegrationTest
./qa/run.ps1
python -I -B qa/check_library.py
```

### 独立真机测试

`-PhonorQa` 将调试应用和测试组件的包名分别设为 `com.voicetxt.reader.qa230` 和 `com.voicetxt.reader.qa230.tests`。测试使用该应用的私有目录，部分场景会清空测试书架或播放示例语音。

```powershell
./gradlew.bat -PhonorQa :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e mode reader com.voicetxt.reader.qa230.tests/com.voicetxt.reader.HonorFlowTest
```

使用已解锁、安装中文系统音色的手机。每项完成后检查输出是否有 `result=PASS`。

| 测试类 | 模式 | 检查内容 |
| --- | --- | --- |
| HonorFlowTest | `reader`、`guard`、`experience`、`timer230` | 进度分离、移除与恢复、智能续听、睡眠定时 |
| HonorFlowTest | `bench3000`、`repeat3000`、`covers` | 大书架首次加载、重新打开、封面缓存 |
| HonorDailyTest | `focus` | 短暂丢失音频焦点后的播放状态 |
| HonorDailyTest | 先 `large` 再 `reopen` | 5000 章示例书导入、检索和跨进程恢复 |
| HonorDailyTest | `short`、`quiet`、`normal` | 主动熄屏，分别测试 155 秒、静音 1 小时、有声 1 小时 |

## 正式发布

必须恢复现有正式签名，不得新建替代签名。私有文件不在仓库中。恢复配置到 `.tools/release-signing/keystore.properties`，或通过 `-PreleaseSigningPropertiesFile=本地配置路径` 指定。配置字段为 storeFile、storeType、keyAlias、storePassword 和 keyPassword，storeFile 相对于项目根目录。

运行 `gradlew.bat :app:assembleRelease` 或 `gradlew.bat :app:bundleRelease`。缺少正式签名时发布构建拒绝执行。

在 Windows 上用 `./qa/verify-apk.ps1 -Apk 新版.apk -Previous 上一版.apk` 核对签名、版本、应用名称、原生库和 ZIP 对齐。

## 源码与运行库

Java、资源、清单、原生桥接 cpp 和 androidTest 源码均保留。实际打包资源位于 system-assets。没有附带语音或翻译模型，使用时通过应用下载或导入。

app/libs/sherpa-classes.jar 和 jniLibs 下的 .so 是当前构建必需的运行库。Gradle 使用预编译库，不会自动重编 cpp。原生来源、哈希、版本和补丁见 third-party，重编需另行准备其源码及 NDK。

第三方许可证位于 third-party 和 app/src/main/system-assets/licenses。未擅自添加应用源码的开源许可证，由权利人决定公开许可。

整理副本排除 VITS 项目、缓存、SDK/JDK、构建产物、输出材料、签名文件和未打包的旧 assets 模型。原始文件未删除。原本依赖本机 .tools 的构建脚本替换为 Gradle Wrapper。
