plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.hanul.barorec"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.hanul.barorec"
        minSdk = 29
        targetSdk = 35
        versionCode = 10
        versionName = "1.24.1" // 형식: 주.부.수 (예: 1.21.0, 1.21.1)
    }

    // 릴리스 서명: 환경 변수로 키를 받는다 (GitHub Actions 시크릿 또는 로컬 환경 변수).
    val keystorePath = System.getenv("BAROREC_KEYSTORE")
    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("BAROREC_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("BAROREC_KEY_ALIAS")
                keyPassword = System.getenv("BAROREC_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // 코드 축소(R8)는 검증 전까지 끈다. 지금까지 확인한 빌드와 같은 구성이다.
            isMinifyEnabled = false
            if (keystorePath != null) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
