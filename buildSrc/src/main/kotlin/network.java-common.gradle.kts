import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    id("java-library")
    alias(libs.plugins.spotless)
}

repositories {
    mavenCentral()
}

// version.<module> in gradle.properties sets the version of a module, "dev" when absent.
version = providers.gradleProperty("version.${project.name}").orElse("dev").get()

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

// Formatting is checked by `check` (so `build`); run `./gradlew spotlessApply` to fix it.
spotless {
    java {
        target("src/main/java/**/*.java")

        expandWildcardImports()
        forbidModuleImports()

        googleJavaFormat(libs.versions.googleJavaFormat.get()).aosp()

        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
    }
}

dependencies {
    testImplementation(platform(libs.junitBom))
    testImplementation(libs.junitJupiter)
    testRuntimeOnly(libs.junitLauncher)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:unchecked", "-Xlint:deprecation"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // zstd-jni (the world storage) loads a native library, which JDK 24+ warns about otherwise
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    testLogging {
        events("failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}
