/**
 * [Module Responsibility]
 * DSB 桌面端零依赖增强富文本与向量召回渲染引擎 (`assets/dsb-rich-md.js`)。
 * 拉齐手机版 v4.0.49：
 * 1. 真上下分式/根号/分段函数/完整符号表 LaTeX 数学排版 (`formatLatexMathHtml`)。
 * 2. 零外部依赖 Mermaid 流程图原生矢量 SVG 渲染 (`renderMermaidSvgHtml`)。
 * 3. `<details>` 折叠块、任务勾选 `- [x]`、脚注 `[^1]`、白名单 `<kbd>/<abbr>/<u>/<sup>/<sub>/<mark>` (`renderRichMarkdown`)。
 * 4. 紧凑单流 Markdown 富文本摘要 (`renderPreviewMarkdownHtml`)。
 * 5. `vector_recall` 自动 Top-5 向量召回卡片与一键删向量按钮 (`renderVectorRecallStepHtml`)。
 */
(function (root) {
  "use strict";

  function esc(str) {
    return String(str === null || str === undefined ? "" : str)
      .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
  }

  var LATEX_SYMS = {
    "\\alpha": "α", "\\beta": "β", "\\gamma": "γ", "\\delta": "δ", "\\epsilon": "ε", "\\varepsilon": "ε",
    "\\zeta": "ζ", "\\eta": "η", "\\theta": "θ", "\\vartheta": "ϑ", "\\iota": "ι", "\\kappa": "κ",
    "\\lambda": "λ", "\\mu": "μ", "\\nu": "ν", "\\xi": "ξ", "\\pi": "π", "\\rho": "ρ", "\\sigma": "σ",
    "\\tau": "τ", "\\upsilon": "υ", "\\phi": "φ", "\\varphi": "φ", "\\chi": "χ", "\\psi": "ψ", "\\omega": "ω",
    "\\Gamma": "Γ", "\\Delta": "Δ", "\\Theta": "Θ", "\\Lambda": "Λ", "\\Xi": "Ξ", "\\Pi": "Π",
    "\\Sigma": "Σ", "\\Phi": "Φ", "\\Psi": "Ψ", "\\Omega": "Ω",
    "\\infty": "∞", "\\sum": "∑", "\\prod": "∏", "\\int": "∫", "\\iint": "∬", "\\oint": "∮",
    "\\partial": "∂", "\\nabla": "∇", "\\pm": "±", "\\mp": "∓", "\\times": "×", "\\div": "÷",
    "\\cdot": "·", "\\cdots": "⋯", "\\ldots": "…", "\\dots": "…", "\\circ": "∘", "\\bullet": "•",
    "\\leq": "≤", "\\le": "≤", "\\geq": "≥", "\\ge": "≥", "\\neq": "≠", "\\ne": "≠",
    "\\approx": "≈", "\\equiv": "≡", "\\sim": "∼", "\\simeq": "≃", "\\propto": "∝", "\\ll": "≪", "\\gg": "≫",
    "\\rightarrow": "→", "\\to": "→", "\\leftarrow": "←", "\\leftrightarrow": "↔",
    "\\Rightarrow": "⇒", "\\Leftarrow": "⇐", "\\Leftrightarrow": "⇔", "\\iff": "⇔", "\\mapsto": "↦",
    "\\in": "∈", "\\notin": "∉", "\\subset": "⊂", "\\subseteq": "⊆", "\\supset": "⊃", "\\supseteq": "⊇",
    "\\cup": "∪", "\\cap": "∩", "\\emptyset": "∅", "\\varnothing": "∅", "\\forall": "∀", "\\exists": "∃",
    "\\neg": "¬", "\\land": "∧", "\\lor": "∨", "\\therefore": "∴", "\\because": "∵",
    "\\angle": "∠", "\\perp": "⊥", "\\parallel": "∥", "\\degree": "°", "\\prime": "′",
    "\\quad": " ", "\\qquad": "  ", "\\,": " ", "\\;": " ", "\\:": " ", "\\!": "", "\\ ": " "
  };
  var BB_MAP = { R: "ℝ", N: "ℕ", Z: "ℤ", Q: "ℚ", C: "ℂ", E: "𝔼", P: "ℙ", F: "𝔽" };

  function readLatexGroup(src, idx) {
    var n = src.length;
    while (idx < n && /\s/.test(src[idx])) idx++;
    if (idx >= n) return ["", idx];
    if (src[idx] !== "{") {
      if (src[idx] === "\\") {
        var m = src.slice(idx).match(/^\\[a-zA-Z]+/);
        if (m) return [m[0], idx + m[0].length];
      }
      return [src[idx], idx + 1];
    }
    var depth = 0, start = idx + 1, i = idx;
    while (i < n) {
      if (src[i] === "\\" && i + 1 < n) { i += 2; continue; }
      if (src[i] === "{") depth++;
      else if (src[i] === "}") {
        depth--;
        if (depth === 0) return [src.slice(start, i), i + 1];
      }
      i++;
    }
    return [src.slice(start), n];
  }

  function renderLatexExpr(src, depth) {
    if (depth > 8) return esc(src);
    var s = String(src || "").trim();
    if (!s) return "";
    // Handle \begin{cases}...\end{cases}
    s = s.replace(/\\begin\{cases\}([\s\S]*?)\\end\{cases\}/g, function (_, body) {
      var rows = body.split(/\\\\/).map(function (r) { return r.trim(); }).filter(Boolean);
      var rowsHtml = rows.map(function (r) {
        var cols = r.split("&").map(function (c) { return renderLatexExpr(c, depth + 1); });
        return '<span class="dsb-cases-row">' + cols.join('<span class="dsb-cases-gap"></span>') + "</span>";
      }).join("");
      return "\x03M" + encodeURIComponent('<span class="dsb-cases"><span class="dsb-cases-brace">{</span><span class="dsb-cases-body">' + rowsHtml + "</span></span>") + "M\x03";
    });
    var out = "", i = 0, n = s.length;
    while (i < n) {
      if (s[i] === "\x03" && s[i + 1] === "M") {
        var endM = s.indexOf("M\x03", i + 2);
        if (endM !== -1) { out += decodeURIComponent(s.slice(i + 2, endM)); i = endM + 2; continue; }
      }
      var ch = s[i];
      if (ch === "\\") {
        var cmdM = s.slice(i).match(/^\\([a-zA-Z]+|[^a-zA-Z\s])/);
        if (cmdM) {
          var fullCmd = cmdM[0], cmdName = cmdM[1];
          i += fullCmd.length;
          if (fullCmd === "\\\\") { out += "<br/>"; continue; }
          if (cmdName === "left" || cmdName === "right" || cmdName === "big" || cmdName === "Big" || cmdName === "bigl" || cmdName === "bigr") {
            while (i < n && s[i] === " ") i++;
            if (i < n && s[i] === ".") { i++; }
            continue;
          }
          if (cmdName === "frac" || cmdName === "dfrac" || cmdName === "tfrac") {
            var g1 = readLatexGroup(s, i); i = g1[1];
            var g2 = readLatexGroup(s, i); i = g2[1];
            out += '<span class="dsb-frac"><span class="dsb-frac-num">' + renderLatexExpr(g1[0], depth + 1) +
              '</span><span class="dsb-frac-den">' + renderLatexExpr(g2[0], depth + 1) + "</span></span>";
            continue;
          }
          if (cmdName === "sqrt") {
            var degHtml = "";
            if (s[i] === "[") {
              var cb = s.indexOf("]", i + 1);
              if (cb !== -1) { degHtml = '<sup class="dsb-sqrt-deg">' + renderLatexExpr(s.slice(i + 1, cb), depth + 1) + "</sup>"; i = cb + 1; }
            }
            var gs = readLatexGroup(s, i); i = gs[1];
            out += '<span class="dsb-sqrt">' + degHtml + '<span class="dsb-sqrt-rad">√</span><span class="dsb-sqrt-body">' + renderLatexExpr(gs[0], depth + 1) + "</span></span>";
            continue;
          }
          if (cmdName === "mathbb") {
            var gb = readLatexGroup(s, i); i = gb[1];
            out += esc(gb[0].replace(/[A-Z]/g, function (c) { return BB_MAP[c] || c; }));
            continue;
          }
          if (cmdName === "text" || cmdName === "mathrm" || cmdName === "operatorname") {
            var gt = readLatexGroup(s, i); i = gt[1];
            out += '<span class="dsb-math-rm">' + esc(gt[0]) + "</span>";
            continue;
          }
          if (cmdName === "mathbf" || cmdName === "boldsymbol" || cmdName === "bm") {
            var gbf = readLatexGroup(s, i); i = gbf[1];
            out += "<strong>" + renderLatexExpr(gbf[0], depth + 1) + "</strong>";
            continue;
          }
          if (cmdName === "overline" || cmdName === "bar") {
            var go = readLatexGroup(s, i); i = go[1];
            out += '<span class="dsb-math-over">' + renderLatexExpr(go[0], depth + 1) + "</span>";
            continue;
          }
          if (cmdName === "vec" || cmdName === "hat" || cmdName === "tilde") {
            var gv = readLatexGroup(s, i); i = gv[1];
            var accent = cmdName === "vec" ? "⃗" : (cmdName === "hat" ? "̂" : "̃");
            out += renderLatexExpr(gv[0], depth + 1) + accent;
            continue;
          }
          if (Object.prototype.hasOwnProperty.call(LATEX_SYMS, fullCmd)) {
            out += esc(LATEX_SYMS[fullCmd]);
            continue;
          }
          if (/^(?:sin|cos|tan|cot|sec|csc|arcsin|arccos|arctan|sinh|cosh|tanh|log|ln|exp|lim|max|min|sup|inf|arg|det|dim|ker|gcd|mod|Pr)$/.test(cmdName)) {
            out += '<span class="dsb-math-rm">' + esc(cmdName) + "</span>";
            continue;
          }
          out += esc(cmdName);
          continue;
        }
      }
      if (ch === "^" || ch === "_") {
        var tag = ch === "^" ? "sup" : "sub";
        var grp = readLatexGroup(s, i + 1); i = grp[1];
        out += "<" + tag + ">" + renderLatexExpr(grp[0], depth + 1) + "</" + tag + ">";
        continue;
      }
      if (ch === "{" || ch === "}") { i++; continue; }
      out += esc(ch);
      i++;
    }
    return out;
  }

  function formatLatexMathHtml(tex, isBlock) {
    var clean = String(tex || "").trim();
    if (!clean) return "";
    var rendered = renderLatexExpr(clean, 0);
    return isBlock
      ? '<div class="dsb-math-block" role="math" aria-label="' + esc(clean) + '">' + rendered + "</div>"
      : '<span class="dsb-math-inline" role="math" aria-label="' + esc(clean) + '">' + rendered + "</span>";
  }

  function parseMermaidNode(raw, nodesMap) {
    var s = String(raw || "").trim();
    if (!s) return "";
    var m = s.match(/^([A-Za-z0-9_.-]+)\s*(?:(\(\[|\[\(|\(\(|\{\{|\[\[|\[|\(|\{)([\s\S]*?)(\]\)|\)\]|\]\]|\)\)|\}\}|\]|\)|\}))?$/);
    if (!m) return "";
    var id = m[1], open = m[2] || "", lbl = (m[3] !== undefined ? m[3] : id).trim().replace(/^["']|["']$/g, "");
    var shape = open === "{" || open === "{{" ? "diamond"
      : (open === "(" || open === "((" || open === "([" ? "round" : (open === "[(" ? "db" : "rect"));
    if (!nodesMap[id]) nodesMap[id] = { id: id, label: lbl || id, shape: shape };
    else if (m[2] && lbl) { nodesMap[id].label = lbl; nodesMap[id].shape = shape; }
    return id;
  }

  function renderMermaidSvgHtml(code) {
    var lines = String(code || "").replace(/\r\n/g, "\n").split("\n").map(function (l) { return l.trim(); }).filter(function (l) {
      return l && l.indexOf("%%") !== 0 && !/^(?:classDef|class|style|linkStyle|click|subgraph|end)\b/i.test(l);
    });
    if (!lines.length) return "";
    var head = lines[0].match(/^(?:graph|flowchart)\s+(TD|TB|BT|LR|RL)\b/i);
    if (!head) return "";
    var dir = head[1].toUpperCase();
    var isHoriz = dir === "LR" || dir === "RL";
    var nodesMap = {}, nodeOrder = [], edges = [];
    function ensureNode(tok) {
      var id = parseMermaidNode(tok, nodesMap);
      if (id && nodeOrder.indexOf(id) === -1) nodeOrder.push(id);
      return id;
    }
    var edgeRe = /^(.+?)\s*(-->|-.->|==>|---)\s*(?:\|([^|]+)\|)?\s*(.+)$/;
    for (var i = 1; i < lines.length; i++) {
      var ln = lines[i].replace(/;$/, "").trim();
      var em = ln.match(edgeRe);
      if (em) {
        var fromId = ensureNode(em[1]), toId = ensureNode(em[4]);
        if (fromId && toId) edges.push({ from: fromId, to: toId, style: em[2], label: (em[3] || "").trim() });
      } else {
        ensureNode(ln);
      }
    }
    if (!nodeOrder.length) return "";
    // Compute topological layers (BFS with cycle guard)
    var indeg = {}, adj = {}, layer = {};
    nodeOrder.forEach(function (id) { indeg[id] = 0; adj[id] = []; layer[id] = 0; });
    edges.forEach(function (e) { adj[e.from].push(e.to); indeg[e.to] = (indeg[e.to] || 0) + 1; });
    var q = nodeOrder.filter(function (id) { return indeg[id] === 0; });
    if (!q.length) q = [nodeOrder[0]];
    var visited = {}, guard = 0;
    while (q.length && guard++ < nodeOrder.length * 4) {
      var u = q.shift();
      visited[u] = true;
      (adj[u] || []).forEach(function (v) {
        if (layer[v] <= layer[u] && layer[u] < 12) layer[v] = layer[u] + 1;
        indeg[v]--;
        if (indeg[v] <= 0 && !visited[v]) q.push(v);
      });
    }
    var groups = {};
    var maxLayer = 0;
    nodeOrder.forEach(function (id) {
      var l = layer[id] || 0;
      if (l > maxLayer) maxLayer = l;
      if (!groups[l]) groups[l] = [];
      groups[l].push(id);
    });
    var nodeW = 136, nodeH = 42, gapX = 56, gapY = 52, pad = 26;
    var pos = {}, maxCols = 1;
    Object.keys(groups).forEach(function (k) { if (groups[k].length > maxCols) maxCols = groups[k].length; });
    for (var lv = 0; lv <= maxLayer; lv++) {
      var row = groups[lv] || [];
      var effLv = (dir === "BT" || dir === "RL") ? (maxLayer - lv) : lv;
      row.forEach(function (id, idx) {
        var offset = (maxCols - row.length) / 2;
        if (isHoriz) {
          pos[id] = { x: pad + effLv * (nodeW + gapX), y: pad + (idx + offset) * (nodeH + gapY) };
        } else {
          pos[id] = { x: pad + (idx + offset) * (nodeW + gapX), y: pad + effLv * (nodeH + gapY) };
        }
      });
    }
    var svgW = isHoriz ? (pad * 2 + (maxLayer + 1) * nodeW + maxLayer * gapX) : (pad * 2 + maxCols * nodeW + Math.max(0, maxCols - 1) * gapX);
    var svgH = isHoriz ? (pad * 2 + maxCols * nodeH + Math.max(0, maxCols - 1) * gapY) : (pad * 2 + (maxLayer + 1) * nodeH + maxLayer * gapY);
    var mkId = "dsb-arr-" + Math.random().toString(36).slice(2, 8);
    var edgeSvg = edges.map(function (e) {
      var p1 = pos[e.from], p2 = pos[e.to];
      if (!p1 || !p2) return "";
      var x1 = isHoriz ? (p1.x + (p2.x >= p1.x ? nodeW : 0)) : (p1.x + nodeW / 2);
      var y1 = isHoriz ? (p1.y + nodeH / 2) : (p1.y + (p2.y >= p1.y ? nodeH : 0));
      var x2 = isHoriz ? (p2.x + (p2.x >= p1.x ? 0 : nodeW)) : (p2.x + nodeW / 2);
      var y2 = isHoriz ? (p2.y + nodeH / 2) : (p2.y + (p2.y >= p1.y ? 0 : nodeH));
      var mx = (x1 + x2) / 2, my = (y1 + y2) / 2;
      var pathD = isHoriz ? ("M" + x1 + "," + y1 + " C" + mx + "," + y1 + " " + mx + "," + y2 + " " + x2 + "," + y2)
        : ("M" + x1 + "," + y1 + " C" + x1 + "," + my + " " + x2 + "," + my + " " + x2 + "," + y2);
      var dash = e.style === "-.->" ? ' stroke-dasharray="5,4"' : "";
      var sw = e.style === "==>" ? "2.4" : "1.5";
      var arr = e.style === "---" ? "" : (' marker-end="url(#' + mkId + ')"');
      var lblSvg = e.label ? ('<rect x="' + (mx - 28) + '" y="' + (my - 10) + '" width="56" height="18" rx="6" class="dsb-mmd-elbl-bg"/><text x="' + mx + '" y="' + (my + 3) + '" text-anchor="middle" class="dsb-mmd-elbl">' + esc(e.label.slice(0, 14)) + "</text>") : "";
      return '<path d="' + pathD + '" fill="none" class="dsb-mmd-edge" stroke-width="' + sw + '"' + dash + arr + "/>" + lblSvg;
    }).join("");
    var nodeSvg = nodeOrder.map(function (id) {
      var nd = nodesMap[id], p = pos[id];
      var cx = p.x + nodeW / 2, cy = p.y + nodeH / 2;
      var txt = nd.label.length > 14 ? (nd.label.slice(0, 13) + "…") : nd.label;
      var shapeEl = nd.shape === "diamond"
        ? '<polygon points="' + cx + "," + (p.y - 4) + " " + (p.x + nodeW + 4) + "," + cy + " " + cx + "," + (p.y + nodeH + 4) + " " + (p.x - 4) + "," + cy + '" class="dsb-mmd-node"/>'
        : '<rect x="' + p.x + '" y="' + p.y + '" width="' + nodeW + '" height="' + nodeH + '" rx="' + (nd.shape === "round" ? 20 : 10) + '" class="dsb-mmd-node"/>';
      return shapeEl + '<text x="' + cx + '" y="' + (cy + 4) + '" text-anchor="middle" class="dsb-mmd-lbl">' + esc(txt) + "</text>";
    }).join("");
    return '<div class="dsb-mmd-card"><div class="dsb-mmd-head"><span>Mermaid 流程图</span></div><div class="dsb-mmd-body">' +
      '<svg class="dsb-mmd-svg" viewBox="0 0 ' + svgW + " " + svgH + '" width="' + Math.min(svgW, 680) + '" role="img" aria-label="Mermaid 流程图">' +
      '<defs><marker id="' + mkId + '" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse"><path d="M0,1 L9,5 L0,9 z" class="dsb-mmd-arrow"/></marker></defs>' +
      edgeSvg + nodeSvg + "</svg></div></div>";
  }

  function renderInlineRich(lineText, helpers, footnotesUsed) {
    var s = String(lineText || "");
    if (!s) return "";
    var saved = [];
    function stash(html) { var idx = saved.length; saved.push(html); return "\x01RM" + idx + "E\x01"; }
    s = s.replace(/`([^`\n]+)`/g, function (_, c) { return stash('<code class="dsb-md-inline-code">' + esc(c) + "</code>"); });
    // Whitelist safe inline HTML tags (<kbd>, <abbr>, <u>, <sup>, <sub>, <mark>, <b>, <i>)
    s = s.replace(/<kbd>([^<\n]{1,40})<\/kbd>/gi, function (_, k) { return stash('<kbd class="dsb-kbd">' + esc(k.trim()) + "</kbd>"); });
    s = s.replace(/<abbr\s+title=["']([^"'\n]{1,120})["']>([^<\n]{1,60})<\/abbr>/gi, function (_, ttl, lbl) {
      return stash('<abbr class="dsb-abbr" title="' + esc(ttl) + '">' + esc(lbl) + "</abbr>");
    });
    s = s.replace(/<(u|sup|sub|mark|b|i)>([^<\n]{1,200})<\/\1>/gi, function (_, tag, inner) {
      var t = tag.toLowerCase();
      return stash("<" + t + (t === "mark" ? ' class="dsb-mark"' : "") + ">" + esc(inner) + "</" + t + ">");
    });
    s = s.replace(/\$\$([\s\S]+?)\$\$|\\\[([\s\S]+?)\\\]|\\\(([\s\S]+?)\\\)|!\[([^\]]*)\]\(([^)\s]+)\)|<image:([^\s>]+)\s*\/?>|\$([^\$\n]{1,180}?)\$/g, function (full, dm1, dm2, im1, imgAlt, imgU1, imgU2, im2) {
      if (dm1 !== undefined || dm2 !== undefined) return stash(formatLatexMathHtml(dm1 !== undefined ? dm1 : dm2, true));
      if (im1 !== undefined || im2 !== undefined) {
        var cand = im1 !== undefined ? im1 : im2;
        if (im2 !== undefined && (/^\d+(?:[.,]\d+)?$/.test(cand.trim()) || (/^\s*\d/.test(cand) && !/[\\^_{}=+\-*/<>]/.test(cand)))) return full;
        return stash(formatLatexMathHtml(cand, false));
      }
      var rawImgRef = String(imgU1 || imgU2 || "").trim();
      if (!rawImgRef || rawImgRef === "路径" || /\/路径$/.test(rawImgRef)) return full;
      var targetImg = helpers && helpers.resolveChatMediaUrl ? helpers.resolveChatMediaUrl(rawImgRef, false) : rawImgRef;
      if (!targetImg) return "";
      return stash('<div class="dsb-inline-img-wrap"><img class="dsb-chat-img" data-lightbox-src="' + esc(targetImg) + '" src="' + esc(targetImg) + '" alt="' + esc(imgAlt || "图片") + '" loading="lazy"/></div>');
    });
    s = s.replace(/\[\^([a-zA-Z0-9_-]{1,24})\]/g, function (_, fid) {
      if (footnotesUsed && footnotesUsed.indexOf(fid) === -1) footnotesUsed.push(fid);
      return stash('<sup class="dsb-fn-ref" title="脚注 ' + esc(fid) + '">[' + esc(fid) + "]</sup>");
    });
    s = s.replace(/\[([^\]]+)\]\(([^\s)]+)\)/g, function (_, lbl, rawHref) {
      var safe = helpers && helpers.sanitizeHref ? helpers.sanitizeHref(rawHref) : rawHref;
      if (!safe) return esc(lbl);
      return stash('<a href="' + esc(safe) + '" target="_blank" rel="noopener noreferrer" class="dsb-md-link">' + esc(lbl) + "</a>");
    });
    s = esc(s)
      .replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>")
      .replace(/(^|[\s(>])\*([^*\s][^*\n]*?[^*\s]|[^*\s])\*(?=$|[\s.,;:!?)]|<)/g, "$1<em>$2</em>")
      .replace(/~~([^~\n]+)~~/g, "<del>$1</del>");
    return s.replace(/\x01RM(\d+)E\x01/g, function (_, idx) { return saved[Number(idx)] || ""; });
  }

  function renderRichMarkdown(rawText, helpers) {
    var text = String(rawText || "").replace(/\r\n/g, "\n").trim();
    if (!text) return "";
    var savedBlocks = [], footnotesDef = {}, footnotesUsed = [];
    function stashBlock(html) { var idx = savedBlocks.length; savedBlocks.push(html); return "\n\x02RMB" + idx + "E\x02\n"; }

    // 1. Fenced code blocks (including native Mermaid SVG rendering)
    text = text.replace(/```([a-zA-Z0-9_+-]*)[ \t]*\n([\s\S]*?)```/g, function (_, lang, body) {
      var cleanCode = body.replace(/\n$/, "");
      var langLabel = (lang || "text").trim().toLowerCase();
      if (langLabel === "mermaid") {
        var svgHtml = renderMermaidSvgHtml(cleanCode);
        if (svgHtml) return stashBlock(svgHtml);
      }
      var hl = helpers && helpers.highlightCodeHtml ? helpers.highlightCodeHtml(cleanCode) : esc(cleanCode);
      var copyIco = helpers && helpers.iconSvg ? helpers.iconSvg("copy", 12) : "";
      return stashBlock(
        '<div class="dsb-code-card"><div class="dsb-code-head"><span class="dsb-code-lang">' + esc(langLabel) +
        '</span><button type="button" class="dsb-code-copy" aria-label="复制代码" data-copy-code="' + encodeURIComponent(cleanCode) + '">' + copyIco + "<span>复制</span></button></div>" +
        '<pre class="dsb-code-pre"><code>' + hl + "</code></pre></div>"
      );
    });

    // 2. Native <details><summary>...</summary>...</details> fold blocks
    text = text.replace(/<details(\s+open)?>\s*(?:<summary>([\s\S]*?)<\/summary>)?([\s\S]*?)<\/details>/gi, function (_, openAttr, sumTxt, innerMd) {
      var sumHtml = renderInlineRich((sumTxt || "展开详情").trim(), helpers, footnotesUsed);
      var innerHtml = renderRichMarkdown(String(innerMd || "").trim(), helpers);
      return stashBlock(
        '<details class="dsb-md-details"' + (openAttr ? " open" : "") + '><summary class="dsb-md-details-sum">' +
        sumHtml + '</summary><div class="dsb-md-details-body">' + innerHtml + "</div></details>"
      );
    });

    // 3. Block math $$...$$ or \[...\]
    text = text.replace(/\$\$([\s\S]+?)\$\$|\\\[([\s\S]+?)\\\]/g, function (_, m1, m2) {
      return stashBlock(formatLatexMathHtml(m1 !== undefined ? m1 : m2, true));
    });

    // 4. Extract footnote definitions `[^id]: content`
    var rawLines = text.split("\n"), lines = [];
    for (var fi = 0; fi < rawLines.length; fi++) {
      var fm = rawLines[fi].match(/^\[\^([a-zA-Z0-9_-]{1,24})\]:\s+(.+)$/);
      if (fm) footnotesDef[fm[1]] = fm[2].trim();
      else lines.push(rawLines[fi]);
    }

    var htmlParts = [], i = 0;
    while (i < lines.length) {
      var prevI = i, ln = lines[i], trimmed = ln.trim();
      if (!trimmed) { i++; continue; }
      var bm = trimmed.match(/^\x02RMB(\d+)E\x02$/);
      if (bm) { htmlParts.push(savedBlocks[Number(bm[1])] || ""); i++; continue; }
      if (/^(?:---|\*\*\*|___)\s*$/.test(trimmed)) { htmlParts.push('<hr class="dsb-md-hr"/>'); i++; continue; }
      var hm = trimmed.match(/^(#{1,6})\s+(.+)$/);
      if (hm) {
        var lvl = Math.min(4, hm[1].length);
        htmlParts.push('<div class="dsb-md-h dsb-md-h' + lvl + '">' + renderInlineRich(hm[2], helpers, footnotesUsed) + "</div>");
        i++; continue;
      }
      if (trimmed.indexOf("|") !== -1 && i + 1 < lines.length && /^\s*\|?[\s:-]+\|[\s|:-]*$/.test(lines[i + 1])) {
        var parseRow = function (r) { return r.trim().replace(/^\||\|$/g, "").split("|").map(function (c) { return c.trim(); }); };
        var headers = parseRow(trimmed); i += 2; var rows = [];
        while (i < lines.length && lines[i].trim().indexOf("|") !== -1 && !/^\x02RMB\d+E\x02$/.test(lines[i].trim())) { rows.push(parseRow(lines[i])); i++; }
        htmlParts.push('<div class="dsb-md-table-wrap"><table class="dsb-md-table"><thead><tr>' +
          headers.map(function (h) { return "<th>" + renderInlineRich(h, helpers, footnotesUsed) + "</th>"; }).join("") + "</tr></thead><tbody>" +
          rows.map(function (r) { return "<tr>" + headers.map(function (_, ci) { return "<td>" + renderInlineRich(r[ci] || "", helpers, footnotesUsed) + "</td>"; }).join("") + "</tr>"; }).join("") +
          "</tbody></table></div>");
        continue;
      }
      if (/^>\s?/.test(trimmed)) {
        var qLines = [];
        while (i < lines.length && /^>\s?/.test(lines[i].trim())) { qLines.push(lines[i].trim().replace(/^>\s?/, "")); i++; }
        htmlParts.push('<blockquote class="dsb-md-quote">' + qLines.map(function (q) { return renderInlineRich(q, helpers, footnotesUsed); }).join("<br/>") + "</blockquote>");
        continue;
      }
      if (/^(?:[-*+]\s+|\d+\.\s+)/.test(trimmed)) {
        var ordered = /^\d+\.\s+/.test(trimmed), items = [], hasTask = false;
        while (i < lines.length && (ordered ? /^\d+\.\s+/ : /^[-*+]\s+/).test(lines[i].trim())) {
          var itemRaw = lines[i].trim().replace(/^(?:[-*+]|\d+\.)\s+/, "");
          var tm = !ordered && itemRaw.match(/^\[( |x|X)\]\s+(.*)$/);
          if (tm) {
            hasTask = true;
            var checked = tm[1].toLowerCase() === "x";
            items.push('<li class="dsb-task-item' + (checked ? " is-done" : "") + '"><span class="dsb-task-box" aria-hidden="true">' + (checked ? "✓" : "") + "</span><span>" + renderInlineRich(tm[2], helpers, footnotesUsed) + "</span></li>");
          } else {
            items.push("<li>" + renderInlineRich(itemRaw, helpers, footnotesUsed) + "</li>");
          }
          i++;
        }
        htmlParts.push("<" + (ordered ? "ol" : "ul") + ' class="dsb-md-list' + (hasTask ? " is-task" : "") + '">' + items.join("") + "</" + (ordered ? "ol" : "ul") + ">");
        continue;
      }
      var pLines = [];
      while (i < lines.length) {
        var cur = lines[i], ct = cur.trim();
        if (!ct || /^\x02RMB\d+E\x02$/.test(ct) || /^(?:#{1,6}\s+|>\s?|[-*+]\s+|\d+\.\s+|(?:---|\*\*\*|___)\s*$)/.test(ct)) break;
        if (ct.indexOf("|") !== -1 && i + 1 < lines.length && /^\s*\|?[\s:-]+\|[\s|:-]*$/.test(lines[i + 1])) break;
        pLines.push(renderInlineRich(cur, helpers, footnotesUsed)); i++;
      }
      if (pLines.length) htmlParts.push('<p class="dsb-md-p">' + pLines.join("<br/>") + "</p>");
      if (i === prevI) { htmlParts.push('<p class="dsb-md-p">' + renderInlineRich(lines[i], helpers, footnotesUsed) + "</p>"); i++; }
    }

    var fnKeys = Object.keys(footnotesDef);
    if (fnKeys.length) {
      var orderedKeys = footnotesUsed.filter(function (k) { return footnotesDef[k]; }).concat(fnKeys.filter(function (k) { return footnotesUsed.indexOf(k) === -1; }));
      htmlParts.push('<div class="dsb-fn-list">' + orderedKeys.map(function (k) {
        return '<div class="dsb-fn-item"><span class="dsb-fn-id">[' + esc(k) + "]</span><span>" + renderInlineRich(footnotesDef[k], helpers, null) + "</span></div>";
      }).join("") + "</div>");
    }
    return htmlParts.join("");
  }

  function renderPreviewMarkdownHtml(rawText, maxChars) {
    var cap = maxChars || 110;
    var clean = String(rawText || "")
      .replace(/```[\s\S]*?```/g, " [代码] ")
      .replace(/<details[^>]*>[\s\S]*?<summary>([\s\S]*?)<\/summary>[\s\S]*?<\/details>/gi, " $1 ")
      .replace(/^\s{0,3}#{1,6}\s+/gm, "")
      .replace(/^\s*>\s?/gm, "")
      .replace(/^\s*[-*+]\s+\[[ xX]\]\s+/gm, "• ")
      .replace(/^\s*[-*+]\s+/gm, "• ")
      .replace(/\s+/g, " ")
      .trim();
    if (!clean) return "";
    if (clean.length > cap) clean = clean.slice(0, cap) + "…";
    return renderInlineRich(clean, null, null);
  }

  function renderVectorRecallStepHtml(st, helpers, stepKey, isOpen) {
    var items = (st && st.result && Array.isArray(st.result.items)) ? st.result.items : [];
    var dLbl = st.duration_ms >= 1000 ? (st.duration_ms / 1000).toFixed(1) + "s" : (st.duration_ms > 0 ? st.duration_ms + "ms" : "");
    var openAttr = isOpen ? " open" : "";
    var trashIco = helpers && helpers.iconSvg ? helpers.iconSvg("trash", 12) : "×";
    var cardsHtml = items.length ? ('<div class="dsb-vr-list">' + items.map(function (it) {
      var idStr = String(it.id || it.key || "").trim();
      var badge = String(it.badge || it.source_type || "记忆");
      var title = String(it.title || "").trim();
      var body = String(it.body || "").trim();
      var canDel = Boolean(idStr && idStr !== "er:graph");
      return '<div class="dsb-vr-card">' +
        '<div class="dsb-vr-top"><span class="dsb-vr-badge">' + esc(badge) + '</span>' +
        (idStr ? '<span class="dsb-vr-id" title="召回 ID">' + esc(idStr) + "</span>" : "") +
        (canDel ? '<button type="button" class="dsb-vr-del" data-del-vec-id="' + esc(idStr) + '" title="永久删除此条向量记忆">' + trashIco + "</button>" : "") +
        "</div>" +
        (title ? '<div class="dsb-vr-title">' + esc(title) + "</div>" : "") +
        (body ? '<div class="dsb-vr-body">' + esc(body) + "</div>" : "") +
        "</div>";
    }).join("") + "</div>") : '<div class="dsb-vr-empty">本轮未命中历史向量记忆</div>';
    return '<details class="dsb-apple-step dsb-vr-step"' + (stepKey ? (' data-proc-key="' + esc(stepKey) + '"') : "") + openAttr + ">" +
      '<summary><span class="dsb-tl-dot is-done"></span>' +
      '<span class="dsb-tl-tname">自动向量召回 · 命中 ' + items.length + " 条</span>" +
      (dLbl ? '<span class="dsb-tl-tdur">' + esc(dLbl) + "</span>" : "") +
      "</summary>" + cardsHtml + "</details>";
  }

  var api = {
    formatLatexMathHtml: formatLatexMathHtml,
    renderMermaidSvgHtml: renderMermaidSvgHtml,
    renderRichMarkdown: renderRichMarkdown,
    renderPreviewMarkdownHtml: renderPreviewMarkdownHtml,
    renderVectorRecallStepHtml: renderVectorRecallStepHtml
  };
  if (root && typeof root === "object") root.__DSB_RICH_MD__ = api;
  if (typeof module !== "undefined" && module.exports) module.exports = api;
})(typeof window !== "undefined" ? window : globalThis);
