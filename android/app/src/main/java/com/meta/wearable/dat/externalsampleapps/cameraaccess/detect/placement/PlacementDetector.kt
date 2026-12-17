// PlacementDetector - 손과 물체의 위치·움직임으로 "물체를 내려놓았다"를 판단한다.
//
// 물체마다 상태 기계를 따로 둔다 (오른손 폰, 왼손 지갑을 각각 관리).
//
//   IDLE ─(접촉 투표)─▶ CONTACT ─(물체가 손과 함께 충분히 이동)─▶ HELD
//   HELD ─(손가락이 물체에서 떨어짐)─▶ RELEASE ─(물체 정지)─▶ PLACEMENT_PENDING
//   PLACEMENT_PENDING ─(떨어진 채 confirmMs 유지)─▶ PLACED  (이벤트)
//   RELEASE / PLACEMENT_PENDING ─(다시 접촉)─▶ HELD          (다시 집음)
//   기억 목록의 놓인 물체 ─(CONTACT → HELD)─▶ HELD           (PICKED_UP 이벤트, 서버가 "들고 다님"으로 바꿈)
//   HELD 중 오래 안 보임, 손 없이 계속 움직임 ─▶ UNCERTAIN   (가방에 넣음 등, 확정하지 않음)
//
// 논문에서 가져온 원리
//   - The Object at Hand (ISMAR 2021): 손-물체 상태 기계, 최근 프레임 투표, 짧은 접촉 무시
//   - Hand-Object Contact Prediction (BMVC 2021): 손과 물체가 함께 움직이면 쥔 것, 손만 움직이면 놓은 것.
//     움직임은 카메라(머리) 움직임을 뺀 값으로 본다. 손이 멈춰 있으면 직전 상태를 유지한다.
//   - Hand-Object Contact Transition Detection (ACCV 2026): 놓음 = "계속" 떨어져 있기 시작한 첫 프레임
//   - Online Detection of End of Take and Release (VISAPP 2025): 동작이 끝난 뒤에 확정한다
//
// 지금 앱에 맞춘 보완
//   - 탐지가 없는 프레임은 상태를 바꾸지 않는다 (손에 쥔 물체는 YOLO가 자주 놓친다)
//   - 추적 ID가 바뀌어도 상태를 넘겨받는다 (사라진 HELD 물체 근처에 같은 종류가 새로 나타나면)
//   - 시간 기준은 프레임 수가 아니라 ms (처리 속도가 바뀌어도 그대로 동작)
//   - 머리를 크게 돌린 프레임은 움직임 판단을 건너뛴다 (GMC가 평행이동만 보정하므로)
//
// 좌표는 모두 추적 기준 좌표(폭 504)를 쓴다. 안드로이드 의존이 없어 PC에서 단위 테스트를 돌릴 수 있다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement

import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.tracking.Bbox
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.max

data class Pt(val x: Float, val y: Float)

class PlacementDetector(val cfg: Config = Config()) {

