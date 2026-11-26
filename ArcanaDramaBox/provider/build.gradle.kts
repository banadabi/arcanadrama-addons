import java.util.Properties

plugins { id("com.android.library") }
android {
 namespace="dev.arcana.dramabox"
 compileSdk=37
 buildFeatures { buildConfig = true }
 val devProps = Properties()
 listOf(rootProject.file("local.properties"), rootProject.file("../../arcanadrama-addons-dev/secrets/provider-defaults.properties")).forEach { f ->
  if (f.isFile) f.inputStream().use(devProps::load)
 }
 val secretVal = (System.getenv("DRAMABOX_APISHORT_KEY") ?: devProps.getProperty("DRAMABOX_APISHORT_KEY") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
 defaultConfig { minSdk=26; buildConfigField("String", "DRAMABOX_APISHORT_KEY", "\"$secretVal\"") }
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
