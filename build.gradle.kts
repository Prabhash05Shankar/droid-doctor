plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.shadow)
    application
}

group = "io.github.prabhash05shankar"
version = "0.1.0"

application {
    mainClass.set("io.github.prabhash05shankar.droiddoctor.MainKt")
    applicationName = "droid-doctor"
}

dependencies {
    implementation(libs.mcp.kotlin.server)
    implementation(libs.slf4j.simple)

    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(17)
}

tasks.test {
    useJUnitPlatform()
}

tasks.jar {
    manifest { attributes("Implementation-Version" to project.version) }
}

tasks.shadowJar {
    archiveFileName.set("droid-doctor.jar")
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    mergeServiceFiles()
    manifest { attributes("Implementation-Version" to project.version) }
}
