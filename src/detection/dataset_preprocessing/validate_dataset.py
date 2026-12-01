#!/usr/bin/env python3
"""Validate a two-class YOLO Detection dataset without modifying files."""
from __future__ import annotations
import argparse
import math
from collections import Counter
from pathlib import Path

import yaml


def main():
    parser = argparse.ArgumentParser(description="YOLO smartphone/wallet dataset validator")
    parser.add_argument("--data", required=True, type=Path, help="Dataset directory containing data.yaml")
    parser.add_argument("--expected-total", type=int, default=None)
    args = parser.parse_args()

    root = args.data.resolve()
    config_path = root / "data.yaml"
    if not config_path.is_file():
        raise SystemExit(f"data.yaml not found: {config_path}")

    with config_path.open(encoding="utf-8") as f:
        cfg = yaml.safe_load(f)

    names = cfg.get("names")
    if isinstance(names, list):
        mapping = {i: v for i, v in enumerate(names)}
    elif isinstance(names, dict):
        mapping = {int(k): v for k, v in names.items()}
    else:
        raise SystemExit("Invalid class names in data.yaml")
    if mapping != {0: "smartphone", 1: "wallet"}:
        raise SystemExit(f"Unexpected class mapping: {mapping}")

    # Ignore Colab-specific absolute 'path:' if the dataset has been moved locally.
    errors = []
    boxes = Counter()
    images_by_class = Counter()
    total = 0
    empty = 0

    for split in ("train", "val", "test"):
        image_dir = root / "images" / split
        label_dir = root / "labels" / split
        if not image_dir.is_dir() or not label_dir.is_dir():
            errors.append(f"Missing split folder: {split}")
            continue
        img_paths = [p for p in image_dir.iterdir() if p.suffix.lower() in {".jpg", ".jpeg", ".png", ".webp"}]
        lab_paths = list(label_dir.glob("*.txt"))
        img_stems = {p.stem for p in img_paths}
        lab_stems = {p.stem for p in lab_paths}
        if img_stems != lab_stems:
            errors.append(f"{split}: missing labels={len(img_stems - lab_stems)}, orphan labels={len(lab_stems - img_stems)}")
        total += len(img_paths)
        for path in lab_paths:
            found = set()
            for line_no, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
                parts = raw.split()
                if not parts:
                    continue
                try:
                    if len(parts) != 5:
                        raise ValueError("not 5 fields")
                    cls = int(parts[0])
                    vals = list(map(float, parts[1:]))
                    x, y, w, h = vals
                    if cls not in (0, 1) or not all(map(math.isfinite, vals)):
                        raise ValueError("invalid class or non-finite value")
                    if min(w, h) <= 0:
                        raise ValueError("non-positive width/height")
                    eps = 1e-8
                    if (x-w/2 < -eps or y-h/2 < -eps or x+w/2 > 1+eps or y+h/2 > 1+eps):
                        raise ValueError("box outside image")
                    found.add(cls)
                    boxes[cls] += 1
                except ValueError as exc:
                    errors.append(f"{path}:{line_no} {exc}")
            if not found:
                empty += 1
            for cls in found:
                images_by_class[cls] += 1
        print(f"{split}: images={len(img_paths)}, labels={len(lab_paths)}")

    print(f"total={total}, empty_labels={empty}, invalid_or_missing={len(errors)}")
    print(f"images_per_class={dict(images_by_class)}")
    print(f"boxes_per_class={dict(boxes)}")
    if args.expected_total is not None and total != args.expected_total:
        errors.append(f"Expected total {args.expected_total}, got {total}")
    if empty:
        errors.append(f"Empty label files: {empty}")
    for e in errors[:30]:
        print("ERROR:", e)
    if errors:
        raise SystemExit(1)
    print("PASS: basic YOLO label validation")


if __name__ == "__main__":
    main()
