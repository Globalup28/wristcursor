plugins { id("com.android.application") }
android {
    namespace = "com.drift.phone"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.drift.phone"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
