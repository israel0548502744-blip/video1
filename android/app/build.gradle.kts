plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.vidzy.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.vidzy.app"
        // Android 13+: Build.SOC_MODEL, ApplicationExitInfo, thermal headroom.
        minSdk = 33
        targetSdk = 35
        versionCode = (System.getenv("BUILD_NUMBER") ?: "1").toInt()
        versionName = "0.1"
        ndk { abiFilters += "arm64-v8a" }
        // The QNN runtime version below, shown in reports (ORT reports its own version itself).
        buildConfigField("String", "QNN_VERSION", "\"2.51.0\"")
        buildConfigField("String", "SDCPP_COMMIT", "\"25168e5\"")
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_static", "-DCMAKE_BUILD_TYPE=Release") } }
    }

    // Wan runs on the CPU through stable-diffusion.cpp (MIT), built from source with the NDK.
    ndkVersion = "27.2.12479018"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.31.6" } }

    // One fixed key for every CI build, so each APK installs as an update over the last one (models
    // stay). The key lives only in the repo's Actions secrets (VIDZY_KEYSTORE_B64, VIDZY_KEY_PASS),
    // never in the repository; without them the build falls back to the runner's random debug key.
    val fixedKey = System.getenv("VIDZY_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (fixedKey != null) create("fixed") {
            storeFile = fixedKey
            storePassword = System.getenv("VIDZY_KEY_PASS")
            keyAlias = "vidzy"
            keyPassword = System.getenv("VIDZY_KEY_PASS")
            storeType = "PKCS12"
        }
    }

    buildTypes {
        debug {
            if (fixedKey != null) signingConfig = signingConfigs.getByName("fixed")
        }
        release {
            isMinifyEnabled = false
            // A private test build: signed with the debug key so it installs over itself.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // QAIRT 2.49's QNN runtime for Neodragon (assets/qnn_runtime/<version>/), fetched by
    // native/fetch_qnn_runtime.py into the git-ignored third_party folder; absent in local builds.
    sourceSets.getByName("main").assets.srcDir("src/main/cpp/third_party/qnn_runtime_assets")

    // Model graphs are memory-mapped/opened by path; never compress them.
    androidResources { noCompress += listOf("onnx", "bin", "f32") }
    packaging {
        // QNN libraries must be real files on disk so the Hexagon skeleton libraries are found.
        jniLibs {
            useLegacyPackaging = true
            // Only the S25's Hexagon (V79) is used: the packs are compiled for SM8750 alone.
            // Other Hexagon versions, the legacy DSP and the GPU backend are left out (~60 MB).
            excludes += listOf(
                "**/libQnnHtpV66*", "**/libQnnHtpV68*", "**/libQnnHtpV69*", "**/libQnnHtpV73*",
                "**/libQnnHtpV75*", "**/libQnnHtpV81*", "**/libQnnDsp*", "**/libQnnGpu*",
            )
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("roborazzi.test.record", "true"); it.maxHeapSize = "3g"
                // Robolectric fetches its Android jar at test time; Central rate-limits, so use Google's mirror.
                it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

// Fetches stable-diffusion.cpp at the pinned commit before the native build (a no-op once present).
val fetchSdcpp by tasks.registering(Exec::class) {
    commandLine("bash", rootProject.file("../native/fetch_sdcpp.sh").absolutePath)
}
// Fetches the QNN SDK headers for Neodragon's NPU runner (vidzy_qnn). Optional: never fails the
// build; without them CMake skips the runner and the app says Neodragon can't run on this build.
val fetchQnnHeaders by tasks.registering(Exec::class) {
    commandLine("python3", rootProject.file("../native/fetch_qnn_headers.py").absolutePath)
    isIgnoreExitValue = true
}
// Fetches QAIRT 2.49's QNN runtime (4 files) for Neodragon. Optional like the headers: never fails the build.
val fetchQnnRuntime by tasks.registering(Exec::class) {
    commandLine("python3", rootProject.file("../native/fetch_qnn_runtime.py").absolutePath)
    isIgnoreExitValue = true
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach { dependsOn(fetchQnnRuntime) }
tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") }.configureEach { dependsOn(fetchSdcpp, fetchQnnHeaders) }

dependencies {
    // ONNX Runtime with the Qualcomm QNN execution provider, the same pair Sculpzy runs TripoSG with.
    implementation("com.microsoft.onnxruntime:onnxruntime-android-qnn:1.29.0")
    // QNN libraries; a context binary needs a runtime at least as new as the QAIRT that compiled it.
    implementation("com.qualcomm.qti:qnn-runtime:2.51.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.documentfile:documentfile:1.0.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.32.2")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.32.2")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
