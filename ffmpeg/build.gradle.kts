plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.foksa.cameravideoconverter.ffmpeg"
    compileSdk = 36
    defaultConfig {
        minSdk = 35
        ndk {
            abiFilters += "arm64-v8a"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":transcoder"))
    implementation(files("libs/ffmpeg-kit-next-8.1.1.aar"))
    // The local AAR has no POM, but FFmpegKit's exception path references this library.
    implementation(libs.smart.exception)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
}