  data class Config(
      /** 손가락 끝이 (박스 + 여유) 안에 들어오면 접촉. 여유 = 박스 긴 변 × ratio + px */
      val contactMarginRatio: Float = 0.15f,
      val contactMarginPx: Float = 6f,
      /** 이 여유보다 멀어져야 비접촉 (사이 구간은 직전 판정 유지 = 히스테리시스) */
      val releaseMarginRatio: Float = 0.30f,
      val releaseMarginPx: Float = 12f,
      /** 접촉 진입 투표: 최근 windowMs 안에 접촉 프레임이 min개 이상 */
      val voteWindowMs: Long = 500,
      val voteMin: Int = 2,
      /** CONTACT에서 이만큼 접촉이 없으면 원래 상태로 */
      val contactLostMs: Long = 500,
      /** CONTACT → HELD: 접촉 시작 위치에서 물체가 max(px, 박스 대각선 × ratio) 넘게 이동 (카메라 움직임 제외) */
      val heldMovePx: Float = 40f,
      val heldMoveRatio: Float = 0.5f,
      /** 물체가 멈췄다고 볼 속도 (기준 좌표 px/s) */
      val staticSpeed: Float = 60f,
      /** 머리 움직임이 한 프레임에 이보다 크면 움직임 판단을 건너뛴다 */
      val bigHeadShift: Float = 40f,
      /** RELEASE → PLACEMENT_PENDING: 정지 프레임 연속 개수 */
      val stableFrames: Int = 2,
      /** 놓은 뒤 이 시간 동안 떨어진 채 유지되면 확정 */
      val confirmMs: Long = 700,
      /** HELD 물체가 이 시간 넘게 안 보이면 UNCERTAIN (가방·주머니에 넣음 등) */
      val heldLostMs: Long = 2500,
      /** RELEASE/PENDING 물체가 이 시간 넘게 안 보이면 UNCERTAIN */
      val pendingLostMs: Long = 1500,
      /** 손이 없는데 이 시간 넘게 계속 움직이면 UNCERTAIN */
      val releaseMovingMs: Long = 1200,
      /** ID 넘겨받기: 사라진 지 이 시간 안 + 거리가 박스 대각선 × ratio 안 */
      val handoffMs: Long = 3000,
      val handoffDistRatio: Float = 1.5f,
      /** 손에 쥔 물체는 손 근처라면 이 배율까지 멀리서 다시 나타나도 넘겨받는다 */
      val handoffHeldDistRatio: Float = 3f,
      /**
       * 들고 다니다 놓친 물체: 이 시간 안에 같은 종류가 다시 나타나면 거리와 상관없이 넘겨받는다
       * (들고 돌아다니면 장면 좌표가 크게 바뀌므로). 외형이 있으면 유사도가 이 값 이상이어야 한다.
       */
      val carriedHandoffMs: Long = 5000,
      val carriedMinSimilarity: Float = 0.60f,
      /** 쥔 물체가 사라질 무렵(이 시간 안)에 근처에서 새로 생긴 같은 종류 추적은 같은 물체의 중복으로 보고 합친다 */
      val absorbWindowMs: Long = 1500,
      /** 안 보인 지 이 시간이 지난 IDLE/PLACED/UNCERTAIN 물체는 잊는다 (기억 목록은 남김) */
      val forgetMs: Long = 5000,
      /** 기억 목록 재식별: 외형 유사도 최소값과 (외형 + 위치) 종합 점수 기준 */
      val reidMinSimilarity: Float = 0.70f,
      val reidThreshold: Float = 0.80f,
      /** 위치를 믿는 시간 척도. 오래될수록 머리 움직임 보정 오차가 쌓여 위치 비중을 줄인다 */
      val reidPositionTauMs: Long = 30_000,
      /** 위치 유사도: 박스 대각선 × 이 배율만큼 떨어지면 약 0.37 */
      val reidPositionScale: Float = 3f,
      /** 외형 벡터가 없을 때는 이 시간 안 + 가까운 곳에서만 위치로 재식별 */
      val reidNoAppearanceMs: Long = 10_000,
      /**
       * 클래스 투표: YOLO가 손에 가린 폰을 지갑으로 부르는 등 프레임마다 종류가 흔들리므로 물체마다 표를 모은다.
       * 관측마다 이전 표를 decay배로 줄이고 탐지 점수만큼 더한다. 손이 닿은 프레임은 contactWeight배만 반영한다.
       */
      val classVoteDecay: Float = 0.95f,
      val classVoteContactWeight: Float = 0.3f,
      /** 다른 클래스의 표가 지금 클래스 표의 이 배수를 넘어야 종류를 바꾼다 */
      val classSwitchRatio: Float = 1.5f,
      /** 재식별로 되살린 물체는 기억 목록의 종류에 이만큼 표를 먼저 준다 */
      val classRecordPrior: Float = 3f,
      /** 종류가 다르게 잡혀도 외형이 이 값 이상이면 같은 물체로 본다 (들고 다니던 물체 넘겨받기·중복 합치기) */
      val crossClassMinSimilarity: Float = 0.93f,
  )

