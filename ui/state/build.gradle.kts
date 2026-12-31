plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "nawv.ui.state"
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
  api(project(":core:model"))
  api(project(":core:datastore"))
  api(project(":core:signing"))
  api(project(":core:appops"))
  api(project(":core:installer"))
  api(libs.androidx.core.ktx)
  api(libs.androidx.lifecycle.viewmodel.compose)
  api(libs.androidx.lifecycle.runtime.ktx)
  api(libs.kotlinx.coroutines.android)
  api(libs.kotlinx.coroutines.core)
}
