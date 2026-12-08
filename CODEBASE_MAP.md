# Proactive Personal Agent · Codebase Map & Variable Registry (`v4.0.47` / Build 135)

> 本文件为全仓单一权威结构图谱 (`scripts/verify_codebase_map.py` 自动化校验 100% 文件覆盖与 0 废弃引用)。
> 架构已升级为 **Python FastAPI Gateway + 官方 `@deepseek-ai/*` (`0.2.2-rc.1`) Node DSH Brain Sidecar** + **14 项精炼正交工具（`cloud` 真 CDP 快读+反证防假成功+自动释放临时浏览器）** + **自动 5 条向量召回直出 UI (`vector_recall`)** + **极简完整时间锚点 (`[26-11-25三22:35]`)** + **全隐藏压缩 + 单条引用上下文/压缩遥测 (`ctx_tokens`/`compacted_before`)** + **单调 `client_epoch` & 本地 `Intent Outbox` 秒撤** + **1:1 无边框黑白苹果风 + 真实共享飞行大动效 + `HorizontalPager` + `panelStack` 返回栈**。

---

## 0. Privacy & Zero-Leak Iron Rules (Mandatory for All Agents & Contributors)

> 完整规范见 [AGENTS.md](AGENTS.md) 与 [docs/PRIVACY_RULES.md](docs/PRIVACY_RULES.md)。违反以下任意一条将直接被静态门禁拦截：

1. **Zero Real PII / Logs in Repo**：严禁向代码、测试（`server/tests/`）或文档（`docs/`）粘贴真实聊天记录、真实邮箱、真实 OTP 验证码、真实医疗/金融/身份信息、真实手机型号或真实出行路线；一律使用合成占位数据（`example.com` / `user@example.com` / `TestBrand` / `TestPhone-X1` / `东站-南站`）。
2. **Zero Hardcoded Infrastructure or Local Paths**：严禁硬编码公网 IP（含裸 IP 与正则转义 IP）、私有域名、SSH 别名/跳板机或本机 Windows/macOS 绝对路径（`<drive>:\Users\<username>\...`、`file:///<drive>:/...`）；部署配置统一走环境变量或 `.gitignore` 忽略的 `private/`。
3. **Zero Secrets / DBs / Artifacts Committed**：严禁提交 `.env`、`private/`、私钥/证书、真实 API Key/Token、APK 或 SQLite 数据库（`*.db` / `*.sqlite*` / `data/`）。
4. **Mandatory Pre-Commit Gate**：每次 `git commit` / `git push` 前必须跑通 `pytest server/tests/test_no_toxic_limits_guard.py` 与 `python scripts/verify_codebase_map.py`。

---

## 1. Architecture & Measured Memory/Storage Comparison (Cloud Server Baseline Telemetry)

| 运行组件 / 路径 | 实测常驻内存 (RSS) / 磁盘占用 | 角色说明 |
| :--- | :--- | :--- |
| Legacy Python `uvicorn main:app` (`:18190`) | **210,968 KB (~206 MB RSS)** | 网关、SQLite WAL 状态、加密信封、WS 推流、工具执行与传统大脑兜底 |
| Official `@deepseek-ai/*` (`0.2.2-rc.1`) Node DSH Sidecar (`:18199`) | **~80–135 MB RSS** (`Node v22.23.4`) | 官方 Cordis Kernel + AgentLoop + JsonlPersistence + CompactionEngine (`server/dsh_brain/`) |
| `computer_runtime.py` | **125,236 KB (~122 MB RSS)** | 24/7 云电脑隔离守护进程 |
| `Xvfb :91` | **81,600 KB (~80 MB RSS)** | 云电脑虚拟 X11 显示服务 |
| `/opt/proactive-agent` 磁盘分布 | **4.4 GB Total** | `cloud-computer` 2.0G · `data` 490M · `dist` 136M · `venv` 118M · `server` 29M |
| Cloud Host RAM 余量 | **5931 MB Total / 2188 MB Used / 3743 MB Available** | 双引擎并行后仍有 >3.5 GB 充裕内存，Node 原生 ReAct 循环与 KV 压缩可显著降低状态漂移 |

### Cross-Service Turn Loop
1. 客户端（Android 原生 / Desktop `dsh-plugin`）通过 HTTPS `/api/secure` 或 WS `/ws/client` 发送 `POST /api/chat` 到 `server/main.py` (`:18190`)。
2. 当 `BRAIN_ENGINE=dsh`（或 `auto` 且 Sidecar `/health` 就绪）时，`BrainToolsMixin._chat` 委派 `DshBrainAdapter.run_chat_turn` 向本地 `127.0.0.1:18199/turn/stream` 发起 HTTP NDJSON 流。
3. Node DSH Sidecar 通过 `OpenAiCompatibleDshAdapter` 动态按会话路由至用户配置的 OpenAI 兼容接口（例如 `https://api.example.com/v1` + `deepseek-chat`），并由 `python_tools_plugin.mjs` 通过回环 `POST http://127.0.0.1:18190/internal/dsh/tool` 调用 Python 14 项规范工具与视觉截图附件。
4. 多步调用中的中间叙述句自动降级 (`demote_stream_to_step`) 为 `step_text` 与 `turn_steps`，仅最终气泡正文写入 `stream.text`；中断/停止时若无最终正文，自动将最后一条 `step_text` + `（已停止）` 提升为助手气泡，且绝不自动关闭手机 `VirtualDisplay`。

---

## 2. Annotated Repository Directory Tree

