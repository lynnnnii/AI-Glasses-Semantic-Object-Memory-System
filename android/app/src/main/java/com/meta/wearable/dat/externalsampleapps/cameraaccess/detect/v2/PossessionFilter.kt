// PossessionFilter - CV v2 내려놓음 판단. 물건마다 "손에 있음(H) / 놓여 있음(R) / 사라짐(G)" 확률을 매 프레임 갱신한다
// (숨은 마르코프 모델의 전방 갱신).
//
// 왜 바꿨나: v1(PlacementDetector)은 접촉·정지 조건을 넘는 순간 상태를 바로 바꾸는 규칙 기계라, 손 인식이 몇 프레임 끊기면
// "손이 떨어졌다"로 읽고 놓지 않은 물건에 PLACED를 냈다. v2는 근거가 없는 프레임(쥐던 손이 안 보임, 물건이 안 보임)에서는
// 확률을 거의 바꾸지 않고, 근거가 쌓일 때만 상태가 넘어간다.
//
// 근거 (100ms당 그럴듯함. 프레임 간격만큼 거듭제곱해 7fps든 15fps든 같은 속도로 쌓인다)
//   물건이 보이고 쥐던 손(또는 두 손)이 보임: 손-물건 접촉 정도 × 머리 움직임을 뺀 물건 속도
//     닿음+움직임 → H, 떨어짐+멈춤 → R, 닿음+멈춤 → 근거 없음 (쥐고 가만히 있는지, 놓인 걸 만지는지 모름)
//   물건이 보이는데 손이 안 보임: 들고 있던 물건이 움직이면 H 쪽(보이지 않는 손이 들고 있음), 그 밖에는 근거 없음
//     단, 들고 다니다 안 보였던 물건이 먼 곳에 멈춰 다시 나타나면 그새 놓은 것 → R
//   물건이 안 보임: H는 오래 안 보이면 G(가방·주머니). R은 보일 자리면 밝기 패치(PatchTracker)로 그 자리에 있는지 확인하고,
//     못 찾으면 R이 H보다 더 크게 밀린다 (안 보이는 것이 '놓았다'의 근거가 되지 않게)
// 이벤트
//   놓기 후보: 한 번 H(≥0.9)였던 물건의 P(H)가 0.5 밑으로 → candidates. 이 eventId로 바로 고화질 촬영을 시작해 두면
//              PLACED가 같은 eventId를 이어 쓴다 (v1은 확정 뒤에야 찍기 시작했다)
//   PLACED: P(R) ≥ 0.9가 confirmMs 동안 이어지고 지금 손이 닿아 있지 않음
//   PICKED_UP: 놓아둔 물건의 P(H) ≥ 0.9.  UNCERTAIN: H였던 물건의 P(G) ≥ 0.9.  REIDENTIFIED: 기억 목록 재식별
// 물건 번호 잇기(추적 ID 바뀜, 들고 다니다 끊김, 중복 추적 합치기, 기억 목록 재식별)와 클래스 투표는 v1과 같은 방식이다.
// 입출력 타입은 v1과 같아서 CameraViewModel에서 v1/v2를 바꿔 끼울 수 있다. 안드로이드 의존이 없어 PC 단위 테스트가 가능하다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.v2

import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.Appearance
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.Companion.cx
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.Companion.cy
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.Companion.diag
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.Companion.tipDistance
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.Event
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.EventType
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.HandObs
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.ObjectObs
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.ObjectStatus
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.PlacedRecord
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.Result
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.State
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.Pt
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.tracking.Bbox
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow

class PossessionFilter(val cfg: Config = Config()) {

