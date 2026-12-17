package com.meta.wearable.dat.externalsampleapps.cameraaccess.upload

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EventMetaTest {
  @Test
  fun scaleBoxToHighRes() {
    // 스트림 504x896 → 고화질 1512x2016: 가로 3배, 세로 2.25배
    val box = EventMeta.scaleBox(floatArrayOf(100f, 200f, 150f, 400f), 504, 896, 1512, 2016)
    assertArrayEquals(floatArrayOf(300f, 450f, 450f, 900f), box, 1e-3f)
  }

  @Test
  fun orientationMismatchGivesNull() {
    assertNull(EventMeta.scaleBox(floatArrayOf(0f, 0f, 1f, 1f), 504, 896, 2016, 1512))
  }
}
