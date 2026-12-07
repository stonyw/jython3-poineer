package org.python.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Set;
import java.util.function.Supplier;

/**
 * {@code sys.stdin}, {@code sys.stdout} and {@code sys.stderr}: a text stream over a Java file
 * descriptor.
 *
 * CPython builds these in {@code _io}, and only their being reachable from {@code print}, from {@code
 * input} and from {@code sys} matters here. What does matter is that both paths write through this one
 * object: a script that interleaves {@code print} with {@code sys.stdout.write} has to see one buffer,
 * not two that flush at different times.
 *
 * <p>One class serves both directions, and which way it goes decides the rest of the face: the members
 * of the other direction are refused. The reference refuses them as {@code io.UnsupportedOperation},
 * which is what they arrive as here too — the type is built in {@link ExceptionTypes}, and the
 * sentences are the ones {@code _io} writes: {@code not readable} and {@code not writable} from the
 * stream's own methods, {@code File or stream is not readable.} and its two neighbours from the
 * {@code _check} questions a subclass asks.
 *
 * <p>Reading is the transcription of {@code textio.c}: a chunk of octets at a time, decoded through an
 * incremental decoder that keeps the half character it cannot finish for the next chunk, and a cursor
 * into the text that comes out. {@code sys.stdin} is opened with {@code newline='\n'}, so nothing is
 * translated and only a '\n' ends a line — a '\r' is ordinary text, which is why {@code
 * input('a\rb')} answers {@code 'a\rb'} and not {@code 'a'}. Every answer is the same whether the
 * descriptor is a pipe or a file, because the loops reassemble what the reads hand out; only the
 * position questions below notice the difference.
 *
 * <p>{@code reconfigure(newline=...)} is what moves the stream off that opening setting, and it is the
 * only way, because the reference locks the three fields while there is decoded text the program has not
 * taken: the guard is the decoded buffer rather than a "has ever read" flag, which is why {@code read(0)}
 * leaves the stream reconfigurable, and why a stream drained to the end of its descriptor can be
 * reconfigured again. The four values mean what {@code textio.c} says they mean. {@code None}
 * translates both '\r' and '\r\n' to '\n' as the text arrives; {@code ''} also recognises all three
 * endings but hands them back as they were spelled; {@code '\n'}, {@code '\r'} and {@code '\r\n'}
 * recognise only themselves and translate nothing. A '\r' that ends a chunk is held back rather than
 * guessed at, because the octet after it decides whether the ending is '\r' or '\r\n', and the same pass
 * fills in {@code newlines}: the endings a universal mode has met, reported in the reference's fixed order
 * rather than in the order they arrived.
 *
 * <p>Under a reading stream are the two layers the reference puts there: {@code sys.stdin.buffer} is a
 * {@link PyBufferedReader} over a {@link PyFileIO}, and this stream asks them rather than the descriptor.
 * The chunk loop goes through {@code buffer.read1} and a whole read through {@code buffer.read}, so the
 * octets arrive a storeful at a time rather than a request at a time; {@code readable}, {@code writable},
 * {@code seekable}, {@code isatty}, {@code fileno}, {@code flush}, {@code close}, {@code name} and
 * {@code closed} all forward, and the refusals they pick up on the way down — the descriptor's {@code
 * raw stream has been detached}, the {@code I/O operation on closed file} — are the sentences this stream
 * answers with. {@code seekable} is also remembered, because {@code seek} and {@code tell} consult the
 * memory rather than the buffer: on the pipe this runtime reads from it is False, so they refuse
 * {@code underlying stream is not seekable} even after the buffer below has been detached.
 *
 * <p>Writing encodes with the stream's own codec rather than the JVM's {@code stdout.encoding}, which is
 * why {@code encoding} reads {@code 'utf-8'} until {@code reconfigure} says otherwise and why the octets
 * of a reconfigured stream are the reference's. The mark of a markful codec is the one place the pipe
 * shows: the reference arms it in its constructor only when the descriptor can seek, and a stream this
 * runtime writes to cannot, so {@code utf-16} writes native-order units and no mark, while
 * {@code utf-8-sig} — whose encoder is incremental and carries the mark itself — writes one mark for
 * every encoder {@code reconfigure} builds.
 *
 * <p>{@code _io._IOBase} gives every stream a dictionary of its own, and the interpreter's stream
 * creation files {@code mode} in it before the object reaches {@code sys}. That is where the stream's
 * {@code mode} really lives: the type declares no member of that name, so {@code s.mode} is an ordinary
 * attribute a program can rewrite, and the repr reads it back. The members the type does declare refuse
 * a write in two sentences, and which one a name gets is decided by the row {@code _io} files for it — a
 * row this runtime does not have, so the refusals are declared here instead. See {@link #setAttr}.
 */
public final class PyStream extends PyIterator {

    /**
     * {@code type(sys.stdin)}: the top of the chain {@code _io} files, and the only one of its six classes
     * a program meets without naming it.
     *
     * <p>It is declared over {@link PyType#TEXT_IO_BASE} rather than born at {@code object}, which is what
     * gives {@code TextIOWrapper.__mro__} its four names and {@code isinstance(sys.stdin, IOBase)} its
     * answer. The rows the two base classes hold are in {@link IoBases}, and the ones here are only the
     * wrapper's own.
     */
    static final PyType TYPE =
            PyType.declare("TextIOWrapper", PyType.TEXT_IO_BASE)
                    .filedUnder("_io.TextIOWrapper")
                    .documented(PyType.TEXTIOWRAPPER_DOC);

    /** What {@code CHECK_INITIALIZED} says once an {@code __init__} has failed part-way. */
    private static final String UNINITIALIZED = "I/O operation on uninitialized object";

    /** What {@code _io} says when a method of the stream itself meets a closed descriptor. */
    private static final String CLOSED = "I/O operation on closed file.";

    /** What the {@code io} module's own getters say, which is the same sentence with no full stop. */
    private static final String CLOSED_GETTER = "I/O operation on closed file";

    /** The rows {@code _io} files as getsets with no setter, which refuse in the first sentence. */
    private static final Set<String> NOT_WRITABLE =
            Set.of("name", "closed", "errors", "newlines", "buffer");

    /** The rows {@code _io} files as {@code Py_READONLY} members, which refuse by the field alone. */
    private static final Set<String> READ_ONLY = Set.of("encoding", "line_buffering", "write_through");

    /** What {@code CHECK_ATTACHED} says once the stream has handed its buffer over. */
    private static final String DETACHED = "underlying buffer has been detached";

    /** {@code _io.TextIOWrapper_reconfigure}'s sentence, which is the one row of the type with a doc. */
    private static final String RECONFIGURE_DOC =
            "Reconfigure the text stream with new parameters.\n\nThis also does an implicit stream flush.";

    /**
     * The two sentences {@code _io.TextIOWrapper} files over {@code seek} and {@code tell}.
     *
     * <p>The pairs are the type's own, not the ones {@code _IOBase} writes: this layer is the one that
     * restricts a cookie to what a previous {@code tell} answered, which is what the four combinations
     * below describe. They are the only two rows of the book whose sentence is longer than one line, and
     * the reference keeps the clinic table's wrapping word for word.
     */
    private static final String SEEK_DOC =
            "Set the stream position, and return the new stream position.\n\n  cookie\n    Zero or an"
                    + " opaque number returned by tell().\n  whence\n    The relative position to seek"
                    + " from.\n\nFour operations are supported, given by the following argument\n"
                    + "combinations:\n\n- seek(0, SEEK_SET): Rewind to the start of the stream.\n-"
                    + " seek(cookie, SEEK_SET): Restore a previous position;\n  'cookie' must be a number"
                    + " returned by tell().\n- seek(0, SEEK_END): Fast-forward to the end of the"
                    + " stream.\n- seek(0, SEEK_CUR): Leave the current stream position unchanged.\n\nAny"
                    + " other argument combinations are invalid,\nand may raise exceptions.";

    private static final String TELL_DOC =
            "Return the stream position as an opaque number.\n\nThe return value of tell() can be given"
                    + " as input to seek(), to\nrestore a previous stream position.";

    private final String name;
    private final OutputStream out;

    /**
     * {@code self->buffer}: the layer under the text, which {@code __init__} replaces.
     *
     * <p>A writing stream built by this runtime starts without one, which is the one place the layer is
     * missing rather than detached; a stream that has been detached keeps the reference it handed over.
     */
    private PyObject buffer;

    /** {@code self->raw}: the descriptor the buffer rests on, cached to ask it about closedness. */
    private PyFileIO raw;

    /**
     * {@code self->ok}: whether the last {@code __init__} ran to the end.
     *
     * <p>The reference clears it first and sets it last, so every failure inside the impl leaves a stream
     * that only {@code encoding}, the two flags and {@code _finalizing} still answer for — and a second
     * {@code __init__} is what makes it usable again.
     */
    private boolean initialized = true;

    /** What the buffer answered when the stream was last built, which is the direction its rows refuse by. */
    private boolean readableLayer;
    private boolean writableLayer;

    /** What {@code seekable} answered then, remembered because {@code utf-16}'s mark is armed by it. */
    private boolean seekableLayer;

    /** Whether the buffer has the {@code read1} the chunk loop prefers over {@code read}. */
    private boolean hasRead1 = true;

    /** {@code self->encoding}: reported as it was handed over, which is why {@code reconfigure} keeps its spelling. */
    private String encoding = "utf-8";

    /**
     * The codec module under {@link #encoding}, resolved when the name is set rather than per chunk.
     *
     * <p>{@code _io} keeps the codec info and its incremental decoder side by side with the name, and the
     * three change together in {@code reconfigure}; this field is the one the two loops read.
     */
    private String codec = "utf_8";

    /**
     * The registry's {@code CodecInfo} when {@link #codec} is a name outside the seventeen built in.
     *
     * <p>{@code _io} keeps the codec info from the constructor and uses the incremental codec objects
     * built from it, so a later change to the codec's {@code _is_text_encoding} flag cannot make the
     * stream stop encoding. The read and write loops ask this value's own {@code decode}/{@code encode}.
     */
    private PyObject codecInfo;

    /**
     * The registry codec's incremental decoder, when it supplies one.
     *
     * <p>{@code _io} always owns an incremental decoder, not a stateless {@code decode} function: a
     * codec may know how to carry a half character from one chunk to the next and may answer nothing
     * through {@code CodecInfo.decode}. The decoder is built lazily and thrown away whenever the
     * encoding, the handler or the newline changes, which is what {@link #resetDecoder} does.
     */
    private PyObject incrementalDecoder;

    /** The reference's {@code snapshot}: the bytes the last chunk handed the decoder, and its flags. */
    private byte[] snapshotBytes;
    private int snapshotFlags;

    /**
     * What a stateful decoder's {@code tell} cookie carries: the fields of {@code cookie_type} in
     * {@code _io/textio.c}, packed into one integer the way {@code textiowrapper_build_cookie} packs
     * them (little-endian, 8 + 4 + 4 + 4 + 1 bytes).
     */
    private record SeekCookie(long startPos, int decFlags, int bytesToFeed, int charsToSkip,
                              boolean needEof) {
    }

    /**
     * Whether the decoder has yet to see its first octet, which is when the BOM of {@code utf-8-sig} and of
     * {@code utf-16} is looked for — once, not on every chunk.
     */
    private boolean atStart = true;

    /** The order a markless {@code utf-16} stream was read in, decided by its first two octets. */
    private boolean utf16Big;

    /**
     * Whether the encoder {@code reconfigure} last built has written anything yet.
     *
     * <p>{@code utf-8-sig} is the one codec here whose mark is carried by its incremental encoder rather
     * than decided by the stream: {@code _textiowrapper_set_encoder} builds a fresh one on every
     * {@code reconfigure} that changes the encoding, the handler or the newline, and that encoder writes
     * its mark on the first text it is handed, the empty string included. The reference's own
     * {@code encoding_start_of_stream} would not say this — on a descriptor that cannot seek it is left at
     * zero and never armed again — which is why {@code utf-16} below writes no mark at all.
     */
    private boolean encoderAtStart = true;

    /** {@code self->errors}: the handler name, kept as handed over and never looked up here. */
    private String errors;

    /** {@code self->line_buffering} and {@code self->write_through}: what the two rows report. */
    private boolean lineBuffered;
    private boolean writeThrough;
    private static final byte[] EMPTY_OCTETS = new byte[0];
    /** Octets encoded but not yet handed to the buffer: {@code pending_bytes} in the reference. */
    private byte[] pendingOctets = EMPTY_OCTETS;

    /** {@code self->finalizing}: the {@code T_BOOL} member a program may write. */
    private boolean finalizing;

    private final int fd;

    /** {@code _IOBase.__dict__}: the one dictionary this stream's own attributes are kept in. */
    private final PyDict dictionary = PyDict.empty();

    /** {@code self->detached}: whether this stream has handed its buffer over. */
    private boolean detached;

    /** The writing stream's own flag, which is what it has instead of the descriptor's. */
    private boolean closed;

