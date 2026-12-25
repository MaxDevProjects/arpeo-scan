import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions.jvmTarget = JvmTarget.JVM_17
}

// Le moteur n'emploie que les API Java d'OpenCV et d'ONNX Runtime, identiques sur Android et sur ordinateur :
// l'app apporte les bibliothèques Android, les tests celles de l'ordinateur.
val desktopPlatform = "linux-x86_64"

dependencies {
    compileOnly(libs.json) // sur Android, org.json fait partie du système
    compileOnly(libs.opencv.desktop)
    compileOnly(libs.onnxruntime.desktop)

    testImplementation(libs.junit)
    testImplementation(libs.json)
    testImplementation(libs.onnxruntime.desktop)
    for (library in listOf(libs.opencv.desktop, libs.openblas.desktop, libs.javacpp.desktop)) {
        testImplementation(library)
        testRuntimeOnly(library) { artifact { classifier = desktopPlatform } }
    }
}

tasks.test {
    dependsOn(rootProject.tasks.named("shrinkModels"))
    val models = rootProject.layout.buildDirectory.dir("models").get()
    inputs.dir(models).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("models", models.asFile.path)
    maxHeapSize = "3g"
}

/** Lit des images sur l'ordinateur : gradlew :engine:readScore --args="page1.jpg page2.jpg sortie.musicxml" */
tasks.register<JavaExec>("readScore") {
    group = "application"
    description = "Convertit des images de partition en MusicXML sur l'ordinateur"
    dependsOn(rootProject.tasks.named("shrinkModels"))
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "com.clowerstudio.arpeoscan.engine.DesktopKt"
    systemProperty("models", rootProject.layout.buildDirectory.dir("models").get().asFile.path)
    workingDir = rootProject.projectDir
}
