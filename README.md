<div align="center">
  <img src="docs/icon.svg" width="96" height="96" alt="源课栈应用图标" />
  <h1>源课栈（YuanKeZhan）</h1>
  <p><strong>面向大学生的校园融合 Android 应用：原生课表 + 教务同步 + 学习通通知。</strong></p>
  <p>Android 8.0+ · Kotlin / Jetpack Compose · 安装包约 25 MB</p>
</div>

## 功能

### 今日
- 上下课倒计时、当前/下一节课、当日进度表盘
- 今日课程速览（时间、教室、状态）
- 校园天气、待办作业、学期课时与考试周倒计时
- 从旧版「我的课表」数据自动导入课表（`kebiao_prefs/kb_data`）

### 课表
- 原生 Compose 周课表（与今日共用同一份课表、周次、作息数据）
- 陕西能源职业技术学院（正方教务）与郑州铁路职业技术大学（青果）教务同步
- 学期起始日、总周数、每节课起止时间可自定义
- 手动添加/编辑课程、课程备注、课程详情
- 课表异动（调课/停课/互调）识别与一键写入

### 学习通
- 学习通账号登录（手机号 + 密码）
- 通知中心：作业/考试待办合并、截止倒计时、调停课识别、原文筛选搜索
- 本地已读/归档、系统通知

### 其他
- 液态玻璃视觉与多套背景主题、跟随系统深浅色
- 课程笔记提醒、上课提醒
- 桌面小组件（下一节课 2×2 / 4×2）
- 教务账号凭据使用 Android Keystore 加密，仅保存在本机

## 适配范围与二次开发

- 目前仅适配 **陕西能源职业技术学院** 与 **郑州铁路职业技术大学**。
- 适配其他学校需要逆向目标学校教务系统，涉及教务账号与密码，因此开发者原则上不再适配外校。
- 如有需求，可自行拉取本仓库源码，交由 Agent 分析后，由自己的 Agent 逆向目标学校教务系统并编写适配代码。
- 本项目允许二创适配（遵循 [MIT License](LICENSE)）。

## 安装

从 [Releases](https://github.com/he3583/yuankezhan/releases) 下载 APK 安装。

- 系统要求：Android 8.0（API 26）及以上
- 覆盖升级：沿用旧版「我的课表」签名（`com.kebiao.app`），可直接覆盖安装并保留本机数据

## 构建

见 [BUILD.md](BUILD.md)。

```powershell
.\gradlew.bat assembleDebug
.\gradlew.bat assembleRelease
```

## 许可

本项目基于 [MIT License](LICENSE) 开源。第三方组件与协议来源见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 致谢与来源

- 界面与主题底座：[f3ngka0/youwu](https://github.com/f3ngka0/youwu)（MIT）
- 课表前端与教务协议：早期「我的课表」项目
- 学习通通知协议：[DanMo661/Xuexitong-mcp](https://github.com/DanMo661/Xuexitong-mcp)（MIT）

> 非官方项目：与陕西能源职业技术学院、正方教务、超星学习通均无隶属关系。