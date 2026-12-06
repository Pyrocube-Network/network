plugins {
    id("network.java-common")
}

dependencies {
    api(project(":core:api"))
    implementation(project(":core:pump"))
    implementation(libs.jline) // the interactive console

    testImplementation(libs.logback)
}
