# 从源码构建源课栈

## 环境要求

| 工具 | 版本要求 |
| --- | --- |
| JDK | 17（配置 `JAVA_HOME`） |
| Android SDK | Platform 36、Build-Tools 36.0.0、Platform-Tools |
| Gradle | 仓库内置 Wrapper（8.14.3） |

在项目根目录创建 `local.properties` 并写入 `sdk.dir=...`（Windows 用 `/` 或 `\\`）。

## 构建命令

```powershell
$env:JAVA_HOME='D:\AndroidDev\jdk\jdk-17.0.20.1+1'
$env:ANDROID_HOME='D:\AndroidDev\sdk'
cd CampusApp
.\gradlew.bat assembleDebug
.\gradlew.bat assembleRelease
```

- 调试包：`app\build\outputs\apk\debug\app-debug.apk`
- 正式包：`app\build\outputs\apk\release\app-release.apk`
- 诊断包（发布签名 + 可调试 + 不混淆）：`.\gradlew.bat assembleDiag`

## 签名

`keystore.properties` 与 `keystore\*.jks` 已被 `.gitignore` 忽略，**不要提交**。
未提供密钥库时会生成未签名 release 包。

## 工程结构

- `app\`：Compose 新壳（今日 / 课表 / 学习通 / 我的 / 液态玻璃主题）
- `kebiao\`：教务协议库（正方 `ZfClient`、青果 `ZzrvtcClient`、`CredStore`）
- `gradle\libs.versions.toml`：依赖版本

## 路径含中文

`gradle.properties` 已包含 `android.overridePathCheck=true`，请勿删除。