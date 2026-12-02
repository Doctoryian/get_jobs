---
layout: home
# Public project homepage using the default VitePress home layout.

hero:
  name: "Get Jobs"
  text: "个人求职工作台与本地求职助手"
  tagline: "先决定是否值得投，再有节奏地投递与跟进<br>Windows 桌面独立版 · 同司同类拒投过滤 · 多渠道统一通知"
  actions:
    - theme: brand
      text: 📦 下载 Windows 桌面版
      link: https://github.com/Doctoryian/get_jobs/releases
    - theme: alt
      text: ⭐ GitHub 仓库
      link: https://github.com/Doctoryian/get_jobs

features:
  - icon: 💼
    title: 个人求职工作台
    details: 离线可用「体验示例」，覆盖今日必跟进、岗位雷达、PDF/图片简历识别导入、人工投递留痕与近 7 天复盘，不自动投递。
  - icon: 🚫
    title: 同司同类拒投自动跳过
    details: 工作台与后端四平台双端联动，某公司某类岗位被拒后自动跳过同公司同类型其他岗位，避免重复投递与无效沟通。
  - icon: 📢
    title: 统一多渠道消息通知
    details: 支持微信 ClawBot（iLink 扫码 / 网关）、飞书应用机器人、飞书群机器人与企业微信群机器人，支持 AI 汇总改写与降级原文发送。
  - icon: 🛡️
    title: 安全分层与保守护栏
    details: 本机回环绑定、本地访问码、SSRF 白名单、SQL 全量下沉 Mapper 与自动化防注入守卫，遇验证码自动暂停通知人工接管。
  - icon: 🖥️
    title: Windows x64 独立桌面包
    details: 内置 JDK 21 运行时与系统托盘常驻，支持公开查更提醒（不传求职资料、不自动安装），数据独立保存在本机目录。
  - icon: 💾
    title: 本机数据持久化
    details: 基于 SQLite WAL 模式存储配置、简历确认版与投递记录，所有求职资料保留在本机，支持 JSON 备份迁移。
---

<div style="text-align: center; margin-top: 2rem;">

### 📊 项目状态与技术栈

<div class="readme-badges">

<!--@include: ./snippets/badges.md-->

</div>

</div>

---

## 🖥️ 看得见的求职工作台

从岗位筛选、简历核对、人工留痕到平台分析，全部在本机网页端完成。

![Get Jobs 运行日志](/images/运行日志.png)

[浏览全部界面截图 →](/guide/screenshots) · [了解完整功能 →](/guide/introduction)

::: warning 使用前先了解
Windows 桌面版专注个人求职工作台，不包含自动投递。源码完整版保留 BOSS 直聘、猎聘、前程无忧、智联招聘本地辅助配置与安全频控护栏，建议以手动投递为主、PC 工具作辅助。本项目基于 [loks666/get_jobs](https://github.com/loks666/get_jobs) 维护，沿用 `PolyForm Noncommercial 1.0.0` 协议，仅限免费非商业使用。
:::

## ⚡ 快速启动（源码版）

```powershell
# 1. 克隆仓库
git clone https://github.com/Doctoryian/get_jobs.git
cd get_jobs

# 2. 放置数据库模板至 db/getjobs.db，并设置本地访问码（32-128 位可见 ASCII）
$env:GETJOBS_LOCAL_ACCESS_CODE = '请替换为32到128位随机可见ASCII访问码'

# 3. 启动本地服务（默认 http://127.0.0.1:9527）
.\start-local.ps1
```

::: tip 💡 提示
如果只需要个人求职工作台，推荐直接从 [Doctoryian/get_jobs Releases](https://github.com/Doctoryian/get_jobs/releases) 下载 Windows x64 安装包或便携包，开箱即用。
:::