```text
proactive-personal-agent/
├── CODEBASE_MAP.md                       # 全仓架构图谱与变量/状态注册表
├── server/
│   ├── main.py                           # FastAPI 网关入口、/health、/internal/dsh/tool、WS 与 API 路由
│   ├── brain.py                          # Brain 主协调器（生命周期、stop_immediately、enqueue_chat/chat、emit）
│   ├── assistants.py                     # 默认助手花名册与多节点 placement（已去个性化与去 Today）
│   ├── bot_identity.py                   # 助手头像与身份元数据路由
│   ├── escalation.py                     # 桌面/通知升级策略
│   ├── harness.py                        # Sandbox + 14 canonical tool dispatcher
│   ├── sandbox.py                        # 工作区路径隔离与安全命令沙箱
│   ├── security.py                       # CryptoBox (X25519 + AES-GCM) 端到端信封加密
│   ├── storage.py                        # Store（SQLite WAL + state.json 兼容镜像与 order_seq 分配）
│   ├── vault_manager.py                  # Zettelkasten Markdown 记忆金库管理
│   ├── cloud_os/                         # 24/7 云电脑隔离窗口/浏览器/tmux 子系统
│   ├── computer_*.py                     # 云电脑运行时、文件镜像、桌面截图与 CUA 路由
│   ├── core/                             # 引擎、提示词、上下文检索、同步与工具核心模块
│   │   ├── dsh_brain_adapter.py          # Python ↔ Node DSH Sidecar NDJSON 桥接与 ContextVar 隔离执行器
│   │   ├── sync_engine.py                # order_seq / version 增量同步引擎（bots/pins/config/schedules/vault）
│   │   ├── brain_tools_mixin.py          # 对话执行与 DSH 分发、final_message 原子交接
│   │   ├── brain_turn_ops_mixin.py       # 原地编辑重发 / Reroll 与前置抢占
│   │   ├── stream_publisher_mixin.py     # 实时流发布、并发域仲裁、零占位符污染控制
│   │   └── ...                           # 记忆、视觉、手机/桌面控制、斜杠指令、黑板、连续性管理
│   ├── dsh_brain/                        # 官方 @deepseek-ai/* (0.2.2-rc.1) Node Brain Sidecar
│   │   ├── package.json
│   │   ├── src/
│   │   │   ├── server.mjs                # 127.0.0.1:18199 HTTP NDJSON 服务 (/health,/turn/stream,/turn/cancel,/session/reset)
│   │   │   ├── kernel.mjs                # Cordis + SessionStore + AgentLoop + step_text 降级与中断提取
│   │   │   ├── openai_adapter.mjs        # 动态 OpenAI 兼容 SSE 适配器与工具视觉截图折叠转发
│   │   │   ├── wire_helpers.mjs          # Mistral/OpenAI 思考流拆解与 reasoning_content 线协议防 422 清洗
│   │   │   └── python_tools_plugin.mjs   # 14 项规范工具与动态插件 Schema 清洗注册器
│   │   └── tests/dsh_sidecar.test.mjs
│   ├── plugins/                          # 可选邮件与外部集成插件
│   ├── transport/                        # 扩展与技能动态注册表
│   └── tests/                            # Pytest 全套单元测试与 DSH Sidecar 端到端集成测试
├── desktop/dsh-plugin/                   # DSH 桌面配套插件（Apple-HIG 分栏工作台 + Win32 CUA 桥接）
│   ├── index.js / setup.mjs              # 插件入口与依赖配置
│   ├── sentinel.mjs / lib-sentinel-net.mjs # 后台长轮询哨兵与网关通信
│   ├── lib-chat-sync.mjs / lib-chat-cache.mjs # order_seq 单调游标增量合并与本地缓存
│   ├── client.js / assets/*              # 桌面端渲染、CSS Grid 过程抽屉动画与交互脚本
│   └── cua/* / lib-*-*.mjs               # Windows CUA 引擎、DSH 会话调度与双向文件同步
├── android/app/src/main/java/dev/bubuki/proactive/
│   ├── NativePulseActivity.kt            # 主宿主 Activity、State 定义与 send/stop/edit/reroll 控制
│   ├── PulseActivitySync.kt              # WS 实时流状态机、final_message 原子切换与增量拉取
│   ├── PulseDeltaEngine.kt               # order_seq 游标查询与 server ID 防误合并去重
│   ├── PulseModels.kt                    # PulseBot / PulseMessage / NativePulseState 数据契约
│   ├── PulseScreen*.kt / markdown/*      # Compose 界面与全宽垂直弹簧过程卡片 (NativeTurnProcessCard)
│   ├── FloatingVirtualDisplay*.kt        # 独立虚拟屏悬浮窗（暂停不关闭、顶白条拖边变气泡、右下角方框缩小挂起）
│   └── RootPhone* / Display*             # Root / 无线 ADB 虚拟屏生命周期与帧编解码
└── scripts/
    ├── verify_codebase_map.py            # CODEBASE_MAP.md 100% 覆盖与陈旧引用审计脚本
    ├── verify_v4047_audit.py             # v4.0.47 视觉/对比度/功能/动效/后端契约自动硬审计门禁
    ├── deploy_vps.py                     # 云端自动化发布（含 proactive-dsh-brain + proactive-agent 双服务）
    ├── publish_apk.py                    # Release APK 签名发布与 SHA/size 元数据校验
    └── bootstrap_tools.py / deploy_cloud_computer.py / run_release_gate.py
```

---

## 3. Core Variables, Sync Cursors & Environment Registry

