"""Entry point for proactive-desktop.service, before loading the agent/browser SDK."""
import os,sys,subprocess
os.environ.setdefault('MALLOC_ARENA_MAX','2')
os.environ.setdefault('MALLOC_TRIM_THRESHOLD_','65536')
from pathlib import Path
from computer_security import restrict_desktop

def _is_container_isolated() -> bool:
    return os.getenv('CLOUD_CONTAINER_ISOLATED') == '1' or Path('/.dockerenv').exists()


def main():
    if sys.platform != 'linux' or os.geteuid() == 0:
        raise RuntimeError('Run as the dedicated unprivileged desktop account')
    home = Path(os.environ['HOME']).resolve()
    runtime = Path(os.environ.get('XDG_RUNTIME_DIR') or str(home / '.runtime')).resolve()
    home.mkdir(parents=True, exist_ok=True)
    runtime.mkdir(parents=True, exist_ok=True)
    os.environ['XDG_RUNTIME_DIR'] = str(runtime)
    isolated = _is_container_isolated()
    if not isolated:
        root = Path(__file__).resolve().parent.parent
        restrict_desktop([Path(__file__).parent, root / 'desktop-venv', root / 'browser-runtime', root / 'desktop-deps'], [home, runtime, Path('/tmp'), Path('/dev/shm')])
        if os.getenv('COMPUTER_STARTUP_DIAGNOSTIC') == '1':
            probe = subprocess.run(['/usr/bin/unshare', '--user', '--map-root-user', 'true'], text=True, capture_output=True)
            print('Own user namespace probe:', probe.returncode, probe.stderr.strip(), file=sys.stderr, flush=True)
    bind_host = os.getenv('COMPUTER_BIND_HOST') or ('0.0.0.0' if isolated else '127.0.0.1')
    bind_port = int(os.getenv('COMPUTER_BIND_PORT') or '18193')
    import uvicorn
    uvicorn.run('computer_desktop:app', host=bind_host, port=bind_port, log_level='warning', access_log=False)

if __name__=='__main__':main()
