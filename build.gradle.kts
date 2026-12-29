plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(ktorLibs.plugins.ktor)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlinter)
}

group = "com.thomas"
version = "1.1.1"

application {
    mainClass = "hub.MainKt"
}

kotlin {
    jvmToolchain(21)
}
dependencies {
    implementation(ktorLibs.client.cio)
    implementation(ktorLibs.client.core)
    implementation(ktorLibs.serialization.kotlinx.json)
    implementation(ktorLibs.server.auth)
    implementation(ktorLibs.server.callLogging)
    implementation(ktorLibs.server.contentNegotiation)
    implementation(ktorLibs.server.core)
    implementation(ktorLibs.server.doubleReceive)
    implementation(ktorLibs.server.forwardedHeader)
    implementation(ktorLibs.server.netty)
    implementation(ktorLibs.server.rateLimit)
    implementation(ktorLibs.server.sessions)
    implementation(ktorLibs.server.statusPages)
    implementation(libs.logback.classic)
    implementation(libs.exposed.core)
    implementation(libs.exposed.jdbc)
    implementation(libs.exposed.java.time)
    implementation(libs.sqlite.jdbc)
    implementation(libs.spring.security.crypto)
    implementation(libs.webauthn.server.core)

    testImplementation(kotlin("test"))
    testImplementation(ktorLibs.client.mock)
    testImplementation(ktorLibs.client.okhttp)
    testImplementation(ktorLibs.server.testHost)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.testcontainers.junit.jupiter)
    constraints {
        testImplementation(libs.commons.codec)
        testImplementation(libs.commons.lang3)
    }
    testRuntimeOnly(libs.junit.launcher)
    runtimeOnly(libs.jcl.over.slf4j)
}

tasks.test {
    useJUnitPlatform()
}

tasks.processResources {
    inputs.property("version", version)
    filesMatching("version.txt") { expand("version" to version) }
}

val sqliteNatives = listOf("Linux-Musl/aarch64", "Linux/x86_64")

configurations.runtimeClasspath {
    exclude(group = "io.netty", module = "netty-codec-native-quic")
}

tasks.shadowJar {
    exclude { f -> f.path.startsWith("org/sqlite/native/") && sqliteNatives.none { f.path.contains("/$it/") } }
}
