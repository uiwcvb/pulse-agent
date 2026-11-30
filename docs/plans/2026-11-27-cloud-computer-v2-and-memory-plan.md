# 云电脑 v2 & 记忆向量化系统 · 最终定稿方案

> **落盘日期**：2026-11-27  
> **严格承接全仓权威架构铁律**（`CODEBASE_MAP.md` · `server/memory_vault_seed/skills/project-architecture.md` · `server/data/memory_vault/skills/self_architecture.md`）：
> - 「看不见的地方做加法，看得见的地方做减法」，全端零 Emoji 污染，统一矢量图标；
> - **视觉直传铁律**：云电脑浏览器截图带 `0..1000` 归一化坐标尺 + `@eN` 角标直接送主模型，严禁二次转 OCR；
> - **98%+ L0 静态前缀 + 260s 保活 / 9 分钟全隐藏热压缩 + 5 表防腐记忆 + 2D 语义星图**；
> - **完整高颜值 Win11 统一桌面 + 云电脑内部稳定托管服务（不拆宿主机）+ 手机/电脑平等本地出口（当前聊天设备优先）+ 黑板脚本每日催促最近用云电脑的 Bot 自主清理小窝**。

---

## 一、全局拓扑总览

```mermaid
flowchart TB
    subgraph Clients["用户双端（手机 / 电脑完全平等 · 无需 Root）"]
        WinUI["高颜值 Win11 统一云桌面\n壁纸 · 毛玻璃任务栏 · 图标 · Chrome嵌窗 · 清晰终端 · 文件 · 我的服务 · 回收站"]
        MemBadge["记忆入口状态徽标 (!)\n未同步向量 / 待整理记忆时持续亮琥珀叹号，整理完成自动消失"]
        ExitPool["本地网络出口池 LocalExitPool\n路由顺序: ①当前正在聊天的设备 → ②另一在线已授权设备 → ③3秒回落VPS\n(默认关闭 · 仅80/443公网 · 端侧硬拦所有私有/局域网IP)"]
    end

    subgraph Brain["大脑中枢（Python FastAPI :18190 + Node DSH Sidecar :18199）"]
        Tools["14 正交工具\n• cloud: 极简可选 exit=vps|local (AI自判IP是否干净)\n• admin: 可控向量档位 / 记忆重整 / 重建向量\n• blackboard: 0-Token watch 磁盘水位脚本探针"]
        MemSys["全新 5+1 统一向量与压缩记忆体系\ncore_blocks(静态前缀) · entity_facts · entity_relations · episodes\n+ memories_v2(补齐向量!) · vault_notes(补齐向量!) → 2D 语义星图"]
        Proxy["PublicWebProxy\n(感知当前对话 source · 优先走发起聊天的设备出口)"]
    end

    subgraph CloudOS["AI 的稳定云电脑（proactive-desktop · 服务稳住云电脑内不拆宿主机）"]
        Core["常驻稳定内核（永不休眠 · 待机 <45MB）\n• 桌面状态/文件/无头 tmux PTY\n• 内部服务守护 ~/services/manifest.json（博客 + cloudflared 常稳）\n• 7天桌面回收站 (~/.trash)"]
        Browser["按需 GUI/浏览器子层（独立子进程组 · 默认15分钟智能保活）\n• L1: curl_cffi 轻量抓读 (~20MB)\n• L2: 极简 Xvfb + Patchright 系统 Chromium v154 真 Headful + 持久 Profile\n• DOM + 0..1000/@eN 视觉截图直传 + OS级 XTest 真实鼠标拖拽"]
        Sandbox["bwrap 零开销权限沙箱\n箱内全自由(512MB/无PIP_USER/可读mime.types) · 箱外硬隔离宿主机大脑与密钥"]
    end

    WinUI <--> Tools
    MemBadge <--> MemSys
    Tools <--> Core
    Core --> Browser
    Core --> Sandbox
    Browser --> Proxy
    Proxy -->|"默认 / 本地出口不可用"| VPSNet["VPS 直连"]
    Proxy -.->|"AI 自判 IP 不干净并传 exit=local"| ExitPool
    ExitPool -.-> RealNet["当前聊天设备真实宽带 / Wi-Fi / 5G 住宅 IP"]
```

---

## 二、云电脑 v2 定稿设计（四大模块）

