plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.kotlin.serialization)
}

android {
  namespace = "com.doorking.gate.core.network"
  compileSdk {
    version = release(37) {
      minorApiLevel = 1
    }
  }

  defaultConfig {
    minSdk = 34
    consumerProguardFiles("consumer-rules.pro")
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }

  testFixtures {
    enable = true
  }

  lint {
    warningsAsErrors = true
    informational += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
  }
}

kotlin {
  jvmToolchain(21)
}

dependencies {
  api(libs.kotlinx.serialization.json)
  api(libs.okhttp)
  api(libs.retrofit)
  api(libs.retrofit.kotlinx.serialization)
  api(libs.androidx.datastore.preferences)
  api(libs.kotlinx.coroutines.android)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.okhttp.mockwebserver)
  testImplementation(libs.turbine)
}