    /**
     * {@code self->telling}: whether {@code tell} may answer.
     *
     * <p>The reference clears it when {@code next()} starts reading a line, because the cookie's
     * snapshot no longer describes the position, and arms it again at the end of the iteration. A
     * seekable stream asked for its position in between says
     * {@code telling position disabled by next() call}.
     */
    private boolean telling = true;

    /** {@code _CHUNK_SIZE}: how many octets a read of the descriptor is worth asking for. */
    private long chunkSize = 8192;

    /** {@code decoded_chars}: the text the last chunk produced, and {@code decoded_chars_used} into it. */
    private String pending = "";
    private int pendingUsed;

    /**
     * The last chunk's raw input and how it became {@link #pending} — the reference's
     * {@code snapshot}: {@code (dec_flags, next_input)}.
     *
     * <p>{@code tell} does not encode the unread text and subtract it: that reads {@code '\r\n'} as
     * one character and loses an octet for every ending the translator folded. The reference instead
     * remembers the octets the chunk handed to the decoder and replays them character by character,
     * so the cookie is the raw position of the text cursor. {@code chunkInputLength} is
     * {@code len(next_input)}; the position of its first octet is below {@code buffer.tell()} by that
     * much. {@code chunkMapText} is the chunk's decoded text with the same {@code '\r'} carry and
     * trailing hold applied, and {@code chunkMapSkipFirst} marks a leading {@code '\r'} that came
     * from the previous chunk and therefore costs no octet here.
     */
    private long chunkInputLength;
    private String chunkMapText = "";
    private boolean chunkMapSkipFirst;
    private boolean chunkMapValid;

    /** The octets the incremental decoder could not finish, kept for the chunk that follows. */
    private byte[] carried = new byte[0];

    /** {@code b2cratio}: what the last chunk's octets cost per character, which sizes the next request. */
    private double bytesPerChar;

    /**
     * {@code self->readnl}: which ending ends a line. Null is the universal mode that translates, the empty
     * string the universal mode that keeps what it was given, and anything else is the one ending the
     * stream was opened with — {@code sys.stdin} starts with {@code "\n"}.
     */
    private String newline = "\n";

    /** {@code self->seen_newlines}: one bit per ending met in a universal mode, in the reference's order. */
    private int seenNewlines;

    /**
     * Whether the stream holds decoded characters the program has not taken yet — the reference's
     * {@code decoded_chars != NULL}, which is the condition {@code reconfigure} asks about.
     *
     * <p>It is not a "has ever read" flag: the reference creates the buffer with the first chunk and
     * throws it away the moment a read finds the end of the descriptor, so a stream drained to EOF can be
     * reconfigured again. Reading nothing at all ({@code read(0)}) never creates it either.
     */
    private boolean hasDecoded;

    /** A '\r' the last chunk ended on, held back because only the next character can tell what it is. */
    private boolean carriedReturn;

    /**
     * {@code _io.TextIOWrapper} called directly: {@code tp_new} and {@code __init__} in one step.
     *
     * <p>The reference's {@code TextIOWrapper} inherits {@code _IOBase.__new__}, which allocates a
     * cleared object, and its {@code __init__} — {@link #reinitialize} here — fills it. A program never
     * holds the cleared object between the two, so the two are one call; what this adds over
     * {@code open} is only that the buffer is whatever the program handed over rather than a layer the
     * runtime opened.
     */
    static PyStream textWrapper(PyObject[] args, String[] kwNames) {
        PyStream stream = new PyStream();
        stream.reinitialize(args, kwNames);
        return stream;
    }

    /**
     * The cleared stream a class written over {@code TextIOWrapper} allocates in {@code tp_new}: its
     * {@code __init__} is the same {@code initializeTextStream} the type itself files, so the buffer,
     * encoding and flags all arrive through that one row.
     */
    static PyStream textWrapper(PyType kind) {
        return new PyStream(kind);
    }

    /** The cleared stream {@code tp_new} allocates: no buffer, no encoding of its own, no name. */
    private PyStream() {
        this(TYPE);
    }

    /** {@code object.__new__(_io.TextIOWrapper)}: the cleared stream whose {@code __init__} fills it. */
    static PyStream shell(PyType kind) {
        PyStream stream = new PyStream(kind);
        stream.initialized = false;
        return stream;
    }

    private PyStream(PyType kind) {
        super(kind);
        this.name = null;
        this.out = null;
        this.fd = 0;
    }

    /**
     * @param autoFlush whether the descriptor is drained on every newline, which is what a terminal
     *     gets and a pipe does not
     */
    PyStream(String name, OutputStream target, int fd, String encoding, String errors,
            boolean autoFlush) {
        super(TYPE);
        this.name = name;
        // The bytes go to the descriptor as they are encoded: a `PrintStream` here would swallow the
        // failure of a write, and the reference reports that failure as the `OSError` the descriptor
        // answered with — a pipe whose reader has gone is `BrokenPipeError`.
        this.out = target;
        this.buffer = null;
        this.raw = null;
        if (encoding != null) {
            this.encoding = encoding;
            // The codec travels with the name: `_io` resolves `encoding` once and the write loop reads the
            // resolved codec, so a standard stream configured from the locale or `PYTHONIOENCODING` keeps
            // writing UTF-8 until this row names the same codec.
            this.codec = codecOrRefuse(encoding);
        }
        this.errors = errors;
        this.lineBuffered = autoFlush;
        this.fd = fd;
        this.writableLayer = true;
        declareMode("w");
    }

    /** {@code sys.stdin}: the same descriptor type, reading, over the two layers it asks. */
    PyStream(String name, InputStream source, int fd, String encoding, String errors) {
        super(TYPE);
        this.name = name;
        this.out = null;
        PyBufferedReader reading = new PyBufferedReader(new PyFileIO(name, source, fd, false));
        this.buffer = reading;
        // `_textiowrapper_detect_buffer_attributes` caches the descriptor as the answer to `closed`, and
        // keeps answering from the cache after the buffer has been detached from it.
        this.raw = reading.fileDescriptor();
        if (encoding != null) {
            this.encoding = encoding;
            this.codec = codecOrRefuse(encoding);
        }
        this.errors = errors;
        this.lineBuffered = false;
        this.fd = fd;
        this.readableLayer = true;
        this.seekableLayer = Slots.truth(askBuffer("seekable", new PyObject[0]));
        declareMode("r");
    }

    /**
     * What {@code open} hands back for a text read: the buffer, its codec and the mode the call spelled.
     *
     * <p>The reference builds this with {@code _io.TextIOWrapper(buffer, encoding, errors, newline,
     * line_buffering, write_through)}; the mode is filed afterwards, which is why it lives in the
     * dictionary rather than in a field. Every layer below the text was already decided by
     * {@code _io.open}, so nothing here opens anything.
     */
    PyStream(String name, PyBufferedReader reading, int fd, String encoding, String mode,
            String errors, String newline, boolean lineBuffered) {
        this(name, reading, fd, encoding, mode, errors, newline, lineBuffered, true, false);
    }

    /** The same stream with both directions set by the mode string {@code open} parsed. */
    PyStream(String name, PyBufferedReader buffer, int fd, String encoding, String mode,
            String errors, String newline, boolean lineBuffered, boolean readable,
            boolean writable) {
        super(TYPE);
        this.name = name;
        this.out = null;
        this.buffer = buffer;
        this.raw = buffer.fileDescriptor();
        this.encoding = encoding;
        this.codec = codecOrRefuse(encoding);
        this.errors = errors;
        if (errors != null && PyRuntime.commandLine().devMode()) {
            // `open` builds the wrapper here rather than through `__init__`, so the same
            // `io_check_errors` lookup has to happen on this path.
            Slots.call(
                    Slots.getAttr(PyRuntime.importModule("codecs"), "lookup_error"),
                    new PyObject[] {PyStr.of(errors)},
                    null);
        }
        this.newline = newline;
        this.lineBuffered = lineBuffered;
        this.fd = fd;
        this.readableLayer = readable;
        this.writableLayer = writable;
        // `_textiowrapper_detect_buffer_attributes` asks the buffer once and keeps the three answers; this
        // path is `open`, which has already built the layer and so asks it here rather than in `__init__`.
        this.seekableLayer = Slots.truth(askBuffer("seekable", new PyObject[0]));
        // `open` builds the layer here rather than in `__init__`, so the two questions `__init__` would
        // ask of the buffer — whether a markful encoder already sits off the start, and whether `tell`
        // may answer — are asked here for the same stream.
        fixEncoderState();
        this.telling = this.seekableLayer;
        declareMode(mode);
    }

    /** The first entry the stream's dictionary is made with, which is where {@code s.mode} is read from. */
    private void declareMode(String mode) {
        dictionary.put(PyStr.interned("mode"), PyStr.of(mode));
    }

    /** Write from Java, the way {@code print} does, without going through the {@code write} slot. */
    public void writeText(String text) {
        writeTranslatedText(translateNewlines(text));
    }

    /** The same write once the newlines are already what the stream writes. */
    private void writeTranslatedText(String text) {
        if (buffer == null) {
            if (closed) {
                throw Slots.valueError(CLOSED);
            }
            writeTextToDescriptor(text);
        } else {
            writeTextToBuffer(text);
        }
    }

    /**
     * The output half of {@code newline}: only '\n' is rewritten, and {@code None} means the platform's
     * own separator — which is why an unspelled {@code open} on this machine writes the byte it read.
     *
     * <p>{@code ''} and {@code '\n'} are the two values that leave the text alone: the reference stores
     * them as "no translation" rather than as a separator, since universal reading needs the empty one
     * to stay empty. A '\r' byte in the text is never touched, exactly as the reference leaves it.
     */
    private String translateNewlines(String text) {
        String separator = writeNewlineSeparator();
        return separator == null || separator.equals("\n") ? text : text.replace("\n", separator);
    }

    /**
     * The separator {@code newline} writes for '\n', or {@code null} when the text is left alone.
     * {@code None} means the platform's own, and both {@code ''} and {@code '\n'} mean "no translation".
     */
    private String writeNewlineSeparator() {
        if (newline == null) {
            return System.lineSeparator();
        }
        return newline.isEmpty() || newline.equals("\n") ? null : newline;
    }

    /**
     * {@code _PyCodec_LookupTextEncoding}: a name this runtime writes itself, or a registry name that is
     * explicitly not a text codec — which is refused in the registry's own sentence about arbitrary codecs.
     */
    private String codecOrRefuse(String encoding) {
        try {
            codecInfo = null;
            incrementalDecoder = null;
            snapshotBytes = null;
            snapshotFlags = 0;
            return Encoder.codec(encoding);
        } catch (PyRaise unknown) {
            PyObject info;
            try {
                info = CodecsModule.lookup(encoding);
            } catch (PyRaise missing) {
                throw unknown;
            }
            PyObject flag;
            try {
                flag = Slots.getAttr(info, "_is_text_encoding");
            } catch (PyRaise missing) {
                throw unknown;
            }
            if (!Slots.truth(flag)) {
                throw Slots.lookupError(
                        ("'%s' is not a text encoding; "
                                        + "use codecs.encode() to handle arbitrary codecs")
                                .formatted(encoding));
            }
            // A registry name marked as a text encoding is accepted under its own spelling, exactly as
            // `_PyCodec_LookupTextEncoding` returns the codec info; the read and write loops hand this
            // value back to the registry's own `decode`/`encode`.
            codecInfo = info;
            incrementalDecoder = null;
            snapshotBytes = null;
            snapshotFlags = 0;
            return encoding;
        }
    }

    /** The octets this stream's codec writes for a run of text: the built-in table or the registry. */
    private PyBytes encodeText(String text) {
        return codecInfo != null
                ? Encoder.registered(codecInfo, text, encoding, errors)
                : Encoder.encode(text, encoderName(), errors);
    }

    /** The text this stream's decoder answers for a chunk: the built-in table or the registry. */
    private String decodeBytes(byte[] input, String name) {
        return codecInfo != null
                ? Decoder.registered(codecInfo, input, encoding, errors)
                : Decoder.decode(input, name, errors);
    }

    /** Builds the registry codec's incremental decoder once, or leaves null when it supplies none. */
    private void ensureIncrementalDecoder() {
        if (incrementalDecoder != null || codecInfo == null) {
            return;
        }
        PyObject factory = Slots.getAttr(codecInfo, "incrementaldecoder");
        if (factory == PyNone.INSTANCE) {
            return;
        }
        incrementalDecoder = Slots.call(
                factory,
                new PyObject[] {PyStr.of(errors == null ? "strict" : errors)},
                null);
    }

    /** One call to the incremental decoder's {@code decode}, independent of newline translation. */
    private String decodeWithDecoder(byte[] input, boolean atEnd) {
        PyObject answer = Slots.call(
                Slots.getAttr(incrementalDecoder, "decode"),
                new PyObject[] {PyBytes.wrap(input), PyBool.of(atEnd)},
                null);
        if (!(answer instanceof PyStr text)) {
            throw Slots.typeError(
                    "'%s' decoder returned '%s' instead of 'str'; "
                            + "use codecs.decode() to decode to arbitrary types",
                    encoding, answer.getType().name());
        }
        return text.getValue();
    }

