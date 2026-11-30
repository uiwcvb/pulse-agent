"""
[Module Responsibility]
Unified Memory v3 · 8-Minute Sleep-Time Consolidation Compiler & Verify-Before-Act Gateway
(`server/core/memory_consolidation_v3.py`).

Implements the clean 3-tier single-source-of-truth memory architecture:
- L0 (`core_blocks` + human-readable mirror `profile/core_memory.md`):
  5 fixed in-place-overwritten slots (`identity_rules`, `user_profile`, `life_dossier`,
  `active_projects`, `recent_state`), never blindly truncated, shared across main chat,
  curiosity engine, and subtasks.
- L1 (`entity_facts`, `entity_relations`, `episodes`, `memory_vectors`):
  The single structured long-term truth store; 8-minute consolidation reconciles clean
  triples, 1-hop relations, and episodes directly here without double-writing legacy
  `memories_v2` or emitting junk `特征_<sha1>` keys, and embeds new rows immediately.
- L2 (`memory_vault/notes/`):
  Pure long-form document/report library.
- Verify-Before-Act (`verify_before_act_recall`):
  36ms zero-LLM local preflight recall injected before curiosity questions and research
  subtasks so agents never ask questions whose answers are already archived.
"""
from __future__ import annotations

import logging
import re
import secrets
from typing import Any

from storage import node_display_name, normalize_node_source
from vault_manager import now_iso

logger = logging.getLogger(__name__)

CORE_BLOCK_SPECS: tuple[tuple[str, str, int], ...] = (
    ('identity_rules', '核心铁律与称呼偏好', 650),
    ('user_profile', '主人基本身份', 420),
    ('life_dossier', '健康用药与已有核心账户/习惯', 650),
    ('active_projects', '当前活跃主线与决策', 520),
    ('recent_state', '近 72 小时滚动动态', 1200),
)
_CORE_BLOCK_META = {k: (title, cap) for k, title, cap in CORE_BLOCK_SPECS}
_VALID_TTL = {'permanent', 'stateful', 'project', 'ephemeral'}


def build_unified_core_memory_block(memory_engine: Any, *, max_total_chars: int = 3400) -> str:
    """Read all active L0 core blocks in canonical order without truncating key life facts."""
    if memory_engine is None or not hasattr(memory_engine, 'get_memory_tables'):
        return ''
    try:
        tables = memory_engine.get_memory_tables()
        blocks = tables.list_core_blocks()
    except Exception:
        return ''
    if not blocks:
        return ''
    by_key = {str(b.get('block_key') or '').strip(): b for b in blocks if isinstance(b, dict)}
    ordered_keys = [k for k, _, _ in CORE_BLOCK_SPECS if k in by_key] + [
        k for k in by_key.keys() if k not in _CORE_BLOCK_META
    ]
    out: list[str] = ['【L0 常驻核心大脑（全入口共享，已记录事实禁止装作不知反问）】']
    used = 0
    for k in ordered_keys:
        b = by_key[k]
        content = str(b.get('content') or '').strip()
        if not content:
            continue
        title = str(b.get('title') or (_CORE_BLOCK_META.get(k, (k, 500))[0])).strip()
        cap = int(_CORE_BLOCK_META.get(k, (title, 500))[1])
        piece = f'### {title} ({k})\n{content[:cap]}'
        if used + len(piece) > max_total_chars and len(out) > 1:
            break
        out.append(piece)
        used += len(piece)
    return '\n'.join(out) if len(out) > 1 else ''


def mirror_core_blocks_to_vault(memory_engine: Any) -> None:
    """Write a clean human-auditable Markdown mirror to `memory_vault/profile/core_memory.md`."""
    vault = getattr(memory_engine, 'vault', None)
    if vault is None:
        return
    try:
        block_md = build_unified_core_memory_block(memory_engine, max_total_chars=3600)
        if not block_md:
            return
        body = (
            '# L0 常驻核心大脑镜像 (Core Memory)\n\n'
            f'> 自动更新时间：{now_iso()} · 由 8 分钟增量整理原地维护，主对话 / 好奇心 / 子任务统一共享\n\n'
            + block_md
            + '\n'
        )
        vault.write('profile/core_memory.md', body)
    except Exception as exc:
        logger.debug('mirror_core_blocks_to_vault failed: %s', exc)


