plugins {
    id("com.android.application") version "9.5.2"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
    id("com.google.devtools.ksp") version "2.2.10-2.0.2"
}

val cloudHost = providers.gradleProperty("cloudHost").orNull ?: ""
require(cloudHost.matches(Regex("[0-9.:]*")))
val preview = providers.gradleProperty("localPreview").isPresent
if (preview) require(cloudHost.isEmpty() && providers.gradleProperty("pilot").isPresent)
val replaceStudio = providers.gradleProperty("replaceStudio").isPresent
if (replaceStudio) require(cloudHost.isNotEmpty() && providers.gradleProperty("pilot").isPresent)
android {
    namespace = "cn.mastery.study"
    compileSdk = 37
    defaultConfig {
        applicationId = "cn.mastery.study"
        minSdk = 26
        targetSdk = 37
        buildConfigField("String", "CLOUD_HOST", "\"" + cloudHost + "\"")
        manifestPlaceholders["appTitle"] = when {
            preview -> "学有所成·体验版"
            providers.gradleProperty("studio").isPresent -> "学有所成·本地"
            else -> "学有所成"
        }
        versionCode = if (replaceStudio) 32 else 31
        versionName = "0.23.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    if (providers.gradleProperty("pilot").isPresent) {
        if (cloudHost.isNotEmpty()) {
            sourceSets.getByName("release").res.setSrcDirs(listOf("src/cloud/res", rootProject.file("../deploy/local/cloud/res")))
        }
        val secret = rootProject.file("../deploy/local/key.pass").readText().trim()
        val pilotKey = signingConfigs.create("pilot") {
            storeFile = rootProject.file("../deploy/local/trial.p12")
            storePassword = secret
            keyAlias = "trial"
            keyPassword = secret
        }
        buildTypes.getByName("release") {
            signingConfig = pilotKey
            applicationIdSuffix = when {
                preview -> ".preview.studio"
                replaceStudio -> ".trial.studio"
                cloudHost.isNotEmpty() -> if (providers.gradleProperty("cloudTest").isPresent) ".cloud.lab" else ".cloud"
                providers.gradleProperty("studio").isPresent -> ".trial.studio"
                providers.gradleProperty("weekTest").isPresent -> ".trial.rehearsal"
                providers.gradleProperty("weekPilot").isPresent -> ".trial.week"
                else -> ".trial"
            }
        }
        testBuildType = "release"
    } else if (providers.gradleProperty("integration").isPresent) {
        sourceSets.getByName("androidTest").assets.apply {
            if (providers.gradleProperty("synthetic").isPresent) {
                setSrcDirs(emptyList<String>())
            } else {
                srcDir("../../docs/P09")
                srcDir("../../docs/P11/sample")
            }
        }
        buildTypes.getByName("debug") { applicationIdSuffix = ".integration" }
    }
}

dependencies {
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("androidx.room:room-runtime:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.ui:ui:1.11.2")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.11.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
