import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

plugins {
    id("network.java-common")
    id("application")
    alias(libs.plugins.shadow)
}

dependencies {
    compileOnly(project(":core:api"))
    runtimeOnly(project(":core:internal"))
    runtimeOnly(libs.logback)
    implementation(libs.minestom)
}


tasks.named<ShadowJar>("shadowJar") {
    archiveBaseName.set(project.name)
    archiveVersion.set(project.version.toString())
    archiveClassifier.set("")

    // Service files of several jars are merged. Without both lines one provider wins and the others
    // are dropped (Minestom and adventure-text-serializer-gson both declare
    // DataComponentValueConverterRegistry$Provider): the default EXCLUDE discards the duplicates
    // before the merge sees them.
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    mergeServiceFiles()

    minimize {
        exclude(project(":core:api"))
        exclude(project(":core:internal"))
        exclude(project(":core:pump"))
        exclude(dependency("com.github.luben:zstd-jni:.*"))
        exclude(dependency("org.slf4j:.*"))
        exclude(dependency("ch.qos.logback:.*"))
        exclude(dependency("org.jline:.*")) // terminal providers are found by ServiceLoader
    }

    destinationDirectory.set(rootProject.layout.buildDirectory.dir("network-jars"))
}

// The deliverable is the shadow jar in build/network-jars: no start scripts or distribution archives.
tasks.matching {
    it.name in setOf("startScripts", "distTar", "distZip", "startShadowScripts", "shadowDistTar", "shadowDistZip")
}.configureEach {
    enabled = false
}

// Worlds and logs of a development server go to run/<module>, which cleanNetworkRuntime deletes.
val runDirectory = rootProject.layout.projectDirectory.dir("run/${project.name}")

tasks.register<JavaExec>("runServer") {
    group = "application"
    description = "Runs this server in development mode in run/${project.name}, its console on the terminal."

    val appExtension = project.extensions.getByType<JavaApplication>()
    mainClass.set(appExtension.mainClass)

    val javaExtension = project.extensions.getByType<JavaPluginExtension>()
    val mainSourceSet = javaExtension.sourceSets.named("main")
    classpath = mainSourceSet.map { it.runtimeClasspath }.get()

    val directory = runDirectory.asFile
    workingDir = directory
    jvmArgs("--enable-native-access=ALL-UNNAMED") // zstd-jni, the world storage
    systemProperty("minestom.development", "true")

    doFirst {
        directory.mkdirs()
        // here and not above: System.in cannot be kept by the configuration cache
        (this as JavaExec).standardInput = System.`in`
    }
}

// What runNetworkDev (in the root build) needs to start this server: its runServer command, in a file.
// Plain providers, not ones mapped from the runServer task: those would make this depend on running it.
tasks.register<WriteLaunch>("writeLaunch") {
    val server = tasks.named<JavaExec>("runServer")
    serverName.set(project.name)
    java.set(provider { server.get().javaLauncher.get().executablePath.asFile.absolutePath })
    jvmArgs.set(provider { server.get().allJvmArgs })
    classpath.from(sourceSets.main.map { it.runtimeClasspath })
    mainClass.set(provider { server.get().mainClass.get() })
    args.set(provider { server.get().args.orEmpty() })
    workingDir.set(provider { server.get().workingDir.absolutePath })
    environment.set(
        provider {
            server.get().environment
                .filter { (key, value) -> System.getenv(key) != value.toString() }
                .mapValues { it.value.toString() }
        },
    )
    file.set(layout.buildDirectory.file("launch/${project.name}.txt"))
}
