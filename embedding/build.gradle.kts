plugins {
    `java-library`
    application
}

dependencies {
    api(project(":runtime"))
    // The native front end ships as the default (M5.3). `FrontEnd` still reaches it reflectively, so
    // a custom class path that leaves the jar out gets a sentence rather than a linkage error; this
    // dependency is what puts it on the launcher's own class path and in `installDist`.
    implementation(project(":front-native314"))
    implementation(project(":javainterop"))
    // Stage A is not on the distribution's runtime class path (M5 follow-up 2): the default is the
    // native front end, and `installDist`/`distZip`/`distTar` no longer carry its jar. It stays a test
    // dependency because the launcher tests hand children the test class path to exercise an explicit
    // `jy3.compiler=stage-a`. `./gradlew :front-cpython314:jar` still builds the jar for anyone who
    // wants that optional front end; it is added to a class path by hand.
    testImplementation(project(":front-cpython314"))
}

application {
    // Produces build/install/jy3/bin/jy3, the launcher the harness protocol speaks to.
    applicationName = "jy3"
    mainClass.set("org.python.util.jy3")
}

/*
 * The distribution carries the standard library as files beside the jars, the way an installation
 * does: `lib/python3.14` under the prefix `bin/jy3` names through `sys.prefix`. `Lib/` is assembled
 * by `:stdlib:syncLib` from the reference installation, and replacing it later needs no rebuild.
 */
distributions {
    main {
        contents {
            from(rootProject.layout.projectDirectory.dir("Lib")) {
                into("lib/python3.14")
            }
        }
    }
}

listOf("installDist", "distZip", "distTar").forEach { name ->
    tasks.named(name) {
        dependsOn(":stdlib:syncLib")
    }
}

/*
 * `sys.executable` is the absolute path of the program that started the run, and the launcher is the
 * only thing that knows it. Gradle writes the start script, so the path is spliced in there rather
 * than guessed by the runtime: `$APP_HOME` is the installed prefix, and the script is the file the
 * user typed. A JVM entered some other way (`java -cp ... org.python.util.jy3`) has no launcher to
 * name, and `PyRuntime` keeps the bare `jy3` for it instead of inventing a path. The same
 * `$APP_HOME` is `sys.prefix`: the launcher derives the standard library's directory from it.
 */
tasks.named<org.gradle.jvm.application.tasks.CreateStartScripts>("startScripts") {
    doLast {
        val script = unixScript
        val anchor = "        -classpath \"\$CLASSPATH\" \\\n"
        val text = script.readText()
        require(text.contains(anchor)) {
            "the unix start script no longer carries the classpath argument: $script"
        }
        script.writeText(
                text.replace(
                        anchor,
                        "        \"-Djy3.prefix=\$APP_HOME\" \\\n"
                                + "        \"-Djy3.executable=\$APP_HOME/bin/jy3\" \\\n" + anchor
                )
        )
    }
}

/*
 * The launcher tests run the runtime as a process. When the installed launcher exists they hand its
 * absolute path to that process, so `sys.executable` answers the same way it does for a user; the
 * corpus then spawns real children through it.
 */
tasks.test {
    dependsOn("installDist")
    systemProperty(
            "jy3.launcher",
            layout.buildDirectory.file("install/jy3/bin/jy3").get().asFile.absolutePath
    )
    // The checkout itself, for the tests that measure the source-tree layout: `Lib/` beside the
    // settings file is the landmark the launcher searches for when no installation names a prefix.
    systemProperty("jy3.root", rootProject.layout.projectDirectory.asFile.absolutePath)
}
