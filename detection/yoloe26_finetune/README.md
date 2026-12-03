# YOLOE-26 n/s 파인튜닝 — AI 안경 1인칭 객체 탐지

AI Glasses 기반 Semantic Object Memory System의 **객체 탐지 단계**.
팀원이 AI 안경 시점으로 직접 찍은 영상으로 **YOLOE-26n과 YOLOE-26s를 같은 조건에서 파인튜닝**하고,
파인튜닝 전(zero-shot, 텍스트 프롬프트)과 성능·속도를 비교했다.

- 탐지 클래스 (4종): `0 smartphone` · `1 earbuds_case` · `2 wallet` · `3 umbrella`
- 결론: **YOLOE-26n 파인튜닝 모델**이 Test Recall·mAP@0.5·속도 모두 가장 좋았다.

---

## 1. 데이터

| 항목 | 내용 |
|---|---|
| 촬영 | 팀원 5명이 각자 생활 공간에서 AI 안경 눈높이로 촬영 (물체별 영상, 촬영 가이드 기준) |
| 프레임 추출 | 영상당 10장 — 10개 구간마다 후보 5장 중 가장 선명한 프레임, 거의 같은 장면은 제외 |
| 분할 | **영상 단위** Train / Val / Test ≈ 70 / 15 / 15 (클래스별 비율 유지, Test·Val은 여러 사람 영상에서 골고루) → 같은 영상의 프레임이 Train과 Test에 섞이지 않음 |
| 라벨링 | ① 원본 YOLOE-26s 텍스트 프롬프트로 박스 초안 → ② Roboflow Auto Label로 초안이 없던 이미지 보완 → ③ **전 이미지 사람이 검수** |
| 규모 | 라벨링 완료 이미지 467장 · Test 70장 / 박스 78개 |
| 증강 | 오프라인 증강 없음. 학습 중 YOLO 증강만 사용 (아래 설정) |

원본 영상·프레임은 사생활(집 내부) 문제로 레포에 포함하지 않는다.

## 2. 학습 설정

| 항목 | 값 |
|---|---|
| 모델 | `yoloe-26n.yaml` / `yoloe-26s.yaml` + 사전학습 가중치 `yoloe-26{n,s}-seg.pt` (detection 헤드로 학습) |
| Trainer | `YOLOEPETrainer` (전체 파인튜닝) |
| epochs / patience | 80 / 15 (early stopping) |
| imgsz / batch | 640 / 16 |
| optimizer | auto (lr0 0.01) · seed 0 · deterministic |
| 증강 | hsv_h 0.015, hsv_s 0.7, hsv_v 0.5, degrees ±10°, translate 0.1, scale 0.5, fliplr 0.5, flipud 0, mosaic 1.0 (마지막 10 epoch 끔), mixup 0 |
| 환경 | Kaggle Notebook, NVIDIA Tesla T4 1장, ultralytics 8.4.x |

실제 학습 길이: **n은 78 epoch** (fitness 기준 best epoch 63), **s는 36 epoch에서 early stop** (best epoch 22).

## 3. 결과 (Test 세트)

모든 모델을 **같은 채점 코드**로 평가했다 (IoU 0.5 매칭, AP는 101-point 보간, Precision·Recall은 conf 0.25 기준).

### 전체 비교

| 모델 | mAP@0.5 | Precision | **Recall** | GPU (T4) ms/img | CPU ms/img |
|---|---:|---:|---:|---:|---:|
| YOLOE-26n zero-shot | 0.289 | 0.384 | 0.171 | 6.2 | – |
| YOLOE-26s zero-shot | **0.531** | **0.569** | 0.313 | 11.1 | – |
| **YOLOE-26n 파인튜닝** | 0.512 | 0.461 | **0.498** | **3.3** | **50.8 (~20 FPS)** |
| YOLOE-26s 파인튜닝 | 0.384 | 0.258 | 0.420 | 8.0 | 142.3 (~7 FPS) |

### 클래스별 AP@0.5

| 클래스 | zero-shot n | zero-shot s | 파인튜닝 n | 파인튜닝 s |
|---|---:|---:|---:|---:|
| smartphone | 0.635 | **0.937** | 0.679 | 0.582 |
| earbuds_case | 0.267 | 0.399 | **0.846** | 0.645 |
| wallet | 0.123 | **0.495** | 0.172 | 0.023 |
| umbrella | 0.131 | 0.293 | **0.351** | 0.285 |

### 클래스별 Recall (conf 0.25)

