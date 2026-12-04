# TT66YY（青青河边草）项目宪法

本文档为 **TT66YY（中文桌面名称：青青河边草）** 的全局架构与开发规范，供所有后续对话及 AI 开发工具（Antigravity / TRAE / WorkBuddy 等）强制遵循。

---

## 1. 项目定位

- **产品名称**：TT66YY（青青河边草）
- **技术栈**：纯原生 Android（Kotlin + Jetpack Compose + Material 3 Expressive）
- **核心定位**：极简、高密度、流畅的论坛阅读与工具客户端
- **包名 / Application ID**：`com.tt66yy.reader`

---

## 2. 硬性工程与开发规范

1. **单模块架构**：严格保持干净标准的单模块 `:app` 纯 Android 原生工程。严禁引入 KMP / Compose Multiplatform、Miuix、Desktop、Rust、Benchmark 或 `build-logic` / `core` 多模块架构。
2. **禁止本地构建与环境探测**：严禁在本地执行 `java`、`javac`、`gradle`、`./gradlew`、`adb` 或探测本地 JDK / Android SDK / Android Studio 路径。所有编译、静态检查与 APK 产出统一提交至 GitHub Actions 云端流水线验证。
3. **云端 CI 自动盯梢与自愈规范**：
   - **云端 CI 盯梢闭环**：每次 `git push` 到 `main` 后，必须主动跟踪该次 GitHub Actions 运行结果，不得推完就结束。
   - **省额度等待方式**：推送后等待 5 秒，执行 `gh run list --limit 1 --json databaseId,headSha,status` 获取刚触发的 `<run-id>`，随后**仅使用单条命令** `gh run watch <run-id> --exit-status` 阻塞等待结果（**严禁**写死循环反复查询消耗额度）。
   - **自动排错上限（最多 3 次）**：若构建失败，立即执行 `gh run view <run-id> --log-failed` 查看失败日志，定位根因并修改代码、提交并重新推送，再次 `gh run watch` 验证；**最多自动修复重试 3 轮**。若 3 轮后仍失败，必须立即停止修改，整理清晰的核心报错原因汇报给用户共同决策。
   - **依然严禁本地编译**：全过程严禁在本地调用 `java`、`gradle`、`./gradlew` 或探测本地 SDK。
4. **工具链与 SDK 基线**：`JDK 21 (temurin)` / `Gradle 9.7.1` / `AGP 9.4.1` / `Kotlin 2.4.21` / `KSP 2.3.12`；`compileSdk = 37`（满足 `okhttp 5.5.1` 与 AGP 9.4.1 要求）、`targetSdk = 36`、`minSdk = 26`。
5. **MVVM + 清晰分层包结构**（位于 `app/src/main/java/com/tt66yy/reader/`）：
   - `data/network`：OkHttp 客户端、镜像域名切换、Cookie/请求头与网络层封装
   - `data/parser`：Jsoup HTML 解析器（版块列表、帖子详情、图床链接、种子/磁力提取）
   - `data/local`：Room 数据库（历史、收藏、离线记录等）与 DataStore Preferences 配置持久化
   - `data/webdav`：飞牛 WebDAV 客户端与归档上传逻辑
   - `data/sync`：跨设备数据同步与备份恢复策略
   - `ui/theme`：梦幻紫（Dreamy Purple）双色主题、色彩体系与字体排版
   - `ui/components`：全局可复用 Compose 组件与 M3 Expressive 动效组件
   - `ui/screens`：各业务页面及对应 ViewModel / UiState

---

## 3. 固定 8 大核心版块排序与 `fid` 清单

所有导航、Tab、首页宫格及搜索版块选择器必须严格遵守以下固定顺序、名称与模式定位：

| 排序 | 版块名称 | `fid` | 浏览模式定位 |
| :---: | :--- | :---: | :--- |
| 1 | 成人文學交流區 | `20` | 纯文只看楼主模式 |
| 2 | 技術討論區 | `7` | 纯文/图文只看楼主模式 |
| 3 | 新時代的我們 | `8` | 纯看图模式 |
| 4 | 達蓋爾的旗幟 | `16` | 纯看图模式 |
| 5 | 國產原創區 | `25` | 看图+BT取种模式 |
| 6 | 中字原創區 | `26` | 看图+BT取种模式 |
| 7 | 亞洲無碼原創區 | `2` | 看图+BT取种模式 |
| 8 | AI破解原創區 | `28` | 看图+BT取种模式 |

---

## 4. 固定全局约定

- **默认主域名**：`https://t66y.com`
- **本地种子归档目录**：`Download/TT66YY/YYYY-MM-DD/`
- **飞牛 WebDAV 归档目录**：`/TT66YY/YYYY-MM-DD/`
- **搜索规则**：强制锁定单版块搜索，且强制按发帖时间逆序排列（`orderway=postdate&asc=desc`）
- **图标与主题约定**：
  - 桌面自适应图标（`ic_launcher` / `ic_launcher_round`）**不配置 `monochrome` 变色层**，不随系统深浅色或壁纸取色变色，始终保持固定梦幻紫小草配色。
  - 应用内主题采用默认跟随系统的**梦幻紫双色模式**（浅色极淡薰衣草紫白底 / 深色暮夜暗紫灰底），禁用系统动态壁纸取色（Dynamic Color）覆盖。
