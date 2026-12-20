import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropsFile = System.getenv("KEYSTORE_PROPERTIES")
    ?.takeIf { it.isNotBlank() }
    ?.let { file(it) }
    ?: rootProject.file("keystore.properties")

val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

fun signingProp(propNames: List<String>, envName: String): String? {
    for (name in propNames) {
        val value = keystoreProps.getProperty(name)?.trim()
        if (!value.isNullOrEmpty()) return value
    }
    return System.getenv(envName)?.trim()?.takeIf { it.isNotEmpty() }
}

val releaseStorePath = signingProp(listOf("storeFile"), "KEYSTORE_FILE")
val releaseStorePassword = signingProp(listOf("storePassword"), "KEYSTORE_PASSWORD")
val releaseKeyAlias = signingProp(listOf("keyAlias", "alias"), "KEY_ALIAS")
val releaseKeyPassword = signingProp(listOf("keyPassword"), "KEY_PASSWORD")
val releaseKeystoreFile = releaseStorePath?.let { path ->
    val f = file(path)
    when {
        f.isAbsolute -> f
        keystorePropsFile.exists() && File(keystorePropsFile.parentFile, path).exists() ->
            File(keystorePropsFile.parentFile, path)
        else -> rootProject.file(path)
    }
}?.takeIf { it.exists() }
val hasReleaseSigning = releaseKeystoreFile != null &&
    releaseStorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null

android {
    namespace = "tv.playlist.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "tv.playlist.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 18
        versionName = "1.3.1"
        buildConfigField("String", "PLAYLIST_URL", "\"https://example.com/channels.m3u\"")
    }

    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    // Two distributions of the same app id and signing key:
    //  - github: sideload APKs published on GitHub Releases, with the in-app update check.
    //  - play: Google Play build, without REQUEST_INSTALL_PACKAGES and without the updater.
    flavorDimensions += "distribution"
    productFlavors {
        create("github") {
            dimension = "distribution"
            buildConfigField("boolean", "ENABLE_GITHUB_UPDATER", "true")
        }
        create("play") {
            dimension = "distribution"
            buildConfigField("boolean", "ENABLE_GITHUB_UPDATER", "false")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    sourceSets.getByName("main").assets.srcDir(rootProject.file("shared"))

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        disable += setOf("UsesCleartextTraffic")
        abortOnError = true
        checkReleaseBuilds = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/LICENSE.md",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/NOTICE.md",
                "META-INF/INDEX.LIST",
            )
        }
    }
}

dependencies {
    val media3 = "1.11.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-exoplayer-rtsp:$media3")
    implementation("androidx.tvprovider:tvprovider:1.1.0")
    implementation("androidx.work:work-runtime:2.10.5")
    testImplementation("junit:junit:4.13.2")
    // Real org.json for JVM unit tests (the android.jar stub throws "not mocked").
    testImplementation("org.json:json:20250517")
}
