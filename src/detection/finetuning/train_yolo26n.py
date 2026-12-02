
"""YOLO26n baseline fine-tuning for Issue #13.

Dataset: objects_v5
Classes: smartphone (0), wallet (1)
Configuration: completed Kaggle baseline experiment
"""

import argparse
from pathlib import Path

import torch
import yaml
from ultralytics import YOLO


def main():
    parser = argparse.ArgumentParser(
        description="YOLO26n baseline fine-tuning"
    )

    parser.add_argument(
        "--data",
        type=Path,
        required=True,
        help="Path to objects_v5 data.yaml",
    )

    parser.add_argument(
        "--project",
        type=str,
        default="runs/detect",
        help="Training results directory",
    )

    args = parser.parse_args()
    data_path = args.data.resolve()

    # Validate environment and dataset configuration
    if not data_path.is_file():
        raise FileNotFoundError(
            f"data.yaml 파일이 없습니다: {data_path}"
        )

    if not torch.cuda.is_available():
        raise RuntimeError(
            "CUDA GPU가 활성화되지 않았습니다."
        )

    with open(data_path, encoding="utf-8") as f:
        config = yaml.safe_load(f)

    names = config["names"]
    if isinstance(names, list):
        names = dict(enumerate(names))

    names = {int(k): v for k, v in names.items()}

    if names != {0: "smartphone", 1: "wallet"}:
        raise ValueError(
            f"예상하지 못한 클래스 설정: {names}"
        )

    print("GPU:", torch.cuda.get_device_name(0))
    print("클래스:", names)

    # Load pretrained YOLO26n
    model = YOLO("yolo26n.pt")

    # Experiment 1: completed baseline configuration
    model.train(
        data=str(data_path),
        epochs=50,
        imgsz=640,
        batch=32,
        patience=10,
        optimizer="auto",
        freeze=0,
        seed=42,
        device=0,
        workers=4,
        weight_decay=0.0005,
        project=args.project,
        name="yolo26n_v5_baseline",
        exist_ok=False,
        plots=True,
        save=True,
        save_period=-1,
    )

    print("YOLO26n 파인튜닝 완료!")
    print("결과 저장 위치:", model.trainer.save_dir)


if __name__ == "__main__":
    main()
