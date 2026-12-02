
# YOLO26n 베이스라인 학습 결과

## 1. 실험 개요

- Issue: #13
- Experiment: 1 (Baseline)
- Model: YOLO26n
- Dataset: objects_v5
- Classes: smartphone(0), wallet(1)
- Environment: Kaggle GPU

PR #12에서 정제한 objects_v5 데이터셋으로
사전학습된 YOLO26n을 파인튜닝했습니다.

## 2. 데이터셋

| Split | Images |
|---|---:|
| Train | 10,678 |
| Validation | 1,052 |
| Test | 200 |
| Total | 11,930 |

## 3. 학습 설정

| Parameter | Value |
|---|---|
| Pretrained Model | yolo26n.pt |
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

설정 출처: 완료된 학습의 args.yaml

## 4. Validation 결과

총 50 Epoch의 학습을 완료했습니다.

### Epoch 50

| Metric | Score |
|---|---:|
| Precision | 0.94605 |
| Recall | 0.90732 |
| mAP@0.5 | 0.93819 |
| mAP@0.5:0.95 | 0.81377 |

출처: results.csv

### Epoch별 최고 지표

- mAP@0.5: 0.94382 (Epoch 40)
- mAP@0.5:0.95: 약 0.8151 (Epoch 46)

## 5. 분석

- 학습 및 검증 Loss가 전반적으로 감소했습니다.
- Validation mAP가 후반 Epoch까지 개선됐습니다.
- 학습 곡선에서 뚜렷한 과적합 징후는 확인되지 않았습니다.
- 실제 Meta 안경 환경의 일반화 성능은 아직 평가하지 않았습니다.

## 6. 후속 평가

- [ ] Smartphone 클래스별 평가
- [ ] Wallet 클래스별 평가
- [ ] 오탐·미탐 사례 검토
- [ ] 고정 Test 데이터 평가
- [ ] 독립 Meta 안경 이미지 평가
- [ ] 추론 속도 확인

## 7. 결과 파일

- weights/best.pt
- weights/last.pt
- args.yaml
- results.csv
- results.png
- confusion_matrix.png
- confusion_matrix_normalized.png
- BoxPR_curve.png

가중치와 데이터셋 원본은 GitHub에 업로드하지 않습니다.

## 8. 후속 실험 계획

첫 베이스라인의 실패 사례를 분석하고
필요할 경우 데이터 증강 강도, Weight Decay,
입력 해상도 등을 개별적으로 조절할 예정입니다.

Test 데이터는 최종 평가용으로 유지합니다.

## 관련 작업

- Issue #9: 모델 선정
- PR #10: 모델 비교
- PR #12: 데이터 전처리
- PR #14: 라이선스 문서 보완
- Issue #13: YOLO26n 파인튜닝
