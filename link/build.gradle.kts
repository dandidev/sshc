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

    sourceSets {
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
