package org.python.core;

/**
 * Type objects.
 *
 * A type is an instance of a metatype, carries a name, is callable as a constructor, and answers for
 * the members its values inherit: {@link #mro()} is the order both a member lookup and {@code
 * isinstance} walk, and a class built by the class system ({@link PyClass}) computes it with CPython's
 * C3 merge instead of using the single-parent chain a built-in type declares — except for {@code
 * ExceptionGroup}, the one built-in over two bases, whose order comes from that same merge. Every class
 * the class system builds is an instance of {@code type} unless a metaclass was named for it, in which
 * case {@link #classMember} reads its members through that metatype first — the protocol {@link TypeDict}
 * exists to answer.
 *
 * The built-in types are {@code static final} fields rather than a registry, so that a slot
 * implementation can compare against its type by identity — which is what CPython does, and what
 * makes {@code isinstance(x, int)} on a {@code PyInt} a pointer test.
 */
public class PyType extends PyObject {

    /**
     * The three {@code tp_flags} bits a pattern match reads.
     *
     * <p>The numbers are this runtime's own; what is CPython's is which type declares which bit.
     * {@link #SEQUENCE} belongs to {@code list}, {@code tuple} and {@code range} — and to none of
     * {@code str}, {@code bytes}, {@code set} or a class Python wrote, however well one of those answers
     * {@code __getitem__} and {@code __len__}. {@link #MAPPING} belongs to {@code dict} and to
     * {@code frame}. {@link #MATCH_SELF} belongs to the built-ins that have no {@code __match_args__} of
     * their own and answer a class pattern's single positional by handing back the subject: {@code list},
     * {@code tuple}, {@code str}, {@code bytes}, {@code set}, {@code frozenset}, {@code dict}, {@code
     * int} and {@code float}. A written class declares none of the three, which is why a mapping pattern
     * refuses a class that writes {@code get} and {@code case Plain(x)} refuses a class that writes no
     * {@code __match_args__}.
     */
    static final int SEQUENCE = 1 << 0;
    static final int MAPPING = 1 << 1;
    static final int MATCH_SELF = 1 << 2;

    /**
     * Every type this runtime has made, in the order each was declared.
     *
     * <p>{@code X.__subclasses__()} reads it for the classes whose bases name {@code X}. CPython keeps a
     * list of them on each type and prunes it as a class dies; a class here is never collected, so one list
     * for the whole runtime answers the same question without the bookkeeping. It is declared above the
     * built-in types because they are what first fills it: {@code OBJECT} is constructed before anything
     * else in this class runs.
     */
    private static final java.util.List<PyType> MADE =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /**
     * The root of every class's inheritance chain, and the only type with no parent.
     *
     * It is declared before {@link #TYPE} because the two complete each other: {@code object} is an
     * instance of {@code type} and {@code type} is a subclass of {@code object}, and the second of
     * those is what makes {@code isinstance(x, object)} answer for every value.
     *
     * <p>{@code object_doc} ({@code Objects/typeobject.c:7993}) is the one sentence here welded to the
     * shortest table there is: {@code object()} takes nothing, so the table is the two brackets and the
     * read of {@code __text_signature__} is nothing but them.
     */
    public static final PyType OBJECT =
            new PyType("object", null)
                    .documented(
                            "object()\n"
                                    + "--\n"
                                    + "\n"
                                    + "The base class of the class hierarchy.\n\nWhen called, it accepts no"
                                    + " arguments and returns a new featureless\ninstance that has no instance"
                                    + " attributes and cannot be given any.\n");

    public static final PyType TYPE =
            new PyType("type", OBJECT)
                    .documented(
                            "type(object) -> the object's type\n"
                                    + "type(name, bases, dict, **kwds) -> a new type");

    static {
        // Every type is an instance of `type`, including `type` itself and `object`.
        OBJECT.type = TYPE;
        TYPE.type = TYPE;
    }

    /**
     * The two sentences CPython's {@code long_doc} and {@code bool_doc} write for the number and its
     * two values.
     *
     * <p>Each is a plain string in the type's own dictionary, and each says what the constructor accepts
     * before it says anything else — but only one of the two is read as a table. {@code long_doc} opens with
     * two usage recipes, {@code int([x]) -> integer} and {@code int(x, base=10) -> integer}, and a recipe is
     * not a table: {@code find_signature} reaches the bracket after the name and {@code skip_signature} then
     * looks for the rule under it, which a recipe never writes, so {@code int.__text_signature__} is
     * {@code None} and {@code int.__doc__} is the whole text. {@code bool_doc}
     * ({@code Objects/boolobject.c:112}) writes its rule by hand — {@code bool(object=False, /)}, then the
     * brackets-dashes-blank-line rule, then the sentence — and so {@code bool} is one of the books here
     * whose table is read apart from its sentence; {@code memoryview}, whose type this runtime now builds,
     * is another.
     *
     * <p>The integer's is transcribed exactly, including its last line: 3.14.8 breaks "integer literal"
     * across a newline and loses the {@code l}, and the dictionary holds that text, so a program that prints
     * {@code int.__doc__} reads the broken word here too. The bool's is the one type sentence here that says
     * a class cannot be inherited from, and {@code bool} files no {@code __init__} and no {@code __hash__} of
     * its own to go with it.
     */
    private static final String INT_DOC =
            "int([x]) -> integer\n"
                    + "int(x, base=10) -> integer\n"
                    + "\n"
                    + "Convert a number or string to an integer, or return 0 if no arguments\n"
                    + "are given.  If x is a number, return x.__int__().  For floating-point\n"
                    + "numbers, this truncates towards zero.\n"
                    + "\n"
                    + "If x is not a number or if base is given, then x must be a string,\n"
                    + "bytes, or bytearray instance representing an integer literal in the\n"
                    + "given base.  The literal can be preceded by '+' or '-' and be surrounded\n"
                    + "by whitespace.  The base defaults to 10.  Valid bases are 0 and 2-36.\n"
                    + "Base 0 means to interpret the base from the string as an integer\n"
                    + "iteral.\n"
                    + ">>> int('0b100', base=0)\n"
                    + "4";

    /** {@code bool_doc}'s table and sentence, the first of the six builtins that write their own. */
    private static final String BOOL_DOC =
            "bool(object=False, /)\n"
                    + "--\n"
                    + "\n"
                    + "Returns True when the argument is true, False otherwise.\n"
                    + "The builtins True and False are the only two instances of the class bool.\n"
                    + "The class bool is a subclass of the class int, and cannot be subclassed.";

    /**
     * The two halves {@code float_new__doc__} ({@code Objects/clinic/floatobject.c.h:209}) writes.
     *
     * <p>The name is a little off: what {@code PyFloat_Type} files as its {@code tp_doc} is not
     * {@code float_doc} but the constructor's own clinic text, whose {@code float(x=0, /)} line the type
     * reads as its {@code __text_signature__}. The sentence is shorter than {@code int}'s for a reason:
     * {@code float}'s constructor takes no base, so there is no literal grammar to describe, and it names
     * the two kinds it accepts rather than the number it returns.
     */
    private static final String FLOAT_DOC =
            "float(x=0, /)\n"
                    + "--\n"
                    + "\n"
                    + "Convert a string or number to a floating-point number, if possible.";

    /**
     * The three sentences the three singleton types file with an empty argument table welded in front.
     *
     * <p>{@code NoneType()} is the whole of the table: a type with one value has nothing to take. The rule
     * under it is what lets {@code type_get_text_signature} answer {@code '()'} while {@code __doc__} keeps
     * only the sentence — the same two knives that cut the eleven constructor tables of slice 68, reaching
     * three more types, and the reason these three sentences are one line long with nothing at the end.
     */
    private static final String NONE_DOC =
            "NoneType()\n" + "--\n" + "\n" + "The type of the None singleton.";

    /** {@code NotImplementedType}'s own sentence, welded the same way. */
    private static final String NOT_IMPLEMENTED_DOC =
            "NotImplementedType()\n" + "--\n" + "\n" + "The type of the NotImplemented singleton.";

    /**
     * {@code ellipsis}'s own sentence — the one of the three whose table is cut under a name the type does
     * not answer at {@code __name__}.
     *
     * <p>The cutter looks for the last component of {@code tp_name} and that is {@code ellipsis}, while the
     * creator's refusal for an excess argument names the C struct instead and says {@code EllipsisType takes
     * no arguments}. One text, two names, and neither read borrows the other's.
     */
    private static final String ELLIPSIS_DOC =
            "ellipsis()\n" + "--\n" + "\n" + "The type of the Ellipsis singleton.";

    public static final PyType NONE = builtin("NoneType").documented(NONE_DOC);
    public static final PyType NOTIMP =
            builtin("NotImplementedType").documented(NOT_IMPLEMENTED_DOC);
    public static final PyType ELLIPSIS = builtin("ellipsis").documented(ELLIPSIS_DOC);
    public static final PyType INT = builtin("int").flagged(MATCH_SELF).documented(INT_DOC);
    /**
     * {@code bool} is a subtype of {@code int}, not merely compatible with it:
     * {@code isinstance(True, int)} is true, and that is what lets {@code sum([True, 1])} and
     * {@code {True: 1, 1: 2}} behave as ints that print as {@code True}.
     */
    public static final PyType BOOL = subclass("bool", INT).documented(BOOL_DOC);

    /**
     * {@code annotationlib.Format}, the four ways an annotate function may be asked to report.
     *
     * <p>It is an {@code IntEnum} in the reference — an int subclass whose members keep a name beside
     * their number — so it is an int subclass here too, and {@code Format.VALUE == 1} and every int
     * operation on a member answer the way the reference's do. The class-name header reads
     * {@code enum} rather than {@code class} because that is the word the reference's metaclass writes.
     */
    public static final PyType FORMAT = subclass("Format", INT)
            .inModule("annotationlib")
            .enumeration();

    /** {@code annotationlib.ForwardRef}, the unresolved-name value of the {@code FORWARDREF} format. */
    public static final PyType FORWARD_REF = builtin("ForwardRef").inModule("annotationlib");
    public static final PyType FLOAT = builtin("float").flagged(MATCH_SELF).documented(FLOAT_DOC);

    /**
     * The two halves {@code complex_new__doc__} ({@code Objects/clinic/complexobject.c.h:93}) writes.
     *
     * <p>{@code tp_doc} holds the whole internal text, argument table and all, and {@code type} cuts the
     * table out before answering either name — the dictionary's {@code __doc__} and {@code complex.__doc__}
     * are both the sentence left behind. The four lines are the constructor's four shapes, in the order the
     * clinic's paragraph puts them, and unlike {@link #FLOAT_DOC} this one runs to a paragraph because the
     * two halves of {@code complex(real, imag)} need naming separately. It is also one of the five tables of
     * the sixteen that name no positional-only marker, so {@code complex(real=0, imag=0)} lets both names be
     * written as keywords.
     */
    private static final String COMPLEX_DOC =
            "complex(real=0, imag=0)\n"
                    + "--\n"
                    + "\n"
                    + "Create a complex number from a string or numbers.\n"
                    + "\n"
                    + "If a string is given, parse it as a complex number.\n"
                    + "If a single number is given, convert it to a complex number.\n"
                    + "If the 'real' or 'imag' arguments are given, create a complex number\n"
                    + "with the specified real and imaginary components.";

    public static final PyType COMPLEX = builtin("complex").documented(COMPLEX_DOC);

    /**
     * The two sentences CPython's {@code unicode_doc} and {@code bytes_doc} write for these types.
     *
     * <p>Each is a plain string in the type's own dictionary, which is what puts it in front of the
     * inherited {@code object.__doc__} and makes {@code bytes.__doc__} answer for {@code bytes} while a
     * class under it answers {@code None}. Both list the constructor's shapes before they say anything
     * about behaviour, because both are read first by {@code help()} and by the interactive echo.
     */
    private static final String STR_DOC =
            "str(object='') -> str\nstr(bytes_or_buffer[, encoding[, errors]]) -> str\n\nCreate a new"
                    + " string object from the given object. If encoding or\nerrors is specified, then the"
                    + " object must expose a data buffer\nthat will be decoded using the given encoding and"
                    + " error handler.\nOtherwise, returns the result of object.__str__() (if defined)\nor"
                    + " repr(object).\nencoding defaults to 'utf-8'.\nerrors defaults to 'strict'.";

    private static final String BYTES_DOC =
            "bytes(iterable_of_ints) -> bytes\nbytes(string, encoding[, errors]) -> bytes\nbytes"
                    + "(bytes_or_buffer) -> immutable copy of bytes_or_buffer\nbytes(int) -> bytes object"
                    + " of size given by the parameter initialized with null bytes\nbytes() -> empty bytes"
                    + " object\n\nConstruct an immutable array of bytes from:\n  - an iterable yielding"
                    + " integers in range(256)\n  - a text string encoded using the specified encoding\n "
                    + " - any object implementing the buffer API.\n  - an integer";

    /**
     * The two texts CPython files as {@code list___init____doc__} and {@code tuple_new__doc__}.
     *
     * <p>Neither type writes its own {@code tp_doc}: {@code PyList_Type} files the clinic text of
     * {@code list.__init__} ({@code Objects/clinic/listobject.c.h:398}) and {@code PyTuple_Type} that of
     * {@code tuple.__new__} ({@code Objects/clinic/tupleobject.c.h:75}), so the constructor's table is what
     * the type reads as its own {@code __text_signature__} — {@code (iterable=(), /)} for both, though the
     * two sentences disagree about what that one argument does. Neither names a constructor the way
     * {@link #STR_DOC} does: a list and a tuple say what they <em>are</em> — mutable, immutable — and then
     * the one rule about the argument, which is that it has to be an iterable. Each is the reason
     * {@code list.__doc__} and {@code tuple.__doc__} are not the {@code None} a value type with nothing to
     * say about itself answers.
     */
    private static final String LIST_DOC =
            "list(iterable=(), /)\n"
                    + "--\n"
                    + "\n"
                    + "Built-in mutable sequence.\n"
                    + "\n"
                    + "If no argument is given, the constructor creates a new empty list.\n"
                    + "The argument must be an iterable if specified.";

    private static final String TUPLE_DOC =
            "tuple(iterable=(), /)\n"
                    + "--\n"
                    + "\n"
                    + "Built-in immutable sequence.\n"
                    + "\n"
                    + "If no argument is given, the constructor returns an empty tuple.\n"
                    + "If iterable is specified the tuple is initialized from iterable's items.\n"
                    + "\n"
                    + "If the argument is a tuple, the return value is the same object.";

    /**
     * The sentence CPython's {@code dictionary_doc} writes for {@code dict}.
     *
     * <p>The one type sentence here that reads as a constructor's manual rather than as a description:
     * five lines, each naming one way the class is called, and the last of them an example. {@code
     * list.__doc__} and {@code tuple.__doc__} say what those types are; this says what {@code dict(...)}
     * does with what it is handed, which is why it is the longest of the four.
     */
    private static final String DICT_DOC =
            "dict() -> new empty dictionary\n"
                    + "dict(mapping) -> new dictionary initialized from a mapping object's\n"
                    + "    (key, value) pairs\n"
                    + "dict(iterable) -> new dictionary initialized as if via:\n"
                    + "    d = {}\n"
                    + "    for k, v in iterable:\n"
                    + "        d[k] = v\n"
                    + "dict(**kwargs) -> new dictionary initialized with the name=value pairs\n"
                    + "    in the keyword argument list.  For example:  dict(one=1, two=2)";

    public static final PyType STR = builtin("str").flagged(MATCH_SELF).documented(STR_DOC);
    public static final PyType BYTES = builtin("bytes").flagged(MATCH_SELF).documented(BYTES_DOC);

    /** The mutable octet run's own sentence, which CPython keeps in {@code bytearrayobject.c}. */
    static final String BYTEARRAY_DOC =
            "bytearray(iterable_of_ints) -> bytearray\nbytearray(string, encoding[, errors]) ->"
                    + " bytearray\nbytearray(bytes_or_buffer) -> mutable copy of bytes_or_buffer\n"
                    + "bytearray(int) -> bytes array of size given by the parameter initialized with null"
                    + " bytes\nbytearray() -> empty bytes array\n\nConstruct a mutable bytearray object"
                    + " from:\n  - an iterable yielding integers in range(256)\n  - a text string encoded"
                    + " using the specified encoding\n  - a bytes or a buffer object\n  - any object"
                    + " implementing the buffer API.\n  - an integer";

    public static final PyType BYTEARRAY =
            builtin("bytearray").flagged(MATCH_SELF).documented(BYTEARRAY_DOC);

    /**
     * {@code array.array}, which files itself under the module it is only reachable from.
     *
     * <p>The type is not a builtin name: {@code array} alone is a module, and the class is spelled
     * {@code array.array}. That is why its {@code __module__} is {@code array} while the sentence here
     * is the one {@code arraymodule.c} gives the type.
     */
    public static final PyType ARRAY =
            builtin("array")
                    .documented(ArrayDocs.TYPE_DOC)
                    .filedUnder("array.array")
                    .flagged(SEQUENCE);

    /** {@code type(iter(array.array('i')))}, which can be pickled but offers no length estimate. */
    static final PyType ARRAY_ITERATOR =
            builtin("arrayiterator").withoutNew().filedUnder("array.arrayiterator");

    /**
     * {@code memoryview}'s own sentence, which CPython keeps beside {@code memoryview_new} in
     * {@code Objects/memoryobject.c}.
     *
     * <p>The one argument is called {@code object} and may be spelled either way: {@code
     * memoryview(b"ab")} and {@code memoryview(object=b"ab")} are the same call. The text is one of the
     * seventeen here that are read apart from their table, so {@code memoryview.__text_signature__} is
     * {@code (object)} and {@code memoryview.__doc__} is the sentence below the rule.
     */
    static final String MEMORYVIEW_DOC =
            "(object)\n--\n\nCreate a new memoryview object which references the given object.";

    public static final PyType MEMORYVIEW =
            builtin("memoryview").documented(MEMORYVIEW_DOC).flagged(SEQUENCE);

    /**
     * {@code mmap.mmap}: a window onto a file's octets, reachable only through the {@code mmap} module.
     *
     * <p>Like {@code array.array} the name is dotted — the module is {@code mmap} and the class is
     * {@code mmap.mmap} — so the sentence is filed here and the class is spelled under the module.
     */
    public static final PyType MMAP =
            builtin("mmap").documented(MmapDocs.TYPE_DOC).filedUnder("mmap.mmap");

