plugins { id("com.android.application") }
android {
    namespace = "com.nayem.dynamicnotch"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.nayem.dynamicnotch"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
        ndk { abiFilters += "arm64-v8a" }
    }
    buildTypes { debug { isMinifyEnabled = false }; release { isMinifyEnabled = false } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    packaging { jniLibs { useLegacyPackaging = true } }
    // Source isolation: only this app's Java + resources compile, even
    // when CI hosts the project on a branch of another repository.
    sourceSets {
        getByName("main") {
            java { include("com/nayem/dynamicnotch/**") }
            res.setSrcDirs(listOf("src/main/res-notch"))
        }
    }
}
dependencies { }

// Rust core is compiled as part of the Gradle build (GitHub Actions
// runner provides cargo/rustup + Android SDK/NDK), so any standard
// Android CI workflow produces the full APK with libnotchcore.so.
// cargo test runs first; the build fails if Rust tests fail or the
// .so is missing.
val buildRustCore = tasks.register<Exec>("buildRustCore") {
    workingDir = rootProject.projectDir
    inputs.dir("rust/notchcore/src")
    inputs.file("rust/notchcore/Cargo.toml")
    outputs.file("app/src/main/jniLibs/arm64-v8a/libnotchcore.so")
    commandLine("bash", "-euo", "pipefail", "-c", """
        echo "== Rust core: cargo test (host) =="
        cd rust/notchcore
        cargo test -- --nocapture
        echo "== Rust core: build arm64 .so =="
        rustup target add aarch64-linux-android || true
        SDK_HOME="${'$'}{ANDROID_HOME:-${'$'}{ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
        NDK="${'$'}{ANDROID_NDK_HOME:-}"
        if [ -z "${'$'}NDK" ] || [ ! -d "${'$'}NDK" ]; then
          NDK=${'$'}(ls -d "${'$'}SDK_HOME"/ndk/* 2>/dev/null | sort -V | tail -1 || true)
        fi
        if [ -z "${'$'}NDK" ] || [ ! -d "${'$'}NDK" ]; then
          SDKMANAGER=${'$'}(find "${'$'}SDK_HOME/cmdline-tools" -name sdkmanager -type f | sort | head -1)
          yes | "${'$'}SDKMANAGER" --licenses > /dev/null || true
          "${'$'}SDKMANAGER" "ndk;26.3.11579264"
          NDK="${'$'}SDK_HOME/ndk/26.3.11579264"
        fi
        echo "NDK: ${'$'}NDK"
        TOOLCHAIN="${'$'}NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
        export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="${'$'}TOOLCHAIN/aarch64-linux-android26-clang"
        export CC_aarch64_linux_android="${'$'}TOOLCHAIN/aarch64-linux-android26-clang"
        export AR_aarch64_linux_android="${'$'}TOOLCHAIN/llvm-ar"
        cargo build --release --target aarch64-linux-android
        mkdir -p ../../app/src/main/jniLibs/arm64-v8a
        cp target/aarch64-linux-android/release/libnotchcore.so ../../app/src/main/jniLibs/arm64-v8a/libnotchcore.so
        ls -la ../../app/src/main/jniLibs/arm64-v8a/
        test -s ../../app/src/main/jniLibs/arm64-v8a/libnotchcore.so
    """.trimIndent())
}
tasks.named("preBuild") { dependsOn(buildRustCore) }
