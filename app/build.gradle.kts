import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.io.File
import java.util.Base64

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  // alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

fun parseDotEnvFile(file: File): Map<String, String> {
  if (!file.isFile) return emptyMap()
  val map = linkedMapOf<String, String>()
  file.readLines(Charsets.UTF_8).forEach { rawLine ->
    val line = rawLine.trim()
    if (line.isEmpty() || line.startsWith("#")) return@forEach
    val cleanLine = if (line.startsWith("export ")) line.removePrefix("export ").trim() else line
    val eqIdx = cleanLine.indexOf('=')
    if (eqIdx <= 0) return@forEach
    val key = cleanLine.substring(0, eqIdx).trim()
    val value = cleanLine.substring(eqIdx + 1).trim()
    if (key.isNotEmpty()) {
      map[key] = value
    }
  }
  return map
}

fun cleanSecretValue(raw: String?): String {
  var value = raw?.trim().orEmpty()
  if ((value.startsWith("\"") && value.endsWith("\"") && value.length >= 2) ||
    (value.startsWith("'") && value.endsWith("'") && value.length >= 2)
  ) {
    value = value.substring(1, value.length - 1).trim()
  }
  return value
}

fun isPlaceholderConfigValue(value: String): Boolean =
  value.isBlank() ||
    value.equals("null", ignoreCase = true) ||
    value.contains("YOUR_", ignoreCase = true)

fun isSupabaseServiceRoleKey(key: String): Boolean {
  val clean = key.trim()
  if (clean.startsWith("sb_secret_", ignoreCase = true)) return true
  val parts = clean.split('.')
  if (parts.size == 3 && clean.startsWith("eyJ")) {
    val payload = runCatching {
      String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8)
    }.getOrNull().orEmpty()
    if (Regex("\"role\"\\s*:\\s*\"service_role\"").containsMatchIn(payload)) {
      return true
    }
  }
  return false
}

fun escapeBuildConfigString(value: String): String =
  value.replace("\\", "\\\\").replace("\"", "\\\"")

val dotEnvValues = parseDotEnvFile(rootProject.file(".env"))
val exampleEnvValues = parseDotEnvFile(rootProject.file(".env.example"))

fun resolveSupabaseConfigValue(key: String): String {
  val candidates = listOf(
    cleanSecretValue(providers.environmentVariable(key).orNull),
    cleanSecretValue(providers.gradleProperty(key).orNull),
    cleanSecretValue(dotEnvValues[key])
  )
  return candidates.firstOrNull { !isPlaceholderConfigValue(it) }
    ?: cleanSecretValue(exampleEnvValues[key])
}

val resolvedSupabaseUrl = resolveSupabaseConfigValue("SUPABASE_URL")
val resolvedRawSupabaseAnonKey = resolveSupabaseConfigValue("SUPABASE_ANON_KEY")
val supabaseServiceRoleBlocked = isSupabaseServiceRoleKey(resolvedRawSupabaseAnonKey)
val safeSupabaseAnonKey = if (supabaseServiceRoleBlocked) "" else resolvedRawSupabaseAnonKey

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.futurespulse.kzxqmw"
    minSdk = 24
    targetSdk = 36
    val resolvedVersionCode = (
      providers.environmentVariable("VERSION_CODE").orNull
        ?: providers.gradleProperty("VERSION_CODE").orNull
    )?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 2
    val resolvedVersionName = cleanSecretValue(
      providers.environmentVariable("VERSION_NAME").orNull
        ?: providers.gradleProperty("VERSION_NAME").orNull
    ).ifBlank { "1.1" }
    versionCode = resolvedVersionCode
    versionName = resolvedVersionName

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    buildConfigField("String", "SUPABASE_URL", "\"${escapeBuildConfigString(resolvedSupabaseUrl)}\"")
    buildConfigField("String", "SUPABASE_ANON_KEY", "\"${escapeBuildConfigString(safeSupabaseAnonKey)}\"")
    buildConfigField("boolean", "SUPABASE_SERVICE_ROLE_BLOCKED", supabaseServiceRoleBlocked.toString())
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = cleanSecretValue(
        providers.environmentVariable("KEYSTORE_PATH").orNull
          ?: dotEnvValues["KEYSTORE_PATH"]
          ?: providers.gradleProperty("KEYSTORE_PATH").orNull
      ).ifBlank { "${rootDir}/futurespulse-release-key.jks" }
      val releaseKeyAlias = cleanSecretValue(
        providers.environmentVariable("KEY_ALIAS").orNull
          ?: dotEnvValues["KEY_ALIAS"]
          ?: providers.gradleProperty("KEY_ALIAS").orNull
      ).ifBlank { "futurespulse" }
      val releaseStorePassword = cleanSecretValue(
        providers.environmentVariable("STORE_PASSWORD").orNull
          ?: dotEnvValues["STORE_PASSWORD"]
          ?: providers.gradleProperty("STORE_PASSWORD").orNull
      ).ifBlank { null }
      val releaseKeyPassword = cleanSecretValue(
        providers.environmentVariable("KEY_PASSWORD").orNull
          ?: dotEnvValues["KEY_PASSWORD"]
          ?: providers.gradleProperty("KEY_PASSWORD").orNull
      ).ifBlank { null }

      storeFile = file(keystorePath)
      storePassword = releaseStorePassword
      keyAlias = releaseKeyAlias
      keyPassword = releaseKeyPassword
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      val customKeystore = file("${rootDir}/debug.keystore")
      if (customKeystore.exists()) {
        signingConfig = signingConfigs.getByName("debugConfig")
      }
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all { testTask ->
        val explicitRepo = System.getProperty("maven.repo.local")
        val fallbackRepos = listOf(
          "${System.getProperty("user.home")}/.m2/repository",
          "/home/appuser/.m2/repository"
        )
        val resolvedRepo = explicitRepo?.takeIf { file(it).isDirectory }
          ?: fallbackRepos.firstOrNull { file("$it/org/robolectric/android-all-instrumented").isDirectory }
        if (resolvedRepo != null) {
          testTask.systemProperty("maven.repo.local", resolvedRepo)
        }
      }
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.addAll(
    listOf(
      "FIREBASE_APPCHECK_DEBUG_TOKEN",
      "SUPABASE_URL",
      "SUPABASE_ANON_KEY",
      "KEYSTORE_PATH",
      "KEY_ALIAS",
      "STORE_PASSWORD",
      "KEY_PASSWORD"
    )
  )
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.work.runtime.ktx)
  // implementation(libs.androidx.media3.exoplayer)
  // implementation(libs.androidx.media3.ui.compose)
  // implementation(libs.androidx.navigation.compose)
  // implementation(libs.androidx.room.ktx)
  // implementation(libs.androidx.room.runtime)
  implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  implementation(libs.firebase.ai)
  // Uncomment to use Firestore:
  // implementation(libs.firebase.firestore)

  // Uncomment ALL FOUR of the following dependencies together to use Firebase Auth and Google
  // Sign-In via Credential Manager:
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  implementation(libs.firebase.appcheck.recaptcha)
  implementation(libs.firebase.appcheck.debug)
  implementation(libs.firebase.messaging)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  // "ksp"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}