    /**
     * {@code type(iter(memoryview(b"ab")))}: the cursor {@code memory_iter} hands out.
     *
     * <p>{@code Objects/memoryobject.c} declares it beside the view it walks and files no method table on
     * it: {@code __iter__} and {@code __next__} are the two slots, and the type carries no docstring of
     * its own, so {@code memory_iterator.__doc__} is {@code None} where every other cursor here has a
     * sentence. The struct holds the view, the length the view had when the walk started and the index
     * reached so far; every step reads through the view's own stride, which is why walking a reversed
     * slice reports its elements backwards and walking a writable view sees later writes.
     */
    static final PyType MEMORY_ITERATOR = builtin("memory_iterator").withoutNew();

    public static final PyType TUPLE =
            builtin("tuple").flagged(SEQUENCE | MATCH_SELF).documented(TUPLE_DOC);
    public static final PyType LIST =
            builtin("list").flagged(SEQUENCE | MATCH_SELF).documented(LIST_DOC);
    /**
     * The two texts {@code set_doc} ({@code Objects/setobject.c:2602}) and {@code frozenset_doc} ({@code :2694})
     * write for the pair of unique values.
     *
     * <p>Each is one line once the table and the rule in front of it are cut away, and they are the only two
     * type sentences here that promise nothing about order: a set's order is an artefact of the table it is
     * stored in, which is why everything a program can check about one is a count, a membership or a content
     * comparison and never a position. Both are written by hand in the same file as the type rather than by
     * clinic, and both weld the same table — {@code set(iterable=(), /)} and
     * {@code frozenset(iterable=(), /)} — which is what {@code __text_signature__} answers.
     */
    private static final String SET_DOC =
            "set(iterable=(), /)\n--\n\nBuild an unordered collection of unique elements.";

    private static final String FROZENSET_DOC =
            "frozenset(iterable=(), /)\n"
                    + "--\n"
                    + "\n"
                    + "Build an immutable unordered collection of unique elements.";

    public static final PyType DICT =
            builtin("dict").flagged(MAPPING | MATCH_SELF).documented(DICT_DOC);
    public static final PyType SET =
            builtin("set").flagged(MATCH_SELF).documented(SET_DOC);
    public static final PyType FROZENSET =
            builtin("frozenset").flagged(MATCH_SELF).documented(FROZENSET_DOC);
    /**
     * The three windows a dict opens onto itself, which are not names in {@code builtins}.
     *
     * <p>{@code type({}.keys())} is the only way Python reaches them: CPython writes {@code
     * PyDictKeys_Type}, {@code PyDictValues_Type} and {@code PyDictItems_Type} (all three in {@code
     * Objects/dictobject.c}) with a dotless {@code tp_name} and registers none in the builtins table, so
     * each reads {@code builtins} as its module by the same rule that gives {@code mappingproxy} its name.
     * None of the three has a {@code tp_new}, and only the first and the last fill {@code tp_richcompare} —
     * which is what decides that two of them file the six comparison rows and a trailing {@code None} for
     * {@code __hash__} while {@code dict_values} files neither.
     */
    static final PyType DICT_KEYS = builtin("dict_keys").withoutNew();

    static final PyType DICT_VALUES = builtin("dict_values").withoutNew();
    static final PyType DICT_ITEMS = builtin("dict_items").withoutNew();
    /**
     * The one sentence CPython's {@code slice_doc} writes for the slicing type (Objects/sliceobject.c:340).
     *
     * <p>It is the only {@code tp_doc} here that lists two constructor shapes on their own lines and then
     * says nothing about behaviour, and it carries no argument table: the text opens with {@code slice(stop)},
     * which the signature rule reads as a table only to give up on when no {@code --} follows the closing
     * bracket. So the whole thing is the sentence, and {@code slice.__text_signature__} is {@code None}.
     */
    private static final String SLICE_DOC =
            "slice(stop)\nslice(start, stop[, step])\n\nCreate a slice object.\n\nThis is used for"
                    + " extended slicing (e.g. a[0:10:2]).";

    public static final PyType SLICE = builtin("slice").documented(SLICE_DOC);

    /**
     * {@code string.templatelib.Template}: what a t-string literal evaluates to (PEP 750).
     *
     * <p>It is filed under its dotted name because that is how the module is read: the type's
     * {@code __module__} is {@code 'string.templatelib'} and its {@code __qualname__} is
     * {@code 'Template'}, while the bare name a message would otherwise use is only the last half.
     */
    public static final PyType TEMPLATE = builtin("Template")
            .filedUnder("string.templatelib.Template")
            .documented("Template object");

    /** One substitution of a t-string, holding the value and the source's expression, conversion and spec. */
    public static final PyType INTERPOLATION = builtin("Interpolation")
            .filedUnder("string.templatelib.Interpolation")
            .documented("Interpolation object");

    /** The cursor {@code iter(template)} answers with, which no Python code can construct. */
    static final PyType TEMPLATE_ITERATOR = builtin("TemplateIter")
            .filedUnder("string.templatelib.TemplateIter")
            .documented("Template iterator object")
            .withoutNew();

    /**
     * {@code code_doc}: the eighteen-field constructor table welded in front of the ten words.
     *
     * <p>The clinic files {@code code_new}'s argument list as the {@code tp_doc} of the type it constructs,
     * and this is the one sentence here whose table runs to four lines and names two fields with a default of
     * their own — {@code freevars=()} and {@code cellvars=()} — while the sixteen names before them must all
     * arrive. Two knives read the text apart: {@code code.__doc__} is the ten words below the rule and
     * {@code code.__text_signature__} is the four lines above it, which is what a help page and an editor's
     * call tip each ask for.
     */
    private static final String CODE_DOC =
            "(argcount, posonlyargcount, kwonlyargcount, nlocals, stacksize,\n"
                    + "     flags, codestring, constants, names, varnames, filename, name,\n"
                    + "     qualname, firstlineno, linetable, exceptiontable, freevars=(),\n"
                    + "     cellvars=(), /)\n"
                    + "--\n"
                    + "\n"
                    + "Create a code object.  Not for the faint of heart.";

    public static final PyType CODE = builtin("code").documented(CODE_DOC);
    /**
     * {@code sys.exc_info()[2]} and {@code e.__traceback__}.
     *
     * <p>Named here because a traceback is a value Python reads attributes off, and because CPython's
     * {@code PyTraceBack_Type} is a type in {@code builtins} like any other — its values are instances of
     * it and nothing else.
     */
    public static final PyType TRACEBACK = builtin("traceback");
    /** One activation of one code object, as Python sees it through {@code tb_frame} and {@code f_back}. */
    public static final PyType FRAME = builtin("frame").flagged(MAPPING);
    /**
     * What {@code frame.f_locals} is on a frame whose names live in slots.
     *
     * <p>The reference has answered with a {@code FrameLocalsProxy} since 3.13: a mapping that reads and
     * writes the frame's fast locals rather than copying them, which is what lets a suspended generator
     * be steered by writing {@code g.gi_frame.f_locals['.0']}. It is flagged as a mapping for the same
     * reason {@link #FRAME} is — {@code dict(proxy)} reads {@code keys()} and then the items.
     */
    public static final PyType FRAME_LOCALS =
            builtin("FrameLocalsProxy").flagged(MAPPING);
    public static final PyType FUNCTION = builtin("function");
    public static final PyType BUILTIN_FUNCTION =
            builtin("builtin_function_or_method").withoutNew();
    public static final PyType METHOD = builtin("method");
    /** What {@code str.upper} is: a method reached through its type rather than through a value. */
    public static final PyType METHOD_DESCRIPTOR = builtin("method_descriptor").withoutNew();
    /** What {@code sys.version_info.major} is: a field of a value, reached the same way. */
    public static final PyType MEMBER_DESCRIPTOR = builtin("member_descriptor").withoutNew();
    /** What {@code type.__call__} is: a slot of a built-in type, reached the same way. */
    static final PyType WRAPPER_DESCRIPTOR = builtin("wrapper_descriptor").withoutNew();
    /** What {@code type.__prepare__} is before a class reads it: a class method of a built-in type. */
    static final PyType CLASS_METHOD_DESCRIPTOR =
            builtin("classmethod_descriptor").withoutNew();
    /** What {@code BaseException.args} is: a pair of C functions reached as an attribute. */
    static final PyType GETSET_DESCRIPTOR = builtin("getset_descriptor").withoutNew();
    /**
     * What {@code int.__dict__} is: the read-only window a type's dictionary opens onto itself.
     *
     * <p>Named here because the window is a value Python reads members off, and because its own class is
     * one of the types this file declares a table for — {@code mappingproxy} is not in {@code builtins},
     * which is what CPython's {@code static PyTypeObject mappingproxy_type} with no {@code tp_name} dot
     * gives it.
     */
    public static final PyType MAPPING_PROXY =
            builtin("mappingproxy").documented("Read-only proxy of a mapping.");
    /** What {@code Plain.__call__} is: a built-in slot already bound to a value. */
    static final PyType METHOD_WRAPPER = builtin("method-wrapper").withoutNew();
    /**
     * The two sentences {@code staticmethod_doc} and {@code classmethod_doc} write for the wrappers.
     *
     * <p>Each opens with the three lines clinic would have generated for it — name, one argument marked
     * positional-only, rule under it — but no clinic wrote these: {@code funcobject.c} hand-writes the table
     * above the prose, and that is the whole reason {@code staticmethod.__text_signature__} answers {@code
     * (function, /)} where a type whose sentence this file transcribes without one answers {@code None}.
     * {@code _PyType_DocWithoutSignature} cuts the three away on the way into {@code __doc__}, so what a
     * program reads is the prose the docs teach with, and the row the dictionary files is that same text
     * rather than a member over a field, as {@code property} files its. The two end by pointing at each
     * other — {@code staticmethod} at {@code classmethod}, {@code classmethod} at {@code staticmethod} —
     * which is how a person reading {@code help()} finds the one they meant.
     */
    private static final String CELL_DOC =
            "Create a new cell object.\n"
                    + "\n"
                    + "  contents\n"
                    + "    the contents of the cell. If not specified, the cell will be empty,\n"
                    + "    and further attempts to access its cell_contents attribute will\n"
                    + "    raise a ValueError.";

    private static final String STATICMETHOD_DOC =
            "staticmethod(function, /)\n"
                    + "--\n"
                    + "\n"
                    + "Convert a function to be a static method.\n\n"
                    + "A static method does not receive an implicit first argument.\n"
                    + "To declare a static method, use this idiom:\n\n     class C:\n"
                    + "         @staticmethod\n         def f(arg1, arg2, argN):\n"
                    + "             ...\n\n"
                    + "It can be called either on the class (e.g. C.f()) or on an instance\n"
                    + "(e.g. C().f()). Both the class and the instance are ignored, and\n"
                    + "neither is passed implicitly as the first argument to the method.\n\n"
                    + "Static methods in Python are similar to those found in Java or C++.\n"
                    + "For a more advanced concept, see the classmethod builtin.";

    private static final String CLASSMETHOD_DOC =
            "classmethod(function, /)\n"
                    + "--\n"
                    + "\n"
                    + "Convert a function to be a class method.\n\n"
                    + "A class method receives the class as implicit first argument,\n"
                    + "just like an instance method receives the instance.\n"
                    + "To declare a class method, use this idiom:\n\n  class C:\n"
                    + "      @classmethod\n      def f(cls, arg1, arg2, argN):\n          ...\n\n"
                    + "It can be called either on the class (e.g. C.f()) or on an instance\n"
                    + "(e.g. C().f()).  The instance is ignored except for its class.\n"
                    + "If a class method is called for a derived class, the derived class\n"
                    + "object is passed as the implied first argument.\n\n"
                    + "Class methods are different than C++ or Java static methods.\n"
                    + "If you want those, see the staticmethod builtin.";

    /**
     * The three members that are nothing but the descriptor protocol, each its own type.
     *
     * <p>{@code property}'s sentence is not written beside its {@code PyTypeObject}, the way the two wrappers
     * above write theirs: it is {@code property_init}'s clinic text, whose first three lines are the argument
     * table and the rule under it, and here it is stored whole — the 805 characters the source holds, of
     * which {@code _PyType_DocWithoutSignature} cuts 55 off the front before anything reads them. That is why
     * the value a program reads is the 750 below the table, why {@code __text_signature__} is the 43 bracket
     * characters with the name cut off too, and why the row named {@code __doc__} in the dictionary is a
     * member over the property's own field, with nothing to do with the class's.
     */
    private static final String PROPERTY_DOC =
            "property(fget=None, fset=None, fdel=None, doc=None)\n"
                    + "--\n"
                    + "\n"
                    + "Property attribute.\n"
                    + "\n"
                    + "  fget\n"
                    + "    function to be used for getting an attribute value\n"
                    + "  fset\n"
                    + "    function to be used for setting an attribute value\n"
                    + "  fdel\n"
                    + "    function to be used for del'ing an attribute\n"
                    + "  doc\n"
                    + "    docstring\n"
                    + "\n"
                    + "Typical use is to define a managed attribute x:\n"
                    + "\n"
                    + "class C(object):\n"
                    + "    def getx(self): return self._x\n"
                    + "    def setx(self, value): self._x = value\n"
                    + "    def delx(self): del self._x\n"
                    + "    x = property(getx, setx, delx, \"I'm the 'x' property.\")\n"
                    + "\n"
                    + "Decorators make defining new properties or modifying existing ones easy:\n"
                    + "\n"
                    + "class C(object):\n"
                    + "    @property\n"
                    + "    def x(self):\n"
                    + "        \"I am the 'x' property.\"\n"
                    + "        return self._x\n"
                    + "    @x.setter\n"
                    + "    def x(self, value):\n"
                    + "        self._x = value\n"
                    + "    @x.deleter\n"
                    + "    def x(self):\n"
                    + "        del self._x";

    public static final PyType PROPERTY = builtin("property").documented(PROPERTY_DOC);
    public static final PyType CLASS_METHOD =
            builtin("classmethod").documented(CLASSMETHOD_DOC);
    public static final PyType STATIC_METHOD =
            builtin("staticmethod").documented(STATICMETHOD_DOC);
    /**
     * The module type's own sentence, {@code module___init___impl}'s clinic text without its table.
     *
     * <p>{@code type(sys).__dict__['__doc__']} holds it as a plain string, and an uninitialized module
     * answers its {@code __doc__} from there rather than from {@code object}'s.
     */
    private static final String MODULE_DOC =
            "Create a module object.\n"
                    + "\n"
                    + "The name must be a string; the optional doc argument can have any type.";

    public static final PyType MODULE = builtin("module").documented(MODULE_DOC);
    public static final PyType CELL = builtin("cell").documented(CELL_DOC);
    public static final PyType ITERATOR = builtin("iterator");

    /**
     * CPython's {@code PySeqIter_Type}: the old-protocol cursor, whose printed name is also
     * {@code iterator} but whose methods are its own.
     */
    public static final PyType SEQ_ITERATOR = builtin("iterator");

    /** CPython's {@code PyCallIter_Type}: what {@code iter(callable, sentinel)} builds. */
    public static final PyType CALLABLE_ITERATOR = builtin("callable_iterator");
    /**
     * What {@code list[int]} is: the one value of a parameterized built-in type this runtime makes.
     *
     * <p>It is filed under {@code types} rather than {@code builtins}, which is what CPython's
     * {@code GaObject} with its {@code tp_name = "types.GenericAlias"} gives it: Python reads the last
     * half as {@code __name__} and the first as {@code __module__}, while a message about the value
     * quotes the name in full. Nothing here gives a program a route to the type itself — {@code types} is
     * not imported yet — so the only way to see it is the way the subscripting built-in types answer.
     */
    public static final PyType GENERIC_ALIAS =
            builtin("GenericAlias").filedUnder("types.GenericAlias");

    /**
     * The two classes the import system hands a program as values: the spec a finder answers with and
     * the loader that reads a file.
     *
     * <p>They are filed under the frozen modules that define them, because that is the name the
     * reference's {@code repr} and {@code __module__} show — {@code <class
     * '_frozen_importlib.ModuleSpec'>} — and a script that prints the type of a loader is asking
     * exactly that question.
     */
    public static final PyType MODULE_SPEC =
            builtin("ModuleSpec").filedUnder("_frozen_importlib.ModuleSpec");

    public static final PyType SOURCE_FILE_LOADER =
            builtin("SourceFileLoader")
                    .filedUnder("_frozen_importlib_external.SourceFileLoader");

    /** The loader {@code importlib.machinery} names but this runtime does not read extensions with. */
    public static final PyType EXTENSION_FILE_LOADER =
            builtin("ExtensionFileLoader")
                    .filedUnder("_frozen_importlib_external.ExtensionFileLoader");

    /** The loader for a {@code .pyc} beside its source: named, not implemented. */
    public static final PyType SOURCELESS_FILE_LOADER =
            builtin("SourcelessFileLoader")
                    .filedUnder("_frozen_importlib_external.SourcelessFileLoader");

    /** The macOS wrapper loader {@code importlib.machinery} exports: named, not implemented. */
    public static final PyType APPLE_FRAMEWORK_LOADER =
            builtin("AppleFrameworkLoader")
                    .filedUnder("_frozen_importlib_external.AppleFrameworkLoader");

    /** The finder {@code FileFinder}, which turns a directory into specs. */
    public static final PyType FILE_FINDER =
            builtin("FileFinder").filedUnder("_frozen_importlib_external.FileFinder");

    /** The loader a namespace package gets so that {@code __loader__} is not None. */
    public static final PyType NAMESPACE_LOADER =
            builtin("NamespaceLoader").filedUnder("_frozen_importlib_external.NamespaceLoader");

    /** The list a namespace package's {@code __path__} is: shared with its spec. */
    public static final PyType NAMESPACE_PATH =
            builtin("_NamespacePath")
                    .filedUnder("_frozen_importlib_external._NamespacePath")
                    .withoutNew();

    /** The frozen importer, named in {@code importlib.machinery} though this runtime files nothing frozen. */
    public static final PyType FROZEN_IMPORTER =
            builtin("FrozenImporter").filedUnder("_frozen_importlib.FrozenImporter");

    /** The Windows registry finder, which is a class on every platform in 3.14 and never searched here. */
    public static final PyType WINDOWS_REGISTRY_FINDER =
            builtin("WindowsRegistryFinder")
                    .filedUnder("_frozen_importlib_external.WindowsRegistryFinder");

    /** The reader of a zip archive on {@code sys.path}; this runtime refuses at its constructor. */
    public static final PyType ZIP_IMPORTER =
            builtin("zipimporter").filedUnder("zipimport.zipimporter");

    /** The five sentences {@code _io} writes above its five classes, transcribed from the reference. */

