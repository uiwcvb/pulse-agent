# 铁律：严禁未测先报、严禁半途交差、严禁把用户当测试员

1. **绝不看一半就交差**：
   - 当用户要求等待外部审查工具（如桌面 Codex）或子代理完成时，必须持续跟进直到其彻底结束，并**完整读取其生成的全部报告文件**（如 `.txt` / `.json` 全量清单），绝不只看窗口摘要或修几条表面项就停止任务。
2. **绝不把用户当人肉测试员（严禁未实测就声称“已解决”）**：
   - 修改代码或编译通过 **不等于** 问题已解决。
   - 在向用户汇报“修好了”之前，必须亲自完成三道实测闭环：
     1. 运行完整的单元测试与回归测试集（如 `pytest` 全部通过、Gradle 编译与测试通过）；
     2. 在已部署的真实服务端/连线设备上亲自触发真实业务链路并检查日志与返回数据（例如亲自检查 `/opt/proactive-agent/data/state.json` 最新消息与 `trace`、亲自下发 `phone_workspace` / `cloud_desktop` 命令验证回执与节点树）；
     3. 若有外部审查工具（如 Codex），在修改完成后主动让其复查验证。
3. **先回答用户的问题，再执行耗时操作**：
   - 用户提问或表达不满时，先正面、诚实、简明地回答用户的疑问，绝不答非所问，也绝不在未解释清楚前只顾闷头调工具或用套话敷衍。

---

# 隐私与零泄露铁律（Privacy & Zero-Leak Iron Rules · 永久强制生效）

任何 Agent、自动化脚本或人类贡献者在向本仓库写入代码、测试、文档或提交 Commit 前，**必须 100% 遵守以下红线**（详见 [docs/PRIVACY_RULES.md](docs/PRIVACY_RULES.md)）：

1. **严禁真实用户数据与 PII 入库**：
   - 绝对禁止将真实聊天记录、真实邮箱地址、真实短信/邮箱 OTP 验证码、真实医疗/处方/健康状况、真实金融/券商/交易所账户及尾号、真实个人身份/地区、真实手机型号/串号、真实出行路线/车站名粘贴进任何测试夹具（`server/tests/`）、文档（`docs/`）或源码中。
   - 所有测试与文档示例**必须 100% 使用合成占位符**：
     - 域名与邮箱：`example.com` / `example.org` / `example.invalid`、`user@example.com`
     - IP 地址：仅允许回环 `127.0.0.1`、私有网段或 RFC 5737 文档网段（`192.0.2.x` / `198.51.100.x` / `203.0.113.x`）
     - 设备与路线：`TestBrand` / `TestPhone-X1`、`东站 / 南站 / 西站 / 北站`
     - 账号与凭据：`demo_user_2026`、`TestPass#9876`（严禁出现真实用户名或密码）
2. **严禁硬编码公网 IP、私有域名、SSH 跳板与本机绝对路径**：
   - 绝对禁止在任何跟踪文件（包括 `scripts/`、`docs/`、`desktop/`、`server/tests/`）中写入**裸公网 IP 或正则转义公网 IP**（如 `1\.2\.3\.4`）、私有域名、SSH 主机别名/跳板机、节点前缀或代理服务名。部署参数必须通过环境变量或被 `.gitignore` 忽略的 `private/deploy.json` 注入。
   - 绝对禁止写入 Windows/macOS 本机绝对路径（如 `<drive>:\Users\<username>\...`、`<drive>:\<project>\...`、`file:///<drive>:/...`、`/Users/<username>/...`）；文档链接统一使用仓库相对路径。
3. **严禁提交密钥、环境文件、构建产物与数据库**：
   - 绝对禁止提交 `.env`、`private/`、`*.pem`、`*.key`、`*.jks`、`*.keystore`、`*.p12`、`*.pfx`、`*.apk`、`*.db`、`*.sqlite*`、`data/`、`ssh_config` 或任何真实 API Key / Token。
4. **每次 Commit / Push 前强制跑隐私与静态门禁**：
   - 提交前必须执行并确认 **100% PASS**：
     ```bash
     pytest server/tests/test_no_toxic_limits_guard.py
     python scripts/verify_codebase_map.py
     ```
