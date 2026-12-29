import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

version = providers.gradleProperty("opentvVersion")
    .orElse(providers.environmentVariable("OPENTV_VERSION"))
    .orElse("dev")
    .get()

application {
    mainClass = "com.buco7854.opentv.server.MainKt"
    // Room's bundled SQLite driver loads a native library. JDK 25 warns unless
    // the unnamed application modules are explicitly allowed to do so.
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.jar {
    manifest {
        attributes["Implementation-Version"] = project.version
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

kotlin {
    compilerOptions.jvmTarget.set(JvmTarget.JVM_25)
}

// The React client (server/webapp) compiles into src/main/resources/web so the
// server jar ships the UI. Pass -PwebappPrebuilt when the output was already
// produced (e.g. by a dedicated node stage in the Dockerfile or CI).
val buildWebapp = tasks.register<Exec>("buildWebapp") {
    workingDir = file("webapp")
    commandLine("npm", "run", "ci-build")
    environment("npm_config_cache", layout.buildDirectory.dir("npm-cache").get().asFile.absolutePath)
    inputs.dir(file("webapp/src"))
    inputs.dir(file("webapp/public"))
    inputs.files(
        file("webapp/package.json"),
        file("webapp/package-lock.json"),
        file("webapp/index.html"),
        file("webapp/vite.config.ts"),
        file("webapp/tsconfig.json"),
    )
    outputs.dir(file("src/main/resources/web"))
    enabled = !project.hasProperty("webappPrebuilt")
}

tasks.processResources { dependsOn(buildWebapp) }

tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

dependencies {
    implementation(project(":core"))
    implementation(project(":data"))
    implementation(project(":server-contract"))
    implementation(project(":server-data"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.bouncycastle)
    // Keep WebAuthn4J's Jackson dependencies aligned on a patched release.
    implementation(platform(libs.jackson.bom))
    implementation(libs.webauthn4j.core)
    implementation(libs.nimbus.oidc)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.body.limit)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.ktor.server.compression)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.partial.content)
    implementation(libs.ktor.server.websockets)
    implementation(libs.logback.classic)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.server.test.host)
}
