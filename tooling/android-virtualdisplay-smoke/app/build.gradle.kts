plugins {
    id("com.android.application")
}

dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}

android {
    namespace = "io.github.fisummer.virtualdisplaysmoke"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.fisummer.virtualdisplaysmoke"
        minSdk = 26
        targetSdk = 28
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    useLibrary("android.test.base")
    useLibrary("android.test.runner")

    testOptions {
        animationsDisabled = true
    }
}
