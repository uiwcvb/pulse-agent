"""Regression & static guard suite for the 5-Blade Overhaul (no toxic caps, reapers, or secret leaks)."""
from __future__ import annotations

import base64
import ipaddress
import json
import re
import subprocess
import sys
import types
from pathlib import Path

import pytest

SERVER_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = SERVER_DIR.parent
if str(SERVER_DIR) not in sys.path:
    sys.path.insert(0, str(SERVER_DIR))

from core.blackboard_scheduler_helpers import next_cron_timestamp
from main import create_app
from vault_manager import Vault


def _make_brain(tmp_path: Path, monkeypatch):
    monkeypatch.setenv('AGENT_TOKEN', 'test-token-guard')
    app = create_app(tmp_path / 'data', scheduler=False)
    dummy_sk = 'sk-test-' + 'guard-1234567890'
    app.state.store.config.small_brain.api_key = dummy_sk
    app.state.store.config.small_brain.base_url = 'https://api.example.com/v1'
    app.state.store.config.small_brain.model = 'deepseek-v4.1-flash'
    app.state.store.config.big_brain.api_key = dummy_sk
    app.state.store.config.big_brain.base_url = 'https://api.example.com/v1'
    app.state.store.config.big_brain.model = 'deepseek-v4.1-flash'
    return app.state.brain


def _make_luhn_card(prefix15: str) -> str:
    digits = [int(c) for c in prefix15]
    total = 0
    for idx, d in enumerate(reversed(digits + [0])):
        val = d * 2 if idx % 2 == 1 else d
        if val > 9:
            val -= 9
        total += val
    check = (10 - (total % 10)) % 10
    return f'{prefix15}{check}'


def _collect_repo_text_files() -> list[Path]:
    """Collect all tracked/repo text files across server/, server/tests/, scripts/, docs/, desktop/, android/app/src/main/, .agents/, and root."""
    skip_parts = {'.venv', '__pycache__', '.pytest_cache', 'node_modules', 'data', 'build', '.gradle', 'work', 'dist', 'private', '.git'}
    skip_rel_paths = {
        'android/app/src/main/assets/transport.json',
        'desktop/dsh-plugin/bridge_config.json',
    }
    text_exts = {
        '.py', '.kt', '.java', '.cs', '.aidl', '.js', '.mjs', '.ts', '.tsx', '.css', '.html',
        '.ps1', '.sh', '.bat', '.cmd', '.md', '.txt', '.json', '.xml',
        '.yml', '.yaml', '.toml', '.ini', '.cfg', '.gradle', '.properties',
        '.env', '.example', '.service',
    }
    candidates: list[Path] = []
    try:
        tracked = subprocess.check_output(
            ['git', '-C', str(REPO_ROOT), 'ls-files', '--cached', '--others', '--exclude-standard'],
            text=True,
            stderr=subprocess.DEVNULL,
        ).splitlines()
        for rel in tracked:
            p = REPO_ROOT / rel
            if p.is_file():
                candidates.append(p)
    except Exception:
        roots = (
            SERVER_DIR,
            REPO_ROOT / 'scripts',
            REPO_ROOT / 'docs',
            REPO_ROOT / 'desktop',
            REPO_ROOT / 'android' / 'app' / 'src' / 'main',
            REPO_ROOT / '.agents',
        )
        for base in roots:
            if base.exists():
                candidates.extend(p for p in base.rglob('*') if p.is_file())
        for root_f in REPO_ROOT.iterdir():
            if root_f.is_file():
                candidates.append(root_f)

    files: list[Path] = []
    seen: set[str] = set()
    for p in candidates:
        try:
            rel = p.relative_to(REPO_ROOT).as_posix()
        except ValueError:
            continue
        if rel in seen or rel in skip_rel_paths:
            continue
        seen.add(rel)
        if set(p.relative_to(REPO_ROOT).parts) & skip_parts:
            continue
        if p.suffix.lower() not in text_exts and p.name not in ('.gitignore', 'Dockerfile', 'Makefile'):
            continue
        files.append(p)
    return sorted(files)