    /** {@code decoder.getstate()}, which every incremental decoder must answer. */
    private PyObject decoderState() {
        ensureIncrementalDecoder();
        return Slots.call(Slots.getAttr(incrementalDecoder, "getstate"), new PyObject[0], null);
    }

    /** The {@code (bytes, int)} an incremental decoder's state has to be, unpacked. */
    private static byte[] stateBytes(PyObject state) {
        PyObject buffer = Slots.getItem(state, PyInt.of(0));
        if (!(buffer instanceof PyBytes bytes)) {
            throw Slots.typeError(
                    "illegal decoder state: the first item should be a bytes object, not '%s'",
                    buffer.getType().name());
        }
        return bytes.getValue();
    }

    private static int stateFlags(PyObject state) {
        return Numbers.cInteger(Slots.getItem(state, PyInt.of(1)));
    }

    /** {@code _textiowrapper_decoder_setstate}: reset at the start, restore the flags elsewhere. */
    private void setDecoderState(int flags, long startPos) {
        ensureIncrementalDecoder();
        if (startPos == 0 && flags == 0) {
            Slots.call(Slots.getAttr(incrementalDecoder, "reset"), new PyObject[0], null);
        } else {
            PyTuple state = PyTuple.of(PyBytes.wrap(EMPTY_OCTETS), PyInt.of(flags));
            Slots.call(
                    Slots.getAttr(incrementalDecoder, "setstate"),
                    new PyObject[] {state},
                    null);
        }
    }


    /** The writing stream's opening path: the encoder's octets straight into the descriptor. */
    private void writeTextToDescriptor(String text) {
        if (text.isEmpty() && !encoderWritesMark()) {
            // The one-byte and UTF-8 funcs answer the empty string with nothing at all, so no octet and no
            // handler lookup. The three markful codecs do write one octet sequence for it: their encoder
            // puts the mark out on its first call whatever the text is, so an empty first write moves
            // them off the start exactly as a non-empty one does.
            return;
        }
        byte[] octets = encodeText(text).getValue();
        try {
            out.write(octets, 0, octets.length);
        } catch (IOException refusal) {
            throw descriptorFailure(refusal);
        }
        encoderAtStart = false;
    }

    /**
     * What a failed write to a descriptor is in Python: the message the operating system gave, with the
     * number it gave it under. Java hands the write failure back as an exception whose message is the C
     * library's {@code strerror}, so this reads that rather than pretending every failure is the same one.
     */
    private static PyRaise descriptorFailure(IOException refusal) {
        String reason = refusal.getMessage();
        if (reason != null && reason.contains("Broken pipe")) {
            // `EPIPE`: the reader of the pipe is gone. This is the one failure `json.tool` hands to
            // `SystemExit` as its own exit status, so it has to arrive with its number.
            return PyRaise.of(PyOSError.create(
                    ExceptionTypes.BROKEN_PIPE_ERROR,
                    new PyObject[] {PyInt.of(32), PyStr.of("Broken pipe")}));
        }
        return Slots.osError("%s", reason == null ? "writing error" : reason);
    }

    /**
     * A stream whose buffer {@code __init__} replaced: the octets go to that buffer's {@code write}.
     *
     * <p>{@code _textiowrapper_write_impl} keeps the bytes in the text layer until its own flush, but the
     * only two things that flush them here are the same two the reference names — a newline on a
     * line-buffered stream, and {@code write_through}, which this runtime already honours by writing at
     * once. Neither of those two calls the buffer's {@code flush} except the newline, which is why a
     * {@code write_through} stream leaves that call to the program.
     */
    private void writeTextToBuffer(String text) {
        if (text.isEmpty() && !encoderWritesMark()) {
            return;
        }
        byte[] octets = encodeText(text).getValue();
        // A chunk as large as the internal buffer is written out first, so the text layer never holds
        // more than one chunk; a buffer `write` may itself call back into this stream (issue 119506),
        // and that callback's bytes must not be reordered behind the chunk being written.
        if (octets.length >= chunkSize) {
            while (pendingOctets.length > 0) {
                flushPendingOctets();
            }
        }
        if (octets.length > 0) {
            byte[] joined = new byte[pendingOctets.length + octets.length];
            System.arraycopy(pendingOctets, 0, joined, 0, pendingOctets.length);
            System.arraycopy(octets, 0, joined, pendingOctets.length, octets.length);
            pendingOctets = joined;
            encoderAtStart = false;
        }
        boolean needFlush = lineBuffered && (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0);
        if (pendingOctets.length >= chunkSize || needFlush || writeThrough) {
            flushPendingOctets();
            if (needFlush) {
                askBuffer("flush", new PyObject[0]);
            }
        }
    }

    /** Hands the bytes the text layer has been holding to the buffer, and holds none afterwards. */
    private void flushPendingOctets() {
        if (pendingOctets.length == 0) {
            return;
        }
        byte[] accepted = pendingOctets;
        pendingOctets = EMPTY_OCTETS;
        Slots.call(
                Slots.getAttr(attached(), "write"), new PyObject[] {PyBytes.of(accepted)}, null);
    }

    /** Which codec the writer asks for, which is where {@code utf-16}'s and {@code utf-8-sig}'s marks live. */
    private String encoderName() {
        if (codec.equals("utf_8_sig")) {
            // The mark is carried by the encoder itself, so a fresh one writes it and a rebuilt one that
            // has been moved off the start does not.
            return encoderAtStart ? "utf_8_sig" : "utf_8";
        }
        if (codec.equals("utf_16") || codec.equals("utf_32")) {
            // `utf16_encode` and `utf32_encode` write a mark only when the stream's window is open, and
            // only a seekable buffer at position zero opens it: every other stream writes native-order
            // units. The marked name is asked for on the first write only; the unmarked one carries the
            // text after it.
            if (seekableLayer && encoderAtStart) {
                return codec;
            }
            return codec + "_le";
        }
        return codec;
    }

    /**
     * Whether the encoder this write goes through emits its mark before the text.
     *
     * <p>This is what keeps an empty first write from being dropped: the incremental encoders of
     * {@code utf-16}, {@code utf-32} and {@code utf-8-sig} emit the mark on their first call whatever
     * the text is, so {@code stream.write("")} on a fresh seekable utf-16 stream still writes
     * {@code ff fe}. After any write, including that one, the stream is off the start.
     */
    private boolean encoderWritesMark() {
        if (codec.equals("utf_8_sig")) {
            return encoderAtStart;
        }
        if (codec.equals("utf_16") || codec.equals("utf_32")) {
            return seekableLayer && encoderAtStart;
        }
        return false;
    }

    public void flush() {
        if (closed) {
            // `flush_std_files` skips a stream that is closed, and a stream whose close already failed
            // is closed: the failure was reported by that close, not again here on the way out.
            return;
        }
        if (buffer != null) {
            flushPendingOctets();
            askBuffer("flush", new PyObject[0]);
        } else if (out != null) {
            try {
                out.flush();
            } catch (IOException refusal) {
                throw descriptorFailure(refusal);
            }
        }
    }

    private boolean reading() {
        return buffer != null;
    }

    /** {@code buffer_access_safe}: the buffer, if this stream still has one. */
    private PyObject attached() {
        if (detached || buffer == null) {
            throw Slots.valueError(initialized ? DETACHED : UNINITIALIZED);
        }
        return buffer;
    }

    /** {@code buffer_getattr} and {@code buffer_callmethod_*}: the question asked of the buffer. */
    private PyObject askBuffer(String row, PyObject[] args) {
        return Slots.call(Slots.getAttr(attached(), row), args, null);
    }

    /** {@code _PyFile_Flush(self)}: this stream's own {@code flush} row, reached through Python. */
    private void flushSelf() {
        Slots.call(Slots.getAttr(this, "flush"), new PyObject[0], null);
    }

    /**
     * {@code reconfigure}: what a program says about the stream after it was opened.
     *
     * <p>The five keywords are clinic's, in clinic's order, and they are all optional; none of them is a
     * positional argument, which is a sentence of its own rather than "too many arguments". The types are
     * checked as the arguments are unpacked — the three strings are {@code str or None}, the two flags are
     * counted as integers with {@code None} left meaning "keep" — and the newline is only checked once all
     * five conversions are done, which is the order the reference's single {@code PyArg_ParseTupleAndKeywords}
     * gives. What the newline may be is the four values {@code textio.c} accepts, and anything else is the
     * {@code ValueError} it raises.
     *
     * <p>The guard that comes before all of that is the decoded buffer: while the stream holds text the
     * program has not taken, the three fields the decoder works from cannot move, and the reference says so
     * in one sentence whatever the value was — the same sentence for an identical encoding, for an explicit
     * {@code None}, and for a newline that is not legal at all. The two flags and a call with no keywords
     * are still allowed, and so is {@code reconfigure(encoding=None)}: a value that is not given is not a
     * change. Draining the descriptor drops the buffer, so the lock is a property of what is held rather
     * than of what has happened.
     *
     * <p>What follows is {@code CHECK_ATTACHED}, then {@code CHECK_CLOSED}, then the flush that is the
     * second half of the sentence in {@link #RECONFIGURE_DOC}; only a flush that succeeds is followed by
     * the codec lookup and the field writes. The reference asks the registry for the name but stores the
     * name the program gave, so {@code encoding='LATIN-1'} reads back in that spelling, and the one name
     * that is not stored verbatim is the word {@code locale}, which stands for the locale's own codec.
     * An encoding arrives with its handler: when the program names an encoding and no handler, the
     * handler becomes {@code 'strict'} rather than staying what it was, while an {@code errors} on its
     * own keeps the encoding and an {@code encoding} of {@code None} is not a change at all.
     */
    private PyObject reconfigure(PyObject[] args, String[] kwNames) {
        PyObject[] values =
                Arguments.unpackKeywords(
                        "reconfigure",
                        args,
                        kwNames,
                        new String[] {"encoding", "errors", "newline", "line_buffering", "write_through"},
                        0,
                        0);
        String newEncoding = optionalText(values[0], "encoding");
        String newErrors = optionalText(values[1], "errors");
        String newNewline = optionalText(values[2], "newline");
        // The clinic conversions happen before the body, so a surrogate in any of the three is refused
        // before the "after the first read" rule is asked.
        if (newEncoding != null && newEncoding.indexOf('\0') >= 0) {
            // `reconfigure` looks the name up through the registry, which reports a NUL-bearing name as
            // a lookup failure (the constructor's own check says `embedded null character`).
            throw Slots.lookupError("unknown encoding: " + newEncoding);
        }
        checkedTextArgument("encoding", newEncoding);
        checkedTextArgument("errors", newErrors);
        checkedTextArgument("newline", newNewline);
        boolean newlineGiven = values[2] != null;
        Boolean newLineBuffering = optionalCount(values[3]);
        Boolean newWriteThrough = optionalCount(values[4]);
        if (hasDecoded && (newEncoding != null || newErrors != null || newlineGiven)) {
            throw Slots.unsupportedOperation(
                    "It is not possible to set the encoding or newline of stream after the first read");
        }
        if (newlineGiven
                && newNewline != null
                && !newNewline.isEmpty()
                && !newNewline.equals("\n")
                && !newNewline.equals("\r")
                && !newNewline.equals("\r\n")) {
            throw Slots.valueError("illegal newline value: %s", newNewline);
        }
        checkAttached();
        checkOpen();
        flushSelf();
        bytesPerChar = 0;
        if (newlineGiven) {
            newline = newNewline;
        }
        String newCodec = null;
        if (newEncoding != null) {
            if (newEncoding.equals("locale")) {
                newEncoding = System.getProperty("native.encoding", "UTF-8");
            }
            newCodec = codecOrRefuse(newEncoding);
        }
        if (newCodec != null) {
            encoding = newEncoding;
            codec = newCodec;
            resetDecoder();
        }
        if (newErrors != null) {
            errors = newErrors;
            // The handler is bound when the decoder is built, so a new one is needed.
            incrementalDecoder = null;
            resetDecoder();
        } else if (newEncoding != null) {
            errors = "strict";
        }
        if (newlineGiven && newEncoding == null && newErrors == null) {
            resetDecoder();
        }
        if (newEncoding != null || newErrors != null || newlineGiven) {
            // `textiowrapper_change_encoding` builds both halves of the pair over again unless all three
            // are None, so even a newline alone leaves a fresh encoder behind, mark and all. It then
            // re-runs `_textiowrapper_fix_encoder_state`, which is what keeps a stream that is already
            // past its start from writing a second mark.
            encoderAtStart = true;
            fixEncoderState();
        }
        if (newLineBuffering != null) {
            lineBuffered = newLineBuffering;
        }
        if (newWriteThrough != null) {
            writeThrough = newWriteThrough;
        }
        return PyNone.INSTANCE;
    }

