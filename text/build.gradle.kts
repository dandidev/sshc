// What is known of text itself: its UTF-8 bytes, its characters and what of it may be shown. It knows nothing about
// screens, the club or SSH, so it depends on no other module; what others may use is its contract, described in
// README.md.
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
