import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.FileInputStream
import java.net.URI
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val signRelease = providers.gradleProperty("starchord.signRelease").orNull?.toBooleanStrict() ?: false
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (signRelease && keystorePropsFile.exists()) {
        FileInputStream(keystorePropsFile).use { load(it) }
    }
}

fun signingProp(propKey: String, envKey: String): String? {
    if (!signRelease) return null
    return keystoreProps.getProperty(propKey)?.takeIf { it.isNotBlank() }
        ?: System.getenv(envKey)?.takeIf { it.isNotBlank() }
}

val releaseStoreFilePath = signingProp("storeFile", "SIGNING_STORE_FILE")
val releaseStorePassword = signingProp("storePassword", "SIGNING_STORE_PASSWORD")
val releaseKeyAlias = signingProp("keyAlias", "SIGNING_KEY_ALIAS")
val releaseKeyPassword = signingProp("keyPassword", "SIGNING_KEY_PASSWORD")
val hasReleaseSigning = !releaseStoreFilePath.isNullOrBlank() &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()
require(!signRelease || hasReleaseSigning) { "Explicit signing requires all four release credentials" }

val versions = rootProject.file("releases/versions.properties").readLines().map { line ->
    val (code, name) = line.split("=", limit = 2)
    code.toInt() to name
}
require(versions.zipWithNext().all { (a, b) -> a.first < b.first }) { "versionCode must increase" }

fun httpsUrl(value: String, key: String, allowPath: Boolean = false): String {
    val url = value.trim()
    val uri = runCatching { URI(url).parseServerAuthority() }.getOrNull()
    require(uri != null && uri.scheme.equals("https", ignoreCase = true) &&
        !uri.host.isNullOrBlank() && !uri.host.endsWith('.') && uri.host.length <= 253 &&
        uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
        !uri.rawAuthority.endsWith(':') && (uri.port == -1 || uri.port in 1..65535) &&
        (allowPath || uri.rawPath.isEmpty() || uri.rawPath == "/")
    ) { "$key requires an HTTPS URL without credentials, query or fragment" }
    return if (allowPath) uri.toASCIIString() else uri.toASCIIString().trimEnd('/')
}

android {
    namespace = "com.starchord.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.starchord.app"
        minSdk = 26
        targetSdk = 36
        versionCode = versions.last().first
        versionName = versions.last().second
        buildConfigField("boolean", "IN_APP_UPDATES", "true")

        val portalBaseUrl = httpsUrl(project.findProperty("starchord.portalBaseUrl") as? String
            ?: System.getenv("STARCHORD_PORTAL_BASE_URL")
            ?: "https://music.lumastar.vip", "STARCHORD_PORTAL_BASE_URL")
        buildConfigField("String", "PORTAL_BASE_URL", "\"$portalBaseUrl\"")

        // The portal itself is trusted separately. Only public HTTPS origins belong in the APK.
        val extraOrigins = (project.findProperty("starchord.apkOrigins") as? String
            ?: System.getenv("STARCHORD_APK_ORIGINS")).orEmpty().trim()
        val origin = Regex("https://[a-zA-Z0-9.-]+(:[0-9]{1,5})?/?", RegexOption.IGNORE_CASE)
        val origins = if (extraOrigins.isEmpty()) "" else extraOrigins.split(',').joinToString(",") { raw ->
            val value = raw.trim()
            require(origin.matches(value) && URI(value).let {
                !it.host.isNullOrEmpty() && !it.host.endsWith('.') && it.host.length <= 253 &&
                    (it.port == -1 || it.port in 1..65535)
            }) { "STARCHORD_APK_ORIGINS must contain comma-separated HTTPS origins without paths" }
            value
        }
        buildConfigField("String", "APK_ORIGINS", "\"$origins\"")

        val fixedFeedbackUrl = httpsUrl(project.findProperty("starchord.defaultFeedbackUrl") as? String
            ?: System.getenv("STARCHORD_DEFAULT_FEEDBACK_URL")
            ?: "$portalBaseUrl/api/feedback", "STARCHORD_DEFAULT_FEEDBACK_URL", allowPath = true)
        buildConfigField("String", "DEFAULT_FEEDBACK_URL", "\"$fixedFeedbackUrl\"")

        for (name in listOf("PRIVACY_POLICY_URL", "ACCOUNT_DELETION_URL")) {
            val key = "STARCHORD_$name"
            val url = System.getenv(key)?.takeIf { it.isNotBlank() }?.let {
                require(it.trim().startsWith("https://")) { "$key requires a lowercase https:// scheme" }
                httpsUrl(it, key, allowPath = true)
            }.orEmpty()
            buildConfigField("String", name, "\"$url\"")
        }

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFilePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (signRelease) signingConfigs.getByName("release") else null
        }
        create("store") {
            initWith(getByName("release"))
            signingConfig = null
            buildConfigField("boolean", "IN_APP_UPDATES", "false")
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = true
        disable += setOf(
            "GradleDependency",
            "NewerVersionAvailable",
            "AndroidGradlePluginVersion",
            "UnsafeOptInUsageError"
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core-music"))

    // Core AndroidX
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    // Compose Material 3
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    debugImplementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // AndroidX Media3 (ExoPlayer + MediaSessionService + OkHttp + Cache)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.common)
    implementation(libs.guava.android)
    implementation(libs.androidx.media3.database)
    implementation(libs.androidx.media3.datasource.okhttp)

    // Image loading (Coil 3)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    // Coroutines, Serialization & OkHttp
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.guava)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
}
