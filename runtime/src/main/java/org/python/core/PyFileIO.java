package org.python.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@code sys.stdin.buffer.raw}: the descriptor itself, which is the one object of the three that owns a
 * closed flag and the only one that ever touches an octet.
 *
 * <p>{@code _io.FileIO} makes exactly one system call per {@code read}, which is what separates it from
 * the reader above it: {@code raw.read(8192)} over a pipe that has thirty-seven octets in it answers
 * thirty-seven, and a second call is needed to learn whether that was the end. A negative request is the
 * exception — {@code read(-1)} is {@code readall()}, which loops until a read comes back empty. This
 * runtime asks a Java {@link InputStream} rather than a descriptor, and the two agree on that shape: one
 * {@code read(byte[])} per request, however much of the array it fills.
 *
 * <p>The name is not a member of the class. {@code _io} files no {@code name} row here and puts the
 * string in the instance dictionary as part of constructing the object, which is why {@code raw.name =
 * 'x'} answers None, why {@code raw.__dict__} is {@code {'name': 'x'}} and why the two layers above read
 * a value a program may have rewritten — or deleted, which is the third answer: the repr of the
 * descriptor falls back to the number it was opened from, the two reprs above lose their name field, and
 * a read of the name reports the AttributeError of the object that owns it rather than of the one asked.
 *
 * <p>The refusals are the ones the mode string asks for. A descriptor without a write flag answers
 * {@code io.UnsupportedOperation} from {@code write} and {@code truncate}, and one without a read flag
 * answers {@code File not open for reading} from the reads; a file opened by {@code open()} positions and
 * extends, while the pipe {@code stdin} reads from has no position and answers {@code ESPIPE} — errno 29,
 * quoted in the reference's own words since Java reports no errno of its own.
 *
 * <p>What a value is converted to, and when, is the other half of the face. Clinic runs first, so {@code
 * read('x')} and {@code seek(0, 'x')} are refused as types on a descriptor that has been closed, while
 * {@code read(-2)}, {@code seek('x')} and {@code truncate('x')} — whose parameters the body converts
 * late, or never converts at all — reach the descriptor and answer {@code I/O operation on closed file}.
 */
public final class PyFileIO extends PyIOStream {

    /** {@code io.DEFAULT_BUFFER_SIZE}: the block {@code readall} asks the descriptor for. */
    private static final int MAX_READ = 1 << 17;

    /** The errno a pipe answers when it is asked for a position: {@code ESPIPE}. */
    private static final int ESPIPE = 29;

    private final InputStream in;

    /** The write half of a descriptor this runtime owns, which is null for a file and for a read end. */
    private final OutputStream out;

    /**
     * The descriptor behind a file {@code open()} made, which answers both halves of the traffic.
     *
     * <p>{@code stdin} arrives as an {@link InputStream} and stays one: a pipe cannot be positioned, and
     * the few rows below that say so are the ones the reference answers with {@code ESPIPE}. A file can,
     * so it arrives here instead, whichever flags its mode string carried.
     */
    private final RandomAccessFile file;

    /**
     * The descriptor number, or {@code -1} until one is asked for.
     *
     * <p>A stream {@code open()} made reaches the file system through {@link RandomAccessFile} directly,
     * so the JVM has handed out no number for it. {@code fileno()} puts it in the descriptor table the
     * first time it is called, and every later question — {@code fstat}, {@code os.read} — goes through
     * that number and finds the same handle.
     */
    private int fd;

    private boolean closed;

    /** {@code closefd}, which is False for the three streams the interpreter builds itself. */
    private final boolean closefd;

    /**
     * The descriptor number {@link #fileno()} filed, readable by the guard after this object is gone.
     *
     * <p>The number is assigned late — a stream {@code open()} made has none until {@code fileno()}
     * is asked — so the guard reads it through this holder rather than through a copy taken when the
     * guard was made.
     */
    private final AtomicInteger cleanupFd = new AtomicInteger(-1);

    /**
     * The guard that closes this descriptor if the object is collected without {@code close()}, or
     * null when the descriptor is not this object's to close.
     *
     * <p>CPython closes the descriptor in {@code fileio_dealloc}; this is the JVM's stand-in. The
     * cleanup captures the streams and the number, never this object, so the guard does not keep
     * the descriptor alive.
     */
    private Finalization.Registration finalizer;

    /** The name the stream reports, and the path a late descriptor entry is filed under. */
    private final String name;

