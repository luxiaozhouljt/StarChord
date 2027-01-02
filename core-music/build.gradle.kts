import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Deliberately opt-in. This JDK workload is not part of test, check or CI.
tasks.register<JavaExec>("catalogBenchmark") {
    group = "verification"
    description = "Measure synthetic catalog operations on this JDK and export per-round timings."
    dependsOn(tasks.named("testClasses"))
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.starchord.app.core.library.CatalogBenchmark")
    args(layout.buildDirectory.file("reports/catalog-benchmark.csv").get().asFile.absolutePath)
    maxHeapSize = "768m"
}
