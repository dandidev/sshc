plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
rootProject.name = "sshc"

include(":ssh", ":text", ":terminal", ":chat", ":screen", ":log")
