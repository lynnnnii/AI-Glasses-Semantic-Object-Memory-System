
# YOLO26n 객체 탐지 모델 평가

## 1. 개요

`objects_v5` 데이터셋으로 파인튜닝한 YOLO26n 모델을 대상으로 스마트폰과 지갑의 객체 탐지 성능을 평가합니다.

평가는 공개 Validation 데이터셋과 실제 Meta AI 안경으로 촬영한 1인칭 영상으로 구분합니다.

본 모듈은 학습된 `best.pt` 모델의 평가를 목적으로 하며 추가 학습은 수행하지 않습니다.

## 2. 평가 모델

- Model: YOLO26n
- Weights: 파인튜닝된 `best.pt`
- Classes:
  - `0: smartphone`
  - `1: wallet`
- Input size: 640
- Evaluation environment: Kaggle Tesla T4
- Ultralytics: 8.4.225 (Kaggle 평가 환경)

모델 가중치는 GitHub에 포함하지 않습니다.

## 3. 파일 구성

```text
src/detection/evaluation/
├── evaluate_yolo26n.py
├── predict_first_person.py
├── review_first_person.py
├── compare_confidence.py
└── README.md
```

### evaluate_yolo26n.py

`objects_v5` Validation 데이터셋에서 전체 및 클래스별 Precision, Recall, mAP를 계산합니다.

### predict_first_person.py

실제 1인칭 촬영 영상을 대상으로 프레임 추출, YOLO26n 탐지, 결과 이미지 및 CSV·JSON 저장을 수행합니다.

### review_first_person.py

Jupyter Notebook에서 원본 프레임과 예측 결과를 나란히 비교하여 정상 탐지, 미탐, 오탐, 오분류, 부분 성공 등을 수동 검수합니다.

### compare_confidence.py

동일한 프레임에서 Confidence 0.10, 0.25, 0.50에 따른 탐지 결과를 비교합니다.

## 4. 설치

저장소 최상위 디렉터리에서 실행합니다.

```bash
pip install ultralytics opencv-python pandas numpy matplotlib ipywidgets pyyaml
```

GPU 및 PyTorch 설치 환경은 실행 장치에 따라 별도로 구성해야 합니다.

## 5. Validation 평가

```bash
python src/detection/evaluation/evaluate_yolo26n.py --weights "<best.pt 경로>" --data "<data.yaml 경로>" --output "runs/evaluation" --imgsz 640 --batch 16 --device cpu
```

`data.yaml`의 `path`는 현재 실행 환경에서 접근할 수 있는 데이터셋 경로여야 합니다.

Validation은 `conf=0.001`을 사용하며, 모델 평가 그래프와 클래스별 지표를 생성합니다.

## 6. 실제 1인칭 영상 평가

```bash
python src/detection/evaluation/predict_first_person.py --weights "<best.pt 경로>" --videos "<영상 폴더 경로>" --output "runs/first_person_evaluation" --interval 1 --max-frames 60 --max-per-video 10 --conf 0.25 --device cpu
```

평가 절차:

1. 원본 영상에서 1초 간격으로 프레임 추출
2. 영상별 최대 60장 추출
3. YOLO26n 객체 탐지
4. 영상별 최대 10장 균등 선별
5. 수동 검수용 CSV 생성 및 평가

실제 Kaggle 평가에서는 최초 742장을 추출하고 그중 210장을 선별했습니다.

## 7. 수동 검수

`review_first_person.py`는 Jupyter Notebook에서 사용합니다.

```python
from src.detection.evaluation.review_first_person import launch_review

launch_review(
    "runs/first_person_evaluation/selected_frame_results.csv"
)
```

별도로 선별한 `manual_review_210.csv`가 있다면 해당 파일을 전달할 수 있습니다.

수동 검수 데이터는 원본 이미지와 YOLO26n 예측 이미지의 경로를 필요로 합니다.

## 8. Confidence 비교

```bash
python src/detection/evaluation/compare_confidence.py --weights "<best.pt 경로>" --review-csv "<manual_review_210.csv 경로>" --output "runs/confidence_evaluation" --imgsz 640 --device cpu
```

Confidence 비교 조건:

- 0.10
- 0.25
- 0.50

탐지 박스 수가 증가하더라도 실제 정답 탐지가 증가했다고 단정하지 않습니다.

## 9. 실험 결과

실제 평가 결과와 주요 분석 내용은 다음 문서에 기록합니다.

`results/detection/evaluation_summary.md`

주요 결과 파일:

- `class_metrics.csv`
- `validation_metrics.json`
- `frame_manifest.csv`
- `selected_frame_results.csv`
- `image_summary.csv`
- `detections.csv`
- `detections.json`
- `manual_review_210.csv`
- `confidence_comparison.csv`
- `confidence_summary.csv`

## 10. 평가 한계

- 실제 1인칭 영상 검수는 프레임 단위 수동 판정입니다.
- 정답 Bounding Box가 없으므로 실제 영상의 공식 mAP는 계산하지 않았습니다.
- 210장은 기존 추출 프레임에서 영상별 최대 10장씩 선별한 표본입니다.
- 동일 영상의 연속 프레임은 서로 유사할 수 있습니다.
- Confidence 0.10, 0.25, 0.50 비교만으로 최적 Threshold를 확정하지 않습니다.
- Kaggle Tesla T4의 추론 시간은 공기계의 온디바이스 성능과 다릅니다.

## 11. 데이터 관리

원본 영상, 추출 프레임, 모델 가중치, 개인정보가 포함된 예측 이미지는 GitHub에 업로드하지 않습니다.

GitHub에는 평가 코드, 실행 가이드 및 요약 보고서만 포함합니다.

## 12. 관련 작업

- Issue #13: YOLO26n 파인튜닝
- PR #15: YOLO26n 베이스라인 파인튜닝
- Issue #16: 클래스별 성능 및 실제 1인칭 환경 평가