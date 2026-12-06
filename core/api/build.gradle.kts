plugins {
    id("network.java-common")
}

dependencies {
    api(libs.minestom)
    api(libs.slf4j)

    testImplementation(libs.logback) // to read what the server logs
}
