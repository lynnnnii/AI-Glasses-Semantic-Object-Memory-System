# 데이터 전처리 실험 및 검수 요약

## 진행 근거

[Issue #9](https://github.com/lynnnnii/AI-Glasses-Semantic-Object-Memory-System/issues/9)와 [PR #10](https://github.com/lynnnnii/AI-Glasses-Semantic-Object-Memory-System/pull/10)의 비교 결과에서 YOLO26 계열이 YOLOE-26 파인튜닝 대비 유리한 조건이 있었고, 지갑 탐지가 어려운 항목으로 나타났습니다. 이에 YOLO26n 학습을 위한 지갑·스마트폰 보강 데이터셋을 준비했습니다. **본 문서는 학습 전 전처리 작업 결과만 다룹니다.**

## 실제 Colab 노트북 흐름 (95셀: 코드 74 / 설명 21)

1. 지갑 Roboflow ZIP 5개 압축 해제 → 클래스 확인 → 통합
2. Polygon YOLO Segmentation → YOLO Detection BBox 변환 및 클래스 통일
3. 중복 이미지 탐색, 라벨 정규화, 빈 라벨 이미지 검토·복구/제외
4. 지갑 `wallet_clean`: **6,247장 (5,589 / 558 / 100)**
5. 휴대폰 데이터셋 확인 → 비대상 class 1 BBox 2개 제거 → `phone_clean`
6. 휴대폰 Train 5,400 / Val 500 / Test 100 추출 설정과 지갑 통합, 중복 해시/BBox 결합 → `objects_v1`
7. 스마트폰 Polygon 주석을 처리하도록 통합 함수 개선 → `objects_v2`
8. 3개 중복 의심 BBox의 시각적 검토 및 수정 → `objects_v3`
9. pHash 거리 ≤8 후보 검수 → 445쌍(최종 동일 339, 다름 106)
10. 평가셋 우선 보존(Test > Validation > Train) 원칙으로 분할 간 중복 306장 제거 → `objects_v4`
11. 추가 보류 검수 및 충돌 판정 수정(Review ID 235/238/239/290, 444) → 7장 제거 → `objects_v5`
12. 라벨·클래스·이미지 수 확인 및 Drive ZIP 백업

## 최종 결과

| 항목 | 값 |
| --- | --- |
| 학습 입력 클래스 | Smartphone(0), Wallet(1) |
| 최종 데이터셋 | objects_v5 |
| Train | 10,678 |
| Validation | 1,052 |
| Test | 200 |
| 총합 | 11,930 |
| 원본 분할 간 유사 후보 수(검수) | 445쌍 |
| Same / Different / Unsure | 339 / 106 / 0 |
| v3→v4 제외 | 306장 (Train 301 / Val 5) |
| v4→v5 제외 | 7장 (Train 6 / Val 1) |
| 확인된 same 후보의 분할 간 동시 잔존 | 0쌍 |

## 한계 및 다음 단계

- pHash 거리 ≤8 비교에는 오탐과 미탐이 존재하므로, `0쌍`은 **검수된 후보 집합에 한정**한 결론입니다.
- 이미지·라벨 파일 검사만으로 실제 객체의 누락이나 오라벨을 모두 발견하지는 못합니다.
- 학습 전 별도 객체별/시각적 샘플 검토 및 원본 데이터 사용 권한 검토 권장.
- YOLO26n 파인튜닝과 Precision/Recall/mAP, 추론 속도 비교 및 실제 Meta 안경 촬영 데이터셋 평가는 **다음 이슈/PR**에서 진행합니다.
