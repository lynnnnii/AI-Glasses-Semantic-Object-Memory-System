/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the license found in the
 * LICENSE file in the root directory of this source tree.
 */

import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.jetbrains.kotlin.android)
  alias(libs.plugins.compose.compiler)
}

val localProperties =
    Properties().apply {
      val file = rootDir.resolve("local.properties")
      if (file.exists()) {
        file.inputStream().use { load(it) }
      }
    }

/** BuildConfig 문자열 상수로 넣을 수 있게 따옴표·역슬래시를 escape 한다 */
fun buildConfigString(value: String): String =
    "\"" + value.trim().replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
  namespace = "com.meta.wearable.dat.externalsampleapps.cameraaccess"
  compileSdk = 36

  buildFeatures { buildConfig = true }

  defaultConfig {
    // 팀 테스트 앱: Meta 안경 영상 -> 공기계에서 YOLO26n (smartphone, wallet)
    applicationId = "com.aiglasses.yolotest"
    // APK 크기 줄이기: 공기계(S20 Ultra)용 arm64 + PC 에뮬레이터용 x86_64만 넣는다.
    ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    minSdk = 31
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    // Meta Wearables Device Access Toolkit Setup
    // Without Developer Mode, these values need to be set with credentials from the app registered
    // in Wearables Developer Center
    manifestPlaceholders["mwdat_application_id"] =
        localProperties.getProperty("mwdat_application_id", "")
    manifestPlaceholders["mwdat_client_token"] =
        localProperties.getProperty("mwdat_client_token", "")

    // 내려놓음 이벤트 서버 (POST /v1/events). 비워 두면 서버로 보내지 않고 키프레임 파일만 저장한다.
    // local.properties 예: event_server_url=http://192.168.0.10:8000
    buildConfigField("String", "EVENT_SERVER_URL", buildConfigString(localProperties.getProperty("event_server_url", "")))
    // 서버에 토큰을 설정한 경우만: Authorization: Bearer <토큰>
    buildConfigField("String", "EVENT_SERVER_TOKEN", buildConfigString(localProperties.getProperty("event_server_token", "")))
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

dependencies {
  implementation(libs.androidx.activity.compose)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.exifinterface)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.material.icons.extended)
  implementation(libs.androidx.material3)
  implementation(libs.kotlinx.collections.immutable)
  implementation(libs.onnxruntime.android)
  implementation(libs.mediapipe.tasks.vision)
  implementation(libs.mwdat.core)
  implementation(libs.mwdat.camera)
  implementation(libs.mwdat.mockdevice)
  testImplementation("junit:junit:4.13.2")
  androidTestImplementation(libs.androidx.ui.test.junit4)
  androidTestImplementation(libs.androidx.test.uiautomator)
  androidTestImplementation(libs.androidx.test.rules)
}
