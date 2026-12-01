# YOLO26n 파인튜닝용 스마트폰·지갑 데이터셋 전처리

> 관련: [모델 선정 논의 #9](https://github.com/lynnnnii/AI-Glasses-Semantic-Object-Memory-System/issues/9), [팀원 비교 PR #10](https://github.com/lynnnnii/AI-Glasses-Semantic-Object-Memory-System/pull/10), [전처리 이슈 #11](https://github.com/lynnnnii/AI-Glasses-Semantic-Object-Memory-System/issues/11)

## 목적

팀원 j2nnif2r의 YOLO26 / YOLOE-26 n/s 비교 결과를 바탕으로 첫 학습 대상 모델을 **YOLO26n**으로 정하고, 이에 맞는 **스마트폰(class 0)·지갑(class 1)** 2클래스 YOLO Detection 데이터셋을 구축했습니다. 이 PR은 **모델 학습 이전 데이터 준비와 검증 기록**이며, 성능 수치는 포함하지 않습니다.

## 데이터 출처 및 처리

- **지갑:** Roboflow 기반 공개 데이터셋 5개를 취합. 각 데이터셋 클래스 확인, YOLO Detection/Polygon 세그멘테이션 혼재 형식 변환, 픽셀 중복 정리, 비정상/빈 라벨 검수 및 일부 라벨 복구 후 **6,247장**(Train 5,589 / Validation 558 / Test 100) 정제.
- **스마트폰:** [Roboflow Mobile Phone Detection v1](https://universe.roboflow.com/object-detection-kojl2/mobile-phone-detection-v84ha-mc82w/dataset/1)의 **9,937장**(Train 6,956 / Validation 1,987 / Test 994)에서 잘못 표시된 class 1 주석 2개 제거. Detection 5필드와 Polygon 라벨 혼재(Polygon 119개 항목) 확인 및 YOLO bbox로 변환. 통합 시 스마트폰 약 6,000장 추출.
- **통합:** 스마트폰=0, 지갑=1로 클래스 통일. 동일 픽셀 이미지 중복 제거 및 바운딩박스 병합, 빈/오류 라벨 제외.
- **바운딩박스 검수:** 같은 클래스 중복 의심 BBox 3쌍의 시각적 검토 및 수정.
- **데이터 누수 방지:** SHA-256(동일 픽셀) / pHash(지각적 유사도, Hamming 거리 ≤8)로 분할 간 후보 탐색. **445쌍** 육안 검수 후 최종 **same 339 / different 106 / unsure 0**. Union-Find 그룹으로 같은 원본이 Train·Validation·Test에 동시에 남지 않도록 정리하고 최종 검수 기록의 **same 쌍 동시 잔존 0** 확인.

## 데이터셋 버전 및 결과

| 버전 | 주요 작업 |
| --- | --- |
| `wallet_clean` | 지갑 5개 데이터셋 통합 및 6,247장 정제 |
| `phone_clean` | 스마트폰 class 1 오라벨 제거 |
| `objects_v1` | 최초 2클래스 통합 |
| `objects_v2` | Polygon 주석 bbox 변환 반영 및 통합 보완 |
| `objects_v3` | 중복 의심 BBox 수동 수정 |
| `objects_v4` | 분할 간 중복 이미지 **306장** 제외 |
| `objects_v5` | 남은 중복 그룹에서 **7장** 추가 제외 |

**최종 `objects_v5`: 총 11,930장**

| 분할 | 장수 |
| --- | ---: |
| Train | 10,678 |
| Validation | 1,052 |
| Test | 200 |

최종 클래스 매핑: `0: smartphone`, `1: wallet`.

## 저장소 구성 (기존 PR #2 구조 유지)

```text
src/
└── detection/
    └── dataset_preprocessing/
        ├── README.md
        └── validate_dataset.py
notebooks/
└── detection/
    └── dataset_preprocessing.ipynb
results/
└── detection/
    └── preprocessing_summary.md
```

기존 `src/`, `results/`, `images/`, `videos/`, `requirements.txt`는 변경하지 않습니다. `notebooks/`만 새로 추가합니다.

## 검증 방법

현재 `objects_v5` 데이터가 있는 Colab 또는 로컬 환경에서:

```bash
pip install pyyaml
python src/detection/dataset_preprocessing/validate_dataset.py --data /content/objects_v5 --expected-total 11930
```

Windows VS Code에서는 `--data`에 실제 다운로드/압축 해제 경로를 지정합니다. 파일명이나 실행 순서가 Colab `/content/` 경로를 전제로 한 **작업 이력 노트북**이므로, VS Code에서 `Run All`을 누르지 마세요. 원본 ZIP, Roboflow 다운로드 및 Drive 백업 경로를 먼저 준비해야 재실행할 수 있습니다.

## 원본 데이터셋 출처 및 라이선스 (2026-12-02 확인)

최종 `objects_v5`는 아래 여섯 Roboflow Universe 프로젝트의 공개 데이터를 원천으로 사용했습니다. 라이선스는 확인 당시 **프로젝트 페이지에 표시된 정보**입니다. 원본 ZIP의 개별 다운로드 버전과 제3자 이미지 권리까지 독립적으로 확인한 것은 아닙니다.

| 클래스 | 원본 데이터셋 / 게시자 | 프로젝트 페이지 표시 라이선스 |
| --- | --- | --- |
| Smartphone | [Mobile Phone Detection — Object Detection](https://universe.roboflow.com/object-detection-kojl2/mobile-phone-detection-v84ha-mc82w/dataset/1) | CC BY 4.0 |
| Wallet | [wallet-detection — DOTS](https://universe.roboflow.com/dots-tir8c/wallet-detection-ultrw) | CC BY 4.0 |
| Wallet | [Wallet — cjh](https://universe.roboflow.com/cjh-f2e63/wallet-nfk4a-joinh) | Public Domain (사이트 표기) |
| Wallet | [Wallets — Srikoushikas Workspace](https://universe.roboflow.com/srikoushikas-workspace/wallets-cskty-vubog) | Public Domain (사이트 표기) |
| Wallet | [wallet — sdp](https://universe.roboflow.com/sdp-rymv3/wallet-oi78h) | CC BY 4.0 |
| Wallet | [Wallet — Leonie](https://universe.roboflow.com/leonie-xwnrf/wallet-4lirl) | CC BY 4.0 |

### 출처 표시 및 데이터 수정 사항

- 지갑 원본 5개 통합, 스마트폰 원본 일부 샘플링
- Segmentation Polygon 주석을 YOLO Detection Bounding Box로 변환
- 클래스 ID를 `0: smartphone`, `1: wallet`로 정규화
- 오라벨·중복 이미지·중복 Bounding Box 검수와 분할 간 데이터 누수 제거
- 정제 결과: Train 10,678장 / Validation 1,052장 / Test 200장 (**총 11,930장**)
- 데이터셋은 모델 학습에 활용하며 이미지·라벨 및 ZIP은 공개 GitHub에 재배포하지 않음

**CC BY 4.0** 이용 시 원 저작자·출처·[라이선스](https://creativecommons.org/licenses/by/4.0/)를 표시하고, 수정 내용을 밝혀야 합니다. **Public Domain**은 Roboflow 게시 페이지상 표기이며, 이미지별 저작권·초상권 등 제3자 권리를 보장하지 않습니다. Kaggle 비공개 데이터셋으로 복사하더라도 원본 이용조건과 플랫폼 약관을 확인합니다.

## 유의사항

- **원본/정제 이미지, 라벨, ZIP, pHash 검수 CSV는 GitHub에 커밋하지 않습니다.** 데이터 출처별 이용약관·재배포/학습 허용 여부를 별도 확인해야 합니다.
- pHash 후보는 거리 임계값과 최대 후보 제한에 좌우됩니다. 이번 검수로 **확인한 339쌍**이 분할 간 남지 않음을 검증했지만, 모든 근접 이미지·연속 프레임 누수를 배제했다는 뜻은 아닙니다.
- Test를 우선 보존하는 정책을 사용했습니다. 최종 모델 성능 판단은 **실제 Meta 안경으로 촬영한 독립 평가 데이터**에서도 수행합니다.
- Colab 노트북의 실행 출력·임베디드 이미지만 삭제한 Git 버전입니다. 코드 셀 자체는 원본을 보존했으며 이전 실험/검수/수정 단계가 모두 포함됩니다.
