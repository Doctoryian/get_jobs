---
layout: home
# Public project homepage using the default VitePress home layout.

hero:
  name: "Get Jobs"
  text: "个人求职工作台与本地求职助手"
  tagline: "先决定是否值得投，再有节奏地投递与跟进<br>v2.5.1 BOSS 深度减噪防风控 · 养号恢复期护栏 · Chrome/Edge 零门槛自动回退"
  actions:
    - theme: brand
      text: 📦 下载 Windows 桌面版
      link: https://github.com/Doctoryian/get_jobs/releases
    - theme: alt
      text: ⭐ GitHub 仓库
      link: https://github.com/Doctoryian/get_jobs

features:
  - icon: 🎯
    title: 跨平台候选总池与漏斗分析
    details: 统一汇总 BOSS、猎聘、51job、智联抓岗与 AI 0–100 证据流打分，内置 0-Token 福利/红旗标签、多简历自动路由、勾选定向投递与防注入 CSV/MD 导出。
  - icon: 🤖
    title: 交互式 AI 求职助理
    details: 内置单岗定向改简历（强零编造护栏）、HR 3 风格高情商回复起草器与 AI 模拟面试官（5 道追问题 + STAR 法则点评）。
  - icon: 🛡️
    title: 深度减噪防风控与养号护栏
    details: BOSS 点击前 DOM 预过滤免发详情请求、分段按需加载、跨轮 1 小时详情点击与单次时长上限、养号恢复期档位与异常 2 次即时熔断，绝不绕过验证码。
  - icon: 📢
    title: 统一多渠道通知与微信遥控
    details: 支持微信 ClawBot（iLink 扫码自动续期 + 本人白名单遥控指令）、飞书应用/群机器人与企业微信，支持夜间勿扰与告警穿透。
  - icon: 🖥️
    title: Windows x64 全功能桌面控制中心
    details: 内置 JDK 21 与纯 Java PDFBox，单窗口秒开、自绘圆角弹窗、三态托盘图标与 64KB 实时日志抽屉；数据独立保存在 %APPDATA%\GetJob。
  - icon: 💼
    title: 个人求职工作台与简历核对
    details: 覆盖今日必跟进、岗位雷达、PDF/长图 PNG 简历本机 OCR 导入、同司同类拒投过滤、人工投递留痕与近 7 天复盘。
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