    /**
     * {@code TextIOWrapper.__init__} on a stream that already exists: the layer is replaced, not added to.
     *
     * <p>{@code _io_TextIOWrapper___init___impl} clears {@code ok} first and sets it last, so what a
     * failure leaves behind is decided by where it happened. A bad {@code encoding} or {@code newline}
     * is refused by the clinic wrapper before the impl runs and changes nothing; a bad {@code errors}, or
     * an unknown encoding, or a buffer that cannot answer {@code readable}, leaves the stream
     * uninitialized and only a second call can make it answer again.
     *
     * <p>The order inside the impl is the reference's: the newline's value is checked, every field is
     * cleared, the name is looked up in the codecs and the codec resolved, the three settings and the
     * flags take their new values, the buffer is stored, and only then is it asked what it can do. The
     * questions come in the order {@code textio.c} asks them — {@code readable}, {@code writable},
     * {@code seekable}, {@code read1} — because each answer decides whether the next is asked at all.
     */
    PyObject reinitialize(PyObject[] args, String[] kwNames) {
        PyObject[] values =
                Arguments.unpackKeywords(
                        "TextIOWrapper",
                        args,
                        kwNames,
                        new String[] {
                            "buffer", "encoding", "errors", "newline", "line_buffering",
                            "write_through"
                        },
                        1,
                        6);
        // The two clinic conversions, and the two flags' truth, all happen before `ok` is cleared.
        String newEncoding = textArgument("encoding", values[1]);
        String newNewline = textArgument("newline", values[3]);
        boolean newLineBuffering = values[4] != null && Slots.truth(values[4]);
        boolean newWriteThrough = values[5] != null && Slots.truth(values[5]);
        initialized = false;
        detached = false;
        // `errors` is an ordinary object in the impl's signature, and its conversion is the first thing
        // the impl does: it is therefore after `ok = 0` and leaves a stream that a second call must fix.
        String newErrors = textArgument("errors", values[2]);
        checkedTextArgument("encoding", newEncoding);
        checkedTextArgument("errors", newErrors);
        checkedTextArgument("newline", newNewline);
        if (newErrors != null && PyRuntime.commandLine().devMode()) {
            // `io_check_errors`: development mode looks the handler up, so a misspelt `errors` name is
            // a `LookupError` at construction rather than at the first undecodable octet.
            Slots.call(
                    Slots.getAttr(PyRuntime.importModule("codecs"), "lookup_error"),
                    new PyObject[] {PyStr.of(newErrors)},
                    null);
        }
        if (newNewline != null
                && !newNewline.isEmpty()
                && !newNewline.equals("\n")
                && !newNewline.equals("\r")
                && !newNewline.equals("\r\n")) {
            throw Slots.valueError("illegal newline value: %s", newNewline);
        }
        clearState();
        // The impl clears the buffer before it looks the name up, which is why an unknown name leaves a
        // stream whose own `buffer` refuses instead of answering the layer it used to hold.
        buffer = null;
        raw = null;
        encoding = null;
        codec = null;
        errors = newErrors == null ? "strict" : newErrors;
        newline = newNewline;
        lineBuffered = newLineBuffering;
        writeThrough = newWriteThrough;
        String chosen =
                newEncoding == null
                        ? "utf-8"
                        : newEncoding.equals("locale")
                                ? System.getProperty("native.encoding", "UTF-8")
                                : newEncoding;
        // The lookup runs before the buffer is stored, which is why an unknown name leaves the stream
        // with no encoding at all rather than with the one it had before the call.
        codec = codecOrRefuse(chosen);
        encoding = chosen;
        buffer = values[0];
        raw = null;
        readableLayer = Slots.truth(askBuffer("readable", new PyObject[0]));
        writableLayer = Slots.truth(askBuffer("writable", new PyObject[0]));
        // `_textiowrapper_detect_buffer_attributes` caches the descriptor only for the three buffered
        // types, and only when the layer below that buffer is exactly a FileIO.
        if (buffer instanceof PyBufferedReader reader) {
            raw = reader.fileDescriptor();
        }
        seekableLayer = Slots.truth(askBuffer("seekable", new PyObject[0]));
        hasRead1 = hasAttribute(buffer, "read1");
        // A fresh encoder starts at the beginning of its stream. That matters even when the stream is not
        // seekable, because `utf-8-sig` always writes its mark; `fixEncoderState` only moves it off the
        // start when it can ask the position.
        encoderAtStart = true;
        fixEncoderState();
        telling = seekableLayer;
        initialized = true;
        return PyNone.INSTANCE;
    }

    /**
     * {@code _textiowrapper_fix_encoder_state}: whether a markful encoder still sits at the start.
     *
     * <p>Only a seekable stream with an encoder has an answer to keep: the reference arms the mark and
     * then asks the buffer for its position, and a position other than zero moves the encoder off the
     * start, so {@code utf-16} writes no mark into the middle of a file.
     */
    private void fixEncoderState() {
        if (!seekableLayer || !writableLayer) {
            return;
        }
        encoderAtStart = true;
        PyObject position = askBuffer("tell", new PyObject[0]);
        if (!Slots.compareTrue(CompareOp.EQ, position, PyInt.of(0))) {
            encoderAtStart = false;
        }
    }

    /** A cleared stream's fields, all but the ones {@code __init__} itself is about to assign. */
    private void clearState() {
        chunkSize = 8192;
        // `_io_TextIOWrapper___init___impl` drops the bytes it was holding: they belonged to the buffer
        // it is replacing, and a rebuilt stream starts with none.
        pendingOctets = EMPTY_OCTETS;
        pending = "";
        pendingUsed = 0;
        chunkInputLength = 0;
        chunkMapText = "";
        chunkMapSkipFirst = false;
        chunkMapValid = false;
        carried = new byte[0];
        bytesPerChar = 0;
        carriedReturn = false;
        hasDecoded = false;
        seenNewlines = 0;
        atStart = true;
        utf16Big = false;
        closed = false;
        telling = true;
        readableLayer = false;
        writableLayer = false;
        seekableLayer = false;
        hasRead1 = true;
    }

    /** One of {@code __init__}'s text arguments, converted the way its clinic signature converts them. */
    private static String textArgument(String parameter, PyObject value) {
        if (value == null || value == PyNone.INSTANCE) {
            return null;
        }
        if (!(value instanceof PyStr text)) {
            throw Slots.typeError(
                    "TextIOWrapper() argument '%s' must be str or None, not %s",
                    parameter, Slots.argumentName(value));
        }
        return text.getValue();
    }

    /**
     * The reference makes each of the three text arguments an ASCII name before using it, so a surrogate
     * is a {@code UnicodeEncodeError} and an embedded NUL a {@code ValueError} — not the
     * {@code LookupError} a failed codec lookup would give.
     */
    private static void checkedTextArgument(String parameter, String value) {
        if (value == null) {
            return;
        }
        for (int i = 0; i < value.length(); i++) {
            char unit = value.charAt(i);
            if (unit == '\0') {
                throw Slots.valueError("embedded null character");
            }
            if (Character.isHighSurrogate(unit)
                    && i + 1 < value.length()
                    && Character.isLowSurrogate(value.charAt(i + 1))) {
                i++;
                continue;
            }
            if (Character.isSurrogate(unit)) {
                throw Slots.unicodeEncode(
                        "utf-8", value, i, i + 1, "surrogates not allowed");
            }
        }
    }

    /** {@code PyObject_HasAttrWithError}: a missing name is False, any other failure still propagates. */
    private static boolean hasAttribute(PyObject target, String name) {
        try {
            Slots.getAttr(target, name);
            return true;
        } catch (PyRaise missing) {
            if (missing.value().getType() == ExceptionTypes.ATTRIBUTE_ERROR) {
                return false;
            }
            throw missing;
        }
    }
    private static final byte[] UTF8_BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    /** A fresh decoder, as {@code _textiowrapper_set_decoder} builds one: no carried octets and no marks read. */
    private void resetDecoder() {
        carried = new byte[0];
        atStart = true;
        utf16Big = false;
        // A seek resets the decoder object rather than dropping it: a reentrant seek from inside
        // `getstate()` must not free the decoder `tell` is still using.
        if (incrementalDecoder != null) {
            Slots.call(Slots.getAttr(incrementalDecoder, "reset"), new PyObject[0], null);
        }
        snapshotBytes = null;
        snapshotFlags = 0;
    }

    /** One of {@code reconfigure}'s three string keywords, or null where the program passed none or None. */
    private static String optionalText(PyObject value, String parameter) {
        if (value == null || value == PyNone.INSTANCE) {
            return null;
        }
        if (!(value instanceof PyStr text)) {
            throw Slots.typeError(
                    "reconfigure() argument '%s' must be str or None, not %s",
                    parameter, Slots.argumentName(value));
        }
        return text.getValue();
    }

    /** One of the two flag keywords, counted the way {@code PyArg_ParseTupleAndKeywords}'s {@code p} does. */
    private static Boolean optionalCount(PyObject value) {
        if (value == null || value == PyNone.INSTANCE) {
            return null;
        }
        if (value instanceof PyInt count && count.getValue().bitLength() > 63) {
            // `convert_optional_bool` uses `PyLong_AsLong`, so a number wider than a C long overflows
            // rather than being refused by the index-sized conversion.
            throw Slots.overflowError("Python int too large to convert to C long");
        }
        return Numbers.count(value) != 0;
    }

    /**
     * {@code CHECK_CLOSED}'s question, which is the shortcut of {@code _PyIOBase_check_closed}: the
     * descriptor cached out of {@code buffer.raw}, and not the buffer's answer.
     *
     * <p>The two differ in one direction only. A buffer that has been detached from its own descriptor
     * still leaves this stream asking the descriptor, so {@code tell} and {@code seek} reach the memory
     * below rather than the refusal of the layer between.
     */
    private boolean isClosed() {
        if (!initialized) {
            return true;
        }
        if (buffer == null) {
            return closed;
        }
        if (raw != null) {
            return raw.closedFlag();
        }
        return Slots.truth(Slots.getAttr(attached(), "closed"));
    }

    /** {@code _PyIOBase_check_closed}: the derived attribute, which is the buffer's answer. */
    private void checkVirtual() {
        if (Slots.truth(closedValue())) {
            throw Slots.valueError(CLOSED);
        }
    }

    /** What reading {@code s.closed} answers, from whichever layer the reference reads it. */
    private PyObject closedValue() {
        if (!initialized) {
            // `closed_get_impl` answers True whenever `ok` is not 1, before it ever reaches the buffer.
            return PyBool.TRUE;
        }
        return buffer == null ? PyBool.of(closed) : Slots.getAttr(attached(), "closed");
    }

    /** {@code CHECK_CLOSED}, the guard every method of the stream itself runs first. */
    private void checkOpen() {
        checkInitialized();
        if (isClosed()) {
            throw Slots.valueError(CLOSED);
        }
    }

    /** The same guard as the rows that refuse with no full stop, which is the writing stream's own. */
    private void checkGetter() {
        checkInitialized();
        if (isClosed()) {
            throw Slots.valueError(CLOSED_GETTER);
        }
    }

    /** The guard of the reading methods: attached, then open, then the direction. */
    private void checkReadable() {
        checkAttached();
        checkOpen();
        if (!readableLayer) {
            throw Slots.unsupportedOperation("not readable");
        }
    }

    /** {@code CHECK_INITIALIZED}: the guard that follows a failed {@code __init__}. */
    private void checkInitialized() {
        if (!initialized) {
            throw Slots.valueError(UNINITIALIZED);
        }
    }

    /** {@code CHECK_ATTACHED}, the guard of every row that reaches the text or the buffer at all. */
    private void checkAttached() {
        checkInitialized();
        if (detached) {
            throw Slots.valueError(DETACHED);
        }
    }

    /**
     * {@code _PyIOBase_check_readable} and its two neighbours: ask the stream, and refuse unless the
     * answer is exactly True.
     *
     * <p>Three of these rows are the reason the sentences come in pairs. Each one calls the stream's own
     * question — {@code readable}, {@code seekable}, {@code writable} — so a closed stream is refused by
     * that question's getter sentence rather than by this row's, and a stream that simply answers False
     * is refused by {@code File or stream is not readable.} beside it. The answer the question gave is
     * what the row hands back, which is why {@code sys.stdin._checkReadable()} is True and not None.
     */
    private PyObject checked(
            String row, String refusal, PyObject[] args, String[] kwNames, Supplier<PyObject> ask) {
        Arguments.none("_IOBase." + row + "()", args, kwNames);
        PyObject answer = ask.get();
        if (answer != PyBool.TRUE) {
            throw Slots.unsupportedOperation("File or stream is %s.", refusal);
        }
        return answer;
    }

    /** {@code s.write(text)}, which answers with how many characters it took. */
    private PyObject write(PyObject text) {
        // The conversion is clinic's, and it runs before the impl body — so a value that is not text is
        // refused even by a stream that has been closed or opened the other way round.
        String value = Numbers.asText(text);
        if (value == null) {
            throw Slots.typeError(
                    "write() argument must be str, not %s", Slots.argumentName(text));
        }
        checkAttached();
        checkOpen();
        if (!writableLayer) {
            throw Slots.unsupportedOperation("not writable");
        }
        String separator = writeNewlineSeparator();
        if (separator != null && value.indexOf('\n') >= 0) {
            // The reference asks the text itself to rewrite the newlines, so a `str` subclass can observe
            // (and act on) the write. What it does to this stream is asked of the stream again.
            PyObject translated = Slots.call(
                    Slots.getAttr(text, "replace"),
                    new PyObject[] {PyStr.of("\n"), PyStr.of(separator)},
                    null);
            String replacement = Numbers.asText(translated);
            if (replacement == null) {
                throw Slots.typeError(
                        "replace() should return str, not %s", Slots.argumentName(translated));
            }
            value = replacement;
            checkAttached();
            checkOpen();
            if (!writableLayer) {
                throw Slots.unsupportedOperation("not writable");
            }
        }
        writeTranslatedText(value);
        return PyInt.of(characters(value));
    }

