plugins {
    kotlin("multiplatform") version "2.3.20"
}

group = "io.github.dandidev.sshc"
version = "1.0-SNAPSHOT"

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