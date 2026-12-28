plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "nawv.core.installer"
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
  api(project(":core:appops"))
  implementation(libs.androidx.core.ktx)
  api(libs.kotlinx.coroutines.android)
  api(libs.kotlinx.coroutines.core)
}
