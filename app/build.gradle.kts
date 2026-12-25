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

// FCM (Firebase Cloud Messaging) als Ausweg zum Wecken, wenn kein UnifiedPush-Verteiler (ntfy) da ist.
// Die Angaben kommen aus app/google-services.json (Firebase-Konsole; zum Testen auch eine andere Datei
// über MESHUP_GOOGLE_SERVICES_JSON=<pfad>). Bewusst ohne das Google-Services-Plugin: Es bricht den Build
// ab, wenn die Datei fehlt oder darin der Client für die applicationId einer Variante (etwa „.peer“).
// So baut jede Variante immer – ohne passenden Client bleiben die Felder leer, und FCM ist in dieser
// Variante schlicht nicht verfügbar. Firebase startet erst nach Einwilligung, von Hand mit
// FirebaseOptions aus diesen Feldern (push/FcmConfig.kt): kein automatischer Start, keine Analytics.
data class FirebaseClient(val appId: String, val apiKey: String, val projectId: String, val senderId: String)

val firebaseClients: Map<String, FirebaseClient> = run {
    val path = providers.environmentVariable("MESHUP_GOOGLE_SERVICES_JSON").orNull?.trim()?.takeIf { it.isNotEmpty() }
    val file = if (path != null) rootProject.file(path) else project.file("google-services.json")
    val text = providers.fileContents(objects.fileProperty().fileValue(file)).asText.orNull ?: return@run emptyMap()
    runCatching {
        // JSON-Objekte und -Listen als Map<*, *> bzw. List<*> lesen – ohne ungeprüfte Casts auf Typargumente.
        val root = groovy.json.JsonSlurper().parseText(text) as Map<*, *>
        val projectInfo = root["project_info"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val projectId = projectInfo["project_id"]?.toString().orEmpty()
        val senderId = projectInfo["project_number"]?.toString().orEmpty()
        (root["client"] as? List<*>).orEmpty().mapNotNull { entry ->
            val client = entry as Map<*, *>
            val info = client["client_info"] as? Map<*, *> ?: return@mapNotNull null
            val pkg = (info["android_client_info"] as? Map<*, *>)?.get("package_name")?.toString() ?: return@mapNotNull null
            val appId = info["mobilesdk_app_id"]?.toString() ?: return@mapNotNull null
            val apiKey = ((client["api_key"] as? List<*>)?.firstOrNull() as Map<*, *>?)?.get("current_key")?.toString() ?: return@mapNotNull null
            pkg to FirebaseClient(appId, apiKey, projectId, senderId)
        }.toMap()
    }.onFailure { logger.warn("google-services.json unlesbar – FCM nicht verfügbar: ${it.message}") }
        .getOrDefault(emptyMap())
}

/** FCM-Angaben für [applicationId] als BuildConfig-Felder; leer = FCM in dieser Variante nicht verfügbar. */
fun com.android.build.api.dsl.VariantDimension.fcmFields(applicationId: String) {
    val client = firebaseClients[applicationId]
    fun field(name: String, value: String?) =
        buildConfigField("String", name, "\"${value.orEmpty().replace("\\", "\\\\").replace("\"", "\\\"")}\"")
    field("FCM_APP_ID", client?.appId)
    field("FCM_API_KEY", client?.apiKey)
    field("FCM_PROJECT_ID", client?.projectId)
    field("FCM_SENDER_ID", client?.senderId)
}

val baseApplicationId = "eu.threedns.meshup"