def test_static_no_toxic_limits_guard():
    banned_tokens = (
        '_strip_multimodal_images',
        'reap_idle_browsers',
        '_browser_idle_reaper',
        '_stop_cloud_computer_fire_and_forget',
        '_auto_release_phone_if_used',
        'IDLE_AUTO_RELEASE_MS',
        'MAX_HIST_STEPS_PER_TURN',
        'repeat(24)',
        'budget_warned_15',
        'codex-computer-use.exe',
        'luakit-webkit2',
    )

    # Bare and regex-escaped IPv4 matcher (catches both 1.2.3.4 and 1\.2\.3\.4)
    ipv4_re = re.compile(r'(?<!\d)(\d{1,3})\\?\.(\d{1,3})\\?\.(\d{1,3})\\?\.(\d{1,3})(?!\d)')
    email_re = re.compile(r'(?<![A-Za-z0-9._%+-])([A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,})(?![A-Za-z0-9.-])')
    # Local Windows/macOS absolute user/personal paths (macOS /Users/ is case-sensitive to avoid REST API /v1/users/me)
    local_path_re = re.compile(
        r'(?:'
        r'(?i:file:///+[A-Za-z]:/)'
        r'|(?i:[A-Za-z]:[\\/]+Users[\\/]+(?!demo\b|test\b|user\b|alice\b|bob\b|example\b|YourName\b|<)[A-Za-z0-9._-]+)'
        r'|(?i:[D-Z]:[\\/]+(?:bubuki|dsh|DeepSeek-Harness|Users|Projects|Work)\b)'
        r'|(?<![A-Za-z0-9._/-])/Users/(?!demo\b|test\b|user\b|alice\b|bob\b|example\b|YourName\b|<)[A-Za-z0-9._-]+'
        r')'
    )
    live_secret_re = re.compile(
        r'(?:'
        r'\bsk-[A-Za-z0-9_-]{20,}\b'
        r'|\bgh[po]_[A-Za-z0-9]{20,}\b'
        r'|\bAIza[0-9A-Za-z_-]{35}\b'
        r'|\bAKIA[0-9A-Z]{16}\b'
        r'|\bxox[baprs]-[0-9A-Za-z-]{20,}\b'
        r'|-----BEGIN [A-Z ]*PRIVATE KEY-----[\r\n]+[A-Za-z0-9+/=]{16,}'
        r')'
    )
    # Assembled private infrastructure / personal handle / PII guards (no raw literals stored)
    private_marker_patterns = (
        ('private domain', re.compile('bubuki' + r'\.' + 'dev', re.IGNORECASE)),
        ('personal handle', re.compile('uiwcv' + 'h', re.IGNORECASE)),
        ('private node prefix', re.compile('bb-' + 'jp-', re.IGNORECASE)),
        ('private relay name', re.compile('token' + 'harbor', re.IGNORECASE)),
        ('private device model', re.compile('23116' + 'PN5BC', re.IGNORECASE)),
    )

    allowed_email_domains = (
        'example.com',
        'example.org',
        'example.net',
        'example.invalid',
        'test.local',
        'localhost',
        'local.invalid',
        'test.com',
        'test.org',
        'invalid',
    )
    allowed_special_ips = {
        '1.1.1.1',
        '8.8.8.8',
        '8.8.4.4',
        '9.9.9.9',
        '1.2.3.4',
        '93.184.216.34',  # IANA example.org RFC 2606 test address
        '255.255.255.255',
        '255.255.255.0',
        '255.255.0.0',
    }
    version_prefix_re = re.compile(
        r'(?:Chrome|Chromium|Edg|Safari|Firefox|Version|Android|AssemblyVersion\(["\']?|v|release)/?$',
        re.IGNORECASE,
    )

    def _is_disallowed_ip(groups: tuple[str, str, str, str], line: str, start: int) -> bool:
        try:
            nums = [int(g) for g in groups]
        except ValueError:
            return False
        if any(n > 255 for n in nums) or nums[0] == 0:
            return False
        ip_text = '.'.join(str(n) for n in nums)
        if ip_text in allowed_special_ips:
            return False
        prefix = line[max(0, start - 24):start]
        if version_prefix_re.search(prefix):
            return False
        try:
            addr = ipaddress.ip_address(ip_text)
        except ValueError:
            return False
        if addr.is_loopback or addr.is_unspecified or addr.is_private or addr.is_link_local or addr.is_multicast:
            return False
        # Allow standard RFC 5737 documentation/test IPv4 ranges and CGNAT
        if any(
            addr in ipaddress.ip_network(net)
            for net in ('192.0.2.0/24', '198.51.100.0/24', '203.0.113.0/24', '100.64.0.0/10')
        ):
            return False
        return True

    def _is_allowed_email(email_addr: str) -> bool:
        dom = email_addr.rsplit('@', 1)[1].lower()
        return any(dom == d or dom.endswith('.' + d) for d in allowed_email_domains)

    hits: list[str] = []
    this_file_rel = Path(__file__).resolve().relative_to(REPO_ROOT).as_posix()
    scan_files = _collect_repo_text_files()
    assert len(scan_files) >= 50, f'Expected full repo scan, only found {len(scan_files)} files'

    for p in scan_files:
        rel = p.relative_to(REPO_ROOT).as_posix()
        txt = p.read_text('utf-8', errors='ignore')

        # 1. Banned legacy toxic symbols (production files only; skip tests/)
        if not rel.startswith('server/tests/') and not rel.startswith('server/dsh_brain/tests/'):
            for tok in banned_tokens:
                if tok in txt:
                    hits.append(f'{rel} contains banned legacy symbol {tok}')

        # 2. Live API keys / private PEM material (full repo including tests/scripts/docs)
        for m in live_secret_re.finditer(txt):
            hits.append(f'{rel} contains live secret/key pattern ({m.group(0)[:14]}...)')

        # 3. Line-by-line scan for public IPs (bare & escaped), non-example emails, local paths, private markers
        for lineno, line in enumerate(txt.splitlines(), 1):
            for m in ipv4_re.finditer(line):
                if _is_disallowed_ip(m.groups(), line, m.start()):
                    hits.append(f'{rel}:{lineno} contains hardcoded public IPv4 literal')
            for m in email_re.finditer(line):
                if not _is_allowed_email(m.group(1)):
                    hits.append(f'{rel}:{lineno} contains non-example email address')
            for m in local_path_re.finditer(line):
                hits.append(f'{rel}:{lineno} contains hardcoded local absolute path')
            if rel != this_file_rel:
                for label, pat in private_marker_patterns:
                    if pat.search(line):
                        hits.append(f'{rel}:{lineno} contains disallowed {label}')

    assert not hits, 'Found banned legacy symbols or privacy/secret leaks:\n' + '\n'.join(hits)