def build_sleep_consolidate_v3_prompt(
    memory_engine: Any,
    *,
    digest: str,
    raw_pins: str,
    raw_imp: str,
    missing_imp: list[str],
    existing_traits: str,
) -> str:
    """Build the v3 8-minute incremental compiler prompt (L0 in-place + L1 single truth + L2 docs)."""
    core_now = build_unified_core_memory_block(memory_engine, max_total_chars=2400) or '（尚未初始化）'
    imp_sections = [ln.strip() for ln in (raw_imp or '').splitlines() if ln.startswith('## ')]
    return (
        '你是后台 8 分钟增量记忆编译器（Unified Memory v3：L0 常驻核心大脑 + L1 唯一结构化事实库 + L2 长文档库）。\n'
        '请检查下方最近对话与工具执行实录，提取真正有长期价值的客观事实、状态变更、决策与可复用方案。\n'
        '核心编译规则：\n'
        '1. **L0 原地覆写 (`core_block_updates`)**：仅当出现高致命底牌变更时输出完整覆写后的精简正文（每块 <=450 字、简洁要点、禁止无限追加）：\n'
        '   - `life_dossier`：健康与长期用药（药名/剂量/长期性）、已有金融/平台核心账户（如券商/交易所）、稳定生活习惯；\n'
        '   - `active_projects`：当下正在推进的 3~5 条核心主线与最新拍板决策；\n'
        '   - `recent_state`：近 72 小时动态滚动状态（<=1200字，统一承载当前现行行程/车票、近期日程、活跃模型配置与待办；过期或被退改项直接原地删改）；\n'
        '   - `user_profile` / `identity_rules`：仅当基本身份或硬性铁律明确变更时更新。\n'
        '2. **L1 唯一结构化事实 (`facts`)**：用规范三元组 `{entity, attr, value, ttl_type, search_cues}` 输出；'
        '`ttl_type` 必须是 `permanent`（长期稳定）/ `stateful`（可变更状态）/ `project`（项目方案）/ `ephemeral`（几天内临时事项）；'
        '严禁把日常打情骂俏、角色扮演记录为“边界/底线/拒绝”规则！\n'
        '3. **L1 关系与情景 (`relations` / `episode`)**：若有重要实体关联（如账户归属/项目依赖）记入 `relations`；若有重要决策或排障历程总结为 1 条 `episode`。\n'
        '4. **L2 长笔记 (`note_slug` / `note_markdown`)**：仅当出现长篇可复用攻略/调研结论时才落盘 `notes/`，普通零碎事实只进 L1 勿写文档。\n'
        '若本轮无新客观事实、有效方案或待跟进事项，严格只输出 `NONE`。\n'
        '若有更新，严格输出单个 JSON 对象（未变更的字段省略或留空数组）：\n'
        '{\n'
        '  "core_block_updates": [{"block_key": "life_dossier|active_projects|recent_state|user_profile|identity_rules", "content": "合并精炼后的该块完整正文"}],\n'
        '  "facts": [{"entity": "规范实体名", "attr": "清晰属性名", "value": "客观结论与关键数据/URL", "ttl_type": "permanent|stateful|project|ephemeral", "search_cues": "同义词或英文关键词"}],\n'
        '  "relations": [{"src": "主体", "relation": "关系动词", "dst": "客体"}],\n'
        '  "episode": {"title": "短标题", "summary": "本轮关键事件与拍板结论", "entities": ["实体1"]},\n'
        '  "completed_or_updated_pins": [{"match": "旧关键词", "replacement": "更新后内容"}],\n'
        '  "impression_patches": [{"section": "1", "item_key": "条目名", "fact": "新事实"}],\n'
        '  "followups_to_add": [{"topic": "跟进事项", "context": "...", "due_hours": 12}],\n'
        '  "note_slug": "", "note_markdown": ""\n'
        '}\n\n'
        f'【当前 L0 常驻核心大脑】\n{core_now}\n\n'
        f'【当前置顶记忆】\n{raw_pins[:1400]}\n\n'
        f'【个人印象现有章节与待了解项】\n章节：{", ".join(imp_sections)}\n待了解：{", ".join(missing_imp[:10])}\n\n'
        f'【已有特征尾部（勿重复）】\n{existing_traits[-1200:]}\n\n'
        f'【近期新增对话与工具实录】\n{digest}'
    )


