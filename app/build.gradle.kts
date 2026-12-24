import java.util.Properties

plugins { id("com.android.application") }

android {
    namespace = "org.steamgauge.baro"
    compileSdk = 37
    defaultConfig {
        applicationId = "org.steamgauge.baro"
        minSdk = 29
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
        testInstrumentationRunner = "org.steamgauge.baro." + (findProperty("runner") ?: "Probe")
    }
    // The release key lives in signing/, outside anything published.
    val key = rootProject.file("signing/release.properties")
    if (key.exists()) {
        val p = Properties().apply { key.inputStream().use { load(it) } }
        signingConfigs.create("release") {
            storeFile = rootProject.file("signing/release.p12"); storeType = "PKCS12"
            storePassword = p.getProperty("password"); keyAlias = "altimeter"; keyPassword = p.getProperty("password")
        }
        buildTypes.getByName("release") { signingConfig = signingConfigs.getByName("release") }
    }
    dependenciesInfo { includeInApk = false; includeInBundle = false }
    (findProperty("testBuild") as String?)?.let { testBuildType = it }      // run the phone helpers against the release build
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
