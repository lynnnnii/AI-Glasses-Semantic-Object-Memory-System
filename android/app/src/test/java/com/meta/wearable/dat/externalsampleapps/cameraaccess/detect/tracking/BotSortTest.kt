package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BotSortTest {
  private fun box(cx: Float, cy: Float, w: Float = 100f, h: Float = 180f) =
      Bbox(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)

  private fun run(frames: Int, score: (Int) -> Float, pos: (Int) -> Pair<Float, Float>, skip: Set<Int> = emptySet()): List<List<Int>> {
    val t = BotSort()
    val out = ArrayList<List<Int>>()
    // 실제 앱처럼 스트림 시작 후 빈 프레임 몇 개가 먼저 지나간다
    repeat(3) { t.update(emptyList(), 0L) }
    for (f in 0 until frames) {
      val inputs =
          if (f in skip) emptyList()
          else {
            val (x, y) = pos(f)
            listOf(BotSort.Input(box(x, y), score(f), 0))
          }
      val tracks = t.update(inputs, f * 140L)
      out += tracks.map { it.id }
      println("frame $f -> ${tracks.map { "#${it.id} ${it.state}" }}")
    }
    return out
  }

  @Test
  fun stationaryHighScore() {
    val r = run(10, { 0.8f }, { 250f to 450f })
    assertTrue("확정돼야 함: $r", r.drop(2).all { it == listOf(1) })
  }

  @Test
  fun movingHighScore() {
    val r = run(15, { 0.7f }, { f -> (150f + f * 15f) to 450f })
    assertTrue("계속 같은 ID: $r", r.drop(2).all { it == listOf(1) })
  }

  @Test
  fun lowScoreHeldPhone() {
    // 손에 쥔 휴대폰처럼 0.3~0.5 사이로 흔들리는 점수
    val r = run(15, { f -> if (f % 3 == 0) 0.5f else 0.3f }, { 250f to 450f })
    println(r)
    assertTrue("한 번은 확정돼야 함: $r", r.any { it.isNotEmpty() })
  }

  @Test
  fun occludedThenBack() {
    val r = run(20, { 0.7f }, { 250f to 450f }, skip = (6..10).toSet())
    assertEquals(listOf(1), r.last())
  }
}
