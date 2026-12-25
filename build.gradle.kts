plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.kotlin.jvm) apply false
  alias(libs.plugins.kotlin.compose) apply false
  alias(libs.plugins.ksp) apply false
  alias(libs.plugins.androidx.room) apply false
  alias(libs.plugins.spotless)
  alias(libs.plugins.detekt) apply false
}

spotless {
  kotlin {
    target(
      fileTree("core/src") { include("**/*.kt") },
      fileTree("app/src") { include("**/*.kt") },
    )
    ktlint(libs.versions.ktlint.get()).setEditorConfigPath(rootProject.file(".editorconfig"))
  }
  kotlinGradle {
    target(
      files(
        "build.gradle.kts",
        "settings.gradle.kts",
        "core/build.gradle.kts",
        "app/build.gradle.kts",
      ),
    )
    ktlint(libs.versions.ktlint.get()).setEditorConfigPath(rootProject.file(".editorconfig"))
  }
}