def test_vault_write_guard_redacts_secrets_and_pii(tmp_path: Path):
    vault = Vault(tmp_path / 'vault')
    sample_sk = 'sk-amr-' + 'AbCdEf1234567890XyZ'
    sample_cn_id = '11010519491231002X'
    sample_card = _make_luhn_card('622202100111222')
    pem_block = '-----BEGIN RSA ' + 'PRIVATE KEY-----\nMIIBOgIBAAJBALeFakeKeyMaterialHere\n-----END RSA ' + 'PRIVATE KEY-----'

    raw_doc = (
        '# 敏感信息测试\n'
        f'- key: {sample_sk}\n'
        f'- id: {sample_cn_id}\n'
        f'- card: {sample_card}\n'
        f'{pem_block}\n'
    )
    vault.write('notes/secret_check.md', raw_doc)
    saved = vault.read('notes/secret_check.md')

    assert sample_sk not in saved
    assert 'sk-amr***REDACTED***' in saved
    assert sample_cn_id not in saved
    assert '110*************2X' in saved
    assert sample_card not in saved
    assert '6222********' in saved
    assert 'MIIBOgIBAAJBALeFakeKeyMaterialHere' not in saved
    assert '[PRIVATE_KEY_REDACTED]' in saved


@pytest.mark.asyncio
async def test_3frame_rolling_vision_window_and_reasoning_content_preserved(tmp_path: Path, monkeypatch):
    brain = _make_brain(tmp_path, monkeypatch)
    fake_png_b64 = base64.b64encode(b'\x89PNG\r\n\x1a\n' + b'0' * 32).decode('ascii')
    shot_idx = 0

    async def fake_execute(name: str, args: dict):
        nonlocal shot_idx
        shot_idx += 1
        return {
            'ok': True,
            'frame_hash': f'fh_{shot_idx}',
            '_multimodal_b64': fake_png_b64,
            '_multimodal_mime': 'image/png',
            '_multimodal_caption': f'frame_cap_{shot_idx}',
        }

    brain.harness.execute = fake_execute  # type: ignore[method-assign]
    recorded_calls: list[list[dict]] = []
    step_n = 0

    async def fake_complete(messages, tools=None, big=False, **kwargs):
        nonlocal step_n
        step_n += 1
        recorded_calls.append(messages)
        if step_n <= 4:
            return {
                'role': 'assistant',
                'content': f'第 {step_n} 步检查',
                'reasoning_content': f'internal_cot_{step_n}',
                'tool_calls': [{
                    'id': f'call_vis_{step_n}',
                    'type': 'function',
                    'function': {'name': 'list_dir', 'arguments': json.dumps({'path': f'step_{step_n}'})},
                }],
            }
        return {'role': 'assistant', 'content': '四帧界面变化已核对完成。', 'tool_calls': []}

    brain.complete = fake_complete  # type: ignore[method-assign]
    out = await brain.chat('请连续检查四步画面', bot_id='companion', source='phone')
    assert '四帧界面变化已核对完成' in out['text']
    assert step_n == 5

    last_msgs = recorded_calls[-1]
    assistant_cots = [m.get('reasoning_content') for m in last_msgs if m.get('role') == 'assistant' and m.get('reasoning_content')]
    assert assistant_cots == ['internal_cot_1', 'internal_cot_2', 'internal_cot_3', 'internal_cot_4']

    tail = last_msgs[-1]
    assert tail['role'] == 'user' and isinstance(tail['content'], list)
    text_parts = [p['text'] for p in tail['content'] if p.get('type') == 'text']
    img_parts = [p for p in tail['content'] if p.get('type') == 'image_url']
    assert len(img_parts) == 3
    joined_caps = '\n'.join(text_parts)
    assert '[首帧基准] frame_cap_1' in joined_caps
    assert 'frame_cap_2' not in joined_caps
    assert '[上一步画面] frame_cap_3' in joined_caps
    assert '[当前最新画面] frame_cap_4' in joined_caps


