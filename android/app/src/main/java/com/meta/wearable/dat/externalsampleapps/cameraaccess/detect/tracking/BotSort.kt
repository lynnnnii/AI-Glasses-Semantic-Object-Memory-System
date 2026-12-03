// BotSort - BoT-SORT 다중 물체 추적기 (ultralytics trackers/bot_sort.py + byte_tracker.py를 코틀린으로 옮김).
//
// 매 프레임:
//   1) 기존 트랙 위치를 칼만 필터로 예측하고, 카메라(머리) 움직임만큼 옮긴다 (GMC).
//   2) 1차 짝짓기: 점수 높은 탐지 ↔ 추적 중·잃어버린 트랙 (IoU 거리 × 점수 융합, 헝가리안 할당)
//   3) 2차 짝짓기: 점수 낮은 탐지 ↔ 1차에서 남은 추적 중 트랙 (잠깐 점수가 떨어진 물체를 이어 붙임)
//   4) 아직 확정 안 된 새 트랙 ↔ 남은 높은 탐지 (두 번 연속 잡혀야 확정)
//   5) 남은 높은 탐지로 새 트랙 시작, 오래 잃어버린 트랙 삭제
// 설정값은 ultralytics botsort.yaml 기본값을 따른다. ReID(외형 특징)는 기본값처럼 끈다.
//
// 원본과 다른 점:
//   - GMC: 원본은 OpenCV 광학 흐름으로 아핀 변환을 구하지만, 여기선 화면 전체의 평행 이동만 구한다 (Gmc.kt).
//   - 트랙 ID: 원본은 트랙을 만들 때 번호를 주지만(오탐도 번호를 소모), 여기선 확정될 때 준다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.tracking


/** 안드로이드 RectF 대신 쓰는 박스 (PC에서 단위 테스트할 수 있게) */
data class Bbox(val left: Float, val top: Float, val right: Float, val bottom: Float)