    private static final String IOBASE_DOC =
            "The abstract base class for all I/O classes.\n\nThis class provides dummy "
                    + "implementations for many methods that\nderived classes can override selectively; the "
                    + "default implementations\nrepresent a file that cannot be read, written or "
                    + "seeked.\n\nEven though IOBase does not declare read, readinto, or write because\ntheir "
                    + "signatures will vary, implementations and clients should\nconsider those methods part of "
                    + "the interface. Also, implementations\nmay raise UnsupportedOperation when operations "
                    + "they do not support are\ncalled.\n\nThe basic type used for binary data read from or "
                    + "written to a file is\nbytes. Other bytes-like objects are accepted as method arguments "
                    + "too.\nIn some cases (such as readinto), a writable object is required. Text\nI/O classes "
                    + "work with str data.\n\nNote that calling any method (except additional calls to "
                    + "close(),\nwhich are ignored) on a closed stream should raise a ValueError.\n\nIOBase "
                    + "(and its subclasses) support the iterator protocol, meaning\nthat an IOBase object can "
                    + "be iterated over yielding the lines in a\nstream.\n\nIOBase also supports the "
                    + ":keyword:`with` statement. In this example,\nfp is closed after the suite of the with "
                    + "statement is complete:\n\nwith open('spam.txt', 'r') as fp:\n    fp.write('Spam and "
                    + "eggs!')\n";

    private static final String BUFFERED_IOBASE_DOC =
            "Base class for buffered IO objects.\n\nThe main difference with RawIOBase is that the "
                    + "read() method\nsupports omitting the size argument, and does not have a "
                    + "default\nimplementation that defers to readinto().\n\nIn addition, read(), readinto() "
                    + "and write() may raise\nBlockingIOError if the underlying raw stream is in "
                    + "non-blocking\nmode and not ready; unlike their raw counterparts, they will never\nreturn "
                    + "None.\n\nA typical implementation should not inherit from a RawIOBase\nimplementation, "
                    + "but wrap one.\n";

    private static final String RAW_IOBASE_DOC =
            "Base class for raw binary I/O.";

    /**
     * What {@code _TextIOBase.__doc__} is, and with it the half of {@code help(sys.stdin)} that names the
     * layer the wrapper sits on.
     *
     * <p>The sentence is the reason the class exists in the chain at all: it files no iteration, no
     * {@code _check} row and no close, only the four rows whose signatures differ between a text stream
     * and a binary one and the three fields a binary stream cannot answer. It is why there is no
     * {@code readinto} above {@link #BUFFERED_IO_BASE}, which the last line says out loud.
     */
    private static final String TEXT_IOBASE_DOC =
            "Base class for text I/O.\n"
                    + "\n"
                    + "This class provides a character and line based interface to stream\n"
                    + "I/O. There is no readinto method because Python's character strings\n"
                    + "are immutable.\n";

    /**
     * What {@code TextIOWrapper.__doc__} is — the only one of the six {@code _io} sentences a program reads
     * through a class it cannot name, since {@code type(sys.stdin)} is the wrapper.
     */
    static final String TEXTIOWRAPPER_DOC =
            "Character and line based layer over a BufferedIOBase object, buffer.\n"
                    + "\n"
                    + "encoding gives the name of the encoding that the stream will be\n"
                    + "decoded or encoded with. It defaults to locale.getencoding().\n"
                    + "\n"
                    + "errors determines the strictness of encoding and decoding (see\n"
                    + "help(codecs.Codec) or the documentation for codecs.register) and\n"
                    + "defaults to \"strict\".\n"
                    + "\n"
                    + "newline controls how line endings are handled. It can be None, '',\n"
                    + "'\\n', '\\r', and '\\r\\n'.  It works as follows:\n"
                    + "\n"
                    + "* On input, if newline is None, universal newlines mode is\n"
                    + "  enabled. Lines in the input can end in '\\n', '\\r', or '\\r\\n', and\n"
                    + "  these are translated into '\\n' before being returned to the\n"
                    + "  caller. If it is '', universal newline mode is enabled, but line\n"
                    + "  endings are returned to the caller untranslated. If it has any of\n"
                    + "  the other legal values, input lines are only terminated by the given\n"
                    + "  string, and the line ending is returned to the caller untranslated.\n"
                    + "\n"
                    + "* On output, if newline is None, any '\\n' characters written are\n"
                    + "  translated to the system default line separator, os.linesep. If\n"
                    + "  newline is '' or '\\n', no translation takes place. If newline is any\n"
                    + "  of the other legal values, any '\\n' characters written are translated\n"
                    + "  to the given string.\n"
                    + "\n"
                    + "If line_buffering is True, a call to flush is implied when a call to\n"
                    + "write contains a newline character.";

    private static final String BUFFERED_READER_DOC =
            "Create a new buffered reader using the given readable raw IO object.";

    private static final String BUFFERED_WRITER_DOC =
            "Create a new buffered writer using the given writable raw IO object.";

    private static final String BUFFERED_RANDOM_DOC =
            "Create a new buffered random reader/writer using the given readable and writable raw IO object.";

    private static final String FILE_IO_DOC =
            "Open a file.\n\nThe mode can be 'r' (default), 'w', 'x' or 'a' for reading,\nwriting, "
                    + "exclusive creation or appending.  The file will be created\nif it doesn't exist when "
                    + "opened for writing or appending; it will be\ntruncated when opened for writing.  A "
                    + "FileExistsError will be raised\nif it already exists when opened for creating.  Opening "
                    + "a file for\ncreating implies writing so this mode behaves in a similar way to\n'w'.  Add "
                    + "a '+' to the mode to allow simultaneous reading and\nwriting.\n\nA custom opener can be "
                    + "used by passing a callable as *opener*.\nThe underlying file descriptor for the file "
                    + "object is then obtained\nby calling opener with (*name*, *flags*).  *opener* must "
                    + "return\nan open file descriptor (passing os.open as *opener* results in\nfunctionality "
                    + "similar to passing None).";

    /**
     * The five {@code _io} classes a stream is built out of, and the two of them {@code sys.stdin} rests on.
     *
     * <p>{@code _io} is one abstract class per layer of its own: {@code _IOBase} holds what every stream
     * answers — the closed flag, the direction questions, the two iterations and the four {@code _check}
     * rows — {@code _TextIOBase} holds the four rows whose signature a text stream cannot share with a
     * binary one, and {@code _BufferedIOBase} and {@code _RawIOBase} are the markers between the base and
     * the concrete readers. They are declared here rather than beside {@link PyStream#TYPE} because all six
     * sit in one chain, and a chain cannot be initialised from its ends in either order.
     */
    public static final PyType IO_BASE =
            declare("_IOBase", OBJECT).filedUnder("_io._IOBase").documented(IOBASE_DOC);

    /** The marker between {@link #IO_BASE} and the streams of characters. */
    public static final PyType TEXT_IO_BASE =
            declare("_TextIOBase", IO_BASE)
                    .filedUnder("_io._TextIOBase")
                    .documented(TEXT_IOBASE_DOC);

    /** The marker between {@link #IO_BASE} and the readers of octets. */
    public static final PyType BUFFERED_IO_BASE =
            declare("_BufferedIOBase", IO_BASE)
                    .filedUnder("_io._BufferedIOBase")
                    .documented(BUFFERED_IOBASE_DOC);

    /** The marker between {@link #IO_BASE} and the descriptors. */
    public static final PyType RAW_IO_BASE =
            declare("_RawIOBase", IO_BASE)
                    .filedUnder("_io._RawIOBase")
                    .documented(RAW_IOBASE_DOC);

    /** {@code type(sys.stdin.buffer)}: the octet store that sits over {@link #FILE_IO}. */
    public static final PyType BUFFERED_READER =
            declare("BufferedReader", BUFFERED_IO_BASE)
                    .filedUnder("_io.BufferedReader")
                    .documented(BUFFERED_READER_DOC);

    /** {@code type(open(name, 'wb'))}: the same store over a descriptor opened the other way round. */
    public static final PyType BUFFERED_WRITER =
            declare("BufferedWriter", BUFFERED_IO_BASE)
                    .filedUnder("_io.BufferedWriter")
                    .documented(BUFFERED_WRITER_DOC);

    /** {@code type(open(name, 'w+b'))}: one store that answers both directions. */
    public static final PyType BUFFERED_RANDOM =
            declare("BufferedRandom", BUFFERED_IO_BASE)
                    .filedUnder("_io.BufferedRandom")
                    .documented(BUFFERED_RANDOM_DOC);

    /** {@code type(sys.stdin.buffer.raw)}: the descriptor itself, read one {@code read(2)} at a time. */
    public static final PyType FILE_IO =
            declare("FileIO", RAW_IO_BASE).filedUnder("_io.FileIO").documented(FILE_IO_DOC);

    private static final String STRING_IO_DOC =
            "Text I/O implementation using an in-memory buffer.\n"
                    + "\n"
                    + "The initial_value argument sets the value of object.  The newline\n"
                    + "argument is like the one of TextIOWrapper's constructor.";

    private static final String BYTES_IO_DOC =
            "Buffered I/O implementation using an in-memory bytes buffer.";

    private static final String BUFFERED_RW_PAIR_DOC =
            "A buffered reader and writer object together.\n"
                    + "\n"
                    + "A buffered reader object and buffered writer object put together to\n"
                    + "form a sequential IO object that can read and write. This is typically\n"
                    + "used with a socket or two-way pipe.\n"
                    + "\n"
                    + "reader and writer are RawIOBase objects that are readable and\n"
                    + "writeable respectively. If the buffer_size is omitted it defaults to\n"
                    + "DEFAULT_BUFFER_SIZE.";

    private static final String INCREMENTAL_NEWLINE_DECODER_DOC =
            "Codec used when reading a file in universal newlines mode.\n"
                    + "\n"
                    + "It wraps another incremental decoder, translating \\r\\n and \\r into \\n.\n"
                    + "It also records the types of newlines encountered.  When used with\n"
                    + "translate=False, it ensures that the newline sequence is returned in\n"
                    + "one piece. When used with decoder=None, it expects unicode strings as\n"
                    + "decode input and translates newlines without first invoking an external\n"
                    + "decoder.";

    /** {@code _io.StringIO}: the text stream over an in-memory buffer. */
    public static final PyType STRING_IO =
            declare("StringIO", TEXT_IO_BASE)
                    .filedUnder("_io.StringIO")
                    .documented(STRING_IO_DOC);

    /** {@code _io.BytesIO}: the octet stream over an in-memory buffer. */
    public static final PyType BYTES_IO =
            declare("BytesIO", BUFFERED_IO_BASE)
                    .filedUnder("_io.BytesIO")
                    .documented(BYTES_IO_DOC);

    /**
     * {@code _io.BufferedRWPair}: a reader and a writer over one stream.
     *
     * <p>The two halves are independent objects rather than one descriptor: the type is built by
     * {@link PyBufferedRWPair}, whose rows delegate each direction to its own half.
     */
    public static final PyType BUFFERED_RW_PAIR =
            declare("BufferedRWPair", BUFFERED_IO_BASE)
                    .filedUnder("_io.BufferedRWPair")
                    .documented(BUFFERED_RW_PAIR_DOC);

    /**
     * {@code _io._BytesIOBuffer}: the object {@code BytesIO.getbuffer()} answers with.
     *
     * <p>Only the name exists: this runtime's {@code BytesIO.getbuffer} raises {@code UnsupportedOperation},
     * which is named in the milestone notes.
     */
    public static final PyType BYTES_IO_BUFFER =
            builtin("_BytesIOBuffer").filedUnder("_io._BytesIOBuffer").withoutNew();

    /** {@code _io.IncrementalNewlineDecoder}: the codec half of universal-newline reading. */
    public static final PyType INCREMENTAL_NEWLINE_DECODER =
            declare("IncrementalNewlineDecoder", OBJECT)
                    .filedUnder("_io.IncrementalNewlineDecoder")
                    .documented(INCREMENTAL_NEWLINE_DECODER_DOC);

    /**
     * {@code _tokenize.TokenizerIter}: the tokenizer {@code tokenize.py} drives since 3.14.
     *
     * <p>Each step answers the five-tuple {@code TokenInfo} is made of, so what the standard library
     * gets here is the reference's own token stream: names, numbers, strings, indentation, the
     * comments and blank lines {@code tokenize} keeps, and the refusals with their positions.
     * {@link PyTokenizerIter} is the implementation, and {@link Tokenizer} the scanner under it.
     */
    public static final PyType TOKENIZER_ITER =
            builtin("TokenizerIter").filedUnder("_tokenize.TokenizerIter");

    /**
     * {@code _csv}'s three types.
     *
     * <p>{@code Dialect} is the one Python subclasses ({@code csv.Dialect} does), so it is an ordinary
     * builtin type with constructible instances. The reader and the writer cannot be built from
     * Python at all — the reference declares no {@code tp_new} for them — and the module's
     * {@code reader}/{@code writer} functions are what hand one out.
     */
    public static final PyType CSV_DIALECT = builtin("Dialect").filedUnder("_csv.Dialect");
    public static final PyType CSV_READER = builtin("reader").withoutNew().filedUnder("_csv.reader");
    public static final PyType CSV_WRITER = builtin("writer").withoutNew().filedUnder("_csv.writer");

    /**
     * {@code _json.make_scanner}: the type {@code json.decoder} keeps as its {@code scan_once}.
     *
     * <p>The module files the type under the name {@code make_scanner}, but its own name is
     * {@code Scanner}, which is what {@code type(...)} and every repr report. It is constructible —
     * calling it runs {@code scanner_new} over a decoder context — and each value is callable in turn.
     */
    public static final PyType JSON_SCANNER =
            builtin("Scanner").filedUnder("_json.Scanner").documented("JSON scanner object");

    /**
     * {@code _json.make_encoder}: the type {@code json.encoder} keeps as its {@code _iterencode}.
     *
     * <p>Its doc is the signature line the reference generated for it, which is its whole docstring;
     * {@code __text_signature__} itself is {@code None}. The members stop at {@code skipkeys} — the
     * encoder keeps {@code allow_nan} privately, so it is not askable.
     */
    public static final PyType JSON_ENCODER = builtin("Encoder")
            .filedUnder("_json.Encoder")
            .documented("Encoder(markers, default, encoder, indent, key_separator, "
                    + "item_separator, sort_keys, skipkeys, allow_nan)");

    /**
     * {@code types.CapsuleType}'s sentence, which wraps a C pointer a program cannot open.
     *
     * <p>It carries no argument table, so {@code __text_signature__} is {@code None} and the whole text
     * is {@code __doc__}. The type refuses construction: a capsule is made by a C extension, and nothing
     * here can make one.
     */
    private static final String CAPSULE_DOC =
            "Capsule objects let you wrap a C \"void *\" pointer in a Python\n"
                    + "object.  They're a way of passing data through the Python interpreter\n"
                    + "without creating your own custom type.\n"
                    + "\n"
                    + "Capsules are used for communication between extension modules.\n"
                    + "They provide a way for an extension module to export a C interface\n"
                    + "to other extension modules, so that extension modules can use the\n"
                    + "Python import mechanism to link to one another.\n";

    /** {@code types.UnionType}'s sentence, the one type filed under a module other than builtins. */
    private static final String UNION_TYPE_DOC = "Represent a union type\n\nE.g. for int | str";

    /*
     * The seven names `_types` and `_weakref` hand out. Only the three weak-reference types have
     * Python-side values; a coroutine and an async generator are made by `RETURN_GENERATOR`, a capsule
     * by a module that has none of them yet, and a union comes from `|` rather than from a call.
     */

    public static final PyType ASYNC_GENERATOR = builtin("async_generator").withoutNew();

    /**
     * The two awaitables an async generator hands out: {@code asend}/{@code __anext__} answer with the
     * first, and {@code athrow}/{@code aclose} with the second. Neither is in builtins, and neither can
     * be made by a call — {@code type(agen.__anext__())} is the only way a program names one.
     */
    public static final PyType ASYNC_GENERATOR_ASEND =
            builtin("async_generator_asend").withoutNew();

    public static final PyType ASYNC_GENERATOR_ATHROW =
            builtin("async_generator_athrow").withoutNew();

    /**
     * The accelerated pair {@code _asyncio} declares. They are filed under the module's dotted names
     * even though nothing registers the module yet: the type table has to be answerable the moment a
     * value exists, and `Task` is a subclass of `Future` for the same reason CPython makes it one —
     * `asyncio.futures.Future` is `_CFuture` and every `_CTask` has to answer `isinstance(_, Future)`.
     */
    public static final PyType ASYNC_FUTURE =
            builtin("Future").filedUnder("_asyncio.Future").documented(
                    "The Future class, from the C accelerator.");

    public static final PyType ASYNC_TASK =
            subclass("Task", ASYNC_FUTURE).filedUnder("_asyncio.Task").documented(
                    "The Task class, from the C accelerator.");

    /** The iterator {@code Future.__await__} hands out; it is made only by that call. */
    public static final PyType ASYNC_FUTURE_ITER =
            builtin("FutureIter").filedUnder("_asyncio.FutureIter").withoutNew();


    public static final PyType CAPSULE = builtin("PyCapsule").documented(CAPSULE_DOC).withoutNew();

    /**
     * {@code pickle.PickleBuffer}: an out-of-band buffer handed to or taken from a protocol-5 pickle.
     *
     * <p>It lives in {@code _pickle} and {@code pickle} re-exports it, as the reference does. The value
     * holds a view of what it was made from, exports that view as a read-only or writable basic buffer,
     * and after {@code release()} answers nothing but the sentence every released read uses. It is not a
     * sequence — {@code pb[0]} is a {@code TypeError} — which is the one shape a {@code memoryview}
     * subclass could not have kept.
     */
    public static final PyType PICKLE_BUFFER =
            builtin("PickleBuffer").inModule("pickle").documented(
                    "PickleBuffer(source)\n--\n\n"
                            + "A wrapper for potentially out-of-band buffers.");

    public static final PyType COROUTINE = builtin("coroutine").withoutNew();

    /**
     * What {@code coroutine.__await__()} answers: a wrapper that forwards the three driving methods to
     * the coroutine and is itself the iterator {@code SEND} steps.
     *
     * <p>CPython's {@code coroutine_wrapper} is not in builtins either; a program reaches it only
     * through {@code type(coro.__await__())}, which is why the type needs a value class to file its
     * methods before one has been made.
     */
    public static final PyType COROUTINE_WRAPPER =
            builtin("coroutine_wrapper").withoutNew();

    /**
     * What {@code anext(aiterator, default)} answers. It is not in builtins either, and only the
     * two-argument form makes one: the one-argument form hands back the {@code __anext__()} result
     * itself, as the reference does.
     */
    public static final PyType ANEXT_AWAITABLE =
            builtin("anext_awaitable").withoutNew();

