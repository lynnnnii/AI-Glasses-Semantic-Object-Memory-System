"""eval.py 짝짓기·지표 확인. python tools/test_eval.py"""

import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from eval import evaluate, match  # noqa: E402

T0 = 1_000_000


def ev(engine, type_, ref_s, confirm_s, eid):
    return {"epochMs": T0 + int(confirm_s * 1000), "engine": engine, "type": type_, "key": "1", "label": "wallet",
            "refEpochMs": T0 + int(ref_s * 1000), "eventId": eid, "reason": ""}


labels = [10.0, 30.0, 50.0]
rows = [
    {"epochMs": T0, "engine": "-", "type": "REC_START", "key": "0", "label": "", "refEpochMs": None, "eventId": "", "reason": ""},
    ev("v1", "PLACED", 10.4, 11.5, "a"),  # 짝
    ev("v1", "PLACED", 20.0, 21.0, "b"),  # 헛
    ev("v1", "PLACED", 52.0, 53.0, "c"),  # 1.5초 밖이라 헛
    ev("v2", "PLACED", 10.1, 10.6, "d"),
    ev("v2", "PLACED", 30.2, 30.8, "e"),
    ev("v2", "PLACED", 30.5, 31.0, "f"),  # 같은 라벨에 두 번째는 헛
    ev("-", "HIRES_OK", 10.15, 10.15, "d"),
    ev("-", "HIRES_FAIL", 30.25, 30.25, "e"),
]
r = evaluate(labels, rows, T0, 60, 1.5)
assert r["v1"]["matched"] == 1 and r["v1"]["false"] == 2, r["v1"]
assert r["v2"]["matched"] == 2 and r["v2"]["false"] == 1, r["v2"]
assert abs(r["v2"]["recall"] - 2 / 3) < 1e-9
assert r["v2"]["shots"] == 2 and r["v2"]["shot_ok"] == 1
assert abs(r["v2"]["shot_start"][0] - 150) < 1, r["v2"]["shot_start"]
assert abs(r["v1"]["confirm"][0] - 1500) < 1
pairs, false = match([5.0], [{"t": 4.0}, {"t": 5.2}], 1.5)
assert pairs[0][1]["t"] == 5.2 and len(false) == 1  # 가장 가까운 쪽과 짝
print("ok")