  data class Config(
      /** 손가락 끝·손바닥이 (박스 + 여유) 안이면 접촉 1, 바깥 여유 밖이면 0, 사이는 비례. 여유 = 박스 긴 변 × ratio + px */
      val contactMarginRatio: Float = 0.15f,
      val contactMarginPx: Float = 6f,
      val releaseMarginRatio: Float = 0.30f,
      val releaseMarginPx: Float = 12f,
      /** 물건이 멈췄다고 볼 속도 (기준 좌표 px/s). 절반 밑이면 확실히 멈춤, 1.5배 위면 확실히 움직임 */
      val staticSpeed: Float = 60f,
      /** 머리 움직임이 한 프레임에 이보다 크면 속도를 믿지 않는다 */
      val bigHeadShift: Float = 40f,
      /**
       * 100ms 동안 상태가 바뀔 확률. 근거 없이도 조금씩 섞여 확률이 0/1에 붙지 않게 한다.
       * 너무 크면 근거를 이겨 버린다 (G→H 0.05였을 때 가방에 넣어도 P(G)가 0.82에서 멈췄다).
       * H↔R은 같은 값이라, 근거 없는 동안 한쪽으로 쏠리지 않는다 (손이 안 보이는 동안 '놓음'으로 흘러가지 않게).
       */
      val hToR: Float = 0.01f,
      val hToG: Float = 0.005f,
      val rToH: Float = 0.01f,
      val rToG: Float = 0.001f,
      val gToH: Float = 0.01f,
      val gToR: Float = 0.005f,
      /** 손에 있던 물건이 안 보일 때 100ms당 G 쪽으로 기우는 정도 (H 대비 G 그럴듯함 비) */
      val heldMissingRatio: Float = 1.07f,
      /**
       * 보일 자리에 있는데 탐지도 패치도 못 찾을 때 100ms당 R이 밀리는 정도. 놓인 물건은 보이면 대개 잡히므로
       * 손에 가려 안 보일 수 있는 H보다 더 크게 밀린다 (H가 R로 넘어가는 근거가 되면 안 된다)
       */
      val restMissingRatio: Float = 2f,
      val heldThreshold: Float = 0.9f,
      val candidateBelow: Float = 0.5f,
      val restThreshold: Float = 0.9f,
      val goneThreshold: Float = 0.9f,
      /** P(R) ≥ restThreshold가 이만큼 이어져야 PLACED */
      val confirmMs: Long = 300,
      /** 손 규칙: 손이 이만큼 이상 닿아 있었어야 한다 */
      val minTouchMs: Long = 200,
      /** 손 규칙: 손이 떨어진(또는 사라진) 뒤 이 안에 판단한다 */
      val releaseWindowMs: Long = 3000,
      /** 새로 본 물건의 처음 P(H) (대부분 놓여 있는 물건을 먼저 보게 된다) */
      val priorHeld: Float = 0.2f,
      /** 들고 다니다 이만큼 넘게 안 보였던 물건이, 장면 좌표로 박스 대각선 × ratio 넘게 떨어진 곳에 다시 보이면 그새 놓은 것 */
      val movedWhileUnseenMs: Long = 500,
      val movedWhileUnseenRatio: Float = 2f,
      // 아래는 물건 번호 잇기·재식별·클래스 투표 (v1 PlacementDetector와 같은 값과 뜻)
      val handoffMs: Long = 3000,
      val handoffDistRatio: Float = 1.5f,
      val handoffHeldDistRatio: Float = 3f,
      val carriedHandoffMs: Long = 5000,
      val carriedMinSimilarity: Float = 0.60f,
      val absorbWindowMs: Long = 1500,
      val forgetMs: Long = 5000,
      val reidMinSimilarity: Float = 0.70f,
      val reidThreshold: Float = 0.80f,
      val reidPositionTauMs: Long = 30_000,
      val reidPositionScale: Float = 3f,
      val reidNoAppearanceMs: Long = 10_000,
      val classVoteDecay: Float = 0.95f,
      val classVoteContactWeight: Float = 0.3f,
      val classSwitchRatio: Float = 1.5f,
      val classRecordPrior: Float = 3f,
      val crossClassMinSimilarity: Float = 0.93f,
  )

  /** 놓기 후보. 이 eventId로 고화질 촬영을 시작해 두면 같은 물건의 PLACED가 이 eventId를 쓴다 */
  data class Candidate(val key: Int, val trackId: Int, val label: String, val box: Bbox, val atMs: Long, val eventId: String)

  private class Mem(val key: Int, var trackId: Int, var classId: Int, var label: String) {
    var pH = 0f
    var pR = 1f
    var pG = 0f
    var box = Bbox(0f, 0f, 0f, 0f)
    var score = 0f
    /** 장면 좌표(카메라 움직임을 뺀 좌표)의 중심 */
    var scene = Pt(0f, 0f)
    var lastSeenMs = 0L
    var lastStepMs = 0L
    var visibleNow = false
    var speed = 0f
    var speedValid = false
    /** 이번 프레임 접촉 정도 0~1. 쥐던 손이 안 보이면 -1 (모름) */
    var contact = -1f
    var handSide: String? = null
    /** 손이 닿지 않은 프레임에서만 갱신한 외형 벡터 */
    var appearance: FloatArray? = null
    var createdMs = 0L
    /** 한 번 H(≥0.9)였고 아직 PLACED로 끝나지 않음 */
    var wasHeld = false
    /** 쥔 채로 사라져 UNCERTAIN을 냄 (다시 나타나 놓이면 PLACED) */
    var lostWhileHeld = false
    /** 들고 다니다 안 보였는데 먼 곳에 멈춰 다시 나타남 (손이 안 보여도 R 근거) */
    var placedUnseen = false
    var candidateMs = 0L
    var candidateId: String? = null
    var restSinceMs = 0L
    // 손 규칙: 손이 닿아 있던 구간과 떨어진 시각
    var touchStartMs = 0L
    var lastTouchMs = 0L
    var releaseStartMs = 0L
    // 가장 가까운 손의 거리와 손바닥 중심 (손별 상대속도는 handTrack)
    var handDist = Float.MAX_VALUE
    var palm = Pt(0f, 0f)
    var holdSinceMs = 0L
    var lastHoldEvidenceMs = 0L
    var holding = false
    var apartFrames = 0
    /** 이번 프레임에 근거로 쓰는 손들 (손 ID, 손바닥 중심, 물건까지 거리) */
    var handsNow: List<Triple<Int, Pt, Float>> = emptyList()
    /** 손 ID → 그 손의 상대 위치·속도 */
    val handTrack = HashMap<Int, HandTrack>()
    /** 물건에서 떨어져 나가는 손의 ID */
    var leavingHand = -1
    val classVotes = HashMap<Int, Float>()
    val classLabels = HashMap<Int, String>()
  }

