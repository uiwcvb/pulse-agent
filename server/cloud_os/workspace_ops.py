"""
[Module Responsibility]
Cloud Computer v2 Native Workspace Operations (`server/cloud_os/workspace_ops.py`).

Provides the three core mobile/desktop productivity APIs directly inside `proactive-desktop`:
1. Live headless `tmux` PTY terminal screen capture & key/command injection (`/terminal/*`);
2. Hierarchical workspace/downloads file explorer, UTF-8 text preview & atomic edit, mkdir,
   binary download, and 7-day soft-delete recycle bin (`~/.trash`) (`/workspace/*`, `/trash/*`);
3. Real disk usage & top-directory patrol report (`/disk/report`) for UI status bars and
   0-token blackboard disk-cleanup patrol.
"""
from __future__ import annotations

import asyncio
import json
import os
import re
import shutil
import subprocess
import time
import urllib.parse
from pathlib import Path
from typing import Any

from fastapi import Depends, HTTPException
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field

from cloud_os.tmux_terminal import TMUX_SESSION_NAME, _tmux_sock, ensure_single_tmux_terminal

_ANSI_RE = re.compile(r'\x1b\[[0-?]*[ -/]*[@-~]|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)|\x1b[@-Z\\-_]')
_TEXT_EXTS = {
    '.txt', '.md', '.markdown', '.py', '.js', '.ts', '.tsx', '.jsx', '.mjs', '.cjs',
    '.json', '.yaml', '.yml', '.toml', '.ini', '.cfg', '.conf', '.env', '.sh', '.bash',
    '.zsh', '.css', '.scss', '.html', '.htm', '.xml', '.svg', '.sql', '.csv', '.tsv',
    '.log', '.kt', '.java', '.go', '.rs', '.c', '.cpp', '.h', '.hpp', '.dockerfile',
}
_IMAGE_EXTS = {'.png', '.jpg', '.jpeg', '.webp', '.gif', '.bmp'}
_ALLOWED_KEYS = {
    'Enter', 'Tab', 'Escape', 'BSpace', 'Up', 'Down', 'Left', 'Right',
    'Home', 'End', 'PPage', 'NPage', 'C-c', 'C-d', 'C-l', 'C-z', 'C-a', 'C-e', 'C-u',
}
_PROTECTED_PREFIXES = ('services/', 'memory_vault/', '.config/', '.local/')


class TerminalSendInput(BaseModel):
    text: str = Field(default='', max_length=4000)
    enter: bool = Field(default=True)
    key: str = Field(default='', max_length=32)
    session: str = Field(default=TMUX_SESSION_NAME, max_length=40)
    lines: int = Field(default=200, ge=30, le=600)


class FileWriteInput(BaseModel):
    path: str = Field(min_length=1, max_length=260)
    content: str = Field(default='', max_length=1_200_000)


class MkdirInput(BaseModel):
    path: str = Field(min_length=1, max_length=260)


class TrashRestoreInput(BaseModel):
    trash_id: str = Field(min_length=1, max_length=160)


def _strip_ansi(raw: str) -> str:
    return _ANSI_RE.sub('', raw or '').replace('\r\n', '\n').replace('\r', '\n')


def _safe_session_name(raw: str) -> str:
    s = re.sub(r'[^a-zA-Z0-9_-]', '', str(raw or '').strip())[:32]
    return s or TMUX_SESSION_NAME


def _trash_root(desktop: Any) -> Path:
    p = Path(desktop.home) / '.trash'
    p.mkdir(parents=True, exist_ok=True)
    return p


def _trash_meta_path(desktop: Any) -> Path:
    return _trash_root(desktop) / '.manifest.json'


def _load_trash_meta(desktop: Any) -> dict[str, Any]:
    mp = _trash_meta_path(desktop)
    if not mp.is_file():
        return {}
    try:
        data = json.loads(mp.read_text('utf-8'))
        return data if isinstance(data, dict) else {}
    except Exception:
        return {}


def _save_trash_meta(desktop: Any, data: dict[str, Any]) -> None:
    mp = _trash_meta_path(desktop)
    tmp = mp.with_suffix('.tmp')
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding='utf-8')
    tmp.replace(mp)


