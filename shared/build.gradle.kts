import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}
kotlin {
    jvm("desktop") { compilerOptions.jvmTarget.set(JvmTarget.JVM_17) }
    android {
        namespace = "dev.bluetoothlab.shared"
        compileSdk = 37
        minSdk = 26
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    jvmToolchain(21)
    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains.compose.runtime:runtime:1.12.1")
            implementation("org.jetbrains.compose.foundation:foundation:1.12.1")
            implementation("org.jetbrains.compose.material:material:1.12.1")
            implementation("org.jetbrains.compose.ui:ui:1.12.1")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
        }
        val sharedJvmMain = create("sharedJvmMain") {
            dependsOn(commonMain.get())
            dependencies {
                implementation("io.modelcontextprotocol:kotlin-sdk-server:0.16.0")
                implementation("io.ktor:ktor-server-cio:3.5.2")
            }
        }
        getByName("desktopMain").dependsOn(sharedJvmMain)
        androidMain.get().dependsOn(sharedJvmMain)
        getByName("desktopMain").dependencies {
            implementation(compose.desktop.currentOs)
            implementation("com.github.hypfvieh:dbus-java-core:5.2.2")
            implementation("com.github.hypfvieh:dbus-java-transport-native-unixsocket:5.2.2")
        }
        getByName("desktopTest").dependencies { implementation(kotlin("test")) }
    }
}
compose.desktop {
    application {
        mainClass = "dev.bluetoothlab.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Bluetooth Lab"
            packageVersion = "0.1.0"
        }
    }
}
val desktop = kotlin.targets.getByName("desktop").compilations.getByName("main")
tasks.register<JavaExec>("runMcp") {
    group = "application"
    classpath = files(desktop.output.allOutputs, desktop.runtimeDependencyFiles)
    mainClass.set("dev.bluetoothlab.MainKt")
    args("--headless")
}
