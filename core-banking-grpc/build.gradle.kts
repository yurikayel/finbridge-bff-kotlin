plugins {
    kotlin("jvm")
    application
}

val grpcVersion = "1.69.0"
val coroutinesVersion = "1.9.0"
val junitVersion = "5.11.4"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("dev.finbridge.core.MainKt")
}

dependencies {
    implementation(project(":contracts-proto"))
    runtimeOnly("io.grpc:grpc-netty-shaded:$grpcVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")
    implementation("org.slf4j:slf4j-simple:2.0.16")

    testImplementation("io.grpc:grpc-inprocess:$grpcVersion")
    testImplementation("org.junit.jupiter:junit-jupiter:$junitVersion")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:$coroutinesVersion")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.jar {
    manifest {
        attributes("Main-Class" to "dev.finbridge.core.MainKt")
    }
}
