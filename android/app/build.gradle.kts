import java.util.Properties

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

val signing = Properties().apply { rootProject.file("signing.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "org.stpocket"
    compileSdk = 35
    ndkVersion = "27.2.12479018"
    defaultConfig {
        applicationId = "org.stpocket"
        minSdk = 23
        targetSdk = 35
        versionCode = 3
        versionName = "1.2"
        // 64-bit ARM phones only; other processors with -Pabis=armeabi-v7a,x86_64,x86 after building their core
        ndk { abiFilters += ((findProperty("abis") as String?) ?: "arm64-v8a").split(",") }
        externalNativeBuild { cmake { arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON" } }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    if (signing.isNotEmpty()) signingConfigs.create("release") {
        storeFile = rootProject.file(signing.getProperty("file"))
        storePassword = signing.getProperty("password"); keyAlias = signing.getProperty("alias"); keyPassword = signing.getProperty("password")
    }
    buildTypes { release { isMinifyEnabled = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard.pro"); signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { jniLibs.useLegacyPackaging = true } // smaller download; the core is unpacked at install
    lint { checkReleaseBuilds = false }
}
