plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.ksp)
  alias(libs.plugins.androidx.room)
  alias(libs.plugins.detekt)
}

android {
  namespace = "io.github.playertwo1.bookconverter"
  compileSdk = 36
  ndkVersion = "28.2.13676358"

  defaultConfig {
    applicationId = "io.github.playertwo1.bookconverter"
    minSdk = 34
    targetSdk = 36
    versionCode = 20
    versionName = "1.9.0"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    ndk {
      abiFilters += listOf("arm64-v8a", "x86_64")
    }
  }

  val releaseKsPath = System.getenv("KEYSTORE_PATH")?.trim().orEmpty()
  val releaseKsPassword = System.getenv("KEYSTORE_PASSWORD")?.trim().orEmpty()
  val releaseKeyAlias = System.getenv("KEY_ALIAS")?.trim().orEmpty()
  val releaseKeyPassword = System.getenv("KEY_PASSWORD")?.trim().orEmpty()
  val allowUnsignedRelease =
    providers.gradleProperty("allowUnsignedRelease").map { it.equals("true", ignoreCase = true) }.getOrElse(false)

  val missingSigningVars = buildList {
    if (releaseKsPath.isEmpty()) add("KEYSTORE_PATH")
    if (releaseKsPassword.isEmpty()) add("KEYSTORE_PASSWORD")
    if (releaseKeyAlias.isEmpty()) add("KEY_ALIAS")
    if (releaseKeyPassword.isEmpty()) add("KEY_PASSWORD")
  }
  val hasValidReleaseKeystore = missingSigningVars.isEmpty() && file(releaseKsPath).isFile

  fun validateReleaseSigning() {
    if (allowUnsignedRelease) return
    if (missingSigningVars.isNotEmpty()) {
      throw org.gradle.api.GradleException(
        "Release build requires signing credentials. Missing environment variable(s): " +
          "${missingSigningVars.joinToString(", ")}. " +
          "Set all signing variables or pass -PallowUnsignedRelease=true for local unsigned verification.",
      )
    }
    val ksFile = file(releaseKsPath)
    if (!ksFile.isFile) {
      throw org.gradle.api.GradleException(
        "Release build requires a valid keystore file, but KEYSTORE_PATH does not point to an existing file: $releaseKsPath. " +
          "Provide a valid keystore or pass -PallowUnsignedRelease=true for local unsigned verification.",
      )
    }
  }

  val isReleaseBuildRequested = gradle.startParameter.taskNames.any { rawName ->
    val taskName = rawName.substringAfterLast(':')
    (taskName.startsWith("assemble") || taskName.startsWith("bundle") || taskName.startsWith("package")) &&
      taskName.contains("Release", ignoreCase = true)
  }
  if (isReleaseBuildRequested) {
    validateReleaseSigning()
  }

  signingConfigs {
    create("release") {
      if (hasValidReleaseKeystore) {
        storeFile = file(releaseKsPath)
        storePassword = releaseKsPassword
        keyAlias = releaseKeyAlias
        keyPassword = releaseKeyPassword
      }
    }
  }

  buildTypes {
    release {
      if (hasValidReleaseKeystore) {
        signingConfig = signingConfigs.getByName("release")
      }
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-rules.pro",
      )
    }
  }

  externalNativeBuild {
    cmake {
      path = file("src/main/cpp/CMakeLists.txt")
      version = "3.22.1"
    }
  }

  buildFeatures { compose = true }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

// Schema JSON per database version, committed so MigrationTest can compare against it.
room { schemaDirectory("$projectDir/schemas") }

dependencies {
  implementation(project(":core"))
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.process)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.coroutines.play.services)
  implementation(libs.play.services.auth)
  implementation(libs.kotlinx.serialization.json)
  ksp(libs.androidx.room.compiler)

  testImplementation(libs.junit)
  testImplementation(libs.androidx.work.testing)

  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.room.testing)
  androidTestImplementation(libs.androidx.work.testing)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)

  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

detekt {
  buildUponDefaultConfig = true
  allRules = false
  parallel = true
  config.setFrom(rootProject.file("config/detekt/detekt.yml"))
  baseline = file("detekt-baseline.xml")
}

tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
  jvmTarget = "17"
  reports {
    html.required.set(true)
    xml.required.set(true)
    sarif.required.set(true)
  }
}
