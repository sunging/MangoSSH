plugins {
    id("org.jetbrains.kotlin.jvm")
    `java-library`
}

kotlin { jvmToolchain(17) }

dependencies {
    api(libs.kotlinx.coroutines.core)
    implementation(project(":third_party:cbssh:protocol"))
    implementation(libs.kstatemachine.jvm)
    implementation(libs.ktor.network)
    implementation(libs.slf4j.api)
    implementation(libs.tink) { isTransitive = false }
    implementation(libs.kyber)
    // Kyber 2.1.0 pulls Keccak 2.3.0, which is Java 21 bytecode; 2.5.1 keeps Java 17.
    implementation(libs.keccak.jvm) { version { strictly(libs.versions.keccak.get()) } }
    implementation(libs.connectbot.jbcrypt)
    testImplementation(kotlin("test"))
    testImplementation(libs.equalsverifier)
    testImplementation(libs.bouncycastle.bcprov)
    testImplementation(libs.conscrypt.openjdk.uber)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testRuntimeOnly(libs.slf4j.nop)
}

tasks.test { useJUnitPlatform() }