def _prune_expired_trash(desktop: Any, max_age_sec: float = 7 * 86400) -> int:
    meta = _load_trash_meta(desktop)
    root = _trash_root(desktop)
    now = time.time()
    removed = 0
    for tid in list(meta.keys()):
        entry = meta.get(tid) or {}
        if (now - float(entry.get('deleted_at') or 0.0)) > max_age_sec:
            target = root / tid
            if target.is_dir():
                shutil.rmtree(target, ignore_errors=True)
            else:
                target.unlink(missing_ok=True)
            meta.pop(tid, None)
            removed += 1
    if removed:
        _save_trash_meta(desktop, meta)
    return removed


def _resolve_dir_or_file(desktop: Any, raw_path: str, *, allow_root: bool = False) -> tuple[str, Path, Path]:
    norm = str(raw_path or 'workspace').strip().replace('\\', '/').strip('/')
    if not norm:
        norm = 'workspace'
    if ':' in norm or '..' in norm.split('/'):
        raise ValueError('路径无效')
    ns, _, rel = norm.partition('/')
    roots = {'workspace': Path(desktop.workspace).resolve(), 'downloads': Path(desktop.files).resolve()}
    if ns not in roots:
        raise ValueError('仅支持 workspace 或 downloads 目录')
    root = roots[ns]
    root.mkdir(parents=True, exist_ok=True)
    if not rel:
        if allow_root:
            return ns, root, root
        raise ValueError('不能直接操作根目录')
    target = (root / rel).resolve()
    if not target.is_relative_to(root):
        raise ValueError('路径越界')
    return ns, root, target


def _dir_size_bytes(path: Path, *, max_entries: int = 4000) -> int:
    total = 0
    seen = 0
    try:
        for dirpath, _dirnames, filenames in os.walk(path, followlinks=False):
            for fn in filenames:
                seen += 1
                if seen > max_entries:
                    return total
                try:
                    total += (Path(dirpath) / fn).stat().st_size
                except OSError:
                    pass
    except OSError:
        pass
    return total


def build_disk_report(desktop: Any) -> dict[str, Any]:
    """Compute real disk usage, workspace breakdown, cache size, and trash count."""
    ws = Path(desktop.workspace).resolve()
    home = Path(desktop.home).resolve()
    ws.mkdir(parents=True, exist_ok=True)
    usage = shutil.disk_usage(ws)
    pct = round((usage.used / max(1, usage.total)) * 100.0, 1)

    top_dirs: list[dict[str, Any]] = []
    for child in ws.iterdir():
        if child.is_symlink():
            continue
        try:
            sz = _dir_size_bytes(child, max_entries=1500) if child.is_dir() else child.stat().st_size
            top_dirs.append({
                'name': child.name,
                'path': 'workspace/' + child.name,
                'is_dir': child.is_dir(),
                'bytes': sz,
                'mb': round(sz / (1024 * 1024), 2),
            })
        except OSError:
            pass
    top_dirs.sort(key=lambda x: x['bytes'], reverse=True)

    cache_bytes = 0
    for c_rel in ('.cache', '.npm/_cacache', 'tmp'):
        cp = home / c_rel
        if cp.exists() and not cp.is_symlink():
            cache_bytes += _dir_size_bytes(cp, max_entries=1200)

    _prune_expired_trash(desktop)
    trash_meta = _load_trash_meta(desktop)
    ws_bytes = sum(x['bytes'] for x in top_dirs)

    return {
        'ok': True,
        'disk_total_gb': round(usage.total / (1024 ** 3), 2),
        'disk_used_gb': round(usage.used / (1024 ** 3), 2),
        'disk_free_gb': round(usage.free / (1024 ** 3), 2),
        'disk_used_pct': pct,
        'workspace_mb': round(ws_bytes / (1024 * 1024), 2),
        'cache_mb': round(cache_bytes / (1024 * 1024), 2),
        'trash_count': len(trash_meta),
        'top_items': top_dirs[:10],
    }


def _tmux_env(desktop: Any) -> tuple[dict[str, str], str]:
    env = dict(desktop._proxy_env()) if hasattr(desktop, '_proxy_env') else dict(os.environ)
    env.setdefault('HOME', str(desktop.home))
    env['SHELL'] = '/bin/bash'
    sock = _tmux_sock(env)
    return env, sock


