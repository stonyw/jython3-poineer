package org.python.core;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * The {@code open} builtin: {@code _io}'s argument layer over the stream classes this runtime already
 * has.
 *
 * <p>What the reference decides here, and the order it decides it in, is the part worth keeping. The
 * clinic converts {@code mode}, {@code buffering}, {@code encoding}, {@code errors}, {@code newline}
 * and {@code closefd} before the name is looked at at all, and a name that is neither an integer nor a
 * path is refused before the mode string is parsed. The mode string is then read a character at a
 * time, where a repeated flag is an {@code invalid mode} and a mix of {@code b} and {@code t} is
 * refused only after the whole string has been walked. {@code _io.FileIO} next converts the name —
 * which is where a number that is not an integer is refused — rejects an empty mode with the capital
 * sentence, refuses {@code closefd=False} with a file name, and hands {@code opener} the name and the
 * flags. Only once the file is open does a text stream refuse {@code buffering=0}, an illegal
 * {@code newline} and an unknown {@code encoding}, in that order.
 *
 * <p>Buffering is chosen the way {@code _io} chooses it: a text stream always sits on a
 * {@link PyBufferedReader} over a {@link PyFileIO}, and so does a binary one unless
 * {@code buffering=0} asked for the descriptor itself. A negative size means
 * {@code io.DEFAULT_BUFFER_SIZE}, {@code 1} means line buffering in text mode and the default block in
 * binary mode, and a size above one is the block the reader fills its store from.
 *
 * <p>Every mode is wired: {@code r}, {@code w}, {@code x} and {@code a}, each with or without
 * {@code +}, in text or binary. The caller's spelling is what a text stream reports as {@code mode},
 * while a binary stream reports the flags {@code FileIO} derived from them — {@code w+b} reads back
 * {@code 'rb+'}, {@code a+b} {@code 'ab+'}, {@code xb} {@code 'xb'} — because that is the string the
 * reference files. A bytes path is read as UTF-8, which is the file system's own spelling on this
 * platform; an opener is called for the descriptor it answers, which is how {@code tempfile} uses one.
 */
final class Open {

    /** The eight rows of the clinic signature, in the order a positional argument fills them. */
    private static final String[] PARAMETERS = {
        "file", "mode", "buffering", "encoding", "errors", "newline", "closefd", "opener"
    };

    private Open() {
    }

    /** The one function {@code builtins} and {@code _io} both file, so {@code _io.open is open}. */
    private static final class Holder {
        static final PyNativeFunction FUNCTION =
                new PyNativeFunction("open", Open::open).documented(DOC).moduleNamed("_io");
    }

    static PyNativeFunction function() {
        return Holder.FUNCTION;
    }

    private static PyObject open(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords("open", args, kwNames, PARAMETERS, 1, 8);
        String mode = modeText(values[1]);
        int buffering = bufferingValue(values[2]);
        String encoding = optionalText("encoding", values[3]);
        String errors = optionalText("errors", values[4]);
        String newline = optionalText("newline", values[5]);
        boolean closefd = values[6] == null || Slots.truth(values[6]);
        PyObject opener = values[7];

        PyObject file = fspath(values[0]);
        String path = null;
        boolean descriptorNumber = false;
        boolean numeric = false;
        if (file instanceof PyStr text) {
            path = text.getValue();
        } else if (file instanceof PyBytes bytes) {
            // A bytes name is the file system's own spelling; this runtime names files through a
            // String, so the bytes are read as UTF-8 and no second encoding step happens.
            path = new String(bytes.getValue(), java.nio.charset.StandardCharsets.UTF_8);
        } else if (Numbers.isNumber(file)) {
            numeric = true;
            descriptorNumber = file instanceof PyInt || file instanceof PyBool;
        } else {
            throw pathTypeError(file);
        }

        Mode parsed = parseMode(mode);
        if (parsed.binary) {
            if (encoding != null) {
                throw Slots.valueError("binary mode doesn't take an encoding argument");
            }
            if (errors != null) {
                throw Slots.valueError("binary mode doesn't take an errors argument");
            }
            if (newline != null) {
                throw Slots.valueError("binary mode doesn't take a newline argument");
            }
        }
        if (numeric && !descriptorNumber) {
            throw pathTypeError(file);
        }
        if (parsed.count() == 0) {
            throw Slots.valueError(
                    "Must have exactly one of create/read/write/append mode and at most one plus");
        }
        PyRuntime.raiseAuditEvent(
                "open", file, PyStr.of(rawMode(parsed)), PyInt.of(openFlags(parsed)));
        if (descriptorNumber) {
            return descriptorStream(file, parsed, buffering, closefd, mode, encoding, errors, newline);
        }
        if (!closefd) {
            throw Slots.valueError("Cannot use closefd=False with file name");
        }
        if (opener != null && opener != PyNone.INSTANCE) {
            // `tempfile` hands over an opener that answers a descriptor it has already made, so the
            // stream is that number rather than a second open of the same name.
            return descriptorStream(
                    PyInt.of(descriptorFromOpener(opener, path, parsed)), parsed, buffering, closefd,
                    mode, encoding, errors, newline);
        }

        String ioMode = ioMode(parsed);
        PyFileIO raw = descriptor(path, parsed, ioMode);
        if (file instanceof PyBytes spelling) {
            // `name` hands back the object the caller used, so a bytes path stays bytes.
            raw.displayName(spelling);
        }
        if (parsed.binary) {
            return buffering == 0
                    ? raw
                    : new PyBufferedReader(
                            raw, bufferType(parsed), parsed.readable(), parsed.writable(),
                            bufferedSize(buffering));
        }
        try {
            return text(raw, path, buffering, encoding, errors, newline, mode, parsed);
        } catch (RuntimeException failure) {
            raw.close();
            throw failure;
        }
    }