  enum class State { IDLE, CONTACT, HELD, RELEASE, PLACEMENT_PENDING, PLACED, UNCERTAIN }

  data class ObjectObs(
      val trackId: Int,
      val classId: Int,
      val label: String,
      val score: Float,
      val box: Bbox,
      /** YOLO 특징으로 만든 외형 벡터 (길이 1). 없으면 위치만으로 판단 */
      val appearance: FloatArray? = null,
  )

  /**
   * 기억 목록: 내려놓음이 확정된 물체. 시야에서 사라져도 지우지 않는다 (OSNOM의 Keep).
   * 다시 보이면 외형 + 위치로 같은 물체인지 확인해 원래 번호를 이어 붙인다 (OSNOM의 Match).
   */
  class PlacedRecord(
      val key: Int,
      var classId: Int,
      var label: String,
      var placedAtMs: Long,
      var scene: Pt,
      var box: Bbox,
      var appearance: FloatArray?,
      /** 놓인 채 그대로인지 (다시 집으면 false) */
      var resting: Boolean = true,
  )

  /** 손 하나. landmarks는 MediaPipe 21점 (기준 좌표) */
  data class HandObs(val id: Int, val side: String, val landmarks: List<Pt>)

  data class ObjectStatus(
      /** 물체 기억 번호 (추적 ID가 바뀌어도 유지) */
      val key: Int,
      val trackId: Int,
      val label: String,
      val state: State,
      /** 기억 목록에 있는 물체면 놓은 시각 */
      val placedAtMs: Long? = null,
  )

  /**
   * PLACED: 놓음 확정. PICKED_UP: 기억 목록에 놓여 있던 물체를 다시 집음.
   * UNCERTAIN: 놓았는지 알 수 없음 (가방에 넣음 등). REIDENTIFIED: 기억 목록의 물체를 그 자리에서 다시 봄.
   */
  enum class EventType { PLACED, PICKED_UP, UNCERTAIN, REIDENTIFIED }

  data class Event(
      val type: EventType,
      val key: Int,
      val trackId: Int,
      val classId: Int,
      val label: String,
      /** 손이 계속 떨어져 있기 시작한 시각 = 놓은 시각 */
      val releaseMs: Long,
      /** 확정한 시각 */
      val confirmMs: Long,
      /** 마지막으로 본 박스 (기준 좌표) */
      val box: Bbox,
      /** 마지막으로 쥐고 있던 손 */
      val handSide: String?,
      /** 확정 순간 물체가 화면에 보였는지 (놓고 바로 고개를 돌리면 false) */
      val visibleAtConfirm: Boolean,
      val reason: String,
      /** 마지막으로 본 박스의 YOLO 탐지 점수 (0~1) */
      val score: Float = 0f,
      /** 물체 외형 벡터 (기억 목록에 들고 있는 것과 같음). 없으면 null */
      val appearance: FloatArray? = null,
      /** 서버 중복 저장 방지용 ID. 이벤트마다 한 번 만들고, 다시 보낼 때도 같은 값을 쓴다 */
      val eventId: String = UUID.randomUUID().toString(),
  )

  data class Result(val statuses: List<ObjectStatus>, val events: List<Event>)

  private class Mem(val key: Int, var trackId: Int, var classId: Int, var label: String) {
    var state = State.IDLE
    /** CONTACT가 끝나면 돌아갈 상태 (IDLE 또는 PLACED) */
    var restState = State.IDLE
    var box = Bbox(0f, 0f, 0f, 0f)
    var score = 0f
    /** 장면 좌표(카메라 움직임을 뺀 좌표)의 중심 */
    var scene = Pt(0f, 0f)
    var lastSeenMs = 0L
    var visibleNow = false
    var speed = 0f
    var speedValid = false
    var contact = false
    val contactHist = ArrayDeque<Pair<Long, Boolean>>()
    var lastContactMs = 0L
    var contactStartScene = Pt(0f, 0f)
    var releaseMs = 0L
    var stableCount = 0
    var movingSinceMs = 0L
    var handSide: String? = null
    /** 손이 닿지 않은 프레임에서만 갱신한 외형 벡터 (손이 가리면 손 특징이 섞이므로) */
    var appearance: FloatArray? = null
    var createdMs = 0L
    /** 쥔 채로 사라져 UNCERTAIN이 됨 (다시 나타나면 HELD로 되돌린다) */
    var lostWhileHeld = false
    /** 클래스별 누적 표와 이름 (classId/label은 표가 가장 많은 쪽) */
    val classVotes = HashMap<Int, Float>()
    val classLabels = HashMap<Int, String>()
  }

