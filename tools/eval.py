"""eval.py - 내려놓기 인식 v1/v2 채점.

    python tools/eval.py <labels.json> <events.csv> [--frames frames.csv] [--anchor N] [--window 1.5] [--offset 0]

labels.json: tools/label.html로 만든 라벨 (영상 기준 초).
events.csv / frames.csv: 앱 logs/ 폴더 (adb pull /sdcard/Android/data/com.aiglasses.yolotest/files/logs).
기준 시각(영상 0초): events.csv의 REC_START (녹화 첫 프레임) 또는 STREAM_START (가짜 안경으로 영상을 재생한 경우).
여러 개면 목록을 보여 주고 --anchor로 고른다 (기본: 마지막 REC_START, 없으면 마지막 STREAM_START).
v1과 v2가 같은 프레임을 보고 같은 기준 시각을 쓰므로, 시각이 조금 어긋나도 둘의 비교는 공정하다.

지표 (엔진마다)
  재현율        라벨 중 ±window초 안에 PLACED(놓은 시각 기준)가 있는 비율. 라벨 하나에 PLACED 하나만 짝짓는다
  헛 PLACED     짝이 없는 PLACED 수와 시간당 수
  확정 지연     라벨 → PLACED 확정 (중앙값, 최대)
  촬영 시작     라벨 → 고화질 촬영 시작 (앱에서 고른 엔진만 찍으므로 그 엔진만 나온다)
  촬영 성공     짝지은 PLACED 중 고화질 사진을 받은 비율 (서버 확인 여부는 서버 로그로 따로 본다)
의존성 없음 (표준 라이브러리만).
"""

import argparse
import csv
import json
import statistics
import sys


def load_events(path):
    with open(path, encoding="utf-8") as f:
        rows = list(csv.DictReader(f))
    for r in rows:
        r["epochMs"] = int(r["epochMs"])
        r["refEpochMs"] = int(r["refEpochMs"]) if r["refEpochMs"] else None
    return rows


def pick_anchor(rows, index):
    anchors = [r for r in rows if r["type"] in ("REC_START", "STREAM_START")]
    if not anchors:
        sys.exit("events.csv에 REC_START/STREAM_START가 없다")
    if index is None:
        recs = [i for i, r in enumerate(anchors) if r["type"] == "REC_START"]
        index = recs[-1] if recs else len(anchors) - 1
    for i, r in enumerate(anchors):
        print(f"  기준 후보 {i}: {r['type']} epoch {r['epochMs']}{'  <- 사용' if i == index else ''}")
    return anchors[index]["epochMs"]


def match(labels, placed, window):
    """시간순 욕심 짝짓기. 라벨마다 아직 안 쓴 가장 가까운 PLACED 하나 (±window)."""
    used = set()
    pairs = []
    for t in sorted(labels):
        best = None
        for i, p in enumerate(placed):
            d = abs(p["t"] - t)
            if i not in used and d <= window and (best is None or d < abs(placed[best]["t"] - t)):
                best = i
        if best is not None:
            used.add(best)
            pairs.append((t, placed[best]))
    false = [p for i, p in enumerate(placed) if i not in used]
    return pairs, false


def fmt_ms(xs):
    return f"{statistics.median(xs):.0f} / {max(xs):.0f}" if xs else "-"