class BotSort(
    /** 1차 짝짓기에 쓸 "높은 점수" 기준 */
    var trackHighThresh: Float = 0.25f,
    /** 2차 짝짓기에 쓸 최소 점수 */
    var trackLowThresh: Float = 0.1f,
    /** 새 트랙을 시작할 최소 점수 */
    var newTrackThresh: Float = 0.25f,
    /** 잃어버린 트랙을 이 프레임 수만큼 기억 */
    private val trackBuffer: Int = 30,
    private val matchThresh: Float = 0.8f,
    private val fuseScore: Boolean = true,
) {
  class Input(val box: Bbox, val score: Float, val classId: Int)

  enum class State { NEW, TRACKED, LOST, REMOVED }

  class Track internal constructor(z: DoubleArray, var score: Float, var classId: Int) {
    /** 확정된 뒤에 붙는 번호 (확정 전에는 0) */
    var id = 0
      internal set
    var state = State.NEW
      internal set
    var isActivated = false
      internal set
    internal var kf: KalmanFilterXYWH.State? = null
    internal var pendingZ: DoubleArray = z
    internal var frameId = 0
    internal var startFrame = 0
    /** 처음 시작한 시각 (ms) */
    var startMs = 0L
      internal set
    /** 이번 프레임에 탐지와 짝지어졌는지 */
    var matchedThisFrame = false
      internal set

    /** 현재 추정 박스 (칼만 필터 상태) */
    val box: Bbox
      get() {
        val m = kf?.mean ?: pendingZ
        return Bbox(
            (m[0] - m[2] / 2).toFloat(),
            (m[1] - m[3] / 2).toFloat(),
            (m[0] + m[2] / 2).toFloat(),
            (m[1] + m[3] / 2).toFloat(),
        )
      }

    val endFrame: Int
      get() = frameId
  }

  private val kalman = KalmanFilterXYWH()
  private var tracked = mutableListOf<Track>()
  private var lost = mutableListOf<Track>()
  private var frameId = 0
  private var nextId = 1
  private val maxTimeLost = trackBuffer

  fun reset() {
    tracked.clear()
    lost.clear()
    frameId = 0
  }

  /**
   * 한 프레임 갱신. [shiftX]/[shiftY]: 이전 프레임 → 이번 프레임으로 화면 내용이 움직인 양 (GMC).
   * 반환: 확정되어 지금 추적 중인 트랙들.
   */
  fun update(inputs: List<Input>, nowMs: Long, shiftX: Float = 0f, shiftY: Float = 0f): List<Track> {
    frameId++
    val activated = mutableListOf<Track>()
    val refind = mutableListOf<Track>()
    val newlyLost = mutableListOf<Track>()
    val removed = mutableListOf<Track>()

    val high = inputs.filter { it.score >= trackHighThresh }.map { newTrack(it) }
    val second =
        inputs.filter { it.score > trackLowThresh && it.score < trackHighThresh }.map { newTrack(it) }

    val unconfirmed = tracked.filter { !it.isActivated }
    val trackedConfirmed = tracked.filter { it.isActivated }
    val pool = joint(trackedConfirmed, lost)

    // 예측: 추적 중이 아닌 트랙은 크기 변화 속도를 0으로 (원본과 같음)
    for (t in pool) {
      val s = t.kf ?: continue
      if (t.state != State.TRACKED) {
        s.mean[6] = 0.0
        s.mean[7] = 0.0
      }
      kalman.predict(s)
    }
    // 카메라 움직임 보정 (평행 이동만)
    if (shiftX != 0f || shiftY != 0f) {
      for (t in pool + unconfirmed) {
        val m = t.kf?.mean ?: continue
        m[0] += shiftX
        m[1] += shiftY
      }
    }
    pool.forEach { it.matchedThisFrame = false }
    unconfirmed.forEach { it.matchedThisFrame = false }

    // 1차: 높은 점수 탐지
    var dists = iouDistance(pool.map { it.box }, high.map { it.pendingBox() })
    if (fuseScore) dists = fuse(dists, high.map { it.score })
    val (m1, uTrack1, uDet1) = linearAssignment(dists, matchThresh, high.size)
    for ((ti, di) in m1) {
      val t = pool[ti]
      val d = high[di]
      if (t.state == State.TRACKED) {
        updateTrack(t, d)
        activated += t
      } else {
        reActivate(t, d)
        refind += t
      }
    }

    // 2차: 낮은 점수 탐지 ↔ 남은 추적 중 트랙
    val rTracked = uTrack1.map { pool[it] }.filter { it.state == State.TRACKED }
    val dists2 = iouDistance(rTracked.map { it.box }, second.map { it.pendingBox() })
    val (m2, uTrack2, _) = linearAssignment(dists2, 0.5f, second.size)
    for ((ti, di) in m2) {
      val t = rTracked[ti]
      val d = second[di]
      if (t.state == State.TRACKED) {
        updateTrack(t, d)
        activated += t
      } else {
        reActivate(t, d)
        refind += t
      }
    }
    for (ti in uTrack2) {
      val t = rTracked[ti]
      if (t.state != State.LOST) {
        t.state = State.LOST
        newlyLost += t
      }
    }

    // 확정 전 트랙 ↔ 남은 높은 점수 탐지
    val remainHigh = uDet1.map { high[it] }
    var dists3 = iouDistance(unconfirmed.map { it.box }, remainHigh.map { it.pendingBox() })
    if (fuseScore) dists3 = fuse(dists3, remainHigh.map { it.score })
    val (m3, uUnconf, uDet3) = linearAssignment(dists3, 0.7f, remainHigh.size)
    for ((ti, di) in m3) {
      updateTrack(unconfirmed[ti], remainHigh[di])
      activated += unconfirmed[ti]
    }
    for (ti in uUnconf) {
      unconfirmed[ti].state = State.REMOVED
      removed += unconfirmed[ti]
    }

    // 새 트랙
    for (di in uDet3) {
      val d = remainHigh[di]
      if (d.score < newTrackThresh) continue
      activate(d, nowMs)
      activated += d
    }

    // 오래 잃어버린 트랙 삭제
    for (t in lost) {
      if (frameId - t.endFrame > maxTimeLost) {
        t.state = State.REMOVED
        removed += t
      }
    }

    tracked = joint(joint(tracked.filter { it.state == State.TRACKED }, activated), refind).toMutableList()
    lost = (lost.filter { it !in tracked } + newlyLost).filter { it.state != State.REMOVED }.toMutableList()
    removeDuplicates()

    return tracked.filter { it.isActivated }
  }

  // ---- 트랙 상태 변경 ----

  private fun newTrack(i: Input): Track {
    val b = i.box
    val z = doubleArrayOf(((b.left + b.right) / 2).toDouble(), ((b.top + b.bottom) / 2).toDouble(), (b.right - b.left).toDouble(), (b.bottom - b.top).toDouble())
    return Track(z, i.score, i.classId)
  }

  private fun Track.pendingBox(): Bbox =
      Bbox(
          (pendingZ[0] - pendingZ[2] / 2).toFloat(),
          (pendingZ[1] - pendingZ[3] / 2).toFloat(),
          (pendingZ[0] + pendingZ[2] / 2).toFloat(),
          (pendingZ[1] + pendingZ[3] / 2).toFloat(),
      )

  private fun activate(t: Track, nowMs: Long) {
    t.kf = kalman.initiate(t.pendingZ)
    t.state = State.TRACKED
    t.frameId = frameId
    t.startFrame = frameId
    t.startMs = nowMs
    t.matchedThisFrame = true
    if (frameId == 1) confirm(t)
  }

  private fun updateTrack(t: Track, d: Track) {
    t.kf?.let { kalman.update(it, d.pendingZ) }
    t.state = State.TRACKED
    t.frameId = frameId
    t.score = d.score
    t.classId = d.classId
    t.matchedThisFrame = true
    confirm(t)
  }

  private fun reActivate(t: Track, d: Track) = updateTrack(t, d)

  private fun confirm(t: Track) {
    t.isActivated = true
    if (t.id == 0) t.id = nextId++
  }

  // ---- 목록 연산 ----

  private fun joint(a: List<Track>, b: List<Track>): List<Track> {
    val out = ArrayList(a)
    for (t in b) if (out.none { it === t }) out += t
    return out
  }

  /** 추적 중 트랙과 잃어버린 트랙이 거의 겹치면(IoU > 0.85) 더 오래된 쪽만 남긴다. */
  private fun removeDuplicates() {
    if (tracked.isEmpty() || lost.isEmpty()) return
    val d = iouDistance(tracked.map { it.box }, lost.map { it.box })
    val dropTracked = HashSet<Track>()
    val dropLost = HashSet<Track>()
    for (i in tracked.indices) {
      for (j in lost.indices) {
        if (d[i][j] < 0.15f) {
          val a = tracked[i]
          val b = lost[j]
          if (a.frameId - a.startFrame > b.frameId - b.startFrame) dropLost += b else dropTracked += a
        }
      }
    }
    tracked.removeAll(dropTracked)
    lost.removeAll(dropLost)
  }

  // ---- 거리와 할당 ----

  private fun iouDistance(a: List<Bbox>, b: List<Bbox>): Array<FloatArray> =
      Array(a.size) { i -> FloatArray(b.size) { j -> 1f - iou(a[i], b[j]) } }

  /** 원본 fuse_score: 거리 = 1 - IoU × 탐지 점수 */
  private fun fuse(d: Array<FloatArray>, scores: List<Float>): Array<FloatArray> =
      Array(d.size) { i -> FloatArray(d[i].size) { j -> 1f - (1f - d[i][j]) * scores[j] } }

  private fun iou(a: Bbox, b: Bbox): Float {
    val ix = maxOf(0f, minOf(a.right, b.right) - maxOf(a.left, b.left))
    val iy = maxOf(0f, minOf(a.bottom, b.bottom) - maxOf(a.top, b.top))
    val inter = ix * iy
    val union = (a.right - a.left) * (a.bottom - a.top) + (b.right - b.left) * (b.bottom - b.top) - inter
    return if (union <= 0f) 0f else inter / union
  }

  /**
   * 비용 행렬을 최소 비용으로 1:1 할당 (헝가리안). 비용이 [thresh] 이상인 짝은 만들지 않는다.
   * 원본(lap.lapjv, cost_limit)과 같게, "짝 없음"에 thresh/2씩의 비용을 주는 확장 행렬로 푼다.
   * 반환: (짝 목록, 짝 없는 행, 짝 없는 열)
   */
  private fun linearAssignment(
      cost: Array<FloatArray>,
      thresh: Float,
      cols: Int,
  ): Triple<List<Pair<Int, Int>>, List<Int>, List<Int>> {
    // 행(트랙)이 0개면 cost[0]이 없어서 열(탐지) 개수를 알 수 없으므로 따로 받는다
    val rows = cost.size
    if (rows == 0 || cols == 0) return Triple(emptyList(), (0 until rows).toList(), (0 until cols).toList())
    val n = rows + cols
    val big = 1e6
    val half = thresh / 2.0
    val c = Array(n) { DoubleArray(n) }
    for (i in 0 until n) {
      for (j in 0 until n) {
        c[i][j] =
            when {
              i < rows && j < cols -> if (cost[i][j] >= thresh) big else cost[i][j].toDouble()
              i < rows -> if (j - cols == i) half else big // 행 i 짝 없음
              j < cols -> if (i - rows == j) half else big // 열 j 짝 없음
              else -> 0.0
            }
      }
    }
    val assign = hungarian(c)
    val matches = ArrayList<Pair<Int, Int>>()
    val matchedRows = HashSet<Int>()
    val matchedCols = HashSet<Int>()
    for (i in 0 until rows) {
      val j = assign[i]
      if (j in 0 until cols && cost[i][j] < thresh) {
        matches += i to j
        matchedRows += i
        matchedCols += j
      }
    }
    return Triple(
        matches,
        (0 until rows).filter { it !in matchedRows },
        (0 until cols).filter { it !in matchedCols },
    )
  }

  /** 정사각 비용 행렬의 헝가리안 알고리즘 (O(n³)). 반환: 행 i에 할당된 열 */
  private fun hungarian(a: Array<DoubleArray>): IntArray {
    val n = a.size
    val inf = Double.MAX_VALUE / 4
    val u = DoubleArray(n + 1)
    val v = DoubleArray(n + 1)
    val p = IntArray(n + 1)
    val way = IntArray(n + 1)
    for (i in 1..n) {
      p[0] = i
      var j0 = 0
      val minv = DoubleArray(n + 1) { inf }
      val used = BooleanArray(n + 1)
      do {
        used[j0] = true
        val i0 = p[j0]
        var delta = inf
        var j1 = 0
        for (j in 1..n) {
          if (!used[j]) {
            val cur = a[i0 - 1][j - 1] - u[i0] - v[j]
            if (cur < minv[j]) {
              minv[j] = cur
              way[j] = j0
            }
            if (minv[j] < delta) {
              delta = minv[j]
              j1 = j
            }
          }
        }
        for (j in 0..n) {
          if (used[j]) {
            u[p[j]] += delta
            v[j] -= delta
          } else {
            minv[j] -= delta
          }
        }
        j0 = j1
      } while (p[j0] != 0)
      do {
        val j1 = way[j0]
        p[j0] = p[j1]
        j0 = j1
      } while (j0 != 0)
    }
    val ans = IntArray(n) { -1 }
    for (j in 1..n) if (p[j] != 0) ans[p[j] - 1] = j - 1
    return ans
  }
}
