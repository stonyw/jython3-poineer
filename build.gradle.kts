import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.jvm.toolchain.JavaLanguageVersion

plugins {
    base
}

allprojects {
    group = "org.jython3"
    version = "0.1.0-M0"
}

subprojects {
    plugins.withType<JavaPlugin> {
        configure<JavaPluginExtension> {
            // Java 21 LTS is the floor and the target. JDK 27 may run the build; it must not be the target.
            toolchain.languageVersion.set(JavaLanguageVersion.of(21))
            withSourcesJar()
        }

        tasks.withType<JavaCompile>().configureEach {
            options.release.set(21)
            options.encoding = "UTF-8"
            options.compilerArgs.add("-parameters")
        }

        dependencies {
            "testImplementation"(platform(rootProject.libs.junit.bom))
            "testImplementation"(rootProject.libs.junit.jupiter)
            "testImplementation"(rootProject.libs.assertj.core)
            "testRuntimeOnly"(rootProject.libs.junit.platform.launcher)
        }

        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
            testLogging {
                exceptionFormat = TestExceptionFormat.FULL
                events("failed", "skipped")
            }
        }
    }
}

/** Prints the JDK the build actually resolved, so jenv selection is verifiable in one command. */tasks.register("doctor") {
    group = "verification"
    description = "Reports jenv/daemon/toolchain Java versions and the CPython reference binary."
    notCompatibleWithConfigurationCache("prints live environment state")
    doLast {
        val jh = System.getProperty("java.home")
        val release = File(jh, "release").takeIf { it.exists() }
            ?.readLines()?.firstOrNull { it.startsWith("JAVA_VERSION=") }
        println("gradle daemon java.home : $jh")
        println("  release               : ${release?.replace("JAVA_VERSION=", "") ?: "unknown"}")
        println("  vendor                : ${System.getProperty("java.vendor")}")
        println("  JAVA_HOME env         : ${System.getenv("JAVA_HOME") ?: "unset"}")
        println("  jenv .java-version    : ${File(rootDir, ".java-version").takeIf { it.exists() }?.readText()?.trim()}")
        println("  build target (release): 21")
    }
}

/*
 * Maven coordinates for embedding this runtime in a Java project. The four modules that make up the
 * embedding surface are published; `front-cpython314` is the optional Stage A front end and stays
 * out, exactly as it stays out of the distribution's class path (M5 follow-up 2). `groupId` is the
 * separate coordinate D7 records, so nothing collides with Jython 2.7's `org.python` artifacts.
 *
 * `publishToMavenLocal` is the local verification path: a consumer project that resolves
 * `org.jython3:embedding:0.1.0-M0` from `mavenLocal()` gets the jars plus the poms' dependency
 * graph, and `tutorial/examples` records the call that proves it.
 */
listOf("runtime", "javainterop", "embedding", "front-native314").forEach { name ->
    project(name) {
        pluginManager.apply("maven-publish")
        // `components["java"]` only exists once `java-library` has been applied, and this block runs
        // while the root project is configured — before the subproject's own build script is.
        plugins.withId("java-library") {
            extensions.configure<PublishingExtension> {
                publications {
                    create<MavenPublication>("maven") {
                        val moduleName: String = project.name
                        from(components["java"])
                        // `name`/`description`/`url` on the POM are Gradle properties, but a bare
                        // `name` inside this nested block would resolve to the enclosing project's;
                        // the local keeps the receiver explicit.
                        val mavenPom = pom
                        mavenPom.name.set("Jython3 $moduleName")
                        mavenPom.description.set(
                                "A Python 3.14 runtime on the JVM: $moduleName module."
                        )
                        mavenPom.url.set("https://github.com/jython3/jython3")
                    }
                }
            }
        }
    }
}
