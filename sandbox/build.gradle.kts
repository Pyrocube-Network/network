plugins {
    id("network.minestom-server")
}

application {
    mainClass.set("net.pyrocube.sandbox.SandboxServer")
}

tasks.named<JavaExec>("runServer") {
    environment("SERVER_PORT", "25568")
    environment("VELOCITY_SECRET", "mi_token_secreto_local")
}
