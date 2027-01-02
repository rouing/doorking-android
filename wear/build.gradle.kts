import com.github.triplet.gradle.androidpublisher.ReleaseStatus
import com.github.triplet.gradle.androidpublisher.ResolutionStrategy
import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.play.publisher)
}

// Apply Firebase Google Services & Crashlytics plugins only when gitignored google-services.json
// is present locally so public GitHub builds succeed without Firebase credentials.
if (file("google-services.json").exists()) {
  apply(plugin = "com.google.gms.google-services")
  apply(plugin = "com.google.firebase.crashlytics")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
  if (keystorePropsFile.exists()) {
    keystorePropsFile.inputStream().use { load(it) }
  }
}

android {
  namespace = "com.doorking.gate.wear"
  compileSdk {
    version = release(37) {
      minorApiLevel = 1
    }
  }

  defaultConfig {
    applicationId = "com.doorking.gate"
    minSdk = 34
    targetSdk = 37
    versionCode = 100056
    versionName = "1.0.69"
  }

  signingConfigs {
    if (keystorePropsFile.exists() && keystoreProps.getProperty("storeFile") != null) {
      create("release") {
        storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
        storePassword = keystoreProps.getProperty("storePassword")
        keyAlias = keystoreProps.getProperty("keyAlias")
        keyPassword = keystoreProps.getProperty("keyPassword")
      }
    }
  }

  buildTypes {
    release {
      optimization {
        enable = true
      }
      ndk {
        debugSymbolLevel = "SYMBOL_TABLE"
      }
      signingConfigs.findByName("release")?.let { signingConfig = it }
    }
    debug {
      isMinifyEnabled = false
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }

  buildFeatures {
    compose = true
    aidl = false
    buildConfig = true
    shaders = false
  }

  packaging {
    resources {
      excludes += listOf(
        "/META-INF/{AL2.0,LGPL2.1}",
        "/DebugProbesKt.bin",
        "/META-INF/androidx/**/LICENSE.txt",
        "/kotlin/**/*.kotlin_builtins",
        "/*.proto"
      )
    }
  }

  testOptions {
    unitTests.isReturnDefaultValues = true
  }

  lint {
    warningsAsErrors = true
    informational += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
  }
}

play {
  val credsPath = keystoreProps.getProperty("playServiceAccountCredentials")?.trim()
    ?: System.getenv("PLAY_SERVICE_ACCOUNT_CREDENTIALS")?.trim()
  if (!credsPath.isNullOrBlank()) {
    serviceAccountCredentials.set(file(credsPath))
  }
  track.set((findProperty("playWearTrack") as? String)?.trim()?.ifBlank { null } ?: "wear:internal")
  fromTrack.set("wear:internal")
  promoteTrack.set("wear:alpha")
  defaultToAppBundles.set(true)
  releaseStatus.set(ReleaseStatus.COMPLETED)
  resolutionStrategy.set(ResolutionStrategy.AUTO)
}

kotlin {
  jvmToolchain(21)
}

dependencies {
  implementation(project(":core-network"))

  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)

  // Core Android & Lifecycle
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.profileinstaller)
  implementation(libs.androidx.work.runtime.ktx)

  // Compose & Icons
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material.icons.extended)

  // Navigation 3
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.navigation3.ui)

  // Wear Compose Material 3 & Navigation 3
  implementation(libs.androidx.wear.compose.material3)
  implementation(libs.androidx.wear.compose.foundation)
  implementation(libs.androidx.wear.compose.navigation3)
  debugImplementation(libs.androidx.wear.compose.ui.tooling)

  // Wear OS Glance Widgets & Remote Compose
  implementation(libs.androidx.glance.wear)
  implementation(libs.androidx.glance.wear.core)
  debugImplementation(libs.androidx.glance.wear.tooling.preview)
  implementation(libs.androidx.compose.remote.creation.compose)
  implementation(libs.androidx.compose.remote.creation)
  implementation(libs.androidx.compose.remote.core)
  debugImplementation(libs.androidx.compose.remote.tooling.preview)
  implementation(libs.androidx.wear.compose.remote.material3)

  // Wear OS Data Layer (Phone <-> Watch sync)
  implementation(libs.play.services.wearable)
  implementation(libs.kotlinx.coroutines.play.services)

  // Firebase Crashlytics, Performance Monitoring & ad-free opt-in Analytics
  implementation(platform(libs.firebase.bom))
  implementation(libs.firebase.analytics)
  implementation(libs.firebase.perf)
  implementation(libs.firebase.crashlytics)

  constraints {
    implementation(libs.guava) {
      because("Address Dependabot alerts #13/#14 on :wear compile classpath transitive Guava 31.1-android")
    }
  }

  // Unit Tests
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.okhttp.mockwebserver)
  testImplementation(libs.turbine)
}
