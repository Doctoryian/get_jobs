# Get Job 系统概要设计（历史方案与当前本机边界）

---

## 1. 系统概述

### 1.1 背景与目标

> 本文是早期架构设计草案，不是当前启动或发版手册。当前产品以本机桌面控制中心和嵌入式工作台为准；如与源码、doc/workspace.md 或发行包冲突，以后者为准。

**Get Job** 是基于 **Spring Boot + Next.js + Playwright** 的本机求职工作台，主应用入口为 `com.getjobs.GetJobsApplication`。

抓岗预览不发消息、不申请职位。没有配置 AI 密钥也可先预览，再在「无 AI · 本人核对」中勾选岗位，整批核对账号和材料后发起沟通或申请。
按规则执行和定时外发须另行确认，不能用来跳过无 AI 清单核对。启动任务不代表平台已接收，结果以回执为准。

### 1.2 系统总体目标

* 提供四个平台的本机任务能力（BOSS、51Job、猎聘、智联；不包含拉勾）
* 支持单用户本机任务配置、Cookie 管理、可选 AI 打招呼语生成
* 实现任务状态实时回传（SSE）
* 使用 SQLite 管理任务与配置，保证部署简洁、安全可控

---

## 2. 系统总体架构

系统采用 **三层分离架构**：

```text
┌──────────────────────────────────────────┐
│ 前端层（Front） - Next.js, 静态产物（同源）     │
│  - 任务创建、投递监控、配置管理界面      │
└──────────────────────────────────────────┘
                 │ HTTP / SSE
                 ▼
┌──────────────────────────────────────────┐
│ 后端层（API） - Spring Boot 3.5.7, 127.0.0.1:9527 │
│  - 任务调度、数据库访问、状态推送        │
│  - 整合 Worker 模块执行自动化逻辑        │
│  - 提供 REST / SSE 接口供前端使用        │
└──────────────────────────────────────────┘
                 │ 内部模块调用
                 ▼
┌──────────────────────────────────────────┐
│ 执行层（Worker） - Java + Playwright     │
│  - 负责自动登录、岗位抓取、智能投递      │
│  - 每个平台封装为独立模块（boss、51等） │
│  - 提供 Runner 接口供 Spring 调度        │
└──────────────────────────────────────────┘
```

---

## 3. 模块划分（早期设计，非当前接口清单）

### 3.1 前端（Front）

| 模块 | 技术 | 功能 |
| --- | --- | --- |
| **任务中心** | Next.js + React | 用户选择平台、关键词、城市并创建任务 |
| **执行监控** | SSE + React 状态流 | 实时显示投递进度与结果 |
| **配置管理** | 前端调用后端 Config API | 管理 API Key、Cookie、代理配置 |
| **任务日志** | Tail 模式 | 展示执行结果、错误、时间统计 |

**端口：** 127.0.0.1:9527；前端开发端口仅由本机开发脚本决定。
**交互方式：**

* 早期路由示例仅供历史参考；当前 API 以源码 Controller 和发行包内同源路由为准。

---

### 3.2 后端（API）

模块 · 主要类 · 职责：

* **JobController**：接收前端任务请求、分配任务 ID、落库；
  主要类：`com.getjobs.com.getjobs.run.api.controller.JobController`
* **WorkerController**：提供执行触发入口；
  主要类：`com.getjobs.com.getjobs.run.worker.controller.WorkerController`
* **WorkerService**：调度各平台执行器（Runner）；
  主要类：`com.getjobs.com.getjobs.run.worker.service.WorkerService`
* **Database 模块**：存储任务、配置、日志、黑名单；
  主要类：SQLite（持久层方案待定：JDBC/JOOQ/MyBatis-Plus）
* **SSE 模块**：向前端推送任务状态；
  主要类：Spring MVC SSEEmitter
* **ConfigService / CookieService**：写入同一个 SQLite 数据库；
  主要类：全功能版分别管理服务配置和平台登录 Cookie

**端口：** 127.0.0.1:9527
**职责：**

* 提供统一任务入口；
* 管理 SQLite 文件数据库；
* 控制 Worker 执行；
* 推送实时状态流至前端。

---

### 3.3 执行层（Worker）