    public static final PyType UNION_TYPE =
            builtin("Union").filedUnder("typing.Union").documented(UNION_TYPE_DOC).withoutNew();

    public static final PyType WEAK_REFERENCE =
            builtin("ReferenceType").filedUnder("weakref.ReferenceType");

    public static final PyType WEAK_PROXY = builtin("ProxyType").filedUnder("weakref.ProxyType");

    public static final PyType WEAK_CALLABLE_PROXY =
            builtin("CallableProxyType").filedUnder("weakref.CallableProxyType");

    /**
     * {@code type(co.co_lines())} and {@code type(co.co_positions())}.
     *
     * <p>Neither name is reachable from Python, and neither type has a method of its own: each is a cursor
     * into one code object's locations, which is why CPython gives it an {@code iternext} and no sequence
     * protocol. What a program can see of the difference between the two is the type's name. Their {@code
     * tp_new} is null in both, as it is in the fifteen other cursors, so neither can be called.
     */
    public static final PyType LINE_ITERATOR = builtin("line_iterator").withoutNew();

    /** The positions sibling of {@link #LINE_ITERATOR}, one item per instruction rather than per run. */
    public static final PyType POSITIONS_ITERATOR = builtin("positions_iterator").withoutNew();

    /**
     * {@code type(co.co_branches())} — a type of its own that CPython names {@code line_iterator} anyway.
     *
     * <p>{@code _PyBranchesIterator} is a second {@code PyTypeObject} with the first one's {@code tp_name},
     * the same two fields the line cursor's struct has and a different {@code tp_iternext}, and nothing about
     * it is deliberate: the branches iterator was written beside the line one and copied its name. So this
     * runtime's two are distinct objects that print alike, exactly as the reference's do — {@code type(a) is
     * type(b)} is false between them, {@code isinstance} with it, and {@code __name__} the same. The name it
     * copied is also the one its refusals print, which is how {@code type(co.co_branches()).__next__(
     * co.co_lines())} says that a {@code line_iterator} is not a {@code line_iterator}.
     */
    public static final PyType BRANCHES_ITERATOR = builtin("line_iterator").withoutNew();
    /**
     * What calling a generator function answers: {@code type(gen)} is {@code generator}, and the name is
     * not in {@code builtins}, so {@code generator} is unreachable from Python — same as CPython, where
     * {@code TypesGenerator} is added to the structmember table but not to the builtins dict.
     */
    public static final PyType GENERATOR = builtin("generator");
    /**
     * The sentence CPython's {@code range_doc} writes for the sequence type (Objects/rangeobject.c:159).
     *
     * <p>It lists two constructor shapes on their own lines and then explains the arithmetic in eight lines
     * all, and like {@link #SLICE_DOC} it carries no argument table: the signature rule reads the first line
     * as a table only to give up when no {@code --} follows it, so {@code range.__text_signature__} is {@code
     * None} and {@code range.__doc__} keeps the whole thing — the longest {@code tp_doc} of the types here,
     * and the only one that says what its values produce rather than what they are.
     */
    private static final String RANGE_DOC =
            "range(stop) -> range object\n"
                    + "range(start, stop[, step]) -> range object\n"
                    + "\n"
                    + "Return an object that produces a sequence of integers from start (inclusive)\n"
                    + "to stop (exclusive) by step.  range(i, j) produces i, i+1, i+2, ..., j-1.\n"
                    + "start defaults to 0, and stop is omitted!  range(4) produces 0, 1, 2, 3.\n"
                    + "These are exactly the valid indices for a list of 4 elements.\n"
                    + "When step is given, it specifies the increment (or decrement).";

    public static final PyType RANGE = builtin("range").documented(RANGE_DOC).flagged(SEQUENCE);

    /**
     * The cursor a range hands out when its three bounds and its length all fit a C {@code long}.
     *
     * <p>Two types where one would do, and CPython's reason is arithmetic rather than meaning: {@code
     * range_iter} keeps {@code start}, {@code step} and {@code len} as C longs and steps them, which is
     * the faster walk, and falls back to {@link #LONG_RANGE_ITERATOR} only when a bound, a step, or the
     * count that would come off them does not fit. Both file the same six names, and their two bodies
     * disagree in one place a program can see: the fast one reads its new index as {@code PyLong_AsLong},
     * so it takes a bool, an {@code __index__}, and overflows at sixty-four bits, while the wide one
     * demands an exact int and clips in arbitrary precision.
     */
    static final PyType RANGE_ITERATOR = builtin("range_iterator").withoutNew();

    /** The cursor beside it, which counts in Python integers and so never runs out of width. */
    static final PyType LONG_RANGE_ITERATOR = builtin("longrange_iterator").withoutNew();

    /**
     * The six cursors the four sequence types hand out, each named for the type it walks.
     *
     * <p>CPython writes them in the four C files that need them — {@code listobject.c} two, {@code
     * tupleobject.c}, {@code bytesobject.c} and {@code unicodeobject.c} one each, the last of those two —
     * and the six dictionaries are the same six names in the same order, because each {@code Xiter_methods}
     * list files the same three {@code PyMethodDef} rows over an {@code it_index} and an {@code it_seq}.
     * Three of the six differ from the other three in one thing a program can see: the list cursors read
     * the list as it is now, so an item appended during the walk is walked into, while the other three hold
     * a source that cannot change and so report the position they ran out at rather than a spent one.
     *
     * <p>Two of them walk a {@code str}, and the pair is CPython's {@code unicode_iter} asking the string
     * whether it is ASCII: the answer is a different type rather than a different cursor, because the two
     * {@code tp_iternext}s read the same buffer at different widths and only one of them can hand back a
     * shared one-character value.
     */
    static final PyType LIST_ITERATOR = builtin("list_iterator").withoutNew();

    /** The same list, walked from its last item back to its first — what {@code reversed(list)} answers. */
    static final PyType LIST_REVERSE_ITERATOR = builtin("list_reverseiterator").withoutNew();

    /** {@code type(iter(()))}, which keeps its index when it runs out and drops only the tuple. */
    static final PyType TUPLE_ITERATOR = builtin("tuple_iterator").withoutNew();

    /**
     * {@code type(iter(tuple[int]))}: CPython's {@code generic_alias_iterator}, the cursor that hands a
     * starred alias out once.
     *
     * <p>It needs a type of its own because pickling it has to answer {@code (iter, (alias,))} and then
     * rebuild a cursor over the <em>plain</em> alias — a tuple cursor would hand the plain alias back and
     * lose the star {@code ga_iternext} put on it.
     */
    static final PyType GENERIC_ALIAS_ITERATOR = builtin("generic_alias_iterator").withoutNew();

    /** {@code type(iter(b''))}, whose items are the numbers of the octets. */
    static final PyType BYTES_ITERATOR = builtin("bytes_iterator").withoutNew();

    /** The cursor over a bytearray, which reads the run as it stands and so sees later appends. */
    static final PyType BYTEARRAY_ITERATOR = builtin("bytearray_iterator").withoutNew();

    /**
     * {@code type(iter(deque()))}: filed by {@code collections}, which is where the C type lives, and the
     * one cursor whose {@code __reduce__} names the type itself rather than {@code iter}.
     */
    static final PyType DEQUE_ITERATOR =
            builtin("_deque_iterator").filedUnder("collections._deque_iterator");

    /** {@code type(reversed(deque()))}: the cursor that walks the same list from its right end. */
    static final PyType DEQUE_REVERSE_ITERATOR =
            builtin("_deque_reverse_iterator").filedUnder("collections._deque_reverse_iterator");

    /** The cursor of a string with a code point at or above 128 in it. */
    static final PyType STR_ITERATOR = builtin("str_iterator").withoutNew();

    /** The cursor beside it, for a string whose every code point is under 128. */
    static final PyType STR_ASCII_ITERATOR = builtin("str_ascii_iterator").withoutNew();

    /**
     * The seven cursors the two hash tables hand out.
     *
     * <p>One struct and one method table cover all seven: {@code dictiter_methods} ({@code
     * Objects/dictobject.c:5211}) is filed by each of the six dict cursors and {@code setiter_methods}
     * ({@code Objects/setobject.c:895}) by the set's, and both are two {@code PyMethodDef} rows — the
     * estimate and the pickle, with no {@code __setstate__} beside them. The six dict types differ only in
     * what their {@code tp_iternext} hands back and in which end they start at; the one set type is handed
     * out by {@code set} and {@code frozenset} alike, and by {@code mappingproxy} for the keys.
     *
     * <p>None of them can be made from Python. {@code tp_new} is null in all seven, and {@code tp_alloc}
     * is {@code Py_GenericAlloc}, which is the pair that writes {@code cannot create 'X' instances}.
     */
    static final PyType DICT_KEY_ITERATOR = builtin("dict_keyiterator").withoutNew();

    /** {@code type(iter(d.values()))}, which hands back the value at the position it reached. */
    static final PyType DICT_VALUE_ITERATOR = builtin("dict_valueiterator").withoutNew();

    /** {@code type(iter(d.items()))}, the one cursor that builds a pair as it steps. */
    static final PyType DICT_ITEM_ITERATOR = builtin("dict_itemiterator").withoutNew();

    /** The three cursors that walk a dict from the last entry to the first. */
    static final PyType DICT_REVERSE_KEY_ITERATOR =
            builtin("dict_reversekeyiterator").withoutNew();

    static final PyType DICT_REVERSE_VALUE_ITERATOR =
            builtin("dict_reversevalueiterator").withoutNew();

    static final PyType DICT_REVERSE_ITEM_ITERATOR =
            builtin("dict_reverseitemiterator").withoutNew();

    /** The cursor {@code set} and {@code frozenset} share, which is the one that names no table. */
    static final PyType SET_ITERATOR = builtin("set_iterator").withoutNew();

    /**
     * {@code reversed_new__doc__}: what the constructor says of itself, filed as the type's {@code tp_doc}.
     *
     * <p>The argument table is kept welded to the front of the sentence because {@code type_get_doc} and
     * {@code type_get_text_signature} read the two halves out of one text: {@code reversed.__doc__} is the
     * sentence with the table cut off it, and {@code reversed.__text_signature__} is nothing but the table.
     * Of the sixteen cursor books of the walking family this is the one {@code tp_doc} that carries a table,
     * and the one that carries anything at all; the four cursors a builtin call makes below carry theirs too.
     */
    private static final String REVERSED_DOC =
            "reversed(sequence, /)\n--\n\nReturn a reverse iterator over the values of the given sequence.";

    /**
     * {@code reversed} itself: the name in {@code builtins} that is a type rather than a function, and the
     * only cursor a <em>source</em> hands out that a program can make for itself.
     *
     * <p>The fifteen cursor types that walk a source are what their sources answer, and none of them can be
     * built from Python — {@code tp_new} is null in every one, and each refuses its own name with {@code
     * cannot create '%s' instances}. This one has a {@code tp_new} because the call that
     * makes it <em>is</em> the builtin: {@code reversed_vectorcall} ({@code Objects/enumobject.c:424}) is
     * the type's own vectorcall, so {@code reversed(x)} and {@code reversed.__new__(reversed, x)} are two
     * spellings of one constructor, and the {@code __reversed__} question and the sequence test are both
     * asked inside it ({@code :380}). That is also why the cursor is one of the five books of twenty that
     * report a sentence of its own — {@code tp_doc} is {@code reversed_new__doc__}, the constructor's — and
     * why its dictionary has seven names, the most of any cursor: the six a sequence cursor files with the
     * constructor on top, and two more than the five a hash cursor files.
     *
     * <p>It is a cursor only for what has no cursor: a list, a range, a dict, a view and a window each answer
     * {@code __reversed__} with a type of their own, and what this one makes is the walk for a tuple, a
     * string, an octet run and any class that subscripts by position, which read their source at every step
     * rather than a copy of it.
     */
    public static final PyType REVERSED = builtin("reversed").documented(REVERSED_DOC);

    /**
     * The four sentences the other cursor builtins write, each with its argument table welded to the front.
     *
     * <p>{@code enum_new__doc__} comes from {@code enumobject.c} beside the one above; the three others are
     * {@code zip_doc}, {@code map_doc} and {@code filter_doc}, and all four are filed as {@code tp_doc} of
     * their own type because all four builtins <em>are</em> their types. {@code PyNativeFunction}
     * transcribed the same texts while these names were still functions here, and a type reads the two halves
     * apart: {@code __doc__} is the sentence with the table cut off it and {@code __text_signature__} is
     * nothing but the table.
     */
    private static final String ENUMERATE_DOC =
            "enumerate(iterable, start=0)\n"
                    + "--\n"
                    + "\n"
                    + "Return an enumerate object.\n"
                    + "\n"
                    + "  iterable\n"
                    + "    an object supporting iteration\n"
                    + "\n"
                    + "The enumerate object yields pairs containing a count (from start, which\n"
                    + "defaults to zero) and a value yielded by the iterable argument.\n"
                    + "\n"
                    + "enumerate is useful for obtaining an indexed list:\n"
                    + "    (0, seq[0]), (1, seq[1]), (2, seq[2]), ...";

    private static final String ZIP_DOC =
            "zip(*iterables, strict=False)\n"
                    + "--\n"
                    + "\n"
                    + "The zip object yields n-length tuples, where n is the number of\n"
                    + "iterables passed as positional arguments to zip().  The i-th element\n"
                    + "in every tuple comes from the i-th iterable argument to zip().  This\n"
                    + "continues until the shortest argument is exhausted.\n"
                    + "\n"
                    + "If strict is true and one of the arguments is exhausted before the\n"
                    + "others, raise a ValueError.\n"
                    + "\n"
                    + "   >>> list(zip('abcdefg', range(3), range(4)))\n"
                    + "   [('a', 0, 0), ('b', 1, 1), ('c', 2, 2)]";

    private static final String MAP_DOC =
            "map(function, iterable, /, *iterables, strict=False)\n"
                    + "--\n"
                    + "\n"
                    + "Make an iterator that computes the function using arguments from\n"
                    + "each of the iterables.  Stops when the shortest iterable is exhausted.\n"
                    + "\n"
                    + "If strict is true and one of the arguments is exhausted before the\n"
                    + "others, raise a ValueError.";

    private static final String FILTER_DOC =
            "filter(function, iterable, /)\n"
                    + "--\n"
                    + "\n"
                    + "Return an iterator yielding those items of iterable for which\n"
                    + "function(item) is true.  If function is None, return the items that\n"
                    + "are true.";

    /**
     * {@code super_doc} ({@code Objects/typeobject.c}): fourteen lines and a final newline, and the eighth
     * book of the family that opens like a table and is not one.
     *
     * <p>The text starts with the name and a bracket, so {@code find_signature} hits it on the first
     * character — and then walks fourteen lines looking for the {@code )\n--\n\n} that never comes, because
     * what follows the recipe is prose and sample code, not a rule. {@code skip_signature} gives up, so
     * {@code __text_signature__} answers {@code None} and {@code __doc__} answers all four hundred and
     * seventy-one characters, indents and the trailing newline included. Two of the lines are indented by
     * four because the sentence they finish breaks there, and the last bracket pair on line three is
     * {@code isinstance(obj, type)}'s, not a signature's — which is the one way this text could have
     * looked like a table and does not.
     */
    private static final String SUPER_DOC =
            "super() -> same as super(__class__, <first argument>)\n"
                    + "super(type) -> unbound super object\n"
                    + "super(type, obj) -> bound super object; requires isinstance(obj, type)\n"
                    + "super(type, type2) -> bound super object; requires\n"
                    + "    issubclass(type2, type)\n"
                    + "Typical use to call a cooperative superclass method:\n"
                    + "class C(B):\n"
                    + "    def meth(self, arg):\n"
                    + "        super().meth(arg)\n"
                    + "This works for class methods too:\n"
                    + "class C(B):\n"
                    + "    @classmethod\n"
                    + "    def cmeth(cls, arg):\n"
                    + "        super().cmeth(arg)\n";

    /**
     * The four cursor builtins that are types, which is what makes their names askable.
     *
     * <p>{@code _PyBuiltin_Init} ({@code Python/bltinmodule.c:3434}) files {@code enumerate}, {@code filter},
     * {@code map} and {@code zip} with {@code SETBUILTIN} and the type rather than with a function, so {@code
     * type(enumerate("ab")) is enumerate} holds and a book of five or six names stands behind the value.
     * Every one of the four files the same five rows — {@code __new__}, the two slot copies, the pickle and
     * the constructor's own sentence — plus one name apiece for what only this cursor can carry: {@code
     * enumerate} is the generic of the family and files {@code __class_getitem__}, while {@code zip} and
     * {@code map} hold a flag no argument list can reach and file {@code __setstate__}. {@code filter} has
     * neither, so its book is the five and {@code dir()} is twenty-six against the twenty-seven of the other
     * three and the twenty-four of {@code object}. Of those five rows {@code object} files three itself, so
     * what a book gains over its twenty-four names is the two slots and, for the first three, that one name
     * apiece.
     *
     * <p>Every one of the four has a {@code tp_new}, and three of them a hand-written {@code tp_vectorcall}
     * beside it, which is why {@code map} counts its arguments in words no clinic table wrote while {@code
     * zip}, which has no vectorcall at all, reaches the same {@code zip_new} whichever spelling the call used.
     * {@code enumerate} is the one where the two paths disagree: see {@link Enumerate#calling}.
     */
    public static final PyType ENUMERATE = builtin("enumerate").documented(ENUMERATE_DOC);

    static final PyType ZIP = builtin("zip").documented(ZIP_DOC);
    static final PyType MAP = builtin("map").documented(MAP_DOC);
    static final PyType FILTER = builtin("filter").documented(FILTER_DOC);

