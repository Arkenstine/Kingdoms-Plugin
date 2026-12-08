// Alternative local build: `gradle build` on a machine with internet access.
// Set paperVersion to your server's version (e.g. 1.21.11-R0.1-SNAPSHOT).
plugins { java }

val paperVersion = "1.21.11-R0.1-SNAPSHOT"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.extendedclip.com/releases/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperVersion")
    compileOnly("me.clip:placeholderapi:2.11.6")
}

java { toolchain.languageVersion.set(JavaLanguageVersion.of(21)) }
