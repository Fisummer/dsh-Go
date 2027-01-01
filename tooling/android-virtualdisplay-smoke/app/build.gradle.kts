plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.fisummer.virtualdisplaysmoke"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.fisummer.virtualdisplaysmoke"
        minSdk = 26
        targetSdk = 28
        testInstrumentationRunner = "android.test.InstrumentationTestRunner"
    }

    useLibrary("android.test.base")
    useLibrary("android.test.runner")

    testOptions {
        animationsDisabled = true
    }
}