def apply_sleep_consolidate_v3_result(
    memory_engine: Any,
    data: dict[str, Any],
    *,
    existing_traits: str = '',
    raw_pins: str = '',
) -> tuple[bool, list[str]]:
    """
    Apply v3 8-minute consolidation payload cleanly:
    - Updates L0 `core_blocks` in-place + mirrors to `profile/core_memory.md`
    - Writes facts/relations/episodes ONLY to L1 (`memory_tables`) without double-writing legacy `memories_v2`
    - Syncs vectors for newly written items immediately so turn-1 recall stays 100% hot
    """
    if not isinstance(data, dict):
        return False, []
    tables = memory_engine.get_memory_tables()
    changed = False
    l0_changed = False
    delta_parts: list[str] = []

    # 1. L0 Core Memory in-place updates
    for cb in (data.get('core_block_updates') or [])[:5]:
        if not isinstance(cb, dict):
            continue
        bk = str(cb.get('block_key') or cb.get('key') or '').strip()
        content = str(cb.get('content') or '').strip()
        if bk not in _CORE_BLOCK_META or not content:
            continue
        title, cap = _CORE_BLOCK_META[bk]
        tables.set_core_block(bk, content[:cap], max_chars=cap)
        delta_parts.append(f'核心大脑更新({title})')
        changed = True
        l0_changed = True

    # 2. L1 Structured Facts (single source of truth, clean attributes, no memories_v2 double-write)
    for f in (data.get('facts') or [])[:12]:
        if not isinstance(f, dict):
            continue
        ent = str(f.get('entity') or '').strip()[:80]
        attr = str(f.get('attr') or '').strip()[:60]
        val = str(f.get('value') or '').strip()[:700]
        if not (ent and attr and val):
            continue
        ttl = str(f.get('ttl_type') or 'stateful').strip().lower()
        if ttl not in _VALID_TTL:
            ttl = 'stateful'
        cues = str(f.get('search_cues') or '').strip()[:160]
        res = tables.upsert_fact_reconciled(
            entity=ent, attr=attr, value=val, ttl_type=ttl, search_cues=cues,
            source_ref='sleep_consolidate_v3', bot_id='all', embed=True,
        )
        if res.get('op') != 'NOOP':
            delta_parts.append(f'{ent}·{attr}：{val[:60]}')
            changed = True

    # Backward compatibility for legacy `new_traits` / `experiences` fields (routed strictly to L1!)
    for tr in (data.get('new_traits') or [])[:4]:
        if isinstance(tr, str) and tr.strip() and tr.strip() not in existing_traits:
            clean_tr = tr.strip()
            attr_clean = clean_tr.split('：', 1)[0].split(':', 1)[0][:24] or '长期偏好'
            tables.upsert_fact_reconciled(
                entity='主人', attr=attr_clean, value=clean_tr,
                ttl_type='stateful', source_ref='sleep_consolidate_v3', bot_id='all', embed=True,
            )
            memory_engine.vault.append('profile/user_traits.md', f'- {now_iso()}（静默整理）{clean_tr}')
            delta_parts.append(clean_tr[:60])
            changed = True

    for ex in (data.get('experiences') or [])[:6]:
        if not isinstance(ex, dict):
            continue
        l0 = str(ex.get('l0') or ex.get('summary') or '').strip()
        l1 = str(ex.get('l1') or ex.get('detail') or ex.get('overview') or '').strip()
        if not (l0 or l1):
            continue
        urls = [str(u) for u in (ex.get('urls') or []) if u] if isinstance(ex.get('urls'), list) else []
        val_txt = f'{l0} — {l1}' if (l0 and l1 and l0 not in l1) else (l1 or l0)
        tables.upsert_fact_reconciled(
            entity=str(ex.get('topic') or '经验方案').strip()[:80],
            attr=str(ex.get('kind') or 'experience')[:40],
            value=val_txt[:700],
            ttl_type='project',
            search_cues=' '.join(urls[:2]),
            source_ref='sleep_consolidate_v3',
            bot_id='companion',
            embed=True,
        )
        delta_parts.append(f'经验沉淀：{l0[:60]}')
        changed = True

    # 3. L1 Relations (1-hop entity graph)
    for rel in (data.get('relations') or [])[:8]:
        if not isinstance(rel, dict):
            continue
        src_e = str(rel.get('src') or '').strip()[:60]
        rel_n = str(rel.get('relation') or '').strip()[:40]
        dst_e = str(rel.get('dst') or '').strip()[:60]
        if src_e and rel_n and dst_e:
            tables.upsert_relation(src_entity=src_e, relation=rel_n, dst_entity=dst_e)
            changed = True

    # 4. L1 Episode summary
    ep = data.get('episode')
    if isinstance(ep, dict):
        ep_t = str(ep.get('title') or '').strip()
        ep_s = str(ep.get('summary') or '').strip()
        if ep_t and ep_s:
            ents = [str(x).strip() for x in (ep.get('entities') or []) if str(x).strip()][:10]
            tables.add_episode(
                title=ep_t[:160], summary=ep_s[:2000], entities=ents,
                bot_id='all', source='phone', source_ref='sleep_consolidate_v3', tier='L0_detail', embed=True,
            )
            delta_parts.append(f'情景归档：{ep_t[:50]}')
            changed = True

    # 5. Compatible Pin updates
    pin_updates = data.get('completed_or_updated_pins') or []
    if isinstance(pin_updates, list) and pin_updates:
        pins = memory_engine.list_pins()
        pins_modified = False
        for pu in pin_updates[:4]:
            if not isinstance(pu, dict):
                continue
            match_kw = str(pu.get('match') or pu.get('old_keyword') or '').strip()
            repl_txt = str(pu.get('replacement') or pu.get('new_text') or '').strip()
            if not (match_kw and repl_txt):
                continue
            matched_any = False
            for p in pins:
                if match_kw in str(p.get('text') or ''):
                    p_src = normalize_node_source(p.get('source'))
                    src_tag = '[来源: PC端]' if p_src == 'pc' else ('[来源: 手机端]' if p_src == 'phone' else f'[来源: {node_display_name(p_src)}]')
                    p['text'] = (repl_txt if repl_txt.startswith('[来源:') else f'{src_tag} {repl_txt}')[:500]
                    matched_any = True
                    pins_modified = True
            if not matched_any and match_kw in raw_pins:
                pins.append({
                    'id': 'pin-' + secrets.token_hex(3),
                    'text': (repl_txt if repl_txt.startswith('[来源:') else f'[来源: 手机端] {repl_txt}')[:500],
                    'source': 'phone',
                })
                pins_modified = True
            delta_parts.append(f'状态确认：{repl_txt[:60]}')
        if pins_modified:
            memory_engine._save_pins(pins[-30:])
            changed = True

    # 6. Compatible impression patches & followups (also mirror patched facts into L1)
    patches = data.get('impression_patches') or []
    topic_upds = data.get('curiosity_topic_updates') or []
    followups = data.get('followups_to_add') or []
    if memory_engine.apply_impression_patches(patches=patches, topic_updates=topic_upds, followups=followups):
        for pt in (patches if isinstance(patches, list) else [])[:4]:
            if isinstance(pt, dict) and pt.get('fact'):
                ik = str(pt.get('item_key') or pt.get('key') or '个人印象').strip()
                fv = str(pt.get('fact') or '').strip()
                tables.upsert_fact_reconciled(
                    entity='主人', attr=ik[:80], value=fv,
                    ttl_type='permanent', source_ref='sleep_consolidate_v3', bot_id='all', embed=True,
                )
                delta_parts.append(f'印象更新({ik})：{fv[:60]}')
        changed = True

    # 7. L2 Long-form document note (only when genuine slug + substantial markdown provided)
    slug = re.sub(r'[^a-zA-Z0-9_-]', '', str(data.get('note_slug') or ''))[:40].lower()
    md_body = str(data.get('note_markdown') or '').strip()
    if slug and md_body:
        memory_engine.vault.write(f'notes/{slug}.md', md_body + f'\n\n> 更新时间：{now_iso()}\n')
        changed = True

    if l0_changed:
        mirror_core_blocks_to_vault(memory_engine)
    if changed:
        try:
            from core.memory_vector_sync import invalidate_attention_cache
            invalidate_attention_cache()
        except Exception:
            pass

    return changed, delta_parts


