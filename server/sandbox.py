"""Linux Bubblewrap + Landlock sandbox for the model's Bash tool (`server/sandbox.py`).

Prefers zero-overhead Bubblewrap (`bwrap`) mount/PID/IPC namespace isolation when
available on Linux (host brain/DB/secrets are physically invisible inside the
sandbox while workspace, `/tmp`, `/dev/zero`, `/etc/mime.types`, and read-only
`memory_vault/` work cleanly). Gracefully falls back to Linux Landlock ABI 1..6.
"""

from __future__ import annotations

import ctypes
import errno
import os
import shutil
import sys
from pathlib import Path
from computer_security import apply_landlock

try:
    import resource
except ImportError:  # pragma: no cover - Windows/non-POSIX hosts
    resource = None  # type: ignore[assignment]

_FORBIDDEN_ROOTS = frozenset({
    '/', '/bin', '/boot', '/dev', '/etc', '/home', '/lib', '/lib64',
    '/opt', '/proc', '/root', '/run', '/sbin', '/srv', '/sys', '/tmp', '/usr', '/var',
})

MAX_FILE_SIZE_BYTES = 512 * 1024 * 1024  # 512 MB (fixes R-1 16MB cap)
MAX_CPU_SECONDS = 60
MAX_NPROC = 128
MAX_NOFILE = 512


def detect_landlock_abi() -> int:
    """Probe the running Linux kernel for the supported Landlock ABI version (0 if unavailable)."""
    if sys.platform != 'linux':
        return 0
    try:
        libc = ctypes.CDLL(None, use_errno=True)
        ctypes.set_errno(0)
        abi = int(libc.syscall(444, 0, 0, 1))
        if abi >= 1:
            return abi
        return 0
    except Exception:
        return 0


def validate_sandbox_root(raw_root: str) -> str:
    """Validate and canonicalize sandbox root to prevent path traversal or host-root escapes."""
    if not raw_root or '\x00' in raw_root:
        raise ValueError('Invalid sandbox root path')
    parts = Path(raw_root).parts
    if '..' in parts:
        raise ValueError('Path traversal ("..") is not allowed in sandbox root')
    real_root = os.path.realpath(raw_root)
    if not real_root or real_root in _FORBIDDEN_ROOTS:
        raise ValueError(f'Unsafe sandbox root path: {real_root}')
    if not os.path.isdir(real_root):
        raise ValueError(f'Sandbox root does not exist or is not a directory: {real_root}')
    return real_root


def resolve_readonly_vault_path(real_root: str) -> str | None:
    """Locate sibling `memory_vault/` directory for safe read-only access (fixes R-6)."""
    override = os.environ.get('MEMORY_VAULT_RO_DIR', '').strip()
    candidates = [Path(override)] if override else []
    root_p = Path(real_root)
    candidates.extend([
        root_p.parent / 'memory_vault',
        root_p / 'memory_vault',
    ])
    for cand in candidates:
        try:
            rp = os.path.realpath(str(cand))
            if rp and rp not in _FORBIDDEN_ROOTS and os.path.isdir(rp):
                return rp
        except OSError:
            continue
    return None


def _build_clean_env(real_root: str) -> dict[str, str]:
    py_user_base = os.environ.get('PYTHONUSERBASE') or os.path.join(real_root, '.python_packages')
    py_user_bin = os.path.join(py_user_base, 'bin')
    venv_bin = '/opt/proactive-agent/venv/bin'
    path_parts = [p for p in (py_user_bin, venv_bin, '/usr/local/bin', '/usr/bin', '/bin') if os.path.isdir(p)]
    base_path = ':'.join(path_parts) if path_parts else '/usr/local/bin:/usr/bin:/bin'
    tmp_dir = os.path.join(real_root, '.tmp')
    try:
        os.makedirs(tmp_dir, exist_ok=True)
    except OSError:
        tmp_dir = real_root
    # Intentionally omit `PIP_USER=1` (fixes R-4 so `pip install --target` & venvs work cleanly)
    env = {
        'PATH': base_path,
        'HOME': real_root,
        'TMPDIR': tmp_dir,
        'LANG': os.environ.get('LANG', 'C.UTF-8'),
        'LC_ALL': os.environ.get('LC_ALL', 'C.UTF-8'),
        'TZ': os.environ.get('TZ', 'Asia/Shanghai'),
        'PYTHONUSERBASE': py_user_base,
    }
    for k in ('API_BASE_URL', 'API_KEY', 'DEFAULT_MODEL', 'HTTP_PROXY', 'HTTPS_PROXY', 'NO_PROXY'):
        if os.environ.get(k):
            env[k] = os.environ[k]
    return env