  private val mems = ArrayList<Mem>()
  private val records = LinkedHashMap<Int, PlacedRecord>()

  /** 이번 프레임에 재식별을 시도한 후보들의 유사도 (기준값 조정용 로그) */
  val reidLog = ArrayList<String>()

  /** 기억 목록 (놓은 순서) */
  val placedRecords: List<PlacedRecord>
    get() = records.values.toList()
  private val byTrack = HashMap<Int, Mem>()
  private var nextKey = 1
  private var camX = 0f
  private var camY = 0f

  fun reset() {
    mems.clear()
    byTrack.clear()
    records.clear()
    camX = 0f
    camY = 0f
  }

  /**
   * 한 프레임 갱신.
   * [shiftX]/[shiftY]: 이전 프레임 → 이번 프레임으로 화면 내용이 밀린 양 (GMC, 기준 좌표).
   */
  fun update(
      nowMs: Long,
      objects: List<ObjectObs>,
      hands: List<HandObs>,
      shiftX: Float = 0f,
      shiftY: Float = 0f,
  ): Result {
    camX += shiftX
    camY += shiftY
    val motionOk = hypot(shiftX, shiftY) <= cfg.bigHeadShift
    reidLog.clear()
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
      observe(mem, o, sc, nowMs, hands, motionOk, events)
      statuses += ObjectStatus(mem.key, o.trackId, mem.label, mem.state, records[mem.key]?.placedAtMs)
    }

    for (m in mems.filter { !it.visibleNow }) {
      if (m in mems && !absorbDuplicate(m, nowMs)) unseen(m, nowMs, events)
    }

