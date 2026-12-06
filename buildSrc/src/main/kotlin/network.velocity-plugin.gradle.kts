import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

plugins {
    id("network.java-common")
    alias(libs.plugins.shadow)
}

repositories {
    maven(url = "https://repo.papermc.io/repository/maven-public/") {
        name = "papermc"
    }
}

dependencies {
    compileOnly(libs.velocityApi)
    // core:api drags Minestom in, and core:internal is the runtime of the Minestom servers (their
    // logback.xml, the world storage): neither belongs in a Velocity plugin jar. When the plugin
    // needs shared code, split it out of core:api rather than bundling Minestom.
    compileOnly(project(":core:api"))
}

tasks.named<ShadowJar>("shadowJar") {
    archiveBaseName.set(project.name)
    archiveVersion.set(project.version.toString())
    archiveClassifier.set("")

    minimize {
        exclude(dependency("com.velocitypowered:velocity-api:.*"))
    }

    destinationDirectory.set(rootProject.layout.buildDirectory.dir("network-jars"))
}

tasks.named("build") {
    dependsOn(tasks.named("shadowJar"))
}
