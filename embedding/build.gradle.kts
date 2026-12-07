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
 * `lib/python3.14/build-details.json` is the installed tree's own description, which CPython's
 * installer writes beside the standard library. Gradle assembles the tree, so the installed launcher
 * writes the file once `installDist` has copied `Lib/`; the values then come from the runtime the
 * tree contains, which keeps the file consistent with `sys.version_info` and `sys.implementation`.
 */
val writeBuildDetails by tasks.registering(Exec::class) {
    group = "build"
    description = "Write build-details.json beside the installed standard library."
    mustRunAfter(tasks.named("installDist"))
    val launcher = layout.buildDirectory.file("install/jy3/bin/jy3").get().asFile
    val script = layout.projectDirectory.file("tools/build_details.py").asFile
    commandLine(launcher.absolutePath, script.absolutePath)
}
tasks.named("installDist") {
    finalizedBy(writeBuildDetails)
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
        val appHome =
                "APP_HOME=\$( cd -P \"\${APP_HOME:-./}..\" > /dev/null && printf '%s\\n' \"\$PWD\" ) || exit"
        require(text.contains(appHome)) {
            "the unix start script no longer computes APP_HOME: $script"
        }
        // A virtual environment places a copy (or a link) of this script in `<env>/bin` beside a
        // `pyvenv.cfg`. The environment's prefixes differ from the installation's, but the jars and
        // the standard library still come from the installation named in that file, so APP_HOME is
        // redirected there while the four prefixes are handed to the runtime separately.
        val venv = """
            |# A pyvenv.cfg beside the invoked script makes this a virtual environment: prefixes point
            |# at the environment, while the installation it was made from supplies the class path.
            |JY3_INVOKED_HOME=${'$'}( cd "${'$'}( dirname "${'$'}0" )" > /dev/null 2>&1 && printf '%s\n' "${'$'}PWD" )
            |JY3_PREFIX="${'$'}APP_HOME"
            |JY3_BASE_PREFIX="${'$'}APP_HOME"
            |JY3_EXECUTABLE="${'$'}APP_HOME/bin/jy3"
            |JY3_BASE_EXECUTABLE="${'$'}JY3_EXECUTABLE"
            |if [ -f "${'$'}JY3_INVOKED_HOME/../pyvenv.cfg" ]; then
            |    JY3_PREFIX=${'$'}( cd "${'$'}JY3_INVOKED_HOME/.." > /dev/null 2>&1 && printf '%s\n' "${'$'}PWD" )
            |    JY3_EXECUTABLE="${'$'}JY3_INVOKED_HOME/${'$'}( basename "${'$'}0" )"
            |    JY3_BASE_EXECUTABLE=${'$'}( sed -n 's/^executable = //p' "${'$'}JY3_PREFIX/pyvenv.cfg" 2>/dev/null | tail -n 1 )
            |    if [ -z "${'$'}JY3_BASE_EXECUTABLE" ]; then
            |        JY3_BASE_HOME=${'$'}( sed -n 's/^home = //p' "${'$'}JY3_PREFIX/pyvenv.cfg" 2>/dev/null | tail -n 1 )
            |        if [ -n "${'$'}JY3_BASE_HOME" ]; then
            |            JY3_BASE_EXECUTABLE="${'$'}JY3_BASE_HOME/${'$'}( basename "${'$'}0" )"
            |        fi
            |    fi
            |    if [ -n "${'$'}JY3_BASE_EXECUTABLE" ]; then
            |        JY3_BASE_PREFIX=${'$'}( dirname "${'$'}( dirname "${'$'}JY3_BASE_EXECUTABLE" )" )
            |        APP_HOME="${'$'}JY3_BASE_PREFIX"
            |    fi
            |fi
            |# An embeddable installation's <executable>._pth file replaces the whole import path; the
            |# launcher reads it and also turns on isolated mode, as the reference does. Only the shell
            |# knows which file was invoked, so its path travels in a property.
            |JY3_PTH=""
            |JY3_PTH_FILE="${'$'}JY3_INVOKED_HOME/${'$'}( basename "${'$'}0" )._pth"
            |if [ -f "${'$'}JY3_PTH_FILE" ]; then
            |    JY3_PTH="${'$'}JY3_PTH_FILE"
            |fi
            |""".trimMargin()
        script.writeText(
                text.replace(appHome, appHome + "\n" + venv)
                        .replace(
                                anchor,
                                "        \"-Djy3.prefix=\$JY3_PREFIX\" \\\n"
                                        + "        \"-Djy3.base_prefix=\$JY3_BASE_PREFIX\" \\\n"
                                        + "        \"-Djy3.executable=\$JY3_EXECUTABLE\" \\\n"
                                        + "        \"-Djy3.base_executable=\$JY3_BASE_EXECUTABLE\" \\\n"
                                        + "        \"-Djy3.pth=\$JY3_PTH\" \\\n"
                                        + anchor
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
    dependsOn(writeBuildDetails)
    systemProperty(
            "jy3.launcher",
            layout.buildDirectory.file("install/jy3/bin/jy3").get().asFile.absolutePath
    )
    // The checkout itself, for the tests that measure the source-tree layout: `Lib/` beside the
    // settings file is the landmark the launcher searches for when no installation names a prefix.
    systemProperty("jy3.root", rootProject.layout.projectDirectory.asFile.absolutePath)
}
