/**
 * [Module Responsibility]
 * DSB 桌面端雙欄工作台側邊欄與全局二級系統設置 (`assets/dsb-workspace.js`)。
 * 與 Android 平板端保持一致的 Apple HIG / Telegram HD 雙欄信息架構：
 * 1. 自適應左側常駐助手側邊欄（靈體頭像、最新消息預覽、時間戳、工作狀態呼吸點、工作台快捷欄）。
 * 2. 系統設置二級抽屜（中樞與連接 / 模型與接口含實時拉取模型 / 記憶與自動化 / 外觀與快捷鍵）。
 */
(function () {
  "use strict";

  var SETTINGS_TABS = [
    { id: "server", label: "中枢与连接" },
    { id: "models", label: "模型与接口" },
    { id: "memory", label: "记忆与巡检" },
    { id: "appearance", label: "外观与快捷键" }
  ];

  function esc(s) {
    var R = typeof window !== "undefined" ? window.__DSB_RENDER__ : null;
    if (R && typeof R.escapeHtml === "function") return R.escapeHtml(s);
    return String(s === null || s === undefined ? "" : s)
      .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
  }

  function ico(name, sz) {
    var R = typeof window !== "undefined" ? window.__DSB_RENDER__ : null;
    return (R && typeof R.iconSvg === "function") ? R.iconSvg(name, sz || 15) : "";
  }

  function cleanPreviewText(raw) {
    return String(raw || "")
      .replace(/```[\s\S]*?```/g, "[代码]")
      .replace(/\[(?:sticker|表情|贴纸)\s*[:：][^\]]+\]/gi, "[贴纸]")
      .replace(/<[^>]+>/g, "")
      .replace(/[#*_>`~]/g, "")
      .replace(/\s+/g, " ")
      .trim();
  }

  function buildSidebarRosterHtml(ctx) {
    var st = ctx.state;
    var bots = Array.isArray(st.bots) ? st.bots : [];
    var q = String(st.botSearch || "").trim().toLowerCase();
    var filtered = q
      ? bots.filter(function (b) {
          return String(b.name || "").toLowerCase().indexOf(q) !== -1 ||
            String(b.description || "").toLowerCase().indexOf(q) !== -1;
        })
      : bots;
    if (!filtered.length) {
      return '<div class="dsb-sb-empty">未找到匹配的助手</div>';
    }
    return filtered.map(function (b) {
      var isAct = b.id === st.activeBotId;
      var isRun = Boolean((st.streamsByBot && st.streamsByBot[b.id]) || (st.sendingByBot && st.sendingByBot[b.id]));
      var msgs = typeof ctx.getRoomMessages === "function" ? ctx.getRoomMessages(b.id) : [];
      var lastMsg = null;
      for (var i = msgs.length - 1; i >= 0; i--) {
        if (msgs[i] && msgs[i].kind !== "compact_summary") { lastMsg = msgs[i]; break; }
      }
      var liveSt = st.streamsByBot && st.streamsByBot[b.id];
      var lastText = lastMsg ? (cleanPreviewText(lastMsg.text) || (Array.isArray(lastMsg.timeline) ? cleanPreviewText(lastMsg.timeline.filter(function (it) { return it && it.type === "text" && it.text; }).map(function (it) { return it.text; }).join(" ")) : "")) : "";
      var preview = isRun
        ? (liveSt && liveSt.tool ? ("正在" + ctx.friendlyToolLabel(liveSt.tool, liveSt.tool_args || {})) : "正在思考…")
        : (lastMsg ? (lastText || (lastMsg.sticker ? "[图片/贴纸]" : "")) : (b.description || "轻触开始对话"));
      var timeStr = lastMsg && lastMsg.time ? String(lastMsg.time).slice(0, 5) : "";
      var avatarHtml = typeof ctx.renderBotAvatarSvg === "function" ? ctx.renderBotAvatarSvg(b, 38) : "";
      return '<button type="button" class="dsb-sb-row' + (isAct ? " is-active" : "") + '" data-select-bot="' + esc(b.id) + '">' +
        '<span class="dsb-sb-av">' + avatarHtml + (isRun ? '<span class="dsb-sb-pulse"></span>' : "") + "</span>" +
        '<span class="dsb-sb-meta">' +
          '<span class="dsb-sb-top"><span class="dsb-sb-name">' + esc(b.name || b.id) + '</span>' +
          (timeStr ? '<span class="dsb-sb-time">' + esc(timeStr) + "</span>" : "") + "</span>" +
          '<span class="dsb-sb-prev' + (isRun ? " is-live" : "") + '">' + esc(preview) + "</span>" +
        "</span></button>";
    }).join("");
  }

  function ensureSidebarMounted(pane, ctx) {
    if (!pane) return null;
    var existing = pane.querySelector("#dsb-sidebar");
    if (existing) return existing;
    var R = typeof window !== "undefined" ? window.__DSB_RENDER__ : null;
    var brand = (R && typeof R.brandMarkSvg === "function") ? R.brandMarkSvg(18) : "";
    var aside = document.createElement("aside");
    aside.id = "dsb-sidebar";
    aside.className = "dsb-sidebar";
    aside.setAttribute("aria-label", "助手与工作台导航");
    aside.innerHTML =
      '<div class="dsb-sb-head">' +
        '<button type="button" class="dsb-sb-brand" id="dsb-sb-status-btn" title="中枢状态与重连">' +
          brand +
          '<span class="dsb-sb-brand-col"><span class="dsb-sb-title">Pulse · DSB</span><span class="dsb-sb-sub" id="dsb-sb-conn-sub">连接中…</span></span>' +
        "</button>" +
        '<div class="dsb-sb-head-acts">' +
          '<button type="button" class="dsb-icon-btn" data-open-create-bot="1" title="新建助手" aria-label="新建助手">' + ico("plus", 15) + "</button>" +
          '<button type="button" class="dsb-icon-btn" data-toggle-sidebar="1" title="收起侧边栏" aria-label="收起侧边栏">' + ico("collapse", 14) + "</button>" +
        "</div>" +
      "</div>" +
      '<div class="dsb-sb-search-wrap">' +
        ico("search", 13) +
        '<input id="dsb-sb-search-inp" class="dsb-sb-search-inp" type="text" placeholder="搜索助手…" autocomplete="off"/>' +
      "</div>" +
      '<button type="button" class="dsb-sb-setup-banner" id="dsb-sb-setup-banner" data-sb-act="settings" style="display:none;">' +
        '<span class="dsb-sb-setup-dot"></span>' +
        '<span>未连接中枢 · 点此粘贴配对码或配置模型</span>' +
      "</button>" +
      '<div class="dsb-sb-list" id="dsb-sb-list" role="list"></div>' +
      '<div class="dsb-sb-dock">' +
        '<button type="button" class="dsb-sb-dock-btn" data-sb-act="vault" title="向量与记忆金库">' + ico("vault", 14) + "<span>记忆</span></button>" +
        '<button type="button" class="dsb-sb-dock-btn" data-sb-act="schedules" title="定时与日程管理">' + ico("clock", 14) + "<span>日程</span></button>" +
        '<button type="button" class="dsb-sb-dock-btn" data-sb-act="cloud" title="24/7 云电脑实时视图">' + ico("screen", 14) + "<span>云电脑</span></button>" +
        '<button type="button" class="dsb-sb-dock-btn" data-sb-act="settings" title="全局系统设置">' + ico("sliders", 14) + "<span>设置</span></button>" +
      "</div>";
    pane.insertBefore(aside, pane.firstChild);

    var sInp = aside.querySelector("#dsb-sb-search-inp");
    if (sInp) {
      sInp.addEventListener("input", function () {
        ctx.state.botSearch = sInp.value || "";
        syncSidebar(ctx);
      });
    }
    return aside;
  }

  function syncSidebar(ctx) {
    var pane = typeof document !== "undefined" ? document.getElementById("dsb-split-pane") : null;
    if (!pane) return;
    ensureSidebarMounted(pane, ctx);
    var st = ctx.state;
    pane.classList.toggle("is-sb-collapsed", Boolean(st.sidebarCollapsed));
    var listEl = pane.querySelector("#dsb-sb-list");
    if (listEl) listEl.innerHTML = buildSidebarRosterHtml(ctx);
    var connSub = pane.querySelector("#dsb-sb-conn-sub");
    if (connSub) {
      connSub.textContent = !st.vpsOnline
        ? "中枢离线 · 点击配置"
        : ("在线" + (st.rttMs > 0 ? (" · " + st.rttMs + "ms") : "") + (st.phoneOnline ? " · 手机已连" : ""));
      connSub.classList.toggle("is-offline", !st.vpsOnline);
    }
    var banner = pane.querySelector("#dsb-sb-setup-banner");
    if (banner) {
      banner.style.display = st.vpsOnline ? "none" : "flex";
    }
  }

  function renderSettingsDialogBody(st) {
    var tab = st.settingsTab || "server";
    var data = st.settingsData || {};
    var bridge = data.bridge || {};
    var cfg = data.config || {};
    var status = data.status || {};
    var navHtml = '<nav class="dsb-set-nav" role="tablist">' + SETTINGS_TABS.map(function (t) {
      var act = t.id === tab;
      return '<button type="button" role="tab" aria-selected="' + (act ? "true" : "false") +
        '" class="dsb-set-nav-btn' + (act ? " is-active" : "") + '" data-set-tab="' + t.id + '">' + esc(t.label) + "</button>";
    }).join("") + "</nav>";

    var bodyHtml = "";
    if (st.settingsLoading) {
      bodyHtml = '<div class="dsb-stk-empty"><span class="dsb-mini-spin"></span><span>正在读取中枢与本地配置…</span></div>';
    } else if (tab === "server") {
      bodyHtml =
        '<div class="dsb-set-card">' +
          '<div class="dsb-set-card-title">中枢连接与配对</div>' +
          '<div class="dsb-set-kv"><span>连接状态</span><strong style="color:' + (bridge.vps_online ? "var(--dsb-ok)" : "var(--dsb-err)") + ';">' + (bridge.vps_online ? "在线" : "离线") + (bridge.rtt_ms ? (" · " + bridge.rtt_ms + "ms") : "") + "</strong></div>" +
          '<div class="dsb-set-kv"><span>手机节点 / 中枢版本</span><span>' + (bridge.phone_online ? "手机在线" : "手机离线") + (status.version ? (" · v" + esc(status.version)) : "") + "</span></div>" +
          '<div><label class="dsb-field-lbl">中枢地址（可直接粘贴 DSCLAW1:... 配对码）</label><input id="dsb-set-srv-url" class="dsb-inp" value="' + esc(st.setServerUrl !== undefined ? st.setServerUrl : (bridge.server_url || "")) + '" placeholder="https://your-server.example/proactive-agent 或 DSCLAW1:..."/></div>' +
          '<div><label class="dsb-field-lbl">设备配对码 (Device Token，留空保持不变)</label><input id="dsb-set-srv-tok" class="dsb-inp" type="password" value="' + esc(st.setServerToken || "") + '" placeholder="' + (bridge.has_token ? "已配置（留空保持不变）" : "粘贴 device-token") + '"/></div>' +
          '<div style="display:flex;gap:8px;justify-content:flex-end;">' +
            '<button type="button" class="dsb-btn-sec" data-set-reconnect="1">立即重连</button>' +
            '<button type="button" class="dsb-btn-pri" data-set-save-bridge="1">保存连接配置</button>' +
          "</div>" +
        "</div>";
    } else if (tab === "models") {
      var fetched = Array.isArray(st.setFetchedModels) ? st.setFetchedModels : [];
      var fq = String(st.setModelFilter || "").trim().toLowerCase();
      var shownModels = (fq ? fetched.filter(function (m) { return m.toLowerCase().indexOf(fq) !== -1; }) : fetched).slice(0, 24);
      var curModel = st.setDefaultModel !== undefined ? st.setDefaultModel : String(cfg.default_model || "");
      var chipsHtml = fetched.length
        ? ('<div class="dsb-set-model-box">' +
            (fetched.length > 6 ? '<input id="dsb-set-model-filter" class="dsb-inp" style="margin-bottom:6px;" value="' + esc(st.setModelFilter || "") + '" placeholder="筛选 ' + fetched.length + ' 个可用模型…"/>' : "") +
            '<div class="dsb-set-model-grid">' + shownModels.map(function (mid) {
              var picked = curModel.trim() === mid;
              return '<button type="button" class="dsb-set-mchip' + (picked ? " is-active" : "") + '" data-set-pick-model="' + esc(mid) + '">' + (picked ? "✓ " : "") + esc(mid) + "</button>";
            }).join("") + "</div></div>")
        : "";
      bodyHtml =
        '<div class="dsb-set-card">' +
          '<div class="dsb-set-card-title">大模型 API 接口（OpenAI 兼容）</div>' +
          '<div><label class="dsb-field-lbl">API Base URL（可清空自由修改，绝不弹回）</label><input id="dsb-set-base-url" class="dsb-inp" value="' + esc(st.setBaseUrl !== undefined ? st.setBaseUrl : String(cfg.api_base_url || "")) + '" placeholder="https://api.deepseek.com/v1 或 https://api.mistral.ai/v1"/></div>' +
          '<div><label class="dsb-field-lbl">API Key（留空保持云端原密钥）</label><input id="dsb-set-api-key" class="dsb-inp" type="password" value="' + esc(st.setApiKey || "") + '" placeholder="sk-..."/></div>' +
          '<div style="display:flex;gap:8px;align-items:center;">' +
            '<button type="button" class="dsb-btn-sec" style="flex:1;" data-set-fetch-models="1">' + (st.setFetchingModels ? "正在请求 /models…" : "获取可用模型列表 (/models)") + "</button>" +
          "</div>" +
          '<div><label class="dsb-field-lbl">全局默认模型</label><input id="dsb-set-def-model" class="dsb-inp" value="' + esc(curModel) + '" placeholder="例如 deepseek-chat / mistral-large-latest"/></div>' +
          chipsHtml +
          '<div><label class="dsb-field-lbl">辅助模型（子任务与记忆整理，留空跟随主模型）</label><input id="dsb-set-worker-model" class="dsb-inp" value="' + esc(st.setWorkerModel !== undefined ? st.setWorkerModel : String(cfg.worker_model || "")) + '" placeholder="留空则跟随主模型"/></div>' +
          '<div style="display:flex;justify-content:flex-end;"><button type="button" class="dsb-btn-pri" data-set-save-cloud="1">同步到中枢</button></div>' +
        "</div>";
    } else if (tab === "memory") {
      var curTok = Number(st.setCompactTokens || cfg.auto_compact_tokens || 200000);
      var keepalive = st.setKeepalive !== undefined ? Boolean(st.setKeepalive) : Boolean(cfg.cache_keepalive_enabled !== false);
      var curiosity = st.setCuriosity !== undefined ? Boolean(st.setCuriosity) : Boolean(cfg.curiosity_enabled !== false);
      var tokBtns = [16000, 32000, 64000, 100000, 120000, 200000].map(function (v) {
        return '<button type="button" class="dsb-set-mchip' + (curTok === v ? " is-active" : "") + '" data-set-pick-tok="' + v + '">' + (v / 1000) + "K</button>";
      }).join("");
      bodyHtml =
        '<div class="dsb-set-card">' +
          '<div class="dsb-set-card-title">上下文窗口与主动巡检</div>' +
          '<div><label class="dsb-field-lbl">自动压缩阈值（当前 ' + Math.round(curTok / 1000) + 'K Tokens）</label><div class="dsb-set-model-grid">' + tokBtns + "</div></div>" +
          '<label class="dsb-set-check"><input id="dsb-set-keepalive" type="checkbox"' + (keepalive ? " checked" : "") + "/>启用 Prompt 缓存保活与空闲压缩</label>" +
          '<div><label class="dsb-field-lbl">空闲压缩等待（分钟）</label><input id="dsb-set-idle-min" class="dsb-inp" type="number" min="0" max="120" value="' + esc(String(st.setIdleMin !== undefined ? st.setIdleMin : (cfg.idle_compact_minutes ?? 9))) + '"/></div>' +
          '<label class="dsb-set-check"><input id="dsb-set-curiosity" type="checkbox"' + (curiosity ? " checked" : "") + "/>启用后台主动巡检关怀</label>" +
          '<div><label class="dsb-field-lbl">巡检间隔（分钟）</label><input id="dsb-set-cur-min" class="dsb-inp" type="number" min="5" max="1440" value="' + esc(String(st.setCurMin !== undefined ? st.setCurMin : (cfg.curiosity_interval_minutes ?? 30))) + '"/></div>' +
          '<div style="display:flex;justify-content:flex-end;"><button type="button" class="dsb-btn-pri" data-set-save-cloud="1">同步到中枢</button></div>' +
        "</div>";
    } else {
      var themeMode = !st.themeManual ? "auto" : st.theme;
      bodyHtml =
        '<div class="dsb-set-card">' +
          '<div class="dsb-set-card-title">外观与桌面工作台</div>' +
          '<div class="dsb-vault-tabs">' +
            '<button type="button" class="dsb-filter-chip' + (themeMode === "auto" ? " is-active" : "") + '" data-set-theme="auto">跟随宿主</button>' +
            '<button type="button" class="dsb-filter-chip' + (themeMode === "light" ? " is-active" : "") + '" data-set-theme="light">浅色</button>' +
            '<button type="button" class="dsb-filter-chip' + (themeMode === "dark" ? " is-active" : "") + '" data-set-theme="dark">深色</button>' +
          "</div>" +
          '<div class="dsb-set-kv"><span>快捷命令面板</span><kbd class="dsb-kbd">Ctrl+K</kbd></div>' +
          '<div class="dsb-set-kv"><span>编辑上一条消息</span><kbd class="dsb-kbd">↑</kbd></div>' +
          '<div class="dsb-set-kv"><span>斜杠指令菜单</span><kbd class="dsb-kbd">/</kbd></div>' +
          '<div class="dsb-set-kv"><span>发送 / 换行</span><span><kbd class="dsb-kbd">Enter</kbd> / <kbd class="dsb-kbd">Shift+Enter</kbd></span></div>' +
        "</div>";
    }

    return '<div class="dsb-sheet-head"><span>系统设置</span><button type="button" class="dsb-icon-btn" aria-label="关闭" data-dlg-close="1">' + ico("close", 16) + "</button></div>" +
      '<div class="dsb-set-shell">' + navHtml + '<div class="dsb-set-pane">' + bodyHtml + "</div></div>" +
      '<div class="dsb-sheet-foot"><span style="font-size:11.5px;color:var(--dsb-muted);">' + esc(st.settingsMsg || "修改后点击同步按钮写入中枢") + '</span><button type="button" class="dsb-btn-sec" data-dlg-close="1">关闭</button></div>';
  }

  function syncSettingsInputsToState(dlg, st) {
    if (!dlg) return;
    var g = function (id) { return dlg.querySelector("#" + id); };
    if (g("dsb-set-srv-url")) st.setServerUrl = g("dsb-set-srv-url").value;
    if (g("dsb-set-srv-tok")) st.setServerToken = g("dsb-set-srv-tok").value;
    if (g("dsb-set-base-url")) st.setBaseUrl = g("dsb-set-base-url").value;
    if (g("dsb-set-api-key")) st.setApiKey = g("dsb-set-api-key").value;
    if (g("dsb-set-def-model")) st.setDefaultModel = g("dsb-set-def-model").value;
    if (g("dsb-set-worker-model")) st.setWorkerModel = g("dsb-set-worker-model").value;
    if (g("dsb-set-keepalive")) st.setKeepalive = Boolean(g("dsb-set-keepalive").checked);
    if (g("dsb-set-idle-min")) st.setIdleMin = g("dsb-set-idle-min").value;
    if (g("dsb-set-curiosity")) st.setCuriosity = Boolean(g("dsb-set-curiosity").checked);
    if (g("dsb-set-cur-min")) st.setCurMin = g("dsb-set-cur-min").value;
  }

  function openSettingsSheet(ctx, initialTab) {
    var st = ctx.state;
    st.settingsTab = initialTab || st.settingsTab || "server";
    st.settingsLoading = true;
    st.settingsMsg = "";
    var old = document.getElementById("dsb-settings-dialog");
    if (old && old.parentNode) old.parentNode.removeChild(old);

    var dlg = document.createElement("dialog");
    dlg.id = "dsb-settings-dialog";
    dlg.className = "dsb-sheet-dialog dsb-settings-dialog";
    dlg.setAttribute("closedby", "any");
    dlg.setAttribute("aria-label", "系统设置");
    var repaint = function () { dlg.innerHTML = renderSettingsDialogBody(st); };
    repaint();

    dlg.addEventListener("input", function (ev) {
      if (ev.target && ev.target.id === "dsb-set-model-filter") {
        syncSettingsInputsToState(dlg, st);
        st.setModelFilter = ev.target.value || "";
        repaint();
        var fEl = dlg.querySelector("#dsb-set-model-filter");
        if (fEl) { fEl.focus(); fEl.setSelectionRange(fEl.value.length, fEl.value.length); }
      }
    });

    dlg.addEventListener("click", function (ev) {
      var t = ev.target;
      if (t.closest("[data-dlg-close]")) { if (dlg.open) dlg.close(); return; }
      var tabBtn = t.closest("[data-set-tab]");
      if (tabBtn) {
        syncSettingsInputsToState(dlg, st);
        st.settingsTab = tabBtn.getAttribute("data-set-tab") || "server";
        repaint();
        return;
      }
      var pickM = t.closest("[data-set-pick-model]");
      if (pickM) {
        syncSettingsInputsToState(dlg, st);
        st.setDefaultModel = pickM.getAttribute("data-set-pick-model") || "";
        repaint();
        return;
      }
      var pickTok = t.closest("[data-set-pick-tok]");
      if (pickTok) {
        syncSettingsInputsToState(dlg, st);
        st.setCompactTokens = Number(pickTok.getAttribute("data-set-pick-tok")) || 200000;
        repaint();
        return;
      }
      var themeBtn = t.closest("[data-set-theme]");
      if (themeBtn) {
        var mode = themeBtn.getAttribute("data-set-theme");
        if (mode === "auto") {
          st.themeManual = false;
          try { window.localStorage.removeItem("dsb_theme"); } catch (e) {}
        } else {
          st.themeManual = true;
          st.theme = mode === "light" ? "light" : "dark";
          try { window.localStorage.setItem("dsb_theme", st.theme); } catch (e) {}
        }
        if (typeof ctx.applyLayoutClasses === "function") ctx.applyLayoutClasses();
        ctx.renderHeaderAndPins();
        repaint();
        return;
      }
      if (t.closest("[data-set-reconnect]")) {
        ctx.apiCall("/local/reconnect", "POST", {}).then(function () {
          st.settingsMsg = "已触发重连中枢…";
          ctx.showToast("正在重连云端中枢…");
          repaint();
        });
        return;
      }
      if (t.closest("[data-set-save-bridge]")) {
        syncSettingsInputsToState(dlg, st);
        ctx.apiCall("/local/settings", "POST", {
          op: "save_bridge",
          server_url: st.setServerUrl || "",
          token: st.setServerToken || ""
        }).then(function (r) {
          st.settingsMsg = (r && r.ok) ? "已保存连接配置并触发重连" : ("保存失败：" + ((r && r.error) || "未知错误"));
          ctx.showToast(st.settingsMsg);
          repaint();
        });
        return;
      }
      if (t.closest("[data-set-fetch-models]")) {
        syncSettingsInputsToState(dlg, st);
        st.setFetchingModels = true;
        st.settingsMsg = "正在拉取模型列表…";
        repaint();
        ctx.apiCall("/local/settings", "POST", {
          op: "fetch_models_direct",
          base_url: st.setBaseUrl || "",
          api_key: st.setApiKey || ""
        }).then(function (r) {
          st.setFetchingModels = false;
          if (r && r.ok && Array.isArray(r.models)) {
            st.setFetchedModels = r.models;
            st.settingsMsg = r.models.length ? ("已获取 " + r.models.length + " 个可用模型") : "接口未返回模型列表";
            if (r.models.length && !String(st.setDefaultModel || "").trim()) st.setDefaultModel = r.models[0];
          } else {
            st.settingsMsg = (r && r.error) || "获取模型失败";
          }
          repaint();
        });
        return;
      }
      if (t.closest("[data-set-save-cloud]")) {
        syncSettingsInputsToState(dlg, st);
        var patch = {};
        if (st.setBaseUrl !== undefined && String(st.setBaseUrl).trim()) patch.api_base_url = String(st.setBaseUrl).trim();
        if (st.setApiKey && String(st.setApiKey).trim()) patch.api_key = String(st.setApiKey).trim();
        if (st.setDefaultModel !== undefined && String(st.setDefaultModel).trim()) patch.default_model = String(st.setDefaultModel).trim();
        if (st.setWorkerModel !== undefined) patch.worker_model = String(st.setWorkerModel).trim();
        if (st.setCompactTokens) patch.auto_compact_tokens = Number(st.setCompactTokens);
        if (st.setKeepalive !== undefined) patch.cache_keepalive_enabled = Boolean(st.setKeepalive);
        if (st.setIdleMin !== undefined && st.setIdleMin !== "") patch.idle_compact_minutes = Number(st.setIdleMin);
        if (st.setCuriosity !== undefined) patch.curiosity_enabled = Boolean(st.setCuriosity);
        if (st.setCurMin !== undefined && st.setCurMin !== "") patch.curiosity_interval_minutes = Number(st.setCurMin);
        ctx.apiCall("/local/settings", "POST", { op: "save", patch: patch }).then(function (r) {
          st.settingsMsg = (r && r.ok) ? "设置已同步到云端中枢！" : ("保存失败：" + ((r && r.error) || "网络异常"));
          ctx.showToast(st.settingsMsg);
          repaint();
        });
      }
    });

    dlg.addEventListener("close", function () {
      if (dlg.parentNode) dlg.parentNode.removeChild(dlg);
    });
    (document.getElementById("dsb-split-pane") || document.body).appendChild(dlg);
    if (typeof dlg.showModal === "function") dlg.showModal();
    else dlg.setAttribute("open", "");

    ctx.apiCall("/local/settings", "GET", {}).then(function (r) {
      st.settingsLoading = false;
      if (r && r.ok) {
        st.settingsData = r;
        st.setServerUrl = (r.bridge && r.bridge.server_url) || "";
        st.setServerToken = "";
        st.setBaseUrl = (r.config && r.config.api_base_url) || "";
        st.setApiKey = "";
        st.setDefaultModel = (r.config && r.config.default_model) || "";
        st.setWorkerModel = (r.config && r.config.worker_model) || "";
        st.setCompactTokens = Number((r.config && r.config.auto_compact_tokens) || 200000);
        st.setKeepalive = r.config ? r.config.cache_keepalive_enabled !== false : true;
        st.setIdleMin = String((r.config && r.config.idle_compact_minutes) ?? 9);
        st.setCuriosity = r.config ? r.config.curiosity_enabled !== false : true;
        st.setCurMin = String((r.config && r.config.curiosity_interval_minutes) ?? 30);
      } else {
        st.settingsMsg = (r && r.error) || "读取配置失败";
      }
      repaint();
    });
  }

  function openSchedulesSheet(ctx) {
    if (typeof document === "undefined") return;
    var old = document.getElementById("dsb-schedules-dialog");
    if (old && old.parentNode) old.parentNode.removeChild(old);
    var dlg = document.createElement("dialog");
    dlg.id = "dsb-schedules-dialog";
    dlg.className = "dsb-settings-dlg";
    var state = { loading: true, items: [], msg: "" };

    function render() {
      var listHtml = state.loading
        ? '<div class="dsb-stk-empty"><span class="dsb-mini-spin"></span><span>正在读取云端定时与日程…</span></div>'
        : (!state.items.length
          ? '<div class="dsb-set-card"><div class="dsb-muted">当前暂无定时任务，可以在下方直接创建一条提醒或巡检例程。</div></div>'
          : state.items.map(function (it) {
              var id = esc(it.id || it.job_id || "");
              var enabled = it.enabled !== false;
              var title = esc(it.title || it.label || it.prompt || "未命名日程");
              var expr = esc(it.cron || it.run_at || it.schedule || it.kind || "");
              return '<div class="dsb-set-card" style="gap:6px;">' +
                '<div class="dsb-set-kv"><strong style="color:var(--dsb-ink);">' + title + '</strong><span style="color:' + (enabled ? "var(--dsb-ok)" : "var(--dsb-muted)") + ';">' + (enabled ? "启用中" : "已暂停") + "</span></div>" +
                (expr ? '<div class="dsb-muted" style="font-size:12px;">' + expr + "</div>" : "") +
                '<div class="dsb-set-actions">' +
                  '<button type="button" class="dsb-btn-ghost" data-sch-toggle="' + id + '" data-sch-next="' + (enabled ? "0" : "1") + '">' + (enabled ? "暂停" : "启用") + "</button>" +
                  '<button type="button" class="dsb-btn-ghost" data-sch-del="' + id + '">删除</button>' +
                "</div></div>";
            }).join(""));
      dlg.innerHTML =
        '<div class="dsb-set-shell-col">' +
          '<div class="dsb-set-head"><h3>定时与日程</h3><button type="button" class="dsb-icon-btn" data-sch-close="1" aria-label="关闭">' + ico("close", 15) + "</button></div>" +
          '<div class="dsb-set-content" style="padding:16px;">' +
            listHtml +
            '<div class="dsb-set-card">' +
              '<div class="dsb-set-card-title">新建定时提醒</div>' +
              '<input id="dsb-sch-title" class="dsb-inp" placeholder="提醒内容，例如：每天早 9 点汇总今日待办"/>' +
              '<input id="dsb-sch-cron" class="dsb-inp" placeholder="Cron 或时间，例如：0 9 * * * 或 30m"/>' +
              '<div class="dsb-set-actions"><button type="button" class="dsb-btn-pri" data-sch-create="1">创建日程</button><button type="button" class="dsb-btn-ghost" data-sch-refresh="1">刷新</button></div>' +
              (state.msg ? '<div class="dsb-set-msg">' + esc(state.msg) + "</div>" : "") +
            "</div>" +
          "</div>" +
        "</div>";
    }

    function load() {
      state.loading = true;
      render();
      ctx.apiCall("/local/workspace", "POST", { op: "schedules_get" }).then(function (r) {
        state.loading = false;
        var d = (r && r.data) || {};
        state.items = Array.isArray(d.schedules) ? d.schedules : (Array.isArray(d.jobs) ? d.jobs : (Array.isArray(d.items) ? d.items : []));
        if (!r || !r.ok) state.msg = (r && r.error) || "读取日程失败（请先连接中枢）";
        render();
      });
    }

    dlg.addEventListener("click", function (ev) {
      var t = ev.target;
      if (t === dlg || t.closest("[data-sch-close]")) { dlg.close(); return; }
      if (t.closest("[data-sch-refresh]")) { load(); return; }
      var tog = t.closest("[data-sch-toggle]");
      if (tog) {
        ctx.apiCall("/local/workspace", "POST", { op: "schedules_toggle", id: tog.getAttribute("data-sch-toggle"), enabled: tog.getAttribute("data-sch-next") === "1" }).then(function () { load(); });
        return;
      }
      var del = t.closest("[data-sch-del]");
      if (del) {
        ctx.apiCall("/local/workspace", "POST", { op: "schedules_delete", id: del.getAttribute("data-sch-del") }).then(function () { load(); });
        return;
      }
      if (t.closest("[data-sch-create]")) {
        var title = (dlg.querySelector("#dsb-sch-title") || {}).value || "";
        var cron = (dlg.querySelector("#dsb-sch-cron") || {}).value || "";
        if (!title.trim()) { state.msg = "请先填写提醒内容"; render(); return; }
        ctx.apiCall("/local/workspace", "POST", { op: "schedules_create", payload: { title: title.trim(), prompt: title.trim(), cron: cron.trim() || "0 9 * * *", bot_id: ctx.state.activeBotId || "companion" } }).then(function (r) {
          state.msg = (r && r.ok) ? "已创建定时日程！" : ((r && r.error) || "创建失败");
          load();
        });
      }
    });
    dlg.addEventListener("close", function () { if (dlg.parentNode) dlg.parentNode.removeChild(dlg); });
    (document.getElementById("dsb-split-pane") || document.body).appendChild(dlg);
    if (typeof dlg.showModal === "function") dlg.showModal(); else dlg.setAttribute("open", "");
    load();
  }

  function openCloudDesktopSheet(ctx) {
    if (typeof document === "undefined") return;
    var old = document.getElementById("dsb-cloud-dialog");
    if (old && old.parentNode) old.parentNode.removeChild(old);
    var dlg = document.createElement("dialog");
    dlg.id = "dsb-cloud-dialog";
    dlg.className = "dsb-settings-dlg";
    var state = { loading: true, status: null, imgSrc: "", cmdOut: "", msg: "" };

    function render() {
      var stObj = state.status || {};
      var online = Boolean(stObj.ok || stObj.ready || stObj.status === "ready");
      dlg.innerHTML =
        '<div class="dsb-set-shell-col">' +
          '<div class="dsb-set-head"><h3>24/7 云端电脑</h3><button type="button" class="dsb-icon-btn" data-cd-close="1" aria-label="关闭">' + ico("close", 15) + "</button></div>" +
          '<div class="dsb-set-content" style="padding:16px;">' +
            '<div class="dsb-set-card">' +
              '<div class="dsb-set-kv"><span>云端桌面状态</span><strong style="color:' + (online ? "var(--dsb-ok)" : "var(--dsb-muted)") + ';">' + (state.loading ? "探测中…" : (online ? "在线就绪" : "未连接或未部署")) + "</strong></div>" +
              (state.imgSrc ? '<img src="' + state.imgSrc + '" alt="云电脑实时画面" style="width:100%;border-radius:10px;border:1px solid var(--dsb-line);background:#000;"/>' : '<div class="dsb-muted" style="font-size:12px;">点击下方「刷新画面」查看云电脑实时桌面截图。</div>') +
              '<div class="dsb-set-actions"><button type="button" class="dsb-btn-pri" data-cd-refresh="1">刷新画面</button></div>' +
            "</div>" +
            '<div class="dsb-set-card">' +
              '<div class="dsb-set-card-title">快捷云端终端</div>' +
              '<input id="dsb-cd-cmd" class="dsb-inp" placeholder="输入在云电脑中执行的命令，例如：uname -a && ls -la"/>' +
              '<div class="dsb-set-actions"><button type="button" class="dsb-btn-ghost" data-cd-run="1">执行命令</button></div>' +
              (state.cmdOut ? '<pre style="margin:0;padding:10px;border-radius:8px;background:var(--dsb-fill);font-size:11.5px;overflow:auto;max-height:180px;">' + esc(state.cmdOut) + "</pre>" : "") +
              (state.msg ? '<div class="dsb-set-msg">' + esc(state.msg) + "</div>" : "") +
            "</div>" +
          "</div>" +
        "</div>";
    }

    function refreshAll() {
      state.loading = true;
      state.msg = "";
      render();
      ctx.apiCall("/local/workspace", "POST", { op: "computer_status" }).then(function (r) {
        state.loading = false;
        state.status = (r && r.data) || {};
        if (!r || !r.ok) state.msg = (r && r.error) || "获取云电脑状态失败";
        render();
        return ctx.apiCall("/local/workspace", "POST", { op: "computer_screen" });
      }).then(function (sr) {
        var b64 = sr && sr.data && (sr.data.image_base64 || sr.data.screenshot_base64 || sr.data.image || sr.data.data);
        if (b64) {
          state.imgSrc = String(b64).indexOf("data:image") === 0 ? String(b64) : ("data:image/png;base64," + b64);
          render();
        }
      });
    }

    dlg.addEventListener("click", function (ev) {
      var t = ev.target;
      if (t === dlg || t.closest("[data-cd-close]")) { dlg.close(); return; }
      if (t.closest("[data-cd-refresh]")) { refreshAll(); return; }
      if (t.closest("[data-cd-run]")) {
        var cmd = (dlg.querySelector("#dsb-cd-cmd") || {}).value || "";
        if (!cmd.trim()) return;
        state.msg = "正在云电脑执行命令…";
        render();
        ctx.apiCall("/local/workspace", "POST", { op: "computer_bash", command: cmd.trim() }).then(function (r) {
          var d = (r && r.data) || {};
          state.cmdOut = String(d.output || d.stdout || d.stderr || JSON.stringify(d, null, 2));
          state.msg = (r && r.ok) ? "执行完成" : ((r && r.error) || "执行失败");
          render();
        });
      }
    });
    dlg.addEventListener("close", function () { if (dlg.parentNode) dlg.parentNode.removeChild(dlg); });
    (document.getElementById("dsb-split-pane") || document.body).appendChild(dlg);
    if (typeof dlg.showModal === "function") dlg.showModal(); else dlg.setAttribute("open", "");
    refreshAll();
  }

  function handleWorkspaceClick(ctx, target) {
    if (!target || !target.closest) return false;
    if (target.closest("[data-toggle-sidebar]")) {
      ctx.state.sidebarCollapsed = !ctx.state.sidebarCollapsed;
      syncSidebar(ctx);
      return true;
    }
    if (target.closest("#dsb-sb-status-btn")) {
      if (!ctx.state.vpsOnline) {
        openSettingsSheet(ctx, "server");
      } else {
        openSettingsSheet(ctx, "server");
      }
      return true;
    }
    var sbAct = target.closest("[data-sb-act]");
    if (sbAct) {
      var act = sbAct.getAttribute("data-sb-act");
      if (act === "vault") ctx.openVaultSheet("", "notes");
      else if (act === "files") ctx.openVaultSheet("", "files");
      else if (act === "schedules") openSchedulesSheet(ctx);
      else if (act === "cloud") openCloudDesktopSheet(ctx);
      else if (act === "settings") openSettingsSheet(ctx, "server");
      else if (act === "theme") ctx.toggleTheme();
      return true;
    }
    if (target.closest("#dsb-btn-settings")) {
      openSettingsSheet(ctx, "server");
      return true;
    }
    return false;
  }

  window.__DSB_WORKSPACE__ = {
    SETTINGS_TABS: SETTINGS_TABS,
    buildSidebarRosterHtml: buildSidebarRosterHtml,
    ensureSidebarMounted: ensureSidebarMounted,
    syncSidebar: syncSidebar,
    openSettingsSheet: openSettingsSheet,
    openSchedulesSheet: openSchedulesSheet,
    openCloudDesktopSheet: openCloudDesktopSheet,
    handleWorkspaceClick: handleWorkspaceClick,
  };
})();
