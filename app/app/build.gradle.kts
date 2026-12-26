import java.io.File
import java.util.Properties

plugins {
    id("org.jetbrains.kotlin.android")
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("app.cash.paparazzi")
}

val keystorePropsFile = rootProject.file("keystore.properties")

android {
    namespace = "com.marsglorious.hashnote"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.marsglorious.hashnote"
        minSdk = 26
        targetSdk = 35
        versionCode = 103
        versionName = "1.16.0"
        vectorDrawables { useSupportLibrary = true }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
        animationsDisabled = true
    }

    // The release key is only on the build server. Without keystore.properties, debug builds and
    // tests still work (as on GitHub Actions); building release or selftest fails, see below.
    if (keystorePropsFile.exists()) signingConfigs {
        create("release") {
            val props = Properties().apply { keystorePropsFile.inputStream().use { load(it) } }
            storeFile = File(props.getProperty("storeFile")
                ?: throw GradleException("keystore.properties missing storeFile"))
            storePassword = props.getProperty("storePassword")
                ?: throw GradleException("keystore.properties missing storePassword")
            keyAlias = props.getProperty("keyAlias")
                ?: throw GradleException("keystore.properties missing keyAlias")
            keyPassword = props.getProperty("keyPassword")
                ?: throw GradleException("keystore.properties missing keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        // "HashNote Test": a separate installable app (own package, own storage, own database)
        // that runs the on-device test suite. Signed with the release key and not debuggable,
        // so timings match the real app. Test code lives in src/selftest and is NOT part of
        // the release source set.
        create("selftest") {
            initWith(getByName("release"))
            applicationIdSuffix = ".selftest"
            versionNameSuffix = "-selftest"
            isDebuggable = false
            signingConfig = signingConfigs.findByName("release")
            matchingFallbacks += listOf("release")
            proguardFiles("selftest-rules.pro")
        }
    }

    // The self-test engine is also compiled into debug so JVM (Robolectric) tests can cover
    // its safety guard and run the suite small. Release never sees src/selftest.
    sourceSets.getByName("debug").java.srcDir("src/selftest/java")

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
    installation {
        timeOutInMs = 120000
    }
}

tasks.register("prepareKotlinBuildScriptModel") {}

// Unit tests and Paparazzi screenshots always run in UTC, so note dates render the same on
// every machine (the server, a laptop, GitHub Actions) and the saved images stay valid.
tasks.withType<Test>().configureEach {
    systemProperty("user.timezone", "UTC")
}

// Release and selftest APKs must be signed with the release key. Fail early, never fall back
// to an unsigned or debug-signed APK.
val requireReleaseKey = tasks.register("requireReleaseKey") {
    val file = keystorePropsFile
    doLast {
        if (!file.exists()) throw GradleException(
            "keystore.properties not found at ${file.absolutePath}. " +
                "Cannot build a release APK without signing credentials."
        )
    }
}
tasks.matching { it.name == "preReleaseBuild" || it.name == "preSelftestBuild" }
    .configureEach { dependsOn(requireReleaseKey) }

tasks.register("writeGitHash") {
    outputs.upToDateWhen { false }
    val outFile = layout.projectDirectory.file("src/main/assets/git_hash.txt").asFile.absolutePath
    val repoRoot = rootDir.absolutePath
    doLast {
        val f = File(outFile)
        f.parentFile.mkdirs()
        val proc = ProcessBuilder(listOf("git", "rev-parse", "--short", "HEAD"))
            .directory(File(repoRoot))
            .redirectErrorStream(true)
            .start()
        val hash = proc.inputStream.bufferedReader().readLine()?.trim() ?: "unknown"
        f.writeText(hash)
    }
}
tasks.named("preBuild") { dependsOn("writeGitHash") }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.datastore:datastore-preferences:1.0.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Unit tests (plain JUnit + Robolectric for the SQLite test only)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.12.2")
    testImplementation("androidx.test:core:1.5.0")
    testImplementation("androidx.test.ext:junit:1.1.5")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")

    // Instrumented (emulator / device)
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test:rules:1.5.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
