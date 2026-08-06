plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

fun runGitCommand(vararg args: String): String? = runCatching {
    ProcessBuilder(listOf("git") + args)
        .redirectErrorStream(true)
        .start()
        .let { process ->
            val output = process.inputStream.bufferedReader().readText().trim()
            if (process.waitFor() == 0 && output.isNotBlank()) output else null
        }
}.getOrNull()

val gitHash: String by lazy { runGitCommand("rev-parse", "--short", "HEAD") ?: "unknown" }
val gitBranch: String by lazy {
    val url = runGitCommand("remote", "get-url", "origin")
        ?: "https://github.com/0xMlyr/xiaomi17pro-subscreen-dashboard.git"
    val branch = runGitCommand("branch", "--show-current") ?: "main"
    """github\.com[:/](.+?)(\.git)?$""".toRegex().find(url)?.groupValues?.get(1)
        .orEmpty() + "/" + branch
}
val gitCommitCount: Int by lazy { runGitCommand("rev-list", "--count", "HEAD")?.toIntOrNull() ?: 0 }
val gitVersionCode: Int by lazy { 4 + gitCommitCount }

android {
    namespace = "top.mlyr.rearsurface"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "top.mlyr.rearsurface"
        minSdk = 31
        targetSdk = 36
        versionCode = gitVersionCode
        versionName = "1.0.0"

        ndk {
            // Only ship the ABI actually used by the target device.
            abiFilters += listOf("arm64-v8a")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GIT_HASH", "\"$gitHash\"")
        buildConfigField("String", "GIT_BRANCH", "\"$gitBranch\"")
        buildConfigField("int", "BUILD_NUMBER", "$gitVersionCode")
        buildConfigField("String", "BUILD_CHANNEL", "\"dev\"")
        buildConfigField("String", "VERSION_CODENAME", "\"RearSurface\"")
    }

    buildTypes {
        debug {
            optimization {
                enable = true
            }
        }
        release {
            optimization {
                enable = true
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    compileOnly(files("libs/xposed-api-stubs.jar"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material.icons.core)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.miuix.ui)
    implementation(libs.miuix.icons)
    implementation(libs.miuix.blur)
    implementation(libs.haze)
    implementation(libs.backdrop)
    implementation(libs.capsule)
    implementation(libs.okhttp)
    implementation("app.rive:rive-android:9.13.2")
    implementation("androidx.startup:startup-runtime:1.1.1")
    implementation("com.google.zxing:core:3.5.3")
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(libs.junit)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.ext.junit)
}