    val forget =
        mems.filter {
          !it.visibleNow &&
              it.state in FORGETTABLE &&
              nowMs - it.lastSeenMs > cfg.forgetMs
        }
    for (m in forget) {
      mems.remove(m)
      if (byTrack[m.trackId] === m) byTrack.remove(m.trackId)
    }
    return Result(statuses, events)
  }

  /** 지금 기억 중인 물체 수 (테스트·로그용) */
  val memoryCount: Int
    get() = mems.size

  // ---------------------------------------------------------------------------------------------

  private fun newMem(o: ObjectObs, nowMs: Long): Mem {
    val m = Mem(nextKey++, o.trackId, o.classId, o.label)
    m.createdMs = nowMs
    m.classVotes[o.classId] = o.score
    m.classLabels[o.classId] = o.label
    mems += m
    return m
  }

  /** 이번 관측을 클래스 표에 더하고, 다른 클래스가 충분히 앞서면 종류를 바꾼다 */
  private fun voteClass(m: Mem, o: ObjectObs) {
    for (k in m.classVotes.keys.toList()) m.classVotes[k] = m.classVotes.getValue(k) * cfg.classVoteDecay
    val w = if (m.contact) cfg.classVoteContactWeight else 1f
    m.classVotes[o.classId] = (m.classVotes[o.classId] ?: 0f) + o.score * w
    m.classLabels[o.classId] = o.label
    val cur = m.classVotes[m.classId] ?: 0f
    val best = m.classVotes.maxByOrNull { it.value } ?: return
    if (best.key != m.classId && best.value > cur * cfg.classSwitchRatio) {
      m.classId = best.key
      m.label = m.classLabels[best.key] ?: m.label
    }
  }

  /**
   * 기억 목록에서 같은 물체를 찾는다. 점수 = (1 - w)·외형 + w·(외형과 위치의 평균), w = 최근일수록 큼.
   * 찾으면 원래 기억 번호로 "놓음" 상태의 물체를 다시 만든다.
   */
  private fun reidentify(
      o: ObjectObs,
      sc: Pt,
      nowMs: Long,
      visibleTracks: Set<Int>,
      events: MutableList<Event>,
  ): Mem? {
    var best: PlacedRecord? = null
    var bestScore = -1f
    var bestSim = 0f
    var bestDist = 0f
    for (r in records.values) {
      if (r.classId != o.classId) continue
      // 이미 화면에 보이는 물체의 기록은 건너뛴다
      if (mems.any { it.key == r.key && (it.visibleNow || it.trackId in visibleTracks) }) continue
      val dist = hypot(sc.x - r.scene.x, sc.y - r.scene.y)
      val oa = o.appearance
      val rap = r.appearance
      if (oa != null && rap != null) {
        reidLog += "#${o.trackId}→기억#${r.key} 외형 %.2f 거리 %.0f".format(Appearance.similarity(oa, rap), dist)
      }
      val posSim = kotlin.math.exp(-dist / (diag(r.box).coerceAtLeast(1f) * cfg.reidPositionScale))
      val elapsed = (nowMs - r.placedAtMs).coerceAtLeast(0)
      val a = o.appearance
      val ra = r.appearance
      val score: Float
      val sim: Float
      if (a != null && ra != null) {
        sim = Appearance.similarity(a, ra)
        if (sim < cfg.reidMinSimilarity) continue
        val w = kotlin.math.exp(-elapsed.toFloat() / cfg.reidPositionTauMs)
        score = (1 - w) * sim + w * (sim + posSim) / 2
      } else {
        // 외형 벡터가 없으면 최근에 놓은 가까운 물체만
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
    // 같은 번호의 오래된(안 보이는) 기억이 남아 있으면 바꿔 끼운다.
    // 방금까지 보이던 물체의 추적 ID만 바뀐 경우(2초 안)는 이벤트 없이 조용히 잇는다.
    val olds = mems.filter { it.key == r.key }
    val justSeen = olds.any { nowMs - it.lastSeenMs < 2000 }
    olds.forEach { old ->
      mems.remove(old)
      if (byTrack[old.trackId] === old) byTrack.remove(old.trackId)
    }
    val m = Mem(r.key, o.trackId, r.classId, r.label)
    m.classVotes[r.classId] = cfg.classRecordPrior
    m.classLabels[r.classId] = r.label
    m.state = if (r.resting) State.PLACED else State.IDLE
    m.restState = m.state
    m.appearance = r.appearance?.copyOf()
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

  /** 놓음 확정 시 기억 목록에 넣거나 갱신 */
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

  /**
   * 새 추적 ID가 이전에 사라진 물체와 같은 물체인지 찾는다.
   * 손에 쥐고 있던(HELD 등) 같은 종류의 물체가 최근에 사라졌고, 가까운 곳(쥔 물체면 손 근처)에 나타나면 같은 물체로 본다.
   */
  private fun handoff(
      o: ObjectObs,
      sc: Pt,
      nowMs: Long,
      hands: List<HandObs>,
      visibleTracks: Set<Int>,
  ): Mem? {
    val nearHand = hands.any { tipDistance(it, o.box) <= margin(o.box, cfg.releaseMarginRatio, cfg.releaseMarginPx) }

    // 1) 들고 다니다 놓친 물체: 거리 대신 외형(없으면 손 근처)으로 판단
    var carried: Mem? = null
    var carriedSim = -1f
    for (m in mems) {
      if (m.visibleNow || m.trackId in visibleTracks) continue
      val wasCarried = m.state == State.HELD || (m.state == State.UNCERTAIN && m.lostWhileHeld)
      if (!wasCarried || nowMs - m.lastSeenMs > cfg.carriedHandoffMs) continue
      // 손에 든 물체는 종류가 흔들리기 쉬워, 종류가 달라도 외형이 아주 비슷하면 같은 물체로 본다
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
      if (carried.state == State.UNCERTAIN) enter(carried, State.HELD)
      carried.lostWhileHeld = false
      carried.speedValid = false
      return carried
    }

    // 2) 잠깐 끊긴 추적: 가까운 곳에 나타난 같은 종류
    var best: Mem? = null
    var bestD = Float.MAX_VALUE
    for (m in mems) {
      if (m.visibleNow || m.trackId in visibleTracks) continue
      if (m.classId != o.classId || m.state !in HANDOFF_STATES) continue
      if (nowMs - m.lastSeenMs > cfg.handoffMs) continue
      val d = hypot(sc.x - m.scene.x, sc.y - m.scene.y)
      val diag = max(diag(m.box), diag(o.box))
      val held = m.state == State.HELD || m.state == State.CONTACT
      val limit = if (held && nearHand) diag * cfg.handoffHeldDistRatio else diag * cfg.handoffDistRatio
      if (d <= limit && d < bestD) {
        best = m
        bestD = d
      }
    }
    return best
  }

  private fun observe(
      m: Mem,
      o: ObjectObs,
      sc: Pt,
      nowMs: Long,
      hands: List<HandObs>,
      motionOk: Boolean,
      events: MutableList<Event>,
  ) {
    // 움직임 (카메라 움직임을 뺀 장면 좌표 기준)
    if (m.lastSeenMs > 0 && motionOk) {
      val dt = (nowMs - m.lastSeenMs).coerceAtLeast(1) / 1000f
      val inst = hypot(sc.x - m.scene.x, sc.y - m.scene.y) / dt
      // 오래 안 보였다 다시 나타난 경우는 속도로 보지 않는다
      if (dt < 0.6f) {
        m.speed = if (m.speedValid) m.speed * 0.5f + inst * 0.5f else inst
        m.speedValid = true
      } else {
        m.speedValid = false
      }
    } else if (!motionOk) {
      m.speedValid = false
    }

    // 접촉 (손가락 끝·손바닥이 박스 근처에 있는지, 히스테리시스)
    var nearest = Float.MAX_VALUE
    var nearestSide: String? = null
    for (h in hands) {
      val d = tipDistance(h, o.box)
      if (d < nearest) {
        nearest = d
        nearestSide = h.side
      }
    }
    val enter = margin(o.box, cfg.contactMarginRatio, cfg.contactMarginPx)
    val exit = margin(o.box, cfg.releaseMarginRatio, cfg.releaseMarginPx)
    val movingNow = m.speedValid && m.speed > cfg.staticSpeed
    m.contact =
        when {
          nearest <= enter -> true
          // 손이 하나도 안 잡혔는데 물체가 움직이는 중: 손이 화면 밖·가림 상태로 들고 있는 것으로 보고 유지
          hands.isEmpty() && movingNow -> m.contact
          nearest > exit -> false
          else -> m.contact
        }
    if (m.contact) {
      m.lastContactMs = nowMs
      m.handSide = nearestSide
    }
    m.contactHist.addLast(nowMs to m.contact)
    while (m.contactHist.isNotEmpty() && nowMs - m.contactHist.first().first > cfg.voteWindowMs) {
      m.contactHist.removeFirst()
    }
    val votes = m.contactHist.count { it.second }

    // 외형: 손이 닿지 않은 프레임에서만 천천히 갱신
    val a = o.appearance
    if (a != null && !m.contact) {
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

    when (m.state) {
      State.IDLE, State.PLACED, State.UNCERTAIN -> {
        // 놓인 채 보이는 물체는 기억 목록의 위치·외형을 최신으로
        if (m.state == State.PLACED && !m.contact) {
          records[m.key]?.let { r ->
            r.scene = sc
            r.box = o.box
            m.appearance?.let { r.appearance = it.copyOf() }
          }
        }
        if (votes >= cfg.voteMin) {
          m.restState = if (m.state == State.PLACED) State.PLACED else State.IDLE
          enter(m, State.CONTACT)
          m.contactStartScene = sc
        }
      }
      State.CONTACT -> {
        val moved = hypot(sc.x - m.contactStartScene.x, sc.y - m.contactStartScene.y)
        if (moved > max(cfg.heldMovePx, diag(o.box) * cfg.heldMoveRatio)) {
          enter(m, State.HELD)
          val r = records[m.key]
          if (r != null && r.resting) {
            r.resting = false // 놓아둔 물체를 다시 집음
            events += event(m, EventType.PICKED_UP, nowMs, visible = true, reason = "놓아둔 물체를 다시 집음")
          }
        } else if (!m.contact && nowMs - m.lastContactMs > cfg.contactLostMs) {
          enter(m, m.restState)
        }
      }
      State.HELD -> {
        if (!m.contact) {
          enter(m, State.RELEASE)
          m.releaseMs = nowMs
          m.stableCount = 0
          m.movingSinceMs = nowMs
          checkStable(m, nowMs, events)
        }
      }
      State.RELEASE -> {
        if (m.contact) {
          enter(m, State.HELD)
        } else {
          checkStable(m, nowMs, events)
        }
      }
      State.PLACEMENT_PENDING -> {
        if (m.contact) {
          enter(m, State.HELD)
        } else if (m.speedValid && m.speed > cfg.staticSpeed * 1.5f) {
          // 다시 움직이기 시작함 (다른 손이 옮기는 등)
          enter(m, State.RELEASE)
          m.stableCount = 0
          m.movingSinceMs = nowMs
        } else if (nowMs - m.releaseMs >= cfg.confirmMs) {
          enter(m, State.PLACED)
          recordPlaced(m, nowMs)
          events += event(m, EventType.PLACED, nowMs, visible = true, reason = "떨어진 채 정지 유지")
        }
      }
    }
  }

  /** RELEASE 상태에서 물체가 멈췄는지 본다 */
  private fun checkStable(m: Mem, nowMs: Long, events: MutableList<Event>) {
    if (!m.speedValid) return // 머리를 크게 돌린 프레임 등: 판단 보류
    if (m.speed < cfg.staticSpeed) {
      m.stableCount++
      if (m.stableCount >= cfg.stableFrames) enter(m, State.PLACEMENT_PENDING)
    } else {
      m.stableCount = 0
      if (nowMs - m.movingSinceMs > cfg.releaseMovingMs) {
        enter(m, State.UNCERTAIN)
        events += event(m, EventType.UNCERTAIN, nowMs, visible = true, reason = "손 없이 계속 움직임")
      }
    }
  }

  /** 이번 프레임에 안 보인 물체. 탐지가 없다는 이유만으로 놓았다고 보지 않는다. */
  private fun unseen(m: Mem, nowMs: Long, events: MutableList<Event>) {
    val gone = nowMs - m.lastSeenMs
    m.speedValid = false
    when (m.state) {
      State.HELD ->
          if (gone > cfg.heldLostMs) {
            enter(m, State.UNCERTAIN)
            m.lostWhileHeld = true
            events += event(m, EventType.UNCERTAIN, nowMs, visible = false, reason = "쥔 채로 사라짐 (가방·주머니 등)")
          }
      State.CONTACT -> if (gone > cfg.contactLostMs * 2) enter(m, m.restState)
      State.RELEASE ->
          if (gone > cfg.pendingLostMs) {
            enter(m, State.UNCERTAIN)
            events += event(m, EventType.UNCERTAIN, nowMs, visible = false, reason = "놓은 뒤 정지 확인 전에 사라짐")
          }
      State.PLACEMENT_PENDING ->
          if (nowMs - m.releaseMs >= cfg.confirmMs) {
            // 놓고 정지까지 확인한 뒤 고개를 돌린 경우: 확정
            enter(m, State.PLACED)
            recordPlaced(m, nowMs)
            events += event(m, EventType.PLACED, nowMs, visible = false, reason = "정지 확인 후 시야 밖")
          } else if (gone > cfg.pendingLostMs) {
            enter(m, State.UNCERTAIN)
            events += event(m, EventType.UNCERTAIN, nowMs, visible = false, reason = "확정 전에 사라짐")
          }
      else -> Unit
    }
  }

  /**
   * 쥐고 있던(또는 막 놓은) 물체가 이번 프레임에 안 보이는데, 그 무렵 근처에 같은 종류의 새 추적이 생겨 보이고 있으면
   * YOLO가 같은 물체를 두 번 잡다가 원래 추적만 끊긴 것으로 보고 합친다. 합쳤으면 true.
   */
  private fun absorbDuplicate(m: Mem, nowMs: Long): Boolean {
    if (m.state != State.HELD && m.state != State.RELEASE && m.state != State.PLACEMENT_PENDING) return false
    val young =
        mems.firstOrNull { y ->
          y !== m &&
              y.visibleNow &&
              (y.state == State.IDLE || y.state == State.CONTACT) &&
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
    // 종류가 다르게 잡힌 추적은 외형이 아주 비슷할 때만 같은 물체로 본다
    val sameClass = m.classId == y.classId
    if (a != null && b != null) {
      return Appearance.similarity(a, b) >= (if (sameClass) cfg.carriedMinSimilarity else cfg.crossClassMinSimilarity)
    }
    if (!sameClass) return false
    val d = hypot(y.scene.x - m.scene.x, y.scene.y - m.scene.y)
    return d <= max(diag(m.box), diag(y.box)) * cfg.handoffDistRatio
  }

  private fun enter(m: Mem, s: State) {
    if (s != State.UNCERTAIN) m.lostWhileHeld = false
    m.state = s
    if (s != State.CONTACT && s != State.HELD) m.contactHist.clear()
  }

  private fun event(m: Mem, type: EventType, nowMs: Long, visible: Boolean, reason: String) =
      Event(
          type = type,
          key = m.key,
          trackId = m.trackId,
          classId = m.classId,
          label = m.label,
          releaseMs = if (m.releaseMs > 0) m.releaseMs else m.lastSeenMs,
          confirmMs = nowMs,
          box = m.box,
          handSide = m.handSide,
          visibleAtConfirm = visible,
          reason = reason,
          score = m.score,
          appearance = m.appearance?.copyOf(),
      )

  companion object {
    /** 엄지·검지·중지·약지·새끼 끝 + 손바닥 중심에 쓰는 점들 */
    private val TIPS = intArrayOf(4, 8, 12, 16, 20)
    private val PALM = intArrayOf(0, 5, 9, 13, 17)
    private val HANDOFF_STATES =
        setOf(State.CONTACT, State.HELD, State.RELEASE, State.PLACEMENT_PENDING, State.UNCERTAIN)
    private val FORGETTABLE = setOf(State.IDLE, State.PLACED, State.UNCERTAIN, State.CONTACT)

    fun cx(b: Bbox) = (b.left + b.right) / 2
    fun cy(b: Bbox) = (b.top + b.bottom) / 2
    fun diag(b: Bbox) = hypot(b.right - b.left, b.bottom - b.top)

    private fun margin(b: Bbox, ratio: Float, px: Float) =
        max(b.right - b.left, b.bottom - b.top) * ratio + px

    /** 점과 박스 사이 거리 (안에 있으면 0) */
    fun pointBoxDistance(p: Pt, b: Bbox): Float {
      val dx = max(max(b.left - p.x, 0f), p.x - b.right)
      val dy = max(max(b.top - p.y, 0f), p.y - b.bottom)
      return hypot(dx, dy)
    }

    /** 손가락 끝 5개와 손바닥 중심 중 박스에 가장 가까운 거리 */
    fun tipDistance(h: HandObs, b: Bbox): Float {
      val lm = h.landmarks
      if (lm.size < 21) return Float.MAX_VALUE
      var best = Float.MAX_VALUE
      for (i in TIPS) best = minOf(best, pointBoxDistance(lm[i], b))
      val palm = Pt(PALM.map { lm[it].x }.average().toFloat(), PALM.map { lm[it].y }.average().toFloat())
      return minOf(best, pointBoxDistance(palm, b))
    }
  }
}