    /** The three facts the mode string decides, which the rows below answer instead of assuming. */
    private final boolean readable;
    private final boolean writable;

    /** Whether every {@code write} seeks to the end first, which is what {@code 'a'} asks the kernel for. */
    private final boolean appending;

    /** What {@code raw.mode} reports: the flags, not the spelling the caller used. */
    private final String mode;

    PyFileIO(String name, InputStream source, int fd, boolean closefd) {
        this(PyType.FILE_IO, name, source, null, null, fd, closefd, true, false, false, "rb");
    }

    /** The same descriptor with a class written over {@code FileIO} as its type. */
    PyFileIO(PyType kind, String name, InputStream source, int fd, boolean closefd) {
        this(kind, name, source, null, null, fd, closefd, true, false, false, "rb");
    }

    /**
     * A descriptor this runtime owns rather than one {@code open()} made: {@code io.open(fd, 'wb')} over a
     * pipe, where the write half is a Java stream rather than a file.
     */
    PyFileIO(String name, OutputStream sink, int fd, boolean closefd) {
        this(PyType.FILE_IO, name, null, sink, null, fd, closefd, false, true, false, "wb");
    }

    /** The same descriptor with a class written over {@code FileIO} as its type. */
    PyFileIO(PyType kind, String name, OutputStream sink, int fd, boolean closefd) {
        this(kind, name, null, sink, null, fd, closefd, false, true, false, "wb");
    }

    PyFileIO(
            String name,
            RandomAccessFile file,
            boolean readable,
            boolean writable,
            boolean appending,
            String mode) {
        this(PyType.FILE_IO, name, null, null, file, -1, true, readable, writable, appending, mode);
    }

    /** The same descriptor with a class written over {@code FileIO} as its type. */
    PyFileIO(
            PyType kind,
            String name,
            RandomAccessFile file,
            boolean readable,
            boolean writable,
            boolean appending,
            String mode) {
        this(kind, name, null, null, file, -1, true, readable, writable, appending, mode);
    }

    /**
     * {@code io.open(fd, 'r+b')} over a real file: the handle already belongs to the descriptor table,
     * so the position is shared with every other read and write on that number.
     */
    static PyFileIO forDescriptor(String name, int fd, boolean closefd,
            boolean readable, boolean writable, boolean appending, String mode) {
        return new PyFileIO(PyType.FILE_IO, name, null, null, Fds.file(fd), fd, closefd,
                readable, writable, appending, mode);
    }

    /** The same descriptor with a class written over {@code FileIO} as its type. */
    static PyFileIO forDescriptor(PyType kind, String name, int fd, boolean closefd,
            boolean readable, boolean writable, boolean appending, String mode) {
        return new PyFileIO(kind, name, null, null, Fds.file(fd), fd, closefd,
                readable, writable, appending, mode);
    }

    private PyFileIO(
            PyType kind,
            String name,
            InputStream source,
            OutputStream sink,
            RandomAccessFile file,
            int fd,
            boolean closefd,
            boolean readable,
            boolean writable,
            boolean appending,
            String mode) {
        super(kind);
        this.in = source;
        this.out = sink;
        this.file = file;
        this.fd = fd;
        // A constructor handed a number (io.open(fd), a pipe half) already files its handle with the
        // descriptor table, so the guard must close through that entry rather than the stream.
        cleanupFd.set(fd);
        this.name = name;
        this.closefd = closefd;
        this.readable = readable;
        this.writable = writable;
        this.appending = appending;
        this.mode = mode;
        // The constructor files the name in the dictionary rather than in a slot, which is where a read
        // of `raw.name` and every repr above this one look for it.
        attributeStore().put(PyStr.interned("name"), PyStr.of(name));
        if (closefd) {
            finalizer = Finalization.register(
                    this, release(source, sink, file, cleanupFd));
        }
    }

    /**
     * The cleanup a dropped descriptor runs: close the stream or the number it filed, whichever the
     * stream actually reaches the file system through.
     *
     * <p>The holder is read at collection time because {@code fileno()} may have filed a number
     * after the guard was made. Once a number exists the descriptor table owns the handle, and
     * dropping the number closes it; before then the stream owns it directly.
     */
    private static Runnable release(
            InputStream source,
            OutputStream sink,
            RandomAccessFile file,
            AtomicInteger number) {
        return () -> {
            try {
                int filed = number.get();
                if (filed >= 0) {
                    // A descriptor table entry owns the handle once fileno() has filed it.
                    Fds.closeQuietly(filed);
                } else if (file != null) {
                    file.close();
                } else if (sink != null) {
                    sink.close();
                } else if (source != null) {
                    source.close();
                }
            } catch (IOException ignored) {
                // The owner is gone; a descriptor the JVM already lost has nobody to report to.
            }
        };
    }