  /** 손 하나의 손-물건 상대 위치(손바닥 - 물건 중심), 잰 시각, 상대속도, 물건까지 거리 */
  private class HandTrack(val rx: Float, val ry: Float, val ms: Long, val speed: Float, val dist: Float)

  private val mems = ArrayList<Mem>()
  private val records = LinkedHashMap<Int, PlacedRecord>()
  private val byTrack = HashMap<Int, Mem>()
  private var nextKey = 1
  private var camX = 0f
  private var camY = 0f

  /** 이번 프레임에 재식별을 시도한 후보들의 유사도 (기준값 조정용 로그) */
  val reidLog = ArrayList<String>()

  /** 이번 프레임의 놓기 후보 */
  val candidates = ArrayList<Candidate>()

  /** 이번 프레임에 탐지 없이 패치로 찾은 물건 (기억 번호 → 박스, 기준 좌표). 대표 프레임 고르기에 쓴다 */
  val patchSeen = HashMap<Int, Bbox>()

  /** 기억 목록 (놓은 순서) */
  val placedRecords: List<PlacedRecord>
    get() = records.values.toList()

  /** 지금 기억 중인 물체 수 (테스트·로그용) */
  val memoryCount: Int
    get() = mems.size

  /** 들고 있거나 놓는 중인 물건이 있는지 (없고 손도 안 보이면 YOLO를 쉬어도 된다) */
  val busy: Boolean
    get() = mems.any { it.wasHeld || it.pH >= 0.5f }

  /** 기억 번호별 (P(H), P(R), P(G)) — 화면·로그용 */
  fun probabilities(key: Int): FloatArray? = mems.firstOrNull { it.key == key }?.let { floatArrayOf(it.pH, it.pR, it.pG) }

  fun reset() {
    mems.clear()
    byTrack.clear()
    records.clear()
    camX = 0f
    camY = 0f
  }

  /**
   * 한 프레임 갱신. 좌표는 모두 기준 좌표(폭 504).
   * [shiftX]/[shiftY]: 이전 → 이번 프레임으로 화면 내용이 밀린 양 (GMC). [frameW]/[frameH]: 화면 크기.
   * [probe]: 안 보이는 놓인 물건을 (기억 번호, 예상 박스)로 다시 찾아 달라는 요청. 찾으면 박스, 못 찾으면 null.
   */
  fun update(
      nowMs: Long,
      objects: List<ObjectObs>,
      hands: List<HandObs>,
      shiftX: Float = 0f,
      shiftY: Float = 0f,
      frameW: Float = 504f,
      frameH: Float = 896f,
      probe: ((Int, Bbox) -> Bbox?)? = null,
  ): Result {
    camX += shiftX
    camY += shiftY
    val motionOk = hypot(shiftX, shiftY) <= cfg.bigHeadShift
    reidLog.clear()
    candidates.clear()
    patchSeen.clear()
    val events = ArrayList<Event>()
    mems.forEach { it.visibleNow = false }
    val visibleTracks = objects.mapTo(HashSet()) { it.trackId }
    val statuses = ArrayList<ObjectStatus>()

    for (o in objects) {
      val sc = Pt(cx(o.box) - camX, cy(o.box) - camY)
      val mem =
          byTrack[o.trackId]
              ?: handoff(o, sc, nowMs, hands, visibleTracks)
              ?: reidentify(o, sc, nowMs, visibleTracks, events)
              ?: newMem(o, nowMs)
      if (mem.trackId != o.trackId) {
        if (byTrack[mem.trackId] === mem) byTrack.remove(mem.trackId)
        mem.trackId = o.trackId
      }
      byTrack[o.trackId] = mem
      see(mem, o, sc, nowMs, motionOk)
      step(mem, nowMs, hands, events, seen = true, inView = true)
      statuses += ObjectStatus(mem.key, o.trackId, mem.label, displayState(mem), records[mem.key]?.placedAtMs)
    }

    for (m in mems.filter { !it.visibleNow }) {
      if (m !in mems || absorbDuplicate(m, nowMs)) continue
      m.speedValid = false
      // 화면에서 보일 자리 (장면 좌표 + 지금 카메라 위치)
      val px = m.scene.x + camX
      val py = m.scene.y + camY
      val inView = px in 0f..frameW && py in 0f..frameH
      var seen = false
      // 놓였는지 아직 모르는 물건도 찾는다: 찾은 자리에서 멈춰 있고 손이 떨어져 있어야 R 근거가 되므로 손에 든 물건은 안전하다
      if (inView && probe != null) {
        val hw = (m.box.right - m.box.left) / 2
        val hh = (m.box.bottom - m.box.top) / 2
        val found = probe(m.key, Bbox(px - hw, py - hh, px + hw, py + hh))
        if (found != null) {
          m.box = found
          m.scene = Pt(cx(found) - camX, cy(found) - camY)
          m.lastSeenMs = nowMs
          m.speed = 0f
          m.speedValid = true // 예상 자리에서 찾았으니 멈춰 있음
          patchSeen[m.key] = found
          seen = true
        }
      }
      step(m, nowMs, hands, events, seen, inView)
    }

    val forget = mems.filter { !it.visibleNow && (!it.wasHeld || it.lostWhileHeld) && nowMs - it.lastSeenMs > cfg.forgetMs }
    for (m in forget) {
      mems.remove(m)
      if (byTrack[m.trackId] === m) byTrack.remove(m.trackId)
    }
    return Result(statuses, events)
  }