android {
    namespace = "eu.threedns.meshup"
    // Neueste stabile Plattform: API 37 mit Minor-Release 2 (Paket „platforms;android-37.2“); targetSdk bleibt 37.
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    // Die Test-Instanzen peer/peer2 bekommen dieselben Debug-Werkzeuge wie debug (Demodaten, FCM-Nachstellung,
    // Gruppen-Abläufe per adb) – initWith übernimmt nur die Einstellungen, nicht den Quellordner src/debug.
    sourceSets {
        listOf("peer", "peer2").forEach { t ->
            maybeCreate(t).apply {
                java.directories += "src/debug/java"
                kotlin.directories += "src/debug/java"
                res.directories += "src/debug/res"
                manifest.srcFile("src/debug/AndroidManifest.xml")
            }
        }
    }

    defaultConfig {
        applicationId = baseApplicationId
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
        // Anrufe bei Android anmelden (Telecom, call/SystemCalls.kt).
        buildConfigField("boolean", "SYSTEM_CALLS", "true")
        // Weckrufe per FCM sendet der Mesh-Node des Nutzers (meshup_node/internal/push/fcm.go, Caddy reicht /fcm/* weiter):
        // eigene Push-Adresse = <FCM_GATEWAY>/<FCM-Token>.
        buildConfigField("String", "FCM_GATEWAY", "\"https://mesh-node1.3xd.eu/fcm\"")
        fcmFields(baseApplicationId)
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
        // Eigene Paket-ID, damit Debug neben der Nightly auf demselben Handy läuft und sie nicht überschreibt.
        debug {
            applicationIdSuffix = ".debug"
            manifestPlaceholders["appLabel"] = "MeshUp Debug"
            // Eigene App in Firebase („eu.threedns.meshup.debug“); fehlt sie in google-services.json, gibt es hier kein FCM.
            fcmFields(baseApplicationId + applicationIdSuffix.orEmpty())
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
            // Ohne Anmeldung bei Android: Zwei angemeldete Anrufe auf einem Gerät hielte Android gegenseitig an (Tests mit
            // debug und peer auf einem Emulator).
            buildConfigField("boolean", "SYSTEM_CALLS", "false")
            // Eigene App in Firebase („eu.threedns.meshup.peer“); fehlt sie in google-services.json, gibt es hier kein FCM.
            fcmFields(baseApplicationId + applicationIdSuffix.orEmpty())
        }
        // Nur für Tests: dritte Instanz – etwa Mehrgeräte mit einem Konto auf debug und peer und einem Gegenüber hier.
        create("peer2") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".peer2"
            manifestPlaceholders["appLabel"] = "MeshUp C"
            matchingFallbacks += "debug"
            buildConfigField("boolean", "SYSTEM_CALLS", "false")
            fcmFields(baseApplicationId + applicationIdSuffix.orEmpty())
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
            // Zur Laufzeit ungenutzt: Protobuf-Quellen aus Firebase/Tink (die Lite-Laufzeit liest keine .proto), Meldungstexte
            // des X.509-Pfadprüfers von BouncyCastle (nur Lightweight-API in Gebrauch), Kotlin-Builtins (nur für
            // kotlin-reflect, das die App nicht enthält; kotlinx.serialization braucht sie nicht), die Datei des
            // Coroutines-Debug-Agenten und Lizenztexte der Bibliotheken (stehen in den Quellen).
            excludes += listOf(
                "/*.proto",
                "/google/protobuf/*.proto",
                "/org/bouncycastle/x509/*.properties",
                "/kotlin/*.kotlin_builtins",
                "/kotlin/**/*.kotlin_builtins",
                "/DebugProbesKt.bin",
                "/META-INF/LICENSE*",
                "/META-INF/NOTICE*",
                "/META-INF/**/LICENSE.txt",
            )
        }
    }

    // Die Oberfläche ist nur Deutsch: Bibliotheks-Übersetzungen weglassen. Modelle (Sticker freistellen) unkomprimiert, damit
    // LiteRT sie direkt aus der APK einblenden kann (AssetManager.openFd).
    androidResources {
        localeFilters += listOf("en", "de")
        noCompress += "tflite"
    }

    testOptions { unitTests.isReturnDefaultValues = true }
}

room3 {
    schemaDirectory("$projectDir/schemas")
}

// LiteRT (Sticker freistellen) bringt seine Laufzeit für vier Prozessorarten mit, unkomprimiert in der APK. Ausgeliefert nur für
// echte Handys (arm64-v8a, armeabi-v7a, zusammen ~7 MB); x86_64 nur in den Testbauten (Emulator), x86 (32 Bit) nie. Fehlt sie,
// ist nur das automatische Freistellen nicht verfügbar (cutout.SubjectSegmenter) – Radierer und Zuschneiden gehen weiter.
androidComponents {
    onVariants { variant ->
        variant.packaging.jniLibs.excludes.add("lib/x86/libtensorflowlite_jni.so")
        if (variant.buildType == "release") variant.packaging.jniLibs.excludes.add("lib/x86_64/libtensorflowlite_jni.so")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.coroutines.FlowPreview",
            "-opt-in=kotlinx.serialization.ExperimentalSerializationApi",
        )
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.telecom)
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
    // Eigene Kamera (ui.camera): Videos und Videonotizen aufnehmen.
    implementation(libs.androidx.camera.video)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.webkit)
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
    // Nur Firebase Messaging (zieht die nötigen Play-Dienste-Teile mit); keine Analytics, kein Plugin.
    // Läuft auch ohne Google-Dienste: Firebase startet erst mit Einwilligung und vorhandenen Play-Diensten.
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)

    // Startbildschirm-Widgets (Material You über GlanceTheme).
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    // WorkManager kommt mit Glance; direkt nur für Configuration.Provider (Start erst bei Bedarf, siehe MeshUpApp).
    implementation(libs.androidx.work.runtime.ktx)
    // Sticker: Motiv freistellen auf dem Gerät (LiteRT, eigenständig) und Lottie-Sticker aus Netzen.
    implementation(libs.litert)
    implementation(libs.lottie)
    constraints {
        // Glance zieht WorkManager 2.7.1 – auf die aktuelle Version heben.
        implementation(libs.androidx.work.runtime.ktx)
        // Die Play-Dienste-Teile von Firebase ziehen Fragment 1.1.0 (Lint: registerForActivityResult braucht ≥ 1.3).
        implementation(libs.androidx.fragment)
    }

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.sqlite.jdbc)
}
