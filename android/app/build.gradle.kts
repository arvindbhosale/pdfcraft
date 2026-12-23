import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val repository: File = rootDir.parentFile

/** The workspace version, `major.minor.patch`, so the app and its PDF core always agree. */
val craftVersion: String = Regex("""(?m)^version = "(\d+\.\d+\.\d+)"""")
    .find(repository.resolve("Cargo.toml").readText())?.groupValues?.get(1)
    ?: error("no workspace version in Cargo.toml")

android {
    namespace = "com.arvindbhosale.pdfcraft"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.arvindbhosale.pdfcraft"
        minSdk = 26
        targetSdk = 36
        // Every build must be installable over the last one; CI passes its run number.
        versionCode = (findProperty("versionCode") as String?)?.toInt() ?: 1
        // The number tells two releases of the same PdfCraft version apart.
        versionName = "$craftVersion.$versionCode"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // Google sign-in is tied to this key, so it lives outside the repository.
        System.getenv("PDFCRAFT_KEYSTORE")?.takeIf { it.isNotEmpty() }?.let { path ->
            create("release") {
                storeFile = file(path)
                storePassword = System.getenv("PDFCRAFT_KEYSTORE_PASSWORD")
                keyAlias = "pdfcraft"
                keyPassword = System.getenv("PDFCRAFT_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        // The PDF core is a program the app starts, so it must exist as a file on the phone:
        // Android runs programs only from the folder it extracts native libraries to.
        jniLibs.useLegacyPackaging = true
        // Rust's release profile already strips what isn't needed.
        jniLibs.keepDebugSymbols += "**/libpdfcraft_mobile.so"
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        allWarningsAsErrors = false
    }
}

/** The launcher artwork comes from `assets/app-icon`, so there is no second copy to keep in step. */
abstract class LauncherArtwork : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val source: RegularFileProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun copy() {
        val folder = output.dir("drawable-nodpi").get().asFile.apply { mkdirs() }
        source.get().asFile.copyTo(folder.resolve("launcher_artwork.png"), overwrite = true)
    }
}

val launcherArtwork = tasks.register<LauncherArtwork>("launcherArtwork") {
    source = repository.resolve("assets/app-icon/hicolor/512x512/apps/ai.storyteller.pdfcraft.png")
}

androidComponents.onVariants { variant ->
    variant.sources.res?.addGeneratedSourceDirectory(launcherArtwork, LauncherArtwork::output)
}

/** `src/main/jniLibs` is filled by `android/build-core.sh`; without it the app would start and then fail. */
val checkCore = tasks.register("checkCore") {
    val libraries = layout.projectDirectory.dir("src/main/jniLibs").asFile
    doLast {
        check(libraries.walk().any { it.name == "libpdfcraft_mobile.so" }) { "The PDF core is missing: run android/build-core.sh first" }
    }
}
tasks.named("preBuild") { dependsOn(checkCore) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    // Camera scanning with edge detection, and the Google account and Drive consent.
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    // Reading QR codes with the camera, and making them or finding them in a picture.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("com.google.zxing:core:3.6.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // The JVM tests' own org.json: Android's is only a stub there.
    testImplementation("org.json:json:20250517")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.10.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
