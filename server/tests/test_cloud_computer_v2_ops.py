"""Unit tests for Cloud Computer v2 Workspace Ops (files, recycle bin, disk report) & Blackboard Disk Patrol."""
from __future__ import annotations

import asyncio
from pathlib import Path

import pytest

from cloud_os.workspace_ops import (
    FileWriteInput,
    build_disk_report,
    delete_workspace_item,
    list_workspace_tree,
    read_workspace_text,
    write_workspace_text,
)
from core.cloud_disk_patrol import record_cloud_computer_actor, run_cloud_disk_patrol_once
from storage import Store


class _FakeDesktop:
    def __init__(self, root: Path):
        self.home = root
        self.workspace = root / 'workspace'
        self.files = root / 'downloads'
        self.workspace.mkdir(parents=True, exist_ok=True)
        self.files.mkdir(parents=True, exist_ok=True)


def test_workspace_tree_read_write_trash_and_disk_report(tmp_path: Path):
    desk = _FakeDesktop(tmp_path)
    w = write_workspace_text(desk, FileWriteInput(path='workspace/notes/hello.md', content='# Cloud v2\nhello'))
    assert w['ok'] is True and w['size'] > 0
    (desk.workspace / 'big.log').write_bytes(b'x' * 4096)

    tree = list_workspace_tree(desk, dir_path='workspace', sort_by='size')
    assert tree['ok'] is True
    names = [e['name'] for e in tree['entries']]
    assert 'notes' in names and 'big.log' in names
    assert tree['disk_total_gb'] > 0

    rd = read_workspace_text(desk, 'workspace/notes/hello.md')
    assert rd['ok'] is True and rd['is_binary'] is False and 'Cloud v2' in rd['content']

    # Protected services directory must refuse deletion
    (desk.workspace / 'services').mkdir(exist_ok=True)
    with pytest.raises(ValueError):
        delete_workspace_item(desk, 'workspace/services', permanent=False)

    # Soft delete to 7-day trash
    tr = delete_workspace_item(desk, 'workspace/big.log', permanent=False)
    assert tr['ok'] is True and tr['permanent'] is False
    assert not (desk.workspace / 'big.log').exists()

    rep = build_disk_report(desk)
    assert rep['ok'] is True
    assert rep['trash_count'] == 1
    assert rep['disk_total_gb'] > 0


def test_cloud_disk_patrol_daily_nudge_and_actor_targeting(tmp_path: Path):
    store = Store(tmp_path)
    store.state['assistants'] = [
        {'id': 'companion', 'name': '白珂'},
        {'id': 'worker2', 'name': '司工'},
    ]
    store.save()
    record_cloud_computer_actor(store, 'worker2')

    posts = []

    class _FakeBrain:
        async def _tool_blackboard(self, args):
            posts.append(args)
            return {'ok': True}

    class _FakeClient:
        def __init__(self, pct: float):
            self.pct = pct

        async def call(self, method, path, body=None, query=None):
            return {
                'ok': True,
                'disk_used_pct': self.pct,
                'disk_used_gb': 32.0,
                'disk_total_gb': 40.0,
                'disk_free_gb': 8.0,
                'cache_mb': 420.0,
                'trash_count': 3,
                'top_items': [{'path': 'workspace/tmp_build', 'mb': 850.0}],
            }

    coord = type('C', (), {'client': _FakeClient(60.0)})()
    brain = _FakeBrain()

    # Below 75%: silent, 0 posts
    r0 = asyncio.run(run_cloud_disk_patrol_once(store, coord, brain, now_ts=1_000_000.0))
    assert r0['triggered'] is False and len(posts) == 0

    # Above 75%: targets last active bot `司工` (not @everyone)
    coord.client.pct = 82.5
    r1 = asyncio.run(run_cloud_disk_patrol_once(store, coord, brain, now_ts=1_000_100.0))
    assert r1['triggered'] is True and r1['target_bot_id'] == 'worker2'
    assert len(posts) == 1 and '@司工' in posts[0]['text'] and '@everyone' not in posts[0]['text']

    # Within 24h cooldown: does not spam
    r2 = asyncio.run(run_cloud_disk_patrol_once(store, coord, brain, now_ts=1_000_100.0 + 3600))
    assert r2['triggered'] is False and r2.get('cooldown') is True and len(posts) == 1

    # After 24h still high: reminds again
    r3 = asyncio.run(run_cloud_disk_patrol_once(store, coord, brain, now_ts=1_000_100.0 + 90_000))
    assert r3['triggered'] is True and len(posts) == 2

    # Drops back below 75%: clears alert
    coord.client.pct = 64.0
    r4 = asyncio.run(run_cloud_disk_patrol_once(store, coord, brain, now_ts=1_000_100.0 + 180_000))
    assert r4['triggered'] is False and store.state['cloud_disk_patrol']['alert_active'] is False
