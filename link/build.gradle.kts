// The way bytes go between the nodes of the club over TCP, proved and sealed with the cluster's key: it is told what to
// send to which node and says what came from which, and is the only module that opens sockets to other nodes and sees
// libsodium. It knows nothing of what the bytes mean. What
// others may use is its contract, described in README.md, and the compiler keeps everything else internal.
plugins {
    kotlin("multiplatform")
}

repositories {
    mavenCentral()
}

val arm64 = providers.gradleProperty("arm64").isPresent
val armSysroot = rootProject.layout.buildDirectory.dir("arm64-sysroot").get().asFile.path

kotlin {
    // Every declaration says whether it's part of the contract, so nothing becomes public by accident.
    explicitApi()

    linuxX64("native") {
        compilations.getByName("main").cinterops {
            val libsodium by creating {
                definitionFile.set(project.file("src/nativeInterop/cinterop/libsodium.def"))
                packageName("libsodium")
            }
        }
    }

    if (arm64) {
        // For the Raspberry Pi 3 and the like, linked against the libraries that the sysroot stage of Dockerfile.arm64 builds (scripts/arm64-images.sh).
        linuxArm64("arm") {
            compilations.getByName("main").cinterops {
                val libsodium by creating {
                    definitionFile.set(project.file("src/nativeInterop/cinterop/libsodium.def"))
                    packageName("libsodium")
                    extraOpts("-compiler-option", "-I$armSysroot/include")
                }
            }
        }
    }

    sourceSets {
        if (arm64) {
            getByName("armMain").dependsOn(getByName("nativeMain"))
            getByName("armTest").dependsOn(getByName("nativeTest"))
        }
        nativeMain.dependencies {
            api(project(":node"))
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
