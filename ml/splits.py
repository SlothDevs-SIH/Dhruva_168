"""
Fixed train / val / test split of the IO-VNBD synchronised recordings, by file.

The original training split (train_speed_model.py before 2026-09-27) held out
"the first 15% of files in sorted order", which happened to be *all* of
Driver A, Driver B and Vf — so the deployed model only ever trained on
Driver E (+ one Driver D file). This split instead stratifies by recording
group, so every driver with more than one recording appears in training,
and keeps a separate test set that is never used for training or early
stopping (pipeline drift is scored on it).

Driver B (M, a single recording) stays entirely in test as the
"completely unseen driver/vehicle" case.

    python splits.py            # writes splits.json (deterministic)
"""
from __future__ import annotations
import json
import random
from collections import defaultdict
from pathlib import Path

from data_loader import find_synchronised_pairs, FilePair

SPLIT_PATH = Path(__file__).with_name("splits.json")
SEED = 20260927
TEST_FRACTION = 0.15
VAL_FRACTION = 0.12
ALWAYS_TEST_GROUPS = {"M (Driver B)"}   # unseen-driver case


def top_group(pair: FilePair) -> str:
    return Path(pair.group).parts[1]


def make_split(pairs: list[FilePair]) -> dict[str, list[str]]:
    by_group: dict[str, list[FilePair]] = defaultdict(list)
    for p in pairs:
        by_group[top_group(p)].append(p)
    rng = random.Random(SEED)
    split = {"train": [], "val": [], "test": []}
    for group in sorted(by_group):
        files = sorted(by_group[group], key=lambda p: str(p.s_path))
        if group in ALWAYS_TEST_GROUPS:
            split["test"] += [p.group for p in files]
            continue
        rng.shuffle(files)
        n = len(files)
        if n == 1:  # can't hold anything out without losing the driver from training
            split["train"] += [p.group for p in files]
            continue
        n_test = max(1, round(n * TEST_FRACTION))
        n_val = max(1, round(n * VAL_FRACTION)) if n >= 3 else 0
        split["test"] += [p.group for p in files[:n_test]]
        split["val"] += [p.group for p in files[n_test:n_test + n_val]]
        split["train"] += [p.group for p in files[n_test + n_val:]]
    return split


def load_split(pairs: list[FilePair] | None = None) -> dict[str, list[FilePair]]:
    """Returns {"train": [...], "val": [...], "test": [...]} of FilePairs."""
    pairs = pairs if pairs is not None else find_synchronised_pairs()
    names = json.loads(SPLIT_PATH.read_text())
    # splits.json was written on Windows ("a\\b"); compare separator-free so
    # the same file works on Linux (Colab) too.
    key = lambda g: g.replace("\\", "/")
    by_name = {key(p.group): p for p in pairs}
    missing = [g for part in names.values() for g in part if key(g) not in by_name]
    if missing:
        raise ValueError(f"splits.json names recordings not found under IOVNBD_ROOT: {missing[:3]}...")
    return {k: [by_name[key(g)] for g in v] for k, v in names.items()}


if __name__ == "__main__":
    s = make_split(find_synchronised_pairs())
    SPLIT_PATH.write_text(json.dumps(s, indent=1))
    for k, v in s.items():
        groups = defaultdict(int)
        for g in v:
            groups[Path(g).parts[1]] += 1
        print(f"{k:<5} {len(v):>3} files  {dict(groups)}")
    print(f"wrote {SPLIT_PATH}")