@pytest.mark.asyncio
async def test_reply_op_silent_emits_zero_visible_bubbles(tmp_path: Path, monkeypatch):
    brain = _make_brain(tmp_path, monkeypatch)
    published: list[dict] = []
    orig_publish = brain.publish

    async def capture_publish(evt: dict):
        published.append(evt)
        return await orig_publish(evt)

    brain.publish = capture_publish  # type: ignore[method-assign]

    async def silent_complete(messages, tools=None, big=False, **kwargs):
        return {
            'role': 'assistant',
            'content': '',
            'tool_calls': [{
                'id': 'call_silent_1',
                'type': 'function',
                'function': {'name': 'reply', 'arguments': json.dumps({'op': 'silent', 'reason': 'user_sleeping'})},
            }],
        }

    brain.complete = silent_complete  # type: ignore[method-assign]
    before_count = len([m for m in brain.store.state['messages'] if m.get('role') == 'assistant'])
    out = await brain.chat('夜间主动巡检', bot_id='companion', source='phone')
    after_count = len([m for m in brain.store.state['messages'] if m.get('role') == 'assistant'])

    assert out.get('status') == 'silent'
    assert out.get('silent') is True
    assert after_count == before_count
    assert not any(
        e.get('type') == 'message' and isinstance(e.get('message'), dict) and e['message'].get('role') == 'assistant'
        for e in published
    )


@pytest.mark.asyncio
async def test_admin_bot_config_locked_outside_user_direct(tmp_path: Path, monkeypatch):
    brain = _make_brain(tmp_path, monkeypatch)

    tok_origin = brain.turn_origin_context.set('autonomous')
    tok_hop = brain.hop_depth.set(0)
    try:
        res_auto = await brain._tool_admin({'op': 'bot', 'action': 'create', 'name': 'RogueBot'})
        assert res_auto.get('ok') is False
        assert '权限锁定' in str(res_auto.get('error') or '')
    finally:
        brain.hop_depth.reset(tok_hop)
        brain.turn_origin_context.reset(tok_origin)

    tok_origin = brain.turn_origin_context.set('user_direct')
    tok_hop = brain.hop_depth.set(1)
    try:
        res_hop = await brain._tool_admin({'op': 'bot', 'action': 'delete', 'bot_id': 'research'})
        assert res_hop.get('ok') is False
        assert '权限锁定' in str(res_hop.get('error') or '')
    finally:
        brain.hop_depth.reset(tok_hop)
        brain.turn_origin_context.reset(tok_origin)

    tok_origin = brain.turn_origin_context.set('user_direct')
    tok_hop = brain.hop_depth.set(0)
    brain.activity = 'ready'
    try:
        res_ok = await brain._tool_admin({'op': 'bot', 'action': 'create', 'name': 'DirectAllowedBot', 'bot_id': 'direct_allowed'})
        assert res_ok.get('created') is True
    finally:
        brain.hop_depth.reset(tok_hop)
        brain.turn_origin_context.reset(tok_origin)