| 标识符 / 变量 | 类型 / 默认值 | 作用域与精确职责 |
| :--- | :--- | :--- |
| `order_seq` | `int` (SQLite 单调自增) | 消息在房间/全局队列中的唯一严格有序游标（唯一允许用于 `since_seq` 增量拉取） |
| `since_seq` | `int` (query param) | `/api/sync?since_seq=...` 游标；客户端取确认服务端消息 `max(order_seq)`，禁止混用毫秒级 `seq` |
| `stream_seq` | `int` (单调递增事件号) | `stream` / `execution` / `stopped` 实时帧保序序号（防止乱序旧帧覆盖新状态） |
| `state_seq` | `int` | `SyncEngine` 状态版本号（配合 `bots_ver`/`pins_ver`/`config_ver`/`schedules_ver`/`vault_ver`） |
| `messages_epoch` | `int` | 编辑/清空/撤销重置消息时间线后的 epoch 标记，变更时触发客户端安全全量对齐 |
| `BRAIN_ENGINE` | `'auto' \| 'dsh' \| 'legacy'` | 控制 `_chat` 分发至 Node DSH Sidecar 还是内置 Python LLM 循环（VPS 部署默认 `dsh`） |
| `DSH_BRAIN_URL` | `http://127.0.0.1:18199` | Node DSH Sidecar HTTP NDJSON 地址 |
| `DSH_BRAIN_PORT` | `18199` | Node DSH Sidecar 监听端口（严格绑定 `127.0.0.1`） |
| `DSH_BRAIN_DATA_DIR` | `/opt/proactive-agent/data/dsh_sessions` | DSH `JsonlPersistence` 会话持久化目录 |
| `DSH_INTERNAL_SECRET` | `hex(32)` / env | Node Sidecar 回调 `POST /internal/dsh/tool` 时校验 `X-Internal-Secret` 密钥 |
| `CANONICAL_TOOL_NAMES` | **14 tools** (`tuple[str]`) | `read_file, write_file, edit_file, search_files, bash, memory, blackboard, schedule, phone, pc, cloud, reply, subtask, admin`（`web` 已退役并自动重定向至 `cloud` 无图快读） |
| `client_epoch` / `max_stop_epoch` | `int` (单调递增因果纪元) | 客户端每条发送/暂停操作递增纪元；前端拦截旧纪元迟到帧防“暂停后回弹加载中”，后端拒绝 `client_epoch <= max_stop_epoch` 的乱序迟到请求 |
| `fmt_compact_ts` | `str` (`26-11-25三22:35`) | 极简无损时间锚点（含年/月/日/周/时分），固定写于用户消息前缀（0 破 Prefix Cache）与记忆/定时摘要 |
| `explicit_destroy` | `bool` (`DisplayFrameCodec`) | `FloatingVirtualDisplay` 唯一合法自动销毁信号（聊天停止/暂停阶段绝不关闭悬浮窗） |
| `dockedAsEdgeBubble` | `bool` (`FloatingVirtualDisplay`) | 顶白条向屏幕左右边缘拖曳松手后进入的 `48dp` 贴边半透明实时预览气泡状态 |
| `minimizedToPill` | `bool` (`FloatingVirtualDisplay`) | 右下角小方框（`ResizeGripView`）用力向内缩小 `< 0.38f` 后触发的侧边挂起胶囊状态 |
| `customWidthFraction` | `float?` (`0.22f..0.84f`) | 手动角点缩放记录的宽度比例；低于 `MIN_ACTIVE_WIDTH_FRACTION (0.38f)` 松手触发挂起 |
| `streamStepText` / `turnSteps` | `str` / `list` | 多步推理中自动降级的工具前导句与原生工具历史，渲染在统一过程卡片内而不污染主回复气泡 |

---

## 4. Module-by-Module File & Interface Map

