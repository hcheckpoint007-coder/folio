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

    defaultConfig {
        applicationId = "studio.folio.tablet"
        minSdk = 29
        targetSdk = 36
        versionCode = 10
        versionName = "0.8.2"
        if (trial) applicationIdSuffix = ".trial"
        manifestPlaceholders["appName"] = if (trial) "Folio Trial" else "Folio"
        manifestPlaceholders["chatHost"] = callbackHost
        manifestPlaceholders["chatEnabled"] = (!trial && callbackHost != "unconfigured.invalid").toString()
        buildConfigField("boolean", "TRIAL", trial.toString())
        buildConfigField("String", "CHAT_HOST", "\"$callbackHost\"")
        buildConfigField("String", "CHAT_CLIENT", "\"${publicSetting("folio.chatgpt.client")}\"")
        buildConfigField("boolean", "CHAT_PLAN", publicSetting("folio.chatgpt.plan", "false").toBooleanStrict().toString())
        buildConfigField("String", "GOOGLE_CLIENT", "\"${publicSetting("folio.google.webClient")}\"")
        buildConfigField("String", "GEMINI_PROJECT", "\"${publicSetting("folio.google.project")}\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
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
    // Keep the Ink modules at one version. InkPage calls two authoring members that 1.0.0 marks
    // as internal (requestHandoff, handoffDebounceTimeMs): run InkSettleTest before changing it.
    implementation("androidx.ink:ink-authoring:1.0.0")
    implementation("androidx.ink:ink-brush:1.0.0")
    implementation("androidx.ink:ink-geometry:1.0.0")
    implementation("androidx.ink:ink-strokes:1.0.0")
    implementation("androidx.ink:ink-rendering:1.0.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