    /**
     * {@code s.read(n)}: the next {@code n} characters, or the rest of the descriptor.
     *
     * <p>The reference concatenates what is already decoded with as many chunks as the request needs, and
     * counts the request in characters rather than in octets. A negative request is the one branch that
     * reads the descriptor whole, because the buffer's own {@code read()} answers the rest at once;
     * anything left over from the last chunk still goes in front of it.
     */
    private PyObject read(long wanted) {
        checkReadable();
        flushPendingOctets();
        if (wanted < 0) {
            PyObject all = askBuffer("read", new PyObject[0]);
            if (all == PyNone.INSTANCE) {
                // `_io_TextIOWrapper_read_impl`: a whole-stream read asks the buffer's `read()` and a
                // non-blocking descriptor with nothing to give is reported as a block, not as a `None`
                // answer.
                throw PyRaise.of(PyOSError.create(
                        ExceptionTypes.BLOCKING_IO_ERROR,
                        new PyObject[] {PyStr.of("Read returned None.")}));
            }
            String rest = take(-1) + settle(decode(octetsOf(all, "read"), true), true);
            // The whole read runs the descriptor dry, and the reference drops the decoded buffer at the
            // end of it, which is why the stream is reconfigurable again afterwards. It drops the
            // snapshot with it, so a later `tell` is the buffer's own position.
            replacePending("");
            chunkMapValid = false;
            hasDecoded = false;
            return PyStr.of(rest);
        }
        StringBuilder answer = new StringBuilder();
        long remaining = wanted;
        String first = take(wanted);
        remaining -= characters(first);
        answer.append(first);
        while (remaining > 0) {
            if (!readChunk(remaining)) {
                break;
            }
            String next = take(remaining);
            remaining -= characters(next);
            answer.append(next);
        }
        return PyStr.of(answer.toString());
    }

    /**
     * {@code s.readlines(hint)}: the lines that make up {@code hint} characters, and the line that
     * overshoots with them.
     *
     * <p>The row is {@code _io._IOBase}'s and its loop is {@code extend(self)} — this stream's own
     * cursor, closed or not. A hint that is zero or negative is the whole descriptor; otherwise each
     * line is measured and the loop leaves after the one that no longer fits, which is why a hint of
     * five over lines of five, five, twelve and four characters gives two lines and not one.
     */
    private PyObject readlines(long hint) {
        PyList answer = PyList.empty();
        PyIterator lines = Slots.iterator(this);
        if (hint <= 0) {
            PyObject line;
            while ((line = lines.nextOrNull()) != null) {
                answer.add(line);
            }
            return answer;
        }
        long length = 0;
        while (true) {
            PyObject line = lines.nextOrNull();
            if (line == null) {
                return answer;
            }
            answer.add(line);
            long size = characters(((PyStr) line).getValue());
            if (size > hint - length) {
                return answer;
            }
            length += size;
        }
    }

    /**
     * {@code s.readline(n)} and the step of this stream's iteration: one line, with its terminator, and
     * the empty text at the end of the descriptor.
     *
     * <p>Transcribed from {@code _textiowrapper_readline}. The line is built from as many chunks as it
     * takes, and a limit is arithmetic over both: it is compared against the terminator it has found
     * before the chunk is cut, so a limit that lands inside a line ends the line there and leaves the
     * rest — terminator included — for the next read of the same line.
     *
     * <p>The terminator is whatever {@code readnl} says it is, so a stream opened with {@code newline='\n'}
     * — which is how {@code sys.stdin} starts — ends only on a '\n' and treats a '\r' as ordinary text,
     * while a universal mode ends on any of the three. The chunk has already been settled by the time the
     * scan runs, so a '\r\n' cut between two chunks has been put back together here.
     */
    private String readlineText(long limit) {
        checkReadable();
        flushPendingOctets();
        StringBuilder line = new StringBuilder();
        long chunked = 0;
        while (true) {
            boolean more = true;
            while (pending.isEmpty()) {
                more = readChunk(0);
                if (!more) {
                    break;
                }
            }
            if (!more) {
                replacePending("");
                return line.toString();
            }
            int start = pendingUsed;
            int end = terminator(start);
            if (end >= 0) {
                if (limit >= 0 && end - start + chunked >= limit) {
                    end = start + (int) (limit - chunked);
                }
                pendingUsed = end;
                return line.append(cut(pending, start, end)).toString();
            }
            end = characters(pending);
            if (limit >= 0 && end - start + chunked >= limit) {
                pendingUsed = start + (int) (limit - chunked);
                return line.append(cut(pending, start, pendingUsed)).toString();
            }
            if (end > start) {
                line.append(cut(pending, start, end));
                chunked += end - start;
            }
            replacePending("");
        }
    }

    /**
     * {@code read_chunk}: one read of the descriptor, decoded, and whether it is worth calling again.
     *
     * <p>The size hint is a count of characters and the request it sizes is in octets, which is why the
     * ratio of the last chunk multiplies it — and why a chunk of ASCII asks for what it needs while a
     * chunk of a multi-byte encoding asks for the bytes its characters really cost. The answer is false
     * only when the descriptor ran out and nothing came of it, which is what ends the loops above.
     */
    private boolean readChunk(long sizeHint) {
        long wanted = sizeHint > 0 ? (long) (Math.max(bytesPerChar, 1.0) * sizeHint) : 0;
        int carriedBefore = carried.length;
        byte[] octets = readOctets(Math.max(chunkSize, wanted));
        boolean atEnd = octets.length == 0;
        hasDecoded = !atEnd;
        // The reference snapshots the decoder's state before the chunk and keeps the bytes it is about
        // to decode, so `tell` can find a safe start point. The incremental decoder owns its half
        // character, so the snapshot is that buffer followed by the new octets.
        int snapshotFlag = 0;
        byte[] snapshot = null;
        if (codecInfo != null) {
            ensureIncrementalDecoder();
            if (incrementalDecoder != null) {
                PyObject state = decoderState();
                byte[] held = stateBytes(state);
                snapshotFlag = stateFlags(state);
                snapshot = Arrays.copyOf(held, held.length + octets.length);
                System.arraycopy(octets, 0, snapshot, held.length, octets.length);
                snapshotBytes = snapshot;
                snapshotFlags = snapshotFlag;
            }
        }
        String decoded = decode(octets, atEnd);
        // `settle` prepends the previous chunk's held '\r' and withholds this chunk's trailing one;
        // the mapping text has to agree with what the program can see, so the same two edits apply.
        boolean prependReturn = holdsReturn() && carriedReturn;
        String text = settle(decoded, atEnd);
        String map = prependReturn ? "\r" + decoded : decoded;
        if (holdsReturn() && !atEnd && map.endsWith("\r")) {
            map = map.substring(0, map.length() - 1);
        }
        chunkInputLength = snapshot != null ? snapshot.length : carriedBefore + (long) octets.length;
        chunkMapText = map;
        chunkMapSkipFirst = prependReturn;
        chunkMapValid = true;
        int characters = characters(text);
        bytesPerChar = characters > 0 ? (double) octets.length / characters : 0.0;
        replacePending(text);
        return !(atEnd && characters == 0);
    }

    /** Whether this stream is in one of the two universal modes, which are the ones that look at endings. */
    private boolean universal() {
        return newline == null || newline.isEmpty();
    }

    /**
     * {@code translate_newlines}: the chunk as {@code readnl} says it should be read.
     *
     * <p>A chunk that ends on a '\r' is not translated yet: the character after it decides whether the
     * ending is a lone '\r' or the first half of a '\r\n', and that character is in the next chunk. The
     * held '\r' is put in front of it on arrival, which is why the pair is only ever looked at whole.
     * Nothing is held back at the end of the descriptor — there is no next character, so the '\r' is an
     * ending of its own.
     */
    private String settle(String text, boolean atEnd) {
        if (holdsReturn()) {
            if (carriedReturn) {
                text = "\r" + text;
                carriedReturn = false;
            }
            if (!atEnd && text.endsWith("\r")) {
                text = text.substring(0, text.length() - 1);
                carriedReturn = true;
            }
        }
        if (!universal()) {
            return text;
        }
        noteEndings(text);
        return newline == null ? text.replace("\r\n", "\n").replace('\r', '\n') : text;
    }

    /**
     * Whether a chunk's closing '\r' has to wait for the character after it.
     *
     * <p>The two universal modes hold it because the decoder they run through does; the {@code "\r\n"}
     * mode holds it because the line scan refuses to take a '\r' it cannot pair, which is the same answer
     * arrived at from the other side. The single-character modes and the default {@code "\n"} never need
     * to: a '\r' is text to them, and where it is cannot change what ends a line.
     */
    private boolean holdsReturn() {
        return universal() || "\r\n".equals(newline);
    }

    /** Fills in {@code seen_newlines} from the chunk, before {@code None} is allowed to rewrite it. */
    private void noteEndings(String text) {
        for (int at = 0; at < text.length(); at++) {
            char unit = text.charAt(at);
            if (unit == '\r') {
                if (at + 1 < text.length() && text.charAt(at + 1) == '\n') {
                    seenNewlines |= 4;
                    at++;
                } else {
                    seenNewlines |= 1;
                }
            } else if (unit == '\n') {
                seenNewlines |= 2;
            }
        }
    }

    /** {@code s.newlines}: the endings a universal mode has met, in the reference's fixed order. */
    private PyObject newlinesAnswer() {
        checkAttached();
        return switch (seenNewlines) {
            case 0 -> PyNone.INSTANCE;
            case 1 -> PyStr.of("\r");
            case 2 -> PyStr.of("\n");
            case 4 -> PyStr.of("\r\n");
            default -> {
                PyList found = PyList.empty();
                if ((seenNewlines & 1) != 0) {
                    found.add(PyStr.of("\r"));
                }
                if ((seenNewlines & 2) != 0) {
                    found.add(PyStr.of("\n"));
                }
                if ((seenNewlines & 4) != 0) {
                    found.add(PyStr.of("\r\n"));
                }
                yield PyTuple.of(found.getItems().toArray(new PyObject[0]));
            }
        };
    }

    /** {@code decoded_chars} and its cursor reset, which is what a consumed chunk leaves behind. */
    private void replacePending(String text) {
        pending = text;
        pendingUsed = 0;
    }

    /** {@code get_decoded_chars(n)}: the next {@code n} characters of the chunk, or all of what is left. */
    private String take(long wanted) {
        long available = characters(pending) - pendingUsed;
        int given = (int) (wanted < 0 || wanted > available ? available : wanted);
        String answer = cut(pending, pendingUsed, pendingUsed + given);
        pendingUsed += given;
        return answer;
    }

    /**
     * Where the line ends in the current chunk, counted as the reference counts it: up to and including.
     *
     * <p>Which endings count is what {@code readnl} says. The two universal modes take all three, and a
     * '\r' that is followed by a '\n' is the longer ending rather than two.
     */
    private int terminator(int from) {
        int start = pending.offsetByCodePoints(0, from);
        if ("\r\n".equals(newline)) {
            int at = pending.indexOf("\r\n", start);
            return at < 0 ? -1 : pending.codePointCount(0, at + 2);
        }
        if (newline != null && !newline.isEmpty()) {
            int at = pending.indexOf(newline.charAt(0), start);
            return at < 0 ? -1 : pending.codePointCount(0, at + 1);
        }
        for (int at = start; at < pending.length(); at++) {
            char unit = pending.charAt(at);
            if (unit == '\n') {
                return pending.codePointCount(0, at + 1);
            }
            if (unit == '\r') {
                boolean paired = at + 1 < pending.length() && pending.charAt(at + 1) == '\n';
                return pending.codePointCount(0, paired ? at + 2 : at + 1);
            }
        }
        return -1;
    }

    /** {@code buffer.read1(n)}, or {@code buffer.read(n)} under a buffer that has no {@code read1}. */
    private byte[] readOctets(long wanted) {
        String row = hasRead1 ? "read1" : "read";
        return octetsOf(askBuffer(row, new PyObject[] {PyInt.of(wanted)}), row);
    }

    /** {@code buffer.read()}: the rest of the store and of the descriptor under it. */
    private byte[] readAllOctets() {
        return octetsOf(askBuffer("read", new PyObject[0]), "read");
    }

    /**
     * The one answer a chunk can be built from: anything the buffer protocol exports.
     *
     * <p>{@code _textiowrapper_read_chunk} accepts a bytes-like answer and names the row it asked when
     * it gets anything else — a `None` or an `int` is a {@code TypeError}, not the {@code OSError} a
     * descriptor failure would raise.
     */
    private static byte[] octetsOf(PyObject answer, String row) {
        if (answer instanceof PyBytes octets) {
            return octets.getValue();
        }
        try {
            return PyFileIO.octetsToWrite(answer);
        } catch (PyRaise notBytes) {
            throw Slots.typeError(
                    "underlying %s() should have returned a bytes-like object, not '%s'",
                    row, answer.getType().name());
        }
    }