def capture_terminal_screen(desktop: Any, *, session: str = TMUX_SESSION_NAME, lines: int = 200) -> dict[str, Any]:
    sess = _safe_session_name(session)
    env, sock = _tmux_env(desktop)
    if os.name == 'nt' or not shutil.which('tmux'):
        return {
            'ok': True,
            'available': False,
            'session': sess,
            'sessions': [sess],
            'cwd': str(desktop.workspace),
            'command': '',
            'screen': 'tmux 仅在 Linux 云电脑环境中可用',
        }
    ensure_single_tmux_terminal(env, Path(desktop.workspace), attach_gui=False)
    if sess != TMUX_SESSION_NAME:
        has_s = subprocess.run(
            ['tmux', '-S', sock, 'has-session', '-t', sess],
            env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        ).returncode == 0
        if not has_s:
            subprocess.run(
                ['tmux', '-S', sock, 'new-session', '-d', '-x', '160', '-y', '44', '-s', sess, '-c', str(desktop.workspace), '/bin/bash', '-i'],
                env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            )
    cap = subprocess.run(
        ['tmux', '-S', sock, 'capture-pane', '-t', sess, '-p', '-J', '-S', f'-{max(30, min(600, int(lines)))}'],
        env=env, capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=4,
    )
    meta = subprocess.run(
        ['tmux', '-S', sock, 'display-message', '-t', sess, '-p', '#{pane_current_path}\t#{pane_current_command}'],
        env=env, capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=3,
    )
    ls_s = subprocess.run(
        ['tmux', '-S', sock, 'list-sessions', '-F', '#{session_name}'],
        env=env, capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=3,
    )
    cwd_s, cmd_s = str(desktop.workspace), 'bash'
    if meta.returncode == 0 and '\t' in meta.stdout:
        parts = meta.stdout.strip().split('\t', 1)
        cwd_s = parts[0].strip() or cwd_s
        cmd_s = parts[1].strip() or cmd_s
    sessions = [ln.strip() for ln in (ls_s.stdout or '').splitlines() if ln.strip()] or [sess]
    raw_screen = _strip_ansi(cap.stdout or '')
    # Trim trailing blank lines while keeping meaningful bottom prompt visible
    lines_out = raw_screen.splitlines()
    while len(lines_out) > 1 and not lines_out[-1].strip():
        lines_out.pop()
    return {
        'ok': True,
        'available': True,
        'session': sess,
        'sessions': sessions,
        'cwd': cwd_s,
        'command': cmd_s,
        'screen': '\n'.join(lines_out[-max(30, min(600, int(lines))):]),
        'ts': time.time(),
    }


def send_terminal_input(desktop: Any, body: TerminalSendInput) -> dict[str, Any]:
    sess = _safe_session_name(body.session)
    env, sock = _tmux_env(desktop)
    if os.name == 'nt' or not shutil.which('tmux'):
        return {'ok': False, 'error': 'tmux_unavailable'}
    ensure_single_tmux_terminal(env, Path(desktop.workspace), attach_gui=False)
    key = str(body.key or '').strip()
    if key:
        if key not in _ALLOWED_KEYS:
            raise ValueError(f'不支持的终端按键: {key}')
        subprocess.run(['tmux', '-S', sock, 'send-keys', '-t', sess, key], env=env, timeout=4, check=False)
    else:
        txt = str(body.text or '')
        if txt:
            subprocess.run(['tmux', '-S', sock, 'send-keys', '-t', sess, '-l', '--', txt], env=env, timeout=4, check=False)
        if body.enter:
            subprocess.run(['tmux', '-S', sock, 'send-keys', '-t', sess, 'Enter'], env=env, timeout=4, check=False)
    time.sleep(0.14)
    return capture_terminal_screen(desktop, session=sess, lines=body.lines)