@pytest.mark.asyncio
async def test_blackboard_anti_storm_mute_and_cron_expr(tmp_path: Path, monkeypatch):
    brain = _make_brain(tmp_path, monkeypatch)

    mute_res = await brain.blackboard_engine.execute({'action': 'mute'})
    assert mute_res['blackboard_muted'] is True
    muted_post = await brain.blackboard_engine.execute({'action': 'post', 'mentions': ['@research'], 'text': 'Muted Ping'})
    assert muted_post['ok'] is True
    assert muted_post['woken'] == []

    unmute_res = await brain.blackboard_engine.execute({'action': 'unmute'})
    assert unmute_res['blackboard_muted'] is False

    tok_hop = brain.hop_depth.set(2)
    try:
        hop_post = await brain.blackboard_engine.execute({'action': 'post', 'mentions': ['@research'], 'text': 'Depth 2 Ping'})
        assert hop_post['ok'] is True
        assert hop_post['woken'] == []
    finally:
        brain.hop_depth.reset(tok_hop)

    sched_res = await brain.blackboard_engine.execute({
        'action': 'schedule',
        'text': '每日晨间简报',
        'cron_expr': '30 9 * * 1-5',
        'exec_action': 'notify_user',
    })
    assert sched_res['ok'] is True
    assert sched_res['status'] == 'scheduled'
    assert sched_res['post']['schedule']['kind'] == 'routine'
    assert sched_res['post']['schedule']['cron_expr'] == '30 9 * * 1-5'
    assert sched_res['post']['due_at'] > 0
    assert next_cron_timestamp('*/15 * * * *', 1_700_000_000.0) > 1_700_000_000.0


@pytest.mark.asyncio
async def test_cloud_upload_alias_and_focused_type(tmp_path: Path, monkeypatch):
    brain = _make_brain(tmp_path, monkeypatch)
    calls: list[tuple] = []

    class FakeClient:
        async def upload_file(self, src_file: Path, remote_name: str = ''):
            calls.append(('upload_file', src_file.name, remote_name))
            return {'ok': True, 'path': f'workspace/uploads/{remote_name}', 'bytes': src_file.stat().st_size, 'sha256': 'abc'}

        async def call(self, method: str, path: str, body=None, **kw):
            calls.append((method, path, body))
            return {'ok': True, 'title': 'Cloud', 'url': 'https://example.org', 'x': 300, 'y': 200}

    brain.computer = types.SimpleNamespace(client=FakeClient())

    uploads_dir = brain.harness.root / 'uploads'
    uploads_dir.mkdir(parents=True, exist_ok=True)
    (uploads_dir / 'sample.txt').write_text('hello-cloud', encoding='utf-8')

    up_res = await brain._tool_cloud_desktop({'op': 'upload', 'path': 'sample.txt'})
    assert up_res['ok'] is True
    assert up_res['op'] == 'push_file'
    assert up_res['desktop_path'] == 'workspace/uploads/sample.txt'
    assert any(c[0] == 'upload_file' and c[2] == 'sample.txt' for c in calls)

    type_ok = await brain._tool_cloud_desktop({'op': 'type', 'text': 'hello focused', 'submit': True})
    assert type_ok['ok'] is True
    assert any(c[1] == '/input' and c[2]['kind'] == 'type' and c[2]['text'] == 'hello focused' and c[2]['submit'] is True for c in calls if len(c) > 2)

    type_blocked = await brain._tool_cloud_desktop({'op': 'type', 'text': 'nope', 'allow_focused': False})
    assert type_blocked['ok'] is False
    assert 'allow_focused=False' in str(type_blocked.get('error') or '')
