plugins {
    java
}

group = "dev.winterdynamic"
version = "2.1.8"

repositories {
    maven("https://api.modrinth.com/maven")
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("maven.modrinth:auraskills:9rSJ3THD")
    compileOnly("io.papermc.paper:paper-api:26.3.build.249-stable")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.jar {
    archiveBaseName.set("WinterDynamic")
    archiveVersion.set("2.1.8")
}

val simulation = tasks.register<JavaExec>("simulation") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("dev.winterdynamic.Simulation")
}
tasks.check { dependsOn(simulation) }
tasks.test { exclude("**/Simulation.class", "**/ThermometerPack.class") }

val pack = tasks.register<JavaExec>("thermometerPack") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("dev.winterdynamic.ThermometerPack")
    args(layout.buildDirectory.dir("packs").get().asFile.absolutePath)
}
tasks.assemble { dependsOn(pack) }
