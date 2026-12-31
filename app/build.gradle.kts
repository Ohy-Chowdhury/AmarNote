plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.khata"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.khata"
        minSdk = 29
        targetSdk = 35
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toInt() ?: 1
        versionName = "0.2"
    }
    signingConfigs {
        getByName("debug") {
            System.getenv("KEY_PASSWORD")?.takeIf { it.isNotEmpty() }?.let {
                storeFile = rootProject.file("khata.p12")
                storePassword = it
                keyAlias = "khata"
                keyPassword = it
            }
        }
    }
    buildTypes {
        getByName("release") { signingConfig = signingConfigs.getByName("debug") }
    }
    lint { checkReleaseBuilds = false }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.input:input-motionprediction:1.0.0")
    implementation(platform("androidx.compose:compose-bom:2025.01.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    listOf("authoring", "brush", "rendering", "strokes").forEach {
        implementation("androidx.ink:ink-$it:1.0.0")
    }
}