### 4.1 Python Gateway & Core (`server/`)
- `server/main.py` — FastAPI gateway, `create_app`, `/health`, `/internal/dsh/tool`, `/api/secure`, `/api/sync`, `/api/status`, `/api/chat`, `/ws/client`
- `server/brain.py` — `Brain` coordinator, `enqueue_chat`, `chat`, `stop_immediately` (preserves VirtualDisplay, promotes `step_text`), `emit`
- `server/assistants.py` — `DEFAULT_ASSISTANTS` (neutral `默认助手`), auto-migration of legacy persona defaults, `ensure_assistants`, `save_assistant`
- `server/bot_identity.py` — `install_identity_routes` for bot avatars & identities
- `server/escalation.py` — `Escalation` pending queue & notification acknowledgment
- `server/harness.py` — `Harness`, `TOOLS` schema exports, sandboxed execution router
- `server/sandbox.py` — Path traversal guards & bounded bash/file sandbox primitives
- `server/security.py` — `CryptoBox` encrypted transport box (`/api/transport`, `/api/secure`)
- `server/storage.py` — `Store`, `compact_trace_list`, `normalize_node_source`, `run_storage_maintenance`, monotonic `order_seq` persistence
- `server/vault_manager.py` — `Vault` Zettelkasten markdown storage & FTS indexing
- `server/static/release.json` — Legacy/fallback static release descriptor
- `server/core/__init__.py` — Core package initializer
- `server/core/blackboard_engine.py` — `BlackboardEngine` cross-bot board posts, task claims, and schedule/cron orchestration
- `server/core/blackboard_peek.py` — Peer progress inspection helpers (`peek_bots`)
- `server/core/blackboard_scheduler_helpers.py` — Cron/delay scheduling helpers for blackboard engine
- `server/core/bot_archive.py` — `export_bot_bundle` / `import_bot_bundle` portable bot archive serialization
- `server/core/bootstrap_routes.py` — `install_bootstrap_routes` public `/bootstrap/pc-skill.md` and `/bootstrap/quickstart-skill.md` read-only Skill endpoints
- `server/core/brain_proactive_mixin.py` — `BrainProactiveMixin` curiosity & sleep consolidation scheduler loop
- `server/core/brain_prompt_mixin.py` — `BrainPromptMixin` KV-cache-friendly system prompt & tool list builder
- `server/core/brain_tools_mixin.py` — `BrainToolsMixin._chat` DSH Sidecar delegation, legacy loop fallback, `final_message` handoff
- `server/core/brain_turn_ops_mixin.py` — `BrainTurnOpsMixin` edit-and-rerun, reroll, preemption, DSH session reset
- `server/core/bridge_routes.py` — `register_bridge_routes` desktop DSH sentinel WS, memory reorganize/status API & local bridge RPC endpoints
- `server/core/cache_keepalive.py` — `CacheKeepaliveManager` bounded 260s KV prefix keepalive & 9m idle hot-compaction with 0 overnight burn
- `server/core/canonical_tool_handlers.py` — Unified 15 canonical tool execution handlers, 4-table memory ops, weak/strong notification routing & PC FS RPC staging
- `server/core/clock_wheel.py` — `UnifiedClockWheel` 1Hz background timer/deadline/watchdog wheel
- `server/core/cloud_computer_deployer.py` — Automated VPS cloud computer provisioning helpers
- `server/core/cloud_desktop_controller.py` — `CloudDesktopControllerMixin` cloud desktop viewport/control coordination
- `server/core/cloud_disk_patrol.py` — 0-token cloud computer disk patrol posting daily `@bot` blackboard cleanup nudges when usage exceeds threshold
- `server/core/cloud_stuck_detector.py` — Stagnant GUI loop detection for cloud desktop operations
- `server/core/compaction_service.py` — `CompactionService` OpenCode/DSH Prefix-Reusing context compaction & working ledger checkpointing
- `server/core/long_term_memory.py` — `LongTermMemoryEngine` (Hindsight Experiences + OpenViking L0/L1/L2 + Graphiti Bi-Temporal recall & harness transcript builder)
- `server/core/context_search.py` — `ContextSearchEngine` SQLite FTS5 long-term conversation recall
- `server/core/curiosity_coalesce_helpers.py` — Periodic routine/blackboard coalescing helpers shared with `CuriosityEngine`
- `server/core/curiosity_engine.py` — `CuriosityEngine` idle inspection & sleep memory consolidation
- `server/core/desktop_controller.py` — `DesktopControllerMixin` unified desktop action dispatcher
- `server/core/doc_extractor.py` — Zero-dependency `.pdf` / `.docx` / `.xlsx` text extractor for `read_file`
- `server/core/dsh_brain_adapter.py` — `DshBrainAdapter` HTTP NDJSON client, `/internal/dsh/tool` executor, `compaction_checkpoint` / `ephemeral_recall` envelope & `step_text` demotion bridge
- `server/core/dsh_bridge_mixin.py` — `DshBridgeMixin` Windows DSH WebSocket RPC helpers
- `server/core/embedding_engine.py` — `EmbeddingEngine` multi-tier local INT8 ONNX (`gte-small-zh`/`bge-small-zh`/`Dmeta-zh-small`/`gte-base-zh`) + idle unload + optional API
- `server/core/external_profile_db.py` — `ExternalProfileDB` isolated SQLite profile store & zero-context AI prompt builder
- `server/core/interconnect_router.py` — `InterconnectRouterMixin` cross-bot `send_message` wakeup router
- `server/core/interfaces.py` — Internal protocol & typing interfaces
- `server/core/llm_client.py` — `LLMClient` SSE streaming & fallback client
- `server/core/memory_engine.py` — `MemoryEngine` pins, user impression profiles, token stats, 4-table & embedding accessors
- `server/core/memory_consolidation_v3.py` — Unified Memory v3 8-minute incremental compiler (L0 in-place core blocks + L1 single-truth facts/relations/episodes) & Verify-Before-Act local recall gateway
- `server/core/memory_migrator.py` — One-click legacy memory backup/reorganization (`reorganize_legacy_memory`) & weekly anti-rot `run_memory_gardener`
- `server/core/memory_tables.py` — `MemoryTablesStore` 4-table SQLite schema (`core_blocks`, `entity_facts` 4-way reconciliation, `episodes`, `memory_vectors`) + ledger export
- `server/core/memory_ssot.py` — SSOT 3-tier write router (`fact`/`decision` → `entity_facts`, `experience` → `memories_v2`), mutable domain-slot conflict supersession, `memory(op="supersede")` & stale embedding model vector purge
- `server/core/memory_vector_space.py` — 2D PCA vector semantic projection, sparse cosine-similarity graph, keyword cluster centroids & live query vector probe
- `server/core/memory_vector_sync.py` — Unified 4-source (`fact`/`episode`/`ltm`/`vault`) vector sync, model-calibrated peak-window retrieval & cross-client `!` memory attention state machine
- `server/core/vector_sync_subtask.py` — Visible `subtask_runner` pipeline for embedding model downloads and incremental 4-source vector sync with real-time progress broadcast, cancel & resume
- `server/core/wardrobe_engine.py` — Open 5-slot SVG Bot wardrobe, server-side mirror PNG rasterizer, `✦` companion currency (veteran backfill + strict `✦ 100` craft gate) & 0-think 7-day anti-repeat home-react engine
- `server/core/wardrobe_routes.py` — FastAPI routes (`/api/bot/wardrobe*`, `/api/bot/home-react`) and on-demand `wardrobe` skill tool registration
- `server/core/notification_hub.py` — `NotificationHub` mobile notification ingestion
- `server/core/observation_masker.py` — `maybe_mask_room_observations` pruning stale GUI trees from context
- `server/core/channel_router.py` — Multi-provider API channel aggregation, concurrent `/models` discovery & `/api/channels` CRUD/test routes
- `server/core/onboarding_service.py` — Provider endpoint inference (`infer_provider_defaults`) & neutral welcome flow
- `server/core/pc_desktop_controller.py` — `PcDesktopControllerMixin` Windows CUA action wrapper
- `server/core/phone_controller.py` — `PhoneControllerMixin` Android VirtualDisplay remote RPC controller
- `server/core/phone_ui_formatter.py` — Compact phone UI tree formatting helpers
- `server/core/phone_vision_helpers.py` — Phone screenshot crop/zoom helpers
- `server/core/proactive_gate.py` — `ProactiveGate` quiet hours & annoyance throttling
- `server/core/profile_share_routes.py` — Read-only external AI profile sharing & token management HTTP routes
- `server/core/prompt_guards.py` — Prompt guardrails (universal calibration, generic by default, `<persona>` opt-in)
- `server/core/scheduler_engine.py` — `SchedulerEngine` cron/alarm persistence & firing
- `server/core/search_engine.py` — Web search / fetch engine helpers
- `server/core/skill_templates.py` — Built-in modular YAML-frontmatter Markdown skill templates (`self_architecture`, `notify_and_overlay`, `device_control`, `blackboard_collab`, `onboarding_guide`)
- `server/core/slash_commands.py` — `/goal`, `/compact`, `/mcp`, `/memory`, `/models`, `/undo`, `/redo`, `/clear`, `/pin`, `/status`, `/doctor`, `/help` + DSH reset hooks
- `server/core/sqlite_curiosity_mixin.py` — SQLite storage helpers for curiosity & deadlines
- `server/core/sqlite_state.py` — `SqliteStateDB` WAL schema & ACID transactions
- `server/core/storage_hygiene.py` — Periodic SQLite vacuum & artifact cleanup
- `server/core/stream_publisher_mixin.py` — `StreamPublisherMixin` live stream publisher & domain concurrency resolver
- `server/core/subtask_runner.py` — Fire-and-forget async subtask harness (`subtask` tool, parent-only callback, `memory_reorganize` driver)
- `server/core/subtask_store.py` — Persistent `subtask_runs` SQLite store & auto-GC recycler shared by UI & `peek`
- `server/core/sync_engine.py` — `SyncEngine` cursor (`order_seq`) & monotonic state version coordinator
- `server/core/task_continuity.py` — `TaskContinuityManager` goal mode contract & foreground chain continuity
- `server/core/tool_handlers.py` — `ToolHandlersMixin` domain tool adapter methods
- `server/core/tool_schemas.py` — `CANONICAL_TOOL_NAMES` (15 tools) & enum-enforced schema registry
- `server/core/turn_history.py` — `build_compact_turn_step`, `append_turn_step`, `expand_stored_turn_steps`
- `server/core/turn_ledger.py` — `TurnLedgerManager` persistent turn journal & interrupt recovery
- `server/core/unified_recall.py` — 4-source hybrid cross-compaction recall engine (LTM + Vault notes + archived messages + entity boosting + RRF)
- `server/core/vfs_router.py` — `PerNodePhoneRegistry` multi-node phone state tracker
- `server/core/vision_engine.py` — `VisionEngine` multimodal image inspection
- `server/core/xml_tool_parser.py` — XML tool tag fallback parser