    /** Whether the handle is this stream's to close, which is what {@code closefd} says. */
    boolean ownsDescriptor() {
        return closefd;
    }

    /**
     * Retire this guard without running it, so a layer above can take the descriptor over.
     *
     * <p>A buffered layer's guard flushes the octets still in its store before it closes this
     * descriptor; it claims the handle by cancelling this guard, exactly as {@link #close()} does.
     */
    void cancelFinalizer() {
        Finalization.Registration guard = finalizer;
        finalizer = null;
        if (guard != null) {
            guard.cancel();
        }
    }

    /** Close the descriptor without entering Python, for a guard running on the reaper thread. */
    void closeDescriptorQuietly() {
        release(in, out, file, cleanupFd).run();
    }

    /**
     * Hand the octets a buffered writer still held to this descriptor, after that writer was collected.
     *
     * <p>This is {@code _bufferedwriter_flush_unlocked}'s rewind arithmetic without the Python: the
     * accepted octets start at {@code from} in the caller's store, and the descriptor has to move back
     * to where they belong before they are written. When {@code rawPos} is known it is the descriptor
     * position that corresponds to {@code pos}; when it is not, the buffer's own {@code pos} is the
     * only anchor. A pipe has no position to move, so its octets go to the descriptor as they are.
     */
    void writePending(byte[] store, int from, int to, int pos, long rawPos) {
        if (to <= from) {
            return;
        }
        byte[] octets = Arrays.copyOfRange(store, from, to);
        try {
            if (file != null) {
                long current = file.getFilePointer();
                long rewind = (rawPos >= 0 ? rawPos - pos : 0) + (pos - from);
                long target = current - rewind;
                if (target >= 0 && target != current) {
                    file.seek(target);
                }
                file.write(octets);
            } else if (out != null) {
                out.write(octets);
                out.flush();
            }
        } catch (IOException ignored) {
            // The owner is gone; a descriptor the JVM already lost has nobody to report to.
        }
    }

    @Override
    boolean closedFlag() {
        return closed;
    }

    /**
     * The object {@code open()} was given as the path, when it was bytes: the reference reports
     * {@code name} as that same object, while the handle is still opened through a decoded string.
     *
     * <p>The name is filed through {@code PyObject_SetAttr}, not into the dictionary directly, because
     * the reference's {@code fileio_init} does exactly that: a subclass that writes its own
     * {@code __setattr__} sees the write, and a refusal from it unwinds the constructor. When the
     * descriptor came from the caller it stays open — {@code fileio_init} clears {@code self->fd}
     * without closing a handler it did not open — while a file this runtime opened is closed again.
     */
    void displayName(PyObject spelling) {
        try {
            Slots.setAttr(this, "name", spelling);
        } catch (PyRaise refused) {
            abandonFailedOpen();
            throw refused;
        }
    }

    /** Undo the half-built stream after {@code fileio_init} failed, without touching a borrowed fd. */
    private void abandonFailedOpen() {
        cancelFinalizer();
        if (fd >= 0) {
            // A descriptor the caller handed over is not this object's to close.
            fd = -1;
            cleanupFd.set(-1);
        } else if (file != null) {
            try {
                file.close();
            } catch (IOException ignored) {
                // A half-built stream has nobody to report a lost handle to.
            }
        } else if (out != null) {
            try {
                out.close();
            } catch (IOException ignored) {
                // Same as above.
            }
        } else if (in != null) {
            try {
                in.close();
            } catch (IOException ignored) {
                // Same as above.
            }
        }
        closed = true;
    }

    @Override
    Set<String> notWritable() {
        return Set.of("mode", "closed", "closefd", "_blksize");
    }

    @Override
    Set<String> readOnly() {
        return Set.of();
    }