    /**
     * {@code FileIO(file, mode='r', closefd=True, opener=None)} whose type is a class written over
     * {@code FileIO}: the same descriptor {@code open()} would make, under the subclass's identity.
     *
     * <p>The reference's {@code FileIO} works in {@code tp_new} and has no Python-level initialiser to
     * repeat, so everything the constructor decides is decided here.
     */
    static PyFileIO fileIo(PyType kind, PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "FileIO", args, kwNames, new String[] {"file", "mode", "closefd", "opener"}, 1, 4);
        String mode = values[1] == null ? "r" : modeText(values[1]);
        boolean closefd = values[2] == null || Slots.truth(values[2]);
        PyObject opener = values[3];

        PyObject file = fspath(values[0]);
        String path = null;
        boolean descriptorNumber = false;
        boolean numeric = false;
        if (file instanceof PyStr text) {
            path = text.getValue();
        } else if (file instanceof PyBytes bytes) {
            path = new String(bytes.getValue(), java.nio.charset.StandardCharsets.UTF_8);
        } else if (Numbers.isNumber(file)) {
            numeric = true;
            descriptorNumber = file instanceof PyInt || file instanceof PyBool;
        } else {
            throw pathTypeError(file);
        }

        Mode parsed = parseMode(mode);
        if (parsed.count() == 0) {
            throw Slots.valueError(
                    "Must have exactly one of create/read/write/append mode and at most one plus");
        }
        if (parsed.text) {
            // `FileIO` is the raw layer: its mode parser has no `t` and no text at all.
            throw invalidMode(mode);
        }
        if (numeric && !descriptorNumber) {
            throw pathTypeError(file);
        }
        PyRuntime.raiseAuditEvent("open", file, PyStr.of(mode), PyInt.of(openFlags(parsed)));
        if (descriptorNumber) {
            if (file instanceof PyBool) {
                PyRuntime.warn("bool is used as a file descriptor", "RuntimeWarning");
            }
            int fd = Numbers.asIndex(file).intValue();
            if (fd < 0) {
                // `fileio_init` refuses a negative number before it ever reaches `dup`/`fstat`.
                throw Slots.valueError("negative file descriptor");
            }
            if (!Fds.known(fd)) {
                throw PyRaise.of(PyOSError.create(
                        ExceptionTypes.OS_ERROR,
                        new PyObject[] {PyInt.of(9), PyStr.of("Bad file descriptor")}));
            }
            if (Fds.isFile(fd)) {
                PyFileIO raw = PyFileIO.forDescriptor(kind, Integer.toString(fd), fd, closefd,
                        parsed.readable(), parsed.writable(), parsed.appending, ioMode(parsed));
                raw.displayName(PyInt.of(fd));
                return raw;
            }
            // A pipe has no file to position, so the raw layer is the stream itself — which is what makes
            // `seekable()` False and `seek` the descriptor's own `ESPIPE` rather than a null read.
            if (parsed.readable() && parsed.writable()) {
                throw Slots.notImplemented(
                        "FileIO() on a file descriptor for reading and writing at once");
            }
            PyFileIO raw = parsed.writable()
                    ? new PyFileIO(kind, Integer.toString(fd), Fds.outputStream(fd), fd, closefd)
                    : new PyFileIO(kind, Integer.toString(fd), Fds.inputStream(fd), fd, closefd);
            raw.displayName(PyInt.of(fd));
            return raw;
        }
        if (!closefd) {
            throw Slots.valueError("Cannot use closefd=False with file name");
        }
        if (opener != null && opener != PyNone.INSTANCE) {
            return PyFileIO.forDescriptor(
                    kind, path, descriptorFromOpener(opener, path, parsed), closefd,
                    parsed.readable(), parsed.writable(), parsed.appending, ioMode(parsed));
        }
        return descriptor(path, parsed, ioMode(parsed), kind);
    }

    /**
     * {@code io.open(fd, mode)}: the descriptor is one this runtime handed out, so the stream is the
     * in-memory pipe end rather than a file.
     *
     * <p>A descriptor that names a real file answers a text mode as well, wrapped the way {@code open()}
     * would wrap it: {@code os.fdopen} is the caller, and it only ever hands over a file. A pipe end in
     * text mode would have to name the descriptor and pick a codec, and nothing in {@code subprocess}
     * asks for one: its two ends are always wrapped as {@code 'rb'} or {@code 'wb'}.
     */
    private static PyObject descriptorStream(
            PyObject file, Mode parsed, int buffering, boolean closefd,
            String mode, String encoding, String errors, String newline) {
        if (file instanceof PyBool) {
            // `_io.FileIO` warns rather than refusing, because `True` is 1 and `os.fdopen(True)` used to
            // return a stream on stdout; under `-W error` the test framework turns this into the failure.
            PyRuntime.warn("bool is used as a file descriptor", "RuntimeWarning");
        }
        int fd = Numbers.asIndex(file).intValue();
        if (fd < 0) {
            // `fileio_init` refuses a negative number before it ever reaches `dup`/`fstat`.
            throw Slots.valueError("negative file descriptor");
        }
        if (!Fds.known(fd)) {
            throw PyRaise.of(PyOSError.create(
                    ExceptionTypes.OS_ERROR,
                    new PyObject[] {PyInt.of(9), PyStr.of("Bad file descriptor")}));
        }
        if (!parsed.binary) {
            PyFileIO raw;
            if (Fds.isFile(fd)) {
                raw = PyFileIO.forDescriptor(Integer.toString(fd), fd, closefd,
                        parsed.readable(), parsed.writable(), false, ioMode(parsed));
            } else if (parsed.readable() && parsed.writable()) {
                throw Slots.notImplemented(
                        "open() on a file descriptor for reading and writing at once");
            } else {
                // A pipe end in text mode is the same one-direction buffer the binary branch builds:
                // `os.fdopen(pipe, 'rt')` reads characters through the pipe's own input stream.
                raw = parsed.writable()
                        ? new PyFileIO(Integer.toString(fd), Fds.outputStream(fd), fd, closefd)
                        : new PyFileIO(Integer.toString(fd), Fds.inputStream(fd), fd, closefd);
            }
            // `FileIO(3).name` is the descriptor itself, not its spelling; `gzip` and friends rely on
            // telling an integer name from a path.
            raw.displayName(PyInt.of(fd));
            try {
                return text(raw, Integer.toString(fd), buffering, encoding, errors, newline,
                        mode, parsed);
            } catch (RuntimeException failure) {
                raw.close();
                throw failure;
            }
        }
        if (parsed.readable() && parsed.writable()) {
            if (Fds.isFile(fd)) {
                // A real file answers both halves of the traffic; the handle stays the descriptor's.
                PyFileIO both = PyFileIO.forDescriptor(
                        Integer.toString(fd), fd, closefd, true, true, false, "rb+");
                both.displayName(PyInt.of(fd));
                return both;
            }
            throw Slots.notImplemented(
                    "open() on a file descriptor for reading and writing at once");
        }
        PyFileIO raw;
        if (Fds.isFile(fd)) {
            // One direction over a real file is still a seekable handle, not a pipe end: `FileIO`
            // must answer `seek`/`tell` and `seekable()` True like the reference's descriptor does.
            raw = PyFileIO.forDescriptor(Integer.toString(fd), fd, closefd,
                    parsed.readable(), parsed.writable(), parsed.appending, ioMode(parsed));
        } else {
            raw = parsed.writable()
                    ? new PyFileIO(Integer.toString(fd), Fds.outputStream(fd), fd, closefd)
                    : new PyFileIO(Integer.toString(fd), Fds.inputStream(fd), fd, closefd);
        }
        raw.displayName(PyInt.of(fd));
        return buffering == 0
                ? raw
                : new PyBufferedReader(
                        raw, bufferType(parsed), parsed.readable(), parsed.writable(),
                        bufferedSize(buffering));
    }

    /**
     * The block size a binary buffered stream is built with.
     *
     * <p>{@code _io} fills {@code buffer_size} from the {@code buffering} argument: every negative value and
     * {@code 1} mean {@code io.DEFAULT_BUFFER_SIZE}, and a value above one <em>is</em> the block size. The
     * {@code 1} case only gets there through the warning the reference writes, because line buffering is a
     * policy the text layer has and this one does not.
     */
    private static int bufferedSize(int buffering) {
        if (buffering == 1) {
            PyRuntime.warn(
                    "line buffering (buffering=1) isn't supported in binary mode, "
                            + "the default buffer size will be used",
                    "RuntimeWarning");
        }
        return buffering > 1 ? buffering : PyBufferedReader.DEFAULT_BUFFER_SIZE;
    }

    private static String modeText(PyObject value) {
        if (value == null) {
            return "r";
        }
        if (value instanceof PyStr text) {
            return text.getValue();
        }
        throw Slots.typeError(
                "open() argument 'mode' must be str, not %s", Slots.argumentName(value));
    }

    /**
     * {@code buffering}, whose default is {@code -1} and whose range is a C {@code int}.
     *
     * <p>Every negative value means the default, so the sign is kept rather than clamped: the
     * caller only asks whether it is zero or one.
     */
    private static int bufferingValue(PyObject value) {
        if (value == null) {
            return -1;
        }
        return Numbers.cInteger(value);
    }

    private static String optionalText(String parameter, PyObject value) {
        if (value == null || value == PyNone.INSTANCE) {
            return null;
        }
        if (value instanceof PyStr text) {
            return text.getValue();
        }
        throw Slots.typeError(
                "open() argument '%s' must be str or None, not %s",
                parameter, Slots.argumentName(value));
    }

    private static PyRaise pathTypeError(PyObject file) {
        return Slots.typeError(
                "expected str, bytes or os.PathLike object, not %s", Slots.argumentName(file));
    }

    /**
     * {@code PyOS_FSPath}: the str or bytes a path-like object stands for.
     *
     * <p>Anything that declares {@code __fspath__} is asked for it once, which is what lets
     * {@code pathlib.Path} and the test suite's {@code FakePath} reach every function that takes a
     * path. A non-path is returned unchanged so the caller can raise its own sentence.
     */
    static PyObject fspath(PyObject file) {
        if (file instanceof PyStr || file instanceof PyBytes) {
            return file;
        }
        PyObject method = Specials.member(file.getType(), "__fspath__");
        if (method == null) {
            return file;
        }
        if (!Slots.isCallable(method)) {
            // `__fspath__ = None` is not a path-like: the reference refuses the object itself rather
            // than trying to call the None it found.
            throw pathTypeError(file);
        }
        PyObject answer = Slots.call(Descriptors.get(method, file, file.getType()), new PyObject[0], null);
        if (answer instanceof PyStr || answer instanceof PyBytes) {
            return answer;
        }
        throw Slots.typeError(
                "expected __fspath__() to return str or bytes, not %s",
                Slots.argumentName(answer));
    }

    /**
     * {@code _io}'s {@code parse_mode}: the flags of a mode string, one character at a time.
     *
     * <p>The two checks after the loop are not in the order the sentences suggest. A string with a
     * repeated {@code b} is an {@code invalid mode} even when it also carries a {@code t}, because the
     * duplicate is met inside the loop and the text/binary clash is only asked about afterwards.
     */
    private static Mode parseMode(String mode) {
        Mode parsed = new Mode();
        for (int i = 0; i < mode.length(); i++) {
            switch (mode.charAt(i)) {
                case 'x' -> parsed.creating = once(parsed.creating, mode);
                case 'r' -> parsed.reading = once(parsed.reading, mode);
                case 'w' -> parsed.writing = once(parsed.writing, mode);
                case 'a' -> parsed.appending = once(parsed.appending, mode);
                case 'b' -> parsed.binary = once(parsed.binary, mode);
                case 't' -> parsed.text = once(parsed.text, mode);
                case '+' -> parsed.updating = once(parsed.updating, mode);
                default -> throw invalidMode(mode);
            }
        }
        if (parsed.text && parsed.binary) {
            throw Slots.valueError("can't have text and binary mode at once");
        }
        if (parsed.count() > 1) {
            throw Slots.valueError("must have exactly one of create/read/write/append mode");
        }
        return parsed;
    }

    private static boolean once(boolean seen, String mode) {
        if (seen) {
            throw invalidMode(mode);
        }
        return true;
    }

    private static PyRaise invalidMode(String mode) {
        return Slots.valueError("invalid mode: '%s'", mode);
    }

    /**
     * Calls {@code opener(name, flags)} the way {@code _io} does, and answers the descriptor.
     *
     * <p>The flags are the ones the mode calls for; {@code tempfile} is the caller that matters, and its
     * opener ignores them because it has already made the number. A non-callable is
     * {@code 'int' object is not callable} and a non-integer answer is {@code expected integer from
     * opener}, both before any file is touched.
     */
    private static int descriptorFromOpener(PyObject opener, String path, Mode parsed) {
        if (!Slots.isCallable(opener)) {
            throw Slots.typeError("'%s' object is not callable", Slots.argumentName(opener));
        }
        int flags = parsed.readable() && parsed.writable() ? 2 : parsed.writable() ? 1 : 0;
        if (parsed.creating) {
            flags |= 0x200;
        }
        if (parsed.writing) {
            flags |= 0x400;
        }
        if (parsed.appending) {
            flags |= 0x8;
        }
        PyObject answer = Slots.call(
                opener, new PyObject[] {PyStr.of(path), PyInt.of(flags)}, null);
        if (!(answer instanceof PyInt) && !(answer instanceof PyBool)) {
            throw Slots.typeError("expected integer from opener");
        }
        int descriptor = Numbers.asIndex(answer).intValue();
        if (descriptor < 0) {
            // `_io.fileio`'s own check: a negative answer is the opener's mistake, not a descriptor.
            throw Slots.valueError("opener returned %d", descriptor);
        }
        return descriptor;
    }

    /**
     * The {@link PyFileIO} under the stream, opened the way the mode string asks.
     *
     * <p>A read-only mode is a {@link RandomAccessFile} opened for reading; everything else is one
     * opened for reading and writing, because the writer has to position, extend and truncate. {@code w}
     * truncates after opening, {@code a} leaves the length alone and lets every write seek to the end,
     * and {@code x} refuses a name that already exists before opening it. The descriptor number is
     * {@code -1}, because the JVM hands out no such number; the stream still answers {@code name},
     * {@code mode} and {@code closefd} as a {@code FileIO} does.
     */
    private static PyFileIO descriptor(String path, Mode parsed, String ioMode) {
        return descriptor(path, parsed, ioMode, PyType.FILE_IO);
    }

    /** The same file with a class written over {@code FileIO} as its type. */
    private static PyFileIO descriptor(String path, Mode parsed, String ioMode, PyType kind) {
        if (path.indexOf('\0') >= 0) {
            throw Slots.valueError("embedded null byte");
        }
        // `os.chdir` moves the runtime's own working directory, so a relative name is resolved the same
        // way the posix module resolves it; the name the stream reports stays the caller's spelling.
        String resolved = PosixModule.absolute(path);
        try {
            if (parsed.reading && !parsed.updating) {
                // A RandomAccessFile even for reading: a FileInputStream cannot be positioned, and
                // `BufferedReader.seek`/`tell` are part of what a `'rb'` stream answers. Opening a
                // FIFO waits for the other end, so the interpreter lock is given up for the open:
                // the reference releases it too, and a thread that kept it would deadlock the peer.
                RandomAccessFile reader = Gil.blockingIO(() -> new RandomAccessFile(resolved, "r"));
                return new PyFileIO(kind, path, reader, true, false, false, ioMode(parsed));
            }
            if (parsed.creating && new File(resolved).exists()) {
                throw osFailure(ExceptionTypes.FILE_EXISTS_ERROR, 17, "File exists", path);
            }
            boolean existed = new File(resolved).exists();
            if (parsed.reading && parsed.updating && !existed) {
                // `r+` is O_RDWR without O_CREAT: only `w`, `a` and `x` may create the file, while
                // `RandomAccessFile("rw")` would make it. The reference reports the missing name.
                throw osFailure(
                        ExceptionTypes.FILE_NOT_FOUND_ERROR, 2, "No such file or directory", path);
            }
            RandomAccessFile file = Gil.blockingIO(() -> new RandomAccessFile(resolved, "rw"));
            if (!existed) {
                // The kernel would have asked for 0666 and applied the process mask. The mask the
                // interpreter was told about may differ from the JVM's, so apply it here.
                try {
                    java.nio.file.Files.setPosixFilePermissions(
                            java.nio.file.Paths.get(resolved),
                            PosixModule.permissions(0666 & ~PosixModule.umaskValue() & 0777));
                } catch (IOException | UnsupportedOperationException noModes) {
                    // Without POSIX modes the file keeps the permissions it was created with.
                }
            }
            try {
                if (parsed.writing) {
                    file.setLength(0);
                }
                if (parsed.appending) {
                    // libc opens an append stream at the end, which is why `a+` reads nothing until
                    // it seeks. A FIFO has no length and refuses both; the reference's O_TRUNC and
                    // O_APPEND are flags on the descriptor, and neither needs a positioning call.
                    file.seek(file.length());
                }
            } catch (IOException notSeekable) {
                // A named pipe: length and truncation do not apply, and the open has succeeded.
            }
            return new PyFileIO(
                    kind, path, file, parsed.readable(), parsed.writable(), parsed.appending, ioMode);
        } catch (FileNotFoundException failure) {
            throw failureOf(failure, path);
        } catch (IOException failure) {
            throw Slots.osError("open");
        } catch (SecurityException failure) {
            throw osFailure(ExceptionTypes.PERMISSION_ERROR, 13, "Permission denied", path);
        }
    }

    /**
     * What {@code FileIO.mode} reports, which is the flags rather than the caller's spelling.
     *
     * <p>The reference builds this string from the flags: {@code x} keeps its own letter, {@code a}
     * wins over a {@code +}, and a read-write pair reads {@code 'rb+'} whichever way the caller wrote
     * it, so {@code w+b} reports {@code 'rb+'}.
     */
    private static String ioMode(Mode parsed) {
        String flags = parsed.updating ? "+" : "";
        if (parsed.creating) {
            return "xb" + flags;
        }
        if (parsed.appending) {
            return "ab" + flags;
        }
        if (parsed.writing) {
            return parsed.updating ? "rb+" : "wb";
        }
        return parsed.updating ? "rb+" : "rb";
    }

    /** The buffered class the directions pick: a reader, a writer, or the one that answers both. */
    private static PyType bufferType(Mode parsed) {
        if (parsed.readable() && parsed.writable()) {
            return PyType.BUFFERED_RANDOM;
        }
        return parsed.writable() ? PyType.BUFFERED_WRITER : PyType.BUFFERED_READER;
    }

    private static PyRaise failureOf(FileNotFoundException failure, String path) {
        String message = failure.getMessage() == null ? "" : failure.getMessage();
        if (message.contains("Is a directory")) {
            return osFailure(ExceptionTypes.IS_A_DIRECTORY_ERROR, 21, "Is a directory", path);
        }
        if (message.contains("Not a directory")) {
            return osFailure(ExceptionTypes.NOT_A_DIRECTORY_ERROR, 20, "Not a directory", path);
        }
        if (message.contains("Permission denied")) {
            return osFailure(ExceptionTypes.PERMISSION_ERROR, 13, "Permission denied", path);
        }
        return osFailure(
                ExceptionTypes.FILE_NOT_FOUND_ERROR, 2, "No such file or directory", path);
    }

    private static PyRaise osFailure(PyType kind, int number, String text, String path) {
        return PyRaise.of(PyOSError.create(
                kind, new PyObject[] {PyInt.of(number), PyStr.of(text), PyStr.of(path)}));
    }

    /**
     * The text layer, and the three refusals {@code _io} saves for after the file is open.
     *
     * <p>{@code buffering=0} comes first, then an illegal {@code newline}, then an unknown
     * {@code encoding} — the order {@code _io.open} and {@code TextIOWrapper.__init__} run in, which is
     * why opening a missing file with a bad codec reports the missing file.
     */
    private static PyStream text(PyFileIO raw, String path, int buffering, String encoding,
            String errors, String newline, String mode, Mode parsed) {
        if (buffering == 0) {
            throw Slots.valueError("can't have unbuffered text I/O");
        }
        checkNewline(newline);
        String spelling;
        if (encoding == null) {
            // `_io.open` asks `io.text_encoding`, so `-X warn_default_encoding` warns at this call site
            // and UTF-8 mode picks the answer; `'locale'` reaches the platform's own encoding below.
            if (PyRuntime.commandLine().warnDefaultEncoding()) {
                PyRuntime.warn("'encoding' argument not specified", "EncodingWarning");
            }
            spelling = PyRuntime.commandLine().utf8Mode() ? "utf-8" : "UTF-8";
        } else {
            spelling = encoding.equals("locale") ? "UTF-8" : encoding;
        }
        return new PyStream(
                path,
                new PyBufferedReader(raw, bufferType(parsed), parsed.readable(), parsed.writable(),
                        buffering > 1 ? buffering : PyBufferedReader.DEFAULT_BUFFER_SIZE),
                -1,
                spelling,
                mode,
                errors == null ? "strict" : errors,
                newline,
                buffering == 1,
                parsed.readable(),
                parsed.writable());
    }

    private static void checkNewline(String newline) {
        if (newline == null || newline.isEmpty() || newline.equals("\n")
                || newline.equals("\r") || newline.equals("\r\n")) {
            return;
        }
        throw Slots.valueError("illegal newline value: %s", newline);
    }

    /** The flags {@code parse_mode} filled in. */
    private static final class Mode {
        boolean creating;
        boolean reading;
        boolean writing;
        boolean appending;
        boolean updating;
        boolean binary;
        boolean text;

        int count() {
            return (creating ? 1 : 0) + (reading ? 1 : 0) + (writing ? 1 : 0) + (appending ? 1 : 0);
        }

        /** Whether the stream can be read from: {@code r}, or any mode carrying a {@code +}. */
        boolean readable() {
            return reading || updating;
        }

        /** Whether it can be written to: everything but a bare {@code r}. */
        boolean writable() {
            return writing || creating || appending || updating;
        }
    }

    /**
     * The mode {@code _io.open} hands {@code FileIO} after decoding the caller's spelling.
     *
     * <p>{@code _iomodule.c} rebuilds the mode from the flags it decoded, in the fixed order
     * {@code x r w a +} and without {@code b}/{@code t}, which is why the audit event reports
     * {@code 'r'} for {@code open(name, 'rb')} while a direct {@code FileIO(name, 'rb')} reports the
     * caller's text unchanged.
     */
    private static String rawMode(Mode parsed) {
        StringBuilder mode = new StringBuilder();
        if (parsed.creating) {
            mode.append('x');
        }
        if (parsed.reading) {
            mode.append('r');
        }
        if (parsed.writing) {
            mode.append('w');
        }
        if (parsed.appending) {
            mode.append('a');
        }
        if (parsed.updating) {
            mode.append('+');
        }
        return mode.toString();
    }

    /**
     * The POSIX flags {@code _io.FileIO} derives from a parsed mode, {@code O_CLOEXEC} included.
     *
     * <p>These are this platform's numbers, the ones the posix module publishes, because the audit
     * event hands them to a hook that may pass them on to {@code os.open}.
     */
    private static int openFlags(Mode parsed) {
        int flags = 0;
        if (parsed.creating) {
            flags |= 0x200 | 0x800;
        }
        if (parsed.writing) {
            flags |= 0x200 | 0x400;
        }
        if (parsed.appending) {
            flags |= 0x8 | 0x200;
        }
        if (parsed.readable() && parsed.writable()) {
            flags |= 0x2;
        } else if (parsed.readable()) {
            flags |= 0x0;
        } else {
            flags |= 0x1;
        }
        return flags | 0x1000000;
    }

    private static final String DOC =
            "open($module, /, file, mode='r', buffering=-1, encoding=None,\n"
            +             "     errors=None, newline=None, closefd=True, opener=None)\n--\n\n"
            +             "Open file and return a stream.  Raise OSError upon failure.\n\n"
            +             "file is either a text or byte string giving the name (and the path\n"
            +             "if the file isn't in the current working directory) of the file to\n"
            +             "be opened or an integer file descriptor of the file to be\n"
            +             "wrapped.  (If a file descriptor is given, it is closed when the\n"
            +             "returned I/O object is closed, unless closefd is set to False.)\n\n"
            +             "mode is an optional string that specifies the mode in which the file\n"
            +             "is opened.  It defaults to 'r' which means open for reading in text\n"
            +             "mode.  Other common values are 'w' for writing (truncating the file if\n"
            +             "it already exists), 'x' for creating and writing to a new file, and\n"
            +             "'a' for appending (which on some Unix systems, means that all writes\n"
            +             "append to the end of the file regardless of the current seek position).\n"
            +             "In text mode, if encoding is not specified the encoding used is platform\n"
            +             "dependent: locale.getencoding() is called to get the current locale\n"
            +             "encoding.  (For reading and writing raw bytes use binary mode and leave\n"
            +             "encoding unspecified.)  The available modes are:\n\n"
            +             "========= ==========================================================\nCharacter Meaning\n"
            +             "--------- ----------------------------------------------------------\n"
            +             "'r'       open for reading (default)\n'w'       open for writing, truncating the file first\n"
            +             "'x'       create a new file and open it for writing\n"
            +             "'a'       open for writing, appending to the end of the file if it\n          exists\n"
            +             "'b'       binary mode\n't'       text mode (default)\n"
            +             "'+'       open a disk file for updating (reading and writing)\n"
            +             "========= ==========================================================\n\n"
            +             "The default mode is 'rt' (open for reading text).  For binary random\n"
            +             "access, the mode 'w+b' opens and truncates the file to 0 bytes, while\n"
            +             "'r+b' opens the file without truncation.  The 'x' mode implies 'w' and\n"
            +             "raises an `FileExistsError` if the file already exists.\n\n"
            +             "Python distinguishes between files opened in binary and text modes,\n"
            +             "even when the underlying operating system doesn't.  Files opened in\n"
            +             "binary mode (appending 'b' to the mode argument) return contents as\n"
            +             "bytes objects without any decoding.  In text mode (the default, or when\n"
            +             "'t' is appended to the mode argument), the contents of the file are\n"
            +             "returned as strings, the bytes having been first decoded using a\n"
            +             "platform-dependent encoding or using the specified encoding if given.\n\n"
            +             "buffering is an optional integer used to set the buffering policy.\n"
            +             "Pass 0 to switch buffering off (only allowed in binary mode), 1 to\n"
            +             "select line buffering (only usable in text mode), and an integer > 1 to\n"
            +             "indicate the size of a fixed-size chunk buffer.   When no buffering\n"
            +             "argument is given, the default buffering policy works as follows:\n\n"
            +             "* Binary files are buffered in fixed-size chunks; the size of the buffer\n"
            +             "  is max(min(blocksize, 8 MiB), DEFAULT_BUFFER_SIZE) when the device\n"
            +             "  block size is available.\n"
            +             "  On most systems, the buffer will typically be 128 kilobytes long.\n\n"
            +             "* \"Interactive\" text files (files for which isatty() returns True)\n"
            +             "  use line buffering.  Other text files use the policy described above\n  for binary files.\n\n"
            +             "encoding is the name of the encoding used to decode or encode the\n"
            +             "file.  This should only be used in text mode.  The default encoding is\n"
            +             "platform dependent, but any encoding supported by Python can be\n"
            +             "passed.  See the codecs module for the list of supported encodings.\n\n"
            +             "errors is an optional string that specifies how encoding errors are to\n"
            +             "be handled---this argument should not be used in binary mode.  Pass\n"
            +             "'strict' to raise a ValueError exception if there is an encoding error\n"
            +             "(the default of None has the same effect), or pass 'ignore' to ignore\n"
            +             "errors.  (Note that ignoring encoding errors can lead to data loss.)\n"
            +             "See the documentation for codecs.register or run 'help(codecs.Codec)'\n"
            +             "for a list of the permitted encoding error strings.\n\n"
            +             "newline controls how universal newlines works (it only applies to text\n"
            +             "mode).  It can be None, '', '\\n', '\\r', and '\\r\\n'.  It works as\nfollows:\n\n"
            +             "* On input, if newline is None, universal newlines mode is enabled.\n"
            +             "  Lines in the input can end in '\\n', '\\r', or '\\r\\n', and these are\n"
            +             "  translated into '\\n' before being returned to the caller.  If it is\n"
            +             "  '', universal newline mode is enabled, but line endings are returned\n"
            +             "  to the caller untranslated.  If it has any of the other legal values,\n"
            +             "  input lines are only terminated by the given string, and the line\n"
            +             "  ending is returned to the caller untranslated.\n\n"
            +             "* On output, if newline is None, any '\\n' characters written are\n"
            +             "  translated to the system default line separator, os.linesep.  If\n"
            +             "  newline is '' or '\\n', no translation takes place.  If newline is any\n"
            +             "  of the other legal values, any '\\n' characters written are translated\n"
            +             "  to the given string.\n\n"
            +             "If closefd is False, the underlying file descriptor will be kept open\n"
            +             "when the file is closed.  This does not work when a file name is given\n"
            +             "and must be True in that case.\n\n"
            +             "A custom opener can be used by passing a callable as *opener*.  The\n"
            +             "underlying file descriptor for the file object is then obtained by\n"
            +             "calling *opener* with (*file*, *flags*).  *opener* must return an open\n"
            +             "file descriptor (passing os.open as *opener* results in functionality\n"
            +             "similar to passing None).\n\nopen() returns a file object whose type depends on the mode, and\n"
            +             "through which the standard file operations such as reading and writing\n"
            +             "are performed.  When open() is used to open a file in a text mode ('w',\n"
            +             "'r', 'wt', 'rt', etc.), it returns a TextIOWrapper.  When used to open\n"
            +             "a file in a binary mode, the returned class varies: in read binary\n"
            +             "mode, it returns a BufferedReader; in write binary and append binary\n"
            +             "modes, it returns a BufferedWriter, and in read/write mode, it returns\na BufferedRandom.\n\n"
            +             "It is also possible to use a string or bytearray as a file for both\n"
            +             "reading and writing.  For strings StringIO can be used like a file\n"
            +             "opened in a text mode, and for bytes a BytesIO can be used like a file\n"
            +             "opened in a binary mode.";
}
