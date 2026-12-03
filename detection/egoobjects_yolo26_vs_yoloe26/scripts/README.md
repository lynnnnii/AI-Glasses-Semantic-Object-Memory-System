# EgoObjects 핸드폰·지갑 데이터셋 만들기

EgoObjects(Meta)에서 핸드폰과 지갑이 있는 이미지만 골라 YOLO 학습용 데이터셋을 만드는 스크립트입니다.
팀에 공유된 데이터셋(2,355장)과 똑같은 결과가 나옵니다.

## 왜 이미지를 직접 안 보내나요

EgoObjects 약관은 이미지를 1인당 100장까지만 공개·재배포할 수 있게 하고, 데이터를 받는 순간 약관에 동의한 것으로 봅니다.
그래서 2,355장을 그대로 넘기는 대신, 각자 약관에 동의하고 아래 순서로 받으면 됩니다. 연구·졸업작품 용도는 허용됩니다.

## 준비물

- Python 3.9 이상 (추가 패키지 필요 없음)
- 디스크 여유 공간 약 2GB, 다운로드 약 0.7GB

## 순서

1. EgoObjects 공식 다운로드 페이지에서 약관에 동의합니다.
2. 같은 페이지에서
   - **주석 JSON**(images·annotations가 들어 있는 eval 파일)을 받아 이 폴더에 `egoobjects_ann.json`으로 저장합니다.
   - **이미지 zip(약 39.8GB)** 은 받지 말고, 링크 주소만 복사해서 이 폴더의 `url.txt`에 한 줄로 저장합니다. 링크는 며칠 뒤 만료되니 받은 날 바로 실행하세요.
3. 이 폴더에서 실행합니다 (PowerShell).

```powershell
python -I ego_fetch_pw.py egoobjects_ann.json url.txt raw_val --subset val
python -I ego_fetch_pw.py egoobjects_ann.json url.txt raw_test --subset test
python -I ego_export_yolo.py --ann raw_val\annotations_val_subset.json --images raw_val\images --ann raw_test\annotations_test_subset.json --images raw_test\images --out egoobjects_phone_wallet
```

- `ego_fetch_pw.py`: zip 전체를 받지 않고 필요한 이미지(val 368장, test 1,987장)만 골라 받습니다.
- `ego_export_yolo.py`: YOLO 형식(images/labels, `data.yaml`)으로 바꾸고 train/val을 나눕니다.

## 결과

`egoobjects_phone_wallet/` 안에 `data.yaml`, `images/{train,val}`, `labels/{train,val}`, `README.md`가 생깁니다.

| 분할 | 이미지 | smartphone 박스 | wallet 박스 |
|---|---|---|---|
| train | 1,774 | 916 | 1,138 |
| val | 581 | 188 | 393 |

- 클래스 번호는 팀 가이드와 같습니다: 0 smartphone, 1 earbuds_case, 2 wallet, 3 umbrella (EgoObjects에는 1, 3번이 없음)
- train/val은 EgoObjects의 group_id(같은 물체·장소 묶음) 단위로 나눠서, val에는 train에 없는 물체와 장소만 들어갑니다.
- 이미지 대부분은 핸드폰과 지갑 중 한쪽만 확인된 이미지라, 다른 쪽 물체가 보여도 박스가 없을 수 있습니다.

학습 예:

```powershell
yolo detect train data=egoobjects_phone_wallet\data.yaml model=yolo26n.pt imgsz=640
```

## 주의

- 받은 이미지와 데이터셋은 팀 내부 연구용으로만 쓰고, 공개 저장소나 누구나 볼 수 있는 링크에 올리지 않습니다.
- Meta가 요청하면 데이터를 삭제해야 합니다.