| 클래스 | zero-shot n | zero-shot s | 파인튜닝 n | 파인튜닝 s |
|---|---:|---:|---:|---:|
| smartphone | 0.405 | **0.810** | 0.714 | 0.595 |
| earbuds_case | 0.111 | 0.111 | **0.778** | 0.667 |
| wallet | 0.167 | **0.333** | 0.000 | 0.000 |
| umbrella | 0.000 | 0.000 | **0.500** | 0.417 |

학습 곡선·confusion matrix·PR 곡선: `results/yoloe26n_full/`, `results/yoloe26s_full/`
(※ 이 폴더의 confusion matrix와 곡선은 학습 중 **Val 세트** 기준이다. 위 표는 Test 세트 기준.)

## 4. 해석

1. **파인튜닝으로 놓치는 물체가 크게 줄었다.** Recall이 n 0.171 → 0.498 (약 2.9배), s 0.313 → 0.420.
   물체를 놓치면 이후 추적·위치 기록이 불가능하므로 이 프로젝트에서 가장 중요한 개선이다.
2. **이어폰 케이스·우산이 가장 크게 좋아졌다.** earbuds_case AP 0.267 → 0.846, umbrella Recall 0 → 0.5.
   텍스트 프롬프트만으로는 잘 잡지 못하던 작은/특이한 물체를 실제 데이터로 학습한 효과.
3. **작은 모델(n)이 큰 모델(s)보다 좋았다.** 학습 이미지가 수백 장 수준이라 s는 빠르게 과적합된 것으로 보인다
   (36 epoch에서 early stop, Test mAP가 zero-shot보다 낮아짐). n은 s보다 약 2.4배(GPU)~2.8배(CPU) 빠르다.
4. **지갑은 오히려 나빠졌다.** 파인튜닝 후 Test에서 지갑을 conf 0.25 기준 하나도 잡지 못했다 (Val에서는 탐지됨).
   Test 지갑 박스 수가 적고, 학습에 없던 다른 사람의 지갑·배경이 Test에 들어가 일반화가 부족했던 것으로 추정한다.
5. **핸드폰은 zero-shot s가 가장 좋다** (사전학습 데이터에 이미 많은 클래스).

### 한계
- Test가 70장 / 박스 78개로 작아 클래스별 수치의 변동이 크다 (클래스당 박스 약 20개 내외).
- 한 번의 학습(seed 0) 결과이며, 반복 실험·신뢰구간은 아직 없다.
- 속도는 이미지 1장 추론 시간만 측정했다 (안경 → 폰 → 서버 전송 지연 미포함).
- 파인튜닝한 모델은 4개 클래스 전용이며, 텍스트 프롬프트로 다른 물체를 찾는 기능은 사라진다.

## 5. 다음 단계
- 지갑 데이터 보강 (다양한 지갑 실물·색상·배경, 특히 어두운 책상 위 검정 지갑)
- s 모델 과적합 확인: Linear probing (`LINEAR_PROBE = True`)으로 재학습 후 비교
- 같은 Test 세트로 YOLO26 n/s와 비교 (팀원 실험)
- 실제 추론 환경(서버 / 갤럭시 S22 울트라)에서 end-to-end 지연 측정

## 6. 재현 방법

| 노트북 | 역할 |
|---|---|
| `notebooks/01_colab_data_prep_and_train.ipynb` | Colab: 영상 확인 → 영상 단위 분할(`split.csv`) → 프레임 추출 → 사전 라벨 → Roboflow 라벨 가져오기 → `dataset/` 생성 (학습·비교도 가능) |
| `notebooks/02_kaggle_train_and_compare.ipynb` | Kaggle: `dataset/`을 Kaggle Dataset으로 올려 학습 → zero-shot vs 파인튜닝 비교 → `results.zip` |

```python
# 학습된 모델로 추론
from ultralytics import YOLOE
model = YOLOE("weights/yoloe26n_best.pt")
results = model.predict("image.jpg", conf=0.25)
```

## 7. 파일 구성
```
yoloe26_finetune/
├── README.md
├── notebooks/
│   ├── 01_colab_data_prep_and_train.ipynb
│   └── 02_kaggle_train_and_compare.ipynb
├── results/
│   ├── comparison.csv            # 전체 비교 (Test)
│   ├── per_class_AP50.csv
│   ├── per_class_recall.csv
│   ├── yoloe26n_full/            # 학습 곡선, confusion matrix, PR 곡선, 학습 설정
│   └── yoloe26s_full/
└── weights/
    ├── yoloe26n_best.pt          # 약 5MB
    └── yoloe26s_best.pt          # 약 20MB
```
