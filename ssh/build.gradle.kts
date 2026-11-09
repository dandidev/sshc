// The Kotlin binding of libssh: the only module that sees libssh. Everything else uses its Kotlin API,
// and whatever isn't part of that API stays internal, so the compiler keeps the boundary.
plugins {
    kotlin("multiplatform")
}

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
    }

    sourceSets {
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
