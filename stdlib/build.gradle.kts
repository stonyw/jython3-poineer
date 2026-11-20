plugins {
    `java-library`
}

/*
 * The standard library travels as plain files, not as resources in a jar: replacing or upgrading
 * `Lib/` is meant to cost a directory copy, not a rebuild. `syncLib` assembles the pure-Python
 * modules — the ones the runtime does not implement in Java — from the reference installation the
 * rest of the build already uses, and `installDist` copies the result into the distribution.
 */
val referencePython: String =
        providers.gradleProperty("jy3.refPython")
                .orElse(providers.environmentVariable("JY3_REF_PYTHON"))
                .getOrElse("python3.14")

val script = layout.projectDirectory.file("tools/sync_lib.py").asFile
val libDirectory = rootProject.layout.projectDirectory.dir("Lib")

val syncLib by tasks.registering(Exec::class) {
    group = "build"
    description = "Assemble the pure-Python standard library into the source tree's Lib."
    inputs.file(script)
    outputs.dir(libDirectory)
    commandLine(referencePython, script.absolutePath, "--dest", libDirectory.asFile.absolutePath)
}

val checkLib by tasks.registering(Exec::class) {
    group = "verification"
    description = "Check that Lib matches the reference installation's pure-Python standard library."
    // `Lib/` is a build product, not a committed file: assembling it and then verifying the copy is
    // the meaningful check, and it also catches an assembly that half-finished on an earlier run.
    dependsOn(syncLib)
    commandLine(
            referencePython,
            script.absolutePath,
            "--dest",
            libDirectory.asFile.absolutePath,
            "--check"
    )
}

tasks.named("check") {
    dependsOn(checkLib)
}
