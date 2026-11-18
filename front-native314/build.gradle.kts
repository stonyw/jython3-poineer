/*
 * Native CPython 3.14 front-end. Deliberately has no dependency on :runtime or :front-cpython314:
 * it consumes and produces plain Java values so the Stage B pipeline can be swapped in without
 * touching the object model or the Stage A marshal loader.
 */
plugins {
    `java-library`
}
