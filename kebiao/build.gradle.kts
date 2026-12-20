plugins {
    id("com.android.library")
}

android {
    namespace = "com.kebiao.app"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        buildConfigField("int", "VERSION_CODE", "37")
        buildConfigField("String", "VERSION_NAME", "\"2.0.0\"")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.webkit:webkit:1.10.0")
    implementation("com.google.android.material:material:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}