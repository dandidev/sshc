// The one rule for what text may be shown, to a person or in the log. It knows nothing about screens, the chat or
// SSH, so it depends on no other module; what others may use is its contract, described in README.md.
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
