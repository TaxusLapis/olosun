plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.taxuslapis.olosun"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "io.github.taxuslapis.olosun"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_shared" } }
    }
    buildFeatures { prefab = true; compose = true }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
        }
    }
}

dependencies {
    implementation("com.google.oboe:oboe:1.11.2")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("org.androidaudioplugin:androidaudioplugin:0.12.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517") // the JVM stand-in for Android's built-in org.json
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("junit:junit:4.13.2")
}