def build_bwrap_argv(real_root: str, command: str, *, vault_ro: str | None = None, bwrap_bin: str = '/usr/bin/bwrap') -> list[str]:
    """Construct a Bubblewrap command isolating host brain/DB/secrets while freeing workspace tools."""
    argv: list[str] = [
        bwrap_bin,
        '--die-with-parent',
        '--unshare-pid',
        '--unshare-ipc',
        '--proc', '/proc',
        '--dev', '/dev',
        '--tmpfs', '/tmp',
    ]
    ro_dirs = (
        '/usr', '/bin', '/lib', '/lib64', '/sbin',
        '/opt/proactive-agent/venv',
        '/etc/alternatives', '/etc/ssl', '/etc/ca-certificates', '/etc/pki',
        '/etc/fonts',
    )
    for d in ro_dirs:
        if os.path.exists(d):
            argv.extend(['--ro-bind', d, d])
    ro_files = (
        '/etc/resolv.conf', '/etc/hosts', '/etc/nsswitch.conf', '/etc/localtime',
        '/etc/debian_version', '/etc/os-release', '/etc/mime.types', '/etc/passwd', '/etc/group',
    )
    for f in ro_files:
        if os.path.exists(f):
            argv.extend(['--ro-bind', f, f])

    argv.extend(['--bind', real_root, real_root])
    if vault_ro and vault_ro != real_root and os.path.isdir(vault_ro):
        argv.extend(['--ro-bind', vault_ro, vault_ro])
        # Also expose convenient `<workspace>/.memory_vault_ro` symlink target if needed
    argv.extend(['--chdir', real_root, '--', '/bin/bash', '--noprofile', '--norc', '-c', command])
    return argv


def _can_use_bwrap() -> str | None:
    if sys.platform != 'linux':
        return None
    if os.environ.get('SANDBOX_DISABLE_BWRAP', '').strip().lower() in ('1', 'true', 'yes'):
        return None
    bwrap_bin = shutil.which('bwrap') or ('/usr/bin/bwrap' if os.path.isfile('/usr/bin/bwrap') else None)
    if not bwrap_bin:
        return None
    try:
        import subprocess
        probe = subprocess.run(
            [bwrap_bin, '--unshare-pid', '--ro-bind', '/usr', '/usr', '--ro-bind', '/bin', '/bin',
             '--ro-bind', '/lib', '/lib', '--proc', '/proc', '--dev', '/dev', '--', '/bin/true'],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=2.0,
        )
        return bwrap_bin if probe.returncode == 0 else None
    except Exception:
        return None


def restrict(root: str) -> int:
    """
    Apply Landlock restrictions for `root` using the highest compatible ABI (1..6).
    Returns the applied ABI version, or 0 if Landlock is unavailable on this kernel.
    """
    real_root = validate_sandbox_root(root)
    abi = detect_landlock_abi()
    if abi <= 0:
        return 0
    eff_abi = min(abi, 6)
    ro = [
        '/usr', '/bin', '/lib', '/lib64', '/sbin',
        '/opt/proactive-agent/venv',
        '/etc/alternatives', '/etc/ssl', '/etc/ca-certificates', '/etc/pki',
        '/etc/resolv.conf', '/etc/hosts', '/etc/nsswitch.conf', '/etc/localtime',
        '/etc/debian_version', '/etc/os-release', '/etc/fonts',
        '/etc/mime.types',  # fixes R-5 mimetypes.guess_type
        '/proc',
    ]
    vault_ro = resolve_readonly_vault_path(real_root)
    if vault_ro and vault_ro != real_root:
        ro.append(vault_ro)
    try:
        apply_landlock(ro, [real_root], ('/dev/null', '/dev/zero', '/dev/urandom'), min_abi=eff_abi)
        return eff_abi
    except OSError as exc:
        if exc.errno in (errno.ENOSYS, errno.EOPNOTSUPP):
            return 0
        raise


if __name__ == '__main__':
    try:
        if len(sys.argv) < 3:
            raise ValueError('Usage: sandbox.py <workspace_root> <command>')
        root = validate_sandbox_root(sys.argv[1])
        if resource is None:
            raise RuntimeError('POSIX resource limits require Linux/POSIX')
        resource.setrlimit(resource.RLIMIT_CPU, (MAX_CPU_SECONDS, MAX_CPU_SECONDS))
        resource.setrlimit(resource.RLIMIT_FSIZE, (MAX_FILE_SIZE_BYTES, MAX_FILE_SIZE_BYTES))
        resource.setrlimit(resource.RLIMIT_NPROC, (MAX_NPROC, MAX_NPROC))
        resource.setrlimit(resource.RLIMIT_NOFILE, (MAX_NOFILE, MAX_NOFILE))
        os.chdir(root)
        env = _build_clean_env(root)
        vault_ro = resolve_readonly_vault_path(root)
        bwrap_bin = _can_use_bwrap()
        if bwrap_bin:
            argv = build_bwrap_argv(root, sys.argv[2], vault_ro=vault_ro, bwrap_bin=bwrap_bin)
            os.execve(bwrap_bin, argv, env)
        restrict(root)
        os.execve('/bin/bash', ['bash', '--noprofile', '--norc', '-c', sys.argv[2]], env)
    except Exception as e:
        print(f'SANDBOX_REFUSED: {e}', file=sys.stderr)
        sys.exit(126)
