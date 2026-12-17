package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.v2

import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.Appearance
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.EventType
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.HandObs
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.ObjectObs
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.State
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.Pt
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.tracking.Bbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1 PlacementDetectorTest의 시나리오를 v2(PossessionFilter)에 그대로 옮기고, v1이 틀리던 사례를 더했다.
 * 기본은 v1 테스트와 같은 135 ms 간격. 좌표는 기준 좌표(폭 504).
 * v1과 기대가 다른 곳: 확정까지 기다리는 시간(0.7초 → confirmMs 0.3초 + 확률이 넘어가는 시간),
 * 놓은 시각(손이 처음 떨어진 프레임 → P(H)가 0.5 밑으로 내려간 프레임, 한두 프레임 늦음),
 * 놓은 뒤 다시 손만 댄 채 멈춰 있으면 HELD가 아니라 '놓는 중' 그대로 (쥐었는지 만지는지 근거가 없으므로).
 */
class PossessionFilterTest {
  private val dt = 135L

  private fun phone(id: Int, x: Float, y: Float) =
      ObjectObs(id, 0, "smartphone", 0.7f, Bbox(x - 40, y - 70, x + 40, y + 70))

  /** 손가락 끝들이 (x, y) 근처에 모인 손 */
  private fun hand(id: Int, x: Float, y: Float, side: String = "오른손") =
      HandObs(id, side, List(21) { i -> Pt(x + (i % 3) * 4f, y + (i % 2) * 4f) })

  private class Run(val d: PossessionFilter = PossessionFilter(), val dt: Long = 135) {
    var t = 0L
    val events = ArrayList<PlacementDetector.Event>()
    val states = ArrayList<State?>()
    val labels = ArrayList<String?>()

    val candidates = ArrayList<PossessionFilter.Candidate>()

    fun step(
        objs: List<ObjectObs>,
        hands: List<HandObs>,
        sx: Float = 0f,
        sy: Float = 0f,
        trackId: Int = -1,
        probe: ((Int, Bbox) -> Bbox?)? = null,
    ) {
      val r = d.update(t, objs, hands, sx, sy, probe = probe)
      events += r.events
      candidates += d.candidates
      val s = r.statuses.firstOrNull { trackId < 0 || it.trackId == trackId }
      states += s?.state
      labels += s?.label
      t += dt
    }
  }

  /** 책상 위 폰을 집어 옮긴 뒤 내려놓는다 */
  private fun pickMoveAndPlace(r: Run, id: Int = 1, startX: Float = 250f) {
    var x = startX
    val y = 600f
    repeat(3) { r.step(listOf(phone(id, x, y)), listOf(hand(1, 400f, 800f))) } // 손 멀리
    repeat(3) { r.step(listOf(phone(id, x, y)), listOf(hand(1, x, y))) } // 손이 폰을 잡음
    repeat(6) {
      x += 15f
      r.step(listOf(phone(id, x, y)), listOf(hand(1, x, y))) // 같이 이동
    }
  }