### 1. 完整、高颜值的 Win11 统一桌面（绝不做零碎按钮）
- **视觉与交互**：景深质感壁纸（支持昼夜/自定义）、底部居中毛玻璃 Win11 任务栏、干净矢量图标（Chrome、我的文件、终端、我的服务、回收站）、标准窗口标题栏（最小化/最大化/关闭 `×`）、多窗口切换、右上角轻透明状态微件（状态、小窝磁盘水位、当前出口与服务绿灯）。
- **平时 `< 45 MB` 的秘密**：待机态（95% 时间）VPS 上 0 Xvfb / 0 Openbox / 0 `lxterminal`（省 107 MB）/ 0 Chromium；文件管理、高清原生终端（直连 `tmux` PTY）、我的服务、回收站直接以高清原生窗口呈现在同一张桌面上；双击 Chrome 或 AI 打开网页时，1–2 秒拉起极简 `Xvfb` + `Patchright` 真 Chromium **无缝嵌在桌面 Chrome 窗口中**。
- **服务不拆宿主机**：`proactive-desktop` 主核 + `~/services/manifest.json` 守护与浏览器子进程组硬隔离，博客（`8080`）与 `cloudflared` 永远稳住在云电脑里，浏览器休眠/崩溃/重启零影响。

### 2. 15 分钟智能保活 + 反风控 + 视觉直传浏览器
- **智能保活周期**：常规浏览默认 **`15 分钟（900s）`** 无操作才回收；以下场景自动续期保活：① 主人正在看画面或接管中；② 正在注册/等验证码（自动宽限至 `20 分钟`）；③ 页面仍在活跃交互；点 Chrome 窗口 `×` 关闭或纯后台只读快查完立刻释放；1H1G 极低内存兜底（可用 RAM `< 120 MB` 且闲置 `> 3 分钟`）时保留 Profile 与 Tab URL 优雅回收。
- **反风控与视觉双通道**：
  - **L1 `curl_cffi`（`~20 MB`）** 负责常规公开页快读；
  - **L2 `Patchright` + 系统 `/usr/bin/chromium` (v154) 真 Headful + 持久 Profile** 根除 `Runtime.enable` 特征，删掉 Playwright 冗余旧浏览器立省 `924 MB` 磁盘；
  - 截图外围绘 **`0..1000` 归一化刻度尺 + `@eN` DOM 交互角标**直接送当前主模型（对齐架构铁律 §1.2），CDP 找不到的 Canvas / ShadowDOM / 简单验证由 AI 看图定位 + OS 级 `XTest` 贝塞尔轨迹鼠标点击拖拽自行通过；复杂扫码/短信再由主人在桌面 Chrome 窗直接接管。

### 3. 「当前聊天设备优先」的平等本地出口池 (`LocalExitPool`) + 双端 UI
- **极简工具接口**：仅保留一个平时可完全省略的可选参数 **`exit?: "vps" | "local"`**（默认省略 = `"vps"`）；由 AI 自己结合网页报错/验证循环判断 VPS IP 是否干净、自主决定是否带 `exit="local"` 重试。
- **精确路由优先级（聊哪台优先走哪台！）**：
  1. **第一优先 · 当前正在聊天的设备**：发起本轮对话的 `source`（如手机 `phone` / `phone2` 或电脑 `pc` / `pc2`），只要该设备在线且已打开「允许云电脑借用本机网络出口」，**直接走当前聊天设备的真实网络**！
  2. **第二优先 · 同账户其他在线已授权设备**：若当前聊天设备未开启开关或暂时离线，自动切换到池内其他在线已授权的平等设备（如手机未开但家里 PC 在线，无缝走 PC）；
  3. **第三优先 · 3 秒无缝回落 VPS**：全部本地设备离线或超时，3 秒内回落 VPS 出口不卡死任务。
- **双端 UI 与统一安全红线**：
  - **Android 设置页 & PC 插件设置页**：均提供清晰美观的「云电脑本地网络出口」卡片（默认关闭开关、单次流量上限滑块默认 200 MB、仅 Wi-Fi 开关、本次会话流量统计）；
  - **云电脑 Win11 桌面任务栏**：右下角优雅展示当前出口图标与节点名（如 `VPS` / `当前手机出口` / `当前电脑出口`），悬停/点击可看实时流量并一键断开或切回 VPS；手机活跃转发时通知栏常驻「正在借用出口 · X MB [断开]」；
  - **安全铁律**：仅放行公网 `80/443`，**端侧 DNS 解析后硬拦截全部私有/局域网 IP**（`127/10/172.16/192.168/169.254/fc00::/7`），物理杜绝反扫家庭内网设备。

