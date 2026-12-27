import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Release signing — credentials live in keystore.properties (gitignored,
// never committed) so the actual keystore file and passwords never touch
// version control. Falls back to debug signing if the properties file
// isn't present (e.g. a fresh checkout without it yet) rather than
// failing the build, matching the plan's "debug-signed is fine, don't
// let it block earlier days" guidance -- this just upgrades it once the
// file exists.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
val hasReleaseSigning = keystorePropertiesFile.exists()
if (hasReleaseSigning) {
    keystoreProperties.load(keystorePropertiesFile.inputStream())
}

// Drive-recording upload endpoint (tools/drive_upload): a Google Apps Script
// web app URL + shared token, kept in local.properties (gitignored) so the
// repo never lets strangers write into the team's Drive. Blank = the app
// falls back to Android's share sheet.
val localProperties = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun localProp(name: String): String = (localProperties.getProperty(name) ?: "").replace("\"", "")

android {
    namespace = "com.dhruvaapp.kt"
    // compileSdk/targetSdk/minSdk/ndkVersion match app/android/build.gradle exactly —
    // this is what's already validated on the team's test device.
    compileSdk = 35
    ndkVersion = "27.1.12297006"

    defaultConfig {
        // Distinct from the RN app's com.dhruvaapp on purpose — lets both
        // builds live side-by-side on the same test device for the whole
        // 6-day migration instead of uninstall/reinstall each time. See
        // the plan's "Project layout" section for why not `.native`
        // (reserved keyword, would not compile).
        applicationId = "com.dhruvaapp.kt"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "DRIVE_UPLOAD_URL", "\"${localProp("DRIVE_UPLOAD_URL")}\"")
        buildConfigField("String", "DRIVE_UPLOAD_TOKEN", "\"${localProp("DRIVE_UPLOAD_TOKEN")}\"")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        resources.excludes.add("META-INF/*")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.drawerlayout:drawerlayout:1.2.0")
    implementation("androidx.coordinatorlayout:coordinatorlayout:1.2.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-service:2.8.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // MapLibre — same native SDK version (13.2.0) that
    // @maplibre/maplibre-react-native pins under the RN app today
    // (app/node_modules/@maplibre/maplibre-react-native/android/gradle.properties),
    // so map behavior is a known quantity, not a new variable.
    implementation("org.maplibre.gl:android-sdk:13.2.0")

    // TFLite — official native API, direct replacement for
    // react-native-fast-tflite. GPU/NNAPI delegates included so
    // SpeedModel.kt can actually attempt hardware acceleration per the plan.
    // (tensorflow-lite-support is deliberately NOT included: its AAR has a
    // namespace conflict between tensorflow-lite-support and
    // tensorflow-lite-support-api under this AGP version, and we only need
    // raw Interpreter float-array I/O, not its image-preprocessing utils.)
    implementation("org.tensorflow:tensorflow-lite:2.17.0")
    implementation("org.tensorflow:tensorflow-lite-gpu:2.17.0")

    // Location — replaces @react-native-community/geolocation
    implementation("com.google.android.gms:play-services-location:21.3.0")

    // Android Auto (projected) — CarConnection & CarHardwareManager/CarInfo speed.
    // Deliberately omits app-automotive (Android Automotive OS-specific).
    implementation("androidx.car.app:app:1.7.0")
    implementation("androidx.car.app:app-projected:1.7.0")

    // Networking — replaces the fetch()-based calls in routing.ts
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Persistence — new (RN app has none today, see plan's scope-cut table)
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Background, resumable upload of drive recordings (DriveUploadWorker).
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    testImplementation("junit:junit:4.13.2")
    // Real org.json for JVM unit tests (android.jar's copy is a throwing stub).
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.test.espresso:espresso-contrib:3.6.1") {
        exclude(group = "com.android.support", module = "support-annotations")
    }
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
