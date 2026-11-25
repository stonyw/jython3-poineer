package org.python.javaclass;

import java.io.File;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Which Java packages the JVM can see, and what is in them.
 *
 * <p>Jython 2.7 reads the JDK by walking the {@code jrt:/} file system with ASM and caches the result in
 * a {@code packages.idx} resource. That works, but it is a second, hand-maintained view of the module
 * system, and on a JDK 21 runtime it is unnecessary: {@link Module#getPackages()} answers "what packages
 * does this module have" and the boot layer knows every module in the image. What is still missing is
 * the application class path, and that is a directory listing plus one {@link JarFile} per entry — built
 * lazily, on the first import that needs it, so a script that never mentions {@code java} never pays.
 *
 * <p>Class names are read the same way but only for the package a star import asks about, which is the
 * one place the whole of a package has to be known at once. There the class path's listing is kept from
 * the scan that found the packages, and a JDK package's is one {@code jrt:} directory read — no bytecode
 * is parsed, because {@code __all__} needs names rather than signatures.
 *
 * <p>Two limits, both deliberate. {@code getPackages()} lists packages a module does not export as well
 * as ones it does, so {@code import sun.misc} resolves here even where a compiled Java program would be
 * refused; the JPMS boundary is enforced at the call that needs the access, not at the import. And a
 * class reachable only through a loader built at run time is invisible to a {@code java.class.path}
 * index, so that caller has to say so — the loader this index uses is the one that loaded interop itself.
 *
 * <p>{@link #addClassPath} is how a caller says so. The launcher's {@code -cp} names entries that are on
 * neither {@code java.class.path} nor the module path, and both halves have to learn about them: the
 * index, so {@code import pkg} finds the package, and a loader, so the class inside it can be fetched.
 * Entries are scanned into the index when it already exists and remembered when it does not; the one
 * requirement is that the call lands before the first Java import needs either half.
 */
final class PackageIndex {

    /** Every package name, and every dotted head of one, so {@code java} is there for {@code java.util}. */
    private final Set<String> packages = new LinkedHashSet<>();

    /** Package to the classes found under it on the class path, nested classes left out. */
    private final Map<String, Set<String>> classPathClasses = new LinkedHashMap<>();

    /** Package to the named module holding it, which is the address a {@code jrt:} listing needs. */
    private final Map<String, String> moduleOf = new LinkedHashMap<>();

    /** Package to its published names, computed on the first star import and kept for the rest of the run. */
    private final Map<String, List<String>> members = new LinkedHashMap<>();

    private static volatile PackageIndex instance;

    /** Entries {@link #addClassPath} was given, kept for a loader built before the index exists. */
    private static final List<Path> extraEntries = new ArrayList<>();

    /** Entries as URLs, so the loader that fetches a class sees the same roots the index scanned. */
    private static final List<URL> extraUrls = new ArrayList<>();

    /** The loader for those entries, or null while there are none. */
    private static volatile ClassLoader extraLoader;

    private PackageIndex() {
    }

    private static PackageIndex get() {
        PackageIndex local = instance;
        if (local == null) {
            synchronized (PackageIndex.class) {
                local = instance;
                if (local == null) {
                    local = new PackageIndex();
                    local.readModules();
                    local.readClassPath();
                    for (Path entry : extraEntries) {
                        local.readEntry(entry);
                    }
                    instance = local;
                }
            }
        }
        return local;
    }

    /** Whether {@code dotted} is a Java package a Python import may name. */
    static boolean isPackage(String dotted) {
        return get().packages.contains(dotted);
    }

    /**
     * Add class path entries the launcher was given with {@code -cp}, for the rest of this run.
     *
     * <p>Each entry is a directory of class files or a jar, and one entry may name several of them
     * separated by {@link File#pathSeparator}, the way {@code java -cp} accepts a list. A place that
     * does not exist is skipped, which is what {@code java -cp} does with one: a class path is a list
     * of places to look, not a list of promises. The loader delegates to the one that loaded interop
     * itself, so a class already on the JVM's own path stays the same class, and only names these
     * entries add are found through the new loader.
     *
     * <p>Call it before the first Java import: the index is built once, and a star import caches a
     * package's names on first use.
     */
    static synchronized void addClassPath(List<String> entries) {
        List<URL> urls = new ArrayList<>();
        for (String entry : entries) {
            for (String piece : entry.split(File.pathSeparator)) {
                if (piece.isEmpty()) {
                    continue;
                }
                Path path = Path.of(piece);
                if (!Files.exists(path)) {
                    continue;
                }
                try {
                    urls.add(path.toUri().toURL());
                } catch (MalformedURLException impossible) {
                    throw new IllegalStateException("cannot name a class path entry: " + piece, impossible);
                }
                extraEntries.add(path);
                if (instance != null) {
                    instance.readEntry(path);
                }
            }
        }
        if (urls.isEmpty()) {
            return;
        }
        extraUrls.addAll(urls);
        extraLoader = new URLClassLoader(
                extraUrls.toArray(URL[]::new), PackageIndex.class.getClassLoader());
        if (instance != null) {
            // A star import may already have cached the names these entries add to.
            instance.members.clear();
        }
    }

    /**
     * The names {@code from <dotted> import *} binds: the classes the package holds and the packages under
     * it, sorted.
     *
     * <p>Sorted, because a star import is a Python statement and two runs of one script should bind the
     * same names in the same order — {@code Files.list} makes no promise about the order it reads a
     * directory in, and a class path is a list of roots rather than one tree.
     */
    static List<String> membersOf(String dotted) {
        return get().memberNames(dotted);
    }

    /**
     * Load a class by its binary name, without initializing it.
     *
     * <p>Null rather than an exception, because a caller has to try {@code Widget.Builder} and
     * {@code Widget$Builder} and {@code widget} before it can say what the name was meant for, and it is
     * the caller that knows how to phrase the failure.
     */
    static Class<?> load(String binaryName) {
        try {
            return Class.forName(binaryName, false, classLoader());
        } catch (ClassNotFoundException | LinkageError absent) {
            return null;
        }
    }

    /**
     * The loader {@code -cp} entries are fetched through, or the runtime's own when there are none.
     *
     * <p>Also what the launching program should hand the JVM as the context class loader, so that a
     * service the JVM looks up through it — a JDBC driver, a {@link java.util.ServiceLoader} — is found
     * in the same namespace as {@code import java} of the same jar.
     */
    static ClassLoader classLoader() {
        ClassLoader loader = extraLoader;
        return loader == null ? PackageIndex.class.getClassLoader() : loader;
    }

    /** The package half of a class name, which is what {@code __module__} of a Java class reports. */
    static String packageOf(Class<?> type) {
        String binary = type.getName();
        int lastDot = binary.lastIndexOf('.');
        return lastDot < 0 ? "" : binary.substring(0, lastDot);
    }

    // --- building ------------------------------------------------------------------------

    private void readModules() {
        // The boot layer holds every module in the image plus the unnamed module that reads the class
        // path, so this one call covers the JDK without walking jrt:/ at all.
        for (Module module : ModuleLayer.boot().modules()) {
            for (String name : module.getPackages()) {
                add(name);
                if (module.isNamed()) {
                    moduleOf.putIfAbsent(name, module.getName());
                }
            }
        }
    }

    private void readClassPath() {
        for (String entry : System.getProperty("java.class.path", "").split(File.pathSeparator)) {
            if (entry.isEmpty()) {
                continue;
            }
            readEntry(Path.of(entry));
        }
    }

    /** One directory of class files, or one jar; anything else is not a place a class comes from. */
    private void readEntry(Path entry) {
        if (Files.isDirectory(entry)) {
            readDirectory(entry);
        } else if (Files.isRegularFile(entry)) {
            readJar(entry);
        }
    }

    private void readDirectory(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(Files::isRegularFile)
                    .filter(file -> file.toString().endsWith(".class"))
                    .forEach(classFile -> record(root.relativize(classFile).toString()));
        } catch (IOException unreadable) {
            // A class path entry that cannot be listed is a missing package, not a broken run.
        }
    }

    private void readJar(Path jar) {
        try (JarFile file = new JarFile(jar.toFile())) {
            Enumeration<JarEntry> entries = file.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.endsWith(".class")) {
                    record(name);
                }
            }
        } catch (IOException unreadable) {
            // As above: one unreadable jar must not make `import java.util` fail.
        }
    }

    /** Keep {@code org/python/interop/fixtures/Widget.class} as a class in its package. */
    private void record(String slashSeparatedPath) {
        int cut = slashSeparatedPath.lastIndexOf('/');
        if (cut <= 0) {
            return; // the unnamed package, which no Python import can name anyway
        }
        String fileName = slashSeparatedPath.substring(cut + 1);
        if (isDescriptor(fileName)) {
            return; // a module's descriptor is not evidence that a package exists
        }
        String dotted = slashSeparatedPath.substring(0, cut).replace('/', '.');
        add(dotted);
        String simple = simpleClassName(fileName);
        if (simple != null) {
            classPathClasses.computeIfAbsent(dotted, key -> new LinkedHashSet<>()).add(simple);
        }
    }

    /** {@code java.util.concurrent} also makes {@code java}, {@code java.util} and itself a package. */
    private void add(String dotted) {
        int at = 0;
        while ((at = dotted.indexOf('.', at + 1)) > 0) {
            packages.add(dotted.substring(0, at));
        }
        packages.add(dotted);
    }

    // --- members --------------------------------------------------------------------------

    private synchronized List<String> memberNames(String dotted) {
        List<String> cached = members.get(dotted);
        if (cached == null) {
            cached = List.copyOf(found(dotted));
            members.put(dotted, cached);
        }
        return cached;
    }

    private Set<String> found(String dotted) {
        Set<String> names = new TreeSet<>();
        Set<String> onPath = classPathClasses.get(dotted);
        if (onPath != null) {
            names.addAll(onPath);
        }
        String prefix = dotted + ".";
        for (String candidate : packages) {
            if (candidate.startsWith(prefix) && candidate.indexOf('.', prefix.length()) < 0) {
                names.add(candidate.substring(prefix.length()));
            }
        }
        String module = moduleOf.get(dotted);
        if (module != null) {
            names.addAll(readImage(module, dotted));
        }
        return names;
    }

    /**
     * The classes one JDK package holds, read from the runtime image.
     *
     * <p>An empty answer is the right answer for anything that cannot be read: a package with no classes
     * in it — {@code java} itself, which only holds sub-packages — is legal, and one custom image that
     * has no {@code jrt:} provider must not cost every import its error message.
     */
    private static Set<String> readImage(String module, String dotted) {
        Set<String> names = new LinkedHashSet<>();
        try {
            FileSystem image = FileSystems.getFileSystem(URI.create("jrt:/"));
            try (Stream<Path> listing =
                    Files.list(image.getPath("/modules", module, dotted.replace('.', '/')))) {
                listing.filter(path -> !Files.isDirectory(path))
                        .map(path -> simpleClassName(path.getFileName().toString()))
                        .filter(Objects::nonNull)
                        .forEach(names::add);
            }
        } catch (IOException | RuntimeException unreadable) {
            return Set.of();
        }
        return names;
    }

    /**
     * {@code Widget.class} as {@code Widget}, or null for a file no Python name can spell.
     *
     * <p>{@code Widget$Builder} is the case that matters: a nested class is real and importable, but only
     * as {@code Widget.Builder}, which is exactly how Java reaches it. A star import that bound a name with
     * a {@code $} in it would put a word into the namespace that no expression could write.
     */
    private static String simpleClassName(String fileName) {
        if (!fileName.endsWith(".class") || fileName.contains("$") || isDescriptor(fileName)) {
            return null;
        }
        return fileName.substring(0, fileName.length() - ".class".length());
    }

    /** {@code module-info} and {@code package-info} describe a package; neither is a class to bind. */
    private static boolean isDescriptor(String fileName) {
        return fileName.equals("module-info.class") || fileName.startsWith("package-info");
    }
}