    /**
     * One {@code read(2)}, cut to what one Java array can hold: the octets that came, and no more.
     *
     * <p>An empty answer is the end of the descriptor, which is what the loops here and the reader above
     * both read it as; {@code null} is the third answer a non-blocking descriptor gives when it has
     * nothing yet, which the rows below turn into {@code None}. A read that comes back short is not an
     * error and is not filled in — that is the whole contract of this layer — and a request of nothing
     * asks the descriptor nothing.
     *
     * <p>This is the half of the traffic that stays in Java. The reference fills the store above it
     * through {@code raw.readinto(memoryview)}, and this runtime has no memoryview to hand over yet, so
     * the octets a {@code peek} or a {@code read1} needs arrive here directly rather than through a row a
     * program could rewrite. Every other question the two layers above ask goes through Python.
     */
    byte[] octets(long wanted) {
        checkGetter();
        if (!readable) {
            throw Slots.unsupportedOperation("File not open for reading");
        }
        if (wanted <= 0) {
            return new byte[0];
        }
        byte[] buffer = new byte[(int) Math.min(wanted, Integer.MAX_VALUE - 8)];
        try {
            // A descriptor a pipe feeds blocks here, so the interpreter lock is given up for the read.
            int got = Gil.blockingIO(() -> file == null ? in.read(buffer) : file.read(buffer));
            return got <= 0 ? new byte[0] : Arrays.copyOf(buffer, got);
        } catch (Fds.WouldBlock wouldBlock) {
            return null;
        } catch (IOException refusal) {
            throw failure(refusal, "reading error");
        }
    }

    /**
     * {@code raw.readinto(target)}: one read, poured into the buffer the caller gave.
     *
     * <p>The target is any writable buffer — a {@code bytearray}, a writable {@code memoryview}, an
     * {@code array.array} — and it is converted before the descriptor is looked at, which is the order
     * clinic uses; {@code None} is the non-blocking would-block answer, as it is for {@code read}.
     */
    private PyObject readinto(PyObject[] args, String[] kwNames) {
        Arguments.onlyPositional("readinto", args, kwNames, 1);
        WritableBuffer target = WritableBuffer.of(args[0]);
        if (target == null) {
            throw Slots.typeError(
                    "readinto() argument 1 must be read-write bytes-like object, not %s",
                    Slots.argumentName(args[0]));
        }
        checkGetter();
        if (!readable) {
            throw Slots.unsupportedOperation("File not open for reading");
        }
        byte[] octets = octets(target.length());
        if (octets == null) {
            return PyNone.INSTANCE;
        }
        target.write(0, octets, octets.length);
        return PyInt.of(octets.length);
    }

    /** {@code raw.read(n)}: one read of the descriptor, and {@code readall()} for anything negative. */
    private PyObject read(long wanted) {
        checkGetter();
        if (wanted < 0) {
            return readAllValue();
        }
        byte[] octets = octets(wanted);
        return octets == null ? PyNone.INSTANCE : PyBytes.of(octets);
    }

    /**
     * {@code raw.readall()}, which is the loop {@code read(-1)} cannot avoid.
     *
     * <p>A non-blocking descriptor that has nothing to give answers {@code None} when not one octet has
     * arrived, and the octets it did get when some did — the reference stops its loop at the first
     * would-block rather than losing what it already holds.
     */
    private PyObject readAllValue() {
        checkGetter();
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        while (true) {
            byte[] chunk = octets(MAX_READ);
            if (chunk == null) {
                return all.size() == 0 ? PyNone.INSTANCE : PyBytes.of(all.toByteArray());
            }
            if (chunk.length == 0) {
                return PyBytes.of(all.toByteArray());
            }
            all.write(chunk, 0, chunk.length);
        }
    }

    /**
     * {@code _IOBase.readline(hint)} for a stream that reads one octet at a time.
     *
     * <p>The base class has no store to scan, so the row asks this stream's own {@code read} — through
     * Python, which is why a closed descriptor is refused by {@code read}'s sentence rather than by this
     * row's, and only the first octet of whatever answers is kept. The hint counts octets, and a hint of
     * zero is not a request for nothing: the loop runs once and stops after the octet it read.
     */
    private PyObject readline(long hint) {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        PyObject read = Slots.getAttr(this, "read");
        while (true) {
            PyObject answerObject = Slots.call(read, new PyObject[] {PyInt.ONE}, null);
            if (answerObject == PyNone.INSTANCE) {
                // A non-blocking descriptor with nothing to give: the octets already collected, or None.
                return line.size() == 0 ? PyNone.INSTANCE : PyBytes.of(line.toByteArray());
            }
            byte[] answer = octetsOf(answerObject);
            if (answer.length == 0) {
                return PyBytes.of(line.toByteArray());
            }
            byte one = answer[0];
            line.write(one);
            if (one == '\n' || (hint >= 0 && line.size() >= hint)) {
                return PyBytes.of(line.toByteArray());
            }
        }
    }

