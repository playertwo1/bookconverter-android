// Pure Kotlin/JVM: EPUB and provider code is tested on the PC and reused by :app.
plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.detekt)
}

kotlin { jvmToolchain(17) }

dependencies {
  implementation(libs.jsoup)
  implementation(libs.okhttp)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.kotlinx.coroutines.core)
  testImplementation(libs.junit)
  testImplementation(libs.epubcheck) // validates exported EPUBs; test classpath only
  testImplementation(libs.okhttp.mockwebserver)
}

tasks.test {
  // Real books from the desktop repo; provider keys come from the environment.
  systemProperty("books.dir", rootProject.file("core/src/test/resources/books").absolutePath)
  testLogging {
    events("passed", "skipped", "failed")
    showStandardStreams = true
  }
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
