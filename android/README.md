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

내려놓음 이벤트를 서버로 보내려면 같은 파일에 서버 주소를 넣으세요. 비워 두면 서버로 보내지 않고 키프레임 파일만 저장합니다.

```properties
event_server_url=http://192.168.0.10:8000
# 서버에 토큰을 설정한 경우만
event_server_token=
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
| `app/src/main/assets/best_rect.onnx`, `best_roi.onnx` (선택, 커밋 안 함) | 팀 내부 가중치로 `tools/export_v2.py`가 만드는 v2 탐지 모델 (672×384 직사각형 입력, 손 주변 확대용). 없으면 `best.onnx`로 탐지하고 확대 탐지는 꺼집니다 |

## 사용 방법

1. 앱 실행 → **Connect** → Meta AI 앱에서 연결 허용
2. **Start Session** → **Preview**를 누르면 안경 영상 위에 탐지·추적 결과가 표시됩니다.
3. 하단 패널에서 조정할 수 있는 항목
   - **추적 기준 점수** 슬라이더: BoT-SORT의 1차 매칭 기준 점수 (기본 0.25)
   - **손 추적** 스위치: 끄면 MediaPipe를 건너뛰어 더 빠르게 동작
   - **U/V 스위치**: 색이 이상하게 보일 때 색 순서 교체
4. 안경이 없으면 에뮬레이터에서 앱의 Mock Device Kit으로 테스트 영상(H.264)을 재생해 확인할 수 있습니다.
5. 물체를 집어 옮긴 뒤 내려놓으면 `PLACED`가 확정되고, 그 순간의 키프레임(사진 1장 + JSON)이 저장됩니다.
   ```bash
   adb pull /sdcard/Android/data/com.aiglasses.yolotest/files/keyframes ./keyframes
   adb logcat -s Placement:*    # 상태 변화, PLACED / PICKED_UP / UNCERTAIN / REIDENTIFIED, 재식별 후보 유사도
   adb logcat -s EventUpload:*  # 시작 때 서버 health, 전송 결과 (성공, 재전송 대기, 거절)
   ```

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
│   ├── placement/
│   │   ├── PlacementDetector.kt  # 물체별 손-물체 상태 기계, 내려놓음 확정, 기억 목록·재식별, 클래스 투표
│   │   ├── KeyframeSelector.kt   # 놓기 전후 프레임 중 키프레임 1장 선택
│   │   └── Appearance.kt         # YOLO 넥 특징(P3·P4)으로 192차원 외형 벡터
│   ├── tracking/
│       ├── BotSort.kt            # BoT-SORT (ultralytics bot_sort.py / byte_tracker.py 포팅)
│       ├── KalmanFilterXYWH.kt   # 8상태 칼만 필터
│       └── Gmc.kt                # 카메라(머리) 움직임 보정: 밝기 영상 SAD 기반 평행이동 추정
├── upload/
│   ├── EventMeta.kt              # 이벤트 → 서버 meta JSON (eventId, sessionId, epoch 시각, 외형, 신뢰도)
│   └── EventUploader.kt          # POST /v1/events (multipart), outbox 파일 + 순서대로 재전송
└── ui/DetectionOverlay.kt        # 박스·궤적·손 관절·처리 시간 패널
app/src/test/.../tracking/BotSortTest.kt   # 정지·이동·낮은 점수·가림 후 복귀 테스트
app/src/test/.../placement/                # 내려놓기·다시 집기·재식별·클래스 흔들림(23개), 키프레임(2개) 테스트
```

### 내려놓음 판단

```
IDLE ─(손가락 접촉 투표)─▶ CONTACT ─(손과 함께 충분히 이동)─▶ HELD
HELD ─(손가락이 떨어짐)─▶ RELEASE ─(물체 정지)─▶ PLACEMENT_PENDING ─(0.7초 유지)─▶ PLACED
HELD 중 오래 안 보임 · 손 없이 계속 움직임 ─▶ UNCERTAIN (가방에 넣음 등, 확정하지 않음)
기억 목록에 놓여 있던 물체 ─(다시 HELD)─▶ PICKED_UP (서버가 "들고 다님"으로 바꿈)
```

