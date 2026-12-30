import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// A store key is never part of this repository. Without keystore.properties the release build is signed with the debug key.
val keyFile = rootProject.file("keystore.properties")
val key = Properties().apply { if (keyFile.exists()) keyFile.inputStream().use(::load) }

android {
    namespace = "com.kantiai.voice"
    compileSdk = 36
    ndkVersion = "27.1.12297006"

    defaultConfig {
        applicationId = "com.kantiai.voice"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "1.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=none", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON") } }
    }
    signingConfigs {
        if (keyFile.exists()) create("store") {
            storeFile = rootProject.file(key.getProperty("storeFile"))
            storePassword = key.getProperty("storePassword")
            keyAlias = key.getProperty("keyAlias")
            keyPassword = key.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("store") ?: signingConfigs.getByName("debug")
        }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    // bothTest runs on the computer and on the phone: the regular expressions of Android are not those of desktop Java.
    sourceSets {
        getByName("main") { kotlin.srcDir("src/main/kotlin"); assets.srcDir(layout.buildDirectory.dir("licences")) }
        getByName("test") { kotlin.srcDirs("src/test/kotlin", "src/bothTest/kotlin"); resources.srcDir(rootProject.file("test")) }
        getByName("androidTest") { kotlin.srcDirs("src/androidTest/kotlin", "src/bothTest/kotlin"); assets.srcDir(rootProject.file("test")) }
    }
    // Omit the large predefined East Asian CMaps. Keep Identity-H/V,
    // embedded ToUnicode support and standard metrics for English text.
    androidResources { ignoreAssetsPatterns += listOf("UniCNS*", "UniKS*", "UniGB*", "UniJIS*", "Adobe-*", "GBK*") }
    packaging { resources.excludes += listOf("META-INF/**/*.md", "META-INF/README*", "META-INF/LICENSE*", "META-INF/maven/**", "META-INF/versions/**", "kotlin/**", "DebugProbesKt.bin") }
    dependenciesInfo { includeInApk = false; includeInBundle = false }
    lint { abortOnError = true; warningsAsErrors = false }
}

// The licence texts are shown in the app, from the same files as in this repository.
val licences by tasks.registering(Copy::class) {
    from(rootProject.file("LICENSE")) { rename { "licences/apache-2.0.txt" } }
    from(rootProject.file("NOTICE")) { rename { "licences/notice.txt" } }
    from(rootProject.file("CMUDICT-LICENSE")) { rename { "licences/cmudict.txt" } }
    from(rootProject.file("third-party")) { into("licences") }
    into(layout.buildDirectory.dir("licences"))
}
tasks.named("preBuild") { dependsOn(licences) }

dependencies {
    // Text only. No certificate encryption, signing or image codecs.
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") { isTransitive = false }
    implementation("org.jsoup:jsoup:1.24.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
