package com.meta.wearable.dat.externalsampleapps.cameraaccess.upload

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueryClientTest {
  @Test
  fun notMinePhrases() {
    for (t in listOf("어 시발 이거 내거 아닌데?", "이거 내 꺼 아니야", "내 것이 아니잖아", "다른 거 보여줘", "딴 거", "아닌데")) {
      assertTrue(t, QueryClient.isNotMine(t))
    }
  }

  @Test
  fun questionsAreNotRejections() {
    for (t in listOf("내 지갑 어디 있어?", "폰 어디 뒀지", "내 폰 마지막으로 어디 놨어")) {
      assertFalse(t, QueryClient.isNotMine(t))
    }
  }
}
