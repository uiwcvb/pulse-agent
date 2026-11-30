# Unified Memory v3 · 3 层单一真相源与 8 分钟增量闭环方案

> **落盘日期**：2026-11-28  
> **核心目标**：彻底根治「多桶割裂、截断失忆（忘了长期习惯/用药）、派调研前忘了已有底牌（已有外部账户）」，充分利用 **8 分钟闲置增量整理 (`sleep_time_consolidate`)**，在保持 98%+ KV Cache 命中率的同时实现全入口零盲区记忆。

## 1. 三层单一真相源分工
- **L0 · 常驻核心大脑 (`core_blocks` + 镜像 `memory_vault/profile/core_memory.md`)**
  - 固定 5 个精简槽位，总字数硬控 `<= 2200` 字、**原地覆写、永不截断**：
    - `identity_rules`：称呼、雷区、工作铁律
    - `user_profile`：基本身份（学校/年级/专业/常驻地）
    - `life_dossier`：**健康与长期用药、已有核心金融/平台账户、稳定生活习惯**（绝不赌向量撞大运）
    - `active_projects`：当下活跃主线决策与项目（`<= 5` 条）
    - `recent_state`：近 72 小时动态滚动状态（过期自动踢出）
- **L1 · 唯一结构化长期记忆库 (`entity_facts` + `entity_relations` + `episodes` + `memory_vectors`)**
  - 8 分钟增量整理与显式写入全部唯一落盘到 L1（走 4 路归并 `ADD/UPDATE/SUPERSEDE/NOOP`），**停止继续往旧 `memories_v2` 双写**；
  - 向量采用 `bge-base-zh-v1.5` (`local_gte_base_zh`)，5 分钟闲置卸载 + 冷态首句同步等 `0.87s` 必召回 + 热态 `36ms` + 保序排队零丢单入库。
- **L2 · 纯文档档案库 (`memory_vault/`)**
  - 回归纯粹的长笔记、调研报告、技术方案与课表仓库，不再与结构化事实表争当事实真相源。

## 2. 8 分钟增量整理（`sleep_time_consolidate` v3）一次完成 4 件事
1. 提取结构化 `facts` / `relations` / `episode` 唯一归并入 L1（杜绝 `特征_sha1` 垃圾键）；
2. 若涉及健康/长期用药、已有核心账户、身份变更、主线决策或近 72h 状态，直接原地精炼更新 L0 `core_blocks` 并镜像到 `profile/core_memory.md`；
3. 同步兼容更新置顶与跟进待办，并清除已完成/已了解项；
4. 立即对齐本批新增 L1 向量，保持 100% 覆盖无叹号。

## 3. 全入口统一读取 + Verify-Before-Act 开口/派活前自检
- **好奇心引擎 (`curiosity_engine.py`)**：废除 `raw_imp[:1800]` 粗暴截断，改为注入**完整 L0 `core_blocks`** + 发问前用近期对话主题跑一次本地 `36ms` L1 向量/事实自检（库里已有答案时禁止当作未知反问，改为自然跟进）。
- **子任务系统 (`subtask_runner.py`)**：调研/执行子任务启动前，自动注入 **L0 核心底牌 + `goal` 本地 L1 预检命中事实**，杜绝未查自家档案就白跑 40 步调研。
