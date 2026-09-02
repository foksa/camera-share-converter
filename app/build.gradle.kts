import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.ksp)
}

// Release builds are signed with a private upload key described by keystore.properties in the
// repository root. Both that file and the keystore itself stay out of git. There is deliberately
// no debug-key fallback, because a release artifact signed with the debug key is rejected by Play
// and is easy to ship by accident.
val keystorePropertiesFile = rootProject.file("keystore.properties")

// CI builds a release bundle purely to verify its contents, and has no access to the private key.
// -PallowUnsignedRelease=true produces an unsigned bundle for that purpose. It cannot be published,
// and it still never uses the debug key, so the guarantee above is intact.
val allowUnsignedRelease = providers.gradleProperty("allowUnsignedRelease").orNull.toBoolean()

val releaseSigningRequested = gradle.startParameter.taskNames.any { requested ->
    val task = requested.substringAfterLast(':')
    task == "build" || task == "assemble" || task == "bundle" ||
        task.startsWith("assembleRelease") || task.startsWith("bundleRelease") ||
        task.startsWith("packageRelease") || task.startsWith("installRelease")
}

fun loadKeystoreProperties(): Properties {
    if (!keystorePropertiesFile.exists()) {
        throw GradleException(
            """
            Release signing is not configured, so this build was stopped instead of falling back
            to the debug key.

            Create ${keystorePropertiesFile.absolutePath} containing:

                storeFile=/absolute/path/to/camera-video-converter-upload.jks
                storePassword=<keystore password>
                keyAlias=upload
                keyPassword=<key password>

            Never commit that file or the keystore.

            To build an unsigned release bundle for verification only, pass
            -PallowUnsignedRelease=true. That artifact cannot be published.
            """.trimIndent(),
        )
    }
    return Properties().apply { keystorePropertiesFile.inputStream().use(::load) }
}

fun Properties.require(key: String): String =
    getProperty(key)?.takeIf { it.isNotBlank() }
        ?: throw GradleException("keystore.properties has no value for '$key'.")


android {
    namespace = "dev.foksa.cameravideoconverter"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.foksa.cameravideoconverter"
        minSdk = 35
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        create("release") {
            if (!allowUnsignedRelease && (releaseSigningRequested || keystorePropertiesFile.exists())) {
                val properties = loadKeystoreProperties()
                val configured = properties.require("storeFile")
                    .replaceFirst(Regex("^~"), System.getProperty("user.home"))
                val keystore = rootProject.file(configured)
                if (!keystore.isFile) {
                    throw GradleException("Keystore not found at ${keystore.absolutePath}.")
                }
                storeFile = keystore
                storePassword = properties.require("storePassword")
                keyAlias = properties.require("keyAlias")
                keyPassword = properties.require("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = if (allowUnsignedRelease) null else signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging.resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":transcoder"))
    implementation(project(":ffmpeg"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