  // ---------------------------------------------------------------------------------------------
  // 확률 갱신

  private fun step(m: Mem, nowMs: Long, hands: List<HandObs>, events: MutableList<Event>, seen: Boolean, inView: Boolean) {
    val dt = if (m.lastStepMs == 0L) 100L else (nowMs - m.lastStepMs).coerceIn(1L, 500L)
    m.lastStepMs = nowMs
    val u = dt / 100f
    transition(m, u)
    val l = if (seen) seenLikelihood(m, hands) else missingLikelihood(m, inView)
    m.pH *= l[0].pow(u)
    m.pR *= l[1].pow(u)
    m.pG *= l[2].pow(u)
    val s = m.pH + m.pR + m.pG
    if (s <= 0f || !s.isFinite()) {
      m.pH = 1f / 3
      m.pR = 1f / 3
      m.pG = 1f / 3
    } else {
      m.pH /= s
      m.pR /= s
      m.pG /= s
    }
    decide(m, nowMs, events, seen)
  }

  private fun transition(m: Mem, u: Float) {
    fun p(rate: Float) = 1f - (1f - rate).pow(u)
    val hr = p(cfg.hToR)
    val hg = p(cfg.hToG)
    val rh = p(cfg.rToH)
    val rg = p(cfg.rToG)
    val gh = p(cfg.gToH)
    val gr = p(cfg.gToR)
    val h = m.pH * (1 - hr - hg) + m.pR * rh + m.pG * gh
    val r = m.pR * (1 - rh - rg) + m.pH * hr + m.pG * gr
    val g = m.pG * (1 - gh - gr) + m.pH * hg + m.pR * rg
    m.pH = h
    m.pR = r
    m.pG = g
  }

  /** 근거가 될 손: 두 손이 보이거나 쥐던 손을 모르면 모두, 한 손만 보이면 쥐던 손일 때(또는 그 손이 물건에 닿을 때)만 */
  private fun relevantHands(m: Mem, hands: List<HandObs>): List<HandObs> {
    if (hands.size >= 2 || m.handSide == null || !(m.wasHeld || m.pH >= 0.5f)) return hands
    val h = hands.firstOrNull() ?: return hands
    return if (h.side == m.handSide || tipDistance(h, m.box) <= margin(m.box, cfg.releaseMarginRatio, cfg.releaseMarginPx)) hands
    else emptyList()
  }

  /** 물건이 보일 때 (H, R, G) 그럴듯함 (100ms당) */
  private fun seenLikelihood(m: Mem, hands: List<HandObs>): FloatArray {
    val g = 0.02f
    val mv = if (m.speedValid) ((m.speed - cfg.staticSpeed * 0.5f) / cfg.staticSpeed).coerceIn(0f, 1f) else -1f
    val rel = relevantHands(m, hands)
    if (rel.isEmpty()) {
      m.contact = -1f
      m.handDist = Float.MAX_VALUE
      m.handsNow = emptyList()
      if (mv > 0.5f) m.placedUnseen = false
      return when {
        mv < 0f -> floatArrayOf(1f, 1f, g)
        m.placedUnseen && mv < 0.5f -> floatArrayOf(0.3f, 0.9f, g)
        // 손 없이 움직이면 보이지 않는 손이 들고 있는 것. 단 이미 들고 있던 물건만:
        // 놓인 물건이 머리 회전 보정 오차로 움직여 보이는 것을 '집었다'로 읽지 않게
        m.wasHeld -> floatArrayOf(1f - 0.4f * mv, 1f - 0.7f * mv, g)
        else -> floatArrayOf(1f, 1f, g)
      }
    }
    var d = Float.MAX_VALUE
    var side: String? = null
    var near: HandObs? = null
    for (h in rel) {
      val dh = tipDistance(h, m.box)
      if (dh < d) {
        d = dh
        side = h.side
        near = h
      }
    }
    m.handDist = d
    m.handsNow = rel.map { h -> Triple(h.id, Pt(PALM.map { h.landmarks[it].x }.average().toFloat(), PALM.map { h.landmarks[it].y }.average().toFloat()), tipDistance(h, m.box)) }
    near?.let { h -> m.palm = Pt(PALM.map { h.landmarks[it].x }.average().toFloat(), PALM.map { h.landmarks[it].y }.average().toFloat()) }
    val enter = margin(m.box, cfg.contactMarginRatio, cfg.contactMarginPx)
    val exit = margin(m.box, cfg.releaseMarginRatio, cfg.releaseMarginPx)
    val c = ((exit - d) / (exit - enter)).coerceIn(0f, 1f)
    m.contact = c
    if (c > 0.5f) {
      m.handSide = side
      m.placedUnseen = false
    }
    if (mv < 0f) return floatArrayOf(c * 0.6f + (1 - c) * 0.15f, c * 0.4f + (1 - c) * 0.85f, g)
    val lh = c * (mv * 0.9f + (1 - mv) * 0.5f) + (1 - c) * (mv * 0.3f + (1 - mv) * 0.05f)
    val lr = c * (mv * 0.05f + (1 - mv) * 0.5f) + (1 - c) * (mv * 0.3f + (1 - mv) * 0.9f)
    return floatArrayOf(lh, lr, g)
  }