def verify_before_act_recall(
    memory_engine: Any,
    vault: Any,
    query_text: str,
    *,
    bot_id: str = 'companion',
    limit: int = 6,
    header: str = '【Verify-Before-Act 本地档案预检（以下为库中已有事实，严禁装作不知反问或重复调研）】',
) -> str:
    """Zero-LLM (~36ms) local L1+L2 preflight recall for curiosity turns and research subtasks."""
    q = str(query_text or '').strip()
    if not q or memory_engine is None:
        return ''
    try:
        from core.unified_recall import unified_cross_compaction_recall
        tables = memory_engine.get_memory_tables() if hasattr(memory_engine, 'get_memory_tables') else None
        ltm = getattr(memory_engine, 'long_term_memory', None)
        hits = unified_cross_compaction_recall(
            query=q[:600],
            bot_id=bot_id,
            limit=max(4, min(10, int(limit))),
            memory_tables=tables,
            ltm=ltm,
            vault=vault,
        )
        # Always surface direct L1 entity_facts matches ahead of noisy legacy LTM/vault snippets
        direct_fact_hits: list[dict[str, Any]] = []
        if tables is not None and hasattr(tables, 'query_facts'):
            try:
                for f in tables.query_facts(query=q[:600], limit=3):
                    direct_fact_hits.append({
                        'source_type': 'entity_fact',
                        'key': f"ef:{f.get('id')}",
                        'badge': f"事实:{f.get('entity', '')}",
                        'title': f"{f.get('entity', '')} · {f.get('attr', '')}",
                        'body': str(f.get('value') or '')[:380],
                        'score': float(f.get('score') or 0.0),
                    })
            except Exception:
                pass
        merged: list[dict[str, Any]] = []
        seen_keys: set[str] = set()
        for item in [*direct_fact_hits, *(hits or [])]:
            k = str(item.get('key') or f"{item.get('title')}:{str(item.get('body') or '')[:40]}")
            if k in seen_keys:
                continue
            seen_keys.add(k)
            merged.append(item)
        if merged:
            def _prio(item: dict[str, Any]) -> tuple[int, float]:
                st = str(item.get('source_type') or '')
                rank_bucket = 0 if st in ('entity_fact', 'entity_relation') else (1 if st == 'episode' else 2)
                return (rank_bucket, -float(item.get('score') or 0.0))
            hits = sorted(merged, key=_prio)
        if not hits:
            return ''
        lines = [header]
        for h in hits[:limit]:
            badge = str(h.get('badge') or '').strip()
            title = str(h.get('title') or '').strip()
            body = str(h.get('body') or '').strip().replace('\n', ' ')[:240]
            prefix = f'[{badge}] ' if badge else ''
            lines.append(f'- {prefix}{title}：{body}' if body and body != title else f'- {prefix}{title}')
        return '\n'.join(lines)
    except Exception as exc:
        logger.debug('verify_before_act_recall skipped: %s', exc)
        return ''
