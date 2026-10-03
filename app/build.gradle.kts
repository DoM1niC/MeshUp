import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    // AGP 9 bringt Kotlin-Android built-in mit — kein separates kotlin-android-Plugin.
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room3)
}

// Release-Keystore, Quellen in dieser Reihenfolge (beide gitignored):
//   1. RELEASE_*-Einträge in local.properties — so macht es die Nightly-CI,
//   2. keystore.properties (Vorlage: keystore.properties.example).
// Fehlt beides, wird der Release-Build mit dem Debug-Key signiert.
data class ReleaseSigning(val storeFile: File, val storePassword: String, val keyAlias: String, val keyPassword: String)

fun loadProperties(name: String) = Properties().apply {
    val file = rootProject.file(name)
    if (file.exists()) file.inputStream().use { load(it) }
}

val releaseSigning: ReleaseSigning? = listOf(
    loadProperties("local.properties") to listOf("RELEASE_STORE_FILE", "RELEASE_STORE_PASSWORD", "RELEASE_KEY_ALIAS", "RELEASE_KEY_PASSWORD"),
    loadProperties("keystore.properties") to listOf("storeFile", "storePassword", "keyAlias", "keyPassword"),
).firstNotNullOfOrNull { (props, keys) ->
    val values = keys.map { props.getProperty(it) }
    if (values.any { it.isNullOrBlank() }) return@firstNotNullOfOrNull null
    val storeFile = rootProject.file(values[0])
    if (!storeFile.exists()) {
        logger.warn("Release-Keystore $storeFile existiert nicht — Release wird mit dem Debug-Key signiert")
        return@firstNotNullOfOrNull null
    }
    ReleaseSigning(storeFile, values[1], values[2], values[3])
}

// Versionsnummer je Build. Die Nightly-CI setzt MESHUP_VERSION_CODE auf die Bauzeit (Minuten seit
// 1.1.2024 UTC) und MESHUP_VERSION_NAME auf „nightly-JJJJMMTT-HHMM“: Jeder Build ist so eine neue,
// größere Version – auch derselbe Commit noch einmal gebaut –, die App und App-Stores als Update
// erkennen. Lokal zählt git die Commits („dev-<Anzahl>“); ohne git (z. B. Quell-Archiv) gilt 1.
fun git(vararg args: String): String? = runCatching {
    providers.exec {
        commandLine("git", *args)
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim()
}.getOrNull()?.takeIf { it.isNotEmpty() }

val appVersionCode: Int = providers.environmentVariable("MESHUP_VERSION_CODE").orNull?.trim()?.toIntOrNull()
    ?: git("rev-list", "--count", "HEAD")?.toIntOrNull()
    ?: 1
val gitCommit: String = git("rev-parse", "--short", "HEAD")?.takeIf { it.matches(Regex("[0-9a-f]{4,40}")) } ?: ""
val appVersionName: String = providers.environmentVariable("MESHUP_VERSION_NAME").orNull?.trim()?.takeIf { it.isNotEmpty() }
    ?: "dev-$appVersionCode"

// Update in der App: Metadaten der neuesten Nightly (versionCode, APK-Name, Größe, SHA-256).
val updateUrl = "https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-nightly.json"

android {
    namespace = "eu.threedns.meshup"
    compileSdk = 37

    defaultConfig {
        applicationId = "eu.threedns.meshup"
        // 29 = Android 10: ab hier gibt es BLE-L2CAP-Kanäle (CoC), über die
        // der Bluetooth-Transport läuft.
        minSdk = 29
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName

        vectorDrawables { useSupportLibrary = true }
        manifestPlaceholders["appLabel"] = "MeshUp"

        buildConfigField("String", "GIT_COMMIT", "\"$gitCommit\"")
        buildConfigField("String", "UPDATE_URL", "\"$updateUrl\"")
        buildConfigField("boolean", "SELF_UPDATE", "true")
    }

    signingConfigs {
        releaseSigning?.let { signing ->
            create("release") {
                storeFile = signing.storeFile
                storePassword = signing.storePassword
                keyAlias = signing.keyAlias
                keyPassword = signing.keyPassword
            }
        }
    }

    buildTypes {
        // Debug-Builds sind anders signiert als die Nightly, ein Update aus dem Release ließe sich
        // nicht installieren: kein Update in der App. Zum Testen lässt es sich mit eigener Adresse
        // einschalten, z. B. MESHUP_UPDATE_URL=http://10.0.2.2:8765/meshup-nightly.json (Emulator → Rechner).
        debug {
            val testUpdateUrl = providers.environmentVariable("MESHUP_UPDATE_URL").orNull?.trim()?.takeIf { it.isNotEmpty() }
            buildConfigField("boolean", "SELF_UPDATE", "${testUpdateUrl != null}")
            if (testUpdateUrl != null) buildConfigField("String", "UPDATE_URL", "\"$testUpdateUrl\"")
        }
        // Zweite Instanz für Tests auf einem Gerät/Emulator: eigene Paket-ID, eigene Identität.
        create("peer") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".peer"
            manifestPlaceholders["appLabel"] = "MeshUp B"
            matchingFallbacks += "debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Ohne Release-Keystore mit dem Debug-Key signiert, damit das APK installierbar ist.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            // Mit dem Debug-Key ließe sich keine Nightly darüber installieren: dann kein Update in der App.
            buildConfigField("boolean", "SELF_UPDATE", "${releaseSigning != null}")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // BouncyCastle ist ein Multi-Release-JAR mit OSGi-Manifesten je Java-Version.
            excludes += "/META-INF/versions/*/OSGI-INF/MANIFEST.MF"
        }
    }

    // Die Oberfläche ist nur Deutsch: Bibliotheks-Übersetzungen weglassen.
    androidResources { localeFilters += listOf("en", "de") }

    testOptions { unitTests.isReturnDefaultValues = true }
}

room3 {
    schemaDirectory("$projectDir/schemas")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.serialization.ExperimentalSerializationApi",
            "-opt-in=androidx.media3.common.util.UnstableApi",
        )
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)

    implementation(libs.androidx.room3.runtime)
    implementation(libs.androidx.sqlite.framework)
    ksp(libs.androidx.room3.compiler)

    implementation(libs.androidx.datastore.preferences)

    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)

    implementation(libs.kotlinx.serialization.cbor)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.bouncycastle.prov)
    implementation(libs.zxing.core)
    implementation(libs.osmdroid.android)
    implementation(libs.unifiedpush.connector)

    // Startbildschirm-Widgets (Material You über GlanceTheme).
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    constraints {
        // Glance zieht WorkManager 2.7.1 – auf die aktuelle Version heben.
        implementation(libs.androidx.work.runtime.ktx)
    }

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
