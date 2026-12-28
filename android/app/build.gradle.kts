plugins { id("com.android.application") }

// One version number for every platform: VERSION in engine.py
val noorVersion = Regex("^VERSION = \"(.+?)\"", RegexOption.MULTILINE)
    .find(rootDir.resolve("../engine.py").readText())!!.groupValues[1]

android {
    namespace = "io.github.sadmansaq1b.noorwallpaper"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.sadmansaq1b.noorwallpaper"
        minSdk = 26
        targetSdk = 36
        versionName = noorVersion
        versionCode = noorVersion.split(".").fold(0) { n, part -> n * 100 + part.toInt() }
        testInstrumentationRunner = "io.github.sadmansaq1b.noorwallpaper.SelfTest"
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            // A throwaway key, fine for testing. The job "sign" in .github/workflows/android.yml puts the
            // release key on it, so that the key is never near the build tools.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
