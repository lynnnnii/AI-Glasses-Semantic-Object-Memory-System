# YOLO26 vs YOLOE-26 — 같은 데이터(EgoObjects)에서 핸드폰·지갑 비교

**모델만 다르고 나머지는 전부 같은 조건**에서 일반 YOLO26 n/s와 YOLOE-26 n/s를 파인튜닝해 비교했다.
채점은 ① EgoObjects val, ② **우리 AI 안경 Test 세트의 핸드폰·지갑** 두 가지로 했다.

## 1. 실험 조건

| 항목 | 값 (4개 모델 동일) |
|---|---|
| 학습 데이터 | EgoObjects(Meta) 중 핸드폰·지갑 박스가 있는 이미지 — Train 1,774장 / Val 581장 (`scripts/` 로 생성) |
| 분할 | EgoObjects `group_id`(같은 물체·장소 묶음) 단위 → Val에는 Train에 없는 물체·장소만 |
| 클래스 | `0 smartphone`, `2 wallet` (팀 클래스 번호 유지, 1·3번은 비어 있음) |
| 모델 | YOLO26: `yolo26{n,s}.pt` / YOLOE-26: `yoloe-26{n,s}.yaml` + `yoloe-26{n,s}-seg.pt`, `YOLOEPETrainer` |
| 학습 설정 | epochs 80, patience 15, imgsz 640, batch 16, optimizer auto(AdamW), seed 0 |
| 증강 | hsv_h 0.015, hsv_s 0.7, hsv_v 0.5, degrees ±10°, translate 0.1, scale 0.5, fliplr 0.5, mosaic 1.0 (마지막 10 epoch 끔) |
| 채점 | IoU 0.5 매칭, AP는 101-point 보간, Precision·Recall은 conf 0.25 기준 (4개 모델 같은 코드) |
| 환경 | YOLO26: Colab T4 / YOLOE-26: Kaggle T4 (속도는 환경이 달라 참고용) |

## 2. 결과

### 전체 (핸드폰·지갑 평균)

| 모델 | EgoObjects val mAP@0.5 | **AI안경 Test mAP@0.5** | AI안경 Test Recall | GPU ms/장 |
|---|---:|---:|---:|---:|
| **YOLO26n** | 0.260 | **0.192** | **0.179** | **2.7** |
| YOLO26s | **0.334** | 0.169 | 0.083 | 6.3 |
| YOLOE-26n | 0.266 | 0.090 | 0.167 | 3.4 |
| YOLOE-26s | 0.270 | 0.057 | 0.083 | 8.7 |

### 클래스별 AP@0.5

| 모델 | Ego val 핸드폰 | Ego val 지갑 | **Test 핸드폰** | **Test 지갑** |
|---|---:|---:|---:|---:|
| YOLO26n | 0.298 | 0.223 | 0.232 | **0.152** |
| YOLO26s | 0.458 | 0.210 | **0.295** | 0.044 |
| YOLOE-26n | **0.479** | 0.052 | 0.051 | 0.129 |
| YOLOE-26s | 0.242 | **0.299** | 0.110 | 0.004 |

### 클래스별 Recall (conf 0.25)

| 모델 | Ego val 핸드폰 | Ego val 지갑 | Test 핸드폰 | Test 지갑 |
|---|---:|---:|---:|---:|
| YOLO26n | 0.410 | 0.153 | 0.190 | 0.167 |
| YOLO26s | **0.505** | 0.150 | 0.167 | 0.000 |
| YOLOE-26n | 0.463 | 0.023 | 0.000 | **0.333** |
| YOLOE-26s | 0.229 | **0.316** | 0.167 | 0.000 |

### 학습 길이 (모두 early stopping)

| 모델 | 돌아간 epoch | best epoch | Val mAP@0.5 (학습 중) |
|---|---:|---:|---:|
| YOLO26n | 30 | 15 | 0.285 |
| YOLO26s | 23 | 8 | 0.342 |
| YOLOE-26n | 31 | 16 | 0.269 |
| YOLOE-26s | 34 | 19 | 0.277 |

전체 수치: `results/ego_comparison.csv` · 학습 곡선·confusion matrix(EgoObjects val 기준): `results/<모델>/`

## 3. 해석