    /**
     * The incremental decoder's {@code decode(octets, atEnd)}, over the octets it is still holding.
     *
     * <p>The half character a chunk ends on is not an error and is not thrown away: it is kept for the
     * next chunk, where the octets that complete it arrive. How much "half" is depends on the codec — a
     * UTF-8 sequence's lead says how many of its continuations have arrived, UTF-16 holds an odd octet
     * and the high surrogate it would otherwise leave dangling, and the one-byte family holds nothing.
     * At the end of the descriptor there is no next chunk, so the tail goes to the handler instead —
     * which is why {@code b'caf\xc3'} reads as {@code 'caf\udcc3'} under the surrogate escape {@code
     * sys.stdin} is opened with.
     *
     * <p>The two marks are read once. {@code utf-8-sig} drops a UTF-8 BOM only from its first octets,
     * so the same three octets later in the stream are a character and not a mark; {@code utf-16}
     * decides its byte order from the first two octets, or reads little-endian when they are not a mark.
     */
    private String decode(byte[] octets, boolean atEnd) {
        if (codecInfo != null) {
            ensureIncrementalDecoder();
            if (incrementalDecoder != null) {
                // The decoder carries its own half character; there is nothing to hold here.
                carried = new byte[0];
                return decodeWithDecoder(octets, atEnd);
            }
        }
        byte[] input = octets;
        if (carried.length != 0) {
            input = Arrays.copyOf(carried, carried.length + octets.length);
            System.arraycopy(octets, 0, input, carried.length, octets.length);
        }
        carried = new byte[0];
        String name = codec.equals("utf_8_sig") ? "utf_8" : codec;
        if (codec.equals("utf_16") && atStart) {
            if (input.length < 2 && !atEnd) {
                carried = input;
                return "";
            }
            atStart = false;
            if (input.length >= 2) {
                int mark = ((input[1] & 0xff) << 8) | (input[0] & 0xff);
                if (mark == 0xFEFF) {
                    utf16Big = false;
                    input = Arrays.copyOfRange(input, 2, input.length);
                } else if (mark == 0xFFFE) {
                    utf16Big = true;
                    input = Arrays.copyOfRange(input, 2, input.length);
                }
            }
        } else if (codec.equals("utf_8_sig") && atStart) {
            int matched = 0;
            while (matched < input.length
                    && matched < 3
                    && (input[matched] & 0xff) == (UTF8_BOM[matched] & 0xff)) {
                matched++;
            }
            if (!atEnd && input.length < 3 && matched == input.length) {
                carried = input;
                return "";
            }
            atStart = false;
            if (matched == 3) {
                input = Arrays.copyOfRange(input, 3, input.length);
            }
        }
        if (codec.equals("utf_16")) {
            name = utf16Big ? "utf_16_be" : "utf_16_le";
        }
        int held = 0;
        if (!atEnd) {
            switch (codec) {
                case "utf_8", "utf_8_sig" -> held = unfinishedTail(input);
                case "utf_16" -> held = utf16Tail(input, utf16Big);
                case "utf_16_be" -> held = utf16Tail(input, true);
                case "utf_16_le" -> held = utf16Tail(input, false);
                default -> held = 0;
            }
        }
        if (held == 0) {
            return decodeBytes(input, name);
        }
        carried = Arrays.copyOfRange(input, input.length - held, input.length);
        return decodeBytes(Arrays.copyOfRange(input, 0, input.length - held), name);
    }

    /**
     * How many octets at the end of this run cannot be a character on their own.
     *
     * <p>The scan is the UTF-8 one: at most four octets, a continuation octet means the lead is further
     * back, and an ASCII octet ends the scan because whatever is before it is already whole. A lead that
     * cannot start a character — {@code 0xC0}, {@code 0xC1}, anything above {@code 0xF4} — reports
     * nothing held, because it is not an unfinished character but a broken one, and belongs to the
     * handler rather than to the next chunk.
     */
    private static int unfinishedTail(byte[] input) {
        for (int at = input.length - 1, seen = 1; at >= 0 && seen <= 4; at--, seen++) {
            int octet = input[at] & 0xff;
            if (octet < 0x80) {
                return 0;
            }
            if (octet < 0xC0) {
                continue;
            }
            int width = octet >= 0xF0 && octet <= 0xF4
                    ? 4
                    : octet >= 0xE0 && octet <= 0xEF ? 3 : octet >= 0xC2 && octet <= 0xDF ? 2 : 0;
            return seen < width ? seen : 0;
        }
        return 0;
    }

    /**
     * How many octets of a UTF-16 run belong to the next chunk: an odd trailing octet, and the unit before
     * it when that unit is a high surrogate, because the pair it starts is still incomplete.
     */
    private static int utf16Tail(byte[] input, boolean big) {
        int held = input.length % 2;
        int end = input.length - held;
        if (end >= 2) {
            int unit = big
                    ? ((input[end - 2] & 0xff) << 8) | (input[end - 1] & 0xff)
                    : ((input[end - 1] & 0xff) << 8) | (input[end - 2] & 0xff);
            if (unit >= 0xD800 && unit <= 0xDBFF) {
                held += 2;
            }
        }
        return held;
    }

    /** How CPython counts a string's length: in characters, not in the UTF-16 units Java stores. */
    private static int characters(String text) {
        return text.codePointCount(0, text.length());
    }

    private static String cut(String text, int from, int to) {
        int end = Math.max(from, to);
        return text.substring(text.offsetByCodePoints(0, from), text.offsetByCodePoints(0, end));
    }

    /**
     * {@code s.close()}: attached, then asked of the buffer whether there is anything left to close, then
     * the stream's own flush, then the buffer's.
     *
     * <p>Nothing here sets a flag of this stream's: a reading stream has no closedness of its own, and
     * after {@code s.detach()} the very first guard is the one that refuses. A writing stream keeps its
     * own flag because it has no layer under it to keep one for it.
     */
    private PyObject closeAnswer() {
        checkAttached();
        if (reading() && Slots.truth(Slots.getAttr(attached(), "closed"))) {
            return PyNone.INSTANCE;
        }
        if (detached) {
            // gh-142594: asking the buffer whether it is closed can itself detach this stream, and a
            // close with no buffer left must answer None rather than reach for one.
            return PyNone.INSTANCE;
        }
        if (!reading() && closed) {
            return PyNone.INSTANCE;
        }
        // The flush first — through this object's own row, so an instance-level `flush` counts — and the
        // buffer is closed whatever happened. A close failure is what the caller sees, with the flush
        // failure as its context.
        PyRaise flushFailure = null;
        try {
            flushSelf();
        } catch (PyRaise failure) {
            flushFailure = failure;
        }
        PyRaise closeFailure = null;
        if (buffer != null) {
            // A stream this runtime built for `sys` has no layer under it to close: its buffer is the
            // descriptor a row below would otherwise be asked to close, and there is none until the
            // program asks for `sys.stdout.buffer` itself. Closing it is the flush and the flag.
            try {
                askBuffer("close", new PyObject[0]);
            } catch (PyRaise failure) {
                closeFailure = failure;
            }
        }
        if (!reading()) {
            closed = true;
        }
        if (closeFailure != null) {
            if (flushFailure != null) {
                closeFailure.value().setContext(flushFailure.value());
            }
            throw closeFailure;
        }
        if (flushFailure != null) {
            throw flushFailure;
        }
        return PyNone.INSTANCE;
    }

    /** {@code s.detach()}: the flush first, and then the buffer is no longer this stream's to ask. */
    private PyObject detachAnswer() {
        // `_PyFile_Flush(self)` runs before `buffer_access_safe`, so a buffer the program has detached
        // below this stream is refused by the flush's own question rather than by this row's.
        flushSelf();
        checkAttached();
        if (!reading()) {
            // A writing stream has no buffer of its own in this runtime to hand over: see the deviation
            // note in PLAN-progress.md.
            throw Slots.unsupportedOperation("detach");
        }
        detached = true;
        return buffer;
    }

    /** {@code readable}, which is the buffer's answer and never this stream's direction. */
    private PyObject readableAnswer() {
        if (reading()) {
            return askBuffer("readable", new PyObject[0]);
        }
        checkGetter();
        return PyBool.FALSE;
    }

    private PyObject writableAnswer() {
        if (reading()) {
            return askBuffer("writable", new PyObject[0]);
        }
        checkGetter();
        return PyBool.TRUE;
    }

    /** {@code seekable}, which is asked of the buffer and answered False by the descriptor below it. */
    private PyObject seekableAnswer() {
        if (reading()) {
            return askBuffer("seekable", new PyObject[0]);
        }
        checkGetter();
        return PyBool.FALSE;
    }

    /** {@code isatty}, which is the descriptor's answer about the terminal it was opened from. */
    private PyObject isattyAnswer() {
        if (reading()) {
            return askBuffer("isatty", new PyObject[0]);
        }
        checkGetter();
        return PyBool.of(isTty());
    }

    private PyObject filenoAnswer() {
        if (reading()) {
            return askBuffer("fileno", new PyObject[0]);
        }
        checkGetter();
        return PyInt.of(fd);
    }

    /**
     * {@code tell}: the position of the text cursor as an opaque cookie.
     *
     * <p>The reference answers a cookie derived from the buffer's own position and the snapshot it
     * took when it last read a chunk. The snapshot is the octets that chunk handed the decoder; the
     * cookie is the position of the first of them plus the octets the characters the program has
     * taken cost. Replaying the chunk that way is what keeps universal newlines honest: a consumed
     * {@code '\r\n'} costs two octets though it is one character, and a cookie computed by encoding
     * the *unread* translated text would miss one octet per such ending — which is exactly the two
     * characters {@code test_univnewlines} measured on a CRLF file.
     *
     * <p>When no snapshot is held — before any read, and after {@code read()} ran the descriptor dry
     * — the reference answers the buffer's position itself, less whatever half character the decoder
     * is still holding.
     */
    private PyObject tellAnswer() {
        checkAttached();
        checkOpen();
        if (buffer == null || !seekableLayer) {
            throw Slots.unsupportedOperation("underlying stream is not seekable");
        }
        if (!telling) {
            throw Slots.osError("telling position disabled by next() call");
        }
        // `_io_TextIOWrapper_tell_impl` asks this object to flush before it reads the buffer's
        // position; a flush that detaches the stream is refused by the `buffer` access below.
        flushSelf();
        long position = Numbers.cLong(askBuffer("tell", new PyObject[0]));
        if (codecInfo != null && incrementalDecoder != null && snapshotBytes != null) {
            // Own the snapshot before the first decoder call: a reentrant seek may drop it.
            return decoderCookie(position, snapshotBytes, snapshotFlags, pendingUsed);
        }
        if (!chunkMapValid) {
            return PyInt.of(position - carried.length);
        }
        return PyInt.of(position - chunkInputLength + octetsBefore(pendingUsed));
    }

    /**
     * The opaque cookie a stateful decoder needs: a safe start point before the cursor, the decoder
     * flags there, and how many bytes and characters a {@code seek} must replay.
     *
     * <p>Transcribed from {@code _io_TextIOWrapper_tell_impl}. The first pass walks back by the
     * estimated octet count until the decoder holds nothing between chunks; the second feeds one
     * octet at a time to find the last safe point before the cursor. The decoder is left exactly as it
     * was found, because {@code tell} must not consume anything.
     */
    private PyObject decoderCookie(long position, byte[] input, int startFlags, int skipChars) {
        long startPos = position - input.length;
        int decFlags = startFlags;
        int charsToSkip = skipChars;
        PyObject savedState = decoderState();
        try {
            if (charsToSkip == 0) {
                return packCookie(new SeekCookie(startPos, decFlags, 0, 0, false));
            }
            long skipBytes = (long) (bytesPerChar * charsToSkip);
            long skipBack = 1;
            int charsDecoded;
            while (skipBytes > 0) {
                setDecoderState(decFlags, startPos);
                charsDecoded = characters(decodeSlice(input, 0, (int) skipBytes, false));
                if (charsDecoded <= charsToSkip) {
                    PyObject state = decoderState();
                    int held = stateBytes(state).length;
                    if (held == 0) {
                        decFlags = stateFlags(state);
                        charsToSkip -= charsDecoded;
                        break;
                    }
                    skipBytes -= held;
                    skipBack = 1;
                } else {
                    skipBytes -= skipBack;
                    skipBack *= 2;
                }
            }
            if (skipBytes <= 0) {
                skipBytes = 0;
                setDecoderState(decFlags, startPos);
            }
            startPos += skipBytes;
            if (charsToSkip == 0) {
                return packCookie(new SeekCookie(startPos, decFlags, 0, 0, false));
            }
            charsDecoded = 0;
            int at = (int) skipBytes;
            int bytesToFeed = 0;
            int needEof = 0;
            while (at < input.length) {
                charsDecoded += characters(decodeSlice(input, at, 1, false));
                bytesToFeed++;
                PyObject state = decoderState();
                int held = stateBytes(state).length;
                if (held == 0 && charsDecoded <= charsToSkip) {
                    startPos += bytesToFeed;
                    charsToSkip -= charsDecoded;
                    decFlags = stateFlags(state);
                    bytesToFeed = 0;
                    charsDecoded = 0;
                }
                if (charsDecoded >= charsToSkip) {
                    break;
                }
                at++;
            }
            if (at == input.length) {
                charsDecoded += characters(decodeWithDecoder(EMPTY_OCTETS, true));
                needEof = 1;
                if (charsDecoded < charsToSkip) {
                    throw Slots.osError("can't reconstruct logical file position");
                }
            }
            return packCookie(new SeekCookie(
                    startPos, decFlags, bytesToFeed, charsToSkip, needEof != 0));
        } finally {
            Slots.call(
                    Slots.getAttr(incrementalDecoder, "setstate"),
                    new PyObject[] {savedState},
                    null);
        }
    }

