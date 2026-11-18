/*
 * Native CPython 3.14 front-end. The runtime dependency is the AST seam only: AstParser hands
 * constructor text to org.python.core, and SourceRefused carries a parse failure back. The tokenizer
 * and parser themselves still consume and produce plain Java values, so the Stage B pipeline can be
 * swapped in without touching the object model or the Stage A marshal loader.
 */
plugins {
    `java-library`
}

dependencies {
    api(project(":runtime"))
}