def evaluate(labels, rows, t0, duration, window):
    in_range = [r for r in rows if t0 <= r["epochMs"] <= t0 + duration * 1000 + 3000]
    hires = {r["eventId"]: r for r in in_range if r["type"] in ("HIRES_OK", "HIRES_FAIL")}
    out = {}
    for engine in ("v1", "v2"):
        placed = [
            {"t": (r["refEpochMs"] - t0) / 1000, "confirm": (r["epochMs"] - t0) / 1000, "id": r["eventId"], "label": r["label"]}
            for r in in_range
            if r["engine"] == engine and r["type"] == "PLACED" and r["refEpochMs"] is not None
        ]
        placed = [p for p in placed if -window <= p["t"] <= duration + window]
        pairs, false = match(labels, placed, window)
        confirm = [(p["confirm"] - t) * 1000 for t, p in pairs]
        shots = [(hires[p["id"]], t) for t, p in pairs if p["id"] in hires]
        shot_start = [((h["refEpochMs"] - t0) / 1000 - t) * 1000 for h, t in shots]
        shot_ok = sum(1 for h, _ in shots if h["type"] == "HIRES_OK")
        out[engine] = {
            "recall": len(pairs) / len(labels) if labels else 0.0,
            "matched": len(pairs),
            "placed": len(placed),
            "false": len(false),
            "false_per_hour": len(false) / (duration / 3600) if duration else 0.0,
            "confirm": confirm,
            "shot_start": shot_start,
            "shots": len(shots),
            "shot_ok": shot_ok,
            "false_list": false,
        }
    return out


def frame_stats(path, t0, duration):
    with open(path, encoding="utf-8") as f:
        rows = [r for r in csv.DictReader(f) if t0 <= int(r["epochMs"]) <= t0 + duration * 1000]
    if len(rows) < 2:
        return None
    span = (int(rows[-1]["epochMs"]) - int(rows[0]["epochMs"])) / 1000
    full = [r for r in rows if r["yoloSkipped"] == "0"]
    med = lambda k: statistics.median(float(r[k]) for r in full) if full else 0.0
    return {
        "fps": len(rows) / span,
        "yolo_fps": len(full) / span,
        "total_ms": med("totalMs"),
        "yolo_ms": med("yoloMs"),
        "hand_ms": med("handMs"),
        "skipped": 1 - len(full) / len(rows),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("labels")
    ap.add_argument("events")
    ap.add_argument("--frames")
    ap.add_argument("--anchor", type=int)
    ap.add_argument("--window", type=float, default=1.5)
    ap.add_argument("--offset", type=float, default=0.0, help="라벨 시각에 더할 초 (v1·v2 똑같이 적용)")
    a = ap.parse_args()
    sys.stdout.reconfigure(encoding="utf-8")

    lab = json.load(open(a.labels, encoding="utf-8"))
    labels = [m["t"] + a.offset for m in lab["placements"]]
    duration = lab.get("duration") or (max(labels) + 5 if labels else 0)
    rows = load_events(a.events)
    t0 = pick_anchor(rows, a.anchor)
    res = evaluate(labels, rows, t0, duration, a.window)

    print(f"\n영상 {duration / 60:.1f}분 · 라벨 {len(labels)}개 · 짝짓기 ±{a.window}초\n")
    print(f"{'':16}{'v1':>18}{'v2':>18}")
    line = lambda name, f: print(f"{name:16}{f(res['v1']):>18}{f(res['v2']):>18}")
    line("재현율", lambda r: f"{r['recall'] * 100:.0f}% ({r['matched']}/{len(labels)})")
    line("헛 PLACED", lambda r: f"{r['false']} ({r['false_per_hour']:.1f}/시간)")
    line("확정 지연 ms", lambda r: fmt_ms(r["confirm"]) + " (중앙/최대)")
    line("촬영 시작 ms", lambda r: fmt_ms(r["shot_start"]))
    line("촬영 성공", lambda r: f"{r['shot_ok']}/{r['shots']}" if r["shots"] else "-")
    for e in ("v1", "v2"):
        for p in res[e]["false_list"]:
            print(f"  {e} 헛 PLACED {p['t']:.2f}초 {p['label']}")
    if a.frames:
        fs = frame_stats(a.frames, t0, duration)
        if fs:
            print(
                f"\n처리 {fs['fps']:.1f} fps (YOLO {fs['yolo_fps']:.1f} fps, 절전 {fs['skipped'] * 100:.0f}%) · "
                f"프레임당 {fs['total_ms']:.0f} ms (YOLO {fs['yolo_ms']:.0f}, 손 {fs['hand_ms']:.0f}, 중앙값)"
            )


if __name__ == "__main__":
    main()
