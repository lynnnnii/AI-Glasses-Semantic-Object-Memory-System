"""EgoObjects에서 핸드폰(mobile phone)과 지갑(wallet) 박스가 있는 이미지만 골라 YOLO 학습용 데이터셋으로 내보낸다.

- 클래스 번호는 팀 데이터셋 가이드와 같게 맞춘다: 0 smartphone, 1 earbuds_case, 2 wallet, 3 umbrella
  (EgoObjects에는 earbuds_case·umbrella 라벨을 쓰지 않으므로 1, 3번은 비어 있다)
- 촬영 세션(group_id) 단위로 train/val을 나눠, 같은 세션 프레임이 양쪽에 섞이지 않게 한다.
- 주의: EgoObjects는 이미지마다 일부 카테고리만 확인했다. 핸드폰만 확인된 이미지에 지갑이 찍혀 있어도
  지갑 박스가 없을 수 있다(반대도 같음). 이런 이미지 수를 README에 기록한다.

usage:
  python -I ego_export_yolo.py --ann <annotations.json> --images <image dir> [--ann ... --images ...] --out <out dir> [--val-ratio 0.2]
"""
import argparse
import json
import random
import shutil
from collections import defaultdict
from pathlib import Path

MAP = {353: 0, 611: 2}  # EgoObjects category id -> team class id
NAMES = {0: "smartphone", 1: "earbuds_case", 2: "wallet", 3: "umbrella"}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--ann", required=True, action="append", help="여러 번 줄 수 있음 (--images 와 같은 순서)")
    ap.add_argument("--images", required=True, action="append")
    ap.add_argument("--out", required=True)
    ap.add_argument("--val-ratio", type=float, default=0.2)
    ap.add_argument("--seed", type=int, default=0)
    args = ap.parse_args()
    assert len(args.ann) == len(args.images), "--ann 과 --images 개수가 같아야 합니다"

    out = Path(args.out)
    imgs, boxes, srcdir = {}, defaultdict(list), {}
    for ann, imdir in zip(args.ann, args.images):
        d = json.loads(Path(ann).read_text(encoding="utf-8"))
        for im in d["images"]:
            imgs[im["id"]] = im
            srcdir[im["id"]] = Path(imdir)
        for a in d["annotations"]:
            c = a.get("category_id")
            if c in MAP and a["image_id"] in imgs and a not in boxes[a["image_id"]]:
                boxes[a["image_id"]].append(a)

    sel = [i for i in boxes if (srcdir[i] / imgs[i]["url"]).exists()]
    missing = len(boxes) - len(sel)
    groups = sorted({imgs[i]["group_id"] for i in sel})
    rng = random.Random(args.seed)
    rng.shuffle(groups)
    n_val = max(1, round(len(groups) * args.val_ratio))
    val_groups = set(groups[:n_val])

    stats = {s: {"images": 0, "smartphone": 0, "wallet": 0, "sessions": set(), "other_unverified": 0}
             for s in ("train", "val")}
    for s in ("train", "val"):
        (out / "images" / s).mkdir(parents=True, exist_ok=True)
        (out / "labels" / s).mkdir(parents=True, exist_ok=True)
    for i in sel:
        im = imgs[i]
        s = "val" if im["group_id"] in val_groups else "train"
        name = Path(im["url"]).name
        shutil.copy2(srcdir[i] / im["url"], out / "images" / s / name)
        W, H = im["width"], im["height"]
        lines, present = [], set()
        for a in boxes[i]:
            x, y, w, h = a["bbox"]
            k = MAP[a["category_id"]]
            present.add(a["category_id"])
            lines.append(f"{k} {(x + w / 2) / W:.6f} {(y + h / 2) / H:.6f} {w / W:.6f} {h / H:.6f}")
            stats[s][NAMES[k]] += 1
        (out / "labels" / s / (Path(name).stem + ".txt")).write_text("\n".join(lines) + "\n", encoding="utf-8")
        verified = present | (set(im.get("neg_category_ids", [])) & set(MAP))
        if verified != set(MAP):
            stats[s]["other_unverified"] += 1
        stats[s]["images"] += 1
        stats[s]["sessions"].add(im["group_id"])

    yaml = [f"path: {out.resolve().as_posix()}", "train: images/train", "val: images/val", "names:"]
    yaml += [f"  {k}: {v}" for k, v in NAMES.items()]
    (out / "data.yaml").write_text("\n".join(yaml) + "\n", encoding="utf-8")

    rows = ["| split | 이미지 | 세션 | smartphone 박스 | wallet 박스 | 다른 클래스 미확인 이미지 |", "|---|---|---|---|---|---|"]
    for s, v in stats.items():
        rows.append(f"| {s} | {v['images']} | {len(v['sessions'])} | {v['smartphone']} | {v['wallet']} | {v['other_unverified']} |")
    readme = [
        "# EgoObjects 핸드폰·지갑 YOLO 데이터셋",
        "",
        "EgoObjects(Meta) 중 mobile phone, wallet 박스가 있는 이미지만 뽑았습니다. 연구용 라이선스라 팀 내부에서만 쓰고 공개 저장소나 공개 링크로 올리지 않습니다.",
        "",
        "- 원본 주석: " + ", ".join(f"`{Path(a).name}`" for a in args.ann),
        "- 클래스 번호는 팀 가이드와 같습니다: 0 smartphone, 2 wallet (1 earbuds_case, 3 umbrella는 비어 있음)",
        "- train/val은 촬영 세션(group_id) 단위로 나눴습니다.",
        "- '다른 클래스 미확인': 핸드폰이나 지갑 중 하나만 확인된 이미지입니다. 확인 안 된 쪽 물체가 찍혀 있어도 박스가 없을 수 있습니다.",
        "",
        *rows,
        "",
        "학습 예: `yolo detect train data=data.yaml model=yolo26n.pt imgsz=640`",
    ]
    if missing:
        readme.insert(-2, f"- 이미지 파일이 없어 빠진 이미지: {missing}장")
    (out / "README.md").write_text("\n".join(readme) + "\n", encoding="utf-8")
    print("\n".join(rows))
    if missing:
        print("missing image files:", missing)
    print("saved ->", out)


if __name__ == "__main__":
    main()
