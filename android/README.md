# 공기계 안드로이드 앱 (안경 영상 → YOLO26n 탐지 · 손/물체 추적)

Meta AI 안경이 보내는 실시간 영상을 공기계(Android)에서 받아 다음을 수행하는 앱입니다.

- 파인튜닝한 **YOLO26n**(`best.onnx`, 스마트폰 · 지갑)으로 물체 탐지
- **MediaPipe Hand Landmarker**로 손 21개 관절 인식, 1인칭 기준 왼손/오른손 구분, 손 ID 추적
- **BoT-SORT**(코틀린 포팅)로 물체 ID 추적 (칼만 필터 + 2단계 매칭 + 카메라 움직임 보정)
- 탐지·추적 결과와 단계별 처리 시간을 화면에 오버레이

전체 파이프라인(안경 → 공기계 YOLO → 필요한 순간만 PC 서버) 중 **공기계 단계의 기반**입니다.
"물건을 내려놓았다" 판단과 PC 서버 전송은 아직 포함되어 있지 않습니다 (팀 논의 후 별도 이슈로 진행).

## 요구 사항

- Android 12(API 31) 이상 공기계 (테스트: Galaxy S22 Ultra)
- Meta AI 앱 설치 + 안경 페어링 + Meta AI 앱에서 **개발자 모드** 켜기
- 공기계 **Wi-Fi 연결** (개발자 모드 등록 시 인터넷 필요)
- 빌드 PC: JDK 17, Android SDK 36 (Android Studio 사용 시 자동 설치)

개발자 모드에서는 Wearables Developer Center 앱 등록 없이 실행됩니다.
등록한 앱을 쓸 경우에만 `android/local.properties`에 아래 값을 넣으세요 (커밋 금지).

```properties
mwdat_application_id=YOUR_APPLICATION_ID
mwdat_client_token=YOUR_CLIENT_TOKEN
```

## 빌드 및 설치

