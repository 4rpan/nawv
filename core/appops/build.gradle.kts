plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "nawv.core.appops"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    minSdk = 24
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
}

dependencies {
  // Intentionally pure Kotlin + coroutines only (no android.* APIs in source files)
  // so this package management contract can be reused directly on Linux Desktop.
  api(libs.kotlinx.coroutines.core)
}
