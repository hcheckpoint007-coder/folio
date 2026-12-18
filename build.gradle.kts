plugins {
    id("com.android.application") version "8.11.1" apply false
    kotlin("jvm") version "2.2.21" apply false
    kotlin("android") version "2.2.21" apply false
    kotlin("plugin.serialization") version "2.2.21" apply false
}
subprojects {
    dependencyLocking { lockAllConfigurations() }
}
