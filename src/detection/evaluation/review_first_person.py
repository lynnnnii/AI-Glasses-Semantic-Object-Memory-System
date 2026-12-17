
from pathlib import Path

import cv2
import pandas as pd
import matplotlib.pyplot as plt
import ipywidgets as widgets

from IPython.display import display, clear_output

REVIEW_FIELDS = [
    "expected_objects",
    "review_result",
    "failure_type",
    "environment",
    "notes",
]

def launch_review(csv_path):
    """
    Jupyter Notebook에서 사용하는
    YOLO26n 수동 검수 인터페이스.

    csv_path:
        image_summary.csv 또는
        기존 manual_review_210.csv
    """

    csv_path = Path(csv_path)

    if not csv_path.exists():
        raise FileNotFoundError(csv_path)

    review_df = pd.read_csv(
        csv_path,
        encoding="utf-8-sig",
    ).fillna("")

    required = [
        "frame_path",
        "prediction_path",
    ]

    for column in required:
        if column not in review_df.columns:
            raise ValueError(
                f"필수 컬럼 없음: {column}"
            )

    for column in REVIEW_FIELDS:
        if column not in review_df.columns:
            review_df[column] = ""

    if "review_id" not in review_df.columns:
        review_df["review_id"] = range(
            1, len(review_df) + 1
        )

    if review_df.empty:
        raise ValueError("검수 데이터가 없습니다.")

    # 원본 파일을 보존하면서 별도 검수 CSV 저장
    if csv_path.name == "image_summary.csv":
        save_path = (
            csv_path.parent / "manual_review.csv"
        )
    else:
        save_path = csv_path

    # 기존 검수 파일이 있으면 그 파일을 우선 사용
    if save_path.exists() and save_path != csv_path:
        review_df = pd.read_csv(
            save_path,
            encoding="utf-8-sig",
        ).fillna("")

    current_idx = [0]

    def is_reviewed(index):
        result = str(
            review_df.iloc[index]["review_result"]
        ).strip()

        return result != ""

    def save_csv():
        review_df.to_csv(
            save_path,
            index=False,
            encoding="utf-8-sig",
        )

    def next_unreviewed(start):
        for index in range(start, len(review_df)):
            if not is_reviewed(index):
                return index

        for index in range(start):
            if not is_reviewed(index):
                return index

        return None

    first_pending = next_unreviewed(0)

    if first_pending is not None:
        current_idx[0] = first_pending

    progress = widgets.HTML()
    message = widgets.HTML()
    image_output = widgets.Output()

    expected_options = [
        ("선택", ""),
        ("Smartphone", "smartphone"),
        ("Wallet", "wallet"),
        ("Both", "smartphone,wallet"),
        ("None", "none"),
        ("Uncertain", "uncertain"),
    ]

    environment_options = [
        ("선택", ""),
        ("Normal", "normal"),
        ("Hand occlusion", "hand_occlusion"),
        ("Motion blur", "motion_blur"),
        ("Low light", "low_light"),
        ("Small object", "small_object"),
        ("Clutter", "cluttered_background"),
        ("Unusual angle", "unusual_angle"),
        ("Other", "other"),
    ]

    expected = widgets.Dropdown(
        options=expected_options,
        description="실제 객체:",
    )

    environment = widgets.Dropdown(
        options=environment_options,
        description="촬영 환경:",
    )

    notes = widgets.Textarea(
        description="메모:",
        placeholder="실패 원인 및 특이사항",
        layout=widgets.Layout(
            width="650px",
            height="75px",
        ),
    )

    btn_correct = widgets.Button(
        description="정상 탐지",
        button_style="success",
    )

    btn_miss = widgets.Button(
        description="미탐",
        button_style="danger",
    )

    btn_fp = widgets.Button(
        description="오탐",
        button_style="warning",
    )

    btn_wrong = widgets.Button(
        description="오분류",
    )

    btn_partial = widgets.Button(
        description="부분 성공",
    )

    btn_uncertain = widgets.Button(
        description="판단 보류",
    )

    btn_prev = widgets.Button(description="이전")
    btn_next = widgets.Button(description="다음")
    btn_pending = widgets.Button(
        description="다음 미검수"
    )
    btn_save = widgets.Button(
        description="메모 저장"
    )

    def show_current():
        index = current_idx[0]
        row = review_df.iloc[index]

        completed = sum(
            is_reviewed(i)
            for i in range(len(review_df))
        )

        progress.value = (
            f"<b>검수 진행률: "
            f"{completed}/{len(review_df)}</b>"
            f" | 현재: {index + 1}"
            f" | 판정: "
            f"{row['review_result'] or '미검수'}"
        )

        allowed_expected = [
            value for _, value in expected_options
        ]

        allowed_environment = [
            value for _, value in environment_options
        ]

        expected.value = (
            str(row["expected_objects"])
            if str(row["expected_objects"])
            in allowed_expected
            else ""
        )

        environment.value = (
            str(row["environment"])
            if str(row["environment"])
            in allowed_environment
            else ""
        )

        notes.value = str(row["notes"])
        message.value = ""

        original = cv2.imread(
            str(row["frame_path"])
        )

        predicted = cv2.imread(
            str(row["prediction_path"])
        )

        with image_output:
            clear_output(wait=True)

            fig, axes = plt.subplots(
                1, 2,
                figsize=(15, 6),
            )

            for ax, image, title in zip(
                axes,
                [original, predicted],
                ["Original", "Prediction"],
            ):
                if image is not None:
                    rgb = cv2.cvtColor(
                        image,
                        cv2.COLOR_BGR2RGB,
                    )
                    ax.imshow(rgb)
                else:
                    ax.text(
                        0.5, 0.5,
                        "Image not found",
                        ha="center",
                    )

                ax.set_title(title)
                ax.axis("off")

            video_name = row.get(
                "video_name", ""
            )
            timestamp = row.get(
                "timestamp_sec", ""
            )

            fig.suptitle(
                f"{video_name} | {timestamp}s"
            )

            plt.tight_layout()
            plt.show()
            plt.close(fig)

    def save_current(
        review_result=None,
        failure_type=None,
    ):
        index = current_idx[0]

        review_df.at[
            index, "expected_objects"
        ] = expected.value

        review_df.at[
            index, "environment"
        ] = environment.value

        review_df.at[
            index, "notes"
        ] = notes.value

        if review_result is not None:
            review_df.at[
                index, "review_result"
            ] = review_result

            review_df.at[
                index, "failure_type"
            ] = failure_type

        save_csv()

    def judge(result, failure):
        if expected.value == "":
            message.value = (
                "<b>실제 객체를 먼저 선택하세요.</b>"
            )
            return

        save_current(result, failure)

        target = next_unreviewed(
            current_idx[0] + 1
        )

        if target is None:
            show_current()
            message.value = (
                "<b>모든 검수가 완료됐습니다!</b>"
            )
            return

        current_idx[0] = target
        show_current()

    def move_prev(_):
        save_current()

        current_idx[0] = max(
            0,
            current_idx[0] - 1,
        )

        show_current()

    def move_next(_):
        save_current()

        current_idx[0] = min(
            len(review_df) - 1,
            current_idx[0] + 1,
        )

        show_current()

    def move_pending(_):
        save_current()

        target = next_unreviewed(
            current_idx[0] + 1
        )

        if target is None:
            message.value = (
                "<b>남은 미검수가 없습니다.</b>"
            )
            return

        current_idx[0] = target
        show_current()

    def save_notes(_):
        save_current()
        message.value = "<b>저장 완료!</b>"

    btn_correct.on_click(
        lambda _: judge("correct", "none")
    )

    btn_miss.on_click(
        lambda _: judge("miss", "FN_candidate")
    )

    btn_fp.on_click(
        lambda _: judge(
            "false_positive", "FP_candidate"
        )
    )

    btn_wrong.on_click(
        lambda _: judge(
            "wrong_class", "class_confusion"
        )
    )

    btn_partial.on_click(
        lambda _: judge("partial", "mixed")
    )

    btn_uncertain.on_click(
        lambda _: judge(
            "uncertain", "needs_review"
        )
    )

    btn_prev.on_click(move_prev)
    btn_next.on_click(move_next)
    btn_pending.on_click(move_pending)
    btn_save.on_click(save_notes)

    display(progress)
    display(image_output)

    display(
        widgets.HBox([
            expected,
            environment,
        ])
    )

    display(notes)

    display(
        widgets.HBox([
            btn_correct,
            btn_miss,
            btn_fp,
            btn_wrong,
            btn_partial,
            btn_uncertain,
        ])
    )

    display(
        widgets.HBox([
            btn_prev,
            btn_next,
            btn_pending,
            btn_save,
        ])
    )

    display(message)

    show_current()

    return review_df