    /** The same row's own conversion and refusal order, with the base class's name in the sentence. */
    private PyObject readlineRow(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("_IOBase.readline()", kwNames);
        Arguments.atMost("readline", args, kwNames, 1);
        return readline(args.length == 0 ? -1 : Numbers.optionalSize(args[0], -1));
    }

    /** What the row that answers a {@code read} has to have answered. */
    private static byte[] octetsOf(PyObject answer) {
        if (!(answer instanceof PyBytes octets)) {
            throw Slots.osError("read() should return bytes");
        }
        return octets.getValue();
    }

    /**
     * {@code raw.write(data)}: the value is turned into a buffer before the descriptor is looked at, and
     * the descriptor is looked at before the mode is.
     *
     * <p>A non-blocking descriptor that took nothing answers {@code None} — the reference's
     * "would block" for this layer — while a short write reports the octets it accepted. The buffered
     * writer above turns either into the {@code BlockingIOError} it reports to a program.
     */
    private PyObject write(PyObject data) {
        byte[] octets = octetsToWrite(data);
        checkGetter();
        if (!writable) {
            throw Slots.unsupportedOperation("File not open for writing");
        }
        if (octets.length == 0) {
            return PyInt.of(0);
        }
        int written = writeOctets(octets);
        return written == 0 ? PyNone.INSTANCE : PyInt.of(written);
    }

    /**
     * One write to the descriptor, which is the half the buffer above it calls directly.
     *
     * <p>An append mode is the kernel's {@code O_APPEND} read from Java side: every write moves the
     * position to the end first, so a {@code seek} between two writes changes nothing about where the
     * second one lands. The reference gets that from the flag itself; here it is the one line below.
     *
     * @return how many octets the descriptor took, 0 when it would block
     */
    int writeOctets(byte[] octets) {
        checkGetter();
        if (!writable) {
            throw Slots.unsupportedOperation("File not open for writing");
        }
        if (file == null && out instanceof Fds.DescriptorOutput descriptor) {
            // The descriptor's own write can take part of the octets and say so; asking through the
            // stream interface would lose that count.
            return descriptor.writeCount(octets);
        }
        try {
            Gil.blockingIO(() -> {
                if (file != null) {
                    if (appending) {
                        try {
                            file.seek(file.length());
                        } catch (IOException notSeekable) {
                            // A FIFO has no length and no position: every write already lands at the
                            // end, which is all O_APPEND asks for. The reference's lseek would fail
                            // with ESPIPE, but the append flag means it never calls it.
                        }
                    }
                    file.write(octets);
                } else {
                    out.write(octets);
                    out.flush();
                }
                return null;
            });
            return octets.length;
        } catch (IOException refusal) {
            throw failure(refusal, "writing error");
        }
    }

    /** The buffer converter, which names the type that arrived without quoting it again. */
    static byte[] octetsToWrite(PyObject data) {
        if (data instanceof PyBytes bytes) {
            return bytes.getValue();
        }
        if (data instanceof PyByteArray bytes) {
            return bytes.raw();
        }
        // `subprocess._communicate` hands a memoryview to `os.write` rather than the bytes itself.
        if (data instanceof PyMemoryView view) {
            return view.toBytes("C").getValue();
        }
        // An array is an exporter too: `array.tofile`-style writes hand the run straight over.
        if (data instanceof PyArray array) {
            return array.rawBytes();
        }
        throw Slots.typeError(
                "a bytes-like object is required, not '%s'", Slots.argumentName(data));
    }

