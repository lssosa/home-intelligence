// Motor de reconstrucción en vivo: Kotlin puro (sin Android), para poder probarlo en la PC/CI
// con datos de referencia y usarlo igual dentro del APK.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    // la API Java de ONNX Runtime es la misma en PC y en Android: aquí sólo se compila contra ella;
    // la app usa onnxruntime-android y las pruebas la versión de escritorio (licencia MIT)
    compileOnly("com.microsoft.onnxruntime:onnxruntime:1.20.0")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.20.0")
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    useJUnit()
    maxHeapSize = "3g"
    testLogging { events("passed", "failed"); showStandardStreams = true }
    systemProperty("hi.dataset", System.getProperty("hi.dataset") ?: "")
    systemProperty("hi.out", System.getProperty("hi.out") ?: "")
}