def list_workspace_tree(desktop: Any, *, dir_path: str = 'workspace', sort_by: str = 'mtime') -> dict[str, Any]:
    ns, root, target = _resolve_dir_or_file(desktop, dir_path, allow_root=True)
    if not target.exists() or not target.is_dir():
        raise ValueError('目录不存在')
    rel_dir = '' if target == root else target.relative_to(root).as_posix()
    cur_path = f'{ns}/{rel_dir}'.rstrip('/')
    entries: list[dict[str, Any]] = []
    for child in target.iterdir():
        if child.name.startswith('.') or child.is_symlink():
            continue
        try:
            st = child.stat()
            is_dir = child.is_dir()
            ext = child.suffix.lower() if not is_dir else ''
            rel_item = child.relative_to(root).as_posix()
            entries.append({
                'name': child.name,
                'path': f'{ns}/{rel_item}',
                'is_dir': is_dir,
                'size': int(st.st_size) if not is_dir else 0,
                'modified_at': float(st.st_mtime),
                'ext': ext,
                'is_text': (not is_dir) and (ext in _TEXT_EXTS or (ext == '' and st.st_size <= 131072)),
                'is_image': (not is_dir) and (ext in _IMAGE_EXTS),
            })
        except OSError:
            continue

    sb = str(sort_by or 'mtime').strip().lower()
    if sb == 'size':
        entries.sort(key=lambda e: (not e['is_dir'], -e['size'], e['name'].lower()))
    elif sb == 'name':
        entries.sort(key=lambda e: (not e['is_dir'], e['name'].lower()))
    else:
        entries.sort(key=lambda e: (not e['is_dir'], -e['modified_at'], e['name'].lower()))

    parent = ''
    if rel_dir:
        p_rel = Path(rel_dir).parent.as_posix()
        parent = ns if p_rel in ('', '.') else f'{ns}/{p_rel}'

    usage = shutil.disk_usage(root)
    return {
        'ok': True,
        'dir': cur_path,
        'parent': parent,
        'sort': sb,
        'entries': entries[:300],
        'disk_used_gb': round(usage.used / (1024 ** 3), 2),
        'disk_total_gb': round(usage.total / (1024 ** 3), 2),
        'disk_used_pct': round((usage.used / max(1, usage.total)) * 100.0, 1),
        'trash_count': len(_load_trash_meta(desktop)),
    }


def read_workspace_text(desktop: Any, path: str, max_bytes: int = 512_000) -> dict[str, Any]:
    _ns, _root, target = _resolve_dir_or_file(desktop, path, allow_root=False)
    if not target.is_file():
        raise ValueError('文件不存在')
    st = target.stat()
    raw = target.read_bytes()[: max(4096, min(1_000_000, int(max_bytes)))]
    if b'\x00' in raw[:4096]:
        return {'ok': True, 'path': path, 'size': st.st_size, 'is_binary': True, 'truncated': False, 'content': ''}
    return {
        'ok': True,
        'path': path,
        'name': target.name,
        'size': st.st_size,
        'is_binary': False,
        'truncated': st.st_size > len(raw),
        'content': raw.decode('utf-8', errors='replace'),
    }


def write_workspace_text(desktop: Any, body: FileWriteInput) -> dict[str, Any]:
    _ns, _root, target = _resolve_dir_or_file(desktop, body.path, allow_root=False)
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp = target.with_name(f'.{target.name}.tmp.{os.getpid()}')
    tmp.write_text(body.content, encoding='utf-8')
    tmp.replace(target)
    return {'ok': True, 'path': body.path, 'size': target.stat().st_size}


def delete_workspace_item(desktop: Any, path: str, *, permanent: bool = False) -> dict[str, Any]:
    ns, root, target = _resolve_dir_or_file(desktop, path, allow_root=False)
    if not target.exists():
        raise ValueError('目标不存在')
    rel = target.relative_to(root).as_posix()
    if any(rel.startswith(p) or (rel + '/').startswith(p) for p in _PROTECTED_PREFIXES):
        raise ValueError('受保护的服务或记忆目录禁止删除')
    if permanent:
        if target.is_dir():
            shutil.rmtree(target)
        else:
            target.unlink()
        return {'ok': True, 'deleted': path, 'permanent': True}

    _prune_expired_trash(desktop)
    tid = f'{int(time.time())}_{target.name}'
    dest = _trash_root(desktop) / tid
    shutil.move(str(target), str(dest))
    meta = _load_trash_meta(desktop)
    meta[tid] = {
        'trash_id': tid,
        'name': target.name,
        'original_path': f'{ns}/{rel}',
        'is_dir': dest.is_dir(),
        'deleted_at': time.time(),
    }
    _save_trash_meta(desktop, meta)
    return {'ok': True, 'trashed': path, 'trash_id': tid, 'permanent': False}