    /*
     * The fourteen `itertools` cursors, filed where the reference files them so that `type(x).__name__`
     * and `type(x).__module__` answer as they do there. Two of them carry a repr of their own in
     * `itertools`; the rest keep the `<itertools.name object at 0x...>` every cursor prints.
     */
    static final PyType COUNT =
            builtin("count")
                    .filedUnder("itertools.count")
                    .documented(
                            "Return a count object whose .__next__() method returns consecutive values.\n"
                                    + "\n"
                                    + "Equivalent to:\n"
                                    + "    def count(firstval=0, step=1):\n"
                                    + "        x = firstval\n"
                                    + "        while 1:\n"
                                    + "            yield x\n"
                                    + "            x += step");
    static final PyType REPEAT =
            builtin("repeat")
                    .filedUnder("itertools.repeat")
                    .documented(
                            "repeat(object [,times]) -> create an iterator which returns the object\n"
                                    + "for the specified number of times.  If not specified, returns"
                                    + " the object\n"
                                    + "endlessly.");
    static final PyType CYCLE =
            builtin("cycle")
                    .filedUnder("itertools.cycle")
                    .documented(
                            "Return elements from the iterable until it is exhausted."
                                    + " Then repeat the sequence indefinitely.");
    static final PyType CHAIN =
            builtin("chain")
                    .filedUnder("itertools.chain")
                    .documented(
                            "Return a chain object whose .__next__() method returns elements from"
                                    + " the\n"
                                    + "first iterable until it is exhausted, then elements from the"
                                    + " next\n"
                                    + "iterable, until all of the iterables are exhausted.");
    static final PyType GROUPBY =
            builtin("groupby")
                    .filedUnder("itertools.groupby")
                    .documented(
                            "groupby(iterable, key=None) -> make an iterator that returns"
                                    + " consecutive\n"
                                    + "keys and groups from the iterable");

    /** The {@code []} each group is: {@code itertools._grouper}, a cursor over the parent. */
    static final PyType GROUPBY_GROUP =
            builtin("_grouper").filedUnder("itertools._grouper");

    /** One of the cursors {@code tee} hands out: the reference files it as {@code itertools._tee}. */
    static final PyType TEE =
            builtin("_tee")
                    .filedUnder("itertools._tee")
                    .documented("Iterator wrapped to make it copyable.");

    /**
     * {@code itertools._tee_dataobject}: the shared cache a {@code tee} call builds.
     *
     * <p>Nothing here hands one out — the cursors point at a {@link Itertools.TeeSource} — but
     * {@code test_itertools} imports the name and checks that no attribute can be set on it.
     */
    static final PyType TEE_DATA_OBJECT =
            builtin("_tee_dataobject").filedUnder("itertools._tee_dataobject");

    static final PyType ISLICE =
            builtin("islice")
                    .filedUnder("itertools.islice")
                    .documented(
                            "islice(iterable, stop) --> islice object\n"
                                    + "islice(iterable, start, stop[, step]) --> islice object\n"
                                    + "\n"
                                    + "Return an iterator whose next() method returns selected"
                                    + " values from an\n"
                                    + "iterable.  If start is specified, will skip all preceding"
                                    + " elements;\n"
                                    + "otherwise, start defaults to zero.  Step defaults to one.  If\n"
                                    + "specified as another value, step determines how many values"
                                    + " are\n"
                                    + "skipped between successive calls.  Works like a slice() on a"
                                    + " list\n"
                                    + "but returns an iterator.");
    static final PyType ACCUMULATE =
            builtin("accumulate")
                    .filedUnder("itertools.accumulate")
                    .documented(
                            "Return series of accumulated sums (or other binary function"
                                    + " results).");
    static final PyType PAIRWISE =
            builtin("pairwise")
                    .filedUnder("itertools.pairwise")
                    .documented(
                            "Return an iterator of overlapping pairs taken from the input"
                                    + " iterator.\n"
                                    + "\n"
                                    + "    s -> (s0,s1), (s1,s2), (s2, s3), ...");
    static final PyType BATCHED =
            builtin("batched")
                    .filedUnder("itertools.batched")
                    .documented(
                            "Batch data into tuples of length n. The last batch may be shorter than"
                                    + " n.\n"
                                    + "\n"
                                    + "Loops over the input iterable and accumulates data into"
                                    + " tuples\n"
                                    + "up to size n.  The input is consumed lazily, just enough to\n"
                                    + "fill a batch.  The result is yielded as soon as a batch is"
                                    + " full\n"
                                    + "or when the input iterable is exhausted.\n"
                                    + "\n"
                                    + "If \"strict\" is True, raises a ValueError if the final"
                                    + " batch is shorter\n"
                                    + "than n.");
    static final PyType COMPRESS =
            builtin("compress")
                    .filedUnder("itertools.compress")
                    .documented(
                            "Return data elements corresponding to true selector elements.\n"
                                    + "\n"
                                    + "Forms a shorter iterator from selected data elements using"
                                    + " the selectors\n"
                                    + "to choose the data elements.");
    static final PyType DROPWHILE =
            builtin("dropwhile")
                    .filedUnder("itertools.dropwhile")
                    .documented(
                            "Drop items from the iterable while predicate(item) is true.\n"
                                    + "\n"
                                    + "Afterwards, return every element until the iterable is"
                                    + " exhausted.");
    static final PyType FILTERFALSE =
            builtin("filterfalse")
                    .filedUnder("itertools.filterfalse")
                    .documented(
                            "Return those items of iterable for which function(item) is false.\n"
                                    + "\n"
                                    + "If function is None, return the items that are false.");
    static final PyType TAKE_WHILE =
            builtin("takewhile")
                    .filedUnder("itertools.takewhile")
                    .documented(
                            "Return successive entries from an iterable as long as the predicate"
                                    + " evaluates to true for each entry.");
    static final PyType STAR_MAP =
            builtin("starmap")
                    .filedUnder("itertools.starmap")
                    .documented(
                            "Return an iterator whose values are returned from the function"
                                    + " evaluated with an argument tuple taken from the given"
                                    + " sequence.");
    static final PyType ZIP_LONGEST =
            builtin("zip_longest")
                    .filedUnder("itertools.zip_longest")
                    .documented(
                            "Return a zip_longest object whose .__next__() method returns a tuple"
                                    + " where\n"
                                    + "the i-th element comes from the i-th iterable argument."
                                    + "  The .__next__()\n"
                                    + "method continues until the longest iterable in the argument"
                                    + " sequence\n"
                                    + "is exhausted and then it raises StopIteration.  When the"
                                    + " shorter iterables\n"
                                    + "are exhausted, the fillvalue is substituted in their place."
                                    + "  The fillvalue\n"
                                    + "defaults to None or can be specified by a keyword"
                                    + " argument.\n");

    static final PyType PERMUTATIONS =
            builtin("permutations")
                    .filedUnder("itertools.permutations")
                    .documented(
                            "Return successive r-length permutations of elements in the iterable.\n"
                                    + "\n"
                                    + "permutations(range(3), 2) --> (0,1), (0,2), (1,0), (1,2), (2,0),"
                                    + " (2,1)");
    static final PyType COMBINATIONS =
            builtin("combinations")
                    .filedUnder("itertools.combinations")
                    .documented(
                            "Return successive r-length combinations of elements in the iterable.\n"
                                    + "\n"
                                    + "combinations(range(4), 3) --> (0,1,2), (0,1,3), (0,2,3),"
                                    + " (1,2,3)");
    static final PyType COMBINATIONS_WITH_REPLACEMENT =
            builtin("combinations_with_replacement")
                    .filedUnder("itertools.combinations_with_replacement")
                    .documented(
                            "Return successive r-length combinations of elements in the iterable\n"
                                    + "allowing individual elements to have successive repeats.\n"
                                    + "\n"
                                    + "combinations_with_replacement('ABC', 2) --> AA AB AC BB BC CC");
    static final PyType PRODUCT =
            builtin("product")
                    .filedUnder("itertools.product")
                    .documented(
                            "product(*iterables, repeat=1) --> product object\n"
                                    + "\n"
                                    + "Cartesian product of input iterables.  Equivalent to nested"
                                    + " for-loops.\n"
                                    + "\n"
                                    + "For example, product(A, B) returns the same as:  ((x,y) for x"
                                    + " in A for y in B).\n"
                                    + "The leftmost iterators are in the outermost for-loop, so the"
                                    + " output tuples\n"
                                    + "cycle in a manner similar to an odometer (with the rightmost"
                                    + " element changing\n"
                                    + "on every iteration).\n"
                                    + "\n"
                                    + "To compute the product of an iterable with itself, specify the"
                                    + " number\n"
                                    + "of repetitions with the optional repeat keyword argument. For"
                                    + " example,\n"
                                    + "product(A, repeat=4) means the same as product(A, A, A, A).\n"
                                    + "\n"
                                    + "product('ab', range(3)) --> ('a',0) ('a',1) ('a',2) ('b',0)"
                                    + " ('b',1) ('b',2)\n"
                                    + "product((0,1), (0,1), (0,1)) --> (0,0,0) (0,0,1) (0,1,0) (0,1,1)"
                                    + " (1,0,0) ...");

    /*
     * `_thread`'s two lock types. One process runs one thread here, so both are modelled by the one
     * Java class: a counter of how many times the current thread holds it, which makes `RLock`
     * exactly right and `lock` re-entrant where the reference would deadlock.
     */
    static final PyType LOCK = builtin("lock").filedUnder("_thread.lock");
    static final PyType R_LOCK = builtin("RLock").filedUnder("_thread.RLock");

    /** {@code _thread._ThreadHandle}: what {@code threading.Thread} keeps beside its lock. */
    static final PyType THREAD_HANDLE =
            builtin("_ThreadHandle").filedUnder("_thread._ThreadHandle");

    /**
     * {@code _thread._local}: one attribute dictionary per thread.
     *
     * <p>{@code threading} reaches for this before its pure-Python fallback, so a run without it fails
     * to import the module at all. It is subclassable — {@code asyncio/events.py} writes
     * {@code class _Local(threading.local)} — and the subclass keeps this type's storage: a dictionary
     * chosen by the running thread rather than one field of the value.
     */
    static final PyType LOCAL = builtin("_local").filedUnder("_thread._local")
            .documented("Thread-local data");

    /** {@code _struct.Struct}: one compiled format, made by the module rather than by a Python class. */
    static final PyType STRUCT = builtin("Struct").filedUnder("_struct.Struct")
            .documented("Struct(fmt) --> compiled struct object\n\n");

    /** {@code _struct.unpack_iterator}: what {@code Struct.iter_unpack} answers. */
    static final PyType UNPACK_ITERATOR =
            builtin("unpack_iterator").withoutNew().filedUnder("_struct.unpack_iterator");

    /**
     * {@code unicodedata.UCD}: the reader IDNA and {@code stringprep} froze at Unicode 3.2.0.
     *
     * <p>Its single value, {@code unicodedata.ucd_3_2_0}, is made by the module; the type refuses
     * {@code UCD()} the way the reference's does.
     */
    static final PyType UCD = builtin("UCD").withoutNew().filedUnder("unicodedata.UCD");

    /**
     * {@code super} is a type although nothing it hands out is one: a proxy holds a class, a value and
     * the order measured against that value, and reads names out of the classes after the class it was
     * given. It is named here because {@link Interpreter} compares a loaded {@code super} against it by
     * identity, exactly as CPython compares a pointer against {@code &PySuper_Type}.
     */
    public static final PyType SUPER = builtin("super").documented(SUPER_DOC);

    /**
     * {@code sys.version_info}'s own class: the one named sequence this runtime builds.
     *
     * <p>It is declared over {@code tuple}, which is what makes a version tuple index, hash, compare and
     * iterate exactly as the tuple it prints differently from. CPython builds it with
     * {@code Py_TPFLAGS_DISALLOW_INSTANTIATION}, so the only route to a second value of it is
     * {@code __replace__} on the one the interpreter makes at startup.
     */
    public static final PyType VERSION_INFO =
            namedSequence("sys.version_info")
                    .documented("sys.version_info\n\nVersion information as a named tuple.");

    /** {@code sys.flags}'s class: eighteen visible items and three names filed beside them. */
    static final PyType SYS_FLAGS =
            namedSequence("sys.flags").documented("sys.flags\n\nFlags provided by the interpreter.");

    /** {@code sys.float_info}'s class. */
    static final PyType FLOAT_INFO =
            namedSequence("sys.float_info")
                    .documented("sys.float_info\n\nDetailed information about the compiler used.");

    /** {@code sys.int_info}'s class. */
    static final PyType INT_INFO =
            namedSequence("sys.int_info")
                    .documented("sys.int_info\n\nDetailed information about Python's internal integer"
                            + " representation.");

    /** {@code sys.hash_info}'s class. */
    static final PyType HASH_INFO =
            namedSequence("sys.hash_info")
                    .documented("sys.hash_info\n\nDetailed information about the implementation of the"
                            + " dict lookup.");

    /** {@code sys.thread_info}'s class. */
    static final PyType THREAD_INFO =
            namedSequence("sys.thread_info")
                    .documented("sys.thread_info\n\nDetailed information about the thread implementation.");

    /**
     * {@code sys.get_asyncgen_hooks()}'s own class: the second named sequence over {@code tuple}.
     *
     * <p>CPython declares it as a {@code structseq}, so what it hands back indexes, unpacks, hashes and
     * compares as the tuple underneath it and prints as
     * {@code asyncgen_hooks(firstiter=None, finalizer=None)}. The type is named without a dot, so a
     * {@code repr} of it reads {@code <class 'asyncgen_hooks'>} and its {@code __module__} is
     * {@code builtins}, exactly as the reference reports.
     */
    public static final PyType ASYNCGEN_HOOKS =
            namedSequence("asyncgen_hooks")
                    .documented("asyncgen_hooks\n\nA named tuple providing information about asynchronous\n"
                            + "generators hooks.  The attributes are read only.")
                    .withoutNew();

    /**
     * {@code time.struct_time}: the named sequence {@code gmtime} and {@code localtime} answer with.
     *
     * <p>It is the one named sequence CPython lets a program construct, and the constructor takes the
     * nine-item sequence the fields are read from plus an optional dictionary naming {@code tm_zone} and
     * {@code tm_gmtoff}. {@link Constructors#instantiate} sends the call to {@link PyStructTime#called}.
     */
    public static final PyType STRUCT_TIME =
            sequence("time.struct_time")
                    .documented("struct_time(iterable, /)\n--\n\nThe time value as returned by"
                            + " gmtime(), localtime(), and strptime(), and  accepted by asctime(),"
                            + " strftime() and mktime().  It is a sequence of 9 integers.")
                    .mutable();

    /**
     * {@code os.stat_result}: the named sequence {@code os.stat} answers with.
     *
     * <p>It is filed under {@code os} because that is the module whose name the reference gives it, even
     * though the value is built by {@code posix}, which is where {@code os.stat} is imported from.
     */
    public static final PyType STAT_RESULT =
            sequence("os.stat_result")
                    .documented("stat_result\n--\n\nResult of os.stat().")
                    .mutable();

    /**
     * {@code os.DirEntry}: one name {@code os.scandir} handed out.
     *
     * <p>It is filed under {@code posix} because that is where {@code os.DirEntry} is imported from, and
     * declared without a constructor because only the cursor makes one.
     */
    static final PyType DIR_ENTRY =
            builtin("DirEntry").withoutNew().filedUnder("posix.DirEntry");

    /** {@code type(os.scandir(path))}: the cursor the {@code scandir} call answers with. */
    static final PyType SCANDIR_ITERATOR =
            builtin("ScandirIterator").withoutNew().filedUnder("posix.ScandirIterator");

    /**
     * {@code os.terminal_size}: the {@code (columns, lines)} pair a terminal reports, and the value
     * {@code shutil.get_terminal_size} answers with.
     *
     * <p>It is a struct sequence like {@link #STAT_RESULT} — a two-item tuple that also names its items
     * — and {@link Constructors#instantiate} sends the call to {@link PyTerminalSize#called}.
     */
    public static final PyType TERMINAL_SIZE =
            sequence("os.terminal_size")
                    .documented("A tuple of (columns, lines) for holding terminal window size")
                    .mutable();

    /**
     * {@code posix.uname_result}: the five fields {@code os.uname()} answers with.
     *
     * <p>{@code os} gets it through {@code from posix import *}, and {@code platform} reads
     * {@code .machine} and {@code .release} off it; {@link Constructors#instantiate} sends the call to
     * {@link PyUnameResult#called}.
     */
    public static final PyType UNAME_RESULT =
            sequence("posix.uname_result")
                    .documented("uname_result: Result from os.uname().\n\n"
                            + "This object may be accessed either as a tuple of\n"
                            + "  (sysname, nodename, release, version, machine),\n"
                            + "or via the attributes sysname, nodename, release, version, and machine.\n\n"
                            + "See os.uname for more information.")
                    .mutable();

    /**
     * {@code posix.times_result}: the five fields {@code os.times()} answers with.
     *
     * <p>The reference files it under {@code posix}, which {@code os} re-exports, and every field is a
     * float; the value is a struct sequence like {@link #UNAME_RESULT}.
     */
    public static final PyType TIMES_RESULT =
            sequence("posix.times_result")
                    .documented("times_result: Result from os.times().\n\n"
                            + "This object may be accessed either as a tuple of\n"
                            + "  (user, system, children_user, children_system, elapsed),\n"
                            + "or via the attributes user, system, children_user, children_system,\n"
                            + "and elapsed.\n\n"
                            + "See os.times for more information.")
                    .mutable();

    /**
     * {@code collections.deque}: the double-ended queue {@code _collections.deque} builds.
     *
     * <p>{@code collections} imports the name from the built-in module and registers it with
     * {@code MutableSequence}, so the class has to exist before that module can be imported at all.
     */
    public static final PyType DEQUE =
            builtin("deque").filedUnder("collections.deque")
                    .documented("deque([iterable[, maxlen]]) --> deque object\n"
                            + "\n"
                            + "A list-like sequence optimized for data accesses near its endpoints.");

    /**
     * {@code _queue.SimpleQueue}: the unbounded FIFO {@code queue.SimpleQueue} is.
     *
     * <p>Its {@code put} never blocks, so the type declares no {@code __len__} and no sequence
     * protocol: the reference gives a program {@code qsize} and {@code empty}, and the values behind
     * them are snapshots.
     */
    public static final PyType SIMPLE_QUEUE =
            builtin("SimpleQueue").filedUnder("_queue.SimpleQueue")
                    .documented("Simple, unbounded, reentrant FIFO queue.");

    /**
     * {@code codecs.CodecInfo}: the four-item tuple {@code _codecs.lookup} answers with.
     *
     * <p>{@code codecs.py} cannot be imported until tuple subclassing lands, so this type is built in
     * Java and filed under the name that module would have given it. Unlike the reference's own
     * {@code CodecInfo} it is a named sequence over the four items, and the remaining three names are
     * fields of {@link PyCodecInfo}.
     */
    public static final PyType CODEC_INFO =
            sequence("codecs.CodecInfo")
                    .documented("CodecInfo(encode, decode, streamreader=None, streamwriter=None,"
                            + " incrementalencoder=None, incrementaldecoder=None, name=None)")
                    .mutable();

