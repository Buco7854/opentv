buildscript {
    dependencies {
        constraints {
            // AGP brings these libraries onto the build classpath independently of the app.
            classpath("com.google.guava:guava:33.7.2-jre")
            classpath("org.apache.commons:commons-lang3:3.18.0")
            classpath("org.bitbucket.b_c:jose4j:0.9.6")
            classpath("org.bouncycastle:bcpkix-jdk18on:1.87")
            classpath("org.bouncycastle:bcprov-jdk18on:1.87")
            classpath("org.jdom:jdom2:2.0.6.1")
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
}

val androidToolGuavaVersion = libs.versions.guavaJvm.get()
val androidToolBouncyCastleVersion = libs.versions.bouncycastle.get()

subprojects {
    configurations.configureEach {
        // AGP resolves lint and instrumentation tooling on separate classpaths.
        if (name == "androidLintTool" || name.startsWith("unified-test-platform-")) {
            resolutionStrategy.force(
                "com.google.guava:guava:$androidToolGuavaVersion",
                "org.apache.commons:commons-lang3:3.18.0",
                "org.apache.httpcomponents:httpclient:4.5.14",
                "org.bouncycastle:bcpkix-jdk18on:$androidToolBouncyCastleVersion",
                "org.bouncycastle:bcprov-jdk18on:$androidToolBouncyCastleVersion",
                "org.bouncycastle:bcutil-jdk18on:$androidToolBouncyCastleVersion",
            )
            resolutionStrategy.eachDependency {
                if (requested.group == "io.netty" && requested.version?.startsWith("4.1.") == true) {
                    useVersion("4.1.142.Final")
                    because("AGP's instrumentation runner uses the Netty 4.1 security release line")
                }
            }
        }
    }
}
