plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.kotlin.serialization)
}

android {
  namespace = "com.frogpond.compiler"
  compileSdk {
    version = release(37) {
      minorApiLevel = 0
    }
  }

  defaultConfig {
    minSdk = 30
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    consumerProguardFiles("consumer-rules.pro")
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  androidResources {
    // Use .tgz (not .tar.gz, which aapt2 automatically gunzips into a 72 MB .tar!) and store uncompressed
    noCompress += "tgz"
  }

  packaging {
    jniLibs {
      // Required so Android PackageManager extracts liblilypond.so to nativeLibraryDir with +x permissions
      useLegacyPackaging = true
      // Pre-stripped (`llvm-strip --strip-unneeded`) and 16 KB page-aligned in CI; preserve byte-for-byte
      keepDebugSymbols += "**/liblilypond.so"
    }
  }
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  implementation(libs.androidx.core.ktx)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.serialization.json)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)

  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.kotlinx.coroutines.test)
}
