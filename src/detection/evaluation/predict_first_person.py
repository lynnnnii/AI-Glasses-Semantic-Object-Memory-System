
import argparse
import hashlib
import json
from pathlib import Path

import cv2
import numpy as np
import pandas as pd
from ultralytics import YOLO

VIDEO_EXTS = {
    ".mp4", ".mov", ".avi",
    ".mkv", ".webm", ".m4v"
}

IMAGE_COLUMNS = [
    "video_id",
    "video_name",
    "frame_path",
    "timestamp_sec",
    "prediction_path",
    "detection_count",
    "smartphone_count",
    "wallet_count",
    "preprocess_ms",
    "inference_ms",
    "postprocess_ms",
]

BOX_COLUMNS = [
    "video_id",
    "video_name",
    "frame_path",
    "timestamp_sec",
    "class_id",
    "class_name",
    "confidence",
    "x1", "y1", "x2", "y2",
]

def find_videos(video_dir: Path):
    videos = sorted(
        path
        for path in video_dir.rglob("*")
        if path.is_file()
        and path.suffix.lower() in VIDEO_EXTS
    )

    if not videos:
        raise FileNotFoundError(
            f"영상 파일이 없습니다: {video_dir}"
        )

    return videos

def extract_frames(
    videos,
    output_dir: Path,
    interval_sec: float,
    max_frames: int,
):
    frame_dir = output_dir / "first_person_frames"
    frame_dir.mkdir(parents=True, exist_ok=True)

    records = []

    for video_path in videos:
        cap = cv2.VideoCapture(str(video_path))

        if not cap.isOpened():
            print(f"[SKIP] 영상 열기 실패: {video_path}")
            continue

        fps = cap.get(cv2.CAP_PROP_FPS)
        total = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))

        if fps <= 0 or total <= 0:
            print(f"[SKIP] FPS/프레임 확인 실패: {video_path}")
            cap.release()
            continue

        duration = total / fps

        video_id = hashlib.sha1(
            str(video_path).encode("utf-8")
        ).hexdigest()[:10]

        save_dir = frame_dir / video_id
        save_dir.mkdir(parents=True, exist_ok=True)

        timestamp = 0.0
        count = 0

        while timestamp < duration and count < max_frames:
            target_frame = min(
                int(round(timestamp * fps)),
                total - 1,
            )

            cap.set(cv2.CAP_PROP_POS_FRAMES, target_frame)
            success, frame = cap.read()

            if success:
                image_path = (
                    save_dir / f"frame_{count:04d}.jpg"
                )

                saved = cv2.imwrite(
                    str(image_path),
                    frame,
                    [cv2.IMWRITE_JPEG_QUALITY, 90],
                )

                if saved:
                    records.append({
                        "video_id": video_id,
                        "video_name": video_path.name,
                        "frame_path": str(image_path.resolve()),
                        "timestamp_sec": round(timestamp, 3),
                        "frame_index": target_frame,
                    })

                    count += 1

            timestamp += interval_sec

        cap.release()

        print(
            f"[EXTRACT] {video_path.name}: "
            f"{count}장"
        )

    frame_df = pd.DataFrame(records)

    if frame_df.empty:
        raise RuntimeError("프레임 추출에 실패했습니다.")

    frame_df.to_csv(
        output_dir / "frame_manifest.csv",
        index=False,
    )

    return frame_df

def select_frames(frame_df, max_per_video: int):
    selected = []

    for _, group in frame_df.groupby("video_id"):
        group = group.sort_values("timestamp_sec")

        count = min(max_per_video, len(group))

        indices = np.linspace(
            0,
            len(group) - 1,
            num=count,
            dtype=int,
        )

        selected.append(group.iloc[indices])

    return pd.concat(
        selected,
        ignore_index=True,
    )

