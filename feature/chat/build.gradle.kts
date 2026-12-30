plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.kernel.ai.feature.chat"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
            // The test worker JVM does not inherit org.gradle.jvmargs; at the default heap the 1,300-test suite ran out of
            // Java heap in CI (#2410). The fixed prompt and tool declarations are cached, but the suite still needs this room.
            it.maxHeapSize = "3g"
            // Finished test classes leave memory behind, and at 2,700 tests one JVM ran out of heap again, and at 2,940 with a new one every 40 classes too.
            it.forkEvery = 20L
        }
    }
    // The androidTest APK carries :core:memory and :core:voice → :core:executorch (fbjni), which
    // both ship libc++_shared.so; keep :core:memory's copy, as :app does (see app/build.gradle.kts).
    packaging {
        jniLibs {
            pickFirsts += setOf("lib/arm64-v8a/libc++_shared.so", "lib/x86_64/libc++_shared.so")
        }
    }
}

dependencies {
    implementation(project(":core:ui"))
    implementation(project(":core:datetime"))
    implementation(project(":core:inference"))
    implementation(project(":core:memory"))
    implementation(project(":core:voice"))
    implementation(project(":core:skills"))
    implementation(project(":core:model-availability"))
    implementation(project(":core:permissions"))

    // LiteRT-LM — needed to resolve ToolProvider / ToolSet types at compile time
    implementation(libs.litertlm.android)

    // Compose
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.process)

    // Hilt
    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.compiler)

    debugImplementation(libs.compose.ui.tooling)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test:rules:1.5.0")
    androidTestImplementation(libs.compose.material.icons)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.mockk)
    testImplementation(libs.coroutines.test)
    testImplementation("org.json:json:20240303")

    implementation("sh.calvin.reorderable:reorderable:2.4.3")
}
