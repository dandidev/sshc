// The chat server: the room, the client's text, logins and connections, and the event loop that runs them.
// It builds on the ssh module's API; the root project only puts it together with Main.
plugins {
    kotlin("multiplatform")
}

repositories {
    mavenCentral()
}

kotlin {
    linuxX64("native")

    sourceSets {
        nativeMain.dependencies {
            implementation(project(":ssh"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
