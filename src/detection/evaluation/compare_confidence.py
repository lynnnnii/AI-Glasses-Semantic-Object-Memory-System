
import argparse
from pathlib import Path

import pandas as pd
from ultralytics import YOLO

THRESHOLDS = [0.10, 0.25, 0.50]

def compare_confidence(
    weights,
    review_csv,
    output,
    imgsz,
    device,
):
    review_df = pd.read_csv(
        review_csv,
        encoding="utf-8-sig",
    ).fillna("")

    required = [
        "review_id",
        "frame_path",
        "video_id",
        "video_name",
    ]

    for column in required:
        if column not in review_df.columns:
            raise ValueError(
                f"필수 컬럼 없음: {column}"
            )

    output = Path(output)
    output.mkdir(parents=True, exist_ok=True)

    model = YOLO(str(weights))

    assert model.names == {
        0: "smartphone",
        1: "wallet",
    }, "클래스 매핑 오류"

    comparison_rows = []
    box_rows = []

    for index, row in review_df.iterrows():
        image_path = Path(row["frame_path"])

        if not image_path.is_file():
            raise FileNotFoundError(image_path)

        # 가장 낮은 Confidence에서 한 번만 추론
        result = model.predict(
            source=str(image_path),
            conf=0.10,
            imgsz=imgsz,
            device=device,
            verbose=False,
        )[0]

        detections = []

        for box in result.boxes:
            class_id = int(box.cls.item())

            detections.append({
                "class_id": class_id,
                "class_name": model.names[class_id],
                "confidence": float(box.conf.item()),
                "xyxy": box.xyxy[0].tolist(),
            })

        for threshold in THRESHOLDS:
            filtered = [
                detection
                for detection in detections
                if detection["confidence"] >= threshold
            ]

            comparison_rows.append({
                "review_id": row["review_id"],
                "video_id": row["video_id"],
                "video_name": row["video_name"],
                "frame_path": str(image_path),
                "threshold": threshold,
                "total_detections": len(filtered),
                "smartphone_count": sum(
                    d["class_id"] == 0
                    for d in filtered
                ),
                "wallet_count": sum(
                    d["class_id"] == 1
                    for d in filtered
                ),
            })

            for detection in filtered:
                x1, y1, x2, y2 = detection["xyxy"]

                box_rows.append({
                    "review_id": row["review_id"],
                    "threshold": threshold,
                    "class_name": detection["class_name"],
                    "confidence": detection["confidence"],
                    "x1": x1,
                    "y1": y1,
                    "x2": x2,
                    "y2": y2,
                })

        if (index + 1) % 30 == 0:
            print(
                f"[COMPARE] {index + 1}/"
                f"{len(review_df)}"
            )

    comparison_df = pd.DataFrame(comparison_rows)
    box_df = pd.DataFrame(
        box_rows,
        columns=[
            "review_id",
            "threshold",
            "class_name",
            "confidence",
            "x1", "y1", "x2", "y2",
        ],
    )

    comparison_df.to_csv(
        output / "confidence_comparison.csv",
        index=False,
    )

    box_df.to_csv(
        output / "confidence_boxes.csv",
        index=False,
    )

    summary = (
        comparison_df
        .groupby("threshold", as_index=False)
        .agg(
            frames=("review_id", "nunique"),
            frames_with_detections=(
                "total_detections",
                lambda s: int((s > 0).sum()),
            ),
            frames_without_detections=(
                "total_detections",
                lambda s: int((s == 0).sum()),
            ),
            total_boxes=("total_detections", "sum"),
            smartphone_boxes=("smartphone_count", "sum"),
            wallet_boxes=("wallet_count", "sum"),
        )
    )

    summary.to_csv(
        output / "confidence_summary.csv",
        index=False,
    )

    wide = comparison_df.pivot(
        index="review_id",
        columns="threshold",
        values="total_detections",
    )

    changed = wide[
        (wide[0.10] != wide[0.25])
        | (wide[0.25] != wide[0.50])
    ].copy()

    changed.to_csv(
        output / "confidence_changed_frames.csv"
    )

    print("\n[Confidence 비교 결과]")
    print(summary.to_string(index=False))

    print("\n탐지 개수가 변화한 프레임:", len(changed))

    return summary

def main():
    parser = argparse.ArgumentParser(
        description="YOLO26n Confidence 비교"
    )

    parser.add_argument("--weights", required=True)
    parser.add_argument("--review-csv", required=True)

    parser.add_argument(
        "--output",
        default="runs/confidence_evaluation",
    )

    parser.add_argument(
        "--imgsz",
        type=int,
        default=640,
    )

    parser.add_argument(
        "--device",
        default="cpu",
    )

    args = parser.parse_args()

    compare_confidence(
        weights=args.weights,
        review_csv=args.review_csv,
        output=args.output,
        imgsz=args.imgsz,
        device=args.device,
    )

if __name__ == "__main__":
    main()