plugins {
    application
}

group = "dev.crosscurrent"
version = "0.1.0"

// No outside libraries: the GUI uses only Swing, which comes with Java on Windows, macOS and Linux.

tasks.withType<JavaCompile> {
    options.release = 21
    options.encoding = "UTF-8"
}

application {
    mainClass = "dev.crosscurrent.gui.Main"
}

// One file that runs on every OS: build/libs/crosscurrent-gui.jar
tasks.jar {
    archiveFileName = "crosscurrent-gui.jar"
    manifest { attributes("Main-Class" to "dev.crosscurrent.gui.Main") }
}

// Checks the simulated cluster's rules. Runs as part of "gradlew build".
val simulationCheck by tasks.registering(JavaExec::class) {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "dev.crosscurrent.gui.SimulationCheck"
}

tasks.check { dependsOn(simulationCheck) }
