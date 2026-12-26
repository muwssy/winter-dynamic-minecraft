plugins {
    java
}

group = "dev.winterdynamic"
version = "2.0.2"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.249-stable")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.jar {
    archiveBaseName.set("WinterDynamic")
    archiveVersion.set("2.0.2")
}

val simulation = tasks.register<JavaExec>("simulation") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("dev.winterdynamic.Simulation")
}
tasks.check { dependsOn(simulation) }
tasks.test { exclude("**/Simulation.class") }