    /**
     * {@code raw.close()}, which is where the flag every layer above this one reads gets set.
     *
     * <p>The base class's body runs first and the descriptor lets go afterwards: {@code RawIOBase.close}
     * flushes, files {@code __IOBase_closed} in the dictionary and answers None a second time, and only
     * then does this row drop the descriptor. Since {@code closefd} is False for the streams the
     * interpreter builds, the number survives in the repr while the flag says there is nothing behind it.
     */
    @Override
    public PyObject close() {
        if (!closed && closefd && fd >= 0 && !Fds.isOpen(fd)) {
            // The number was closed underneath this object. `internal_close` marks the descriptor gone
            // before it calls close(2), so the failure reports EBADF yet the stream is over: a second
            // close, and every later operation, sees a closed file.
            closed = true;
            // File the flag the base class's close reads, so the next close is the no-op the reference
            // promises even though this one failed.
            fileClosedFlag();
            cancelFinalizer();
            throw Fds.badFd(fd);
        }
        // Cancelling first means a concurrent collection cannot also close what this call is about
        // to close; the guard and close() claim the same descriptor.
        cancelFinalizer();
        // The base class's body flushes first and re-raises a failure — but the descriptor still has to
        // be let go and `closed` still has to become true, which is what the reference's close does.
        PyRaise flushFailure = null;
        try {
            internalClose();
        } catch (PyRaise failure) {
            flushFailure = failure;
        }
        closed = true;
        if (closefd) {
            try {
                if (file != null) {
                    if (fd >= 0) {
                        // The number belongs to the descriptor table; dropping it closes the handle too.
                        Fds.closeQuietly(fd);
                    } else {
                        file.close();
                    }
                } else if (out != null) {
                    out.close();
                } else {
                    in.close();
                }
            } catch (IOException ignored) {
                // The answer is the Python one; a descriptor the JVM already lost cannot change it.
            }
        }
        if (flushFailure != null) {
            throw flushFailure;
        }
        return PyNone.INSTANCE;
    }

    /**
     * {@code raw.seek(cookie, whence)}: the whence is converted by clinic and the position is not, which
     * is what decides the order of the three sentences below.
     *
     * <p>No whence is refused here: {@code lseek} is reached first and a pipe answers {@code ESPIPE}
     * whatever it was told to count from, so {@code seek(0, 9)} is the errno rather than the {@code whence
     * value 9 unsupported} the buffered reader above gives.
     */
    private PyObject seek(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("FileIO.seek()", kwNames);
        Arguments.between("seek", args, kwNames, 1, 2);
        int whence = args.length > 1 ? Numbers.cInteger(args[1]) : 0;
        checkGetter();
        long offset = Numbers.cLong(args[0]);
        if (file == null) {
            throw illegalSeek();
        }
        try {
            long target = switch (whence) {
                case 0 -> offset;
                case 1 -> file.getFilePointer() + offset;
                case 2 -> file.length() + offset;
                default -> throw Slots.valueError("whence value %d unsupported", whence);
            };
            file.seek(target);
            return PyInt.of(target);
        } catch (IOException refusal) {
            throw failure(refusal, "seek");
        }
    }

    private PyObject tell() {
        checkGetter();
        if (file == null) {
            throw illegalSeek();
        }
        try {
            return PyInt.of(file.getFilePointer());
        } catch (IOException refusal) {
            throw failure(refusal, "telling position");
        }
    }

    /**
     * What an operation on the descriptor reports when the JVM refuses it.
     *
     * <p>When the number was dropped from the descriptor table behind this object's back — the shape of
     * {@code os.close(f.fileno())} — the reference reports {@code EBADF}. Any other refusal keeps the
     * bare {@code OSError} Java's message cannot turn into an errno.
     */
    private PyRaise failure(IOException refusal, String what) {
        if (fd >= 0 && !Fds.isOpen(fd)) {
            return Fds.badFd(fd);
        }
        return Slots.osError(what);
    }

    /** {@code ESPIPE} in the words the reference uses, since Java reports no errno of its own. */
    private static PyRaise illegalSeek() {        return PyRaise.of(
                PyOSError.create(
                        ExceptionTypes.OS_ERROR,
                        new PyObject[] {PyInt.of(ESPIPE), PyStr.of("Illegal seek")}));
    }

    private PyObject seekable() {
        checkGetter();
        if (file == null) {
            return PyBool.FALSE;
        }
        try {
            // A FIFO answers ESPIPE to lseek, which is how the reference decides FileIO.seekable();
            // asking for the current position is that same lseek(SEEK_CUR) question to the JDK.
            file.getFilePointer();
            return PyBool.TRUE;
        } catch (IOException notSeekable) {
            return PyBool.FALSE;
        }
    }

