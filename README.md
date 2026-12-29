<!-- Project overview and usage guide for Doctoryian/get_jobs. -->
# Get Job · 个人求职工作台

在本机核对简历，比较四个平台的候选岗位，跟进每一次沟通、投递和面试。

**[下载 Windows x64 安装包 · v2.8.8][latest]** · [版本说明与 SHA-256][notes] ·
[界面预览](#界面预览) · [工作台指南](doc/workspace.md)

![Get Job 的「今天」页：导入简历、AI 匹配与优化、核对候选与投递](doc/imgs/workspace-today.png)

> 本仓库是 [Doctoryian/get_jobs][fork]，基于 [loks666/get_jobs][upstream]。
> 沿用 **PolyForm Noncommercial 1.0.0**，仅供个人非商业使用。

[latest]: https://github.com/Doctoryian/get_jobs/releases/download/v2.8.8/GetJob-2.8.8-full-windows-x64.msi
[notes]: https://github.com/Doctoryian/get_jobs/releases/tag/v2.8.8
[fork]: https://github.com/Doctoryian/get_jobs
[upstream]: https://github.com/loks666/get_jobs

---

## 📌 选择运行方式

| 方式 | 适合人群 | 本机存储 |
| --- | --- | --- |
| Windows x64 全功能安装包 | 求职者，内置 Java 和 Node | `%APPDATA%\GetJob` |
| 从源码运行 | 开发者，自行安装运行环境 | `db/getjobs.db` |

两者都提供四平台候选、简历核对、AI 助理和跟进管理。服务默认只监听本机。
部分工作台记录保存在当前浏览器中，请导出 JSON 另行备份。
启用外部 AI、消息通知或招聘平台功能时，相关资料会发送给所选服务。

---

## 🌟 核心特性

### 1. 个人求职工作台（离线可用，不自动投递）

- **零门槛试用**：首页内置「体验示例」，无需账号、数据库或 AI 密钥即可体验完整求职流程；退出示例即丢弃临时编辑。
- **全流程跟进**：今日必跟进、岗位雷达、简历材料、求职进度、人工留痕与日报、近 7 天复盘和本机试跑。
- **从简历到面试**：浅色和深色界面共用同一套操作。按原文核对简历、对照调整顺序、检查导出 PDF，粘贴 HR 约面消息即可 0-Token 自动解析日期/时间/轮次并预填面试表，也可按需保存面试故事。
- **本机数据库镜像防丢**：工作台除支持 JSON 备份外，还可在「本机数据」一键将浏览器工作台镜像同步到本机 SQLite（或按需开启静默自动镜像），换浏览器、换端口或清理缓存后可随时核对恢复。
- **Offer 横向对比与等效时薪计算**：在「求职进度」内置最多 4 份 Offer 的横向对比器，自动导入岗位薪资并测算税前年现金、双边公积金、含股综合总包及折算往返通勤后的真实等效时薪（`¥/h`）。
- **跨来源收录与对比**：支持手动录入、从 JD 文本自动提取空白字段，或按需从本机四平台分析记录分页导入并去重，支持最多 3 个岗位同屏对比。

### 2. 同公司同类型岗位被拒自动跳过（工作台 + 后端双端联动）

- **工作台**：按公司和岗位方向提示同类拒绝记录。可批量归档同类岗位，不影响已有的明确跟进和活跃面试。
- **平台任务**：BOSS 的拒绝信号可写入公司或岗位族黑名单，供四个平台过滤。

### 3. PDF / 长图 PNG 简历本机导入与核对版管理（免 Python 开箱即用）

- 支持 ≤ 8 MB、最多 8 页的 PDF 及 PNG / JPG / JPEG。图片尺寸上限为
  6,000 × 24,000 px，总像素不超过 6,000 万。
- 默认用 Apache PDFBox 提取文字，扫描件交给本机 Windows OCR（默认 `zh-Hans`）。
  如需指定 Python 解析器，可设置 `GETJOBS_RESUME_PYTHON`。
- 纵向长图会缩放和分段识别、去重。文字识别无需外部 AI 服务。
- 对照原件人工核对后保存为「确认版本」，再按需复制文本副本至工作台使用，原件与确认版本持久化在本机数据库。

### 4. 统一多渠道通知推送与微信双向遥控

在「AI 与通知」（`/ai-config`）配置任务进度、结果和本轮岗位变化日报。
支持异步发送、可选 AI 摘要和夜间勿扰。人工接管告警可在勿扰期间发送。

- **微信 ClawBot**：支持 iLink 扫码、网关 Webhook 和默认关闭的本人白名单指令。
  会话过期时会停止频繁重试，必要时请重新绑定。
- **飞书应用机器人**：支持自建应用 `App ID` + `App Secret` 定向发送至个人或群聊。
- **飞书群机器人**：自定义机器人 Webhook。
- **企业微信 / 微信互通群机器人**：群机器人 Webhook。

### 5. 跨平台候选总池与 AI 求职助理

- **共用策略**（`/#channels`）：绑定简历，设置分数门槛、任务节奏、计划和限额。
- **不配置 AI 也能抓岗和投递**：先登录平台并抓岗预览，在「无 AI · 本人核对」阅读 JD、勾选岗位，
  再核对账号和材料，整批确认启动。未评分不等于 AI 达标。
- **候选总池**（`/candidates`）：按平台、岗位、公司、地点、分数、双休和风险标签组合筛选；支持**按公司聚类**、
  **全量 CSV 导出**（并保留单页 CSV/Markdown 导出）及 `J/K/E/Y/B` 单键极速筛岗。
- **站内企业档案与五维风控测评**：候选卡片直接展示本机采集的企业行业、规模、参保人数与 0–100 五维风险徽章，
  点击（或按 `E`）展开侧滑企业档案抽屉——聚合外包派遣、经营与参保、薪资工时、跨平台重发/调薪行为及黑名单口碑，
  自动生成可复制的**面试排雷必问清单**，支持四态立场标注与避坑备忘录（四平台同公司共享）、0-Token 粘贴企查查/天眼查文本解析归档、
  显式触发 AI 企业深评缓存及可选合规 HTTPS 工商 API 接入。
- **求职条件**：按双休、薪资月数、年终奖、年假、公积金和通勤等条件排序或严格筛选。原文含糊时标为待核实，可补充本人核实的结果。
- **四平台投递分析**：查看岗位明细、薪资有效样本和状态分布，按筛选条件导出。沟通、申请与本人登记的反馈分开看。
- **变化雷达**：按轮次查看新岗、薪资和 JD 变化，核对 HR 活跃记录与公司风险线索。
  已核实关闭的 BOSS 岗位暂停投递和普通跟进，保留历史和面试安排。
- **投递前核对**：定向操作按当前门槛复查岗位和实际使用的材料，发现变化时暂停。BOSS 可预留部分详情额度供投递前复核。沟通与申请分别计数、
  共用对外操作上限，查看详情另计。
- **BOSS 勾选投递**：整批预览话术与图片，可按 JD 补齐空稿，再确认启动。平台已代发时不重发文字。
  同岗回执不足的记录保留额度，批末集中核实，其余已确认岗位继续；遇到账号验证、限额或会话不明仍暂停。
- **防止重复沟通和申请**：已点击但结果不明的岗位不会被普通全选带回。先到原平台核实，确实需要再次尝试时，单独确认该岗和重复操作风险。本次另占额度。
- **可选 Jev 复评**：先独立判断，再对照建议。默认关闭，逐次确认才发送给外部服务，可能产生费用；不改写原分或自动投递。
- **区分未评分与不匹配**：服务异常、缺少资料或未开启评分时不填充达标分。
  未判定的岗位不会进入高分定向申请列表，平均分只统计有效评分。
- **追溯材料**：转入求职进度时保留首次操作时的匹配简历、开场白草稿和岗位说明。
  点击沟通或申请不代表平台收件。历史记录没有日期或材料证据时不会补造。
- **求职助理**（`/assistant`）：从候选进入指定岗位，获取简历修改建议、回复草稿和模拟面试题；支持勾选改写要点、在线替换指标占位符、
  单栏 A4 定制 PDF 预览/导出，以及一键保存为工作台定制简历副本。提交给招聘方前请核对所有经历、数字和附件。
- **桌面控制中心**：从「概览」打开工作台，在「平台与任务」切换平台。「设置」可切换主题、查看日志或记住关窗行为。

### 6. 本机访问和任务安全

- 安装版只加载安装包内页面，不继承开发代理的跨端口授权。
  受保护的候选、简历和配置接口需要通过本机访问码验证。
- `testArchitectureGuard` 检查数据访问分层、参数化查询及任务限额。
- 任务会检查黑名单和操作上限，遇到登录失效、页面验证或异常时应停止并由本人核查。
  前程无忧批量申请按剩余名额限制勾选，提交状态不明确时不会自动重复点击。

---

## 📦 方式一：下载 Windows x64 全功能桌面安装包（推荐）

1. 下载 [GetJob-2.8.8-full-windows-x64.msi][latest]。普通用户只需这一份文件。
   **安装包未做 Authenticode 签名**。请先对照[正式版说明][notes]核对 SHA-256；
   若系统提示未知发布者，不要关闭系统保护或在校验不一致时继续安装。
2. 升级前先在工作台导出 JSON，从托盘退出旧版，备份 `%APPDATA%\GetJob`。
   **从旧版升级前**，若在安装目录（默认 `%LOCALAPPDATA%\GetJob`）存放了自己的文件，请先移出。
   升级仍会调用旧包的卸载程序，v2.5.2 会递归清理该目录。
   不要用空白数据库模板覆盖现有数据库。旧版试用包和全功能版的数据目录不同。
3. 双击 MSI。首次安装可以更改目标文件夹，升级沿用原目录。核对确认页的路径和版本，安装后从桌面或开始菜单启动 GetJob。
   安装包自带 Java、Node 和 PDFBox；使用招聘网站还需本机 Chrome 或 Microsoft Edge。
4. 从控制中心打开工作台，默认地址是 `http://127.0.0.1:9527/`。首次使用先核对简历，
   再按需配置 AI、消息渠道和平台账号。先用「抓岗预览」核对结果，确认后再申请。

**检查更新：** 从 v2.6.2 起，全功能版可在「关于与更新」手动检查，或开启默认关闭的「自动检查更新」。
开启后会在启动时及运行中每 6 小时检查一次。发现新版时由你决定是否打开下载页，不会静默安装。
使用旧版时，请先从 [GitHub Releases](https://github.com/Doctoryian/get_jobs/releases) 手动升级。

### 安全卸载与重装

在桌面控制中心的「设置」中点「安全卸载」。若有抓岗、投递或排队任务，请先等它结束或点「全部停止」。
在应用里取消不会退出；选择「退出并继续卸载」后，程序关闭本地服务，再由 Windows 确认。
若在 Windows 确认框取消，程序仍已安装，可重新打开。完全退出后，也可用安装目录或开始菜单里的「卸载 GetJob」，
或从 Windows「已安装的应用」卸载。

自 v2.5.3 起，只移除安装包管理的程序文件、快捷方式与指向本安装的开机自启项。
**卸载不会清除隐私资料**：简历、投递记录、API 密钥、配置和登录资料仍在本机。请妥善保护备份；
工作台浏览器记录需另行导出 JSON。重装后使用原 Windows 账户，按需重新开启自启。

---

## 🛠️ 方式二：从源码本机运行（完整版）

### 环境要求

技术栈：[Spring Boot 3.5](https://spring.io/projects/spring-boot) ·
[Gradle 9.7](https://gradle.org/) · [SQLite 3](https://www.sqlite.org/) ·
[Patchright 1.62](https://github.com/Kaliiiiiiiiii-Vinyzu/patchright) ·
[Next.js 16](https://nextjs.org/) · [React 19](https://react.dev/)

- **JDK 21**（推荐 [Eclipse Temurin 21](https://adoptium.net/temurin/releases/?version=21)）
- **SQLite 空白模板** `db/getjobs.db.template`
- **Node.js 24 / pnpm**（编译前端和运行浏览器驱动）
- **可选 Python 3.11+**（替代 PDF 解析器需要 `pypdfium2` 和 `Pillow`）

### 第 1 步：克隆仓库

```bash
git clone https://github.com/Doctoryian/get_jobs.git
cd get_jobs
```

### 第 2 步：首次自动初始化空数据库（免手动下载模板）

首次执行 `.\start-local.ps1` 会从 `db/getjobs.db.template` 复制创建本机数据库。

- 初始平台选项来自内置模板，个人资料、密钥和登录信息需自行配置。
- **老用户升级切勿覆盖已有的 `db/getjobs.db`**，以免丢失已有配置、登录态与历史记录。

### 第 3 步：设置环境变量并启动

使用 32–128 位不含空格的可见 ASCII 字符作为本地访问码。可用以下命令生成，
只在本机私下查看并输入，不要写入代码、截图或分享给他人。

```powershell
$env:GETJOBS_LOCAL_ACCESS_CODE = [guid]::NewGuid().ToString('N')
```

默认使用内置 PDFBox。如需切换到可选的本机 Python 解析器：

```powershell
$pdfPython = 'C:\你的虚拟环境\Scripts\python.exe'
$test = 'from pypdfium2 import PdfDocument, raw; from PIL import Image'
& $pdfPython -I -B -X utf8 -c $test
if ($LASTEXITCODE -eq 0) { $env:GETJOBS_RESUME_PYTHON = $pdfPython }
```

在项目根目录运行启动脚本，然后访问 [http://127.0.0.1:9527](http://127.0.0.1:9527)：

```powershell
# 首次启动需要前端依赖及 Java 构建环境
.\start-local.ps1

# 修改前端代码或升级后需要重新构建前端时
.\start-local.ps1 -PrebuildFrontend
```

> 只想试跑本机工作台而不启动四平台组件时，先构建前端，再执行：
>
> ```powershell
> .\gradlew.bat --offline runLocalPreview
> ```

---

## ⚙️ 平台辅助说明与保守风控参数

> **账号安全**：请遵守招聘平台规则。优先在官方渠道自行投递，遇到验证请人工处理。
> 不要将本机服务暴露到公网。

### 平台配置要点

- **BOSS 直聘**（[`Boss.java`](src/main/java/com/getjobs/worker/boss/Boss.java)）：
  - 支持 AI 匹配度分析、打招呼和可选的图片简历。请通过页面上传，勿把简历放入源码目录。
  - 支持「向已沟通 Boss 再次发送消息」开关（默认关闭）及逐行随机跟进文本。
  - 聊天中识别到被拒信号时，自动写入公司级或「公司 + 岗位族（`company_role`）」黑名单，防止同类岗位重复投递。
- **猎聘**：建议先核对猎聘 App 的默认招呼语及账号状态。
- **前程无忧和智联招聘**：结合原站核对岗位、申请状态和回执。平台规则或页面可能改变。

### 保守安全护栏环境变量

以下是基础构造器的默认值；实际任务还会使用所选策略档位和本轮上限。

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `GETJOBS_SAFE_MAX_PER_RUN` | `30` | 单次任务最多处理的投递/打招呼次数上限 |
| `GETJOBS_SAFE_MAX_PER_HOUR` | `20` | 滚动 1 小时内最大操作次数上限 |
| `GETJOBS_SAFE_MIN_DELAY_SEC` | `8` | 两次操作之间的最小随机停顿秒数 |
| `GETJOBS_SAFE_MAX_DELAY_SEC` | `18` | 两次操作之间的最大随机停顿秒数 |
| `GETJOBS_SAFE_MAX_CONSECUTIVE_ERRORS` | `3` | 连续异常达到阈值后自动暂停并通知人工检查 |

---

## 🧪 开发者验证与桌面打包

以下命令要求已安装前端依赖及 JDK 21。启用离线模式前需已缓存构建依赖。

```powershell
# 1. 工作台测试、类型检查、静态导出与资源同步
Push-Location front
npm run test:workspace
npx tsc --noEmit
npm run build
node scripts/copy-dist.mjs
Pop-Location

# 2. 后端测试、访问控制、架构守卫及全功能桌面 JAR
.\gradlew.bat test testLocalAccess testArchitectureGuard fullDesktopBootJar

# 3. 验证已安装或解包的全功能版（Python 3.11+，只用隔离的合成数据）
python -B src/test/fixtures/full-desktop-smoke.py "$env:LOCALAPPDATA\GetJob"

# 4. 可选：另行构建轻量工作台 ZIP，不是上述全功能 MSI
.\gradlew.bat --offline desktopPortableZip
```

### 生成 Windows 全功能 MSI

使用 PowerShell 7.2+、Temurin 21.0.13.1+2、WiX 3.14、官方 Windows x64
Node.js 24.22.1（保留相邻的 LICENSE）和 [Apache 2.0 许可原文][apache]。
把以下环境变量分别指向 JDK 根目录、WiX 工具目录、node.exe 和许可文本文件。
先从干净源码构建上面的全功能 JAR，再执行：

```powershell
.\gradlew.bat installPatchrightDriver
$inputs = @{
    JdkHome = $env:JAVA_HOME
    WixBin = $env:WIX_BIN
    NodeExe = $env:NODE_EXE
    ApacheLicense = $env:APACHE_LICENSE
}
.\packaging\windows\package-full-msi.ps1 @inputs
```

本版默认输出到 `build/desktop-full/package-2.8.8/msi/`。脚本校验版本、驱动、运行时和空白模板，
不覆盖旧产物，不签名或发布。更换依赖后应先复核来源、许可和内容，再更新脚本的校验值。
构建时需要 Windows 自带的 cscript 与 MSXML 6；打包脚本检查最终 MSI，拒绝递归删除规则。
发版前在隔离环境验证升级后只有一条安装记录，取消时不丢自启，卸载和重装保留资料，并运行上述冒烟测试。

[apache]: https://www.apache.org/licenses/LICENSE-2.0.txt

---

## 界面预览

以下截图来自 v2.7.2，使用示例岗位和模拟登录状态。点击图片可查看原图。

| 桌面 · 概览 | 桌面 · 平台与任务 |
| --- | --- |
| [![浅色概览：简历、定时计划、投递用量和四平台状态](doc/imgs/desktop-overview.png)](doc/imgs/desktop-overview.png) | [![深色任务页：按平台预览、核对和投递岗位](doc/imgs/desktop-tasks.png)](doc/imgs/desktop-tasks.png) |

| 工作台 · 站内企业档案与五维风控 | 工作台 · Offer 横向对比与时薪计算器 |
| --- | --- |
| [![站内侧滑企业档案抽屉：五维风险评分、排雷必问清单、工商归档与避坑备注](doc/imgs/company-dossier.png)](doc/imgs/company-dossier.png) | [![求职进度 Offer 横向对比器：年现金、双边公积金、含股总包与通勤折算等效时薪](doc/imgs/offer-comparator.png)](doc/imgs/offer-comparator.png) |

| 工作台 · 导入与核对简历 | 工作台 · 候选岗位 |
| --- | --- |
| [![本机识别简历后核对文字并保存版本](doc/imgs/resume-import.png)](doc/imgs/resume-import.png) | [![筛选岗位，查看薪资变化、HR 活跃记录和黑名单提示](doc/imgs/candidate-radar.png)](doc/imgs/candidate-radar.png) |

---

## 📑 文档与更新日志

- [工作台详细使用指南（doc/workspace.md）](doc/workspace.md)
- [版本更新日志（doc/更新日志.md）](doc/更新日志.md)
- [问题反馈与建议（GitHub Issues）](https://github.com/Doctoryian/get_jobs/issues)
- [Windows 桌面版下载与更新说明][notes]

---

## 📄 项目许可与致谢

- **项目许可**：[PolyForm Noncommercial 1.0.0](LICENSE)，仅限非商业用途。
- **上游致谢**：感谢 [loks666/get_jobs][upstream] 与所有开源贡献者。
- **使用声明**：请遵守各招聘平台的用户协议与法律法规，妥善保管本地数据库、访问码与个人简历备份，切勿将任何个人隐私文件或 API 密钥提交至公开仓库。
