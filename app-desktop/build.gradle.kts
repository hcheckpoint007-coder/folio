plugins {
    kotlin("jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }

dependencies {
    implementation(project(":core"))
    implementation("org.apache.pdfbox:pdfbox:3.0.8")
    implementation("org.commonmark:commonmark:0.33.0")
    implementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("net.java.dev.jna:jna:5.17.0")
    testImplementation(kotlin("test-junit"))
}

application {
    mainClass.set("studio.folio.desktop.MainKt")
    applicationDefaultJvmArgs = listOf("-Dapple.laf.useScreenMenuBar=true", "-Dapple.awt.application.name=Folio")
}

// The Mac text-recognition helper is a small Swift program that the app and some tests start as a
// separate process. On a Mac it is built here, so `./gradlew :app-desktop:test` works from a fresh
// clone without a separate step. It needs the Xcode command line tools (`xcode-select --install`).
val visionHelper by tasks.registering(Exec::class) {
    val source = rootProject.file("scripts/Recognize.swift")
    val helper = rootProject.layout.buildDirectory.file("native/FolioVision")
    inputs.file(source)
    outputs.file(helper)
    onlyIf { System.getProperty("os.name").startsWith("Mac") }
    doFirst { helper.get().asFile.parentFile.mkdirs() }
    commandLine("swiftc", "-O", source.path, "-o", helper.get().asFile.path)
}
tasks.test { dependsOn(visionHelper) }