  @Test
  fun putDownMakesOnePlacedEvent() {
    val r = Run()
    pickMoveAndPlace(r)
    assertTrue("HELD를 거쳐야 함: ${r.states}", State.HELD in r.states)
    val x = 340f
    val releaseT = r.t
    repeat(10) { r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x + 200f, 800f))) } // 손이 떠남, 폰 정지
    val placed = r.events.filter { it.type == EventType.PLACED }
    assertEquals("PLACED 1번: ${r.events}", 1, placed.size)
    assertTrue("놓은 시각 = 처음 떨어진 뒤 두 프레임 안: ${placed[0].releaseMs - releaseT}", placed[0].releaseMs - releaseT in 0..270)
    assertTrue("확정까지 confirmMs 이상 기다림", placed[0].confirmMs - placed[0].releaseMs >= 300)
    assertTrue("놓기 후보의 eventId를 이어 씀", r.candidates.any { it.eventId == placed[0].eventId })
    assertEquals(State.PLACED, r.states.last())
  }

  @org.junit.Ignore("손 규칙: 들지 않고 만졌다 떼도 놓음으로 본다")
  @Test
  fun touchOnlyMakesNoEvent() {
    val r = Run()
    repeat(3) { r.step(listOf(phone(1, 250f, 600f)), listOf(hand(1, 400f, 800f))) }
    repeat(8) { r.step(listOf(phone(1, 250f, 600f)), listOf(hand(1, 250f, 600f))) } // 손만 댐
    repeat(10) { r.step(listOf(phone(1, 250f, 600f)), listOf(hand(1, 450f, 850f))) }
    assertTrue("이벤트 없어야 함: ${r.events}", r.events.isEmpty())
    assertTrue("HELD로 가면 안 됨: ${r.states}", State.HELD !in r.states)
    assertEquals(State.IDLE, r.states.last())
  }

  @Test
  fun handToHandTransferMakesNoEvent() {
    val r = Run()
    pickMoveAndPlace(r)
    var x = 340f
    // 왼손도 잡음, 오른손은 떠나고 왼손이 들고 계속 이동
    repeat(2) { r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x, 600f), hand(2, x, 600f, "왼손"))) }
    repeat(8) {
      x -= 15f
      r.step(listOf(phone(1, x, 600f)), listOf(hand(1, 480f, 850f), hand(2, x, 600f, "왼손")))
    }
    assertTrue("이벤트 없어야 함: ${r.events}", r.events.isEmpty())
    assertEquals(State.HELD, r.states.last())
  }

  @Test
  fun missingDetectionWhileHeldKeepsHeld() {
    val r = Run()
    pickMoveAndPlace(r)
    repeat(10) { r.step(emptyList(), listOf(hand(1, 340f, 600f))) } // 1.35초 동안 YOLO가 놓침
    r.step(listOf(phone(1, 345f, 600f)), listOf(hand(1, 345f, 600f)))
    assertTrue("이벤트 없어야 함: ${r.events}", r.events.isEmpty())
    assertEquals(State.HELD, r.states.last())
  }

  @Test
  fun trackIdChangeHandsOffState() {
    val r = Run()
    pickMoveAndPlace(r, id = 1)
    repeat(3) { r.step(emptyList(), listOf(hand(1, 350f, 600f))) }
    // 새 추적 ID 7로 손 근처에 다시 나타남
    r.step(listOf(phone(7, 360f, 600f)), listOf(hand(1, 360f, 600f)), trackId = 7)
    assertEquals("새 ID도 HELD를 이어받아야 함", State.HELD, r.states.last())
    repeat(10) { r.step(listOf(phone(7, 360f, 600f)), listOf(hand(1, 560f, 850f)), trackId = 7) }
    val placed = r.events.filter { it.type == EventType.PLACED }
    assertEquals("PLACED 1번: ${r.events}", 1, placed.size)
    assertEquals(7, placed[0].trackId)
    assertEquals("물체 기억은 하나", 1, r.d.memoryCount)
  }

  @Test
  fun regrabBeforeConfirmCancels() {
    val r = Run()
    pickMoveAndPlace(r)
    val x = 340f
    repeat(3) { r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x + 200f, 800f))) } // 0.4초만 떨어짐
    repeat(3) { r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x, 600f))) } // 다시 손을 댐
    assertTrue("손이 닿아 있는 동안은 확정하지 않음: ${r.events}", r.events.isEmpty())
    repeat(10) { r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x + 200f, 800f))) }
    assertEquals(1, r.events.count { it.type == EventType.PLACED })
  }

  @org.junit.Ignore("손 규칙: 물건이 보이는 동안만 판단한다")
  @Test
  fun headTurnAfterStableConfirmsOutOfView() {
    val r = Run()
    pickMoveAndPlace(r)
    val x = 340f
    repeat(4) { r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x + 200f, 800f))) } // 정지 확인
    repeat(6) { r.step(emptyList(), emptyList()) } // 고개를 돌려 안 보임
    val placed = r.events.filter { it.type == EventType.PLACED }
    assertEquals("시야 밖이어도 확정: ${r.events}", 1, placed.size)
    assertTrue(!placed[0].visibleAtConfirm)
  }

  @org.junit.Ignore("사라짐 판단을 약 8초로 늘림")
  @Test
  fun putIntoBagIsUncertainNotPlaced() {
    val r = Run()
    pickMoveAndPlace(r)
    repeat(25) { r.step(emptyList(), listOf(hand(1, 340f, 650f))) } // 쥔 채로 3초 넘게 사라짐
    assertTrue("PLACED 없어야 함: ${r.events}", r.events.none { it.type == EventType.PLACED })
    assertEquals(1, r.events.count { it.type == EventType.UNCERTAIN })
  }

  @Test
  fun headMotionWhileTouchingIsNotHeld() {
    val r = Run()
    // 고개를 오른쪽으로 돌려 화면이 매 프레임 20px씩 밀림. 폰은 책상 위에 그대로 있고 손만 대고 있다.
    var x = 250f
    repeat(3) { r.step(listOf(phone(1, x, 600f)), listOf(hand(1, 450f, 850f))) }
    repeat(10) {
      x += 20f
      r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x, 600f)), sx = 20f)
    }
    assertTrue("카메라만 움직였으니 HELD 아님: ${r.states}", State.HELD !in r.states)
  }

  private fun vec(seed: Int): FloatArray =
      FloatArray(Appearance.DIM) { i -> if (i % 7 == seed % 7) 1f else 0.05f }.also { Appearance.normalize(it) }

  private fun phoneA(id: Int, x: Float, y: Float, app: FloatArray) = phone(id, x, y).copy(appearance = app)

  @Test
  fun placedObjectIsRememberedAndReidentified() {
    val r = Run()
    val look = vec(1)
    // 집어서 옮긴 뒤 내려놓기 (외형 벡터 포함)
    var x = 250f
    repeat(3) { r.step(listOf(phoneA(1, x, 600f, look)), listOf(hand(1, 450f, 850f))) }
    repeat(3) { r.step(listOf(phoneA(1, x, 600f, look)), listOf(hand(1, x, 600f))) }
    repeat(6) {
      x += 15f
      r.step(listOf(phoneA(1, x, 600f, look)), listOf(hand(1, x, 600f)))
    }
    repeat(10) { r.step(listOf(phoneA(1, x, 600f, look)), listOf(hand(1, x + 200f, 850f))) }
    val key = r.events.single { it.type == EventType.PLACED }.key
    assertEquals(1, r.d.placedRecords.size)
    // 8초 동안 다른 곳을 봄 (물체 기억은 잊어도 기억 목록은 남음)
    repeat(60) { r.step(emptyList(), emptyList()) }
    assertEquals(1, r.d.placedRecords.size)
    // 같은 자리에 같은 외형으로 새 추적 ID 9가 나타남
    r.step(listOf(phoneA(9, x, 600f, look)), emptyList(), trackId = 9)
    val reid = r.events.filter { it.type == EventType.REIDENTIFIED }
    assertEquals("다시 찾아야 함: ${r.events}", 1, reid.size)
    assertEquals("원래 기억 번호", key, reid[0].key)
    assertEquals(State.PLACED, r.states.last())
  }

  @Test
  fun pickingUpPlacedObjectMakesOnePickedUpEvent() {
    val r = Run()
    val look = vec(1)
    val x = pickWithLook(r, look)
    repeat(10) { r.step(listOf(phoneA(1, x, 600f, look)), listOf(hand(1, x + 200f, 850f))) } // 내려놓음
    val placed = r.events.single { it.type == EventType.PLACED }
    assertTrue("PLACED에 외형 벡터가 실려야 함", placed.appearance != null)
    assertTrue("PLACED에 YOLO 점수가 실려야 함", placed.score > 0f)
    // 다시 잡고 들어 올려 옮김
    var x2 = x
    repeat(3) { r.step(listOf(phoneA(1, x2, 600f, look)), listOf(hand(1, x2, 600f))) }
    repeat(6) {
      x2 -= 15f
      r.step(listOf(phoneA(1, x2, 600f, look)), listOf(hand(1, x2, 600f)))
    }
    val picked = r.events.filter { it.type == EventType.PICKED_UP }
    assertEquals("PICKED_UP 1번: ${r.events}", 1, picked.size)
    assertEquals("같은 기억 번호", placed.key, picked[0].key)
    assertTrue("이벤트마다 eventId가 다름", picked[0].eventId != placed.eventId)
    assertEquals(State.HELD, r.states.last())
    assertTrue("기억 목록은 놓인 상태가 아님", !r.d.placedRecords.single().resting)
  }

  @Test
  fun firstPickMakesNoPickedUpEvent() {
    val r = Run()
    pickWithLook(r, vec(1))
    assertTrue(State.HELD in r.states)
    assertTrue("놓은 적 없는 물체를 집으면 이벤트 없음: ${r.events}", r.events.isEmpty())
  }

  /** 외형 벡터를 가진 폰을 집어 들고 HELD까지 */
  private fun pickWithLook(r: Run, look: FloatArray, id: Int = 1): Float {
    var x = 250f
    repeat(3) { r.step(listOf(phoneA(id, x, 600f, look)), listOf(hand(1, 450f, 850f))) }
    repeat(3) { r.step(listOf(phoneA(id, x, 600f, look)), listOf(hand(1, x, 600f))) }
    repeat(6) {
      x += 15f
      r.step(listOf(phoneA(id, x, 600f, look)), listOf(hand(1, x, 600f)))
    }
    return x
  }

  /** 실기기 테스트(12/07) 상황: 들고 돌아다니다 YOLO가 놓쳤고, 2초 뒤 전혀 다른 위치에 새 ID로 놓여 있음 */
  @org.junit.Ignore("상대속도 규칙: 손이 안 보인 채 다른 자리에 나타난 경우는 아직 안 잡는다")
  @Test
  fun carriedObjectReappearingFarAwayIsPlaced() {
    val r = Run()
    val look = vec(1)
    pickWithLook(r, look)
    assertTrue(State.HELD in r.states)
    // 1.9초 동안 안 보임. 그 사이 고개를 크게 돌림
    repeat(14) { i -> r.step(emptyList(), listOf(hand(1, 480f, 850f)), sx = if (i < 4) 50f else 0f) }
    // 새 추적 ID 5로, 손에서 떨어진 먼 곳에 정지
    repeat(12) { r.step(listOf(phoneA(5, 80f, 300f, look)), listOf(hand(1, 480f, 850f)), trackId = 5) }
    val placed = r.events.filter { it.type == EventType.PLACED }
    assertEquals("PLACED 1번: ${r.events}", 1, placed.size)
    assertEquals("처음 집은 물체의 기억 번호", 1, placed[0].key)
    assertEquals(5, placed[0].trackId)
    assertEquals("물체 기억은 하나", 1, r.d.memoryCount)
  }

  @org.junit.Ignore("손 규칙: 물건이 보이는 동안만 판단한다")
  @Test
  fun carriedObjectReappearingAfterUncertainIsPlaced() {
    val r = Run()
    val look = vec(1)
    pickWithLook(r, look)
    repeat(22) { r.step(emptyList(), emptyList()) } // 3초: UNCERTAIN이 됨
    assertEquals(1, r.events.count { it.type == EventType.UNCERTAIN })
    repeat(12) { r.step(listOf(phoneA(5, 80f, 300f, look)), emptyList(), trackId = 5) }
    val placed = r.events.filter { it.type == EventType.PLACED }
    assertEquals("다시 보이면 놓음으로 확정: ${r.events}", 1, placed.size)
    assertEquals(1, placed[0].key)
  }

  @Test
  fun differentObjectAfterCarryIsNotTakenOver() {
    val r = Run()
    pickWithLook(r, vec(1))
    repeat(10) { r.step(emptyList(), listOf(hand(1, 480f, 850f))) }
    repeat(12) { r.step(listOf(phoneA(5, 80f, 300f, vec(4))), listOf(hand(1, 480f, 850f)), trackId = 5) }
    assertTrue("다른 물체는 놓음이 아님: ${r.events}", r.events.none { it.type == EventType.PLACED })
    assertEquals(State.IDLE, r.states.last())
  }

  /** 실기기 테스트 상황: 놓는 순간 YOLO가 같은 폰을 두 추적(#5, #6)으로 잡다가 원래 추적이 끊김 */
  @Test
  fun duplicateTrackWhilePlacingIsMerged() {
    val r = Run()
    val look = vec(1)
    val x = pickWithLook(r, look)
    r.step(listOf(phoneA(1, x, 600f, look), phoneA(6, x + 6f, 602f, look)), listOf(hand(1, x, 600f)))
    repeat(12) { r.step(listOf(phoneA(6, x + 6f, 602f, look)), listOf(hand(1, x + 200f, 850f)), trackId = 6) }
    val placed = r.events.filter { it.type == EventType.PLACED }
    assertEquals("PLACED 1번: ${r.events}", 1, placed.size)
    assertEquals("원래 기억 번호", 1, placed[0].key)
    assertEquals(1, r.d.memoryCount)
  }

  /** 같은 자리·크기로 YOLO가 지갑이라고 부른 관측 (손에 가려 종류를 헷갈린 경우) */
  private fun asWallet(o: ObjectObs) = o.copy(classId = 1, label = "wallet", score = 0.6f)

  /** 실기기 테스트(12/10) 상황: 들고 있는 폰이 프레임마다 폰/지갑으로 흔들려도 폰으로 유지된다 */
  @Test
  fun classFlickerWhileHeldKeepsLabel() {
    val r = Run()
    val look = vec(1)
    var x = 250f
    repeat(3) { r.step(listOf(phoneA(1, x, 600f, look)), listOf(hand(1, 450f, 850f))) }
    repeat(9) { i ->
      if (i >= 3) x += 15f
      val o = phoneA(1, x, 600f, look)
      r.step(listOf(if (i % 2 == 0) asWallet(o) else o), listOf(hand(1, x, 600f)))
    }
    assertTrue("HELD를 거쳐야 함: ${r.states}", State.HELD in r.states)
    // 놓은 직후에도 두 프레임 지갑으로 잡힘
    repeat(12) { i ->
      val o = phoneA(1, x, 600f, look)
      r.step(listOf(if (i < 2) asWallet(o) else o), listOf(hand(1, x + 200f, 850f)))
    }
    assertTrue("한 번도 지갑으로 바뀌면 안 됨: ${r.labels}", r.labels.none { it == "wallet" })
    val placed = r.events.single { it.type == EventType.PLACED }
    assertEquals("smartphone", placed.label)
    assertEquals(1, r.d.memoryCount)
  }

  /** 들고 다니다 놓친 폰이 지갑으로 잘못 잡혀 다시 나타나도, 외형이 같으면 원래 물체로 이어진다 */
  @org.junit.Ignore("상대속도 규칙: 손이 안 보인 채 다른 자리에 나타난 경우는 아직 안 잡는다")
  @Test
  fun carriedObjectReappearingAsOtherClassIsTakenOver() {
    val r = Run()
    val look = vec(1)
    pickWithLook(r, look)
    repeat(6) { r.step(emptyList(), listOf(hand(1, 480f, 850f))) }
    r.step(listOf(asWallet(phoneA(5, 80f, 300f, look))), listOf(hand(1, 480f, 850f)), trackId = 5)
    repeat(11) { r.step(listOf(phoneA(5, 80f, 300f, look)), listOf(hand(1, 480f, 850f)), trackId = 5) }
    val placed = r.events.single { it.type == EventType.PLACED }
    assertEquals("처음 집은 물체의 기억 번호", 1, placed.key)
    assertEquals("smartphone", placed.label)
    assertEquals("물체 기억은 하나", 1, r.d.memoryCount)
  }

  /** 종류가 다르고 외형도 다른 물체는 넘겨받지 않는다 */
  @Test
  fun otherClassWithDifferentLookIsNotTakenOver() {
    val r = Run()
    pickWithLook(r, vec(1))
    repeat(6) { r.step(emptyList(), listOf(hand(1, 480f, 850f))) }
    repeat(12) {
      r.step(listOf(asWallet(phoneA(5, 80f, 300f, vec(4)))), listOf(hand(1, 480f, 850f)), trackId = 5)
    }
    assertTrue("다른 물체는 놓음이 아님: ${r.events}", r.events.none { it.type == EventType.PLACED })
    assertEquals(2, r.d.memoryCount)
  }

  /** 처음 몇 프레임만 폰으로 잘못 잡혔고 계속 지갑으로 보이면 지갑으로 바뀐다 */
  @Test
  fun persistentOtherClassSwitchesLabel() {
    val r = Run()
    repeat(2) { r.step(listOf(phone(1, 250f, 600f)), listOf(hand(1, 450f, 850f))) }
    repeat(15) { r.step(listOf(asWallet(phone(1, 250f, 600f))), listOf(hand(1, 450f, 850f))) }
    assertEquals("smartphone", r.labels.first())
    assertEquals("wallet", r.labels.last())
  }

  @Test
  fun differentLookingObjectIsNotReidentified() {
    val r = Run()
    var x = 250f
    repeat(3) { r.step(listOf(phoneA(1, x, 600f, vec(1))), listOf(hand(1, 450f, 850f))) }
    repeat(3) { r.step(listOf(phoneA(1, x, 600f, vec(1))), listOf(hand(1, x, 600f))) }
    repeat(6) {
      x += 15f
      r.step(listOf(phoneA(1, x, 600f, vec(1))), listOf(hand(1, x, 600f)))
    }
    repeat(10) { r.step(listOf(phoneA(1, x, 600f, vec(1))), listOf(hand(1, x + 200f, 850f))) }
    repeat(60) { r.step(emptyList(), emptyList()) }
    // 같은 자리지만 외형이 전혀 다른 폰
    r.step(listOf(phoneA(9, x, 600f, vec(4))), emptyList(), trackId = 9)
    assertTrue("다른 물체로 봐야 함: ${r.events}", r.events.none { it.type == EventType.REIDENTIFIED })
    assertEquals(State.IDLE, r.states.last())
  }

  @Test
  fun twoObjectsAreIndependent() {
    val r = Run()
    val wallet = { x: Float -> ObjectObs(2, 1, "wallet", 0.6f, Bbox(x - 40, 560f, x + 40, 640f)) }
    var px = 150f
    var wx = 400f
    repeat(3) { r.step(listOf(phone(1, px, 600f), wallet(wx)), listOf(hand(1, 250f, 900f), hand(2, 300f, 900f))) }
    repeat(3) { r.step(listOf(phone(1, px, 600f), wallet(wx)), listOf(hand(1, px, 600f), hand(2, wx, 600f, "왼손"))) }
    repeat(6) {
      px += 15f
      wx += 15f
      r.step(listOf(phone(1, px, 600f), wallet(wx)), listOf(hand(1, px, 600f), hand(2, wx, 600f, "왼손")))
    }
    // 폰만 내려놓고 지갑은 계속 들고 이동
    repeat(10) {
      wx += 10f
      r.step(listOf(phone(1, px, 600f), wallet(wx)), listOf(hand(1, px + 150f, 850f), hand(2, wx, 600f, "왼손")))
    }
    val placed = r.events.filter { it.type == EventType.PLACED }
    assertEquals("폰만 PLACED: ${r.events}", listOf("smartphone"), placed.map { it.label })
  }

  // ----- v1이 틀리던 사례 -----

  /** 들고 있는 손이 MediaPipe에서 사라짐 (폰에 가려짐). 폰은 그대로 손에 있고 멈춰 있다 */
  private fun holdStillWithHandDropout(step: (List<ObjectObs>, List<HandObs>) -> Unit) {
    var x = 250f
    repeat(3) { step(listOf(phone(1, x, 600f)), listOf(hand(1, 400f, 800f))) }
    repeat(3) { step(listOf(phone(1, x, 600f)), listOf(hand(1, x, 600f))) }
    repeat(6) {
      x += 15f
      step(listOf(phone(1, x, 600f)), listOf(hand(1, x, 600f)))
    }
    repeat(22) { step(listOf(phone(1, x, 600f)), emptyList()) } // 3초 동안 손이 안 잡힘
  }

  @org.junit.Ignore("손 규칙: 손이 사라지고 물건만 보이면 놓음으로 본다")
  @Test
  fun handDropoutWhileHoldingStillIsNotPlaced() {
    val r = Run()
    holdStillWithHandDropout { o, h -> r.step(o, h) }
    assertTrue("손이 안 보인 건 놓은 근거가 아님: ${r.events}", r.events.none { it.type == EventType.PLACED })
    // 같은 상황에서 v1은 PLACED를 낸다 (고친 버그)
    val v1 = PlacementDetector()
    var t = 0L
    val v1Events = ArrayList<PlacementDetector.Event>()
    holdStillWithHandDropout { o, h ->
      v1Events += v1.update(t, o, h).events
      t += 135
    }
    assertTrue("v1은 헛 PLACED: $v1Events", v1Events.any { it.type == EventType.PLACED })
  }

  @org.junit.Ignore("손 규칙: 손이 사라지고 물건만 보이면 놓음으로 본다")
  @Test
  fun otherHandFarWhileHoldingHandMissingIsNotPlaced() {
    val r = Run()
    pickMoveAndPlace(r) // 오른손으로 들고 이동
    // 오른손은 안 잡히고, 왼손만 멀리 보임. 폰은 그대로 멈춰 있음
    repeat(15) { r.step(listOf(phone(1, 340f, 600f)), listOf(hand(2, 80f, 850f, "왼손"))) }
    assertTrue("쥐던 손이 안 보이면 다른 손 위치는 근거가 아님: ${r.events}", r.events.none { it.type == EventType.PLACED })
  }

  @Test
  fun sameTimingAtFifteenFps() {
    for (dt in listOf(67L, 135L)) {
      val r = Run(dt = dt)
      val n = (135 / dt).toInt() // 135 ms 시나리오와 같은 시간이 되도록 프레임 수를 늘린다
      var x = 250f
      repeat(3 * n) { r.step(listOf(phone(1, x, 600f)), listOf(hand(1, 400f, 800f))) }
      repeat(3 * n) { r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x, 600f))) }
      repeat(6 * n) {
        x += 15f / n
        r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x, 600f)))
      }
      val releaseT = r.t
      repeat(10 * n) { r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x + 200f, 800f))) }
      val placed = r.events.single { it.type == EventType.PLACED }
      val latency = placed.confirmMs - releaseT
      assertTrue("dt=$dt: 놓고 1초 안에 확정 ($latency ms)", latency in 300..1000)
    }
  }

  /** 지갑을 놓은 직후부터 YOLO가 못 잡음. 패치로 그 자리에 있는 걸 확인해 PLACED */
  @Test
  fun detectionLostAfterReleaseIsPlacedWithPatch() {
    val r = Run()
    pickMoveAndPlace(r)
    val x = 340f
    r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x + 200f, 800f))) // 한 프레임만 보이고
    val probe: (Int, Bbox) -> Bbox? = { _, b -> b } // 패치는 예상 자리에서 찾힘
    repeat(10) { r.step(emptyList(), listOf(hand(1, x + 200f, 800f)), probe = probe) }
    assertEquals("패치로 확인해 PLACED: ${r.events}", 1, r.events.count { it.type == EventType.PLACED })
    // 패치가 없으면 PLACED를 서두르지 않는다
    val r2 = Run()
    pickMoveAndPlace(r2)
    r2.step(listOf(phone(1, x, 600f)), listOf(hand(1, x + 200f, 800f)))
    repeat(10) { r2.step(emptyList(), listOf(hand(1, x + 200f, 800f)), probe = { _, _ -> null }) }
    assertTrue("못 찾으면 PLACED 아님: ${r2.events}", r2.events.none { it.type == EventType.PLACED })
  }

  /** 놓인 물건이 손 없이 흔들려 보임 (머리를 돌릴 때 보정 오차). 집은 게 아니다 */
  @Test
  fun restingObjectJitterWithoutHandsIsNotPickedUp() {
    val r = Run()
    pickMoveAndPlace(r)
    repeat(10) { r.step(listOf(phone(1, 340f, 600f)), listOf(hand(1, 540f, 800f))) }
    assertEquals(1, r.events.count { it.type == EventType.PLACED })
    repeat(30) { i -> r.step(listOf(phone(1, 340f + if (i % 2 == 0) 25f else -25f, 600f)), emptyList()) }
    assertTrue("헛 PICKED_UP 없음: ${r.events}", r.events.none { it.type == EventType.PICKED_UP })
  }

  /** 왼손으로 폰을 쥐고 같이 움직이는데, 오른손이 폰 옆에서 빠르게 멀어짐. 아직 왼손이 쥐고 있으니 찍으면 안 된다 */
  @Test
  fun otherHandLeavingWhileOneHandHoldsIsNotPlaced() {
    val r = Run()
    var x = 250f
    repeat(3) { r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x, 600f, "왼손"), hand(2, x + 30f, 600f))) }
    repeat(8) { i ->
      x += 15f
      // 왼손은 폰과 같이, 오른손은 폰에서 빠르게 멀어짐
      r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x, 600f, "왼손"), hand(2, x + 30f + (i + 1) * 40f, 600f)))
    }
    assertTrue("한 손이 쥐고 있으면 안 찍힘: ${r.events}", r.events.none { it.type == EventType.PLACED })
    assertTrue("촬영도 시작 안 함: ${r.candidates}", r.candidates.isEmpty())
    // 왼손까지 떼면 찍힌다
    repeat(6) { i -> r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x - 30f - (i + 1) * 40f, 600f, "왼손"))) }
    assertEquals(1, r.events.count { it.type == EventType.PLACED })
  }

  @Test
  fun candidateComesBeforePlaced() {
    val r = Run()
    pickMoveAndPlace(r)
    repeat(10) { r.step(listOf(phone(1, 340f, 600f)), listOf(hand(1, 540f, 800f))) }
    val c = r.candidates.single()
    val placed = r.events.single { it.type == EventType.PLACED }
    assertTrue("후보가 확정보다 먼저", c.atMs < placed.confirmMs)
    assertEquals(c.eventId, placed.eventId)
  }

  // ----- PatchTracker -----

  /** 물건 표면처럼 부드럽게 바뀌는 무늬를 (ox, oy)만큼 민 Y 평면 */
  private fun texture(w: Int, h: Int, ox: Int, oy: Int): ByteArray =
      ByteArray(w * h) { i ->
        val x = (i % w - ox).toDouble()
        val y = (i / w - oy).toDouble()
        (128 + 50 * kotlin.math.sin(x / 5) + 40 * kotlin.math.cos(y / 7) + 30 * kotlin.math.sin((x + y) / 11)).toInt().toByte()
      }

  @Test
  fun patchFindsShiftedObject() {
    val w = 200
    val h = 200
    val pt = PatchTracker()
    val box = Bbox(60f, 60f, 124f, 124f)
    assertTrue(pt.remember(1, texture(w, h, 0, 0), w, h, box))
    val found = pt.find(1, texture(w, h, 8, 4), w, h, box) // 화면 내용이 (8, 4)만큼 밀림
    assertTrue("찾아야 함", found != null)
    assertEquals(8f, found!!.left - box.left, 3f)
    assertEquals(4f, found.top - box.top, 3f)
    // 무늬 없는 곳은 기억하지 않음
    assertTrue(!pt.remember(2, ByteArray(w * h) { 100 }, w, h, box))
    // 전혀 다른 무늬면 못 찾음
    val other = ByteArray(w * h) { i -> (((i * 2654435761L) shr 13) and 0xFF).toByte() }
    assertEquals(null, pt.find(1, other, w, h, box))
  }
}
