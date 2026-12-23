import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
    id("org.jetbrains.compose") version "1.13.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
}

group = "archive.fitgirl"
version = "1.0.0"

val composeVersion = "1.13.0"

kotlin {
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }

    sourceSets {
        val commonMain = getByName("commonMain")
        commonMain.dependencies {
            implementation("org.jetbrains.compose.runtime:runtime:$composeVersion")
            implementation("org.jetbrains.compose.foundation:foundation:$composeVersion")
            implementation("org.jetbrains.compose.material3:material3:$composeVersion")
            implementation("org.jetbrains.compose.ui:ui:$composeVersion")

            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

            implementation("io.ktor:ktor-client-core:3.6.3")
            implementation("io.ktor:ktor-client-content-negotiation:3.6.3")
            implementation("io.ktor:ktor-serialization-kotlinx-json:3.6.3")

            implementation("com.fleeksoft.ksoup:ksoup:0.2.6")

            implementation("io.coil-kt.coil3:coil-compose:3.7.0")
        }

        val desktopMain = getByName("desktopMain")
        desktopMain.dependencies {
            implementation("org.jetbrains.compose.desktop:desktop:$composeVersion")
            implementation("io.ktor:ktor-client-okhttp:3.6.3")
            implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
        }

    }
}

tasks.register<JavaExec>("smokeTest") {
    group = "verification"
    description = "Checks live FitGirl HTML parsing (pagination, search, magnets)."
    dependsOn("compileKotlinDesktop")
    mainClass.set("archive.SmokeTestKt")
    val mainCompilation = kotlin.targets["desktop"].compilations["main"]
    classpath = files(mainCompilation.output.allOutputs, mainCompilation.runtimeDependencyFiles ?: files())
}

tasks.register<JavaExec>("jdSmokeTest") {
    group = "verification"
    description = "Checks JDownloader local API payloads and error parsing against a local mock server."
    dependsOn("compileKotlinDesktop")
    mainClass.set("archive.JdSmokeTestKt")
    val mainCompilation = kotlin.targets["desktop"].compilations["main"]
    classpath = files(mainCompilation.output.allOutputs, mainCompilation.runtimeDependencyFiles ?: files())
}

tasks.register<JavaExec>("torznabSmokeTest") {
    group = "verification"
    description = "Checks Jackett XML and Prowlarr JSON parsing against a local mock server."
    dependsOn("compileKotlinDesktop")
    mainClass.set("archive.TorznabSmokeTestKt")
    val mainCompilation = kotlin.targets["desktop"].compilations["main"]
    classpath = files(mainCompilation.output.allOutputs, mainCompilation.runtimeDependencyFiles ?: files())
}

compose.desktop {
    application {
        mainClass = "archive.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Deb)
            packageName = "FitGirlArchive"
            packageVersion = "1.0.0"
            description = "Personal offline game archive browser and TorBox downloader"
        }
    }
}
