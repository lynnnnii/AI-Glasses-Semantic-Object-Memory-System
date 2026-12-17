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
  fun enrollMultipart() {
    val photo = java.io.File.createTempFile("enroll", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
    val out = java.io.ByteArrayOutputStream()
    QueryClient.writeMultipart(out, "B", listOf("cls" to "wallet", "alias" to "갈색 지갑"), listOf(photo, photo))
    photo.delete()
    val expectedPhoto = "--B\r\nContent-Disposition: form-data; name=\"photos\"; filename=\"${photo.name}\"\r\nContent-Type: image/jpeg\r\n\r\n\u0001\u0002\u0003\r\n"
    org.junit.Assert.assertEquals(
        "--B\r\nContent-Disposition: form-data; name=\"cls\"\r\n\r\nwallet\r\n" +
            "--B\r\nContent-Disposition: form-data; name=\"alias\"\r\n\r\n갈색 지갑\r\n" +
            expectedPhoto + expectedPhoto + "--B--\r\n",
        out.toByteArray().toString(Charsets.UTF_8),
    )
  }

  @Test
  fun questionsAreNotRejections() {
    for (t in listOf("내 지갑 어디 있어?", "폰 어디 뒀지", "내 폰 마지막으로 어디 놨어")) {
      assertFalse(t, QueryClient.isNotMine(t))
    }
  }
}
