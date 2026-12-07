plugins {
    id("network.java-common")
}

dependencies {
    api(project(":core:api"))
    implementation(libs.zstdJni) // the PUMP world format
    implementation(libs.jline) // the interactive console

    testImplementation(libs.logback)
}

// The tools below run outside the test tasks, which get this from network.java-common.
val nativeAccess = "--enable-native-access=ALL-UNNAMED"

tasks.test {
    useJUnitPlatform {
        excludeTags("perf")
    }
    maxHeapSize = "2g"
}

tasks.register<Test>("perfTest") {
    group = "verification"
    description = "Runs the PUMP performance suite (tagged 'perf'); results are printed to stdout."

    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath

    useJUnitPlatform {
        includeTags("perf")
    }
    maxHeapSize = "4g"

    // Performance numbers must never be served from the build cache.
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
    testLogging {
        showStandardStreams = true
        events("passed", "failed", "skipped")
    }
}

tasks.register<JavaExec>("dumpStateTable") {
    group = "network"
    description =
        "Writes the block state, block and biome ids of the Minestom on the classpath, to migrate " +
            "worlds to another version later: -Pout=<file>"

    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("net.pyrocube.core.internal.pump.minestom.StateTable")
    jvmArgs(nativeAccess)

    val out = providers.gradleProperty("out")
    argumentProviders.add(
        CommandLineArgumentProvider {
            require(out.isPresent) { "Pass -Pout=<file>" }
            listOf("dump", out.get())
        },
    )
}

tasks.register<JavaExec>("verifyWorld") {
    group = "network"
    description =
        "Checks or compacts the PUMP regions of a world (stop the server before compacting): " +
            "-Pmode=verify|compact -Pdir=<region or dimension dir> [-PextraArgs=\"--drop-damaged\"]"

    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("net.pyrocube.core.internal.pump.region.PumpVerifyTool")
    jvmArgs(nativeAccess)

    val mode = providers.gradleProperty("mode")
    val dir = providers.gradleProperty("dir")
    val extra = providers.gradleProperty("extraArgs").orElse("")
    argumentProviders.add(
        CommandLineArgumentProvider {
            require(mode.isPresent && dir.isPresent) {
                "Pass -Pmode=verify|compact and -Pdir=<directory>"
            }
            listOf(mode.get(), dir.get()) + extra.get().split(" ").filter { it.isNotBlank() }
        },
    )
}

tasks.register<JavaExec>("convertWorld") {
    group = "network"
    description =
        "Converts a region directory between Anvil and PUMP: " +
            "-Pmode=anvil-to-pump|pump-to-anvil -Psource=<dir> -Ptarget=<dir> [-PextraArgs=\"--level=6\"]"

    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("net.pyrocube.core.internal.pump.anvil.PumpConvertTool")
    jvmArgs(nativeAccess)

    val mode = providers.gradleProperty("mode")
    val source = providers.gradleProperty("source")
    val target = providers.gradleProperty("target")
    val extra = providers.gradleProperty("extraArgs").orElse("")
    argumentProviders.add(
        CommandLineArgumentProvider {
            require(mode.isPresent && source.isPresent && target.isPresent) {
                "Pass -Pmode=anvil-to-pump|pump-to-anvil -Psource=<dir> -Ptarget=<dir>"
            }
            listOf(mode.get(), source.get(), target.get()) +
                extra.get().split(" ").filter { it.isNotBlank() }
        },
    )
}