  /** 물건이 안 보일 때 (H, R, G) 그럴듯함 (100ms당) */
  private fun missingLikelihood(m: Mem, inView: Boolean): FloatArray {
    m.contact = -1f
    val r = if (inView) 1f / cfg.restMissingRatio else 1f // 고개를 돌려 안 보이는 건 근거 아님
    return floatArrayOf(1f / cfg.heldMissingRatio, r, 1f)
  }

  private fun decide(m: Mem, nowMs: Long, events: MutableList<Event>, seen: Boolean) {
    handRule(m, nowMs, events, seen)
    if (m.pH >= cfg.heldThreshold) {
      m.wasHeld = true
      m.lostWhileHeld = false
      m.restSinceMs = 0L // 놓기 후보(candidateId)는 handRule이 관리한다
      val r = records[m.key]
      if (r != null && r.resting) {
        r.resting = false // 놓아둔 물체를 다시 집음
        events += event(m, EventType.PICKED_UP, nowMs, visible = seen, reason = "놓아둔 물체를 다시 집음 (P(H) %.2f)".format(m.pH))
      }
      return
    }
    if (!m.wasHeld) return
    if (false && m.candidateId == null && m.pH < cfg.candidateBelow && m.pG < 0.5f) {
      m.candidateId = UUID.randomUUID().toString()
      m.candidateMs = nowMs
      candidates += Candidate(m.key, m.trackId, m.label, m.box, nowMs, m.candidateId!!)
    }
    if (m.pR >= cfg.restThreshold) {
      if (m.restSinceMs == 0L) m.restSinceMs = nowMs
    } else {
      m.restSinceMs = 0L
    }
    val touching = m.contact > 0.5f
    if (false && m.restSinceMs > 0L && nowMs - m.restSinceMs >= cfg.confirmMs && !touching) {
      recordPlaced(m, nowMs)
      events +=
          event(
              m,
              EventType.PLACED,
              nowMs,
              visible = seen,
              reason = "놓임 확률 %.2f가 %dms 유지%s".format(m.pR, nowMs - m.restSinceMs, if (seen) "" else " (시야 밖)"),
              eventId = m.candidateId,
          )
      m.wasHeld = false
      m.lostWhileHeld = false
      m.placedUnseen = false
      m.candidateId = null
      m.restSinceMs = 0L
    } else if (m.pG >= cfg.goneThreshold && !m.lostWhileHeld) {
      m.lostWhileHeld = true
      m.candidateId = null
      events += event(m, EventType.UNCERTAIN, nowMs, visible = false, reason = "쥔 채로 사라짐 (가방·주머니 등)")
    }
  }

