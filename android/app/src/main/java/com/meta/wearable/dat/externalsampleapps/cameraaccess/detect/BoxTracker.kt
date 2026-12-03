// BoxTracker - 프레임마다 들어오는 박스들에 "같은 대상이면 같은 ID"를 붙이는 간단한 추적기.
//
// 손(HandTracker)과 물체(YOLO 결과) 둘 다 이걸로 추적한다.
// - 짝짓기: 같은 그룹(물체는 클래스, 손은 0)끼리만. 박스가 겹치면(IoU) 우선, 안 겹쳐도 중심이 가까우면 같은 대상으로 본다.
// - 유지: 대상이 잠깐 안 보여도(가려짐, 인식 실패) maxLostMs 동안은 ID를 기억해 두었다가 다시 나타나면 이어 붙인다.
//   시간 기준이라 처리 fps가 바뀌어도 유지 시간이 같다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect

import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.hypot
import kotlin.math.sqrt

/** 추적 중인 물체 하나 (YOLO 탐지 + 추적 ID). */
data class TrackedObject(
    val id: Int,
    val detection: Detection,
    /** 최근 박스 중심 위치들 (오래된 것 → 최근 것) */
    val trail: List<PointF>,
    /** 이 ID로 추적된 시간 (ms) */
    val ageMs: Long,
)

class BoxTracker(
    private val maxLostMs: Long,
    private val minIou: Float = 0.1f,
    /** 박스 크기(√넓이) 대비 이만큼 안의 중심 거리면 같은 대상으로 본다 */
    private val maxCenterDist: Float = 0.8f,
    private val trailLength: Int = 20,
) {
  class Track(
      val id: Int,
      var box: RectF,
      val group: Int,
      var lastSeenMs: Long,
      /** 처음 나타난 시각 */
      val firstSeenMs: Long,
      val trail: ArrayDeque<PointF> = ArrayDeque(),
  )

  private val tracks = mutableListOf<Track>()
  private var nextId = 1

  /** 지금 기억하고 있는 트랙 ID들 (안 보이는 중인 것 포함) */
  val activeIds: Set<Int>
    get() = tracks.mapTo(HashSet()) { it.id }

  /**
   * 이번 프레임의 박스들을 기존 트랙에 이어 붙이고, 입력 순서대로 트랙을 돌려준다.
   * [points]: 이동 경로로 쌓을 점 (없으면 박스 중심).
   */
  fun update(
      boxes: List<RectF>,
      groups: List<Int>,
      nowMs: Long,
      points: List<PointF>? = null,
  ): List<Track> {
    tracks.removeAll { nowMs - it.lastSeenMs > maxLostMs }

    data class Cand(val b: Int, val t: Int, val score: Float)
    val cands = ArrayList<Cand>()
    for (b in boxes.indices) {
      for (t in tracks.indices) {
        val tr = tracks[t]
        if (tr.group != groups[b]) continue
        val iou = iou(boxes[b], tr.box)
        if (iou >= minIou) {
          cands += Cand(b, t, 1f + iou) // 겹치면 무조건 거리보다 우선
        } else {
          val size = maxOf(sqrt(area(boxes[b])), sqrt(area(tr.box)), 1f)
          val dist = hypot(boxes[b].centerX() - tr.box.centerX(), boxes[b].centerY() - tr.box.centerY()) / size
          if (dist < maxCenterDist) cands += Cand(b, t, 1f - dist / maxCenterDist)
        }
      }
    }
    cands.sortByDescending { it.score }

    val result = arrayOfNulls<Track>(boxes.size)
    val usedTracks = HashSet<Int>()
    for (c in cands) {
      if (result[c.b] != null || c.t in usedTracks) continue
      result[c.b] = tracks[c.t]
      usedTracks += c.t
    }
    for (b in boxes.indices) {
      val tr =
          result[b]
              ?: Track(nextId++, boxes[b], groups[b], nowMs, nowMs).also {
                tracks += it
                result[b] = it
              }
      tr.box = RectF(boxes[b])
      tr.lastSeenMs = nowMs
      tr.trail.addLast(points?.get(b) ?: PointF(boxes[b].centerX(), boxes[b].centerY()))
      while (tr.trail.size > trailLength) tr.trail.removeFirst()
    }
    @Suppress("UNCHECKED_CAST")
    return result.toList() as List<Track>
  }

  fun reset() {
    tracks.clear()
  }

  private fun area(r: RectF) = maxOf(0f, r.width()) * maxOf(0f, r.height())

  private fun iou(a: RectF, b: RectF): Float {
    val ix = maxOf(0f, minOf(a.right, b.right) - maxOf(a.left, b.left))
    val iy = maxOf(0f, minOf(a.bottom, b.bottom) - maxOf(a.top, b.top))
    val inter = ix * iy
    val union = area(a) + area(b) - inter
    return if (union <= 0f) 0f else inter / union
  }
}
