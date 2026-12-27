from __future__ import annotations

import os
from pathlib import Path

from whisperrig.cleanup import cleanup_trash, format_size_ru
from whisperrig.inspector import CommandResult

NOW = 1_800_000_000.0
OLD = NOW - 8 * 86400


def _write(path: Path, data: bytes = b"x", *, mtime: float | None = None) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)
    if mtime is not None:
        os.utime(path, (mtime, mtime))
    return path


class FakeRunner:
    def __init__(self, responses: list[CommandResult] | None = None) -> None:
        self.calls: list[list[str]] = []
        self.responses = responses or []

    def __call__(self, args: list[str], timeout: float = 2.0) -> CommandResult:
        self.calls.append(list(args))
        result = self.responses.pop(0) if self.responses else CommandResult(0, "", "")
        if isinstance(result, Exception):
            raise result
        return result


def test_cleanup_removes_only_whitelisted_paths_and_old_temp(tmp_path: Path):
    home = tmp_path / "home"
    tmp_root = tmp_path / "tmp"

    whitelisted_files = [
        _write(home / ".npm" / "_cacache" / "a"),
        _write(home / ".npm" / "_npx" / "b"),
        _write(home / ".cache" / "pnpm" / "c"),
        _write(home / ".local" / "share" / "pnpm" / "store" / "d"),
        _write(home / ".cache" / "pip" / "e"),
        _write(home / ".cache" / "uv" / "f"),
        _write(home / ".cache" / "thumbnails" / "g"),
        _write(home / ".local" / "share" / "Trash" / "files" / "h"),
        _write(home / ".local" / "share" / "Trash" / "info" / "i.trashinfo"),
        _write(home / ".cache" / "mozilla" / "j"),
    ]
    old_tmp = _write(tmp_root / "opencode" / "old" / "file", mtime=OLD)
    _write(tmp_root / "opencode" / "new" / "file", mtime=NOW)
    old_test_dir = _write(tmp_root / "modesmith-test-123" / "file", mtime=OLD)
    _write(tmp_root / "modesmith-test-new" / "file", mtime=NOW)
    old_cca = _write(tmp_root / "cca-web-smoke-1" / "file", mtime=OLD)
    keep_tmp = _write(tmp_root / "other" / "file", mtime=OLD)

    protected = [
        _write(home / ".cache" / "keep" / "file"),
        _write(home / ".config" / "keep" / "file"),
        _write(home / ".ssh" / "id_keep"),
        _write(home / "Documents" / "file"),
    ]
    old_cache_keep = _write(home / ".cache" / "older" / "file", mtime=OLD)

    runner = FakeRunner(
        [
            CommandResult(0, "Total reclaimed space: 1.5GB\n", ""),
            CommandResult(0, "Total reclaimed space: 0B\n", ""),
        ]
    )
    outcome = cleanup_trash(
        home=home,
        tmp_root=tmp_root,
        now=NOW,
        run=runner,
        has_pnpm=False,
    )

    for path in whitelisted_files:
        assert not path.exists(), path
    assert not old_tmp.exists()
    assert not old_test_dir.exists()
    assert not old_cca.exists()
    assert (tmp_root / "opencode" / "new" / "file").exists()
    assert (tmp_root / "modesmith-test-new" / "file").exists()
    assert keep_tmp.exists()
    assert old_cache_keep.exists()
    for path in protected:
        assert path.exists(), path

    assert runner.calls == [
        ["docker", "builder", "prune", "-af"],
        ["docker", "image", "prune", "-af"],
    ]
    assert outcome.freed_bytes >= int(1.5 * 1024**3)
    assert outcome.steps["docker"] == int(1.5 * 1024**3)
    assert outcome.errors == []


def test_cleanup_does_not_follow_symlinks_outside_whitelist(tmp_path: Path):
    home = tmp_path / "home"
    tmp_root = tmp_path / "tmp"
    outside = _write(tmp_path / "outside" / "secret")
    link = home / ".cache" / "pip" / "link"
    link.parent.mkdir(parents=True)
    link.symlink_to(outside)

    runner = FakeRunner()
    outcome = cleanup_trash(
        home=home,
        tmp_root=tmp_root,
        now=NOW,
        run=runner,
        has_pnpm=False,
    )
    assert not link.exists()
    assert not link.is_symlink()
    assert outside.exists()
    assert outside.read_bytes() == b"x"
    assert outcome.freed_bytes >= 1


def test_cleanup_reports_step_errors_but_continues(tmp_path: Path):
    home = tmp_path / "home"
    tmp_root = tmp_path / "tmp"
    _write(home / ".cache" / "pip" / "e")
    runner = FakeRunner(
        [
            TimeoutError("docker hangs"),
            CommandResult(1, "", "permission denied"),
        ]
    )
    outcome = cleanup_trash(
        home=home,
        tmp_root=tmp_root,
        now=NOW,
        run=runner,
        has_pnpm=False,
    )
    assert not (home / ".cache" / "pip" / "e").exists()
    assert len(outcome.errors) == 2
    assert any("builder prune" in error for error in outcome.errors)


def test_cleanup_parse_docker_sizes_and_format():
    assert format_size_ru(0) == "0 Б"
    assert format_size_ru(1536).endswith("КиБ")
    assert format_size_ru(2 * 1024**2).endswith("МиБ")
    assert format_size_ru(2 * 1024**3).endswith("ГиБ")
