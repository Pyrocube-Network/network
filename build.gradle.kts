// The deployable jars (servers and the proxy plugin) are written to build/network-jars by shadowJar.
tasks.register("buildNetwork") {
    group = "network"
    description = "Build and test every module and write the network jars to build/network-jars."

    val modules = subprojects.filter { it.subprojects.isEmpty() }
    dependsOn(modules.map { it.tasks.named("build") })

    doLast {
        println("=========================================================")
        println("Network built. The jars are in 'build/network-jars/'")
        println("=========================================================")
    }
}

// Starts every server (what its runServer would run) from this one task, see RunNetwork.
tasks.register<RunNetwork>("runNetworkDev") {
    group = "network"
    description = "Run every server in development mode at the same time ('stop' or Ctrl+C stops them all)."

    launches.from(provider { subprojects.mapNotNull { it.tasks.findByName("writeLaunch")?.outputs?.files } })
}

tasks.register<Delete>("cleanNetworkRuntime") {
    group = "network"
    description = "Delete the run directory of the servers (their worlds and logs)."
    delete(layout.projectDirectory.dir("run"))
}
