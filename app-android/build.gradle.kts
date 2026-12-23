plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Only public identifiers belong in these properties. A stock APK has no registered clients.
fun publicSetting(name: String, fallback: String = "") =
    providers.gradleProperty(name).getOrElse(fallback).also {
        require(it.matches(Regex("[A-Za-z0-9_.-]*"))) { "Invalid public identifier for $name" }
    }
val callbackHost = publicSetting("folio.chatgpt.host", "unconfigured.invalid")
require(callbackHost.matches(Regex("[a-z0-9-]+(\\.[a-z0-9-]+)+")))
// Where reports about generated answers go. Empty until there is someone who receives them.
val reportUrl = providers.gradleProperty("folio.report.url").getOrElse("")
require(reportUrl.isEmpty() || reportUrl.matches(Regex("https://[A-Za-z0-9./_-]+"))) { "folio.report.url must be an https address" }
// A trial installs beside Folio with its own empty library. It cannot open existing notes,
// and pairing is off so nothing can reach them through the Mac either.
val trial = providers.gradleProperty("folio.trial").getOrElse("false").toBooleanStrict()

// The trial and the ordinary build are different apps. They build into different folders and their
// packages have different names, so one can never be installed by mistake for the other, and
// switching between them does not rebuild everything.
base { archivesName.set(if (trial) "folio-trial" else "folio") }
if (trial) layout.buildDirectory.set(layout.projectDirectory.dir("build-trial"))

android {
    namespace = "studio.folio.tablet"
    compileSdk = 36
    buildFeatures.buildConfig = true

    // The same sentences are read on the device, whose regular expressions are not the desktop's.
    sourceSets["androidTest"].assets.srcDir("../core/src/test/resources/counts")
    defaultConfig {
        applicationId = "studio.folio.tablet"
        minSdk = 29
        targetSdk = 36
        versionCode = 37
        versionName = "3.6.0"
        if (trial) applicationIdSuffix = ".trial"
        manifestPlaceholders["appName"] = if (trial) "Folio Trial" else "Folio"
        manifestPlaceholders["chatHost"] = callbackHost
        manifestPlaceholders["chatEnabled"] = (!trial && callbackHost != "unconfigured.invalid").toString()
        buildConfigField("boolean", "TRIAL", trial.toString())
        // A build for a store: it offers generated answers only together with a working way to report them.
        buildConfigField("boolean", "STORE", providers.gradleProperty("folio.store").getOrElse("false").toBooleanStrict().toString())
        buildConfigField("String", "REPORT_URL", "\"$reportUrl\"")
        buildConfigField("String", "CHAT_HOST", "\"$callbackHost\"")
        buildConfigField("String", "CHAT_CLIENT", "\"${publicSetting("folio.chatgpt.client")}\"")
        buildConfigField("boolean", "CHAT_PLAN", publicSetting("folio.chatgpt.plan", "false").toBooleanStrict().toString())
        buildConfigField("String", "GOOGLE_CLIENT", "\"${publicSetting("folio.google.webClient")}\"")
        buildConfigField("String", "GEMINI_PROJECT", "\"${publicSetting("folio.google.project")}\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // The page reading model comes once per processor type. Tablets and phones are ARM; debug builds keep the rest for emulators.
    buildTypes { getByName("release") { ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") } } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

dependencies {
    implementation(project(":core"))
    implementation("com.google.mlkit:digital-ink-recognition:19.0.0")
    // Reads scanned pages. The model is inside the app: nothing is downloaded and pages stay on the tablet.
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // Keep the model downloader on the same HTTP stack as the Mac.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.browser:browser:1.9.0")
    implementation("net.openid:appauth:0.11.1")
    implementation("com.nimbusds:nimbus-jose-jwt:10.11.1")
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.core:core:1.17.0")
    // Keep the Ink modules at one version. 1.0.0 can crash when a page is left right after writing, so this
    // is an alpha until 1.1 is stable. Run the pen test classes on a device before changing it.
    implementation("androidx.ink:ink-authoring:1.1.0-alpha14")
    implementation("androidx.ink:ink-brush:1.1.0-alpha14")
    implementation("androidx.ink:ink-geometry:1.1.0-alpha14")
    implementation("androidx.ink:ink-strokes:1.1.0-alpha14")
    implementation("androidx.ink:ink-rendering:1.1.0-alpha14")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
