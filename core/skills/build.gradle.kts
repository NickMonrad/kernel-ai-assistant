plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.kernel.ai.core.skills"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.useJUnitPlatform()
            // More than 10,000 tests run in one JVM. They fill the default 512 MB, and the timed tests then wait for the collector.
            it.maxHeapSize = "1g"
        }
    }

    // Router golden phrase table (#2623): one file, read by the JVM runner here and the device runner in :app.
    sourceSets.getByName("test") {
        resources.srcDir("src/sharedTest/resources")
        // #3064: the rows of RouterEmergencyCallDeviceTest. EmergencyDeviceRowsTest checks them on the JVM.
        resources.srcDir("src/androidTest/assets")
        java.srcDir("src/sharedTest/java")
        kotlin.srcDir("src/sharedTest/java")
    }
}

dependencies {
    implementation(project(":core:permissions"))
    implementation(project(":core:datetime"))
    implementation(project(":core:inference"))
    implementation(project(":core:memory"))

    // LiteRT-LM — needed for ToolSet, @Tool, @ToolParam annotations on KernelAIToolSet
    implementation(libs.litertlm.android)

    implementation(libs.core.ktx)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.play.services.location)
    implementation(libs.litert)
    implementation(libs.datastore.preferences)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.mockk)
    testImplementation(libs.coroutines.test)
    testImplementation("org.json:json:20240303")
    // Real Room and SQLite for JVM tests that run a skill on the memory DAO queries (#1828), as in :core:memory.
    testImplementation(libs.room.runtime)
    testImplementation("androidx.sqlite:sqlite-bundled-jvm:2.5.0")
    // #2706: ICU4J parses the Unicode property names the router regexes use (see RouterIcuCompatTest).
    testImplementation("com.ibm.icu:icu4j:79.1")

    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test:core:1.5.0")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
}
