plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "app.bolipi.speech"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=none" } }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    buildFeatures { aidl = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // models are read whole; compressing them again only costs start-up time
    androidResources { noCompress += listOf("onnx", "bin") }
    testOptions.unitTests.all {
        // The engine tests run on the PC against tools/build-host.sh's library; without it they are skipped.
        it.systemProperty("java.library.path", file("build/host").absolutePath)
        it.systemProperty("bolipi.models", rootProject.file("models-cache").absolutePath)
        it.systemProperty("bolipi.clips", (findProperty("bolipi.clips") ?: "").toString())
        it.systemProperty("bolipi.sentences", (findProperty("bolipi.sentences") ?: "").toString())
        it.testLogging { showStandardStreams = true }
    }
    lint { warningsAsErrors = true; disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion") }
}

kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }

dependencies {
    implementation(libs.androidx.core)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
