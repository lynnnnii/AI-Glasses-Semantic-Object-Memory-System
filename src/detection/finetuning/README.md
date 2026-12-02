
# YOLO26n 스마트폰·지갑 객체 탐지 파인튜닝

## 1. 작업 개요

Issue #13에 따라 사전학습된 YOLO26n 모델을
스마트폰·지갑 2클래스 탐지에 파인튜닝합니다.

본 작업은 정제된 objects_v5 데이터셋을 사용한
첫 번째 베이스라인 실험입니다.

## 2. 데이터셋

- Dataset: objects_v5
- Class 0: smartphone
- Class 1: wallet
- Format: YOLO Detection

| Split | Images |
|---|---:|
| Train | 10,678 |
| Validation | 1,052 |
| Test | 200 |
| Total | 11,930 |

데이터 전처리 및 검증 내용은 기존 PR #12를 참고합니다.

## 3. 학습 설정

| Parameter | Value |
|---|---|
| Model | yolo26n.pt |
| Epochs | 50 |
| Batch | 32 |
| Image Size | 640 |
| Patience | 10 |
| Optimizer | auto |
| Freeze | 0 |
| Seed | 42 |
| Workers | 4 |
| Weight Decay | 0.0005 |
| Save Period | -1 |

## 4. 실행 방법

GPU가 활성화된 Kaggle 또는 Colab 환경에서
데이터셋과 의존성 패키지를 준비합니다.

프로젝트 루트에서 실행:

```bash
python src/detection/finetuning/train_yolo26n.py --data /path/to/objects_v5/data.yaml
```

`--data`에는 실제 데이터셋 YAML 경로를 입력합니다.

## 5. 최초 학습과 최종 실험의 차이

최초 학습은 batch=8, workers=2, save_period=1로
시도했으나 도중에 진행이 멈춰 완료하지 못했습니다.

이후 동일한 objects_v5 데이터셋을 전달하여
batch=32, workers=4, save_period=-1로 학습했습니다.

최종 50 Epoch 학습이 완료됐으며,
두 번째 학습을 Experiment 1 베이스라인으로 기록합니다.

## 6. 학습 결과

Epoch 50 Validation 결과:

| Metric | Score |
|---|---:|
| Precision | 0.94605 |
| Recall | 0.90732 |
| mAP@0.5 | 0.93819 |
| mAP@0.5:0.95 | 0.81377 |

상세 결과는
results/detection/finetuning_summary.md를 참고합니다.

## 7. 결과 파일 관리

best.pt, last.pt, 데이터셋 이미지 및 라벨은
GitHub에 업로드하지 않습니다.

모델 가중치는 별도 저장소에 백업합니다.

원본 학습 노트북이 제공된 결과 ZIP에 포함되지 않아,
train_yolo26n.py는 실제 args.yaml을 기준으로 작성한
재현용 스크립트입니다.

## 8. 후속 작업

- 클래스별 Precision, Recall, mAP 분석
- Confidence별 오탐 및 미탐 분석
- 최종 Test 평가
- 실제 Meta 안경 촬영 환경 검증
- 후속 데이터 증강 및 정규화 실험
```