### 4. 黑板 0-Token 路径脚本巡检：磁盘水位高时每天 `@最近使用云电脑的 Bot` 自主清理小窝
- **走系统原生的 `blackboard(action="watch")` 脚本事件机制**：
  - 在云电脑部署一条内置的 0-Token 磁盘水位检查脚本探针（监测小窝所在分区使用率，默认触发水位 `>= 75%`）；
  - **水位健康（`< 75%`）**：脚本静默返回无触发，**0 Token、0 消息、零打扰**；
  - **越过水位（`>= 75%`）**：黑板脚本自动发帖 `@` **最近实际在云电脑干过活的 Bot**（记录最近调用 `cloud` 写文件/执行命令的 `bot_id`；无记录时回落默认主助手，亦支持 `cloud_keeper_bot_id` 手动指定；绝不 `@everyone`），并附精简「小窝磁盘体检单」（总水位、Top 目录体积、可清缓存、疑似旧临时/重复目录），**让 AI 自己动手整理自己的小窝**；
  - **没清理就每天提醒（`cooldown = 24h`）**：只要第二天磁盘水位仍未降回 `< 75%`，黑板每天再次发帖 `@` 催她收拾，**直到清理完水位降回安全线才自动停歇**；
  - **AI 清理守则 + 7 天回收站**：缓存与残留安装包（`.cache`、`.npm/_cacache`、`tmp/*`、`*.tar.xz`）可直接清扫；疑旧项目或重复备份目录**必须先移入桌面「回收站 (`~/.trash`)」保留 7 天**（运行中服务目录与 `memory_vault/` 硬编码写保护），主人随时可在桌面点开回收站一键还原。

---

## 三、全新统一记忆与向量化方案（结合架构 Skill + 5 表 + 压缩 + 2D 星图）

### 1. 现状实查出的 4 个精确断点
1. **63% 核心记忆没进向量、也没进 2D 星图**：`memory_vectors` 目前仅覆盖 `entity_facts`（487）+ `episodes`（86）= **572 条**；**`memories_v2`（979 条）与 `vault_notes` 笔记目前 0 向量**，且 `memory_vector_space.py` 写了 `if len(items) < 8:` 才展示 `memories_v2`，导致星图里经验彻底隐身。
2. **2D 星图统计键错位 Bug**：`memory_vector_space.py` 读 `t_stats.get('episodes', 0)` / `t_stats.get('vectors', 0)`，但 `tables.stats()` 实际返回 `active_episodes` / `active_vectors`。
3. **跨模型余弦门槛写死且与字面分硬加**：`memory_tables.py` 写死 `sim > 0.35` 且 `total = lex + v_sim * 10.0`，`memory_vector_space.py` 连边写死 `sim_floor = 0.56`。
4. **切模型/有未整理记忆时用户无感知**：缺乏全端持久状态提示。

### 2. 向量模型分档体系（设置页可视化开关 + `admin` 工具 AI 自主可控）

所有档位配置专属校准阈值 `min_sim`（召回）与 `edge_sim`（2D 星图连边），支持设置页切换及 `admin(op="config"|"memory_ops")` 自主调控：

| 档位 ID | 模型 | 维度 / 最大长度 | 活跃峰值 RAM (5m闲置→0MB) | 校准阈值 `min_sim` / `edge_sim` | 适用条件与定位 |
|---|---|---|---:|---|---|
| **`local_gte_multilingual_base`** *(🆕 线上先默认启用)* | `Alibaba-NLP/gte-multilingual-base` INT8 ONNX | 768d / **8192 长文** | ~360 MB | `0.48` / `0.62` | **当前 2H6G（及 2H2G+）纯本地首选**：中英混写、代码术语、长笔记不截断，5 分钟自动卸载归 0MB。 |
| **`local_dmeta_zh_small`** | `Dmeta-embedding-zh-small` INT8 ONNX | 768d / **1024 长文** | ~170 MB | `0.55` / `0.66` | **1H1G 小鸡纯本地首选**：1024 长文、中文检索 67.7，1H1G + zram 稳跑。 |
| **`local_gte_base_zh`** | `bge-base-zh-v1.5` INT8 ONNX | 768d / 512 | ~240 MB | `0.56` / `0.68` | 纯中文高频对话快速本地档（C-MTEB 69.5）。 |
| **`local_gte_small_zh`** | `gte-small-zh` INT8 ONNX | 512d / 512 | ~105 MB | `0.58` / `0.68` | 极简兼容旧档。 |
| **`api`** | 外接 `/v1/embeddings`（推荐 `Qwen3-Embedding-0.6B/4B` 或 `BAAI/bge-m3`） | 自适应 / 8192–32K | **0 MB** | `0.42` / `0.58` | **零内存满血档**：断网自动回落 FTS5+实体，永不阻塞聊天。 |
| **`off`** | 关闭向量 | — | 0 MB | — | 仅查表 + FTS5 + 实体关联。 |