  /**
   * 상대속도 규칙 (PLACED). 1인칭이라 물건이 멈췄는지는 보지 않고, 손과 물건이 같이 움직이는지만 본다.
   * - 들고 있음: 손이 물건 가까이(박스 긴 변의 절반 + 12px 안) 있고, 손-물건 상대속도가 낮고(초당 박스 긴 변 미만),
   *   물건이 장면에서 움직임 (연속 2프레임, 약 0.15초)
   * - 놓기 시작: 들고 있다가 상대속도가 커지고(초당 박스 긴 변 이상) 손-물건 거리가 벌어지는 프레임이 2번 이어짐,
   *   또는 손이 사라짐. 이때 사진을 찍기 시작한다 (candidates)
   * - PLACED: 놓기 시작 뒤 confirmMs 동안 물건이 계속 보임 (0.5초 안의 끊김은 무시). 손이 다시 가까이 와서 같이 움직이면 취소
   * - 이미 놓인 물건이 같은 자리에 있으면 다시 보내지 않는다
   */
  private fun handRule(m: Mem, nowMs: Long, events: MutableList<Event>, seen: Boolean) {
    if (!seen) {
      if (nowMs - m.lastSeenMs > 500) {
        m.releaseStartMs = 0L
        m.handTrack.clear()
      }
      return
    }
    val size = max(m.box.right - m.box.left, m.box.bottom - m.box.top).coerceAtLeast(1f)
    // 손마다 손-물건 상대속도를 따로 잰다 (최근 값과 반씩 섞어 흔들림을 줄인다).
    // 한 손으로 쥐고 다른 손을 움직일 때, 움직이는 손 때문에 찍히지 않게 하려는 것
    val near = size * 0.5f + 12f
    var anyWith = false // 물건 가까이에서 같이 움직이는(상대속도가 낮은) 손이 있음
    var leaving = -1 // 가까이 있다가 빠르게 멀어지는 손
    val ids = HashSet<Int>()
    for ((id, palm, dist) in m.handsNow) {
      ids += id
      val rx = palm.x - cx(m.box)
      val ry = palm.y - cy(m.box)
      val t = m.handTrack[id]
      var speed = -1f
      var prevDist = Float.MAX_VALUE
      if (t != null) {
        val dt = (nowMs - t.ms) / 1000f
        if (dt in 0.01f..0.6f) speed = t.speed * 0.5f + hypot(rx - t.rx, ry - t.ry) / dt * 0.5f
        prevDist = t.dist
      }
      m.handTrack[id] = HandTrack(rx, ry, nowMs, if (speed < 0f) 0f else speed, dist)
      if (speed < 0f) continue
      if (dist <= near && speed < size && id != m.leavingHand) anyWith = true
      if (speed > size && dist > prevDist && prevDist <= near * 2f) leaving = id
    }
    m.handTrack.keys.retainAll(ids)
    val handSeen = m.handsNow.isNotEmpty()
    val apart = leaving >= 0 && !anyWith
    val moving = m.speedValid && m.speed > cfg.staticSpeed
    val holdEvidence = anyWith && moving
    if (holdEvidence || (anyWith && m.holding)) {
      if (holdEvidence) {
        if (m.holdSinceMs == 0L || nowMs - m.lastHoldEvidenceMs > 500) m.holdSinceMs = nowMs
        m.lastHoldEvidenceMs = nowMs
        m.holding = true // 근거 한 번이면 (속도를 재려면 손·물건이 연속 2프레임 같이 보여야 하므로 사실상 2프레임)
      }
      if (m.releaseStartMs > 0L) { // 아직 다른 손이 쥐고 있음 / 다시 쥠: 놓기 취소
        m.releaseStartMs = 0L
        m.candidateId = null
      }
      m.apartFrames = 0
      m.leavingHand = -1
      return
    }
    if (!m.holding) return
    if (m.releaseStartMs > 0L && m.contact > 0.5f) { // 다시 손을 댐: 놓기 취소
      m.releaseStartMs = 0L
      m.candidateId = null
      m.apartFrames = 0
      return
    }
    if (m.releaseStartMs == 0L) {
      // 벌어지기 시작한 뒤, 물건과 같이 있는 손이 없으면 이어서 센다
      m.apartFrames =
          when {
            m.apartFrames == 0 && apart -> 1.also { m.leavingHand = leaving }
            m.apartFrames > 0 && !anyWith -> m.apartFrames + 1
            else -> 0
          }
      if (m.apartFrames < 2 && handSeen) {
        if (nowMs - m.lastHoldEvidenceMs > cfg.releaseWindowMs) m.holding = false // 오래 들고 있음 근거가 없으면 잊는다
        return
      }
      val r = records[m.key]
      if (r != null && r.resting && hypot(m.scene.x - r.scene.x, m.scene.y - r.scene.y) < diag(m.box) * 0.5f) {
        m.holding = false // 놓인 자리 그대로
        return
      }
      m.releaseStartMs = nowMs
      m.candidateId = UUID.randomUUID().toString()
      m.candidateMs = nowMs
      candidates += Candidate(m.key, m.trackId, m.label, m.box, nowMs, m.candidateId!!)
    }
    if (nowMs - m.releaseStartMs < cfg.confirmMs) return
    recordPlaced(m, nowMs)
    events += event(m, EventType.PLACED, nowMs, visible = true,
        reason = "손이 %s %dms 물건만 보임".format(if (handSeen) "멀어지고" else "사라지고", nowMs - m.releaseStartMs), eventId = m.candidateId)
    m.pH = 0.05f
    m.pR = 0.95f
    m.pG = 0f
    m.wasHeld = false
    m.lostWhileHeld = false
    m.candidateId = null
    m.holding = false
    m.holdSinceMs = 0L
    m.releaseStartMs = 0L
    m.apartFrames = 0
    m.leavingHand = -1
  }

  private fun displayState(m: Mem): State =
      when {
        m.pG >= max(m.pH, m.pR) -> State.UNCERTAIN
        m.pH >= m.pR -> if (m.wasHeld) State.HELD else State.CONTACT
        m.wasHeld -> State.PLACEMENT_PENDING
        records[m.key]?.resting == true -> State.PLACED
        else -> State.IDLE
      }

  // ---------------------------------------------------------------------------------------------
  // 관측 반영과 물건 번호 잇기 (v1 PlacementDetector와 같은 방식)