- 이동은 카메라(머리) 움직임을 뺀 장면 좌표로 판단합니다.
- 들고 다니다 추적이 끊긴 물체는 5초 안에 외형이 비슷한 물체가 나타나면 같은 물체로 잇습니다.
- 놓은 물체는 기억 목록에 남고, 다시 보이면 외형 + 위치로 같은 물체인지 확인해 `REIDENTIFIED`를 냅니다.
- 손에 가려 YOLO가 폰/지갑을 헷갈려도 물체마다 클래스 표를 모아 라벨이 흔들리지 않게 합니다.
- 외형 벡터는 `best.onnx`의 추가 출력 `feat_p3`, `feat_p4`에서 만듭니다. 추가 출력이 없는 모델이면 위치만으로 동작합니다.

### 서버 전송

`event_server_url`을 설정하면 이벤트마다 `POST /v1/events`를 `multipart/form-data`로 1번 보냅니다.

| 이벤트 | 보내는 시점 | 파트 |
|---|---|---|
| `PLACED` | 키프레임을 고른 뒤 | `meta` + `keyframe`(JPEG) |
| `PICKED_UP` | 기억 목록에 놓여 있던 물체를 다시 집을 때 | `meta`만 |
| `UNCERTAIN` | 놓았는지 알 수 없을 때 | `meta`만 |
| `REIDENTIFIED` | 기억 목록의 물체를 다시 봤을 때 | `meta`만 |

- `meta`는 기존 키프레임 JSON 필드에 `eventId`(이벤트마다 UUID), `deviceId`(폰마다 고정 UUID), `sessionId`(앱을 켤 때마다 UUID),
  `releaseEpochMs`·`confirmEpochMs`(Unix ms), `appearance`(192차원 외형 벡터, 없으면 뺌), `confidence`(YOLO 원래 점수)를 더한 것입니다.
  사진 없는 이벤트는 `releaseEpochMs`와 `box`·`scores` 등 키프레임 필드를 넣지 않습니다.
- 보낼 이벤트는 먼저 앱 내부 `outbox/`에 적고, 성공하면 지웁니다. 연결 실패·5xx·401/403은 같은 `eventId`로 순서대로 다시 보내고
  (2초부터 최대 1분 간격), 앱을 다시 켜도 남은 것부터 보냅니다. 422 등 다른 4xx는 `outbox/rejected/`로 옮깁니다.
- 키프레임을 고르지 못한 `PLACED`(물체가 보이는 프레임이 없음)는 서버가 사진을 필수로 받으므로 보내지 않습니다.

#### PLACED 사진: 안경 고화질 원본

`PLACED`가 확정되는 순간 안경으로 고화질 사진을 한 장 찍어(`Stream.capturePhoto`) `keyframe`으로 보냅니다.
서버가 이 사진 전체에서 물건을 찾고 외형 벡터를 만듭니다 (서버 담당 문서 "폰→서버 전송 형식 변경 계획").

- 사진: 긴 변 2000px로 줄인 원본 JPEG (박스·글자 없음). 앱 `keyframes/`에 `<이름>_hires.jpg`로도 남깁니다.
- `timestampMs`: 놓은 시각(Unix ms, `releaseEpochMs`와 같은 값).
- `box`, `imageSize`: 스트림 박스를 고화질 해상도 비율로 늘린 값과 고화질 사진 크기. 서버는 힌트로만 씁니다.
  스트림 원래 값은 `streamBox`, `streamImageSize`로 같이 보냅니다 (변환 확인용).
- 사진을 못 찍었거나(촬영 실패, 10초 초과) 가로·세로 방향이 달라 박스를 옮길 수 없으면, 지금까지처럼 스트림 프레임과 스트림 박스를 보냅니다.
- 서버 새 형식이 반영되기 전에도 받도록 기존 필드(`label`, `objectKey`, `sessionId` 등)는 그대로 둡니다.

PLACED `meta` 예 (값은 예시):