### 4.2 Official `@deepseek-ai/*` (`0.2.2-rc.1`) Node DSH Sidecar (`server/dsh_brain/`)
- `server/dsh_brain/package.json` — ESM package manifest (`type: "module"`)
- `server/dsh_brain/src/server.mjs` — `startDshSidecarServer` (`127.0.0.1:18199`) HTTP NDJSON server
- `server/dsh_brain/src/kernel.mjs` — `createDshSidecarKernel` Cordis + `@deepseek-ai/dsh-agent` + `step_text` demotion + abort capture
- `server/dsh_brain/src/openai_adapter.mjs` — `OpenAiCompatibleDshAdapter` per-session dynamic OpenAI SSE adapter & tool vision forwarding
- `server/dsh_brain/src/wire_helpers.mjs` — Mistral/OpenAI streaming thinking extractor & strict-schema `reasoning_content` guard
- `server/dsh_brain/src/python_tools_plugin.mjs` — `DEFAULT_TOOL_SCHEMAS`, `sanitizeSchemaForDsh`, `/internal/dsh/tool` bridge
- `server/dsh_brain/tests/dsh_sidecar.test.mjs` — Native Node unit tests for tool loop & mid-turn abort

### 4.3 Cloud OS & Plugins (`server/cloud_os/`, `server/plugins/`, `server/transport/`, `server/computer_*.py`)
- `server/cloud_os/__init__.py` — Cloud OS subsystem exports
- `server/cloud_os/agent_browser.py` — Headless/CDP browser automation for Cloud Computer
- `server/cloud_os/bash_session.py` — Persistent bash PTY session controller
- `server/cloud_os/browser_dom_scripts.py` — Injected browser DOM inspection scripts
- `server/cloud_os/subsystem.py` — Cloud OS subsystem lifecycle coordinator
- `server/cloud_os/tmux_terminal.py` — Tmux terminal wrapper
- `server/cloud_os/workspace_ops.py` — Native cloud computer v2 terminal screen/input, hierarchical file explorer, text editor, 7-day recycle bin & real disk report routes
- `server/cloud_os/window_manager.py` — X11 window management helpers
- `server/computer_api.py` — `ComputerCoordinator` & `/api/computer/*` FastAPI routes
- `server/computer_browser.py` — Cloud browser session API helpers
- `server/computer_client.py` — HTTP client from gateway to Cloud Computer runtime
- `server/computer_desktop.py` — Cloud desktop screenshot & input handlers
- `server/computer_files.py` — `WorkspaceFiles`, `/api/files/*`, `mirror_upload_across_nodes`
- `server/computer_models.py` — Pydantic request/response models for Cloud Computer
- `server/computer_runtime.py` — Standalone Cloud Computer daemon
- `server/computer_security.py` — Cloud runtime token authentication
- `server/computer_shell.py` — Cloud shell command execution helpers
- `server/plugins/gmail_plugin.py` — Optional Gmail integration plugin
- `server/plugins/integration_hub.py` — Optional 3rd-party plugin hub
- `server/transport/__init__.py` — Transport package exports
- `server/transport/extension_registry.py` — Dynamic workspace skills & custom tools loader

### 4.4 Desktop DSH Companion Plugin (`desktop/dsh-plugin/`)
- `desktop/dsh-plugin/package.json` — Desktop plugin manifest
- `desktop/dsh-plugin/index.js` — Plugin entry registering sentinel, local HTTP routes, and UI assets
- `desktop/dsh-plugin/setup.mjs` — Interactive/CLI config setup helper
- `desktop/dsh-plugin/bridge_config.json` — Default local bridge configuration template
- `desktop/dsh-plugin/sentinel.mjs` — Background WebSocket/HTTP sentinel maintaining PC connectivity
- `desktop/dsh-plugin/lib-sentinel-net.mjs` — Encrypted/token-authenticated network helpers (`smartCloudFetchJson`)
- `desktop/dsh-plugin/lib-chat-cache.mjs` — Local disk cache for PC room messages & bots roster
- `desktop/dsh-plugin/lib-chat-sync.mjs` — `waitForCloudBotReply` (`order_seq` cursor), `applyCloudSyncPayload`, `applyInboxSyncVersions`
- `desktop/dsh-plugin/lib-local-routes.mjs` — Local `127.0.0.1:18195` HTTP route handlers
- `desktop/dsh-plugin/lib-file-bridge.mjs` — Desktop ↔ Cloud/VPS file sync routes
- `desktop/dsh-plugin/lib-dsh-sessions.mjs` — Windows DSH workspace session inspection & dispatch
- `desktop/dsh-plugin/lib-dsh-pc-tools.mjs` — Windows local PC shell & FS tool execution
- `desktop/dsh-plugin/cua-bridge.mjs` — Bridge from sentinel RPC to Win32 CUA engine
- `desktop/dsh-plugin/cua/index.mjs` — CUA action router
- `desktop/dsh-plugin/cua/win32-engine.mjs` — Windows UIA & native screenshot/input engine
- `desktop/dsh-plugin/cua/hud-overlay.mjs` — Windows floating CUA status HUD overlay
- `desktop/dsh-plugin/cua/README.md` — CUA subsystem documentation
- `desktop/dsh-plugin/client.js` — Main split-pane UI controller & direct CSS Grid drawer toggle
- `desktop/dsh-plugin/assets/client-ui.js` — Vault drawer, Bot studio, vector delete & sync payload UI adapters
- `desktop/dsh-plugin/assets/dsb-rich-md.js` — Zero-dependency LaTeX (true fractions/sqrt/cases), Mermaid SVG flowchart, `<details>`/`<kbd>`/tasks/footnotes & `vector_recall` card renderer
- `desktop/dsh-plugin/assets/dsb-workspace.js` — Responsive dual-pane desktop workspace sidebar (bot roster, live previews, quick dock) & tabbed global System Settings dialog with direct `/models` fetch
- `desktop/dsh-plugin/assets/dsb-render.js` — Markdown/LaTeX/SVG renderer, per-bot pin isolation, `ctx_tokens` telemetry, `renderTurnProcessHtml` drawer markup & `1/2/3/4` variant switcher
- `desktop/dsh-plugin/assets/dsb-ui.css` — Apple-HIG palette, high-contrast user bubbles, rich-markdown/Mermaid/vector-recall styles & `grid-template-rows: 0fr -> 1fr` drawer transitions