    /**
     * {@code types.SimpleNamespace}, the type {@code sys.implementation} reports.
     *
     * <p>It is filed under {@code types} for the name {@code type(ns)} prints, and declared without a
     * member table because every read and write of a value goes to the dictionary {@link PyNamespace}
     * keeps. {@code types} itself is assembled with the standard library in M4, so no program can import
     * the type by name yet; naming it here is what makes {@code type(sys.implementation)} print the way
     * the reference does.
     */
    public static final PyType NAMESPACE =
            builtin("SimpleNamespace").filedUnder("types.SimpleNamespace");

    /**
     * {@code re.Pattern}: a compiled expression, made by {@code _sre.compile}.
     *
     * <p>{@code re/__init__.py} takes this type from a compiled empty pattern rather than declaring a
     * class, so the name has to exist before {@code import re} finishes.
     */
    public static final PyType SRE_PATTERN =
            builtin("Pattern").filedUnder("re.Pattern").withoutNew();

    /** {@code re.Match}: one successful match, taken from {@code Pattern.match} of the empty pattern. */
    public static final PyType SRE_MATCH =
            builtin("Match").filedUnder("re.Match").withoutNew();

    /** {@code _sre.SRE_Scanner}: the cursor {@code Pattern.scanner} hands out. */
    public static final PyType SRE_SCANNER =
            builtin("SRE_Scanner").filedUnder("_sre.SRE_Scanner").withoutNew();

    /** {@code functools._lru_cache_wrapper}: what {@code lru_cache} wraps a function in. */
    public static final PyType LRU_CACHE_WRAPPER =
            builtin("_lru_cache_wrapper").filedUnder("functools._lru_cache_wrapper");

    /**
     * {@code functools.cmp_to_key}'s key class.
     *
     * <p>The reference spells the key as a class {@code K} whose dictionary says {@code __hash__ = None};
     * a value of this type refuses the hash the same way, and the type's dictionary carries the
     * {@code None} that {@code collections.abc.Hashable} reads.
     */
    public static final PyType CMP_KEY =
            builtin("K").filedUnder("functools.K");

    /** {@code functools.partial}: a callable with some of its arguments already bound. */
    public static final PyType PARTIAL =
            builtin("partial").filedUnder("functools.partial");

    /**
     * {@code _functools._PlaceholderType}: the type of {@code functools.Placeholder}.
     *
     * <p>The reference files it under {@code _functools} while {@code functools} re-exports the
     * singleton, and the C type refuses subclassing; the singleton's identity is what a partial's
     * argument list is matched against.
     */
    public static final PyType PLACEHOLDER_TYPE =
            builtin("_PlaceholderType").filedUnder("_functools._PlaceholderType");

    /** {@code _contextvars.Context}: the mapping a callable runs in. */
    public static final PyType CONTEXT =
            builtin("Context").filedUnder("_contextvars.Context");

    /** {@code _contextvars.ContextVar}: the name a value is looked up by in the current context. */
    public static final PyType CONTEXT_VAR =
            builtin("ContextVar").filedUnder("_contextvars.ContextVar");

    /** {@code _contextvars.Token}: the undo of one {@code ContextVar.set}. */
    public static final PyType CONTEXT_TOKEN =
            builtin("Token").filedUnder("_contextvars.Token");

    /**
     * {@code Token.MISSING}: the sentinel a token answers before the variable ever held a value.
     *
     * <p>The written-down name keeps the {@code Token.} in front, which is CPython's {@code tp_name}
     * for it: {@code type(token.MISSING)} prints {@code <class 'Token.MISSING'>} while its
     * {@code __module__} is {@code Token} and its {@code __name__} is {@code MISSING}.
     */
    public static final PyType CONTEXT_TOKEN_MISSING =
            builtin("MISSING").filedUnder("Token.MISSING");

    /**
     * {@code _random.Random}: the Mersenne Twister a program seeds and draws from.
     *
     * <p>It is a base type as well as a value type, because {@code random.Random} is written
     * {@code class Random(_random.Random)}; the state stays in Java beside the subclass's dictionary.
     */
    public static final PyType RANDOM =
            builtin("Random")
                    .filedUnder("_random.Random")
                    .documented("Random() -> create a random number generator with its own internal state.");

    /**
     * {@code resource.struct_rusage}: the sixteen counters {@code getrusage} answers with.
     *
     * <p>It is a tuple subclass, like the other two named sequences, and a program may build one from
     * any sixteen-item sequence.
     */
    public static final PyType STRUCT_RUSAGE =
            sequence("resource.struct_rusage")
                    .documented("struct_rusage: Result from getrusage.\n"
                            + "\n"
                            + "This object may be accessed either as a tuple of\n"
                            + "    (utime,stime,maxrss,ixrss,idrss,isrss,minflt,majflt,\n"
                            + "    nswap,inblock,oublock,msgsnd,msgrcv,nsignals,nvcsw,nivcsw)\n"
                            + "or via the attributes ru_utime, ru_stime, ru_maxrss, and so on.")
                    .mutable();

    private String name;

    /** {@link #name} as the one {@code __name__} string this type hands out. */
    private PyStr nameObject;

    /**
     * {@code typing.Generic}: the base every generic class in the standard library is written on.
     *
     * <p>It is the type {@code typing.py} takes from {@code _typing} rather than a class it builds, and
     * that identity is what lets {@code typing._generic_class_getitem} recognise it: {@code Generic[int]}
     * and {@code Generic[]} are refused by comparing against the same object a program holds. It is
     * instantiable and a valid base, both of which {@code typing.Protocol} relies on.
     */
    public static final PyType TYPING_GENERIC =
            builtin("Generic")
                    .filedUnder("typing.Generic")
                    .documented("Abstract base class for generic types.");

    /** {@code typing.TypeVar}: a parameter standing for one type. */
    public static final PyType TYPE_VAR =
            builtin("TypeVar").filedUnder("typing.TypeVar");

    /** {@code typing.ParamSpec}: a parameter standing for a callable's whole signature. */
    public static final PyType PARAM_SPEC =
            builtin("ParamSpec").filedUnder("typing.ParamSpec");

    /** {@code typing.TypeVarTuple}: a parameter standing for any number of types. */
    public static final PyType TYPE_VAR_TUPLE =
            builtin("TypeVarTuple").filedUnder("typing.TypeVarTuple");

    /** {@code typing.ParamSpecArgs}: the {@code P.args} half of a {@code ParamSpec}. */
    public static final PyType PARAM_SPEC_ARGS =
            builtin("ParamSpecArgs").filedUnder("typing.ParamSpecArgs");

    /** {@code typing.ParamSpecKwargs}: the {@code P.kwargs} half of a {@code ParamSpec}. */
    public static final PyType PARAM_SPEC_KWARGS =
            builtin("ParamSpecKwargs").filedUnder("typing.ParamSpecKwargs");

    /** {@code typing.TypeAliasType}: a lazily evaluated name for a type, made by {@code type X = ...}. */
    public static final PyType TYPE_ALIAS_TYPE =
            builtin("TypeAliasType").filedUnder("typing.TypeAliasType");

    /**
     * {@code _typing._ConstEvaluator}: the evaluation function of a type parameter whose value is a
     * constant, which is what {@code TypeVar('T', bound=int)} hands out as {@code evaluate_bound}.
     *
     * <p>The reference's C type cannot be instantiated and cannot be written to, and its instances are
     * callables taking exactly one positional argument — the {@code annotationlib.Format}.
     */
    public static final PyType CONST_EVALUATOR =
            builtin("_ConstEvaluator").filedUnder("_typing._ConstEvaluator").withoutNew();

    /**
     * {@code NoDefaultType}: the type of the one {@code typing.NoDefault} sentinel.
     *
     * <p>Its module is {@code builtins} because that is where the reference files the C type; asking it
     * for an instance answers the sentinel itself rather than building a second one.
     */
    public static final PyType NO_DEFAULT_TYPE = builtin("NoDefaultType")
            .documented("NoDefault is a marker object to indicate that a parameter has no default.");

    /** {@code zlib.Compress}: the state a program feeds through {@code compressobj}. */
    public static final PyType ZLIB_COMPRESS =
            builtin("Compress").filedUnder("zlib.Compress").withoutNew();

    /** {@code zlib.Decompress}: the state a program feeds through {@code decompressobj}. */
    public static final PyType ZLIB_DECOMPRESS =
            builtin("Decompress").filedUnder("zlib.Decompress").withoutNew();

    /**
     * {@code zlib._ZlibDecompressor}: the small decompressor {@code gzip} drives in 3.14.
     *
     * <p>It is the reference's C accelerator over the same zlib state, with one extra bit:
     * {@code needs_input} says whether the next call should bring bytes or just drain output.
     */
    public static final PyType ZLIB_DECOMPRESSOR =
            builtin("_ZlibDecompressor").filedUnder("zlib._ZlibDecompressor").withoutNew();

    /** {@code _bz2.BZ2Compressor}: the state {@code bz2.BZ2Compressor} feeds. */
    public static final PyType BZ2_COMPRESSOR =
            builtin("BZ2Compressor").filedUnder("_bz2.BZ2Compressor");

    /** {@code _bz2.BZ2Decompressor}: the state {@code bz2.BZ2Decompressor} feeds. */
    public static final PyType BZ2_DECOMPRESSOR =
            builtin("BZ2Decompressor").filedUnder("_bz2.BZ2Decompressor");

    /** {@code _lzma.LZMACompressor}: the state {@code lzma.LZMACompressor} feeds. */
    public static final PyType LZMA_COMPRESSOR =
            builtin("LZMACompressor").filedUnder("_lzma.LZMACompressor");

    /** {@code _lzma.LZMADecompressor}: the state {@code lzma.LZMADecompressor} feeds. */
    public static final PyType LZMA_DECOMPRESSOR =
            builtin("LZMADecompressor").filedUnder("_lzma.LZMADecompressor");

    /** {@code _zstd.ZstdCompressor}: the frame writer {@code compression.zstd} drives. */
    public static final PyType ZSTD_COMPRESSOR =
            builtin("ZstdCompressor").filedUnder("_zstd.ZstdCompressor");

    /** {@code _zstd.ZstdDecompressor}: the frame reader {@code compression.zstd} drives. */
    public static final PyType ZSTD_DECOMPRESSOR =
            builtin("ZstdDecompressor").filedUnder("_zstd.ZstdDecompressor");

    /** {@code _zstd.ZstdDict}: a dictionary value, carried as content by this runtime. */
    public static final PyType ZSTD_DICT = builtin("ZstdDict").filedUnder("_zstd.ZstdDict");

    /**
     * {@code _lsprof.Profiler}: the collector {@code cProfile.Profile} is written over.
     *
     * <p>It is a base type because {@code cProfile.Profile} is {@code class Profile(_lsprof.Profiler)}
     * and keeps {@code stats} beside the profiler's own state in the subclass's dictionary.
     */
    public static final PyType PROFILER = builtin("Profiler").filedUnder("_lsprof.Profiler");

    /** {@code _hashlib.HASH}: a fixed-length digest object. */
    public static final PyType HASH = builtin("HASH").filedUnder("_hashlib.HASH").withoutNew();

    /**
     * {@code _hashlib.HASHXOF}: a digest object whose length the caller chooses.
     *
     * <p>It is a subclass of {@link #HASH} in the reference — {@code HASHXOF.__mro__} is
     * {@code (HASHXOF, HASH, object)} — and {@code test_hashlib} leans on that: the OpenSSL
     * extendable-output objects are {@code isinstance(..., HASH)} and their {@code size_t} digest
     * length is skipped by the overflow test, while only {@code _sha3}'s own shake types reach it.
     */
    public static final PyType HASHXOF =
            subclass("HASHXOF", HASH).filedUnder("_hashlib.HASHXOF").withoutNew();

    /** {@code _hashlib.HMAC}: the keyed digest {@code hmac.new} wraps. */
    public static final PyType HMAC = builtin("HMAC").filedUnder("_hashlib.HMAC").withoutNew();

    /** {@code _hmac.HMAC}: the same keyed digest as {@code _hmac.new} answers, a class of its own. */
    public static final PyType HMAC_BUILTIN =
            builtin("HMAC").filedUnder("_hmac.HMAC").withoutNew();

    /** {@code _md5.md5}: the type of what {@code _md5.md5()} makes. */
    public static final PyType MD5 = builtin("md5").filedUnder("_md5.md5").withoutNew();

    /** {@code _sha1.sha1}: the type of what {@code _sha1.sha1()} makes. */
    public static final PyType SHA1 = builtin("sha1").filedUnder("_sha1.sha1").withoutNew();

    /** {@code _sha2.SHA224Type}: the type of what {@code _sha2.sha224()} makes. */
    public static final PyType SHA224_TYPE =
            builtin("SHA224Type").filedUnder("_sha2.SHA224Type").withoutNew();

    /** {@code _sha2.SHA256Type}: the type of what {@code _sha2.sha256()} makes. */
    public static final PyType SHA256_TYPE =
            builtin("SHA256Type").filedUnder("_sha2.SHA256Type").withoutNew();

    /** {@code _sha2.SHA384Type}: the type of what {@code _sha2.sha384()} makes. */
    public static final PyType SHA384_TYPE =
            builtin("SHA384Type").filedUnder("_sha2.SHA384Type").withoutNew();

    /** {@code _sha2.SHA512Type}: the type of what {@code _sha2.sha512()} makes. */
    public static final PyType SHA512_TYPE =
            builtin("SHA512Type").filedUnder("_sha2.SHA512Type").withoutNew();

    /**
     * The type of what this runtime's {@code _sha2.sha512_224} makes.
     *
     * <p>The reference's {@code _sha2} has no constructor for the two SHA-512/t digests at all, so this
     * pair of types is an addition rather than a copy; the naming follows its four siblings.
     */
    public static final PyType SHA512_224_TYPE =
            builtin("SHA512_224Type").filedUnder("_sha2.SHA512_224Type").withoutNew();

    /** The type of what this runtime's {@code _sha2.sha512_256} makes; see {@link #SHA512_224_TYPE}. */
    public static final PyType SHA512_256_TYPE =
            builtin("SHA512_256Type").filedUnder("_sha2.SHA512_256Type").withoutNew();

    /**
     * {@code _sha3.sha3_224}: this one is the constructor and its own instance type, as the reference's
     * HACL modules write them.
     */
    public static final PyType SHA3_224 = builtin("sha3_224").filedUnder("_sha3.sha3_224");

    /** {@code _sha3.sha3_256}; see {@link #SHA3_224}. */
    public static final PyType SHA3_256 = builtin("sha3_256").filedUnder("_sha3.sha3_256");

    /** {@code _sha3.sha3_384}; see {@link #SHA3_224}. */
    public static final PyType SHA3_384 = builtin("sha3_384").filedUnder("_sha3.sha3_384");

    /** {@code _sha3.sha3_512}; see {@link #SHA3_224}. */
    public static final PyType SHA3_512 = builtin("sha3_512").filedUnder("_sha3.sha3_512");

    /** {@code _sha3.shake_128}: the extendable-output constructor; see {@link #SHA3_224}. */
    public static final PyType SHAKE_128 = builtin("shake_128").filedUnder("_sha3.shake_128");

    /** {@code _sha3.shake_256}; see {@link #SHAKE_128}. */
    public static final PyType SHAKE_256 = builtin("shake_256").filedUnder("_sha3.shake_256");

    /** {@code _blake2.blake2b}: the 64-bit BLAKE2 type, which is its own constructor. */
    public static final PyType BLAKE2B = builtin("blake2b").filedUnder("_blake2.blake2b");

    /** {@code _blake2.blake2s}: the 32-bit BLAKE2 type, which is its own constructor. */
    public static final PyType BLAKE2S = builtin("blake2s").filedUnder("_blake2.blake2s");

    /**
     * The name this type is written down with, which is CPython's {@code tp_name}.
     *
     * <p>It is the same as {@link #name} for every type except a named sequence, whose declared name carries
     * the module in front of it: {@code sys.version_info} is what {@code repr(type(x))}, what
     * {@code descriptor 'major' for 'sys.version_info' objects doesn't apply to a 'int' object} and what
     * {@code cannot create 'sys.version_info' instances} all print, while {@code __name__} is the half after
     * the dot. A Java type's declared name is its class name and has dots in it already, which is why this
     * field copies {@link #name} rather than splitting it.
     */
    private String filedName;

    /**
     * The module a type belongs to when its written-down name carries no dot, or null where the dot says it.
     *
     * <p>{@link #filedName} carries the module for the static types CPython writes with a dotted
     * {@code tp_name} — {@code sys.version_info}. An enumeration declared in a module's Python code is
     * the other way round: its {@code tp_name} is the bare name {@code Format}, what a message quotes,
     * and the module comes from the {@code __module__} its class body set. This field is that second
     * source, read by {@link #moduleName()} before the dot in {@link #filedName}.
     */
    private String moduleName;

    /** Whether calling this type is refused the way an empty {@code tp_new} is; see {@link #withoutNew}. */
    private boolean withoutInstances;

    /**
     * Whether this type's values are enumeration members rather than instances.
     *
     * <p>One type sets it: {@code annotationlib.Format}, whose {@code repr} the reference answers as
     * {@code <enum 'Format'>} because the word comes from {@code EnumMeta.__repr__} and not from
     * {@code type_repr}. Nothing else in the runtime is an enumeration yet.
     */
    private boolean enumeration;

    /** The bits above that this type declares for itself; see {@link #hasFeature}. */
    private int features;

    /**
     * The sentence this type answers {@code __doc__} with, or null where it declares none.
     *
     * <p>CPython keeps this text in the type's own dictionary as the {@code __doc__} entry of a static
     * type, which is what makes {@code BaseExceptionGroup.__doc__} a sentence while {@code
     * ExceptionGroup.__doc__} is {@code None} — the second type declares no doc of its own, and
     * {@code type_get_doc} answers {@code None} rather than walking up to the first one it can find. A class
     * Python wrote is still answered from its namespace, before this field, but the field holds a copy of
     * what its body said: {@code type_get_text_signature} reads it for every type, heap or not, which is how
     * a class whose docstring opens with an argument table reports that table while {@code __doc__} and the
     * dictionary keep the string whole.
     */
    private String doc;

    /**
     * The one base this type has.
     *
     * A built-in type's base is {@code object} and an exception class's is the exception it derives
     * from. For a class built by the class system this is {@code __base__} — the first of its bases —
     * and the lookup that matters is {@link #mro()}, which a class computes once when it is built and
     * stores here.
     *
     * <p>Not final because {@code C.__bases__ = (...)} gives a class a new first base: CPython moves
     * {@code tp_base} and recomputes the order, and the pointer below is the same one.
     */
    private PyType parent;