```json
{"event": "PLACED", "label": "wallet", "objectKey": 3, "trackId": 41,
 "eventId": "0b6f…", "deviceId": "5d2e…", "sessionId": "9a1c…", "timestampMs": 1765860000000,
 "releaseEpochMs": 1765860000000, "confirmEpochMs": 1765860000760,
 "box": [678.6, 1180.6, 884.0, 1371.4], "imageSize": [1500, 2000],
 "streamBox": [228.0, 528.9, 297.0, 614.4], "streamImageSize": [504, 896],
 "confidence": 0.81, "appearance": [/* 192개 */], "hand": "right", "visibleAtConfirm": true,
 "reason": "…", "releaseToConfirmMs": 760, "frameAfterReleaseMs": 120, "candidates": 9, "scores": {…}}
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

내려놓기 (2026-12-10, 1인칭 데이터로 추가 학습한 팀 내부 모델 사용):
폰을 집어 들고 이동하다 추적이 두 번 끊겼지만 외형 유사도 0.97, 0.98로 이어졌고, 내려놓은 뒤 0.76초 만에 `PLACED` 확정 · 키프레임 저장(점수 1.00).
다시 화면에 들어왔을 때 외형 0.97로 재식별했습니다. 지갑은 들고 있는 동안은 추적됐지만 놓은 뒤 탐지가 끊겨 `UNCERTAIN`으로 끝났습니다.

## 한계

- 카메라 움직임 보정(GMC)은 **평행이동만** 추정합니다 (원본의 OpenCV 아핀 추정 대신 경량 구현). 회전·확대가 큰 머리 움직임에는 약합니다.
- 외형 벡터는 탐지용 특징이라, 같은 종류·비슷한 생김새의 물체(예: 검은 폰 두 대)는 구분이 약할 수 있습니다.
- 왼손/오른손 판정은 휴리스틱이라 한 손만 보일 때 가끔 바뀝니다.
- 레포의 `best.onnx`는 1인칭 영상으로 추가 학습하지 않은 베이스라인이라, 손에 쥔 물체(특히 지갑)를 자주 놓칩니다.
  1인칭 데이터로 추가 학습한 모델은 비공개 데이터(팀 촬영 영상, EgoObjects 연구용 약관)를 포함해 레포에 올리지 않고 팀 내부에서만 공유합니다. 같은 이름으로 `assets/`에 넣으면 그대로 동작합니다.
- 판단 기준값(접촉 여유, 확정 시간, 재식별 유사도 0.70 / 0.80 등)은 실기기 테스트 몇 번으로 정한 값이라 더 조정이 필요합니다.
- PC 서버 전송은 포함되어 있지 않습니다.

## 출처 및 라이선스

- **Meta Wearables Device Access Toolkit 샘플 앱(CameraAccess)**: [facebook/meta-wearables-dat-android](https://github.com/facebook/meta-wearables-dat-android)을 기반으로 했습니다.
  [Meta Wearables Developer Terms](https://wearables.developer.meta.com/terms)를 따르며, 원본 파일의 저작권 헤더와 [`LICENSE`](LICENSE)를 그대로 유지했습니다.
- **MediaPipe Hand Landmarker 모델** (`hand_landmarker.task`): Google, [Apache License 2.0](https://github.com/google-ai-edge/mediapipe/blob/master/LICENSE).
- **BoT-SORT**: [ultralytics](https://github.com/ultralytics/ultralytics)의 `bot_sort.py` / `byte_tracker.py` 알고리즘을 참고해 코틀린으로 다시 작성했습니다. 원 논문: Aharon et al., *BoT-SORT: Robust Associations Multi-Pedestrian Tracking*, 2022.
- **YOLO26n 모델** (`best.onnx`): [Ultralytics](https://github.com/ultralytics/ultralytics) YOLO26n(AGPL-3.0)을 팀 데이터셋 objects_v5(Roboflow 공개 데이터셋 조합)로 파인튜닝했습니다 (#13, #15).
  외형 벡터용으로 탐지 헤드 입력 특징 두 개(`feat_p3`, `feat_p4`)를 추가 출력으로 꺼냈으며, 탐지 결과(`output0`)는 변환 전과 같습니다.
  각 데이터셋의 출처와 라이선스(CC BY 4.0 저작자 표시 등)는 [데이터셋 출처 및 라이선스 표](../src/detection/dataset_preprocessing/README.md#원본-데이터셋-출처-및-라이선스-2026-12-02-확인)를 참고하세요.
