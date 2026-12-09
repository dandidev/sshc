// Everything SSH, starting with the Kotlin binding of libssh: the only module that sees libssh. It accepts
// clients and runs their logins, and hands over those that logged in; what others may use is its contract,
// described in README.md, and the compiler keeps everything else internal.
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
            val libssh by creating {
                definitionFile.set(project.file("src/nativeInterop/cinterop/libssh.def"))
                packageName("libssh")
            }
        }
    }

    if (arm64) {
        // For the Raspberry Pi 3 and the like, linked against the libraries that the sysroot stage of Dockerfile.arm64 builds (scripts/arm64-images.sh).
        linuxArm64("arm") {
            compilations.getByName("main").cinterops {
                val libssh by creating {
                    definitionFile.set(project.file("src/nativeInterop/cinterop/libssh.def"))
                    packageName("libssh")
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
            implementation(project(":log"))
            // Its text crosses this module's contract, so whoever uses it sees them.
            api(project(":text"))
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
