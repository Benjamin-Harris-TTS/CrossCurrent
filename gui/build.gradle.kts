plugins {
    application
}

group = "dev.crosscurrent"
// The number in the window titles, from Version.java, so there's only one place to change it.
version = Regex("NUMBER = (\\d+)")
    .find(file("src/main/java/dev/crosscurrent/link/Version.java").readText())!!.groupValues[1]

// No outside libraries: the GUI uses only Swing, which comes with Java on Windows, macOS and Linux.

tasks.withType<JavaCompile> {
    options.release = 21
    options.encoding = "UTF-8"
}

application {
    mainClass = "dev.crosscurrent.gui.Main"
}

// Two separate programs, one file each, in build/libs. Both run on every OS.
tasks.jar {
    archiveFileName = "crosscurrent-gui.jar"
    manifest { attributes("Main-Class" to "dev.crosscurrent.gui.Main") }
    exclude("dev/crosscurrent/sim/**")
}

val simulatorJar by tasks.registering(Jar::class) {
    archiveFileName = "crosscurrent-simulator.jar"
    manifest { attributes("Main-Class" to "dev.crosscurrent.sim.SimulatorMain") }
    from(sourceSets.main.get().output)
    include("dev/crosscurrent/sim/**", "dev/crosscurrent/link/**")
}

tasks.assemble { dependsOn(simulatorJar) }

// "gradlew run" starts the GUI, and "gradlew simulator" starts the simulator.
tasks.register<JavaExec>("simulator") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "dev.crosscurrent.sim.SimulatorMain"
}

// Checks the simulated cluster's rules. Runs as part of "gradlew build".
val simulationCheck by tasks.registering(JavaExec::class) {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "dev.crosscurrent.sim.SimulationCheck"
}

tasks.check { dependsOn(simulationCheck) }
