plugins { id("org.jetbrains.kotlin.jvm") }
kotlin { jvmToolchain(17) }
dependencies {
    implementation(project(":core:domain"))
    implementation("org.lz4:lz4-java:1.8.0")
    testImplementation(kotlin("test"))
}
