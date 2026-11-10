// One person's screen and keyboard: bytes in, finished lines out; text in, shown above the line being typed.
// It knows nothing about the chat or SSH, so it depends on no other module; what others may use is its
// contract, described in README.md.
plugins {
    kotlin("multiplatform")
}

repositories {
    mavenCentral()
}

kotlin {
    // Every declaration says whether it's part of the contract, so nothing becomes public by accident.
    explicitApi()

    linuxX64("native")

    sourceSets {
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
