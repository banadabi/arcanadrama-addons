import java.util.Properties

plugins { id("com.android.library") }
android {
 namespace="dev.arcana.minutedrama"
 compileSdk=37
 buildFeatures { buildConfig = true }
 val devProps = Properties()
 listOf(rootProject.file("local.properties"), rootProject.file("../../arcanadrama-addons-dev/secrets/provider-defaults.properties")).forEach { f ->
  if (f.isFile) f.inputStream().use(devProps::load)
 }
 defaultConfig {
  minSdk=26
  val v_MINUTEDRAMA_DEFAULT_TOKEN = (System.getenv("MINUTEDRAMA_DEFAULT_TOKEN") ?: devProps.getProperty("MINUTEDRAMA_DEFAULT_TOKEN") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
  buildConfigField("String", "MINUTEDRAMA_DEFAULT_TOKEN", "\"$v_MINUTEDRAMA_DEFAULT_TOKEN\"")
  val v_MINUTEDRAMA_DEFAULT_ACCOUNT_ID = (System.getenv("MINUTEDRAMA_DEFAULT_ACCOUNT_ID") ?: devProps.getProperty("MINUTEDRAMA_DEFAULT_ACCOUNT_ID") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
  buildConfigField("String", "MINUTEDRAMA_DEFAULT_ACCOUNT_ID", "\"$v_MINUTEDRAMA_DEFAULT_ACCOUNT_ID\"")
 }
 compileOptions { sourceCompatibility=JavaVersion.VERSION_17;targetCompatibility=JavaVersion.VERSION_17 }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17); freeCompilerArgs.addAll("-Xstring-concat=inline", "-opt-in=com.lagradost.cloudstream3.Prerelease") } }
dependencies {
 compileOnly("com.github.recloudstream.cloudstream:library-android:d9c55e2e5b")
 compileOnly("com.github.Blatzar:NiceHttp:0.4.18")
 compileOnly("com.squareup.okhttp3:okhttp:5.5.0")
 compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
 compileOnly("org.jspecify:jspecify:1.0.0")
 compileOnly(files("../libs/jsoup-1.23.2-patched.jar"))
 compileOnly(project(":compile-api"))
}