    /** A slice of the snapshot handed to the decoder, copied so the wrapper cannot observe the array. */
    private String decodeSlice(byte[] input, int offset, int length, boolean atEnd) {
        return decodeWithDecoder(
                Arrays.copyOfRange(input, offset, offset + length), atEnd);
    }

    /** {@code textiowrapper_build_cookie}: the five fields as one unsigned little-endian integer. */
    private static PyObject packCookie(SeekCookie cookie) {
        byte[] buffer = new byte[21];
        putLittle(buffer, 0, cookie.startPos(), 8);
        putLittle(buffer, 8, cookie.decFlags(), 4);
        putLittle(buffer, 12, cookie.bytesToFeed(), 4);
        putLittle(buffer, 16, cookie.charsToSkip(), 4);
        buffer[20] = (byte) (cookie.needEof() ? 1 : 0);
        // BigInteger reads its array big-endian; the cookie is little-endian.
        byte[] bigEndian = new byte[buffer.length];
        for (int i = 0; i < buffer.length; i++) {
            bigEndian[i] = buffer[buffer.length - 1 - i];
        }
        return PyInt.of(new BigInteger(1, bigEndian));
    }

    /** {@code textiowrapper_parse_cookie}; any small integer is a cookie whose tail fields are zero. */
    private static SeekCookie unpackCookie(PyInt value) {
        byte[] raw = value.getValue().toByteArray();
        byte[] buffer = new byte[21];
        byte fill = value.getValue().signum() < 0 ? (byte) 0xFF : 0;
        for (int i = 0; i < buffer.length; i++) {
            int from = raw.length - 1 - i;
            buffer[i] = from >= 0 ? raw[from] : fill;
        }
        return new SeekCookie(
                littleLong(buffer, 0, 8),
                (int) littleLong(buffer, 8, 4),
                (int) littleLong(buffer, 12, 4),
                (int) littleLong(buffer, 16, 4),
                buffer[20] != 0);
    }

    private static void putLittle(byte[] target, int offset, long value, int length) {
        for (int i = 0; i < length; i++) {
            target[offset + i] = (byte) (value >>> (8 * i));
        }
    }

    private static long littleLong(byte[] source, int offset, int length) {
        long value = 0;
        for (int i = 0; i < length; i++) {
            value |= (source[offset + i] & 0xFFL) << (8 * i);
        }
        return value;
    }

    /**
     * How many octets of the last chunk's snapshot the first {@code count} decoded characters cost.
     *
     * <p>The walk is character by character over the chunk's own text, with the same two newline
     * rules {@code settle} applied: a {@code '\r'} that begins a {@code '\r\n'} in a translating
     * universal mode is one character worth two octets, and the {@code '\r'} a previous chunk left
     * behind costs nothing here because its octet belongs to that chunk.
     */
    private long octetsBefore(int count) {
        String text = chunkMapText;
        boolean translate = newline == null;
        int characters = 0;
        long octets = 0;
        int i = 0;
        while (i < text.length() && characters < count) {
            int codePoint = text.codePointAt(i);
            int units = Character.charCount(codePoint);
            long width = i == 0 && chunkMapSkipFirst ? 0 : octetWidth(codePoint);
            if (translate && codePoint == '\r') {
                if (i + units < text.length() && text.codePointAt(i + units) == '\n') {
                    width += octetWidth('\n');
                    i += units + 1;
                } else {
                    i += units;
                }
            } else {
                i += units;
            }
            octets += width;
            characters++;
        }
        return octets;
    }

    /** The octets one decoded character cost under this stream's codec. */
    private int octetWidth(int codePoint) {
        return switch (codec) {
            case "ascii", "latin_1", "cp1252", "cp1251", "cp437", "iso8859_7", "iso8859_15" -> 1;
            case "utf_8", "utf_8_sig" -> codePoint < 0x80 ? 1
                    : codePoint < 0x800 ? 2 : codePoint < 0x10000 ? 3 : 4;
            case "utf_16", "utf_16_le", "utf_16_be" -> codePoint < 0x10000 ? 2 : 4;
            case "utf_32", "utf_32_le", "utf_32_be" -> 4;
            default -> codecInfo != null
                    ? Encoder.registered(
                                    codecInfo, new String(Character.toChars(codePoint)), encoding, errors)
                            .getValue()
                            .length
                    : Encoder.width(decoderEncoder(), codePoint, errors);
        };
    }

    /** The encoder that matches the decoder, so a cookie counts the octets the decoder consumed. */
    private String decoderEncoder() {
        return switch (codec) {
            case "utf_8_sig" -> "utf_8";
            case "utf_16" -> utf16Big ? "utf_16_be" : "utf_16_le";
            default -> codec;
        };
    }

    /**
     * {@code seek}: the four combinations {@link #SEEK_DOC} lists, with the reference's two refusals for
     * the rest.
     *
     * <p>The whence is checked before the cookie is converted, which is why {@code seek('x', 3)} complains
     * about the whence rather than about the string. A seek resets the decoder: the decoded chunk belongs
     * to the position left behind, and the next read must start from the new one. The answer is the new
     * position, reached the same way {@code tell} reaches it.
     */
    private PyObject seekAnswer(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("TextIOWrapper.seek()", kwNames);
        Arguments.between("seek", args, kwNames, 1, 2);
        // clinic converts the whence before the body runs, so a closed or unseekable stream still
        // refuses a non-integer whence with the converter's sentence rather than its own.
        int whence = args.length > 1 ? Numbers.cInteger(args[1]) : 0;
        checkAttached();
        checkOpen();
        if (buffer == null || !seekableLayer) {
            throw Slots.unsupportedOperation("underlying stream is not seekable");
        }
        if (whence < 0 || whence > 2) {
            throw Slots.valueError("invalid whence (%d, should be 0, 1 or 2)", whence);
        }
        if (!(args[0] instanceof PyInt cookieValue)) {
            throw Slots.typeError("an integer is required");
        }
        SeekCookie parsed = unpackCookie(cookieValue);
        boolean stateful = parsed.decFlags() != 0
                || parsed.bytesToFeed() != 0
                || parsed.charsToSkip() != 0
                || parsed.needEof();
        if (whence != 0 && (stateful || parsed.startPos() != 0)) {
            // A stateful decoder's cookie can never compare equal to zero.
            throw Slots.unsupportedOperation(
                    whence == 1
                            ? "can't do nonzero cur-relative seeks"
                            : "can't do nonzero end-relative seeks");
        }
        if (stateful) {
            return seekDecoderCookie(parsed);
        }
        long cookie = parsed.startPos();
        // `_io_TextIOWrapper_seek_impl` flushes this object first (`_PyFile_Flush`), so the bytes the
        // text layer still holds reach the buffer before the position below moves — and a flush that
        // detaches the stream leaves the guard below to refuse.
        flushSelf();
        askBuffer(
                "seek",
                whence == 0
                        ? new PyObject[] {PyInt.of(cookie), PyInt.of(0)}
                        : new PyObject[] {PyInt.of(0), PyInt.of(whence)});
        replacePending("");
        chunkMapValid = false;
        resetDecoder();
        hasDecoded = false;
        // A markful encoder writes its mark only while it sits at the start, and a seek is what moves it
        // back there — `_textiowrapper_fix_encoder_state` answers from the buffer's new position.
        fixEncoderState();
        // `_textiowrapper_seek` re-arms the telling position, which is what lets `tell` answer again.
        telling = seekableLayer;
        return tellAnswer();
    }

    /**
     * {@code seek} to a stateful decoder's cookie: go back to the safe start point, restore the
     * decoder, replay the octets it covers, and skip the characters the cursor had taken.
     *
     * <p>Transcribed from the tuple branch of {@code _io_TextIOWrapper_seek_impl}; the cookie is
     * {@code (start_pos, dec_flags, bytes_to_feed, chars_to_skip, need_eof)}.
     */
    private PyObject seekDecoderCookie(SeekCookie cookie) {
        long startPos = cookie.startPos();
        int decFlags = cookie.decFlags();
        int bytesToFeed = cookie.bytesToFeed();
        int charsToSkip = cookie.charsToSkip();
        boolean needEof = cookie.needEof();
        flushSelf();
        askBuffer("seek", new PyObject[] {PyInt.of(startPos), PyInt.of(0)});
        replacePending("");
        chunkMapValid = false;
        hasDecoded = false;
        setDecoderState(decFlags, startPos);
        if (charsToSkip != 0) {
            byte[] input = octetsOf(
                    askBuffer("read", new PyObject[] {PyInt.of(bytesToFeed)}), "read");
            snapshotBytes = input;
            snapshotFlags = decFlags;
            String decoded = decodeWithDecoder(input, needEof);
            replacePending(decoded);
            if (characters(decoded) < charsToSkip) {
                throw Slots.osError("can't restore logical file position");
            }
            pendingUsed = charsToSkip;
        } else {
            snapshotBytes = EMPTY_OCTETS;
            snapshotFlags = decFlags;
        }
        fixEncoderState();
        telling = seekableLayer;
        return packCookie(cookie);
    }

    private static final Members METHODS = Members.of(TYPE)
            .addOne("write", (self, text) -> ((PyStream) self).write(text))
            // The row is _IOBase's: it asks the derived `closed` attribute, and each line through the
            // `write` attribute, so either of the two may be a name the program filed itself.
            .add("writelines", (self, args, kwNames) -> {
                Arguments.exactlyOne("_IOBase.writelines()", args, kwNames);
                PyStream stream = (PyStream) self;
                stream.checkVirtual();
                PyIterator lines = Slots.iterator(args[0]);
                PyObject write = Slots.getAttr(self, "write");
                PyObject line;
                while ((line = lines.nextOrNull()) != null) {
                    Slots.call(write, new PyObject[] {line}, null);
                }
                return PyNone.INSTANCE;
            })
            .add("read", (self, args, kwNames) -> {
                Arguments.noKeywords("TextIOWrapper.read()", kwNames);
                Arguments.atMost("read", args, kwNames, 1);
                return ((PyStream) self)
                        .read(args.length == 0 ? -1 : Numbers.optionalSize(args[0], -1));
            })
            .add("readline", (self, args, kwNames) -> {
                Arguments.noKeywords("TextIOWrapper.readline()", kwNames);
                Arguments.atMost("readline", args, kwNames, 1);
                return PyStr.of(
                        ((PyStream) self)
                                .readlineText(args.length == 0 ? -1 : Numbers.size(args[0])));
            })
            .add("readlines", (self, args, kwNames) -> {
                Arguments.noKeywords("_IOBase.readlines()", kwNames);
                Arguments.atMost("readlines", args, kwNames, 1);
                return ((PyStream) self)
                        .readlines(args.length == 0 ? -1 : Numbers.optionalSize(args[0], -1));
            })
            .add("seek", SEEK_DOC, (self, args, kwNames) -> ((PyStream) self).seekAnswer(args, kwNames))
            .addNoArgument("tell", TELL_DOC, self -> ((PyStream) self).tellAnswer())
            .add("truncate", (self, args, kwNames) -> {
                Arguments.noKeywords("TextIOWrapper.truncate()", kwNames);
                Arguments.atMost("truncate", args, kwNames, 1);
                PyStream stream = (PyStream) self;
                // The position is passed on unconverted, because it only ever reaches a stream that can
                // truncate. What runs first is the flush this row does before asking the buffer.
                stream.checkAttached();
                stream.flushSelf();
                if (!stream.reading()) {
                    throw Slots.unsupportedOperation("truncate");
                }
                return stream.askBuffer(
                        "truncate", new PyObject[] {args.length == 0 ? PyNone.INSTANCE : args[0]});
            })
            .addNoArgument("flush", self -> {
                PyStream stream = (PyStream) self;
                stream.checkAttached();
                stream.checkOpen();
                // The text layer's own bytes go out first, whichever direction the stream reports: a
                // `w+` stream reads and writes, and a flush must still not leave them behind.
                stream.flushPendingOctets();
                if (stream.reading()) {
                    stream.askBuffer("flush", new PyObject[0]);
                } else {
                    stream.flush();
                }
                return PyNone.INSTANCE;
            })
            .addNoArgument("close", self -> ((PyStream) self).closeAnswer())
            .addNoArgument("detach", self -> ((PyStream) self).detachAnswer())
            .addNoArgument("isatty", self -> ((PyStream) self).isattyAnswer())
            .addNoArgument("writable", self -> ((PyStream) self).writableAnswer())
            .addNoArgument("readable", self -> ((PyStream) self).readableAnswer())
            .addNoArgument("seekable", self -> ((PyStream) self).seekableAnswer())
            .addNoArgument("fileno", self -> ((PyStream) self).filenoAnswer())
            .add(
                    "reconfigure",
                    RECONFIGURE_DOC,
                    (self, args, kwNames) -> ((PyStream) self).reconfigure(args, kwNames))
            .add("_checkClosed", (self, args, kwNames) -> {
                Arguments.none("_IOBase._checkClosed()", args, kwNames);
                ((PyStream) self).checkVirtual();
                return PyNone.INSTANCE;
            })
            .add(
                    "_checkReadable",
                    (self, args, kwNames) ->
                            ((PyStream) self)
                                    .checked(
                                            "_checkReadable",
                                            "not readable",
                                            args,
                                            kwNames,
                                            () -> ((PyStream) self).readableAnswer()))
            .add(
                    "_checkSeekable",
                    (self, args, kwNames) ->
                            ((PyStream) self)
                                    .checked(
                                            "_checkSeekable",
                                            "not seekable",
                                            args,
                                            kwNames,
                                            () -> ((PyStream) self).seekableAnswer()))
            .add(
                    "_checkWritable",
                    (self, args, kwNames) ->
                            ((PyStream) self)
                                    .checked(
                                            "_checkWritable",
                                            "not writable",
                                            args,
                                            kwNames,
                                            () -> ((PyStream) self).writableAnswer()))
            // `_io` files this row as `_PyIOBase_cannot_pickle` on all three classes, so no stream of the
            // three looks picklable — and it names the class the row was reached through, which is not the
            // `object.__getstate__` that a stream with no row of its own falls back to.
            .add("__getstate__", (self, args, kwNames) -> {
                Arguments.none("TextIOWrapper.__getstate__()", args, kwNames);
                throw Slots.typeError("cannot pickle 'TextIOWrapper' instances");
            });

