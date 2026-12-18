plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    `java-library`
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("androidx.sqlite:sqlite:2.7.1")
    implementation("androidx.sqlite:sqlite-bundled:2.7.1")
    testImplementation(kotlin("test-junit"))
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
}
tasks.test { maxHeapSize = "1700m" }
