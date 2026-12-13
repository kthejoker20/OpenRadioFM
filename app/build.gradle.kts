import java.util.Locale
import java.text.SimpleDateFormat
import java.util.Date
import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val localProperties = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// Firma release: opcional vía local.properties (RELEASE_*). Si no hay keystore válido, se usa la firma
// debug para que assembleRelease no falle (evita externalOverride / rutas IDE rotas como key_openradiofm).
fun releaseStoreFile(): File? {
    val path = localProperties.getProperty("RELEASE_STORE_FILE")?.trim()?.takeIf { it.isNotEmpty() }
        ?: return null
    val f = rootProject.file(path)
    return if (f.isFile) f else null
}

// Personal build: where "Send log" uploads the debug log (logupload.properties, never in git:
// LOG_UPLOAD_REPO=owner/repo and LOG_UPLOAD_TOKEN=a token that may only write to that repository).
// Without the file the button says the build has no token.
val logUpload = Properties().apply {
    val f = rootProject.file("logupload.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun logUploadValue(key: String): String =
    (logUpload.getProperty(key) ?: "").trim().replace("\\", "").replace("\"", "")

// Personal build: the debug log names the exact build it came from.
val gitCommit: String = try {
    providers.exec {
        commandLine("git", "describe", "--always", "--dirty")
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim().ifEmpty { "unknown" }
} catch (e: Exception) {
    "unknown"
}
val buildTime: String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())

android {
    namespace = "com.example.openradiofm"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.openradiofm"
        minSdk = 21
        targetSdk = 35
        versionCode = 55
        versionName = "5.8"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "GIT_COMMIT", "\"$gitCommit\"")
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
        buildConfigField("String", "LOG_UPLOAD_REPO", "\"${logUploadValue("LOG_UPLOAD_REPO")}\"")
        buildConfigField("String", "LOG_UPLOAD_TOKEN", "\"${logUploadValue("LOG_UPLOAD_TOKEN")}\"")
    }

    // V4.7: Configuraciones de firma recomendadas para distribución en radios chinas.
    // Usar V1 y V2 asegura compatibilidad con Android 4.4 hasta 14.
    signingConfigs {
        create("release") {
            enableV1Signing = true
            enableV2Signing = true
            val store = releaseStoreFile()
            if (store != null) {
                storeFile = store
                storePassword =
                    localProperties.getProperty("RELEASE_STORE_PASSWORD")?.trim().orEmpty()
                keyAlias = localProperties.getProperty("RELEASE_KEY_ALIAS")?.trim().orEmpty()
                keyPassword =
                    localProperties.getProperty("RELEASE_KEY_PASSWORD")?.trim().orEmpty()
            }
        }
    }

    buildTypes {
        release {
            // CRÍTICO: Mantener false. El uso de Reflexión para los motores de radio (K706, MT8163, QS6)
            // hará que la app crashee si ProGuard/R8 ofusca los nombres de las clases de hardware.
            isMinifyEnabled = false
            isShrinkResources = false 
            
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )

            // Anula firma inyectada (externalOverride) si el keystore no existe: release local firma con debug.
            val releaseCfg = signingConfigs.getByName("release")
            signingConfig =
                if (releaseCfg.storeFile != null && releaseCfg.storeFile!!.exists()) {
                    releaseCfg
                } else {
                    logger.lifecycle(
                        "OpenRadioFM: sin RELEASE_STORE_FILE válido en local.properties; " +
                            "release usa firma debug (APK no válida para Play Store).",
                    )
                    signingConfigs.getByName("debug")
                }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // (dev) Si necesitas ver warnings exactos de deprecated APIs:
    // tasks.withType<JavaCompile>().configureEach { options.compilerArgs.add("-Xlint:deprecation") }

    buildFeatures {
        aidl = true
        compose = true
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    // Icon packs: empaquetados dentro de src/main/assets (versionados).
    sourceSets {
        getByName("main") {
            // Evitar APIs deprecadas de Kotlin DSL: usar el set 'directories'
            assets.directories.clear()
            assets.directories.addAll(
                listOf(
                    "src/main/assets",
                )
            )
        }
    }
}

// Built-in Kotlin configuration in AGP 9.0+
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.media)
    implementation(libs.androidx.palette)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    
    // Network & Images
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation(libs.glide)
    // SVG icon packs: *_p3 … *_p7 (icons_google, Icons_lucide, icons_remix, icons_awesome, icons_tabler)
    implementation("com.caverock:androidsvg:1.4")

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.cardview:cardview:1.0.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    
    // ExoPlayer (Media3) para streaming robusto
    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.3.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.3.1")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.3.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.3.1")
}

// Compara claves de strings.xml entre idiomas (requiere Python 3 en PATH).
