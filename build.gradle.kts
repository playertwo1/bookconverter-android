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
    target("core/src/**/*.kt", "app/src/**/*.kt")
    targetExclude("**/build/**")
    ktlint(libs.versions.ktlint.get()).setEditorConfigPath(rootProject.file(".editorconfig"))
  }
  kotlinGradle {
    target("*.gradle.kts", "core/*.gradle.kts", "app/*.gradle.kts")
    ktlint(libs.versions.ktlint.get()).setEditorConfigPath(rootProject.file(".editorconfig"))
  }
}