def install_workspace_ops_routes(app: Any, auth: Any, desktop: Any) -> None:
    """Attach v2 terminal, hierarchical file explorer, recycle bin, and disk patrol routes."""

    @app.get('/terminal/screen', dependencies=[Depends(auth)])
    async def api_terminal_screen(session: str = TMUX_SESSION_NAME, lines: int = 200):
        return await asyncio.to_thread(capture_terminal_screen, desktop, session=session, lines=lines)

    @app.post('/terminal/send', dependencies=[Depends(auth)])
    async def api_terminal_send(body: TerminalSendInput):
        try:
            return await asyncio.to_thread(send_terminal_input, desktop, body)
        except ValueError as exc:
            raise HTTPException(400, str(exc)) from None

    @app.get('/workspace/tree', dependencies=[Depends(auth)])
    async def api_workspace_tree(dir: str = 'workspace', sort: str = 'mtime'):
        try:
            return await asyncio.to_thread(list_workspace_tree, desktop, dir_path=dir, sort_by=sort)
        except ValueError as exc:
            raise HTTPException(400, str(exc)) from None

    @app.get('/workspace/text', dependencies=[Depends(auth)])
    async def api_workspace_text(path: str):
        try:
            return await asyncio.to_thread(read_workspace_text, desktop, path)
        except ValueError as exc:
            raise HTTPException(400, str(exc)) from None

    @app.post('/workspace/write', dependencies=[Depends(auth)])
    async def api_workspace_write(body: FileWriteInput):
        try:
            return await asyncio.to_thread(write_workspace_text, desktop, body)
        except ValueError as exc:
            raise HTTPException(400, str(exc)) from None

    @app.post('/workspace/mkdir', dependencies=[Depends(auth)])
    async def api_workspace_mkdir(body: MkdirInput):
        try:
            _ns, _root, target = _resolve_dir_or_file(desktop, body.path, allow_root=False)
            target.mkdir(parents=True, exist_ok=True)
            return {'ok': True, 'path': body.path}
        except ValueError as exc:
            raise HTTPException(400, str(exc)) from None

    @app.delete('/workspace/item', dependencies=[Depends(auth)])
    async def api_workspace_delete(path: str, permanent: bool = False):
        try:
            return await asyncio.to_thread(delete_workspace_item, desktop, path, permanent=permanent)
        except ValueError as exc:
            raise HTTPException(400, str(exc)) from None

    @app.get('/workspace/download', dependencies=[Depends(auth)])
    async def api_workspace_download(path: str):
        try:
            _ns, _root, target = _resolve_dir_or_file(desktop, path, allow_root=False)
            if not target.is_file() or target.stat().st_size > 50_000_000:
                raise ValueError('文件不存在或超过 50 MB')
            fname = urllib.parse.quote(target.name)
            return FileResponse(target, headers={'Content-Disposition': f"inline; filename*=UTF-8''{fname}"})
        except ValueError as exc:
            raise HTTPException(400, str(exc)) from None

    @app.get('/trash', dependencies=[Depends(auth)])
    async def api_trash_list():
        def _ls():
            _prune_expired_trash(desktop)
            items = sorted(_load_trash_meta(desktop).values(), key=lambda x: float(x.get('deleted_at') or 0), reverse=True)
            return {'ok': True, 'items': items}
        return await asyncio.to_thread(_ls)

    @app.post('/trash/restore', dependencies=[Depends(auth)])
    async def api_trash_restore(body: TrashRestoreInput):
        def _restore():
            meta = _load_trash_meta(desktop)
            entry = meta.get(body.trash_id)
            if not entry:
                raise ValueError('回收站中未找到该条目')
            src = _trash_root(desktop) / body.trash_id
            if not src.exists():
                meta.pop(body.trash_id, None)
                _save_trash_meta(desktop, meta)
                raise ValueError('回收站文件已不存在')
            orig = str(entry.get('original_path') or '')
            _ns, _root, dst = _resolve_dir_or_file(desktop, orig, allow_root=False)
            dst.parent.mkdir(parents=True, exist_ok=True)
            if dst.exists():
                dst = dst.with_name(f'restored_{int(time.time())}_{dst.name}')
            shutil.move(str(src), str(dst))
            meta.pop(body.trash_id, None)
            _save_trash_meta(desktop, meta)
            return {'ok': True, 'restored_to': orig}
        try:
            return await asyncio.to_thread(_restore)
        except ValueError as exc:
            raise HTTPException(400, str(exc)) from None

    @app.post('/trash/empty', dependencies=[Depends(auth)])
    async def api_trash_empty():
        def _empty():
            root = _trash_root(desktop)
            cnt = 0
            for child in root.iterdir():
                if child.name == '.manifest.json':
                    continue
                if child.is_dir():
                    shutil.rmtree(child, ignore_errors=True)
                else:
                    child.unlink(missing_ok=True)
                cnt += 1
            _save_trash_meta(desktop, {})
            return {'ok': True, 'emptied': cnt}
        return await asyncio.to_thread(_empty)

    @app.get('/disk/report', dependencies=[Depends(auth)])
    async def api_disk_report():
        return await asyncio.to_thread(build_disk_report, desktop)