  private fun see(m: Mem, o: ObjectObs, sc: Pt, nowMs: Long, motionOk: Boolean) {
    if (m.lastSeenMs > 0 && motionOk) {
      val dt = (nowMs - m.lastSeenMs).coerceAtLeast(1) / 1000f
      val inst = hypot(sc.x - m.scene.x, sc.y - m.scene.y) / dt
      if (dt < 0.6f) {
        m.speed = if (m.speedValid) m.speed * 0.5f + inst * 0.5f else inst
        m.speedValid = true
      } else {
        m.speedValid = false
      }
    } else {
      m.speedValid = false
    }
    // 들고 다니다 안 보였던 물건이 먼 곳에 다시 나타남 → 그새 놓았을 수 있다
    if (m.wasHeld && m.lastSeenMs > 0 && nowMs - m.lastSeenMs >= cfg.movedWhileUnseenMs) {
      val moved = hypot(sc.x - m.scene.x, sc.y - m.scene.y)
      if (moved > max(diag(m.box), diag(o.box)) * cfg.movedWhileUnseenRatio) m.placedUnseen = true
    }
    val a = o.appearance
    if (a != null && m.contact <= 0.5f) {
      val prev = m.appearance
      m.appearance =
          if (prev == null) a.copyOf()
          else FloatArray(a.size) { i -> prev[i] * 0.7f + a[i] * 0.3f }.also { Appearance.normalize(it) }
    }
    m.box = o.box
    m.score = o.score
    m.scene = sc
    m.lastSeenMs = nowMs
    m.visibleNow = true
    voteClass(m, o)
    // 놓인 채 보이는 물체는 기억 목록의 위치·외형을 최신으로
    val r = records[m.key]
    if (r != null && r.resting && m.contact <= 0.5f) {
      r.scene = sc
      r.box = o.box
      m.appearance?.let { r.appearance = it.copyOf() }
    }
  }

  private fun newMem(o: ObjectObs, nowMs: Long): Mem {
    val m = Mem(nextKey++, o.trackId, o.classId, o.label)
    m.pH = cfg.priorHeld
    m.pR = 1f - cfg.priorHeld
    m.createdMs = nowMs
    m.classVotes[o.classId] = o.score
    m.classLabels[o.classId] = o.label
    mems += m
    return m
  }

  private fun voteClass(m: Mem, o: ObjectObs) {
    for (k in m.classVotes.keys.toList()) m.classVotes[k] = m.classVotes.getValue(k) * cfg.classVoteDecay
    val w = if (m.contact > 0.5f) cfg.classVoteContactWeight else 1f
    m.classVotes[o.classId] = (m.classVotes[o.classId] ?: 0f) + o.score * w
    m.classLabels[o.classId] = o.label
    val cur = m.classVotes[m.classId] ?: 0f
    val best = m.classVotes.maxByOrNull { it.value } ?: return
    if (best.key != m.classId && best.value > cur * cfg.classSwitchRatio) {
      m.classId = best.key
      m.label = m.classLabels[best.key] ?: m.label
    }
  }

  private fun reidentify(o: ObjectObs, sc: Pt, nowMs: Long, visibleTracks: Set<Int>, events: MutableList<Event>): Mem? {
    var best: PlacedRecord? = null
    var bestScore = -1f
    var bestSim = 0f
    var bestDist = 0f
    for (r in records.values) {
      if (r.classId != o.classId) continue
      if (mems.any { it.key == r.key && (it.visibleNow || it.trackId in visibleTracks) }) continue
      val dist = hypot(sc.x - r.scene.x, sc.y - r.scene.y)
      val posSim = kotlin.math.exp(-dist / (diag(r.box).coerceAtLeast(1f) * cfg.reidPositionScale))
      val elapsed = (nowMs - r.placedAtMs).coerceAtLeast(0)
      val a = o.appearance
      val ra = r.appearance
      val score: Float
      val sim: Float
      if (a != null && ra != null) {
        sim = Appearance.similarity(a, ra)
        reidLog += "#${o.trackId}→기억#${r.key} 외형 %.2f 거리 %.0f".format(sim, dist)
        if (sim < cfg.reidMinSimilarity) continue
        val w = kotlin.math.exp(-elapsed.toFloat() / cfg.reidPositionTauMs)
        score = (1 - w) * sim + w * (sim + posSim) / 2
      } else {
        if (elapsed > cfg.reidNoAppearanceMs) continue
        sim = 0f
        score = posSim
      }
      if (score >= cfg.reidThreshold && score > bestScore) {
        best = r
        bestScore = score
        bestSim = sim
        bestDist = dist
      }
    }
    val r = best ?: return null
    val olds = mems.filter { it.key == r.key }
    val justSeen = olds.any { nowMs - it.lastSeenMs < 2000 }
    olds.forEach { old ->
      mems.remove(old)
      if (byTrack[old.trackId] === old) byTrack.remove(old.trackId)
    }
    val m = Mem(r.key, o.trackId, r.classId, r.label)
    m.classVotes[r.classId] = cfg.classRecordPrior
    m.classLabels[r.classId] = r.label
    m.pH = if (r.resting) 0.05f else cfg.priorHeld
    m.pR = 1f - m.pH
    m.appearance = r.appearance?.copyOf()
    m.createdMs = nowMs
    mems += m
    if (!justSeen) events +=
        Event(
            type = EventType.REIDENTIFIED,
            key = r.key,
            trackId = o.trackId,
            classId = o.classId,
            label = o.label,
            releaseMs = r.placedAtMs,
            confirmMs = nowMs,
            box = o.box,
            handSide = null,
            visibleAtConfirm = true,
            reason = "외형 %.2f · 거리 %.0fpx · 종합 %.2f".format(bestSim, bestDist, bestScore),
            score = o.score,
            appearance = r.appearance?.copyOf(),
        )
    return m
  }

