import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// App parameters: -P gradle property > environment variable > app.properties > neutral default.
val appFile = Properties().apply {
    rootProject.file("app.properties").takeIf { it.exists() }?.reader()?.use { load(it) }
}
fun appParam(key: String, default: String): String =
    (findProperty(key) as String?)
        ?: System.getenv(key)?.takeIf { it.isNotBlank() }
        ?: appFile.getProperty(key)
        ?: default

// Release signing: environment variables > keystore.properties (git-ignored) > unsigned.
val signingProps = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.reader()?.use { load(it) }
}
fun signing(envName: String, propName: String): String? =
    System.getenv(envName)?.takeIf { it.isNotBlank() } ?: signingProps.getProperty(propName)
val signingStoreFile = signing("SIGNING_KEYSTORE", "storeFile")

android {
    namespace = "app.example.pricetracker"
    compileSdk = 37

    defaultConfig {
        applicationId = appParam("APP_ID", "app.example.pricetracker")
        minSdk = 26
        targetSdk = 37
        versionCode = appParam("APP_VERSION_CODE", "1").toInt()
        versionName = appParam("APP_VERSION_NAME", "0.1.0")
        resValue("string", "app_name", appParam("APP_NAME", "Price Tracker"))
        // Shown in Settings > About. Blank hides the link. Only http(s) URLs are opened by the app.
        buildConfigField("String", "APP_URL", "\"" + appParam("APP_URL", "").replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
    }

    signingConfigs {
        if (signingStoreFile != null) {
            create("release") {
                storeFile = rootProject.file(signingStoreFile)
                storePassword = signing("SIGNING_STORE_PASSWORD", "storePassword")
                keyAlias = signing("SIGNING_KEY_ALIAS", "keyAlias")
                keyPassword = signing("SIGNING_KEY_PASSWORD", "keyPassword")
            }
        }
    }

    // Two flavours of one app (same applicationId, same data; updating from one to the other keeps everything):
    //  - offline: the original, no INTERNET permission, no network code. This is the default.
    //  - sync: adds the INTERNET permission and the sync client (src/sync). It talks only to the server the user enters.
    flavorDimensions += "mode"
    productFlavors {
        create("offline") { dimension = "mode"; isDefault = true }
        create("sync") { dimension = "mode" }
    }

    buildTypes {
        // Opt-in dev build (make dev / install-dev): DEV_BUILD=true installs next to the real app with its own name and data.
        debug {
            // Dev builds get a per-flavour id and name (see androidComponents below), so offline dev, sync dev and
            // the real app can all be installed at once.
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        compose = true
        resValues = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Languages shipped: English (default) and Spanish. Keep in sync with res/xml/locales_config.xml.
    androidResources { localeFilters += listOf("en", "es") }

    testOptions { unitTests.isIncludeAndroidResources = true }
}

kotlin { jvmToolchain(17) }

// DEV_BUILD=true (debug only): applicationId <APP_ID>.dev.<flavour> and the name "<APP_NAME> Dev <Flavour>".
androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        if (appParam("DEV_BUILD", "false").toBoolean()) {
            val flavour = variant.flavorName.orEmpty()
            variant.applicationId.set(variant.applicationId.get() + ".dev." + flavour)
            variant.resValues.put(
                variant.makeResValueKey("string", "app_name"),
                com.android.build.api.variant.ResValue(appParam("APP_NAME", "Price Tracker") + " Dev " + flavour.replaceFirstChar { it.uppercase() }),
            )
        }
    }
}

// A release build without signing details would silently produce an unsigned artifact; refuse instead.
gradle.taskGraph.whenReady {
    val releaseRequested = allTasks.any { it.path.startsWith(":app:assemble") && it.path.endsWith("Release") || it.path.startsWith(":app:bundle") && it.path.endsWith("Release") }
    if (releaseRequested && signingStoreFile == null) {
        throw GradleException(
            "Release signing is not configured: set SIGNING_KEYSTORE (+ SIGNING_STORE_PASSWORD, " +
                "SIGNING_KEY_ALIAS, SIGNING_KEY_PASSWORD) or create keystore.properties.",
        )
    }
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.appcompat)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.navigation.compose)
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    implementation(libs.mlkit.barcode)
    implementation(libs.mlkit.text)
    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    // The sync flavour only: synckit-android brings the network code, WorkManager and the INTERNET permission.
    "syncImplementation"(libs.synckit.android)
    "syncImplementation"(libs.work.runtime) // to cancel the old client's scheduled work
    "syncImplementation"(libs.room.runtime) // synckit's adapters work on the app's Room database
    ksp(libs.hilt.compiler)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.room.runtime)
    testImplementation(libs.datastore.preferences)
}