    /**
     * {@code raw.truncate(size)}: the size is a positional-only default of None, which means the current
     * position, and the refusal a descriptor with no 'w' answers comes before the value is converted.
     */
    private PyObject truncate(PyObject[] args, String[] kwNames) {
        PyObject[] slots =
                Arguments.parameters(
                        "truncate",
                        args,
                        kwNames,
                        new String[] {"_"},
                        new PyObject[] {PyNone.INSTANCE},
                        0);
        checkGetter();
        if (!writable || file == null) {
            throw Slots.unsupportedOperation("File not open for writing");
        }
        try {
            long size =
                    slots[0] == null || slots[0] instanceof PyNone
                            ? file.getFilePointer()
                            : Numbers.optionalSize(slots[0], -1);
            long position = file.getFilePointer();
            file.setLength(size);
            // The reference keeps the position even when it now sits past the new end.
            file.seek(position);
            return PyInt.of(size);
        } catch (IOException refusal) {
            throw failure(refusal, "truncate");
        }
    }

    /** {@code fileno}: the descriptor number, which is the one thing here a Java runtime knows exactly. */
    private synchronized PyObject fileno() {
        checkGetter();
        if (fd < 0) {
            if (file == null) {
                throw Slots.notImplemented("fileno() on a stream opened by open()");
            }
            // The first ask files the handle in the descriptor table, so that `os.fstat(fp.fileno())`
            // and `os.read(fp.fileno(), n)` see the same position as the stream itself.
            fd = Fds.register(file, PosixModule.resolve(name), writable, appending);
            cleanupFd.set(fd);
        }
        return PyInt.of(fd);
    }

    private PyObject isatty() {
        checkGetter();
        if (file != null) {
            return PyBool.FALSE;
        }
        // Java reports one console for the process; CPython asks this descriptor.
        return PyBool.of(fd >= 0 && System.console() != null);
    }

    private static final Members METHODS = Members.of(PyType.FILE_IO)
            // Clinic's `(self, size=-1, /)`: one positional-only parameter with a default, so nothing may
            // be named at all and an overshoot counts arguments rather than positionals.
            .add("read", (self, args, kwNames) ->
                    ((PyFileIO) self).read(sizeArgument("read", args, kwNames)))
            .addNoArgument("readall", self -> ((PyFileIO) self).readAllValue())
            .add("readinto", (self, args, kwNames) ->
                    ((PyFileIO) self).readinto(args, kwNames))
            .add("readline", (self, args, kwNames) ->
                    ((PyFileIO) self).readlineRow(args, kwNames))
            .add("readlines", (self, args, kwNames) -> ((PyIOStream) self).readLines(args, kwNames))
            .add("write", (self, args, kwNames) -> {
                Arguments.onlyPositional("write", args, kwNames, 1);
                return ((PyFileIO) self).write(args[0]);
            })
            .add("writelines", (self, args, kwNames) -> ((PyIOStream) self).writeLines(args, kwNames))
            // Clinic hands this one an unconverted `object`: the closed and mode refusals come first, so
            // `truncate('x')` is the mode sentence rather than the type one the reference only reaches
            // on a descriptor opened for writing.
            .add("truncate", (self, args, kwNames) -> ((PyFileIO) self).truncate(args, kwNames))
            .add("seek", (self, args, kwNames) -> ((PyFileIO) self).seek(args, kwNames))
            .addNoArgument("tell", self -> ((PyFileIO) self).tell())
            .addNoArgument("seekable", self -> ((PyFileIO) self).seekable())
            .addNoArgument("readable", self -> {
                ((PyFileIO) self).checkGetter();
                return PyBool.of(((PyFileIO) self).readable);
            })
            .addNoArgument("writable", self -> {
                ((PyFileIO) self).checkGetter();
                return PyBool.of(((PyFileIO) self).writable);
            })
            .addNoArgument("fileno", self -> ((PyFileIO) self).fileno())
            .addNoArgument("isatty", self -> ((PyFileIO) self).isatty())
            // A raw stream has nothing of its own to drain, and `flush` is the base class's row that says so.
            .add("flush", (self, args, kwNames) -> {
                Arguments.none("_IOBase.flush()", args, kwNames);
                ((PyIOStream) self).checkOpen();
                return PyNone.INSTANCE;
            })
            // The one refusal in `_io` that counts nothing: this `close` is reached through a `cls`
            // parameter, so neither the positionals nor the names belong to a table with bounds in it.
            .add("close", (self, args, kwNames) -> {
                if (args.length != 0 || kwNames != null) {
                    throw Slots.typeError("close() takes no arguments");
                }
                return ((PyFileIO) self).close();
            })
            .add("_checkClosed", (self, args, kwNames) ->
                    ((PyIOStream) self).checkClosedRow(args, kwNames))
            .add("_checkReadable", (self, args, kwNames) ->
                    ((PyIOStream) self).checked(
                            "_checkReadable", "not readable", args, kwNames,
                            () -> ask(self, "readable")))
            .add("_checkSeekable", (self, args, kwNames) ->
                    ((PyIOStream) self).checked(
                            "_checkSeekable", "not seekable", args, kwNames,
                            () -> ask(self, "seekable")))
            .add("_checkWritable", (self, args, kwNames) ->
                    ((PyIOStream) self).checked(
                            "_checkWritable", "not writable", args, kwNames,
                            () -> ask(self, "writable")))
            .add("_dealloc_warn", (self, args, kwNames) ->
                    ((PyIOStream) self).deallocWarn(args, kwNames))
            .add("__getstate__", (self, args, kwNames) -> ((PyIOStream) self).getState(args, kwNames))
            .add("__enter__", (self, args, kwNames) -> ((PyIOStream) self).enter(args, kwNames))
            .add("__exit__", (self, args, kwNames) -> ((PyIOStream) self).exit(args));

