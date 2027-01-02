import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

plugins {
    id("com.android.application")
}

abstract class SyncBackgroundSources : DefaultTask() {
    @get:InputDirectory abstract val sourceDir: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copySources() {
        val names = listOf(
            "BackgroundDisplayPurpose.kt",
            "MainDisplayState.kt",
            "DisplayWake.kt",
            "DisplayAwake.kt",
            "ScreenOffFocus.kt",
            "PrivilegedShellContext.kt",
            "ScreenOffFocusProbeMain.kt",
            "VirtualDisplayPowerRig.kt",
        )
        val outPkg = outputDir.get().asFile.resolve("io/github/ccch1mneyyy/dsh_app/phone/background")
        outPkg.deleteRecursively()
        outPkg.mkdirs()
        val srcRoot = sourceDir.get().asFile
        for (name in names) {
            val file = srcRoot.resolve(name)
            check(file.isFile) { "Missing production source: $file" }
            file.copyTo(outPkg.resolve(name), overwrite = true)
        }
    }
}

val syncProductionBackgroundSources = tasks.register<SyncBackgroundSources>("syncProductionBackgroundSources") {
    sourceDir.set(rootProject.file("../../app/android/app/src/main/kotlin/io/github/ccch1mneyyy/dsh_app/phone/background"))
    outputDir.set(layout.buildDirectory.dir("generated/dsh-bg-src"))
}

android {
    namespace = "io.github.ccch1mneyyy.dsh_app.vde2e"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.ccch1mneyyy.dsh_app.vde2e"
        minSdk = 26
        targetSdk = 28
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    useLibrary("android.test.base")
    useLibrary("android.test.runner")

    testOptions {
        animationsDisabled = true
    }
}

androidComponents {
    onVariants(androidComponents.selector().all()) { variant ->
        variant.sources.kotlin?.addGeneratedSourceDirectory(
            syncProductionBackgroundSources,
            SyncBackgroundSources::outputDir,
        )
    }
}

dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
