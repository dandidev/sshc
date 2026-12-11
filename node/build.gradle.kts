// The name of a node of a cluster, which the club, Raft and the link all use. It depends on no other module; what others
// may use is its contract, described in README.md.
plugins {
    kotlin("multiplatform")
}

repositories {
    mavenCentral()
}

val arm64 = providers.gradleProperty("arm64").isPresent

kotlin {
    // Every declaration says whether it's part of the contract, so nothing becomes public by accident.
    explicitApi()

    linuxX64("native")
    // For the Raspberry Pi 3 and the like (scripts/arm64-images.sh).
    if (arm64) linuxArm64("arm")

    sourceSets {
        if (arm64) {
            getByName("armMain").dependsOn(getByName("nativeMain"))
            getByName("armTest").dependsOn(getByName("nativeTest"))
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
