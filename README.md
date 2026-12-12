# mktools

**mktools** 是一款面向 Android 的 Mk48 海战游戏工具箱，使用内置 GeckoView 浏览器打开游戏页面，并提供线路切换和虚拟按键等辅助功能。

> 本项目为独立工具，与 Mk48 及相关网站没有隶属或官方合作关系。游戏网页由第三方提供，其可用性、内容和规则以相应网站为准。

## 功能

- **游戏线路**：从应用内选择游戏访问线路。
- **虚拟按键**：启用并编辑屏幕按键，可调整位置和尺寸。
- **应用公告**：启动时获取公告，并可通过侧边菜单再次查看。
- **用户协议**：首次使用或应用版本更新后显示协议；同意按钮在等待 5 秒后启用，拒绝将退出应用。
- **运行日志**：查看、复制和清除应用运行诊断信息。

## 环境要求

| 项目 | 要求 |
| --- | --- |
| Android | 8.0（API 26）及以上 |
| JDK | 17 及以上 |
| Android SDK | API 37.2 |

应用需要网络连接以访问游戏网页和获取公告。

## 构建

在仓库根目录执行：

```bash
./gradlew assembleDebug
```

Windows 环境可使用：

```bat
gradlew.bat assembleDebug
```

Debug APK 输出至 `app/build/outputs/apk/debug/`，按 ABI 分为 `arm64-v8a`、`armeabi-v7a`、`x86` 和 `x86_64`。Debug 构建使用调试签名，适合开发和测试。

构建 Release 版本：

```bash
./gradlew assembleRelease
```

Release APK 使用本地 Release 签名密钥。密钥及密码配置保存在被 Git 忽略的 `signing/` 目录中，不会随仓库提交。请妥善备份该目录并限制访问；密钥丢失后将无法为同一应用签署后续更新。

## 技术栈

- Kotlin
- Android Gradle Plugin
- Mozilla GeckoView

## 项目结构

```text
app/       Android 应用源码、资源及构建配置
docs/      项目文档
gradle/    Gradle Wrapper 配置
```