```bash
cd android
./gradlew assembleDebug                 # Windows: gradlew.bat assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

단위 테스트(BoT-SORT):

```bash
./gradlew testDebugUnitTest
```

모델 파일은 저장소에 포함되어 있어 따로 받을 필요가 없습니다.

| 파일 | 내용 |
|---|---|
| `app/src/main/assets/best.onnx` | 파인튜닝한 YOLO26n (end2end, 입력 640×640, 출력 [1,300,6]) |
| `app/src/main/assets/hand_landmarker.task` | MediaPipe Hand Landmarker 모델 |

## 사용 방법

1. 앱 실행 → **Connect** → Meta AI 앱에서 연결 허용
2. **Start Session** → **Preview**를 누르면 안경 영상 위에 탐지·추적 결과가 표시됩니다.
3. 하단 패널에서 조정할 수 있는 항목
   - **추적 기준 점수** 슬라이더: BoT-SORT의 1차 매칭 기준 점수 (기본 0.25)
   - **손 추적** 스위치: 끄면 MediaPipe를 건너뛰어 더 빠르게 동작
   - **U/V 스위치**: 색이 이상하게 보일 때 색 순서 교체
4. 안경이 없으면 에뮬레이터에서 앱의 Mock Device Kit으로 테스트 영상(H.264)을 재생해 확인할 수 있습니다.

## 구조

```
app/src/main/java/.../cameraaccess/
├── camera/CameraViewModel.kt     # 프레임 루프: 디코드 → YOLO → 손 → GMC → BoT-SORT → 화면
├── detect/
│   ├── HevcToI420.kt             # MediaCodec(소프트웨어 디코더)로 HEVC/H.264 → I420
│   ├── I420ToBitmap.kt           # I420 → Bitmap
│   ├── YoloDetector.kt           # ONNX Runtime, 레터박스 전처리, 클래스별 NMS(IoU 0.7)
│   ├── HandTracker.kt            # MediaPipe 손 인식 + 왼손/오른손 투표 + 손 ID 추적
│   ├── BoxTracker.kt             # 손 추적용 IoU·중심 거리 트래커
│   └── tracking/
│       ├── BotSort.kt            # BoT-SORT (ultralytics bot_sort.py / byte_tracker.py 포팅)
│       ├── KalmanFilterXYWH.kt   # 8상태 칼만 필터
│       └── Gmc.kt                # 카메라(머리) 움직임 보정: 밝기 영상 SAD 기반 평행이동 추정
└── ui/DetectionOverlay.kt        # 박스·궤적·손 관절·처리 시간 패널
app/src/test/.../tracking/BotSortTest.kt   # 정지·이동·낮은 점수·가림 후 복귀 테스트
```

나머지 파일(연결, 세션, 스트리밍, 녹화 화면 등)은 Meta 샘플 앱 기반입니다.

### 주요 설정

| 항목 | 값 |
|---|---|
| YOLO 탐지 하한 | 0.1 (BoT-SORT 2차 매칭용) |
| BoT-SORT 매칭 | 1차 ≥ 0.25 (슬라이더), 2차 > 0.1, 매칭 기준 0.8 / 0.5 / 미확정 0.7 |
| 트랙 유지 | 30프레임 |
| 손 | 최대 2개, 왼손/오른손 = 두 손 위치 관계 + 화면 위치 + MediaPipe 판정(낮은 가중치) |
| 추적 좌표계 | 가로 504px 기준 (안경 해상도가 504×896 ↔ 360×640으로 바뀌어도 동일) |

## 실기기 측정 (Galaxy S22 Ultra + Meta 안경, HEVC 504×896)

| 단계 | 시간 |
|---|---|
| 디코드 결과 변환 | 약 4 ms |
| YOLO 전처리 | 2–4 ms (개선 전 84 ms) |
| YOLO 추론 | 65–77 ms |
| 손 인식 | 약 30 ms |
| BoT-SORT | 약 3 ms |
| **합계** | **약 114 ms (≈ 7.4 fps)** |

물체 ID 끊김: 기존 단순 트래커 100초에 ID 67개 → BoT-SORT 74초에 ID 33개, 최장 연속 추적 약 20초.

## 한계

- 카메라 움직임 보정(GMC)은 **평행이동만** 추정합니다 (원본의 OpenCV 아핀 추정 대신 경량 구현). 회전·확대가 큰 머리 움직임에는 약합니다.
- ReID(외형 특징)를 쓰지 않아, 오래 가려졌다 다시 보이면 새 ID가 붙을 수 있습니다.
- 왼손/오른손 판정은 휴리스틱이라 한 손만 보일 때 가끔 바뀝니다.
- 모델은 1인칭 영상으로 추가 학습하지 않은 베이스라인이라, 손에 쥔 물체의 점수가 낮게 나오는 경우가 있습니다.
- 내려놓음 판단 로직, PC 서버 전송은 포함되어 있지 않습니다.

## 출처 및 라이선스

- **Meta Wearables Device Access Toolkit 샘플 앱(CameraAccess)**: [facebook/meta-wearables-dat-android](https://github.com/facebook/meta-wearables-dat-android)을 기반으로 했습니다.
  [Meta Wearables Developer Terms](https://wearables.developer.meta.com/terms)를 따르며, 원본 파일의 저작권 헤더와 [`LICENSE`](LICENSE)를 그대로 유지했습니다.
- **MediaPipe Hand Landmarker 모델** (`hand_landmarker.task`): Google, [Apache License 2.0](https://github.com/google-ai-edge/mediapipe/blob/master/LICENSE).
- **BoT-SORT**: [ultralytics](https://github.com/ultralytics/ultralytics)의 `bot_sort.py` / `byte_tracker.py` 알고리즘을 참고해 코틀린으로 다시 작성했습니다. 원 논문: Aharon et al., *BoT-SORT: Robust Associations Multi-Pedestrian Tracking*, 2022.
- **YOLO26n 모델** (`best.onnx`): [Ultralytics](https://github.com/ultralytics/ultralytics) YOLO26n(AGPL-3.0)을 팀 데이터셋 objects_v5(Roboflow 공개 데이터셋 조합)로 파인튜닝했습니다 (#13, #15).
  각 데이터셋의 출처와 라이선스(CC BY 4.0 저작자 표시 등)는 [데이터셋 출처 및 라이선스 표](../src/detection/dataset_preprocessing/README.md#원본-데이터셋-출처-및-라이선스-2026-12-02-확인)를 참고하세요.
