plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Public install identity. Source packages retain the dev.trafficlight.app
// namespace for source compatibility; user-visible strings are owned by
// Android resources under src/main/res/values/strings.xml.
val ledgerApplicationId = providers.gradleProperty("netrecorder.applicationId").get()
val ledgerVersionName = providers.gradleProperty("netrecorder.versionName").get()
val ledgerVersionCode = providers.gradleProperty("netrecorder.versionCode").get().toInt()

// Release-key material is supplied only through the build environment. The
// values are never read from repository files or Gradle properties. When no
// release-signing variables are present, Gradle leaves the release APK
// unsigned; it never substitutes the debug key.
val releaseKeystorePath = providers.environmentVariable("NETRECORDER_KEYSTORE_PATH").orNull?.takeIf(String::isNotBlank)
val releaseKeystorePassword = providers.environmentVariable("NETRECORDER_KEYSTORE_PASSWORD").orNull?.takeIf(String::isNotBlank)
val releaseKeyAlias = providers.environmentVariable("NETRECORDER_KEY_ALIAS").orNull?.takeIf(String::isNotBlank)
val releaseSigningValues = listOf(releaseKeystorePath, releaseKeystorePassword, releaseKeyAlias)
val hasReleaseSigning = releaseSigningValues.all { it != null }
if (releaseSigningValues.any { it != null } && !hasReleaseSigning) {
    throw GradleException(
        "Incomplete netrecorder release signing environment: set NETRECORDER_KEYSTORE_PATH, " +
            "NETRECORDER_KEYSTORE_PASSWORD, and NETRECORDER_KEY_ALIAS together.",
    )
}

android {
    namespace = "dev.trafficlight.app"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = ledgerApplicationId
        minSdk = 28
        targetSdk = 37
        versionCode = ledgerVersionCode
        versionName = ledgerVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            // A production signature is used only when all three environment
            // variables are present. Otherwise the APK remains unsigned.
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.create("release") {
                    storeFile = file(releaseKeystorePath!!)
                    storePassword = releaseKeystorePassword
                    keyAlias = releaseKeyAlias
                    keyPassword = releaseKeystorePassword
                }
                signingConfigs.getByName("release")
            } else {
                null
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/**/LICENSE.txt",
                "META-INF/*.version",
                "kotlin/**",
                "DebugProbesKt.bin",
            )
        }
    }
}

dependencies {
    implementation(project(":ledger-android"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.window.window)
    implementation(libs.androidx.glance.appwidget)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