  private fun recordPlaced(m: Mem, nowMs: Long) {
    val r = records[m.key]
    if (r == null) {
      records[m.key] = PlacedRecord(m.key, m.classId, m.label, nowMs, m.scene, m.box, m.appearance?.copyOf())
    } else {
      r.classId = m.classId
      r.label = m.label
      r.placedAtMs = nowMs
      r.scene = m.scene
      r.box = m.box
      if (m.appearance != null) r.appearance = m.appearance?.copyOf()
      r.resting = true
    }
  }

  private fun handoff(o: ObjectObs, sc: Pt, nowMs: Long, hands: List<HandObs>, visibleTracks: Set<Int>): Mem? {
    val nearHand = hands.any { tipDistance(it, o.box) <= margin(o.box, cfg.releaseMarginRatio, cfg.releaseMarginPx) }

    // 1) 들고 다니다 놓친 물체: 거리 대신 외형(없으면 손 근처)으로 판단
    var carried: Mem? = null
    var carriedSim = -1f
    for (m in mems) {
      if (m.visibleNow || m.trackId in visibleTracks) continue
      val wasCarried = (m.wasHeld && m.pH >= m.pR) || m.lostWhileHeld
      if (!wasCarried || nowMs - m.lastSeenMs > cfg.carriedHandoffMs) continue
      val sameClass = m.classId == o.classId
      val a = o.appearance
      val ma = m.appearance
      val sim: Float
      if (a != null && ma != null) {
        sim = Appearance.similarity(a, ma)
        reidLog += "#${o.trackId}→들고있던 기억#${m.key} 외형 %.2f%s".format(sim, if (sameClass) "" else " (종류 다름)")
        if (sim < (if (sameClass) cfg.carriedMinSimilarity else cfg.crossClassMinSimilarity)) continue
      } else {
        if (!sameClass || !nearHand) continue
        sim = 0f
      }
      if (sim > carriedSim) {
        carried = m
        carriedSim = sim
      }
    }
    if (carried != null) {
      carried.speedValid = false
      return carried
    }

    // 2) 잠깐 끊긴 추적: 가까운 곳에 나타난 같은 종류
    var best: Mem? = null
    var bestD = Float.MAX_VALUE
    for (m in mems) {
      if (m.visibleNow || m.trackId in visibleTracks) continue
      if (m.classId != o.classId || !(m.wasHeld || m.lostWhileHeld || m.pH >= 0.3f)) continue
      if (nowMs - m.lastSeenMs > cfg.handoffMs) continue
      val d = hypot(sc.x - m.scene.x, sc.y - m.scene.y)
      val dg = max(diag(m.box), diag(o.box))
      val held = m.pH >= m.pR
      val limit = if (held && nearHand) dg * cfg.handoffHeldDistRatio else dg * cfg.handoffDistRatio
      if (d <= limit && d < bestD) {
        best = m
        bestD = d
      }
    }
    return best
  }

  /** 쥐고 있던 물건이 안 보이는데 그 무렵 근처에 같은 물건으로 보이는 새 추적이 생겼으면 합친다 (YOLO 중복 추적) */
  private fun absorbDuplicate(m: Mem, nowMs: Long): Boolean {
    if (!m.wasHeld || m.lostWhileHeld) return false
    val young =
        mems.firstOrNull { y ->
          y !== m &&
              y.visibleNow &&
              !y.wasHeld &&
              y.key !in records &&
              y.createdMs >= m.lastSeenMs - cfg.absorbWindowMs &&
              sameObject(m, y)
        } ?: return false
    mems.remove(young)
    m.trackId = young.trackId
    byTrack[young.trackId] = m
    m.box = young.box
    m.scene = young.scene
    m.lastSeenMs = young.lastSeenMs
    m.visibleNow = true
    m.speedValid = false
    if (m.appearance == null) m.appearance = young.appearance
    return true
  }

  private fun sameObject(m: Mem, y: Mem): Boolean {
    val a = m.appearance
    val b = y.appearance
    val sameClass = m.classId == y.classId
    if (a != null && b != null) {
      return Appearance.similarity(a, b) >= (if (sameClass) cfg.carriedMinSimilarity else cfg.crossClassMinSimilarity)
    }
    if (!sameClass) return false
    val d = hypot(y.scene.x - m.scene.x, y.scene.y - m.scene.y)
    return d <= max(diag(m.box), diag(y.box)) * cfg.handoffDistRatio
  }

  private fun event(m: Mem, type: EventType, nowMs: Long, visible: Boolean, reason: String, eventId: String? = null) =
      Event(
          type = type,
          key = m.key,
          trackId = m.trackId,
          classId = m.classId,
          label = m.label,
          releaseMs = if (m.candidateMs > 0) m.candidateMs else m.lastSeenMs,
          confirmMs = nowMs,
          box = m.box,
          handSide = m.handSide,
          visibleAtConfirm = visible,
          reason = reason,
          score = m.score,
          appearance = m.appearance?.copyOf(),
          eventId = eventId ?: UUID.randomUUID().toString(),
      )

  private fun margin(b: Bbox, ratio: Float, px: Float) = max(b.right - b.left, b.bottom - b.top) * ratio + px

  private val PALM = intArrayOf(0, 5, 9, 13, 17)

}
