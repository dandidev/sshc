// Everything SSH, starting with the Kotlin binding of libssh: the only module that sees libssh. It accepts
// clients and runs their logins, and hands over those that logged in; what others may use is its contract,
// described in README.md, and the compiler keeps everything else internal.
plugins {
    kotlin("multiplatform")
}

repositories {
    mavenCentral()
}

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

    sourceSets {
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
