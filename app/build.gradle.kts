android {
    namespace = "jp.example.ziptopdf"
    compileSdk = 35

    defaultConfig {
        applicationId = "jp.example.ziptopdf"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    // ここから追加
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}
