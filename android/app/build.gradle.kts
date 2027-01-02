plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release signing comes from the environment, so no key or password is ever stored in the repository.
// Without it `assembleRelease` still works and leaves an unsigned APK.
val releaseKeystore: String? = System.getenv("CONCORD_SURGE_KEYSTORE")
val configuredVersionCode: Int = (
    providers.gradleProperty("versionCode").orNull
        ?: System.getenv("CONCORD_VERSION_CODE")
    )?.toIntOrNull() ?: 11
val configuredVersionName: String = (
    providers.gradleProperty("versionName").orNull
        ?: System.getenv("CONCORD_VERSION_NAME")
    )?.trim()?.takeIf { it.isNotEmpty() } ?: "1.1.0"
val configuredGithubRepo: String = (
    providers.gradleProperty("githubRepo").orNull
        ?: System.getenv("CONCORD_GITHUB_REPO")
    )?.trim()?.takeIf { it.isNotEmpty() } ?: "DaqiGit/concord-surge"

android {
    namespace = "io.concordsurge"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "io.concordsurge"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = configuredVersionCode
        versionName = configuredVersionName
        buildConfigField("String", "GITHUB_REPO", "\"$configuredGithubRepo\"")

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("CONCORD_SURGE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("CONCORD_SURGE_KEY_ALIAS")
                keyPassword = System.getenv("CONCORD_SURGE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            val signWithDebug = providers.gradleProperty("signReleaseWithDebug").orNull.equals("true", ignoreCase = true)
            signingConfig = signingConfigs.findByName("release")
                ?: if (signWithDebug) signingConfigs.getByName("debug") else null
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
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

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        // Stored, not deflated. A compressed dex may have to be unpacked into private anonymous
        // memory, which cost the :core process about 55 MB; a stored one is mapped from the APK.
        dex {
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "DebugProbesKt.bin"
            excludes += "kotlin/**/*.kotlin_builtins"
            excludes += "kotlin-tooling-metadata.json"
            excludes += "META-INF/*.version"
            excludes += "META-INF/version-control-info.textproto"
        }
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose_compiler_config.conf"))
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":core"))
    implementation(project(":scripting"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
