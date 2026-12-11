# mktools

## 构建 APK

需要安装 JDK 17 或更高版本，以及 Android SDK（包含 Android 15 / API 35）。确保 `ANDROID_HOME` 指向 Android SDK 目录；也可以在 `local.properties` 中设置 `sdk.dir`。

在项目根目录运行：

```bash
./gradlew assembleDebug
```

Windows 上运行：

```bat
gradlew.bat assembleDebug
```

构建成功后，按 ABI 拆分的 Debug APK 位于 `app/build/outputs/apk/debug/`，包括 `arm64-v8a`、`armeabi-v7a`、`x86` 和 `x86_64` 版本。Debug APK 使用调试签名，适合测试和安装验证。

如需构建 Release 版本，运行 `./gradlew assembleRelease`（Windows 使用 `gradlew.bat assembleRelease`）。当前项目没有配置 Release 签名，因此生成的 Release APK 未签名，正式分发前需要配置签名。
