<!-- Project overview and usage guide for Doctoryian/get_jobs. -->
<h1 align="center">🍀 Get Jobs · 个人求职工作台与本地求职助手</h1>

<div align="center">

[![Release](https://img.shields.io/github/v/release/Doctoryian/get_jobs?include_prereleases&style=flat&label=📦release&labelColor=B8860B&color=DAA520)](https://github.com/Doctoryian/get_jobs/releases)
[![License](https://img.shields.io/badge/📑license-PolyForm%20Noncommercial%201.0.0-34D058?labelColor=22863A&style=flat)](https://github.com/Doctoryian/get_jobs/blob/main/LICENSE)
[![Stars](https://img.shields.io/github/stars/Doctoryian/get_jobs?style=flat&label=🌟stars&labelColor=ff4f4f&color=ff8383)](https://github.com/Doctoryian/get_jobs)
[![Issues](https://img.shields.io/github/issues/Doctoryian/get_jobs?style=flat&label=💬issues&labelColor=008B8B&color=00CCCC)](https://github.com/Doctoryian/get_jobs/issues)
[![Last Commit](https://img.shields.io/github/last-commit/Doctoryian/get_jobs?style=flat&label=🕒updated&labelColor=4B0082&color=7B68EE)](https://github.com/Doctoryian/get_jobs/commits)

[![JDK](https://img.shields.io/badge/☕JDK-21-FF8C00?labelColor=C04000&style=flat)](https://adoptium.net/temurin/releases/?version=21)
[![Spring Boot](https://img.shields.io/badge/🍃Spring%20Boot-3.5-6DB33F?labelColor=2E7D32&style=flat)](https://spring.io/projects/spring-boot)
[![Gradle](https://img.shields.io/badge/🐘Gradle-9.7-26A69A?labelColor=00695C&style=flat)](https://gradle.org/)
[![Patchright](https://img.shields.io/badge/🎭Patchright-1.62-E2574C?labelColor=A93226&style=flat)](https://github.com/Kaliiiiiiiiii-Vinyzu/patchright)
[![SQLite](https://img.shields.io/badge/🗃️SQLite-3-4FC3F7?labelColor=0277BD&style=flat)](https://www.sqlite.org/)
[![Next.js](https://img.shields.io/badge/⚡Next.js-16-B39DDB?labelColor=5E35B1&style=flat)](https://nextjs.org/)
[![React](https://img.shields.io/badge/⚛️React-19-61DAFB?labelColor=1E88E5&style=flat)](https://react.dev/)

</div>

<p align="center">
  <strong>先决定是否值得投，再有节奏地投递与跟进。</strong><br>
  本地优先的个人求职工作台 + Windows 桌面独立版 + 多平台求职辅助工具
</p>

> 本仓库为 [Doctoryian/get_jobs](https://github.com/Doctoryian/get_jobs)，基于上游开源项目 [loks666/get_jobs](https://github.com/loks666/get_jobs) 持续维护与演进，沿用 **`PolyForm Noncommercial 1.0.0`** 协议：**允许个人免费非商业使用，禁止任何商业用途**。

---

## 📌 项目定位与两种使用方式

Get Jobs 同时提供开箱即用的 **Windows x64 全功能桌面安装包**，以及面向开发者自定义的 **源码本机运行方式**：

| 使用方式 | 适合人群 | 核心能力 | 数据与网络边界 |
| --- | --- | --- | --- |
| **Windows x64 全功能桌面安装包**（推荐 · `v2.5.1`） | 一键安装、免配 JDK/Python，开箱使用全部工作台与四平台辅助能力 | 内置 Eclipse Temurin JDK 21、纯 Java PDFBox 3.0.4 与 Patchright 驱动；支持 Chrome / Edge 自动回退与分通道 Profile 隔离；提供自绘圆角桌面控制中心（4 档护号/养号策略条、64KB 日志抽屉）、统一「全局策略与护号中心」、BOSS 点击前 DOM 预过滤、跨平台候选总池、交互式 AI 求职助理与异步多渠道通知 | 仅监听 `127.0.0.1:9527`，全部个人数据独立保存在 `%APPDATA%\GetJob`（升级/卸载不覆盖），安装包绝对零个人数据泄漏 |
| **源码本机运行** | 需要二次开发、运行单元测试或定制脚本的开发者 | 完整源码（Java 21 + Spring Boot 3.5 + Next.js 16 + React 19 + Patchright，内置脱敏 `db/getjobs.db.template` 与阿里云/Foojay 构建提速）及 18 套后端测试（71 项用例）、58 项前端工作台测试 | 仅监听 `127.0.0.1`，SQLite 保存在 `db/getjobs.db`，受本地访问码与 SSRF 白名单保护 |

---

## 🌟 核心特性

### 1. 个人求职工作台（离线可用，不自动投递）
- **零门槛试用**：首页内置「体验示例」，无需账号、数据库或 AI 密钥即可体验完整求职流程；退出示例即丢弃临时编辑。
- **全流程跟进**：覆盖 **今日必跟进 → 岗位雷达 → 简历材料 → 求职进度 → 人工投递留痕与日报 → 近 7 天求职复盘 → 本机试跑与按岗位重排简历建议**。详见 [工作台使用指南](doc/workspace.md)。
- **跨来源收录与对比**：支持手动录入、从 JD 文本自动提取空白字段，或按需从本机四平台分析记录分页导入并去重，支持最多 3 个岗位同屏对比。

### 2. 同公司同类型岗位被拒自动跳过（工作台 + 后端双端联动）
- **工作台联动**：在岗位进度中新增「已拒绝」状态；一旦某公司的某类岗位（如「后端开发 / 算法 / 测试」等标准化岗位族）被标记为已拒绝，系统会自动将其及同公司同类型兄弟岗位移出「今日必跟进」与「待投递清单」，并在岗位雷达与进度视图中给出风险提示，支持 **一键归档并跳过同司同类岗位**。
- **后端联动**：内置 `RoleFamilyNormalizer` 岗位族标准化器与 `company_role` 黑名单类型；BOSS 直聘在聊天中识别到被拒信号后自动记录「公司 + 岗位族」黑名单，并在 **BOSS 直聘、猎聘、前程无忧、智联招聘** 四个平台统一过滤，避免对同一公司的同类岗位重复投递和浪费精力。

### 3. PDF / 长图 PNG 简历本机导入与核对版管理（免 Python 开箱即用）
- 支持上传 ≤ 8 MB、最多 8 页的 PDF 以及 PNG / JPG / JPEG 简历（支持宽 ≤ 6,000 px、高 ≤ 24,000 px、总面积 ≤ 6,000 万像素的超长纵向简历图）。
- **免配环境直接识别 PDF**：内置纯 Java **Apache PDFBox**，无需安装 Python 即可按视觉阅读顺序提取文字型 PDF；扫描型 PDF 自动渲染送 **Windows OCR**（默认 `zh-Hans`），也可按需通过 `GETJOBS_RESUME_PYTHON` 指定 `pypdfium2` + `Pillow` 解释器。
- **超长纵向 PNG 自动分段 OCR**：透明背景自动合白底、过宽图等比降至 2,200 px，高度超过 3,600 px 时自动按带重叠区的条带分段识别并去重，全流程在本机完成、无需连接外部 AI 服务。
- 对照原件人工核对后保存为「确认版本」，再按需复制文本副本至工作台使用，原件与确认版本持久化在本机数据库。

### 4. 统一多渠道通知推送与微信双向遥控
在「全局策略与护号 → AI 与通知」（`/ai-config`）中统一配置任务开始、阶段进度、任务结束与 Top 8 高分精选日报通知，支持 **后台异步非阻塞发送**、**AI 汇总改写**（AI 不可用时自动降级发送原文）与 **夜间勿扰时段**（默认 `23:00–08:00`，人工接管风控告警自动穿透）：
- **微信 ClawBot**：支持官方 iLink 扫码登录授权（推荐，会话过期 `ret=-2` 自动同步刷新重试并开启 10 分钟防刷屏退避，微信发消息立即清零恢复）、自建网关 Webhook，以及默认关闭的本人白名单双向遥控指令（`状态`/`抓岗`/`停止`/`日报`/`帮助`）。
- **飞书应用机器人**：支持自建应用 `App ID` + `App Secret` 定向发送至个人或群聊。
- **飞书群机器人**：自定义机器人 Webhook。
- **企业微信 / 微信互通群机器人**：群机器人 Webhook。

### 5. 全局策略与护号中心、跨平台候选总池与 AI 求职助理（`v2.5.0`）
- **唯一「全局策略与护号中心」（`/#channels`）与精简平台顶栏**：原「渠道与通知」升级为全局策略收口中心（移去与左侧导航重复的平台跳转列表），集中管理四平台共用的简历绑定、AI 分数门槛、**4 档护号节奏（含「养号恢复期」与日常合规养号清单）**、每日定时定量与实时健康度；BOSS/猎聘/51job/智联四个平台页顶部精简为 1 行只读全局摘要条 + 本平台专属抓岗与候选预览。
- **跨平台候选总池与漏斗分析（`/candidates`）**：统一汇聚四平台抓岗结果与 AI 0–100 证据流打分（支持 `?platform=` 直达、多简历自动路由、24h 评分缓存与 5 种防模板化招呼语开场轮换），内置 0-Token 福利/红旗标签提取与筛选、跨平台勾选定向投递、一键转入工作台跟进、防公式注入 CSV/Markdown 导出及定时定量自动巡航。
- **交互式 AI 求职助理（`/assistant`）**：支持「单岗定向改简历」（强零编造护栏）、「HR 3 风格高情商回复起草器」与「AI 模拟面试官（5 道追问题 + STAR 法则点评）」。
- **全功能 Windows 桌面控制中心（`FullDesktopLauncher`）**：单窗口秒开与单实例静默唤起，统一自绘圆角弹窗与三态色点托盘图标，提供四平台抓岗/投递直达、AI 门槛与 **4 档护号/养号节奏条** 及 64KB 定长流式实时日志抽屉。

### 6. 安全与工程架构规范
- **本地安全边界**：默认仅绑定回环地址 `127.0.0.1`；受保护接口（简历导入、候选池、AI 助理、应用设置等）强制校验会话访问码；通知与 AI 外部请求统一经过 SSRF 主机白名单与重定向拦截校验。
- **SQL 严格分层与防注入守卫**：所有数据库读写均下沉至 MyBatis Mapper（参数化 `#{}`）或独立 Repository，禁止在 Service / Controller 中拼接或直连执行 SQL，并由自动化架构守卫测试 `SqlLayeringGuardTest` 持续回归校验。
- **深度合规防风控护栏与类人自然操作节律（`v2.5.0` 强化）**：接入统一的 `AccountRiskService`、`DeliverySafetyGuard` 与 `HumanBehaviorPacer`：
  - **BOSS 点击前 DOM 预过滤 + 分段按需加载**：直接读取左侧卡片 DOM 标题/公司/薪资，外包、黑名单、实习、跨平台已投及明显超薪资岗位**免点击跳过（零 `detail.json` 请求）**，取消一口气滚完 300 条行为；
  - **双维度滑动配额 + 「养号恢复期」**：除每小时投递上限外，新增跨抓岗/投递共享持久化 **1 小时详情点击上限** 与 **单次最长运行时长上限**；「养号恢复期」自动执行 25–55s 慢节奏、详情 ≤ 25 次/时、单次 ≤ 12 分钟、每日 ≤ 6 投并自动暂停首句发图片简历；
  - **详情异常快速熔断**：页面发生跳转、弹出页内滑块/极验浮层或详情接口连续异常 2 次立即暂停并推送人工接管提醒，**绝不绕过任何验证码或反爬校验**。

---

## 📦 方式一：下载 Windows x64 全功能桌面安装包（推荐）

前往 [Releases 页面](https://github.com/Doctoryian/get_jobs/releases) 下载最新 Windows x64 安装包（当前最新版本为 **`v2.5.1`**）：

1. 下载 `GetJob-2.5.1-full-windows-x64.msi` 并核对发行说明中的 SHA-256 校验值。
2. 安装后从**桌面图标**或开始菜单「Get Job → GetJob」启动（内置 JDK 21 与纯 Java PDFBox，无需单独安装 Java 或 Python；优先使用本机 Chrome，未装 Chrome 时自动回退 Windows 自带 Microsoft Edge 并隔离 Profile；已安装 `v2.4.x`/`v2.5.0` 的老用户可直接双击覆盖升级，个人数据完全保留）。
3. 可直接从桌面控制中心或浏览器访问 `http://127.0.0.1:9527/`：
   - **候选总池（`/candidates`）**：统一查看四平台抓岗与 AI 0–100 打分、福利/红旗标签，支持勾选跨平台定向投递、一键转入工作台进度与防注入 CSV/Markdown 导出。
   - **AI 求职助理（`/assistant`）**：基于真实简历与目标 JD 进行单岗定向改简历、HR 3 风格回复起草与 STAR 模拟面试。
   - **AI 与微信通知（`/ai-config`）**：配置 DeepSeek / OpenAI 等兼容模型、夜间勿扰时段、微信 ClawBot 扫码绑定与本人白名单遥控指令。
   - **托盘与关窗策略**：支持最小化到系统托盘后台执行每日定时抓岗/定量计划，三态托盘色点直观区分空闲（绿）、运行中（橙）与需人工接管告警（红）。
4. 全部个人数据（数据库、Cookie、上传简历、访问码、偏好与日志）独立保存在 `%APPDATA%\GetJob`，**覆盖升级或卸载程序均不会丢失个人数据**；升级前仍建议通过工作台导出 JSON 备份。

> ⚠️ 当前 Windows 安装包为未做 Authenticode 签名的非商业免费版，Windows SmartScreen 可能会提示未知发布者，请先核对 Release 页提供的 SHA-256 校验值后再安装。更多细节见 [doc/workspace.md](doc/workspace.md) 与 [doc/更新日志.md](doc/%E6%9B%B4%E6%96%B0%E6%97%A5%E5%BF%97.md)。

---

## 🛠️ 方式二：从源码本机运行（完整版）

### 环境要求
- **JDK 21**（推荐 Eclipse Temurin 21）
- **SQLite 数据库模板** `db/getjobs.db`
- **Node.js 20+ / pnpm**（仅在需要重新编译前端 `front/` 时需要）
- **Python 3.11+（含 `pypdfium2`、`Pillow`）**（仅在需要解析 PDF 简历时可选）

### 第 1 步：克隆仓库

```bash
git clone https://github.com/Doctoryian/get_jobs.git
cd get_jobs
```

### 第 2 步：首次自动初始化空数据库（免手动下载模板）

仓库不包含个人数据库文件，但已内置零个人数据泄漏的空模板 `db/getjobs.db.template`。运行 `.\start-local.ps1` 时，若检测到 `db/getjobs.db` 不存在会自动从 `db/getjobs.db.template` 复制创建（也可从 Release 单独下载）。

- 首次启动且四平台配置、AI 内容与黑名单均为空时，程序会自动从 `src/main/resources/defaults/page-config.json` 初始化默认模板（不含任何 API 密钥、Cookie、个人简历或投递记录）。
- **老用户升级切勿覆盖已有的 `db/getjobs.db`**，以免丢失已有配置、登录态与历史记录。

### 第 3 步：设置环境变量并启动

在 PowerShell 中设置本地访问码（32–128 位不含空格的可见 ASCII 字符，切勿提交到仓库或泄露给他人）：

```powershell
$env:GETJOBS_LOCAL_ACCESS_CODE = '请替换为32到128位随机可见ASCII访问码'
```

如需本机解析 PDF 简历，可在同一终端指定已安装 `pypdfium2` 与 `Pillow` 的独立 Python 解释器（未设置时默认回退到 `PATH` 中的 `python`）：

```powershell
$pdfPython = 'C:\你的虚拟环境\Scripts\python.exe'
& $pdfPython -I -B -X utf8 -c "from pypdfium2 import PdfDocument, raw; from PIL import Image; print('PDF_READY')"
if ($LASTEXITCODE -eq 0) { $env:GETJOBS_RESUME_PYTHON = $pdfPython }
```

在项目根目录运行启动脚本，然后访问 [http://127.0.0.1:9527](http://127.0.0.1:9527)：

```powershell
# 直接启动（使用已内置的前端静态产物）
.\start-local.ps1

# 修改前端代码或升级后需要重新构建前端时
.\start-local.ps1 -PrebuildFrontend
```

> 仅想运行「个人求职工作台 + 本机试跑与简历导入」而不启动原四平台组件时，可在构建前端后执行：
> ```powershell
> .\gradlew.bat --offline runLocalPreview
> ```

---

## ⚙️ 平台辅助说明与保守风控参数

> ⚠️ **合规与账号安全提示**：招聘平台反爬策略与页面结构会持续变化，**强烈建议以手动在官方端投递为主，将本工具作为信息筛选、岗位分析与轻量辅助工具**。请关闭不必要的海外代理以免国内招聘站点加载异常，且勿将本项目部署在云服务器 IP 上运行。

### 平台配置要点
- **BOSS 直聘**（[`Boss.java`](src/main/java/com/getjobs/worker/boss/Boss.java)）：
  - 支持 AI 匹配度分析与个性化打招呼、可选自动发送图片简历（在页面上传 ≤ 10 MB 的 PNG/JPG/JPEG/GIF，切勿把个人简历放入源码目录）。
  - 支持「向已沟通 Boss 再次发送消息」开关（默认关闭）及逐行随机跟进文本。
  - 聊天中识别到被拒信号时，自动写入公司级或「公司 + 岗位族（`company_role`）」黑名单，防止同类岗位重复投递。
- **猎聘**（[`Liepin.java`](src/main/java/com/getjobs/worker/liepin/Liepin.java)）：建议在猎聘 App 最新版预先设置默认打招呼语，登录方式为微信扫码，已接入同司同类拒投过滤与安全护栏。
- **前程无忧**（[`Job51.java`](src/main/java/com/getjobs/worker/job51/Job51.java)）与 **智联招聘**（[`ZhiLian.java`](src/main/java/com/getjobs/worker/zhilian/ZhiLian.java)）：保留配置、分析视图、黑名单过滤与安全护栏；由于平台改版和投递额度限制，建议以筛选和人工投递为主。

### 保守安全护栏环境变量（[`DeliverySafetyGuard.java`](src/main/java/com/getjobs/worker/common/DeliverySafetyGuard.java)）

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `GETJOBS_SAFE_MAX_PER_RUN` | `30` | 单次任务最多处理的投递/打招呼次数上限 |
| `GETJOBS_SAFE_MAX_PER_HOUR` | `20` | 滚动 1 小时内最大操作次数上限 |
| `GETJOBS_SAFE_MIN_DELAY_SEC` | `8` | 两次操作之间的最小随机停顿秒数 |
| `GETJOBS_SAFE_MAX_DELAY_SEC` | `18` | 两次操作之间的最大随机停顿秒数 |
| `GETJOBS_SAFE_MAX_CONSECUTIVE_ERRORS` | `3` | 连续异常达到阈值后自动暂停并通知人工检查 |

---

## 🧪 开发者验证与桌面打包

项目内置完整离线回归验证套件（在已具备本地 Gradle / pnpm 缓存的 Windows 环境中可直接运行）：

```powershell
# 1. 前端工作台单元测试（58项）、类型检查、18页静态导出与资源同步
Push-Location front
npm run test:workspace
npx tsc --noEmit
npm run build
node scripts/copy-dist.mjs
Pop-Location

# 2. 后端全量测试套件（18套含架构守卫/风控/养号护栏/浏览器回退/ClawBot退避）与全功能桌面 BootJar
.\gradlew.bat test fullDesktopBootJar --rerun-tasks -x buildFrontend

# 3. 如需同时构建轻量化纯工作台便携包（输出至 build/desktop/portable/）
.\gradlew.bat --offline --no-daemon desktopPortableZip '-PdesktopPackageVersion=2.5.1'
```

---

## 🖼️ 界面预览

![运行日志](doc/imgs/%E8%BF%90%E8%A1%8C%E6%97%A5%E5%BF%97.png)
![AI与通知配置](doc/imgs/AI%E9%85%8D%E7%BD%AE.png)
![BOSS配置](doc/imgs/boss%E9%85%8D%E7%BD%AE.png)
![BOSS岗位分析](doc/imgs/boss%E5%B2%97%E4%BD%8D%E5%88%86%E6%9E%90.png)
![猎聘配置](doc/imgs/%E7%8C%8E%E8%81%98%E9%85%8D%E7%BD%AE.png)
![猎聘岗位分析](doc/imgs/%E7%8C%8E%E8%81%98%E5%B2%97%E4%BD%8D%E5%88%86%E6%9E%90.png)

---

## 📑 文档与更新日志

- [工作台详细使用指南（doc/workspace.md）](doc/workspace.md)
- [版本更新日志（doc/更新日志.md）](doc/更新日志.md)
- [问题反馈与建议（GitHub Issues）](https://github.com/Doctoryian/get_jobs/issues)
- [Windows 桌面预发行下载（GitHub Releases）](https://github.com/Doctoryian/get_jobs/releases)

---

## 📄 开源协议与致谢

- **开源协议**：本项目沿用 [PolyForm Noncommercial 1.0.0](LICENSE) 协议，允许个人免费非商业使用、学习与修改，禁止用于任何商业产品或收费服务。
- **上游致谢**：感谢原作者及上游项目 [loks666/get_jobs](https://github.com/loks666/get_jobs) 与所有开源贡献者的前期工作。
- **使用声明**：请遵守各招聘平台的用户协议与法律法规，妥善保管本地数据库、访问码与个人简历备份，切勿将任何个人隐私文件或 API 密钥提交至公开仓库。
