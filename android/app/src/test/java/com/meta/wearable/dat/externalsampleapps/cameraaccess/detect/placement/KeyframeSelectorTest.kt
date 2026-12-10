package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement

import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.tracking.Bbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyframeSelectorTest {
  private val objBox = Bbox(200f, 500f, 280f, 640f)

  private fun event(releaseMs: Long) =
      PlacementDetector.Event(
          PlacementDetector.EventType.PLACED, 1, 3, 0, "smartphone", releaseMs, releaseMs + 700,
          objBox, "오른손", true, "test",
      )

  private fun frame(t: Long, visible: Boolean = true, hand: Bbox? = null, shift: Float = 0f, sharp: Float = 100f) =
      KeyframeSelector.FrameRec(
          t, ByteArray(1), 504, 896, 504f, 896f,
          if (visible) mapOf(1 to (objBox to 0.6f)) else emptyMap(),
          listOfNotNull(hand), shift, sharp,
      )

  @Test
  fun picksClearUnoccludedFrameAfterRelease() {
    val s = KeyframeSelector()
    var t = 0L
    repeat(10) { s.addFrame(frame(t)); t += 135 } // 놓기 전 (후보 아님)
    val release = t
    s.addFrame(frame(t, hand = objBox)); t += 135 // 손이 덮고 있음
    s.addFrame(frame(t, shift = 50f, sharp = 30f)); t += 135 // 고개 돌림·흐림
    val good = t
    s.addFrame(frame(t)); t += 135 // 깨끗함
    s.onPlaced(event(release), t)
    var picked: KeyframeSelector.Selection? = null
    repeat(10) {
      val (p, _) = s.addFrame(frame(t, visible = false))
      if (p.isNotEmpty()) picked = p[0]
      t += 135
    }
    assertTrue("선택돼야 함", picked != null)
    assertEquals("가리지 않고 선명한 프레임", good, picked!!.frame.timeMs)
    assertEquals("물체가 보이는 후보만", 3, picked!!.candidateCount)
  }

  @Test
  fun noVisibleCandidateGivesMiss() {
    val s = KeyframeSelector()
    s.onPlaced(event(0), 0)
    var misses = 0
    var t = 0L
    repeat(10) {
      misses += s.addFrame(frame(t, visible = false)).second.size
      t += 135
    }
    assertEquals(1, misses)
  }
}
