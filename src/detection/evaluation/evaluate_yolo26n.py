
import argparse
import json
from pathlib import Path

import pandas as pd
from ultralytics import YOLO


def evaluate(weights, data, output, imgsz, batch, device):
    output = Path(output)
    output.mkdir(parents=True, exist_ok=True)

    model = YOLO(weights)

    assert model.names == {
        0: "smartphone",
        1: "wallet"
    }, "모델 클래스 매핑이 올바르지 않습니다."

    metrics = model.val(
        data=data,
        split="val",
        imgsz=imgsz,
        batch=batch,
        device=device,
        conf=0.001,
        plots=True,
        project=str(output),
        name="validation",
        exist_ok=True
    )

    class_rows = []

    for i, class_id in enumerate(
        metrics.box.ap_class_index
    ):
        class_id = int(class_id)

        class_rows.append({
            "class_name": model.names[class_id],
            "precision": float(metrics.box.p[i]),
            "recall": float(metrics.box.r[i]),
            "map50": float(metrics.box.ap50[i]),
            "map50_95": float(metrics.box.ap[i].mean())
        })

    class_df = pd.DataFrame(class_rows)

    class_df.to_csv(
        output / "class_metrics.csv",
        index=False
    )

    summary = {
        "overall": {
            "precision": float(metrics.box.mp),
            "recall": float(metrics.box.mr),
            "map50": float(metrics.box.map50),
            "map50_95": float(metrics.box.map)
        },
        "per_class": class_rows
    }

    (output / "validation_metrics.json").write_text(
        json.dumps(summary, indent=2),
        encoding="utf-8"
    )

    print("\n[전체 Validation 결과]")
    print(pd.DataFrame([summary["overall"]]))

    print("\n[클래스별 결과]")
    print(class_df)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()

    parser.add_argument("--weights", required=True)
    parser.add_argument("--data", required=True)
    parser.add_argument("--output", default="runs/evaluation")
    parser.add_argument("--imgsz", type=int, default=640)
    parser.add_argument("--batch", type=int, default=16)
    parser.add_argument("--device", default="cpu")

    args = parser.parse_args()

    evaluate(
        weights=args.weights,
        data=args.data,
        output=args.output,
        imgsz=args.imgsz,
        batch=args.batch,
        device=args.device
    )
