package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement

import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.EventType
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.HandObs
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.ObjectObs
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector.State
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.tracking.Bbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 7.4 fps 앱과 같은 프레임 간격(135 ms)으로 상황을 흉내 낸다. 좌표는 기준 좌표(폭 504). */
class PlacementDetectorTest {
  private val dt = 135L

  private fun phone(id: Int, x: Float, y: Float) =
      ObjectObs(id, 0, "smartphone", 0.7f, Bbox(x - 40, y - 70, x + 40, y + 70))

  /** 손가락 끝들이 (x, y) 근처에 모인 손 */
  private fun hand(id: Int, x: Float, y: Float, side: String = "오른손") =
      HandObs(id, side, List(21) { i -> Pt(x + (i % 3) * 4f, y + (i % 2) * 4f) })

  private class Run(val d: PlacementDetector = PlacementDetector()) {
    var t = 0L
    val events = ArrayList<PlacementDetector.Event>()
    val states = ArrayList<State?>()
    val labels = ArrayList<String?>()

    fun step(objs: List<ObjectObs>, hands: List<HandObs>, sx: Float = 0f, sy: Float = 0f, trackId: Int = -1) {
      val r = d.update(t, objs, hands, sx, sy)
      events += r.events
      val s = r.statuses.firstOrNull { trackId < 0 || it.trackId == trackId }
      states += s?.state
      labels += s?.label
      t += 135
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
    assertEquals("놓은 시각 = 처음 떨어진 프레임", releaseT, placed[0].releaseMs)
    assertTrue("확정까지 0.7초 이상 기다림", placed[0].confirmMs - placed[0].releaseMs >= 700)
    assertEquals(State.PLACED, r.states.last())
  }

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
    repeat(3) { r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x, 600f))) } // 다시 잡음
    assertTrue("확정 전이라 이벤트 없음: ${r.events}", r.events.isEmpty())
    assertEquals(State.HELD, r.states.last())
    repeat(10) { r.step(listOf(phone(1, x, 600f)), listOf(hand(1, x + 200f, 800f))) }
    assertEquals(1, r.events.count { it.type == EventType.PLACED })
  }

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
  fun appearancePoolAveragesInsideBox() {
    // P3 채널 0만 (x, y) 칸 값 = x, 나머지 0
    val p3 = FloatArray(Appearance.P3_C * 80 * 80)
    for (y in 0 until 80) for (xx in 0 until 80) p3[y * 80 + xx] = xx.toFloat()
    val v = Appearance.pool(p3, Appearance.P3_C, 80, 80, 8f, 80f, 80f, 160f, 160f) // 칸 10~19
    assertEquals(14.5f, v[0], 1e-4f)
    assertEquals(0f, v[1], 1e-6f)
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
}
