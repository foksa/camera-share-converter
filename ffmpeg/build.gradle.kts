plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.foksa.camerashareconverter.ffmpeg"
    compileSdk = 36
    defaultConfig {
        minSdk = 33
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
    implementation(project(":transcoder"))
    implementation(files("libs/ffmpeg-kit-next-8.1.1.aar"))
    implementation(libs.smart.exception)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
}