def predict_frames(
    model,
    frame_df,
    output_dir: Path,
    conf: float,
    imgsz: int,
    device: str,
):
    pred_dir = output_dir / "first_person_predictions"
    image_dir = pred_dir / "images"

    image_dir.mkdir(parents=True, exist_ok=True)

    image_rows = []
    box_rows = []

    for index, row in frame_df.iterrows():
        image_path = Path(row["frame_path"])

        result = model.predict(
            source=str(image_path),
            conf=conf,
            imgsz=imgsz,
            device=device,
            verbose=False,
        )[0]

        save_path = (
            image_dir
            / row["video_id"]
            / image_path.name
        )

        save_path.parent.mkdir(
            parents=True,
            exist_ok=True,
        )

        result.save(filename=str(save_path))

        classes = [
            int(box.cls.item())
            for box in result.boxes
        ]

        image_rows.append({
            "video_id": row["video_id"],
            "video_name": row["video_name"],
            "frame_path": str(image_path),
            "timestamp_sec": row["timestamp_sec"],
            "prediction_path": str(save_path.resolve()),
            "detection_count": len(result.boxes),
            "smartphone_count": classes.count(0),
            "wallet_count": classes.count(1),
            "preprocess_ms": result.speed["preprocess"],
            "inference_ms": result.speed["inference"],
            "postprocess_ms": result.speed["postprocess"],
        })

        for box in result.boxes:
            class_id = int(box.cls.item())
            xyxy = box.xyxy[0].tolist()

            box_rows.append({
                "video_id": row["video_id"],
                "video_name": row["video_name"],
                "frame_path": str(image_path),
                "timestamp_sec": row["timestamp_sec"],
                "class_id": class_id,
                "class_name": model.names[class_id],
                "confidence": float(box.conf.item()),
                "x1": float(xyxy[0]),
                "y1": float(xyxy[1]),
                "x2": float(xyxy[2]),
                "y2": float(xyxy[3]),
            })

        if (index + 1) % 20 == 0:
            print(
                f"[PREDICT] {index + 1}/{len(frame_df)}"
            )

    image_df = pd.DataFrame(
        image_rows,
        columns=IMAGE_COLUMNS,
    )
    detection_df = pd.DataFrame(
        box_rows,
        columns=BOX_COLUMNS,
    )

    image_df.to_csv(
        pred_dir / "image_summary.csv",
        index=False,
    )

    detection_df.to_csv(
        pred_dir / "detections.csv",
        index=False,
    )

    (pred_dir / "detections.json").write_text(
        json.dumps(
            box_rows,
            indent=2,
            ensure_ascii=False,
        ),
        encoding="utf-8",
    )

    return image_df

def main():
    parser = argparse.ArgumentParser(
        description="YOLO26n 1인칭 영상 탐지 평가"
    )

    parser.add_argument("--weights", required=True)
    parser.add_argument("--videos", required=True)
    parser.add_argument(
        "--output",
        default="runs/first_person_evaluation",
    )
    parser.add_argument(
        "--interval",
        type=float,
        default=1.0,
    )
    parser.add_argument(
        "--max-frames",
        type=int,
        default=60,
    )
    parser.add_argument(
        "--max-per-video",
        type=int,
        default=10,
    )
    parser.add_argument(
        "--conf",
        type=float,
        default=0.25,
    )
    parser.add_argument(
        "--imgsz",
        type=int,
        default=640,
    )
    parser.add_argument("--device", default="cpu")

    args = parser.parse_args()

    video_dir = Path(args.videos)
    weights = Path(args.weights)
    output_dir = Path(args.output)

    assert video_dir.is_dir(), "영상 폴더가 없습니다."
    assert weights.is_file(), "가중치 파일이 없습니다."
    assert args.interval > 0
    assert args.max_frames > 0
    assert args.max_per_video > 0

    output_dir.mkdir(parents=True, exist_ok=True)

    model = YOLO(str(weights))

    assert model.names == {
        0: "smartphone",
        1: "wallet",
    }, "모델 클래스 매핑이 올바르지 않습니다."

    videos = find_videos(video_dir)

    print("영상 수:", len(videos))

    frame_df = extract_frames(
        videos,
        output_dir,
        args.interval,
        args.max_frames,
    )

    print("전체 추출 프레임:", len(frame_df))

    # Kaggle 실험과 동일하게 전체 프레임 탐지
    image_df = predict_frames(
        model,
        frame_df,
        output_dir,
        args.conf,
        args.imgsz,
        args.device,
    )

    # 전체 프레임에서 영상별 최대 10장 선택
    selected_frames = select_frames(
        frame_df,
        args.max_per_video,
    )

    selected_results = image_df[
        image_df["frame_path"].isin(
            selected_frames["frame_path"]
        )
    ].copy()

    selected_results.to_csv(
        output_dir / "selected_frame_results.csv",
        index=False,
    )

    print("\n✅ 완료!")
    print("전체 탐지 프레임:", len(image_df))
    print("검수 선별 프레임:", len(selected_results))
    print("출력 폴더:", output_dir.resolve())

if __name__ == "__main__":
    main()