| 子模块 | 功能 | 主要类 |
| --- | --- | --- |
| **boss/** | Boss直聘自动化逻辑 | `Boss.java`, `BossConfig` |
| **job51/** | 前程无忧 | `Job51.java`, `Job51Config` |
| **liepin/** | 猎聘 | `Liepin.java` |
| **zhilian/** | 智联招聘 | `ZhiLian.java` |
| **ai/** | AI 打招呼语 | `AiService` |
| **utils/** | 通用工具类 | `PlaywrightUtil`, `JobUtils`, `Bot` |
| **core/** | 调度接口层 | `BossRunner`, `Job51Runner` 等 |

**技术栈：** 全量使用 Playwright；不再依赖 Selenium/chromedriver。

**执行逻辑：**

1. 初始化浏览器上下文；
2. 登录目标平台；
3. 抓取岗位列表；
4. 过滤黑名单、判断薪资；
5. 预览到此结束；外发任务须检查账号、额度和操作材料；
6. 按平台发起沟通或申请，分别记录回执、拒绝或待核实状态。

---

## 4. 数据库设计（SQLite）

### 4.1 凭据所在的数据库（默认路径）

* 全功能版从源码启动：`./db/getjobs.db`；
  Windows 安装版通常为 `%APPDATA%\GetJob\db\getjobs.db`，可由 `GETJOBS_DATA_DIR` 指定数据根目录。
* Windows 独立工作台（便携版）：`%LOCALAPPDATA%\GetJob\workspace.db`。

### 4.2 主要表结构（任务表为早期示例；凭据表见第 6 节）

表名 · 用途 · 主要字段：

* `task`：投递任务表；
  主要字段：`id`, `platform`, `payload_json`, `status`, `created_at`
* `run`：运行实例表；
  主要字段：`id`, `task_id`, `status`, `started_at`, `finished_at`
* `run_event`：运行事件表；
  主要字段：`id`, `run_id`, `level`, `code`, `message`, `data_json`, `ts`
* `job_result`：投递结果表；
  主要字段：`id`, `run_id`, `platform`, `jobTitle`, `company`,
  `success`, `salary`, `city`, `recruiter`, `msg`, `href`, `ts`
* `config`：全功能版 AI 服务商及通知配置；
  主要字段：`config_key`, `config_value`, `updated_at`
* `cookie`：全功能版平台登录 Cookie；
  主要字段：`platform`, `cookie_value`, `updated_at`
* `gj_desktop_config`：独立工作台 AI 服务商及通知配置；
  主要字段：`config_key`, `config_value`, `updated_at`

### 4.3 安全策略

* 凭据与其他应用数据共用所在版本的数据库。复制数据库或备份也会复制其中的凭据。
* 仓库忽略运行时的 `*.db`、`*.db-wal`、`*.db-shm` 和 `*.db-journal`；Git 忽略规则不提供加密或访问控制。

### 4.4 运行模式（原设计目标）

* 单文件 SQLite（默认）
* WAL 模式开启，提高并发性能
* 定期执行 `VACUUM` 优化文件体积

---

## 5. 任务执行流程（历史示例）

```text
当前页面不使用本文早期的任务路由示例；请以候选池和桌面控制中心的确认流程为准。
Spring Boot 创建 runId ▶
保存任务与运行记录到数据库 ▶
WorkerService 调用对应 Runner ▶
Runner 执行 Playwright 自动化投递 ▶
Runner 通过事件流 emit 上报进度与结果 ▶
数据库更新状态与结果 ▶
SSE 推送前端 ▶ 前端刷新任务状态
```

**RunID 格式：**

```text
{PLATFORM}-{yyyyMMdd}-{HHmmss}-{SEQ}
例如：BOSS-20251028-153010-001
```

---

## 6. 配置与安全设计

### 6.1 服务凭据来源

* 在「AI 与通知」保存的 AI 服务商密钥和通知凭证由后端写入 SQLite。
* Jev 复评密钥从进程环境变量 `TYPESAFE_API_KEY` 读取，设置页只保存启停偏好，不将该密钥写入数据库。

### 6.2 凭据写入路径

* `AiProviderSettings` 和 `NotificationService` 通过 `AppConfigStore` 保存配置。
  全功能版由 `ConfigService` 写入 `config.config_value`，
  独立工作台由 `DesktopConfigRepository` 写入 `gj_desktop_config.config_value`。
* 全功能版由 `PlaywrightManager` 将平台 Cookie 序列化为 JSON，
  再由 `CookieService` 写入 `cookie.cookie_value`。

### 6.3 敏感信息与加密

* 上述 AI 服务商密钥、通知 Webhook、Token 和平台 Cookie **以明文保存**。
  设置页不回显已保存的凭据，不代表数据库已加密。当前实现未启用 SQLCipher，也未对这些字段做应用层加密。
* 全功能版卸载会保留个人资料；删除便携版程序目录也不会清除工作台数据库。请勿分享数据库及其备份。
  设备转交他人前，应在相应服务中撤销密钥、使登录会话失效，并妥善处理本机资料和备份。

### 6.4 资源与路径规范

* 城市/行业编码等静态资源通过 classpath 读取，避免硬编码源码路径。
* 平台登录 Cookie 的数据库路径见第 4.1 节。
* 日志目录：`./target/logs`，文件名通过系统属性 `log.name` 区分模块。

### 6.5 不再使用项

* 不再加载 `config.yaml`/`.env`；相关依赖与文档将移除或标注过渡。

---

## 7. 系统运行模式（早期规划，非部署说明）

| 模式 | 描述 | 使用场景 |
| --- | --- | --- |
| **开发模式（单进程）** | Worker 嵌入 Spring Boot | 本地调试 |
| **生产模式（双进程）** | Worker 独立运行（端口 5668） | 部署分布式执行 |
| **独立 Worker 模式** | 直接运行 Runner 类 | 单机批量任务 |

---

## 8. 日志与监控（早期规划）

| 模块 | 日志位置 | 说明 |
| --- | --- | --- |
| Playwright | `./target/logs` | 按 `log.name` 生成平台独立日志 |
| API | `./target/logs` | 统一由 logback 滚动输出 |
| SSE 通信 | 内存流 + 数据库事件 | 实时任务状态与关键节点追踪 |
| 报错记录 | 数据库 `run_event/job_result` | 用于前端展示与审计 |

---

## 9. 可扩展性设计（早期规划）

| 扩展方向 | 内容 | 说明 |
| --- | --- | --- |
| 新增平台 | 新建模块 `com.getjobs.run.worker/newsite` | 实现 Runner 接口即可接入 |
| 数据分析 | 对接 DuckDB / PostgreSQL | 支持批量投递统计 |
| 安全加密 | 未来可评估 SQLCipher（未实现） | 降低数据库副本泄露风险 |
| 调度系统 | 支持 Quartz / Redis 队列 | 异步并行执行任务 |
| 容器化部署 | Dockerfile + Compose | 一键启动全栈环境 |

---

## 10. 总结（早期方案）

| 模块 | 技术栈 | 特点 |
| --- | --- | --- |
| 前端 | Next.js + React | 动态交互、SSE 实时推送 |
| 后端 | Spring Boot 3.5.7 +（持久层方案待定） | 调度、数据库、状态服务 |
| 执行层 | Java + Playwright | 多平台自动化脚本 |
| 数据层 | SQLite | 凭据为明文，保护范围见第 6.3 节 |

---

## 11. MVP 范围与里程碑（历史记录）

### 11.1 MVP 范围（本次改造目标）

* 平台覆盖：Boss、猎聘、智联、51job 全部基于 Playwright 的 Runner。
* 配置：提供 Config API 读写数据库配置；服务凭据来源见第 6.1 节。
* API：`POST /runs`、`GET /runs/{id}/events`(SSE)、
  `GET /runs/{id}/results`、`GET/PUT /config`。
* 事件：统一 `RunEvent` 模型，Runner 通过 emit 上报，SSE 推送前端并入库。
* 数据：SQLite 初版表（task/run/run_event/job_result/config_*）。
* UI：任务创建页、运行详情（SSE）、结果列表。

### 11.2 非目标（MVP 暂不覆盖）

* 分布式/消息队列、容器化编排、复杂统计报表、全自动过人机验证。

### 11.3 里程碑

* 里程碑1：Runner SPI 与最小 API 打通（Boss/猎聘接入事件流，SQLite 建表与入库）。
* 里程碑2：Next.js UI 三页上线；智联/51 完成 Playwright 迁移；移除 Selenium 依赖与文档。
* 里程碑3：稳定性与风控兜底、日志与快照规范完善、文档与目录最终对齐。

---

## 12. 本机工作台与静态资源（当前）

* 全功能安装版：`npm.cmd --prefix front run build:prod` 使用 `next build` 静态导出，
  将 `front/out/` 复制到 `src/main/resources/dist/`。
  Gradle `fullDesktopBootJar` 的入口是 `com.getjobs.FullDesktopLauncher`，
  默认在 `http://127.0.0.1:9527/` 提供页面与同源 `/api/`，不作为公网服务。
* 便携版：Gradle `buildDesktopFrontend` 使用 `GETJOBS_DESKTOP_EXPORT=1` 导出到
  `front/build/desktop-export/`。
  `desktopBootJar` 以 `com.getjobspreview.DesktopLauncher` 为入口，
  不包含招聘平台执行器。抓岗和申请需使用全功能安装版。
* 本机开发：`front/server.config.js` 默认使用 `127.0.0.1:6866`。
  `front/next.config.ts` 仅在开发模式将 `/api/:path*` 代理到本机 9527 端口；
  `front/lib/api.ts` 使用同源路径，不需要开放跨域访问。