    /**
     * The names written onto a heap type after it was built, or null for a static one.
     *
     * <p>CPython's structseq types made by {@code PyStructSequence_NewType} are heap types, so a program
     * may set an attribute on the class itself — {@code type(t).refcyle = t} is the reference cycle
     * {@code gh-122527} guards against. A static built-in has nowhere to put such a name and refuses the
     * write; {@link #mutable()} is how the kinds the reference builds at run time say which they are.
     */
    private java.util.Map<String, PyObject> written;

    /**
     * This type's lookup order, or null while it is still only the parent chain.
     *
     * Package-visible because a class built by {@link Classes} arrives with its linearization already
     * computed: C3 is not a walk up {@link #parent}, and asking for it twice would give two different
     * arrays for the same class.
     */
    PyType[] order;

    /**
     * Whether {@link #order} is being asked of a metatype right now, CPython's {@code TP_MRO_NULL} while
     * {@code type_new_set_mro} runs: {@code cls.__mro__} answers {@code None} for that window only.
     */
    private boolean filingOrder;

    /**
     * The bases as more than a parent, which only {@code ExceptionGroup} among the built-ins has; null for
     * every type whose inheritance a single {@link #parent} pointer describes.
     */
    private PyType[] declaredBases;

    /**
     * The dictionary this type's values inherit their members from, as one object kept for as long as
     * the type lives.
     *
     * <p>CPython's {@code tp_dict} is the same pointer for the whole life of a static type, and that is
     * what makes {@code int.__dict__ == int.__dict__} true while {@code int.__dict__ is int.__dict__} is
     * false: the read makes a new {@link PyMappingProxy} over the one dictionary, and two of those compare
     * by the mapping underneath them. Built lazily because the tables are written in the order {@link
     * TypeDict} declares them, which is after the types themselves.
     */
    private PyDict namespace;

    /**
     * Protected because a type declared outside this package has to be able to name its parent:
     * {@code PyJavaType} in the interop module is a {@code PyType} like any other, and the seam that
     * lets it exist is this constructor rather than a copy of the dispatch above it.
     */
    protected PyType(String name, PyType parent) {
        this.name = name;
        this.filedName = name;
        this.parent = parent;
        MADE.add(this);
    }

    /** The types this runtime has made, for {@code X.__subclasses__()} to pick its children out of. */
    static PyType[] children() {
        return MADE.toArray(new PyType[0]);
    }

    /**
     * A built-in type: an instance of {@code type} whose values descend from {@code object}.
     *
     * Package-private so that a runtime object outside the core types above — the text stream
     * {@code sys.stdout} is, for one — can declare its own rather than borrow {@link #declare}, whose
     * named parent is the point of that call.
     */
    static PyType builtin(String name) {
        PyType type = new PyType(name, OBJECT);
        type.type = TYPE;
        return type;
    }

    /** A built-in type that is a subclass of another one, which {@code bool} and {@code int} are. */
    private static PyType subclass(String name, PyType parent) {
        PyType type = new PyType(name, parent);
        type.type = TYPE;
        return type;
    }

    /**
     * A named sequence, declared by the dotted name CPython writes it down with.
     *
     * <p>{@code sys.version_info} is the whole of the point: the type is a {@code tuple} that reports a
     * name of its own, and the two halves of that name are used for different questions. Python reads the
     * last half as {@code __name__} and {@code __qualname__}, and the first as {@code __module__}, while a
     * message about the type quotes the name in full — including in {@code <class 'sys.version_info'>}.
     */
    private static PyType namedSequence(String filedName) {
        return sequence(filedName).withoutNew();
    }

    /**
     * A tuple subclass filed under a dotted name, which {@link #namedSequence} makes unconstructible and
     * {@code time.struct_time} leaves callable.
     */
    private static PyType sequence(String filedName) {
        PyType type = new PyType(tailOf(filedName), TUPLE);
        type.filedName = filedName;
        type.type = TYPE;
        return type;
    }

    /** The half of a dotted name after the last dot, which is what Python calls the type. */
    private static String tailOf(String filedName) {
        int dot = filedName.lastIndexOf('.');
        return dot < 0 ? filedName : filedName.substring(dot + 1);
    }

    /** A built-in type named for its own parent, which is how an exception class and a dict view arrive. */
    static PyType declare(String name, PyType parent) {
        return subclass(name, parent);
    }

    /**
     * The type's own doc, declared where the type is.
     *
     * <p>A built-in type's sentence is written down beside its declaration, and a class Python wrote is
     * copied here once, at the build: {@code type_new_impl} keeps the {@code __doc__} its body collected when
     * that name holds a string and nothing at all when it holds anything else, and {@code type_set_doc} never
     * writes the field again. That is why {@code C.__doc__ = text} moves the namespace and the read of the
     * name but not the table {@link TypeDict} cuts out of this field.
     */
    PyType documented(String text) {
        doc = text;
        return this;
    }

    /**
     * The dotted name CPython writes a built-in down with when it is not one of the {@code builtins}.
     *
     * <p>{@code types.GenericAlias} is the only one here so far: the type's bare name is what Python reads
     * as {@code __name__}, and the half before the dot is what it reads as {@code __module__} — which is
     * how {@code type(list[int])} can be named correctly without the {@code types} module existing.
     */
    PyType filedUnder(String dotted) {
        filedName = dotted;
        return this;
    }

    /**
     * The module this type answers for {@code __module__} when its written-down name does not say it.
     *
     * <p>Everything the dot in {@link #filedName} is used for keeps working — a message still quotes the
     * bare name — while {@code __module__} answers this instead of {@code builtins}.
     */
    PyType inModule(String module) {
        moduleName = module;
        return this;
    }

    /** Marks this type as an enumeration, so its {@code repr} reads {@code <enum 'Format'>}. */
    PyType enumeration() {
        enumeration = true;
        return this;
    }

    /**
     * {@code Py_TPFLAGS_DISALLOW_INSTANTIATION}: this type's {@code tp_new} is a null pointer.
     *
     * <p>A type declared this way exists only as what another class's work hands out — {@code
     * sys.version_info}, the three windows a dict opens, the cursors that walk a sequence, a hash table or a
     * code object's locations, and the seven kinds the class system is made of, from {@code
     * builtin_function_or_method} and {@code method-wrapper} down to the five descriptors. The
     * refusal comes before any argument is read, and every route reaches it from the same slot: {@code
     * type_call} looks at the slot before it looks at the arguments, and {@code object_new} and {@code
     * tp_new_wrapper} look at it for the class they were handed — which is how {@code dict_keys()}, {@code
     * object.__new__(dict_keys)} and {@code dict_keys.__new__(dict_keys)} all say {@code cannot create
     * 'dict_keys' instances}.
     */
    PyType withoutNew() {
        withoutInstances = true;
        return this;
    }

    /**
     * Gives this type a dictionary of its own, the way a heap type has one.
     *
     * <p>Only the sequence types the reference builds with {@code PyStructSequence_NewType} take this:
     * {@code time.struct_time}, {@code os.stat_result} and their neighbours are heap types whose class
     * accepts a later attribute write, while {@code sys.version_info} is static and refuses it.
     */
    PyType mutable() {
        written = new java.util.concurrent.ConcurrentHashMap<>();
        return this;
    }

    /**
     * The pattern bits this type declares, named where the type is.
     *
     * <p>Only a built-in arrives with them from its declaration; a class statement acquires them through
     * {@code __abc_tpflags__}, which {@code _collections_abc} writes on {@code Sequence} and
     * {@code Mapping} — see {@link #addingFeatures(int)}.
     */
    PyType flagged(int bits) {
        features = bits;
        return this;
    }

    /**
     * The bits a class body asked for through {@code __abc_tpflags__}, which is how {@code
     * _collections_abc} gives {@code Sequence} the sequence bit and {@code Mapping} the mapping bit.
     */
    PyType addingFeatures(int bits) {
        features |= bits;
        return this;
    }

    /**
     * The pattern kind this type answers, taken from the first class in its MRO that declares one.
     *
     * <p>CPython materializes {@code Py_TPFLAGS_SEQUENCE} and {@code Py_TPFLAGS_MAPPING} when the class
     * is made, copying whichever pair its first flag-carrying base has, so a class writing two bases —
     * {@code class M(dict, Sequence)} — is a mapping and not both. Walking to the first class that
     * declares either bit answers the same question without a second field, and it also lets a class
     * registered through {@code abc.register} pass the bit down to its existing and future subclasses:
     * the registered class is in their MRO.
     */
    int patternBits() {
        for (PyType type : mro()) {
            int bits = type.features & (SEQUENCE | MAPPING);
            if (bits != 0) {
                return bits;
            }
        }
        return 0;
    }

