plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.ksp)
}

kotlin {
    jvm {
        compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":data"))
            api(libs.room.runtime)
            implementation(libs.kotlinx.coroutines.core)
        }
        jvmMain.dependencies {
            implementation(libs.sqlite.bundled)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        jvmTest.dependencies {
            implementation(libs.kotlinx.serialization.json)
        }
    }
}

dependencies {
    add("kspJvm", libs.room.compiler)
    constraints {
        add("kspJvm", libs.guavaJvm) {
            because("Room's compiler requests a Guava version affected by GHSA-xxph-c9ww-hj94")
        }
        add("kspJvm", libs.sqliteJdbc) {
            because("Room's compiler bundles an older SQLite engine with known vulnerabilities")
        }
    }
}

val schemaDirectory = project.layout.projectDirectory.dir("schemas")

ksp {
    arg("room.schemaLocation", schemaDirectory.asFile.absolutePath)
}

tasks.withType<Test>().configureEach {
    systemProperty("opentv.schemaDirectory", schemaDirectory.asFile.absolutePath)
}