### 4.5 Android Kotlin/Java Client (`android/app/src/main/java/dev/bubuki/proactive/`)
- `android/app/src/main/assets/transport.json` — Bundled non-secret transport endpoint template
- `android/app/src/main/java/dev/bubuki/proactive/PulseApplication.java` — Application bootstrap
- `android/app/src/main/java/dev/bubuki/proactive/PulseErrors.java` — Shared safe error sanitizer & formatting helpers
- `android/app/src/main/java/dev/bubuki/proactive/LauncherActivity.java` — Launcher & ShareSheet entry activity
- `android/app/src/main/java/dev/bubuki/proactive/NativePulseActivity.kt` — Primary Jetpack Compose host & `NativePulseModel` core messaging/send actions
- `android/app/src/main/java/dev/bubuki/proactive/PulseChatActions.kt` — Edit-and-resend, reroll, and variant-switching chat actions
- `android/app/src/main/java/dev/bubuki/proactive/NativePhoneActivity.kt` — Root/ADB Phone diagnostic activity
- `android/app/src/main/java/dev/bubuki/proactive/PulseActivitySync.kt` — `onRealtimeEvent`, atomic `mergeHandoffMessage`, `refresh`, `refreshStreamOnly`
- `android/app/src/main/java/dev/bubuki/proactive/PulseActivityBotOps.kt` — Bot CRUD, memory vault ops, settings & model listing
- `android/app/src/main/java/dev/bubuki/proactive/PulseActivityMedia.kt` — Attachments, cloud desktop streaming, permission launchers
- `android/app/src/main/java/dev/bubuki/proactive/PulseMediaCache.kt` — Byte-bounded in-memory & SHA-256 disk LRU image/sticker cache
- `android/app/src/main/java/dev/bubuki/proactive/PulseDeltaEngine.kt` — `buildSyncQuery` (`since_seq = confirmedSyncSeq`), `deduplicateAssistantList` (`isEphemeralMsgId`), `handleStateSyncEvent`
- `android/app/src/main/java/dev/bubuki/proactive/PulseModels.kt` — `PulseBot`, `PulseMessage` (`turnSteps`), `NativePulseState` (`streamStepText`, `streamTurnSteps`)
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenChat.kt` — Room header, message list & composer layout
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenChatItems.kt` — `NativeMessage` rendering unified `UnifiedTimelineBubbleContent` process accordions
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenPanels.kt` — `NativeLiveStreamBubble` (unified `UnifiedTimelineBubbleContent`), Vault & Schedule panels
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenToolTrace.kt` — `UnifiedTimelineBubbleContent` full-width vertical spring process accordion
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenBotEditor.kt` — Bot editor sheet UI
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenCloudPanel.kt` — Cloud computer v2 3-tab workspace shell (Terminal / Files / Fullscreen Screen)
- `android/app/src/main/java/dev/bubuki/proactive/CloudComputerOps.kt` — Cloud computer v2 terminal, file tree, text edit, recycle bin & upload/download network helpers
- `android/app/src/main/java/dev/bubuki/proactive/CloudComputerTerminalTab.kt` — Live interactive headless tmux terminal viewport & quick-key command bar
- `android/app/src/main/java/dev/bubuki/proactive/CloudComputerFilesTab.kt` — Hierarchical workspace/downloads explorer, inline code/text editor, image viewer, upload/download & 7-day recycle bin
- `android/app/src/main/java/dev/bubuki/proactive/CloudComputerScreenTab.kt` — Edge-to-edge on-demand cloud desktop screen with landscape fullscreen & collapsible floating capsule
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenSubtaskPanel.kt` — 1:1 chat-room clone secondary screen for independent subtasks with live steer input
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenMemorySpace.kt` — Interactive 2D vector semantic space canvas, cosine-similarity links, keyword anchors, live query probe & fact CRUD
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenComposer.kt` — Bottom composer bar, sticker picker & slash menu
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenComposerExtras.kt` — Composer attachment source buttons, thumbnail strips & retry badges
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenFormatting.kt` — Humanized tool names & wiki-link formatters
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenHelpers.kt` — Shared UI composition helpers
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenChannels.kt` — Multi-API-URL provider channel aggregation section & editor dialog
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenModals.kt` — Settings container shell, action menus & connection health dialog
- `android/app/src/main/java/dev/bubuki/proactive/PulseSettingsSubPages.kt` — Modular Compose sub-pages for Settings (Root categories, API, Phone VD, Memory/Vector, Rhythm, Update) avoiding ART giant-lambda VerifyError
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenStickers.kt` — Sticker & chat image viewer components
- `android/app/src/main/java/dev/bubuki/proactive/NativePulseScreen.kt` — Root Compose navigation stage with fluid spatial transitions & depth-receding secondary panels
- `android/app/src/main/java/dev/bubuki/proactive/PulseScreenHomeStage.kt` — Minimalist Apple-HIG Hero Bot Stage (`NativeHome`) with enlarged living blinking avatar, horizontal parallax switcher & shared oval quick composer
- `android/app/src/main/java/dev/bubuki/proactive/NativePulseIcons.kt` — Custom vector icon set
- `android/app/src/main/java/dev/bubuki/proactive/BotAvatarView.kt` — Procedural shape bot avatars
- `android/app/src/main/java/dev/bubuki/proactive/BotMotionEngine.kt` — 10-DOF procedural spring rig (`BotMotionRig`), secondary-lag accessory inertia, 56 living actions (`BotActionId` #01..#56) & tilt/shake sensor coupling
- `android/app/src/main/java/dev/bubuki/proactive/BotWardrobeRenderer.kt` — 5-slot vector wardrobe models, preset catalog, custom SVG Path skeletal Canvas renderer & finishes/auras
- `android/app/src/main/java/dev/bubuki/proactive/BotWardrobeSheet.kt` — Long-press glassmorphic wardrobe sheet (`Day N · ✦ Balance`), live try-on showcase & home-react/vector-reindex API helpers
- `android/app/src/main/java/dev/bubuki/proactive/OnboardingApiGate.kt` — 3-step first-run onboarding wizard (permissions first -> zero-bounce API/URL + direct `/models` picker -> AI SSH self-bootstrap) & existing-hub pairing
- `android/app/src/main/java/dev/bubuki/proactive/OnboardingPermissionsStep.kt` — Shared live device-permissions snapshot & one-tap checklist card reused by onboarding Step 1 and Settings Permissions Center
- `android/app/src/main/java/dev/bubuki/proactive/PhonePrivilegeCards.kt` — Non-root Shizuku & built-in Wireless ADB virtual display authorization cards
- `android/app/src/main/java/dev/bubuki/proactive/PulseTabletLayout.kt` — Tablet split-view sidebar (`TabletSidebarPane`) and wide-screen empty chat placeholder
- `android/app/src/main/java/dev/bubuki/proactive/LocalBootstrapAgent.kt` — Direct-API Agentic self-bootstrap loop integrated into main `NativeChat` (SSE streaming, OpenAI tool calling for SSH/HTTP/pairing, seamless hot-switch to live cloud hub)
- `android/app/src/main/java/dev/bubuki/proactive/VpsBootstrapEngine.kt` — Direct OpenAI-compatible API helpers, persistent JSch `SshSessionController` (`UIKeyboardInteractive`, KeepAlive, `sudo -S`, streaming stdout/stderr, Base64 file upload), and phone-side HTTP probe
- `android/app/src/main/java/dev/bubuki/proactive/PulseAppleDesign.kt` — Apple HIG spring specs & press feedback modifiers
- `android/app/src/main/java/dev/bubuki/proactive/PulseMotionAndPower.kt` — Lifecycle/battery-aware animation gating
- `android/app/src/main/java/dev/bubuki/proactive/PhoneKeepAwakeOverlay.kt` — 1x1 transparent non-touchable `FLAG_KEEP_SCREEN_ON` overlay + CPU wake lock preventing mid-task screen-off during phone control
- `android/app/src/main/java/dev/bubuki/proactive/NightWatchController.kt` — Rootless plugged-in OLED fake screen-off night watch curtain with charging/thermal guard and whitelist auto-reply dispatch
- `android/app/src/main/java/dev/bubuki/proactive/PulseTheme.kt` — Light/Dark semantic color palette
- `android/app/src/main/java/dev/bubuki/proactive/PulseApkUpdater.kt` — In-app APK update checker, fast downloader & installer
- `android/app/src/main/java/dev/bubuki/proactive/UiPreferences.kt` — Shared Compose UI preference defaults
- `android/app/src/main/java/dev/bubuki/proactive/markdown/MarkdownModel.kt` — CommonMark AST model
- `android/app/src/main/java/dev/bubuki/proactive/markdown/MarkdownText.kt` — Compose Markdown + code + math + details + mermaid renderer
- `android/app/src/main/java/dev/bubuki/proactive/markdown/MarkdownRichBlocks.kt` — Native Jetpack Compose LaTeX math (stacked fractions/integrals/symbols), collapsible `<details>` cards, and Mermaid flowchart Canvas renderer
- `android/app/src/main/java/dev/bubuki/proactive/markdown/StreamingMarkdown.kt` — Incremental Markdown closure helpers
- `android/app/src/main/java/dev/bubuki/proactive/FloatingOverlayStateMachine.kt` — Deterministic overlay state transitions (`OverlayMode`, `OverlayDrawer`, `reduceOverlayTransition`)
- `android/app/src/main/java/dev/bubuki/proactive/FloatingVirtualDisplay.kt` — System overlay lifecycle (`dockToEdgeBubble`, `minimizeToSidePill`, coalesced frame decode)
- `android/app/src/main/java/dev/bubuki/proactive/FloatingVirtualDisplayViews.kt` — Pearl-white WindowManager overlay View hierarchy builder
- `android/app/src/main/java/dev/bubuki/proactive/FloatingVirtualDisplayChrome.kt` — Pearl bezels, `createTopGrabberHandle`, `createPearlEdgeBubbleView`, `createPearlDockedPillView`
- `android/app/src/main/java/dev/bubuki/proactive/FloatingVirtualDisplayControls.kt` — `PipSpringPhysics`, square `ResizeGripView`, corner shrink-to-suspend, edge bubble drag
- `android/app/src/main/java/dev/bubuki/proactive/FloatingVirtualDisplayCompose.kt` — In-app PiP fallback widget
- `android/app/src/main/java/dev/bubuki/proactive/VirtualDisplayAppDrawer.kt` — Floating launchable apps picker
- `android/app/src/main/java/dev/bubuki/proactive/VirtualDisplayUiTreeHelper.java` — Privileged accessibility tree snapshot serializer
- `android/app/src/main/java/dev/bubuki/proactive/AgentForegroundService.java` — Persistent WS channel, command router & virtual display guard
- `android/app/src/main/java/dev/bubuki/proactive/AgentActionReceiver.java` — Notification quick action broadcast receiver
- `android/app/src/main/java/dev/bubuki/proactive/AgentNotificationListener.java` — Full-fidelity Android NotificationListenerService (MessagingStyle/InboxStyle extraction, source noise drop, durable outbox flush & requestRebind self-heal)
- `android/app/src/main/java/dev/bubuki/proactive/NotificationOutboxStore.java` — Durable on-disk notification outbox with monotonic `seq` + `acked_seq` watermark & source-level VPN/speed flood filter
- `android/app/src/main/java/dev/bubuki/proactive/BootReceiver.java` — Device boot service starter
- `android/app/src/main/java/dev/bubuki/proactive/OverlayController.java` — Display-0 strong-notification floating modal card with open-chat/ack/snooze actions
- `android/app/src/main/java/dev/bubuki/proactive/PrivilegeManager.java` — Root `su`, non-root wireless Shizuku, & wireless ADB privilege IPC manager
- `android/app/src/main/java/dev/bubuki/proactive/ShizukuController.java` — Shizuku v13 UserService, permission & dual-pipe RPC session controller
- `android/app/src/main/java/dev/bubuki/proactive/ShizukuDisplayUserService.java` — Privileged Shizuku UserService hosting DisplayRuntime over anonymous pipes
- `android/app/src/main/aidl/dev/bubuki/proactive/IPulseShizukuService.aidl` — Shizuku UserService Binder AIDL interface (`attachPipe` / `getUid` / `destroy`)
- `android/app/src/main/java/dev/bubuki/proactive/AdbKeyPairStore.java` — Wireless ADB RSA keypair storage
- `android/app/src/main/java/dev/bubuki/proactive/WirelessAdbController.java` — Android native ADB TLS pairing & connection
- `android/app/src/main/java/dev/bubuki/proactive/WirelessAdbPairingReceiver.java` — Pairing notification input handler
- `android/app/src/main/java/dev/bubuki/proactive/DisplayRuntime.java` — SurfaceFlinger / virtual display lifecycle & privileged RPC daemon
- `android/app/src/main/java/dev/bubuki/proactive/DisplayFramePipeline.java` — VirtualDisplay `ImageReader` listener, GL/Software frame scaling & latest-frame cache
- `android/app/src/main/java/dev/bubuki/proactive/DisplayFrameCodec.java` — VirtualDisplay state JSON & WebP/JPEG frame encoder
- `android/app/src/main/java/dev/bubuki/proactive/DisplayInputHelper.java` — Injected touch/key/text input event dispatcher
- `android/app/src/main/java/dev/bubuki/proactive/DisplayTaskContainment.java` — Isolated task stack containment for VirtualDisplay
- `android/app/src/main/java/dev/bubuki/proactive/DisplayTestActivity.java` — Diagnostic virtual display test activity
- `android/app/src/main/java/dev/bubuki/proactive/RootDisplayServer.java` — Privileged UNIX socket server for DisplayRuntime
- `android/app/src/main/java/dev/bubuki/proactive/RootCommands.java` — Privileged shell command execution helper
- `android/app/src/main/java/dev/bubuki/proactive/RootClipboard.java` — Privileged clipboard reader/writer
- `android/app/src/main/java/dev/bubuki/proactive/RootClipboardBroker.java` — Clipboard IPC broker
- `android/app/src/main/java/dev/bubuki/proactive/PulseAccessibilityService.kt` — Multi-display accessibility tree inspector & node actions
- `android/app/src/main/java/dev/bubuki/proactive/RootPhoneState.kt` — Immutable `RootPhoneState`, `PhoneApp`, `PulseMessage` model projections for workspace UI
- `android/app/src/main/java/dev/bubuki/proactive/RootPhoneStore.kt` — Encrypted `phoneHistory` persistence & workspace update broadcasts
- `android/app/src/main/java/dev/bubuki/proactive/RootPhoneHarness.kt` — VirtualDisplay coordinator (`command`, `status`, `markDisplayDestroyed`)
- `android/app/src/main/java/dev/bubuki/proactive/RootPhoneHarnessActions.kt` — Pure UI node tap/type action execution
- `android/app/src/main/java/dev/bubuki/proactive/RootPhoneHarnessLoop.kt` — Live preview poller & local autonomous phone task loop
- `android/app/src/main/java/dev/bubuki/proactive/RootPhoneAgent.kt` — Local Root phone VLM fallback agent
- `android/app/src/main/java/dev/bubuki/proactive/RootPhoneDeviceShell.kt` — Device telemetry & shell helpers
- `android/app/src/main/java/dev/bubuki/proactive/RootPhoneShellFiles.kt` — Local file pull/push helpers
- `android/app/src/main/java/dev/bubuki/proactive/RootPhoneScreen.kt` — Diagnostic VirtualDisplay Compose screen
- `android/app/src/main/java/dev/bubuki/proactive/RootPhoneService.kt` — Foreground keep-alive service for active phone tasks and background floating virtual display overlay
- `android/app/src/main/java/dev/bubuki/proactive/CloudFiles.java` — Android file upload/download helpers
- `android/app/src/main/java/dev/bubuki/proactive/Io.java` — Low-level stream I/O helpers
- `android/app/src/main/java/dev/bubuki/proactive/SecurePrefs.java` — EncryptedSharedPreferences wrapper
- `android/app/src/main/java/dev/bubuki/proactive/SecureTransport.java` — X25519 + AES-GCM OkHttp & WebSocket client

### 4.6 Operations & Deployment Scripts (`scripts/`)
- `scripts/deploy_vps.py` — Packages Python server + Node `dsh_brain` Sidecar, configures `proactive-dsh-brain.service` & `proactive-agent.service` on the target host
- `scripts/publish_apk.py` — Validates, uploads, and verifies Release APK + `release.json` on the target host
- `scripts/verify_codebase_map.py` — Automated verifier checking 100% file coverage and zero stale removed entries in `CODEBASE_MAP.md`
- `scripts/verify_v4047_audit.py` — Automated hard audit gate verifying zero white-on-white contrast defects, real button callbacks, vector_recall pipeline, prototype visual fidelity, panelStack, and shared-element fluid motion
- `scripts/bootstrap_tools.py` — Local dev toolchain setup script
- `scripts/deploy_cloud_computer.py` — Remote Cloud Computer runtime installer
- `scripts/run_release_gate.py` — Pre-release sanity gate script
