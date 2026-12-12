"""Sealing of gate confirm and eval runs (design §3.7): move, per-file sha256 list, read-only, stage index.

Layout below the gate root (/Users/Shared/doclens-eval, mode 700):
  active/<run_id>/                       the one run in progress
  dev/<stage>/<run_id>/                  dev runs, not sealed
  sealed/<stage>/<run_id>/               sealed runs with SEALED.sha256
  sealed/<stage>/rerun-<n>/<run_id>/     reruns of invalid runs
  sealed/<stage>/SEALED-INDEX.sha256     written once at the end of the stage (its direct runs)
  sealed/<stage>/rerun-<n>/SEALED-INDEX.sha256   written once after rerun n

Close a stage or a rerun: python3 eval/seal.py index gate/confirm [--gate-root ...]
"""

import hashlib
import os
import re
import shutil
import stat
from pathlib import Path

SEALED_LIST = "SEALED.sha256"
INDEX = "SEALED-INDEX.sha256"
RERUN_ID = re.compile(r"-rerun(\d+)$")


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def file_list(folder):
    """'<sha256>  <relative path>' lines of every file below folder except the list itself, sorted by path"""
    folder = Path(folder)
    paths = sorted(p for p in folder.rglob("*") if p.is_file() and p.name not in (SEALED_LIST, INDEX))
    return "".join(f"{sha256(path)}  {path.relative_to(folder).as_posix()}\n" for path in paths)


def read_only(folder):
    for path in sorted(Path(folder).rglob("*"), reverse=True):
        mode = path.stat().st_mode
        path.chmod(mode & ~(stat.S_IWUSR | stat.S_IWGRP | stat.S_IWOTH))
    folder.chmod(folder.stat().st_mode & ~(stat.S_IWUSR | stat.S_IWGRP | stat.S_IWOTH))


def writable(folder):
    """Makes a sealed folder writable again; only for tests and removing a superseded copy"""
    for path in [Path(folder), *Path(folder).rglob("*")]:
        path.chmod(path.stat().st_mode | stat.S_IWUSR)


def sealed_path(sealed_root, stage, run_id):
    rerun = RERUN_ID.search(run_id)
    base = Path(sealed_root) / stage
    return base / f"rerun-{rerun.group(1)}" / run_id if rerun else base / run_id


def seal(run_dir, sealed_root, stage):
    """Moves a finished run into the sealed stage folder, writes its sha256 list and makes it read-only"""
    run_dir = Path(run_dir)
    target = sealed_path(sealed_root, stage, run_dir.name)
    if target.exists():
        raise FileExistsError(f"{target} is already sealed")
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.move(str(run_dir), str(target))
    (target / SEALED_LIST).write_text(file_list(target))
    read_only(target)
    return target


def verify(folder):
    """True when every file still matches the folder's SEALED.sha256 and no file was added or removed"""
    folder = Path(folder)
    listed = folder / SEALED_LIST
    return listed.is_file() and listed.read_text() == file_list(folder)


def sealed_runs(stage_dir):
    return sorted(path.parent for path in Path(stage_dir).rglob(SEALED_LIST))


def direct_runs(folder):
    return sorted(path.parent for path in Path(folder).glob(f"*/{SEALED_LIST}"))


def check_indexes(stage_dir):
    """Folders whose SEALED-INDEX.sha256 does not list exactly their sealed runs"""
    broken = []
    for index in sorted(Path(stage_dir).rglob(INDEX)):
        listed = {line.split("  ", 1)[1]: line.split("  ", 1)[0] for line in index.read_text().splitlines()}
        actual = {run.name: sha256(run / SEALED_LIST) for run in direct_runs(index.parent)}
        if listed != actual:
            broken.append(index.parent.name)
    return broken


def write_index(stage_dir):
    """Index of the folder's direct runs: sha256 of each SEALED.sha256, read-only; returns the index sha256"""
    stage_dir = Path(stage_dir)
    index = stage_dir / INDEX
    if index.exists():
        raise FileExistsError(f"{index} exists; the stage is closed")
    runs = direct_runs(stage_dir)
    if not runs:
        raise ValueError(f"no sealed runs in {stage_dir}")
    broken = [run.name for run in runs if not verify(run)]
    if broken:
        raise ValueError(f"seal check failed: {broken}")
    index.write_text("".join(f"{sha256(run / SEALED_LIST)}  {run.name}\n" for run in runs))
    index.chmod(0o444)
    return sha256(index)


def ensure_root(root):
    """Gate root with mode 700"""
    root = Path(root)
    root.mkdir(parents=True, exist_ok=True)
    os.chmod(root, 0o700)
    return root


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser(description="Close a sealed stage or rerun folder with its index")
    parser.add_argument("command", choices=["index"])
    parser.add_argument("folder", help="below sealed/, for example gate/confirm or gate/confirm/rerun-1")
    parser.add_argument("--gate-root", type=Path, default=Path("/Users/Shared/doclens-eval"))
    args = parser.parse_args()
    print(write_index(args.gate_root / "sealed" / args.folder))
