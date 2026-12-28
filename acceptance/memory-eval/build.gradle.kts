plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

/**
 * The commit this APK is built from. "-dirty" marks uncommitted changes, so the evidence step refuses a run from such a build.
 * The run records this value (RunInfo.commit), so the report names the code it ran.
 */
val memoryEvalGitSha: String by lazy {
    fun git(vararg args: String) = providers.exec {
        commandLine("git", *args)
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim()
    val head = git("rev-parse", "HEAD").ifEmpty { "unknown" }
    if (git("status", "--porcelain").isNotEmpty()) "$head-dirty" else head
}

android {
    namespace = "com.kernel.ai.memoryeval"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "ai.jandal.assistant.debug.memoryeval"
        testApplicationId = "ai.jandal.assistant.debug.memoryeval.test"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = "0.1.0-memoryeval"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GIT_SHA", "\"$memoryEvalGitSha\"")
    }

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests.all { it.useJUnitPlatform() }
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":core:inference"))
    implementation(project(":core:memory"))
    // The production chat-summary filters (#2922, #2981) live here; the eval uses the same ones as the app.
    implementation(project(":core:skills"))
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.mockk)
    testImplementation(libs.coroutines.test)
    // Real org.json for JVM tests; the phone has its own.
    testImplementation("org.json:json:20240303")

    androidTestImplementation(libs.test.runner)
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
}