    /** {@code _PyIOBase_check_readable} and its two neighbours ask the stream's own row through Python. */
    private static PyObject ask(PyObject self, String row) {
        return Slots.call(Slots.getAttr(self, row), new PyObject[0], null);
    }

    /**
     * Clinic's {@code (self, size=-1, /)} slot read as a size: {@code None} is the default, a call that
     * named the parameter is refused because the slot cannot be named, and a value that is neither is
     * refused the way {@code getarg_psize} refuses it.
     */
    private static long sizeArgument(String name, PyObject[] args, String[] kwNames) {
        PyObject[] slots =
                Arguments.parameters(
                        name,
                        args,
                        kwNames,
                        new String[] {"_"},
                        new PyObject[] {PyNone.INSTANCE},
                        0);
        return slots[0] == null || slots[0] instanceof PyNone
                ? -1
                : Numbers.optionalSize(slots[0], -1);
    }

    /**
     * {@code iter(raw)}: the descriptor is its own cursor.
     *
     * <p>The iterator row runs the base class's closed guard, which is the sentence with the full stop —
     * unlike the {@code readline} it hands each line to the cursor, which refuses by its own name.
     */
    @Override
    public PyObject iterator() {
        checkOpen();
        return this;
    }

    @Override
    public PyObject nextOrNull() {
        PyObject line = ask(this, "readline");
        if (!(line instanceof PyBytes bytes) || bytes.getValue().length == 0) {
            return null;
        }
        return bytes;
    }

    @Override
    public PyObject getAttr(String attribute) {
        return switch (attribute) {
            case "closed" -> PyBool.of(closed);
            case "mode" -> PyStr.of(mode);
            case "closefd" -> PyBool.of(closefd);
            // `fileio_init` files the block size `fstat` reported; this runtime's stat table has a
            // single answer for every descriptor, so the member reports the same number.
            case "_blksize" -> PyInt.of(PyStatResult.BLKSIZE);
            default -> super.getAttr(attribute);
        };
    }

    /**
     * {@code repr(raw)}: the name out of the dictionary, or the descriptor number when there is no name
     * left to read.
     *
     * <p>The second form is what {@code del raw.name} leaves behind — the constructor files the name in
     * the dictionary rather than in a slot, so removing it removes the half of the repr that read it.
     * The class name comes from the type, so a Python subclass reports itself rather than {@code
     * _io.FileIO}, and a file whose number was never asked for files it first, matching the reference
     * where {@code open()} already holds a descriptor.
     */
    @Override
    public String repr() {
        String typeName = getType().filedName();
        if (closed) {
            return "<" + typeName + " [closed]>";
        }
        PyObject name = attributeStore().get(PyStr.interned("name"));
        if (name == null) {
            int shown = fd;
            if (shown < 0 && file != null) {
                shown = ((PyInt) fileno()).getValue().intValue();
            }
            return "<" + typeName + " fd=" + shown + " mode='" + mode + "' closefd="
                    + (closefd ? "True" : "False") + ">";
        }
        return "<" + typeName + " name=" + Slots.repr(name) + " mode='" + mode + "' closefd="
                + (closefd ? "True" : "False") + ">";
    }
}
