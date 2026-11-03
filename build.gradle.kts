plugins {
    kotlin("multiplatform") version "2.3.20"
}

group = "io.github.dandidev.sshc"
version = "0.1.0"

repositories {
    mavenCentral()
}

kotlin {
    linuxX64("native") {
        compilations.getByName("main").cinterops {
            val libssh by creating {
                definitionFile.set(project.file("src/nativeInterop/cinterop/libssh.def"))
                packageName("libssh")
            }
        }
        binaries {
            executable {
                entryPoint = "io.github.dandidev.sshc.main"
            }
        }
    }

    sourceSets {
        nativeMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

val functionalTests = "*FunctionalTest*"

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    filter.excludeTestsMatching(functionalTests)
}

tasks.register<Exec>("functionalTest") {
    group = "verification"
    description = "Runs end-to-end tests against the real server binary."
    dependsOn("linkDebugTestNative", "linkDebugExecutableNative")
    environment("SSHC_BINARY", layout.buildDirectory.file("bin/native/debugExecutable/sshc.kexe").get().asFile.path)
    commandLine(layout.buildDirectory.file("bin/native/debugTest/test.kexe").get().asFile.path, "--ktest_filter=$functionalTests")
}