1. **같은 데이터로 파인튜닝하면 YOLO26이 YOLOE-26보다 같거나 낫다.**
   EgoObjects val에서는 네 모델이 0.26~0.33으로 비슷하지만(YOLO26s 최고), 처음 보는 환경인 **AI 안경 Test에서는
   YOLO26(0.17~0.19)이 YOLOE-26(0.06~0.09)보다 확실히 높다.** 속도도 YOLO26이 약간 빠르다.
   → 파인튜닝하면 YOLOE의 텍스트 사전학습(open-vocabulary) 장점이 사라지고, 다른 환경으로의 일반화는 오히려 약했다.
2. **EgoObjects로 학습한 모델은 우리 환경에서 크게 떨어진다** (도메인 차이).
   같은 1인칭 데이터라도 카메라·집 환경·물건이 달라, Val 대비 Test 점수가 대부분 절반 이하로 떨어졌다.
3. **지갑은 모든 모델이 어려워한다.** EgoObjects val에서도 지갑 Recall이 대부분 0.15 수준
   (찾았다고 한 것은 대체로 맞지만 대부분을 놓침).
4. **학습이 불안정했다.** Val mAP가 epoch마다 크게 흔들렸고(예: YOLO26s 0.36 → 0.08 → 0.34), 네 모델 모두 30 epoch 안팎에서 early stop.
   EgoObjects는 이미지마다 일부 카테고리만 확인돼 **핸드폰·지갑이 보여도 박스가 없는 경우**가 있어(라벨 노이즈),
   이것이 불안정성과 낮은 Precision의 원인일 수 있다.

### 한계
- AI 안경 Test의 핸드폰·지갑 박스가 각각 약 20개라, **0.05 정도의 차이는 우연일 수 있다.** 큰 흐름만 해석할 것.
- 모델별 1회 학습(seed 0) 결과. YOLO26은 Colab, YOLOE-26은 Kaggle에서 학습(둘 다 T4, 같은 설정).

## 4. 재현 방법

1. **데이터 만들기** — `scripts/README.md` 순서대로 (EgoObjects 약관 동의 → 주석 JSON + 이미지 zip 링크 → 스크립트 3줄).
   이미지 zip(약 37GB)을 통째로 받지 않고 필요한 2,355장(약 0.7GB)만 받는다.
2. **학습·채점** — `notebooks/`
   - `EgoObjects_phone_wallet_colab.ipynb`: 드라이브에 `egoobjects_phone_wallet.zip`, `dataset.zip`(우리 영상) 업로드 후 실행
   - `EgoObjects_phone_wallet_kaggle.ipynb`: 두 데이터를 **Private** Kaggle Dataset으로 올려 Input에 추가 후 실행
   - 설정 셀의 `MODELS`로 모델 선택: `[("yolo","n"),("yolo","s")]` 또는 `[("yoloe","n"),("yoloe","s")]`

```python
# 학습된 모델 사용 예
from ultralytics import YOLO, YOLOE
m26  = YOLO("weights/yolo26n_egoobjects_best.pt")
m26e = YOLOE("weights/yoloe26n_egoobjects_best.pt")
m26.predict("image.jpg", conf=0.25)
```

## ⚠️ EgoObjects 데이터 사용 주의
- EgoObjects는 연구용 라이선스로, **이미지·데이터셋을 공개 저장소나 공개 링크로 재배포할 수 없다.**
  이 폴더에는 **이미지가 없고** 점수·그래프·가중치·코드만 있다. (학습 배치 이미지 `train_batch*.jpg`, `labels.jpg`도 제외)
- 각자 약관에 동의하고 `scripts/`로 직접 받아야 한다. Meta가 요청하면 데이터를 삭제해야 한다.

## 파일 구성
```
egoobjects_yolo26_vs_yoloe26/
├── README.md
├── scripts/                  # EgoObjects에서 핸드폰·지갑만 받아 YOLO 형식으로 변환 (팀원 작성)
│   ├── README.md
│   ├── ego_fetch_pw.py
│   └── ego_export_yolo.py
├── notebooks/
│   ├── EgoObjects_phone_wallet_colab.ipynb
│   └── EgoObjects_phone_wallet_kaggle.ipynb
├── results/
│   ├── ego_comparison.csv
│   ├── yolo26n_ego_pw/  yolo26s_ego_pw/  yoloe26n_ego_pw/  yoloe26s_ego_pw/
└── weights/                  # best.pt 4개 (n 약 5MB, s 약 20MB)
```
