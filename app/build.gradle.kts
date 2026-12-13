plugins {
    id("com.android.application") version "8.13.1"
    id("org.jetbrains.kotlin.android") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

val androidNdkVersion = "28.2.13676358"
val minimumAndroidSdk = 24
val rustTarget = "aarch64-linux-android"

android {
    namespace = "app.ehviewer.nativeclient"
    compileSdk = 36
    ndkVersion = androidNdkVersion

    defaultConfig {
        applicationId = "app.ehviewer.nativeclient"
        minSdk = minimumAndroidSdk
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = 1
        versionName = "0.1.0"
        ndk {
            abiFilters += "arm64-v8a"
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

    // Keep the inherited Java source tree outside the APK during migration.
    sourceSets["main"].java.setSrcDirs(emptyList<String>())
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("rustJniLibs"))
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

val coreDirectory = rootProject.layout.projectDirectory.dir("core")
val cargoTargetDirectory = layout.buildDirectory.dir("cargo")
val nativeLibrary = cargoTargetDirectory.map { it.file("$rustTarget/release/libehviewer_core.so") }
val sdkDirectory = androidComponents.sdkComponents.sdkDirectory

val buildRust by tasks.registering(Exec::class) {
    group = "build"
    description = "Build the EHViewer Rust core for Android arm64."
    inputs.dir(coreDirectory.dir("src"))
    inputs.files(coreDirectory.file("Cargo.toml"), coreDirectory.file("Cargo.lock"))
    inputs.file(rootProject.layout.projectDirectory.file("rust-toolchain.toml"))
    inputs.property("androidNdkVersion", androidNdkVersion)
    inputs.property("minimumAndroidSdk", minimumAndroidSdk)
    outputs.file(nativeLibrary)
    workingDir(coreDirectory)

    val rustupCargo = File(System.getProperty("user.home"), ".cargo/bin/cargo")
    val cargoExecutable = if (rustupCargo.isFile) rustupCargo.absolutePath else "cargo"
    commandLine(cargoExecutable, "build", "--locked", "--release", "--target", rustTarget)

    doFirst {
        val toolchains = sdkDirectory.get().asFile
            .resolve("ndk/$androidNdkVersion/toolchains/llvm/prebuilt")
        val compilerName = "aarch64-linux-android$minimumAndroidSdk-clang"
        val linker = toolchains.listFiles().orEmpty()
            .map { it.resolve("bin/$compilerName") }
            .firstOrNull { it.canExecute() }
            ?: throw GradleException("Android NDK $androidNdkVersion linker is missing from $toolchains")
        environment("CARGO_TARGET_DIR", cargoTargetDirectory.get().asFile.absolutePath)
        environment("CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER", linker.absolutePath)
        environment("CC_aarch64_linux_android", linker.absolutePath)
        environment("AR_aarch64_linux_android", linker.parentFile.resolve("llvm-ar").absolutePath)
    }
}

val packageRust by tasks.registering(Sync::class) {
    dependsOn(buildRust)
    from(nativeLibrary)
    into(layout.buildDirectory.dir("rustJniLibs/arm64-v8a"))
}

tasks.named("preBuild") {
    dependsOn(packageRust)
}