    /**
     * {@code PyType_HasFeature}: this type, or one it descends from, declares the bit.
     *
     * <p>The walk is the inheritance rather than a lookup of this type's own field, and it matters for
     * {@code bool}: {@code bool} declares nothing and carries {@link #MATCH_SELF} because {@code int}
     * does, which is what lets {@code case bool(flag)} hand back the {@code True}. A built-in's order is
     * its parent chain, so this is the same walk {@link #mro()} makes for a member.
     */
    boolean hasFeature(int bit) {
        for (PyType type : mro()) {
            if ((type.features & bit) != 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * A built-in type declared over more bases than one parent pointer can carry, which is exactly
     * {@code ExceptionGroup}: CPython makes it with {@code PyErr_NewException} over {@code
     * (BaseExceptionGroup, Exception)}, so its {@code __base__} is the first of those while its order is
     * the C3 merge of both. The merge is {@link Classes#linearize}, the same one a class statement runs —
     * a static type is not exempt from it, and hand-writing the order here would be a second answer to the
     * same question.
     */
    static PyType declare(String name, PyType... bases) {
        PyType type = new PyType(name, bases[0]);
        type.type = TYPE;
        if (bases.length > 1) {
            type.declaredBases = bases;
            type.order = Classes.linearize(type, PyTuple.of(bases));
        }
        return type;
    }

    public final String name() {
        return name;
    }

    /**
     * {@code __name__} as the object CPython's heap type stores in {@code ht_name}.
     *
     * <p>{@code type_name} hands the same string back on every read, so {@code C.__name__ is
     * C.__name__} holds and code that matches a name by identity — {@code inspect.classify_class_attrs}
     * does — finds {@code __name__} in the class it belongs to.
     */
    PyStr nameObject() {
        PyStr held = nameObject;
        if (held == null) {
            held = nameObject = PyStr.of(name);
        }
        return held;
    }

    /**
     * The name a message about this type quotes: {@code sys.version_info}, {@code tuple}, {@code int},
     * {@code java.util.ArrayList}.
     *
     * <p>CPython's {@code PyErr_Format} calls that name {@code tp_name} and reaches for it in every
     * complaint that identifies a type from outside — a failed read, a refused write, a comparison neither
     * side answers, a format spec no {@code __format__} takes. {@link #name()} is the answer for
     * {@code __name__}, and for everything except a named sequence the two are the same string.
     */
    public final String filedName() {
        return filedName;
    }

    /** Whether this type can be called at all, which is CPython's empty {@code tp_new}. */
    final boolean declaresNoInstances() {
        return withoutInstances;
    }

    /**
     * {@code Point.__name__ = 'Other'}, which a class built by Python is allowed to do to itself.
     *
     * <p>Package-private because a built-in type's name is not the runtime's to change: CPython refuses
     * that on the type, and {@link #setAttr} here is the place that says so.
     */
    void setName(String name) {
        this.name = name;
        this.nameObject = null;
        // CPython writes the new name into `tp_name` itself, so a renamed class is named by the new
        // string in every message as well as in `__name__`. Only a named sequence keeps the two apart,
        // and no sequence is a class Python wrote.
        this.filedName = name;
    }

    /**
     * How an uncaught exception of this class is named.
     *
     * CPython qualifies a class that does not live in {@code builtins} — {@code mymodule.Error} — and
     * a Java exception is never in {@code builtins}, so {@code java.lang.IllegalStateException} is the
     * answer the interop layer has to be able to give. A builtin type keeps its bare name.
     */
    public String qualifiedName() {
        return name;
    }

    public final PyType parent() {
        return parent;
    }

    /**
     * The other half of {@code tp_base}: what {@code C.__bases__ = (...)} writes before the order is
     * recomputed.
     *
     * <p>Package-private because only {@link Classes#setBases} moves it, and only after the new tuple
     * has passed every check CPython makes first.
     */
    void setParent(PyType value) {
        parent = value;
    }

    /**
     * CPython's {@code tp_dictoffset != 0}: whether a value of this type keeps attributes of its own.
     *
     * <p>{@link Classes} asks this of the base before deciding whether the class it is building files a
     * {@code __dict__} descriptor, because the name belongs to the class that <em>introduces</em> the
     * storage: a derived class writes neither name and its values still have a dictionary, which the
     * attribute walk finds by going up. A built-in type answers where this runtime really does keep one —
     * {@code type}, whose values are classes and so have a namespace, {@code module} and {@code function},
     * whose attributes are dictionary entries, and the exception family, which carries {@code e.x = 1} — and
     * {@code object} itself answers where CPython does: the root has no dictionary, which is why {@code
     * object().__dict__} is the {@code AttributeError} it is. {@link GenericAttributes} asks the same
     * question before it writes a name it found nowhere on the class.
     *
     * <p>The two wrappers join the four because {@code funcobject.c} gives both a {@code tp_dictoffset},
     * which is where {@code functools_wraps} files the wrapped callable's {@code __module__}, {@code
     * __name__}, {@code __qualname__} and {@code __doc__} as the wrapper's own — the four names {@code
     * staticmethod(f).__dict__} holds after one call of {@code sm_init}. {@code property} is the third of
     * the family and keeps none: its struct has no dictionary, which is why {@code p.__dict__} is the
     * {@code AttributeError} it is while {@code p.fget} is a field.
     *
     * <p>The text stream joins them last, and is the only one of these a program never makes for itself:
     * {@code _io} gives every stream a dictionary, and the interpreter's own stream creation files
     * {@code mode} in it before the object reaches {@code sys}. That entry is where {@code s.mode} is read
     * from — no member of that name is declared for the type — and so where a program can write it. See
     * {@link PyStream}.
     */
    boolean hasValueDict() {
        return this == TYPE
                || this == MODULE
                || this == FUNCTION
                || this == STATIC_METHOD
                || this == CLASS_METHOD
                || this == PyStream.TYPE
                || this == BUFFERED_READER
                || this == BUFFERED_WRITER
                || this == BUFFERED_RANDOM
                || this == FILE_IO
                // `_io.BytesIO` is the other stream that keeps a dictionary: `BytesIO().name = 'x'` is
                // what `tarfile` writes on the buffer it hands `gzip`, and `__getstate__` reports it.
                || this == BYTES_IO
                // `_io.StringIO` keeps one too: `memio.foo = 42` is what the pickling tests file
                // beside the buffer, and `__getstate__` reports it as the fourth item.
                || this == STRING_IO
                || this == IO_BASE
                || this == TEXT_IO_BASE
                || this == RAW_IO_BASE
                || this == BUFFERED_IO_BASE
                || this == NAMESPACE
                || matches(ExceptionTypes.BASE_EXCEPTION);
    }

    /**
     * CPython's {@code tp_weaklistoffset != 0}, the same question about the list of weak references whose
     * visible half is the {@code __weakref__} descriptor.
     *
     * <p>{@code type} is the one built-in here with such a list, which is why {@code class M(type)} files
     * neither name, and {@code ExceptionGroup} is the one exception with one — the reference interpreter
     * gives the list to that class alone, so a class under it files no {@code __weakref__} of its own
     * while a class under {@code Exception} still introduces the list for itself. A plain class keeps the
     * answer of whichever class in its order first introduced it, which {@link PyClass} stores.
     */
    boolean hasWeakRefList() {
        return this == TYPE
                || this == ExceptionTypes.EXCEPTION_GROUP
                || this == LOCAL
                // `partialobject.c` gives the type a weak list, which is what `test_functools`'s
                // `test_weakref` takes a reference through.
                || this == PARTIAL
                // `types.GenericAlias` carries a managed weak list, which a Python subclass inherits —
                // `_collections_abc._CallableGenericAlias` is weak-referenceable because of it.
                || this == GENERIC_ALIAS;
    }

    /**
     * The order this type's members are looked up in: itself, then its bases, then {@code object}.
     *
     * A built-in type has only the chain its parents declare, and that is already C3's answer for a
     * single base — {@code bool}, {@code int}, {@code object}. The one built-in with two bases is
     * {@code ExceptionGroup}, whose order {@link #declare(String, PyType...)} linearizes here rather than
     * walking a parent pointer. A class built by the class system arrives with its linearization in {@link
     * #order}, computed once because multiple inheritance cannot be walked as a parent pointer and because
     * {@code X.__mro__ is X.__mro__} has to keep being the same order.
     *
     * <p>The array is the type's own and is shared with every caller: read it, do not change it.
     */
    public PyType[] mro() {
        if (order == null) {
            java.util.List<PyType> chain = new java.util.ArrayList<>();
            for (PyType type = this; type != null; type = type.parent) {
                chain.add(type);
            }
            order = chain.toArray(new PyType[0]);
        }
        return order;
    }

    /**
     * Whether the order is being asked of a metatype right now, CPython's {@code TP_MRO_NULL} window.
     *
     * <p>During the custom {@code mro} call CPython's {@code tp_mro} is still {@code NULL}, so
     * {@code cls.__mro__} is {@code None} and {@code type.mro(cls)} recomputes the order from the bases
     * instead of caching a parent chain the class may no longer have. Every type outside that window
     * answers through {@link #mro()}, which builds and files the parent chain when none was filed.
     */
    final boolean filingOrder() {
        return filingOrder;
    }

    final void filingOrder(boolean filing) {
        filingOrder = filing;
    }

    /**
     * {@code int.__name__}, {@code int.__base__}, {@code int.bit_length}.
     *
     * A method reached through the type rather than through one of its values is a
     * {@link PyMethodDescriptor}, the same object CPython keeps in the type's own dictionary: it takes
     * the value as its first argument, which is what makes {@code str.upper("abc")} and
     * {@code sorted(words, key=str.lower)} answer.
     *
     * <p>A type has the methods it inherits as well as the ones it declares, so the lookup walks
     * {@link #mro()} and stops at the first table that defines the name — which is why
     * {@code bool.bit_length} is {@code int.bit_length} and not an {@code AttributeError}.
     *
     * <p>The names that are not methods at all — {@code __name__}, {@code __base__}, {@code __mro__} —
     * are answered above, as CPython answers them from {@code type}'s getset descriptors; everything
     * else, including the class-system members, goes through {@link #classMember}.
     */
    @Override
    public PyObject getAttr(String attribute) {
        if (enumeration && attribute.equals("__members__")) {
            return PyMappingProxy.of(PyFormat.members());
        }
        return switch (attribute) {
            case "__name__" -> nameObject();
            case "__qualname__" -> PyStr.of(name);
            case "__module__" -> PyStr.of(moduleName());
            case "__doc__" -> TypeDict.docOf(this);
            case "__base__" -> parent == null ? PyNone.INSTANCE : parent;
            case "__bases__" -> parent == null ? PyTuple.EMPTY : PyTuple.of(bases());
            case "__mro__" -> filingOrder ? PyNone.INSTANCE : PyTuple.of(mro());
            case "__class__" -> type;
            case "__dict__" -> PyMappingProxy.of(namespace());
            default -> classMember(attribute);
        };
    }

    /**
     * The dictionary this type declares, as the one object a hundred reads of {@code __dict__} share.
     *
     * <p>Two sources, in this order: the members {@link TypeDict} keeps for the types the class system is
     * built on and for the exception family, then the {@link Members} table a built-in value class
     * compiles in. A type with neither — one of the iterators whose members this runtime does not have —
     * gets an empty dictionary, which is why {@code len(line_iterator.__dict__)} is shorter than
     * CPython's. {@link PyClass} answers this with the namespace its class statement filled.
     */
    PyDict namespace() {
        if (namespace == null) {
            namespace = TypeDict.declared(this);
        }
        return namespace;
    }

    /** The sentence this type answers {@code __doc__} with, or null where it declares none. */
    String docText() {
        return doc;
    }

    /**
     * The module a built-in type belongs to, which {@code type} takes from the name it is written down
     * as rather than from a dictionary.
     *
     * <p>A static type keeps no {@code __module__} of its own, so CPython's {@code type_module} splits
     * {@code tp_name} on its <em>last</em> dot and answers {@code builtins} where there is no dot to
     * split — which is what puts {@code datetime.date} in {@code datetime} and
     * {@code sys.version_info} in {@code sys}, however many dots the name carries before its tail.
     * A class Python wrote is not reached here: its own namespace holds the name, and
     * {@link PyClass#getAttr} asks that first.
     */
    String moduleName() {
        if (moduleName != null) {
            return moduleName;
        }
        int dot = filedName.lastIndexOf('.');
        return dot < 0 ? "builtins" : filedName.substring(0, dot);
    }

    /** The {@code module.qualname} that the default {@code object.__repr__} prints. */
    String displayName() {
        String module = moduleName();
        String qualified = dottedName();
        return "builtins".equals(module) ? qualified : module + "." + qualified;
    }

    /**
     * The bases this type is declared over. One for every built-in but {@code ExceptionGroup}, which
     * CPython creates over {@code (BaseExceptionGroup, Exception)} and which therefore cannot be a parent
     * pointer twice.
     *
     * <p>Package-private because {@code __bases__} and {@code X.__subclasses__()} both read it: the first
     * answers a tuple of these, and the second asks which classes name this one among them.
     */
    PyType[] bases() {
        if (declaredBases != null) {
            return declaredBases;
        }
        return parent == null ? new PyType[0] : new PyType[] {parent};
    }

    /**
     * {@code X.name} in CPython's {@code _Py_type_getattro_impl} order: a data descriptor of the
     * metatype owns the name, then this type and its bases, then the metatype's other members.
     *
     * <p>A metatype member that writes without binding — {@code __set__} with no {@code __get__} — does
     * not own the read: CPython asks only when it has a getter ({@code f != NULL && PyDescr_IsData}), so
     * {@code test_set_and_no_get}'s {@code X.a = 42} outranks a metatype descriptor that could only
     * write it.
     *
     * <p>The middle step reads with no receiver and the last two with the class as the receiver, and that
     * difference is what a program sees. A class whose own order holds {@code type} — anything built by
     * {@code type}, and any metaclass — finds the member there and gets it back unbound, so
     * {@code Meta.mro()} complains about an unbound method; a class whose order does not, like {@code int}
     * or {@code Plain}, is left with the metatype step and gets the same method bound to itself, which is
     * why {@code Plain.mro()} answers.
     *
     * @return the attribute, or {@link PyNotImplemented} when neither this type's order nor the
     *     metatype's names it, which is what {@link Slots#getAttr} turns into the complaint about a type
     *     object having no such attribute
     */
    final PyObject classMember(String attribute) {
        PyObject metaData = Specials.dataDescriptor(type, attribute);
        if (metaData != null && Descriptors.binds(metaData)) {
            return Descriptors.get(metaData, this, type);
        }
        PyObject fromMeta = Specials.member(type, attribute);
        PyObject declared = Specials.member(this, attribute);
        if (declared != null) {
            return Descriptors.get(declared, null, this);
        }
        if (written != null) {
            PyObject stored = written.get(attribute);
            if (stored != null) {
                return stored;
            }
        }
        return fromMeta == null
                ? Slots.DECLINED
                : Descriptors.get(fromMeta, this, type);
    }

    /**
     * The name a member of this class reports itself with.
     *
     * <p>{@code Outer.Inner.__init_subclass__() takes no keyword arguments} is worded with this rather
     * than with {@code __name__}, because CPython builds the qualified name of a bound {@code METH_CLASS}
     * method out of the class it bound to — {@code type->tp_qualname}, {@code __qualname__} in Python.
     */
    String dottedName() {
        return name;
    }

    /**
     * {@code int.x = 1}.
     *
     * <p>A built-in type's members are compiled in, so there is nowhere to put the value and CPython
     * says that rather than reporting a missing attribute. {@link PyClass} overrides both this and
     * {@link #delAttr} because a class does have a dictionary to write into.
     */
    @Override
    public PyObject setAttr(String attribute, PyObject value) {
        if (written != null) {
            written.put(attribute, value);
            return PyNone.INSTANCE;
        }
        throw Slots.typeError(
                "cannot set '%s' attribute of immutable type '%s'", attribute, filedName);
    }

    /**
     * {@code del int.x}, which CPython refuses with the <em>setting</em> sentence: a delete is a set to
     * nothing and reaches the same gate at the top of {@code type.__setattr__}, before any name is looked
     * up. {@code del int.__class__} is what this slice found reading the wording back wrong.
     */
    @Override
    public PyObject delAttr(String attribute) {
        if (written != null) {
            written.remove(attribute);
            return PyNone.INSTANCE;
        }
        throw Slots.typeError(
                "cannot set '%s' attribute of immutable type '%s'", attribute, filedName);
    }

    /**
     * A built-in type takes every write itself, and {@code __class__} is no exception.
     *
     * <p>CPython's {@code type.__setattr__} refuses a write to a non-heap type before it looks the name up
     * anywhere, which is why {@code del int.__class__} complains about the immutable type rather than
     * about a name {@code object} answers for every other value. {@link PyClass} lifts this, because a
     * class Python built passes that gate and does reach the getset.
     */
    @Override
    boolean filedByItsClass(String name) {
        return true;
    }

    /**
     * Python {@code isinstance} for the builtin types: a walk of {@link #mro()}, by identity. A
     * {@code PyInt} is not an instance of {@code PyFloat}, so {@code int} and {@code float} are
     * unrelated here even though the numeric tower treats a value of one as acceptable to the other.
     */
    public boolean matches(PyType other) {
        for (PyType candidate : mro()) {
            if (candidate == other) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code isinstance(value, self)}: the question asked of the type that has to answer it.
     *
     * <p>It is a method on the required type rather than a walk the caller performs, because a Java
     * class has interfaces and several supertypes — {@code isinstance(x, java.io.Serializable)} is true
     * with no parent pointer leading there — and because the answer for a Python value can depend on
     * whether that value is acceptable where the class is expected, which only the class's own type
     * can judge.
     */
    public boolean instanceOf(PyObject value) {
        return value.getType().matches(this);
    }

    /**
     * {@code ValueError("x")}, {@code list(range(3))} — a type is its own constructor.
     *
     * <p>A class is called through its metatype first, which is {@code slot_tp_call} doing the work of
     * {@code Py_TYPE(cls)->tp_call}: a metaclass that declares {@code __call__} owns every call of every
     * class it built, and reaches ordinary construction only by asking for it — {@code type.__call__(cls,
     * *args)} — because that call comes back to {@link Classes#typeCall} and not here. A class whose
     * metatype is {@code type} has no such declaration to find, since {@code type}'s own {@code __call__}
     * is the slot this method is standing in for, and the {@link Specials} lookup reads only the
     * namespaces of classes Python wrote.
     */
    @Override
    public PyObject call(PyObject[] args, PyTuple kwNames) {
        PyObject declared = Specials.invoke(this, "__call__", args, kwNames);
        if (declared != Slots.DECLINED) {
            return declared;
        }
        return Classes.typeCall(this, args, kwNames);
    }

    /** A class is always callable: {@code tp_call} of {@code type} is {@code type_call}. */
    @Override
    public boolean isCallable() {
        return true;
    }

    /**
     * {@code C[key]}: the two questions {@code PyObject_GetItem} puts to a class, in its order.
     *
     * <p>A {@code __getitem__} on the metatype is answered before {@code __class_getitem__}, because the
     * first is a real {@code mp_subscript} slot and the special case for classes in the generic
     * {@code PyObject_GetItem} only runs when the type has no subscript of its own. Nothing here is
     * subscriptable by itself: a refusal leaves {@link Slots#getItem} to word it as {@code type 'C' is not
     * subscriptable}, which is what CPython says for {@code int[int]}. The two built-in families that do
     * answer — {@code list[int]} and {@code tuple[int, str]} — file a {@code __class_getitem__} and hand
     * back a {@link PyGenericAlias}; {@code type[int]} is the one class CPython answers from the special
     * case in {@code PyObject_GetItem} ({@code abstract.c:184}), which is checked here for the same reason
     * and only for {@code type} itself — a subclass of it, {@code M[int]}, is refused like any other.
     */
    @Override
    public PyObject getItem(PyObject key) {
        if (this == TYPE) {
            return PyGenericAlias.of(this, key);
        }
        if (enumeration) {
            PyObject member = PyFormat.members().get(key);
            if (member == null) {
                throw Slots.keyError(key);
            }
            return member;
        }
        PyObject fromMeta = Specials.invoke(this, "__getitem__", key);
        if (fromMeta != Slots.DECLINED) {
            return fromMeta;
        }
        PyObject generic = getAttr("__class_getitem__");
        // `__class_getitem__ = None` is how a class turns subscription off: the slot is empty, so the
        // refusal is the ordinary "type 'C' is not subscriptable" rather than a call of `None`.
        return generic == Slots.DECLINED || generic == PyNone.INSTANCE
                ? Slots.DECLINED
                : Slots.call(generic, new PyObject[] {key}, null);
    }

    /**
     * The metatype half of an enumeration: {@code len(Format)}, {@code iter(Format)} and
     * {@code Format.VALUE in Format} are reads of {@code EnumType}, not of {@code type}.
     *
     * <p>Only {@code Format} is an enumeration in this runtime, and each answer is the one
     * {@code enum.EnumType} gives: members in declaration order, four of them, and a containment that also
     * accepts a member's value — {@code 1 in Format} is true because {@code Format} is an {@code IntEnum}.
     */
    @Override
    public PyObject length() {
        if (enumeration) {
            return PyInt.of(PyFormat.members().size());
        }
        return super.length();
    }

    @Override
    public PyObject iterator() {
        if (enumeration) {
            return PyTuple.of(PyFormat.members().values()).iterator();
        }
        // A class whose metatype declares `__iter__` is iterable in its metatype's sense, which is what
        // `enum` relies on: `FlagBoundary` is a class, and unpacking it runs `EnumType.__iter__` over the
        // members rather than reading the class dictionary. No other metatype files the name, so an
        // ordinary class still refuses in `Slots`' words.
        return Specials.invoke(this, "__iter__");
    }

    @Override
    public PyObject contains(PyObject item) {
        if (enumeration) {
            for (PyObject member : PyFormat.members().values()) {
                if (Slots.compareTrue(CompareOp.EQ, item, member)) {
                    return PyBool.TRUE;
                }
            }
            return PyBool.FALSE;
        }
        // The counterpart of `iterator`: `EnumType.__contains__` is what makes `1 in Color` ask the
        // values as well as the names, and it is found in the metatype rather than in the class.
        PyObject declared = Specials.lookUp(getType(), "__contains__");
        if (declared != null) {
            return Slots.call(
                    Descriptors.get(declared, this, getType()), new PyObject[] {item}, null);
        }
        return super.contains(item);
    }

    /** An enumeration class is a mapping in read only: {@code Format['VALUE'] = 1} is refused. */
    @Override
    public PyObject setItem(PyObject key, PyObject value) {
        if (enumeration) {
            throw Slots.typeError("'EnumType' object does not support item assignment");
        }
        return super.setItem(key, value);
    }

    @Override
    public PyObject delItem(PyObject key) {
        if (enumeration) {
            throw Slots.typeError("'EnumType' object does not support item deletion");
        }
        return super.delItem(key);
    }

    /**
     * {@code C | D}: PEP 604's operator, which a class answers only for another class, a union, or
     * {@code None}.
     *
     * <p>Anything else declines here and suffers the ordinary unsupported-operand sentence, which is why
     * {@code int | 3} names {@code type} and {@code int} rather than quietly setting a union member: the
     * looser membership rule belongs to a union already built, not to the operator on a class.
     */
    @Override
    public PyObject binaryOp(BinaryOp op, PyObject other) {
        if (op == BinaryOp.OR && PyUnionType.operand(other)) {
            return PyUnionType.of(this, other);
        }
        return super.binaryOp(op, other);
    }

    /** {@code None | C} and {@code D | C}: the same union, with the left value kept first. */
    @Override
    public PyObject reflectedOp(BinaryOp op, PyObject other) {
        if (op == BinaryOp.OR && PyUnionType.operand(other)) {
            return PyUnionType.of(other, this);
        }
        return super.reflectedOp(op, other);
    }

    /** {@code hash(type)}: the metatype's {@code __hash__}, or the identity hash a class starts with. */
    @Override
    public long hash() {
        PyObject declared = Specials.lookUp(getType(), "__hash__");
        if (declared == null) {
            return PyHash.textHash(name);
        }
        if (declared == PyNone.INSTANCE) {
            throw Slots.typeError("unhashable type: '%s'", getType().name());
        }
        PyObject answer = Slots.call(declared, new PyObject[] {this}, null);
        if (answer instanceof PyInt number) {
            // `slot_tp_hash` turns -1 into -2: -1 is the C API's error sentinel, never a real hash.
            return PyHash.avoidMinusOne(number.getValue().longValue());
        }
        if (answer instanceof PyBool flag) {
            return flag.getValue() ? 1 : 0;
        }
        throw Slots.typeError("__hash__ method should return an integer");
    }

    /**
     * {@code ==} on two classes: the metatype's {@code __eq__}, or identity when it declares none.
     *
     * <p>A class is a value of its metatype, so a written {@code __eq__} on the metatype is what the bar
     * reaches — which is how two classes of a metaclass that refuses comparison raise out of the operator
     * rather than answering {@code False}. With no declaration, or with {@code __eq__ = None}, the class
     * compares by identity, as {@code type.__eq__} does.
     */
    @Override
    public boolean eq(PyObject other) {
        PyObject declared = Specials.lookUp(getType(), "__eq__");
        if (declared == null || declared == PyNone.INSTANCE) {
            return this == other;
        }
        PyObject answer = Slots.call(declared, new PyObject[] {this, other}, null);
        // A metatype that declines leaves the comparison to the other operand, which is what the
        // reference's `slot_tp_richcompare` does with `NotImplemented`.
        return answer == PyNotImplemented.INSTANCE ? this == other : Slots.truth(answer);
    }

    /**
     * {@code ==} and {@code !=} on a class whose metatype declares {@code __eq__}.
     *
     * <p>{@code PyObject.richCompare} answers an identical pair before it asks anything, which is
     * {@code object_richcompare}'s rule. A class is a value of its metatype, though, and
     * {@code slot_tp_richcompare} runs the declaration even when the two classes are the same object:
     * {@code typing._UnionGenericAlias == typing._UnionGenericAlias} is a deprecated comparison that
     * still warns. Only the metatype's own declaration takes this route; a plain {@code type} keeps the
     * identity shortcut.
     */
    @Override
    public PyObject richCompare(CompareOp comparison, PyObject other) {
        if (comparison == CompareOp.EQ || comparison == CompareOp.NE) {
            PyObject declared = Specials.lookUp(getType(), "__eq__");
            if (declared != null && declared != PyNone.INSTANCE) {
                PyObject answer = Slots.call(declared, new PyObject[] {this, other}, null);
                if (answer == PyNotImplemented.INSTANCE) {
                    return answer;
                }
                boolean truth = Slots.truth(answer);
                return PyBool.of(comparison == CompareOp.EQ ? truth : !truth);
            }
        } else {
            // `slot_tp_richcompare`: a heap metatype that declares an ordering method owns the
            // comparison of the classes it builds. Only a Python-written declaration takes this route;
            // `type`'s own slot keeps the identity-and-refusal behaviour below.
            String name = switch (comparison) {
                case LT -> "__lt__";
                case LE -> "__le__";
                case GT -> "__gt__";
                case GE -> "__ge__";
                default -> null;
            };
            PyObject declared = name == null ? null : Specials.lookUp(getType(), name);
            if (declared instanceof PyFunction) {
                PyObject answer = Slots.call(declared, new PyObject[] {this, other}, null);
                if (answer == PyNotImplemented.INSTANCE) {
                    return answer;
                }
                return PyBool.of(Slots.truth(answer));
            }
        }
        return super.richCompare(comparison, other);
    }

    @Override
    public String repr() {
        return directRepr();
    }

    /**
     * The class sentence without asking the metatype. {@code type.__repr__} uses this directly, because
     * {@code type_repr} formats the class rather than dispatching to the receiver's {@code __repr__} — a
     * metaclass that overrides {@code __repr__} (typing's {@code _AnyMeta}) would otherwise recurse.
     */
    String directRepr() {
        // CPython writes `<class 'module.name'>` for anything whose module is not `builtins`, and takes
        // `tp_name` for a built-in — the two answers are the same string for a named sequence, whose
        // module is the half of its written-down name before the dot.
        if (enumeration) {
            return "<enum '" + name + "'>";
        }
        // A class Python wrote carries `<module>.<qualname>` (with `<locals>` where it was defined
        // inside a function); a built-in is named by the string it was filed under.
        return "<class '" + (this instanceof PyClass ? qualifiedName() : filedName) + "'>";
    }
}