### 3. 检索、2D 星图与「未整理 `!` 叹号」持久状态机
- **四源全向量 RRF**：`memories_v2` + `vault_notes` 全量接入 `memory_vectors`，每轮复用 1 次 `shared_q_vec`（`< 2 ms`），以「模型校准 `min_sim` + 峰顶窗口 `top1 - 0.14` + 标准 RRF」取代粗暴线性相加；写入/压缩沉淀异步增量入向量。
- **2D 星图升级**：修复统计键错位 + 放开 `memories_v2` 展示 + 语义连边吃校准 `edge_sim` 与分位数自适应。
- **全端 `memory_attention` 叹号 (`!`) 机制**：
  - 随 `/api/status`、`/api/sync`、`/api/memory/vector-space` 下发 `needs_attention` / `unvectorized_count` / `pending_legacy_count` / `reason`；
  - 只要存在未向量化记忆、切换模型待重算、或有未归并旧 `memories_v2`，**Android 端（首页设置角标 + 设置/抽屉「向量记忆空间」入口）与 PC 端（顶栏 `#dsb-btn-vault`）持续亮起琥珀色 `!` 叹号**；
  - 点进记忆空间顶部提供 **「一键同步向量」** 与 **「深度整理记忆（8 阶段自动子任务 + 一键回滚）」**；全部整理同步完成后叹号自动消失。

---

## 四、分阶段实施路线（每步 `pytest` + 真实端到端验收）

1. **Phase 1 · 云电脑稳态底座 + `bwrap` 沙箱松绑 + Bug 箱 P0 清零 + 黑板磁盘巡检脚本**
   - `proactive-desktop` 内部纳管 `~/services/manifest.json`（博客 + `cloudflared`）+ `bwrap` 沙箱修清 `R-1/R-4/R-5/R-6` + 修 `R-2` `cloud(op="shell")` 伪成功 + 补 `memory` 参数容错；
   - 落地 7 天桌面回收站 (`~/.trash`) + 黑板 0-Token `watch` 磁盘水位（`>= 75%`）每日 `@最近用云电脑的Bot` 脚本。
2. **Phase 2 · 云电脑 `< 45 MB` 待机瘦身 + 15 分钟保活双通道浏览器（DOM + `0..1000` 视觉直传）**
   - 去掉常驻 Xvfb / Openbox / `lxterminal`，接入 `curl_cffi` L1 + `Patchright` 系统 Chromium v154 L2（默认 **15 分钟**智能保活 + 活跃续期，清掉 `924 MB` 冗余 Playwright 浏览器）；
   - 落地 `0..1000` 坐标尺 + `@eN` 视觉直传主模型 + OS 级 `XTest` 拟人点击拖拽；工具预留极简可选 `exit?: "vps" | "local"`。
3. **Phase 3 · 全新记忆向量化升级 + `local_gte_multilingual_base` 上线 + 2D 星图修复 + 叹号状态后端**
   - 新增 `local_gte_multilingual_base` INT8 档位与全档校准 `min_sim` / `edge_sim`，打通设置项与 `admin` 双控；
   - `memories_v2` + `vault_notes` 全量接入 `memory_vectors`、校准 RRF 融合与增量入向量；修复星图统计与经验隐身；
   - 上线 `memory_attention` 状态探针 + `/api/memory/reindex-vectors` 一键同步接口，并在线上切入 `local_gte_multilingual_base` 实测验收。
4. **Phase 4 · 高颜值 Win11 统一桌面 UI + 全端 `!` 叹号与设置页 + 手机/电脑平等本地出口池 (`LocalExitPool`)**
   - 手机端与 PC 端翻新为高颜值毛玻璃 Win11 统一桌面；
   - 手机端与 PC 端落地记忆入口 `!` 叹号、向量分档设置卡片、以及「当前聊天设备优先」的平等本地出口中继（端侧硬拦私有 IP + 流量封顶 + 一键断开）。
