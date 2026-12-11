// The decisions of Raft, behind one contract, and the only module that sees libraft: it is given what happens (time
// passing, a message, a command, a write that is done) and says what is to be done (what to write, what to send, what
// to apply). It writes no disk and uses no network. What others may use is its contract, described in README.md, and
// the compiler keeps everything else internal.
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
            val libraft by creating {
                definitionFile.set(project.file("src/nativeInterop/cinterop/libraft.def"))
                packageName("libraft")
            }
        }
    }

    if (arm64) {
        // For the Raspberry Pi 3 and the like, linked against the libraries that the sysroot stage of Dockerfile.arm64 builds (scripts/arm64-images.sh).
        linuxArm64("arm") {
            compilations.getByName("main").cinterops {
                val libraft by creating {
                    definitionFile.set(project.file("src/nativeInterop/cinterop/libraft.def"))
                    packageName("libraft")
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
            implementation(project(":codec"))
            api(project(":node"))
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