    private boolean isTty() {
        // Java reports one console for the process; CPython asks each descriptor. Which descriptor is
        // attached to a terminal is M4's problem, along with the REPL that would notice.
        return System.console() != null;
    }

    /** {@code iter(sys.stdin)}: this stream is its own cursor, and a closed one is not iterable. */
    @Override
    public PyObject iterator() {
        // The guard is `_IOBase`'s, so it asks this stream's own `closed` attribute rather than the
        // descriptor under it — which is what makes a detached buffer refuse the iteration.
        checkVirtual();
        return this;
    }

    /**
     * {@code next(sys.stdin)}: the next line, and the end of the iteration at the end of the descriptor.
     *
     * <p>The reference clears its telling position here, which is what makes {@code tell()} refuse with
     * {@code telling position disabled by next() call} on a seekable stream afterwards. There is no
     * position to disable on this one, since the position questions all refuse already.
     */
    @Override
    public PyObject nextOrNull() {
        // `_textiowrapper_next` clears the telling position before the line and arms it again at the
        // end of the file, which is why `tell` refuses only between the first line and the last.
        boolean seekable = seekableLayer;
        if (seekable) {
            telling = false;
        }
        String line = readlineText(-1);
        if (line.isEmpty()) {
            if (seekable) {
                telling = true;
            }
            return null;
        }
        return PyStr.of(line);
    }

    @Override
    public PyObject getAttr(String attribute) {
        // `_io` answers every row through `_PyType_Lookup`, so a class written over `TextIOWrapper`
        // shadows a method of the type; the switch below is the data descriptors, which win over any
        // name a subclass writes, and the two methods it answers itself are asked of the type first.
        if (getType() instanceof PyClass && (attribute.equals("__enter__") || attribute.equals("__exit__"))) {
            PyObject member = Specials.lookUp(getType(), attribute);
            if (member != null) {
                return Descriptors.get(member, this, getType());
            }
        }
        return switch (attribute) {
            // The five rows that ask only of the stream itself, whatever the layer below it says.
            // `encoding` is a `T_OBJECT` member, so it answers whatever the field holds — `None` after an
            // `__init__` that got as far as clearing it, the old spelling when the failure came earlier.
            case "encoding" -> encoding == null ? PyNone.INSTANCE : PyStr.of(encoding);
            case "errors" -> {
                checkInitialized();
                yield errors == null ? PyNone.INSTANCE : PyStr.of(errors);
            }
            case "line_buffering" -> PyBool.of(lineBuffered);
            case "write_through" -> PyBool.of(writeThrough);
            case "_finalizing" -> PyBool.of(finalizing);
            case "name" -> {
                if (buffer != null) {
                    // `buffer_getattr` asks `buffer_access_safe` rather than `CHECK_INITIALIZED`, so a
                    // half-built stream still answers with the name of the buffer it has.
                    yield Slots.getAttr(attached(), "name");
                }
                checkInitialized();
                yield PyStr.of(name);
            }
            case "closed" -> closedValue();
            case "buffer" -> {
                if (buffer != null) {
                    yield attached();
                }
                if (!initialized) {
                    // `buffer_access_safe` refuses the missing layer by the init flag before it ever
                    // considers it detached.
                    checkInitialized();
                }
                if (writableLayer || out != null) {
                    // The reference's std streams and `open(..., 'w')` rest on a binary layer; this
                    // runtime has no writer class under the text one, so the layer is built on first
                    // read, over the same descriptor and without owning it. It is a `FileIO` where the
                    // reference reports a `BufferedWriter`; the deviation is named in PLAN-progress.md.
                    buffer = new PyFileIO(name, Fds.outputStream(fd), fd, false);
                    yield buffer;
                }
                yield Members.find(this, attribute);
            }
            // The reference works this out as it reads, which is why the answer is the set of endings the
            // chunks have actually carried rather than anything the opening mode predicts: a stream that
            // has read nothing answers None even in a universal mode.
            case "newlines" -> newlinesAnswer();
            case "_CHUNK_SIZE" -> {
                checkAttached();
                yield PyInt.of(chunkSize);
            }
            case "__enter__" -> new PyNativeFunction("__enter__", (args, kwNames) -> {
                Arguments.none("_IOBase.__enter__()", args, kwNames);
                checkVirtual();
                return this;
            });
            // The reference's exit row takes the exception it is handed and pays no attention to it,
            // arity included: `s.__exit__()` closes the stream as surely as `with` does.
            case "__exit__" -> new PyNativeFunction("__exit__", (args, kwNames) -> closeAnswer());
            case "__doc__" -> PyNone.INSTANCE;
            case "__dict__" -> dictionary;
            default -> {
                // The names the switch above answers are the rows _io files as data descriptors, and those
                // are asked before the dictionary; everything else — mode, and any name a program wrote —
                // comes out of the dictionary before the type is asked.
                PyObject held = dictionary.get(PyStr.interned(attribute));
                if (held != null) {
                    yield held;
                }
                if (getType() instanceof PyClass) {
                    PyObject member = Specials.lookUp(getType(), attribute);
                    if (member != null) {
                        yield Descriptors.get(member, this, getType());
                    }
                }
                yield Members.find(this, attribute);
            }
        };
    }

    @Override
    PyDict attributeStore() {
        return dictionary;
    }

    /**
     * The identity hash CPython gives every stream object, which {@code dict} keys and {@code
     * subprocess._communicate}'s file-object table rely on.
     *
     * <p>{@link PyIOStream} already answers this for the binary layer; the text layer is the one {@code
     * TextIOWrapper} objects reach, and without the override the default would call it unhashable.
     */
    @Override
    public long hash() {
        return System.identityHashCode(this);
    }

    /**
     * {@code s.name = value} for a stream, which is the generic write after the refused names have had
     * their say.
     *
     * <p>The two sentences are the two kinds of row {@code _io} files: {@code name}, {@code closed},
     * {@code errors} and {@code newlines} are getsets whose write half is a null pointer, and {@code
     * encoding}, {@code line_buffering} and {@code write_through} are fields marked {@code Py_READONLY}.
     * A delete reaches the same row with nothing handed over and is refused in the same words. {@code
     * _CHUNK_SIZE} is a getset that does have a setter, and it converts the value as {@code
     * PyNumber_AsSsize_t} with a {@code ValueError} to overflow with, then refuses a count that is not
     * strictly positive; it is the field of the stream rather than of its type, so it is stored apart
     * from the dictionary and a write reaches it even after the stream has closed. {@code mode} is none
     * of these, and so lands in the dictionary like any name of the program's own. The dictionary itself
     * is the one name {@code _IOBase} files, and it can only be read.
     */
    @Override
    public PyObject setAttr(String attribute, PyObject value) {
        writeRefused(attribute);
        if (attribute.equals("_CHUNK_SIZE")) {
            // CHECK_ATTACHED_INT comes before the conversion, so a detached stream refuses an uncountable
            // value with the attachment sentence rather than with the TypeError of the conversion.
            checkAttached();
            long size = Numbers.count(value);
            if (size <= 0) {
                throw Slots.valueError("a strictly positive integer is required");
            }
            chunkSize = size;
            return PyNone.INSTANCE;
        }
        if (attribute.equals("_finalizing")) {
            // A `T_BOOL` member: `PyMember_SetOne` refuses anything that is not a bool, in its own words,
            // rather than counting it the way `bool(value)` would.
            if (!(value instanceof PyBool flag)) {
                throw Slots.typeError("attribute value type must be bool");
            }
            finalizing = flag == PyBool.TRUE;
            return PyNone.INSTANCE;
        }
        GenericAttributes.write(this, attribute, value);
        return PyNone.INSTANCE;
    }

    @Override
    public PyObject delAttr(String attribute) {
        writeRefused(attribute);
        if (attribute.equals("_CHUNK_SIZE")) {
            // The row has a setter and no deleter, which is a third refusal of the three kinds of row.
            throw Slots.attributeError(
                    "attribute '_CHUNK_SIZE' of '_io.TextIOWrapper' objects cannot be deleted");
        }
        if (attribute.equals("_finalizing")) {
            // A `T_BOOL` field's deleter, which is `structmember.c`'s sentence and not the row's.
            throw Slots.typeError("can't delete numeric/char attribute");
        }
        GenericAttributes.delete(this, attribute);
        return PyNone.INSTANCE;
    }

    private void writeRefused(String attribute) {
        if (attribute.equals("__dict__")) {
            // The row is filed by _io._IOBase, the type that gives the stream its dictionary, and names
            // that type rather than the stream's own.
            throw Slots.attributeError(
                    "attribute '__dict__' of '_io._IOBase' objects is not writable");
        }
        if (NOT_WRITABLE.contains(attribute)) {
            throw Slots.attributeError(
                    "attribute '%s' of '_io.TextIOWrapper' objects is not writable", attribute);
        }
        if (READ_ONLY.contains(attribute)) {
            throw Slots.attributeError("readonly attribute");
        }
    }

    @Override
    public String repr() {
        // `_apple_support` writes `class SystemLog(TextIOWrapper)` with an `__repr__` of its own, and the
        // reference's `slot_tp_repr` reaches it because the heap type's `tp_repr` looks the name up in the
        // class before the value's own `textio_repr` runs. The value here is one Java object whatever the
        // class, so the class has to be asked first.
        return SubclassValue.repr(this, this::baseRepr);
    }

    private String baseRepr() {
        // `textio.c` opens its repr with `CHECK_INITIALIZED`, so a stream an `__init__` left half-built
        // refuses before it reads a name or an encoding.
        checkInitialized();
        PyObject name;
        try {
            name = Slots.getAttr(this, "name");
        } catch (PyRaise refused) {
            // The name is read through the buffer, and only the two sentences that mean there is no name
            // to read are cleared: the ValueError of a stream whose buffer has gone, and the AttributeError
            // of the layer below that lost the entry its constructor filed. A mode that refuses is not
            // cleared, and neither is any other name.
            if (!isUnnamed(refused)) {
                throw refused;
            }
            name = null;
        }
        // The mode is read as an attribute too, which is why rewriting the dictionary entry rewrites this
        // line, and why deleting it loses the field altogether.
        PyObject mode = dictionary.get(PyStr.interned("mode"));
        // `textio.c` prints `Py_TYPE(self)->tp_name`, which is the filed name for the built-in type and
        // the bare class name for a heap type a program wrote.
        String typeName = getType() instanceof PyClass ? getType().name() : getType().filedName();
        return "<" + typeName
                + (name == null ? "" : " name=" + Slots.repr(name))
                + (mode == null ? "" : " mode=" + Slots.repr(mode))
                + " encoding="
                + (encoding == null ? "None" : Slots.repr(PyStr.of(encoding)))
                + ">";
    }

    /** Whether a refusal of the repr's name question is one of the two that only say there is no name. */
    private static boolean isUnnamed(PyRaise refused) {
        PyType kind = refused.value().getType();
        return kind == ExceptionTypes.VALUE_ERROR || kind == ExceptionTypes.ATTRIBUTE_ERROR;
    }
}
