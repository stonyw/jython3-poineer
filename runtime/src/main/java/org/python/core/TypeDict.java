package org.python.core;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The members the built-ins the class system is built on keep in their own dictionaries: {@code type}'s
 * {@code __new__}, {@code __init__}, {@code __call__}, {@code mro}, {@code __prepare__} and the two
 * instance tests, {@code object}'s {@code __init_subclass__}, {@code BaseException}'s two halves of
 * making a value plus {@code with_traceback} and {@code add_note}, and {@code BaseExceptionGroup}'s two
 * halves plus the three methods that work over the children it carries.
 *
 * <p>These are the names a metaclass either calls through {@code super()} or has inherited without
 * writing, so they have to be findable the way a class dictionary is findable — by {@link
 * Specials#member} and by {@link PySuper}, in the order a class's bases are walked. They are kept apart
 * from {@link Members} for two reasons. No {@code Members} table declares a double-underscore name at
 * all, since a dunder is a Java slot on {@link PyObject} there; and giving {@code object} a full table
 * would put these names in front of every value lookup in the runtime, which is not what CPython does —
 * {@code (3).bit_length} walks {@code int}'s table, while {@code 3 .__init_subclass__} never gets that
 * far.
 *
 * <p>The exception family's three are what make {@code class E(Exception)} a raisable class: {@code E}
 * inherits {@code __new__} and {@code __init__} the way CPython passes them down, so
 * {@code super().__init__("boom")} inside an {@code E.__init__} reaches one that exists and takes over
 * the arguments the creator already stored.
 *
 * <p>The group family's five are the same inheritance one level down, and they are what {@code except*}
 * works over: {@code split} is the method the driver calls when a clause matches part of a group, and
 * {@code derive} is the one every part of a split is built with — which is why a subset of children comes
 * back as an {@code ExceptionGroup} however the group it came from was classed.
 *
 * <p>CPython spells these names four different ways, and the difference is visible from Python. A
 * {@code wrapper_descriptor} ({@code __init__}, {@code __call__}) and a {@code method_descriptor}
 * ({@code mro}, {@code __instancecheck__}) answer themselves when a class whose order holds them is
 * asked, and bind to that class when only its metatype has them — which is why {@code Meta.mro()}
 * complains about an unbound method while {@code Plain.mro()} hands back an order. A
 * {@code classmethod_descriptor} ({@code __prepare__}, {@code __init_subclass__}) is never unbound and
 * binds the class the lookup ran on rather than any value, so {@code Plain.__prepare__.__self__} is
 * {@code type} while {@code Meta.__prepare__.__self__} is {@code Meta}. And {@code __new__} is a plain
 * function object sitting in the dictionary, which is what makes {@code Meta.__new__ is type.__new__}
 * hold while {@code Meta.mro is type.mro} does not.
 *
 * <p>Three details of CPython's own are not modelled. There is no {@code tp_new_wrapper} check that a
 * subtype's {@code __new__} slot still belongs to the type it derives from, so {@code type.__new__} of
 * an odd metatype is accepted rather than refused as "not safe"; {@code object} keeps only {@code
 * __init_subclass__} here, so a class that declares no {@code __new__} or {@code __init__} reads the
 * metatype's rather than {@code object}'s; and a bound wrapper prints the type's own name where CPython
 * prints the address of the object it bound to. The fourteen rows registered by hand rather than by
 * clinic — {@code object}'s two hooks, the five views of {@code mappingproxy_methods} and the seven
 * {@code __class_getitem__}s — do keep the {@code METH_NOARGS} or {@code METH_O|METH_CLASS} beside them,
 * which is what {@code __text_signature__} is cut out of when the row's sentence names no table.
 */
final class TypeDict {

    /**
     * The three flags the rows written by hand rather than by clinic are registered with.
     *
     * <p>{@code object}'s two hooks, the five views of {@code mappingproxy_methods} and the seven generic
     * subscripts each file a sentence that names no argument table, so {@code signature_from_flags} answers
     * their {@code __text_signature__} out of one of these three pairs — which is the whole of why a row of
     * these dictionaries carries a flag at all, and why the other rows carry none.
     */
    private static final int METH_NOARGS = PyNativeFunction.METH_NOARGS;

    private static final int METH_O_ON_TYPE = PyNativeFunction.METH_O | PyNativeFunction.METH_CLASS;
    private static final int METH_NOARGS_ON_TYPE =
            PyNativeFunction.METH_NOARGS | PyNativeFunction.METH_CLASS;

    /**
     * The two sentences CPython writes once and lets every class inherit.
     *
     * <p>{@code object.__new__} and {@code object.__init__} are the {@code ml_doc} of the builtins that
     * {@code BaseException}, {@code BaseExceptionGroup} and {@code type} all hand down, so
     * {@code BaseExceptionGroup.__new__.__doc__} is the first of these two and
     * {@code BaseExceptionGroup.__init__.__doc__} the second — the class the read came from never
     * changes the text, only which class {@code __qualname__} names.
     * <p>Each carries the argument table clinic wrote under the builtin's own name, and the two tables
     * disagree about what that first argument is: {@code __new__} is handed the class, so it names it
     * {@code $type}, while {@code __init__} is handed the value it is filling in — and so names it
     * {@code $self} and closes the positional arguments with a {@code /} that {@code __new__} lacks.
     */
    private static final String NEW_DOC =
            "__new__($type, *args, **kwargs)\n--\n\nCreate and return a new object.  See help(type) for"
                    + " accurate signature.";

    private static final String INIT_DOC =
            "__init__($self, /, *args, **kwargs)\n--\n\nInitialize self.  See help(type(self)) for"
                    + " accurate signature.";

    /**
     * The sentences CPython's {@code object.c} and {@code type.c} write next to the methods they declare.
     *
     * <p>Each is the {@code ml_doc} of one {@code PyMethodDef}, so it is read off the descriptor and stays
     * the same however the method is reached — bound to a class, bound to a value, or called unbound
     * through {@code X.__dict__['name']}. {@link #SUBCLASS_HOOK_DOC} is the one that runs to a paragraph
     * because {@code __subclasshook__} is a protocol a written class is meant to implement.
     *
     * <p>Most open with the argument table clinic wrote above the sentence, because most of these rows
     * are {@code PyMethodDef}s clinic generated from a signature. The two reads run opposite ways over the
     * {@code )\n--\n\n} rule under that table: {@code __doc__} is what the rule leaves below it and
     * {@code __text_signature__} the bracketed arguments on the line above it, which is the same pair of
     * knives the builtins of {@code builtins.c} are read with.
     */
    private static final String SUBCLASS_HOOK_DOC =
            "Abstract classes can override this to customize issubclass().\n\nThis is invoked early on by"
                    + " abc.ABCMeta.__subclasscheck__().\nIt should return True, False or NotImplemented."
                    + "  If it returns\nNotImplemented, the normal algorithm is used.  Otherwise, it\n"
                    + "overrides the normal algorithm (and the outcome is cached).\n";

    private static final String FORMAT_DOC =
            "__format__($self, format_spec, /)\n--\n\nDefault object formatter.\n\nReturn str(self) if"
                    + " format_spec is empty. Raise TypeError otherwise.";

    private static final String SIZEOF_DOC =
            "__sizeof__($self, /)\n--\n\nSize of object in memory, in bytes.";

    private static final String SUBCLASSES_DOC =
            "__subclasses__($self, /)\n--\n\nReturn a list of immediate subclasses.";

    private static final String DIR_DOC = "__dir__($self, /)\n--\n\nDefault dir() implementation.";

    private static final String TYPE_DIR_DOC =
            "__dir__($self, /)\n--\n\nSpecialized __dir__ implementation for types.";

    private static final String TYPE_SIZEOF_DOC =
            "__sizeof__($self, /)\n--\n\nReturn memory consumption of the type object.";

    /**
     * The three pickle helpers {@code object.c} files, which say the same thing about all three.
     *
     * <p>One sentence shared by three rows is why this family is three constants and not one: each row
     * carries its own table, and {@code __reduce_ex__} is the only one of the three that is handed a
     * protocol to answer for.
     */
    private static final String REDUCE_EX_DOC =
            "__reduce_ex__($self, protocol, /)\n--\n\nHelper for pickle.";

    private static final String REDUCE_DOC = "__reduce__($self, /)\n--\n\nHelper for pickle.";

    private static final String GETSTATE_DOC = "__getstate__($self, /)\n--\n\nHelper for pickle.";

    /**
     * The two rows {@code namespace_methods} files, which are what make a namespace picklable and
     * replaceable.
     *
     * <p>Only {@code __replace__} names its arguments, so only it carries a table: {@code __reduce__} is
     * a {@code METH_NOARGS} whose {@code ml_doc} is the whole sentence, and its
     * {@code __text_signature__} is cut from the flag.
     */
    private static final String NAMESPACE_REDUCE_DOC = "Return state information for pickling";

    private static final String NAMESPACE_REPLACE_DOC =
            "__replace__($self, /, **changes)\n--\n\nReturn a copy of the namespace object with new"
                    + " values for the specified attributes.";

    /** {@code type.__call__} and the row {@code builtin_function_or_method} files over the same slot. */
    private static final String CALL_DOC =
            "__call__($self, /, *args, **kwargs)\n--\n\nCall self as a function.";

    /**
     * The four sentences {@code mappingproxy_methods} writes over the mapping underneath a window.
     *
     * <p>Only {@link #GET_DOC} carries a table: it is the one row of the file clinic generated, and the
     * other four are hand-written docstrings that name themselves in the body of the sentence — {@code
     * D.keys() ->} is what a person reads, where a clinic text would have said the same above a
     * {@code ($self, /)} rule. Those four, {@link #REVERSED_DOC} and {@link #PROXY_CLASS_GETITEM_DOC} filed
     * beside them are answered from the {@code METH_NOARGS} or {@code METH_O|METH_CLASS} {@code
     * descrobject.c} registers them with, since no text of theirs carries a table to cut.
     */
    private static final String GET_DOC =
            "get($self, key, default=None, /)\n--\n\nReturn the value for key if key is in the mapping,"
                    + " else default.";

    private static final String KEYS_DOC =
            "D.keys() -> a set-like object providing a view on D's keys";

    private static final String VALUES_DOC =
            "D.values() -> an object providing a view on D's values";

    private static final String ITEMS_DOC =
            "D.items() -> a set-like object providing a view on D's items";

    private static final String COPY_DOC = "D.copy() -> a shallow copy of D";

    private static final String REVERSED_DOC = "D.__reversed__() -> reverse iterator";

    private static final String PROXY_CLASS_GETITEM_DOC =
            "mappingproxy objects are generic over two types, signifying (respectively) the types of"
                    + " their keys and values";

    /** {@code object.__class__}'s own sentence, which is the only {@code PyGetSetDef} doc here. */
    private static final String CLASS_DOC = "the object's class";

    /**
     * The slot wrappers' one-line docs, which {@code object.c} and {@code type.c} share verbatim.
     *
     * <p>Each is the {@code docstring} of one row of {@code slotdefs}, which {@code
     * Tools/build/generate_slots.py} generates with the table above the sentence already glued to it — so
     * the whole of the class system's operator documentation is fifty-odd lines of one shape, {@code
     * __op__($self, value, /)} and a sentence about what the operator answers.
     */
    private static final String REPR_DOC = "__repr__($self, /)\n--\n\nReturn repr(self).";

    private static final String HASH_DOC = "__hash__($self, /)\n--\n\nReturn hash(self).";
    private static final String STR_DOC = "__str__($self, /)\n--\n\nReturn str(self).";
    private static final String GETATTR_DOC =
            "__getattribute__($self, name, /)\n--\n\nReturn getattr(self, name).";
    private static final String SETATTR_DOC =
            "__setattr__($self, name, value, /)\n--\n\nImplement setattr(self, name, value).";
    private static final String DELATTR_DOC =
            "__delattr__($self, name, /)\n--\n\nImplement delattr(self, name).";
    private static final String ITER_DOC = "__iter__($self, /)\n--\n\nImplement iter(self).";
    private static final String NEXT_DOC = "__next__($self, /)\n--\n\nImplement next(self).";

    /**
     * The three sentences {@code TextIOWrapper}'s slot wrappers carry, with no argument table above them.
     *
     * <p>A slot wrapper's {@code ml_doc} is the {@code slotdefs} sentence alone — the table the other
     * dunders of this file carry is clinic's, and these three rows are not clinic's — so {@code
     * TextIOWrapper.__dict__['__repr__'].__doc__} is one line and not three.
     */
    private static final String WRAPPER_REPR_DOC = "Return repr(self).";

    private static final String WRAPPER_NEXT_DOC = "Implement next(self).";

    private static final String WRAPPER_INIT_DOC =
            "Initialize self.  See help(type(self)) for accurate signature.";

    private static final String LEN_DOC = "__len__($self, /)\n--\n\nReturn len(self).";
    private static final String GETITEM_DOC = "__getitem__($self, key, /)\n--\n\nReturn self[key].";
    private static final String CONTAINS_DOC =
            "__contains__($self, key, /)\n--\n\nReturn bool(key in self).";
    private static final String LT_DOC = "__lt__($self, value, /)\n--\n\nReturn self<value.";
    private static final String LE_DOC = "__le__($self, value, /)\n--\n\nReturn self<=value.";
    private static final String EQ_DOC = "__eq__($self, value, /)\n--\n\nReturn self==value.";
    private static final String NE_DOC = "__ne__($self, value, /)\n--\n\nReturn self!=value.";
    private static final String GT_DOC = "__gt__($self, value, /)\n--\n\nReturn self>value.";
    private static final String GE_DOC = "__ge__($self, value, /)\n--\n\nReturn self>=value.";
    private static final String OR_DOC = "__or__($self, value, /)\n--\n\nReturn self|value.";
    private static final String ROR_DOC = "__ror__($self, value, /)\n--\n\nReturn value|self.";
    private static final String IOR_DOC = "__ior__($self, value, /)\n--\n\nReturn self|=value.";

    /**
     * The three sentences {@code slotdefs} carries for the descriptor protocol itself.
     *
     * <p>{@code add_operators} installs one {@code wrapper_descriptor} over each of these for every type
     * that has the slot, and the five kinds of CPython's {@code PyDescrObject} family all have {@code
     * tp_descr_get} — which is why each of them files {@code __get__} and only the two that can write a
     * field file the other two. The wording of {@code __delete__} is the odd one out: {@code
     * wrap_descr_delete} hands {@code PyArg_UnpackTuple} no name, so a wrong count there says nothing about
     * who was asked, while {@code wrap_descr_set} says {@code __set__} and {@code wrap_descr_get} counts a
     * range rather than a number.
     */
    private static final String DESCR_GET_DOC =
            "__get__($self, instance, owner=None, /)\n--\n\n"
                    + "Return an attribute of instance, which is of type owner.";

    private static final String DESCR_SET_DOC =
            "__set__($self, instance, value, /)\n--\n\nSet an attribute of instance to value.";

    private static final String DESCR_DELETE_DOC =
            "__delete__($self, instance, /)\n--\n\nDelete an attribute of instance.";

    /**
     * The three sentences {@code super_members} writes beside the three fields of a proxy.
     *
     * <p>Each is {@code PyMemberDef} text and names the field it reads, which is the whole of what these
     * three have to say: none of them carries a clinic table, so {@code __text_signature__} is refused by
     * the missing name rather than answered as an empty one. Two of the three end in "may be None" because
     * a proxy with a class and no value — the one {@code super(C)} builds — reads {@code None} for both
     * halves of the walk, and the third says nothing of it although {@code super.__new__(super)} leaves
     * that one empty too.
     */
    private static final String SUPER_CLASS_DOC = "the class invoking super()";

    private static final String SUPER_SELF_DOC = "the instance invoking super(); may be None";

    private static final String SUPER_ORDER_DOC = "the type of the instance invoking super(); may be None";

    /**
     * The four sentences of {@code property_methods}.
     *
     * <p>The first three are written beside their functions as plain prose, with no clinic block, which is
     * why the three rows carry {@code METH_O} and read their argument table out of the flag: a row of a
     * built-in type whose {@code ml_doc} names no table gets {@code ($self, object, /)} from {@code
     * signature_from_flags} and nothing else. The fourth is the odd one — {@code set_name_doc} is written
     * in the clinic shape by hand, block and all, over a {@code METH_VARARGS} that has no table to read, so
     * its {@code __doc__} is the sentence below the rule and its table is the text above it.
     */
    private static final String PROPERTY_GETTER_DOC =
            "Descriptor to obtain a copy of the property with a different getter.";

    private static final String PROPERTY_SETTER_DOC =
            "Descriptor to obtain a copy of the property with a different setter.";

    private static final String PROPERTY_DELETER_DOC =
            "Descriptor to obtain a copy of the property with a different deleter.";

    private static final String PROPERTY_SET_NAME_DOC =
            "__set_name__($self, owner, name, /)\n--\n\nMethod to set name of a property.";

    /**
     * The six sentences the {@code PyNumberMethods} half of a set's struct carries.
     *
     * <p>{@code set} and {@code frozenset} are the only types here whose operators are number slots rather
     * than sequence or mapping ones, which is why a set's dictionary has {@code __sub__} where a list's has
     * {@code __add__} — {@code -} is {@code nb_subtract} for a set and nothing at all for a list. The four
     * in-place slots say {@code Return} where {@code list}'s {@code __iadd__} says {@code Implement}: the
     * sentence comes from the slot's own row in {@code slotdefs}, and only the sequence protocol's
     * {@code sq_inplace_*} rows were worded that way.
     *
     * <p>The tables are the same for all ten, including the four reflected ones: {@code __rand__} is a
     * slot of the value on the left of the operator even though its sentence puts that value on the right.
     */
    private static final String SUB_DOC = "__sub__($self, value, /)\n--\n\nReturn self-value.";

    private static final String RSUB_DOC = "__rsub__($self, value, /)\n--\n\nReturn value-self.";
    private static final String AND_DOC = "__and__($self, value, /)\n--\n\nReturn self&value.";
    private static final String RAND_DOC = "__rand__($self, value, /)\n--\n\nReturn value&self.";
    private static final String XOR_DOC = "__xor__($self, value, /)\n--\n\nReturn self^value.";
    private static final String RXOR_DOC = "__rxor__($self, value, /)\n--\n\nReturn value^self.";
    private static final String ISUB_DOC = "__isub__($self, value, /)\n--\n\nReturn self-=value.";
    private static final String IAND_DOC = "__iand__($self, value, /)\n--\n\nReturn self&=value.";
    private static final String IXOR_DOC = "__ixor__($self, value, /)\n--\n\nReturn self^=value.";

    /**
     * The sentences a value type's own slots carry, which {@code object} has none of.
     *
     * <p>Each is the {@code docstring} of one {@code PySlotDef} in the type's {@code tp_as_number} or
     * {@code tp_as_sequence}, so {@code bytes.__dict__['__mod__'].__doc__} says what the {@code %} of an
     * octet run does and not what the {@code %} of anything else does. The three sentences a value type
     * declares as a {@code PyMethodDef} — {@code bytes.__bytes__}, {@code str.__format__} and {@code
     * str.__sizeof__} — are not here: they belong to the table of the type that declares the method, and
     * are written beside its body in {@link PyBytes} and {@link PyStr}.
     */
    private static final String MOD_DOC = "__mod__($self, value, /)\n--\n\nReturn self%value.";

    private static final String RMOD_DOC = "__rmod__($self, value, /)\n--\n\nReturn value%self.";
    private static final String ADD_DOC = "__add__($self, value, /)\n--\n\nReturn self+value.";
    private static final String MUL_DOC = "__mul__($self, value, /)\n--\n\nReturn self*value.";
    private static final String RMUL_DOC = "__rmul__($self, value, /)\n--\n\nReturn value*self.";

    private static final String BUFFER_DOC =
            "__buffer__($self, flags, /)\n--\n\nReturn a buffer object that exposes the underlying"
                    + " memory of the object.";

    /**
     * The two ends of the buffer protocol {@code bytearray} files, and the two pickle helpers beside them.
     *
     * <p>The release row is the same sentence for both halves of the protocol, and it is a {@code
     * wrapper_descriptor} whose argument is checked to be a {@code memoryview} before anything else
     * happens — which is why a call with the wrong object can only ever say what it expected. The two
     * pickle rows say "state information" rather than {@code object}'s "Helper for pickle", and the
     * protocol row is the one of the two whose signature names its argument, because a run keeps its
     * bytes as text below protocol 3 and as bytes from protocol 3 on.
     */
    private static final String RELEASE_BUFFER_DOC =
            "__release_buffer__($self, buffer, /)\n--\n\nRelease the buffer object that exposes the"
                    + " underlying memory of the object.";

    private static final String OCTETS_REDUCE_DOC =
            "__reduce__($self, /)\n--\n\nReturn state information for pickling.";

    private static final String OCTETS_REDUCE_EX_DOC =
            "__reduce_ex__($self, proto=0, /)\n--\n\nReturn state information for pickling.";

    /**
     * The twenty-five sentences {@code longobject.c}'s {@code PyNumberMethods} carries.
     *
     * <p>Every one is the {@code docstring} of a {@code PySlotDef} row, so the phrase names the operator and
     * nothing else: {@code int} and {@code bool} are the only types here whose number slots are worth filing,
     * and {@code bool}'s three are the same rows worded the same way. The five that are not of the "Return
     * self<em>op</em>value" shape are the unary ones — {@code -self}, {@code +self}, {@code abs(self)},
     * {@code ~self} and {@code True if self else False} — which {@code slotdefs.py} writes without a
     * {@code Return} because the slot answers the receiver rather than a pair of them.
     *
     * <p>{@code __index__}'s is the longest sentence any slot here carries, and it is the only one that
     * describes a promise rather than a call: the slot says what it is fit for, which is why {@code
     * int.__dict__['__index__'].__doc__} reads like documentation and {@code __float__}'s reads like a
     * signature.
     *
     * <p>{@code slotdefs.py} writes the table above every one of these sentences out of the slot's own C
     * signature, so the five unary rows and the four that convert a value carry a table of {@code $self}
     * and nothing else, and {@code __pow__} is the one row of the file whose table has a default in it —
     * {@code (self, value, mod=None)}, which is the three-argument form {@code pow} takes.
     */
    private static final String RADD_DOC = "__radd__($self, value, /)\n--\n\nReturn value+self.";

    private static final String DIVMOD_DOC =
            "__divmod__($self, value, /)\n--\n\nReturn divmod(self, value).";
    private static final String RDIVMOD_DOC =
            "__rdivmod__($self, value, /)\n--\n\nReturn divmod(value, self).";
    private static final String POW_DOC =
            "__pow__($self, value, mod=None, /)\n--\n\nReturn pow(self, value, mod).";
    private static final String RPOW_DOC =
            "__rpow__($self, value, mod=None, /)\n--\n\nReturn pow(value, self, mod).";
    private static final String NEG_DOC = "__neg__($self, /)\n--\n\n-self";
    private static final String POS_DOC = "__pos__($self, /)\n--\n\n+self";
    private static final String ABS_DOC = "__abs__($self, /)\n--\n\nabs(self)";
    private static final String TRUTH_DOC = "__bool__($self, /)\n--\n\nTrue if self else False";
    private static final String INVERT_DOC = "__invert__($self, /)\n--\n\n~self";
    private static final String LSHIFT_DOC = "__lshift__($self, value, /)\n--\n\nReturn self<<value.";
    private static final String RLSHIFT_DOC = "__rlshift__($self, value, /)\n--\n\nReturn value<<self.";
    private static final String RSHIFT_DOC = "__rshift__($self, value, /)\n--\n\nReturn self>>value.";
    private static final String RRSHIFT_DOC = "__rrshift__($self, value, /)\n--\n\nReturn value>>self.";
    private static final String TO_INT_DOC = "__int__($self, /)\n--\n\nint(self)";
    private static final String TO_FLOAT_DOC = "__float__($self, /)\n--\n\nfloat(self)";
    private static final String FLOORDIV_DOC = "__floordiv__($self, value, /)\n--\n\nReturn self//value.";
    private static final String RFLOORDIV_DOC =
            "__rfloordiv__($self, value, /)\n--\n\nReturn value//self.";
    private static final String TRUEDIV_DOC = "__truediv__($self, value, /)\n--\n\nReturn self/value.";
    private static final String RTRUEDIV_DOC =
            "__rtruediv__($self, value, /)\n--\n\nReturn value/self.";

    private static final String INDEX_DOC =
            "__index__($self, /)\n--\n\nReturn self converted to an integer, if self is suitable for use"
                    + " as an index into a list.";

    /**
     * The four sentences {@code long_getseters} writes over the parts of a number.
     *
     * <p>All four are worded for the complex number a value might be, and an {@code int} answers them with
     * itself, nothing, itself and one: {@code real} and {@code numerator} are {@code long_long}, which hands
     * back the receiver rather than a copy of it, so {@code BIG.real is BIG} says true.
     */
    private static final String REAL_DOC = "the real part of a complex number";

    private static final String IMAG_DOC = "the imaginary part of a complex number";
    private static final String NUMERATOR_DOC =
            "the numerator of a rational number in lowest terms";
    private static final String DENOMINATOR_DOC =
            "the denominator of a rational number in lowest terms";

    /** The one {@code PyGetSetDef} all three dict views file, and the only name they share with no slot. */
    private static final String MAPPING_DOC = "dictionary that this view refers to";

    /**
     * The three slots a mutable sequence files that an octet run does not.
     *
     * <p>{@code sq_ass_item} and {@code sq_ass_slice} are one {@code __setitem__} and {@code sq_slice}
     * with an argument to put in it, and {@code sq_inplace_concat} and {@code sq_inplace_repeat} are the
     * two that change the receiver and hand it back — which is why their sentences say {@code Implement}
     * rather than {@code Return}: the answer is the same list, not a new one.
     *
     * <p>{@code __setitem__} is the only table here that names three arguments, because the sequence
     * protocol's {@code sq_ass_item} is the one slot of the four that is handed something to put in.
     */
    private static final String SETITEM_DOC =
            "__setitem__($self, key, value, /)\n--\n\nSet self[key] to value.";

    private static final String DELITEM_DOC = "__delitem__($self, key, /)\n--\n\nDelete self[key].";
    private static final String IADD_DOC = "__iadd__($self, value, /)\n--\n\nImplement self+=value.";
    private static final String IMUL_DOC = "__imul__($self, value, /)\n--\n\nImplement self*=value.";

    /**
     * The five sentences the collection types write over {@code __class_getitem__}.
     *
     * <p>All five are PEP 585 declarations rather than {@code PyMethodDef} docstrings, and the tuple's goes
     * on for four paragraphs because a tuple's arguments are per position: it has to say what {@code
     * tuple[int, str]} means before it can say what {@code tuple[int, ...]} means instead. The other four run
     * to one line each, and {@code dict}'s is the only one of them that counts — a mapping is generic over
     * two types because it has two places for a value to sit. The two sets spell the same thing out in the
     * plural, because a set holds any number of elements of one type rather than one element per position.
     *
     * <p>None of the five carries a table, and so none is cut from the text: the row is registered as
     * {@code METH_O|METH_CLASS} over {@code Py_GenericAlias}, and {@code ($type, object, /)} is what {@code
     * signature_from_flags} reads out of that pair — the second source CPython tries, and the one these
     * seven rows answer from here.
     */
    private static final String LIST_CLASS_GETITEM_DOC =
            "lists are generic over the type of their contents";

    private static final String DEQUE_CLASS_GETITEM_DOC =
            "deques are generic over the type of their contents";

    private static final String SIMPLE_QUEUE_CLASS_GETITEM_DOC =
            "SimpleQueues are generic over the type of their contents";

    private static final String TUPLE_CLASS_GETITEM_DOC =
            "Tuples are generic over the types of their contents.\n"
                    + "\n"
                    + "For example, use ``tuple[int, str]`` for a pair whose first element\n"
                    + "is an int and second element is a string.\n"
                    + "\n"
                    + "Tuples also support the form ``tuple[T, ...]`` to indicate\n"
                    + "an arbitrary length tuple of elements of type T.";

    private static final String DICT_CLASS_GETITEM_DOC =
            "dicts are generic over two types, signifying (respectively) the types of their keys and values";

    private static final String SET_CLASS_GETITEM_DOC =
            "sets are generic over the type of their elements";

    private static final String FROZENSET_CLASS_GETITEM_DOC =
            "frozensets are generic over the type of their elements";

    /**
     * {@code BaseExceptionGroup_methods}'s {@code __class_getitem__} (exceptions.c:1762), the one generic
     * subscript of the exception family.
     *
     * <p>Like the five the collections file it is {@code METH_O|METH_CLASS} over {@code Py_GenericAlias}, so
     * the difference is only the capital: they describe themselves in the lower case of a note about the
     * type's own name, and this row runs as a sentence because {@code Exception groups} is a subject rather
     * than a name.
     */
    private static final String GROUP_CLASS_GETITEM_DOC =
            "Exception groups are generic over the type of their contained exceptions";

    /** {@code type.__new__(mcs, name, bases, dict)}: the metaclass idiom, and no descriptor at all. */
    static final Member NEW =
            new Member(PyType.TYPE, "__new__", Shape.RAW, null, NEW_DOC, TypeDict::newMember);

    /** {@code type.__init__(cls, name, bases, dict)}: the checks {@code type_init} makes and nothing else. */
    static final Member INIT =
            new Member(
                    PyType.TYPE, "__init__", Shape.WRAPPER, null, INIT_DOC, TypeDict::initMember);

    /**
     * {@code object.__init__}'s implementation — the {@code tp_init} every type keeps until it writes
     * one of its own.
     *
     * <p>Two rows are built from it: {@code object}'s and the copy {@code weakref.ReferenceType} files,
     * which is why the comparison in {@link #inheritsObjectInit} is against this one function rather
     * than against {@code object}'s dictionary entry.
     */
    private static final Method OBJECT_INIT = TypeDict::objectInit;

    /** {@code type.__call__(cls, *args)}: {@code type_call} for the class given as the receiver. */
    static final Member CALL =
            new Member(
                    PyType.TYPE,
                    "__call__",
                    Shape.WRAPPER,
                    null,
                    CALL_DOC,
                    TypeDict::callMember);

    /** {@code cls.mro()}: the lookup order as a list. */
    static final Member MRO =
            new Member(
                    PyType.TYPE,
                    "mro",
                    Shape.METHOD,
                    null,
                    "mro($self, /)\n--\n\nReturn a type's method resolution order.",
                    TypeDict::mroMember);

    /** {@code type.__prepare__(mcs, name, bases, **kwds)}: always a plain dict, whatever it is asked. */
    static final Member PREPARE =
            new Member(
                    PyType.TYPE,
                    "__prepare__",
                    Shape.CLASSMETHOD,
                    null,
                    "__prepare__($cls, name, bases, /, **kwds)\n--\n\n"
                            + "Create the namespace for the class statement",
                    TypeDict::prepare);

    /** {@code type.__instancecheck__(cls, inst)}: the test {@code isinstance} makes without a hook. */
    static final Member INSTANCE_CHECK =
            new Member(
                    PyType.TYPE,
                    "__instancecheck__",
                    Shape.METHOD,
                    null,
                    "__instancecheck__($self, instance, /)\n--\n\nCheck if an object is an instance.",
                    TypeDict::instanceCheck);

    /** {@code type.__subclasscheck__(cls, sub)}: the test {@code issubclass} makes without a hook. */
    static final Member SUBCLASS_CHECK =
            new Member(
                    PyType.TYPE,
                    "__subclasscheck__",
                    Shape.METHOD,
                    null,
                    "__subclasscheck__($self, subclass, /)\n--\n\nCheck if a class is a subclass.",
                    TypeDict::subclassCheck);

    /** {@code object.__init_subclass__(cls, **kwds)}: the hook that refuses what it was not asked for. */
    static final Member INIT_SUBCLASS =
            new Member(
                    PyType.OBJECT,
                    "__init_subclass__",
                    Shape.CLASSMETHOD,
                    null,
                    "This method is called when a class is subclassed.\n\nThe default implementation does"
                            + " nothing. It may be\noverridden to extend subclasses.\n",
                    TypeDict::initSubclass,
                    METH_NOARGS_ON_TYPE);

    /**
     * {@code BaseException.__new__(cls, *args)}: the creator every exception class inherits, which keeps
     * the arguments it was handed on the value it makes.
     *
     * <p>Each class of the family files its own wrapper over this one body, and names itself in it: {@code
     * BaseException.__dict__['__new__'].__qualname__} is {@code BaseException.__new__} and the row beside
     * it under {@code Exception} says {@code Exception.__new__}, even though the two hold pointers to the
     * same C function. That is why {@code Bare.__new__} for an {@code E(Exception)} reads {@code
     * Exception.__new__} — the walk of the order stops at the nearest class that files a wrapper, and the
     * wrapper carries the name of the class it was filed under.
     */
    static final Member EXCEPTION_NEW =
            new Member(
                    ExceptionTypes.BASE_EXCEPTION,
                    "__new__",
                    Shape.RAW,
                    null,
                    NEW_DOC,
                    exceptionNewFor(ExceptionTypes.BASE_EXCEPTION));

    /** The {@code BaseException_new} gates, told which class of the family the call came in through. */
    private static Method exceptionNewFor(PyType declaring) {
        return (args, kwNames, qualified) -> exceptionNew(declaring, args, kwNames);
    }

    /** {@code BaseException.__init__(self, *args)}: the arguments of the call, taken over. */
    static final Member EXCEPTION_INIT =
            new Member(
                    ExceptionTypes.BASE_EXCEPTION,
                    "__init__",
                    Shape.WRAPPER,
                    null,
                    INIT_DOC,
                    TypeDict::exceptionInit);

    /** {@code e.with_traceback(traceback)}: the one method an exception value answers with. */
    static final Member WITH_TRACEBACK =
            new Member(
                    ExceptionTypes.BASE_EXCEPTION,
                    "with_traceback",
                    Shape.METHOD,
                    null,
                    "with_traceback($self, tb, /)\n--\n\nSet self.__traceback__ to tb and return self.",
                    TypeDict::withTraceback);

    /**
     * {@code e.add_note(note)}: a note appended to the list the value keeps under {@code __notes__}.
     *
     * <p>The name appears on the value only once a note has been added, and the list is written through
     * the attribute rather than kept in a field, which is what lets a class that files one of its own
     * under that name — or a value whose {@code __setattr__} throws the write away — be answered the way
     * CPython answers them.
     */
    static final Member ADD_NOTE =
            new Member(
                    ExceptionTypes.BASE_EXCEPTION,
                    "add_note",
                    Shape.METHOD,
                    null,
                    "add_note($self, note, /)\n--\n\nAdd a note to the exception",
                    TypeDict::addNote);

    /**
     * {@code BaseException.__reduce__}: the value as the call that would rebuild it.
     *
     * <p>The one member of the family that answers with a {@code method_descriptor} and has nothing to say
     * about itself: CPython's clinic block for it names no sentence, so {@code __doc__} is {@code None}
     * where every neighbour of it has a line. What the block does name is the table, which is why this
     * row's text is a table with nothing under the rule.
     */
    static final Member EXCEPTION_REDUCE =
            new Member(
                    ExceptionTypes.BASE_EXCEPTION,
                    "__reduce__",
                    Shape.METHOD,
                    null,
                    "__reduce__($self, /)\n--\n\n",
                    TypeDict::exceptionReduce);

    /** {@code BaseException.__setstate__}: the entries of a pickled state, written back as attributes. */
    static final Member EXCEPTION_SETSTATE =
            new Member(
                    ExceptionTypes.BASE_EXCEPTION,
                    "__setstate__",
                    Shape.METHOD,
                    null,
                    "__setstate__($self, state, /)\n--\n\n",
                    TypeDict::exceptionSetstate);

    /** {@code OSError.__reduce__}: the same two or three places, with the file names put back. */
    static final Member OS_ERROR_REDUCE =
            new Member(
                    ExceptionTypes.OS_ERROR,
                    "__reduce__",
                    Shape.METHOD,
                    null,
                    "__reduce__($self, /)\n--\n\n",
                    TypeDict::oSErrorReduce);

    /**
     * {@code BaseExceptionGroup.__new__(cls, message, exceptions)}: the creator both group classes and
     * any subclass of them inherit.
     *
     * <p>Unlike {@code BaseException}'s, this one reports itself under the class that holds it —
     * {@code ExceptionGroup.__new__.__qualname__} is {@code BaseExceptionGroup.__new__} — and keywords
     * are read and thrown away rather than refused, because the two arguments are parsed out of the
     * positional tuple only. The refusal for a named argument belongs to {@code __init__}, which runs
     * after the class has already been chosen.
     */
    static final Member GROUP_NEW =
            new Member(
                    ExceptionTypes.BASE_EXCEPTION_GROUP,
                    "__new__",
                    Shape.RAW,
                    null,
                    NEW_DOC,
                    TypeDict::groupNew);

    /** {@code BaseExceptionGroup.__init__(self, *args)}: the arguments taken over, keywords refused. */
    static final Member GROUP_INIT =
            new Member(
                    ExceptionTypes.BASE_EXCEPTION_GROUP,
                    "__init__",
                    Shape.WRAPPER,
                    null,
                    INIT_DOC,
                    TypeDict::groupInit);

    /**
     * {@code g.derive(exceptions)}: a group of the same shape holding the children given.
     *
     * <p>The three group methods are the rows whose clinic block names no sentence at all: the table is
     * what the text holds, and so {@code __doc__} reads {@code None} while {@code __text_signature__}
     * reads the arguments.
     */
    static final Member GROUP_DERIVE =
            new Member(
                    ExceptionTypes.BASE_EXCEPTION_GROUP,
                    "derive",
                    Shape.METHOD,
                    null,
                    "derive($self, excs, /)\n--\n\n",
                    TypeDict::groupDerive);

    /** {@code g.split(matcher)}: the matching part and the rest, as a two-tuple. */
    static final Member GROUP_SPLIT =
            new Member(
                    ExceptionTypes.BASE_EXCEPTION_GROUP,
                    "split",
                    Shape.METHOD,
                    null,
                    "split($self, matcher_value, /)\n--\n\n",
                    TypeDict::groupSplit);

    /** {@code g.subgroup(matcher)}: the matching part alone, or {@code None}. */
    static final Member GROUP_SUBGROUP =
            new Member(
                    ExceptionTypes.BASE_EXCEPTION_GROUP,
                    "subgroup",
                    Shape.METHOD,
                    null,
                    "subgroup($self, matcher_value, /)\n--\n\n",
                    TypeDict::groupSubgroup);

    private TypeDict() {
    }

    /**
     * The one dictionary each built-in type keeps, as CPython's {@code tp_dict} is one pointer per type.
     *
     * <p>{@code int.__dict__ == int.__dict__} is true while {@code int.__dict__ is int.__dict__} is false
     * because the read makes a fresh {@link PyMappingProxy} over this one dictionary every time.
     */
    private static final Map<PyType, PyDict> DECLARED = new ConcurrentHashMap<>();

    /**
     * The members {@code owner} files in its own dictionary, built the first time the type is asked.
     *
     * <p>Put into {@link #DECLARED} empty and filled afterwards rather than built and then added, because
     * filling a table can read another type's table — {@link #fromTable} runs a value class's static
     * initialiser, and the sentences and constants it files may read a type's {@code __doc__}, which is a
     * name in the very dictionary being filled. A table added only after it was finished would be built
     * twice during that recursion, and the second reader would hold a window over the half of it the first
     * build had filled.
     */
    static PyDict declared(PyType owner) {
        PyDict built = DECLARED.get(owner);
        if (built == null) {
            built = PyDict.empty();
            DECLARED.put(owner, built);
            fill(owner, built);
        }
        return built;
    }

    private static void fill(PyType owner, PyDict into) {
        if (owner == PyType.OBJECT) {
            objectTable(into);
            return;
        }
        if (owner == PyType.TYPE) {
            typeTable(into);
            return;
        }
        if (owner == PyType.MAPPING_PROXY) {
            proxyTable(into);
            return;
        }
        if (owner == PyType.NAMESPACE) {
            namespaceTable(into);
            return;
        }
        if (owner == PyType.TRACEBACK) {
            // `traceback` keeps its four names in the type dictionary and answers `dir(tb)` from
            // `tb_dir`, which is why the answer is four names rather than the class's own walk.
            into.put(PyStr.interned("__dir__"), PyTraceback.DIR);
            return;
        }
        if (owner == PyType.FRAME) {
            frameTable(into);
            return;
        }
        if (owner == PyType.BUILTIN_FUNCTION) {
            functionTable(into);
            return;
        }
        if (owner == PyType.METHOD_WRAPPER) {
            methodWrapperTable(into);
            return;
        }
        if (owner == PyType.FUNCTION) {
            functionObjectTable(into);
            return;
        }
        if (owner == PyType.METHOD) {
            methodObjectTable(into);
            return;
        }
        if (owner == PyType.METHOD_DESCRIPTOR) {
            methodDescrTable(into);
            return;
        }
        if (owner == PyType.WRAPPER_DESCRIPTOR) {
            wrapperDescrTable(into);
            return;
        }
        if (owner == PyType.CLASS_METHOD_DESCRIPTOR) {
            classMethodDescrTable(into);
            return;
        }
        if (owner == PyType.GETSET_DESCRIPTOR) {
            getsetDescrTable(into);
            return;
        }
        if (owner == PyType.MEMBER_DESCRIPTOR) {
            memberDescrTable(into);
            return;
        }
        if (owner == PyType.STATIC_METHOD) {
            staticMethodTable(into);
            return;
        }
        if (owner == PyType.CLASS_METHOD) {
            classMethodTable(into);
            return;
        }
        if (owner == PyType.PROPERTY) {
            propertyTable(into);
            return;
        }
        if (owner == PyType.WEAK_REFERENCE) {
            weakRefTable(into);
            return;
        }
        if (owner == PyType.CELL) {
            cellTable(into);
            return;
        }
        if (owner == PyType.BYTES) {
            bytesTable(into);
            return;
        }
        if (owner == PyType.BYTEARRAY) {
            bytearrayTable(into);
            return;
        }
        if (owner == PyType.ARRAY) {
            arrayTable(into);
            return;
        }
        if (owner == PyType.MEMORYVIEW) {
            memoryviewTable(into);
            return;
        }
        if (owner == PyType.MMAP) {
            mmapTable(into);
            return;
        }
        if (owner == PyType.MEMORY_ITERATOR) {
            memoryIteratorTable(into);
            return;
        }
        if (owner == PyType.STR) {
            strTable(into);
            return;
        }
        if (owner == PyType.LIST) {
            listTable(into);
            return;
        }
        if (owner == PyType.DEQUE) {
            dequeTable(into);
            return;
        }
        if (owner == PyType.SIMPLE_QUEUE) {
            simpleQueueTable(into);
            return;
        }
        if (owner == PyType.LOCAL) {
            localTable(into);
            return;
        }
        if (owner == PyType.TUPLE) {
            tupleTable(into);
            return;
        }
        if (owner == PyType.DICT) {
            dictTable(into);
            return;
        }
        // `types.ModuleType` has a table now that a class may be written under it: the reference's
        // module slots are `module_new`, `module_init` and the three attribute hooks, and a subclass
        // reaches them exactly as it reaches `int.__new__`.
        if (owner == PyType.MODULE) {
            moduleTable(into);
            return;
        }
        if (owner == PyType.DICT_KEYS || owner == PyType.DICT_ITEMS) {
            dictViewTable(owner, true, into);
            return;
        }
        if (owner == PyType.DICT_VALUES) {
            dictViewTable(owner, false, into);
            return;
        }
        if (owner == PyType.SET) {
            setTable(into);
            return;
        }
        if (owner == PyType.FROZENSET) {
            frozenSetTable(into);
            return;
        }
        if (owner == PyType.INT) {
            intTable(into);
            return;
        }
        if (owner == PyType.BOOL) {
            boolTable(into);
            return;
        }
        if (owner == PyType.FLOAT) {
            floatTable(into);
            return;
        }
        if (owner == PyType.COMPLEX) {
            complexTable(into);
            return;
        }
        if (owner == PyType.SLICE) {
            sliceTable(into);
            return;
        }
        if (owner == PyType.TEMPLATE) {
            templateTable(into);
            return;
        }
        if (owner == PyType.INTERPOLATION) {
            interpolationTable(into);
            return;
        }
        if (owner == PyType.TEMPLATE_ITERATOR) {
            templateIterTable(into);
            return;
        }
        if (owner == PyType.TOKENIZER_ITER) {
            tokenizerIterTable(into);
            return;
        }
        if (owner == PyType.RANGE) {
            rangeTable(into);
            return;
        }
        if (owner == PyType.CODE) {
            codeTable(into);
            return;
        }
        if (owner == PyType.LINE_ITERATOR
                || owner == PyType.POSITIONS_ITERATOR
                || owner == PyType.BRANCHES_ITERATOR) {
            locationCursorTable(owner, into);
            return;
        }
        if (owner == PyType.RANGE_ITERATOR
                || owner == PyType.LONG_RANGE_ITERATOR
                || isSequenceCursor(owner)) {
            cursorTable(owner, into);
            return;
        }
        if (isHashTableCursor(owner)) {
            hashCursorTable(owner, into);
            return;
        }
        if (owner == PyType.REVERSED) {
            reversedTable(into);
            return;
        }
        if (owner == PyType.ENUMERATE) {
            enumerateTable(into);
            return;
        }
        if (owner == PyType.ZIP || owner == PyType.MAP) {
            zipMapTable(owner, into);
            return;
        }
        if (owner == PyType.FILTER) {
            filterTable(into);
            return;
        }
        if (owner == PyType.NONE) {
            noneTypeTable(into);
            return;
        }
        if (owner == PyType.NOTIMP) {
            notImplementedTable(into);
            return;
        }
        if (owner == PyType.ELLIPSIS) {
            ellipsisTable(into);
            return;
        }
        if (owner == PyType.SUPER) {
            superTable(into);
            return;
        }
        if (owner == PyType.IO_BASE) {
            ioBaseTable(owner, into);
            return;
        }
        if (owner == PyType.TEXT_IO_BASE) {
            textIOBaseTable(owner, into);
            return;
        }
        if (owner == PyType.RAW_IO_BASE) {
            rawIOBaseTable(owner, into);
            return;
        }
        if (owner == PyType.BUFFERED_IO_BASE) {
            bufferedIOBaseTable(owner, into);
            return;
        }
        if (owner == PyStream.TYPE) {
            textIOWrapperTable(owner, into);
            return;
        }
        if (owner == PyType.GENERIC_ALIAS) {
            genericAliasTable(into);
            return;
        }
        if (owner == PyType.GENERIC_ALIAS_ITERATOR) {
            genericAliasCursorTable(owner, into);
            return;
        }
        if (owner.matches(ExceptionTypes.BASE_EXCEPTION)) {
            exceptionTable(owner, into);
            return;
        }
        if (isItertoolsCursor(owner)) {
            // `itertoolsmodule.c` gives every one of its sixteen types a `tp_iter` and a `tp_iternext`,
            // and `PyType_Ready` copies those two slots into the book as `__iter__` and `__next__` —
            // which is why `count(1).__next__` is a name a program may read. The four cursors the
            // builtins hand out file the same pair from their own tables; these sixteen had none.
            fromTable(owner, into);
            Table table = new Table(owner, into);
            // `type(u)` for a class a program wrote under one of these is the class, so the creator the
            // type files has to build the cursor as the class it was handed — the same row
            // `super().__new__(cls, ...)` reaches inside a Python subclass's own `__new__`.
            table.raw("__new__", NEW_DOC, new CursorNew(owner));
            table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
            table.wrapper("__next__", NEXT_DOC, args -> ((PyIterator) args[0]).stepped());
            if (owner == PyType.REPEAT) {
                // `repeat_methods` is the one itertools table with a second row: its remaining count.
                table.method(
                        "__length_hint__",
                        "Private method returning an estimate of len(list(it)).",
                        args -> ((Itertools.Repeat) args[0]).hint());
            }
            return;
        }
        fromTable(owner, into);
    }

    /**
     * {@code frame_getsetlist}, filed so a class-level read finds the descriptor itself.
     *
     * <p>{@code frame.f_locals} answers the live locals when read off a frame, but
     * {@code type(fr).f_locals} is a {@code getset_descriptor} in the reference — that is what
     * {@code inspect.isgetsetdescriptor} reads, and what puts the eleven names in {@code dir(frame)}.
     * {@link PyFrame#getAttr} still owns the instance read; these rows only fill the type dictionary.
     */
    private static void frameTable(PyDict into) {
        Table table = new Table(PyType.FRAME, into);
        // The seven getsets with no setter, in `frame_getsetlist` order.
        for (String name : new String[] {
            "f_back", "f_code", "f_builtins", "f_globals", "f_locals", "f_lasti", "f_generator"
        }) {
            table.getset(name, null, self -> self.getAttr(name), null);
        }
        table.getset(
                "f_lineno", null, self -> self.getAttr("f_lineno"),
                (self, value) -> self.setAttr("f_lineno", value));
        table.getset(
                "f_trace", null, self -> self.getAttr("f_trace"),
                (self, value) -> {
                    if (value == null) {
                        self.delAttr("f_trace");
                    } else {
                        self.setAttr("f_trace", value);
                    }
                });
        table.getset(
                "f_trace_lines", null, self -> self.getAttr("f_trace_lines"),
                (self, value) -> self.setAttr("f_trace_lines", value));
        table.getset(
                "f_trace_opcodes", null, self -> self.getAttr("f_trace_opcodes"),
                (self, value) -> self.setAttr("f_trace_opcodes", value));
        fromTable(PyType.FRAME, into);
    }

    /** Whether {@code owner} is one of the sixteen cursors {@code itertools} declares. */
    private static boolean isItertoolsCursor(PyType owner) {
        return owner == PyType.COUNT
                || owner == PyType.REPEAT
                || owner == PyType.CYCLE
                || owner == PyType.CHAIN
                || owner == PyType.ISLICE
                || owner == PyType.ACCUMULATE
                || owner == PyType.PAIRWISE
                || owner == PyType.BATCHED
                || owner == PyType.COMPRESS
                || owner == PyType.DROPWHILE
                || owner == PyType.FILTERFALSE
                || owner == PyType.TAKE_WHILE
                || owner == PyType.STAR_MAP
                || owner == PyType.ZIP_LONGEST
                || owner == PyType.PERMUTATIONS
                || owner == PyType.PRODUCT;
    }

    /**
     * {@code tp_new} for the itertools cursors: the class gates, then the cursor built as that class.
     *
     * <p>{@code repeat.__new__(sub, ...)} is the row a Python subclass reaches as
     * {@code super().__new__(cls, *args)}, and it is also the row a program reaches by hand. The class it
     * was handed decides the value's type, which is what makes {@code type(u)} the subclass.
     */
    private record CursorNew(PyType owner) implements Method {
        @Override
        public PyObject apply(PyObject[] args, String[] kwNames, String qualified) {
            PyType kind = declaredClass(owner, args, kwNames);
            return Classes.cursorOf(kind, tail(args, kwNames), kwNames);
        }
    }

    /**
     * {@code p.name} for the window {@code p}: the entry under the name, run through its descriptor.
     *
     * <p>A window has no dictionary of its own, so the members are read from the type's table — which is
     * what CPython's {@code PyDescr_NewGetSet} list for {@code mappingproxy} is. The walk stops at the
     * first type that files the name, and {@code object} answers {@code __class__} for the window the
     * same way it does for every other value.
     */
    static PyObject read(PyObject self, String name) {
        PyStr key = PyStr.interned(name);
        for (PyType owner : self.getType().mro()) {
            PyObject entry = owner.namespace().get(key);
            if (entry != null) {
                return Descriptors.get(entry, self, owner);
            }
        }
        return Slots.DECLINED;
    }

    /**
     * {@code GenericAlias}'s own dictionary: the creator and the base-list hook.
     *
     * <p>The reference files {@code ga_new} as {@code tp_new} and {@code __origin__}, {@code __args__} and
     * {@code __parameters__} as getsets; this runtime answers the three names in {@link PyGenericAlias}'s
     * own {@code getAttr}, so only the creator and {@code __mro_entries__} have to be filed here — the
     * creator is what a class Python writes under the alias calls as {@code super().__new__(cls, origin,
     * args)}, and the hook is what {@code class C(List[int])} asks a non-class base for.
     */
    private static void genericAliasTable(PyDict into) {
        Table table = new Table(PyType.GENERIC_ALIAS, into);
        table.raw("__new__", NEW_DOC, TypeDict::genericAliasNew);
        // `super().__repr__()` from a Python subclass has to reach `ga_repr` itself.
        table.method("__repr__", null, (Receiver) args ->
                PyStr.of(((PyGenericAlias) args[0]).baseRepr()));
        table.method(
                "__mro_entries__", null, (Receiver) args -> ((PyGenericAlias) args[0]).mroEntries());
        // `object.__reduce_ex__` dispatches to a `__reduce__` declared in the type's dictionary, so the
        // reduction has to be filed here as well as answered by `PyGenericAlias.getAttr`.
        table.method("__reduce__", null, (Receiver) args -> ((PyGenericAlias) args[0]).reduction());
        // The subscript slot as a read: `_CallableGenericAlias.__getitem__` calls `super().__getitem__`,
        // which has to reach `ga_getitem` itself rather than the subclass dispatch again.
        table.method("__getitem__", null, (Receiver) args ->
                ((PyGenericAlias) args[0]).rawSubscript(args[1]));
        // `ga_dir`: the origin's names plus the alias's own, which is what `test_dir` reads.
        table.method("__dir__", null, (Receiver) args -> ((PyGenericAlias) args[0]).directory());
    }

    /**
     * {@code ga_iterator}'s dictionary: the two slot rows every cursor files, and its own reduction.
     *
     * <p>{@code ga_iter_reduce} answers {@code (iter, (alias,))} while the cursor still holds the plain
     * alias, and {@code (iter, ())} once it has handed the starred one out — that is how a pickled
     * starred alias comes back as a starred alias rather than as its unstarred original.
     */
    private static void genericAliasCursorTable(PyType owner, PyDict into) {
        Table table = new Table(owner, into);
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__next__", NEXT_DOC, args -> ((PyIterator) args[0]).stepped());
        table.method("__reduce__", null, (Receiver) args ->
                ((PyGenericAlias.Cursor) args[0]).reduction());
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code ga_new}: exactly two positionals and the arguments kept as a tuple.
     *
     * <p>{@code setup_ga} keeps whatever origin it is handed — a PEP 695 alias pickles back through a
     * {@code TypeAliasType} origin — and a non-tuple second argument is one argument of its own, which is
     * what it packs and why {@code GenericAlias(list, int)} prints as {@code list[int]}.
     */
    private static PyObject genericAliasNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType declared = declaredClass(PyType.GENERIC_ALIAS, args, kwNames);
        if (kwNames != null && kwNames.length != 0) {
            // `_PyArg_NoKeywords` is the reference's first question, so a keyword is refused even when
            // the positions line up.
            throw Slots.typeError("GenericAlias() takes no keyword arguments");
        }
        int given = Arguments.positional(args, kwNames);
        if (given != 3) {
            throw Slots.typeError("GenericAlias() takes exactly 2 arguments (%d given)", given - 1);
        }
        PyObject origin = args[1];
        PyObject[] arguments =
                args[2] instanceof PyTuple pair ? pair.getArray() : new PyObject[] {args[2]};
        return PyGenericAlias.ofType(declared, origin, arguments);
    }

    /**
     * {@code SubClass(list, float)}: an alias of a class written over {@code types.GenericAlias}.
     *
     * <p>The creator is inherited rather than declared, so the class being instantiated is already known
     * and the two arguments are the pair the constructor takes — origin and arguments, with the same
     * spreading rule for a tuple second argument.
     */
    static PyObject genericAliasOfType(PyType declared, PyObject[] args, String[] kwNames) {
        if (kwNames != null && kwNames.length != 0) {
            throw Slots.typeError("%s() takes no keyword arguments", declared.name());
        }
        if (args.length != 2) {
            throw Slots.typeError(
                    "%s() takes exactly 2 arguments (%d given)", declared.name(), args.length);
        }
        PyObject origin = args[0];
        PyObject[] arguments =
                args[1] instanceof PyTuple pair ? pair.getArray() : new PyObject[] {args[1]};
        return PyGenericAlias.ofType(declared, origin, arguments);
    }

    /**
     * {@code object}'s own dictionary, as the reference interpreter files it: twenty-four names.
     *
     * <p>Fourteen are slot wrappers — the C functions every value inherits and that nothing below
     * {@code object} replaces unless a type declares its own. Three are pickle's helpers, one is the
     * formatter, one the size, one {@code dir()}'s default, and two are {@code METH_CLASS} methods that
     * bind the class they were read from rather than any value. {@code __class__} is the only getset, and
     * {@code __doc__} is not a descriptor at all: a static type's sentence is a plain string in its
     * dictionary, which is why {@code BaseException.__doc__} is read out of the class rather than
     * inherited.
     */
    private static void objectTable(PyDict into) {
        PyType owner = PyType.OBJECT;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::objectNew);
        table.wrapper("__repr__", REPR_DOC, TypeDict::objectRepr);
        // `object.__hash__` is `_Py_HashPointer`, the identity hash — not `hash()`, which would ask the
        // value's own `__hash__` and hand the name straight back to itself. `_pydecimal` names this method
        // from inside `Decimal.__hash__` for the NaN case, so asking `hash()` here recurses until the stack
        // gives out.
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(args[0].identityHash()));
        // `object.__str__` is `object_str`, which asks the *repr* slot — not `str()` again. A class that
        // names `object.__str__` as its own (doctest's `DocTestCase` does) would otherwise find this
        // wrapper through `displayed("__str__")` and call itself forever.
        table.wrapper("__str__", STR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__getattribute__", GETATTR_DOC, TypeDict::objectGetAttribute);
        table.wrapper("__setattr__", SETATTR_DOC, TypeDict::objectSetAttribute);
        table.wrapper("__delattr__", DELATTR_DOC, TypeDict::objectDelAttribute);
        table.wrapper("__lt__", LT_DOC, (args, kw, q) -> identity(args, CompareOp.LT));
        table.wrapper("__le__", LE_DOC, (args, kw, q) -> identity(args, CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, (args, kw, q) -> identity(args, CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, TypeDict::objectNe);
        table.wrapper("__gt__", GT_DOC, (args, kw, q) -> identity(args, CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, (args, kw, q) -> identity(args, CompareOp.GE));
        table.wrapper("__init__", INIT_DOC, OBJECT_INIT);
        table.method("__reduce_ex__", REDUCE_EX_DOC, TypeDict::objectReduceEx);
        table.method("__reduce__", REDUCE_DOC, TypeDict::objectReduce);
        table.method("__getstate__", GETSTATE_DOC, TypeDict::objectState);
        table.classMethod("__subclasshook__", SUBCLASS_HOOK_DOC, TypeDict::subclassHook, METH_O_ON_TYPE);
        table.put("__init_subclass__", INIT_SUBCLASS);
        table.method("__format__", FORMAT_DOC, TypeDict::objectFormat);
        table.method("__sizeof__", SIZEOF_DOC, TypeDict::objectSize);
        table.method("__dir__", DIR_DOC, TypeDict::objectDir);
        table.getset("__class__", CLASS_DOC, ClassAttribute::read, TypeDict::writeClass);
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code type.__or__}, which PEP 604 makes the union constructor: {@code int | str}.
     *
     * <p>The wrapper is reachable as an attribute as well as through the operator, and the reference's own
     * answer to an operand it cannot absorb is {@code NotImplemented} — the operator then writes the
     * unsupported-operand sentence, while a direct call simply shows the sentinel.
     */
    private static PyObject typeOr(PyObject[] args, String[] kwNames, String qualified) {
        return PyUnionType.operand(args[1])
                ? PyUnionType.of(args[0], args[1])
                : PyNotImplemented.INSTANCE;
    }

    /** {@code type.__ror__}: the union with the left operand first, and the same refusal. */
    private static PyObject typeRor(PyObject[] args, String[] kwNames, String qualified) {
        return PyUnionType.operand(args[1])
                ? PyUnionType.of(args[1], args[0])
                : PyNotImplemented.INSTANCE;
    }

    /**
     * {@code type}'s own dictionary: the thirty-four names every class inherits through its metatype.
     *
     * <p>Five of the names already existed as {@link #NEW}, {@link #INIT}, {@link #CALL}, {@link #MRO},
     * {@link #PREPARE}, {@link #INSTANCE_CHECK} and {@link #SUBCLASS_CHECK}, and are filed here as the
     * same objects so that {@code type.__dict__['mro'] is type.mro} stays true. The rest are new: six
     * {@code member_descriptor}s over the C struct's own fields — the three sizes and two offsets are
     * composed by {@link TypeLayout}, and {@code __base__} is read from the class — and twelve
     * {@code getset_descriptor}s over the names a class reports about itself, which are now the half of
     * {@link PyType#getAttr} a program can reach through the dictionary.
     */
    private static void typeTable(PyDict into) {
        PyType owner = PyType.TYPE;
        Table table = new Table(owner, into);
        table.put("__new__", NEW);
        // `type_repr` spells the class itself; it must not go through the receiver's `tp_repr`, or a
        // metaclass that overrides `__repr__` would recurse (`_AnyMeta.__repr__` calling
        // `super().__repr__()` is the case `test_typing` measures).
        table.wrapper("__repr__", REPR_DOC, args -> {
            if (args[0] instanceof PyType type) {
                return PyStr.of(type.directRepr());
            }
            throw Slots.typeError(
                    "descriptor '__repr__' for 'type' objects doesn't apply to a '%s' object",
                    args[0].getType().name());
        });
        table.put("__call__", CALL);
        table.wrapper("__getattribute__", GETATTR_DOC, TypeDict::typeGetAttribute);
        table.wrapper("__setattr__", SETATTR_DOC, TypeDict::typeSetAttribute);
        table.wrapper("__delattr__", DELATTR_DOC, TypeDict::typeDelAttribute);
        table.put("__init__", INIT);
        table.wrapper("__or__", OR_DOC, TypeDict::typeOr);
        table.wrapper("__ror__", ROR_DOC, TypeDict::typeRor);
        table.put("mro", MRO);
        table.method("__subclasses__", SUBCLASSES_DOC, TypeDict::subclasses);
        table.put("__prepare__", PREPARE);
        table.put("__instancecheck__", INSTANCE_CHECK);
        table.put("__subclasscheck__", SUBCLASS_CHECK);
        table.method("__dir__", TYPE_DIR_DOC, TypeDict::typeDir);
        table.method("__sizeof__", TYPE_SIZEOF_DOC, TypeDict::typeSize);
        table.member("__basicsize__", self -> PyInt.of(TypeLayout.basicsize((PyType) self)));
        table.member("__itemsize__", self -> PyInt.of(TypeLayout.itemsize((PyType) self)));
        table.member("__flags__", self -> PyInt.of(TypeLayout.flags((PyType) self)));
        table.member("__weakrefoffset__", self -> PyInt.of(TypeLayout.weakrefoffset((PyType) self)));
        table.member("__base__", TypeDict::baseOf);
        table.member("__dictoffset__", self -> PyInt.of(TypeLayout.dictoffset((PyType) self)));
        table.getset("__name__", null, TypeDict::nameOf, writesIdentity("__name__"));
        table.getset("__qualname__", null, TypeDict::nameOf, writesIdentity("__qualname__"));
        table.getset("__bases__", null, TypeDict::basesOf, writesBases());
        table.getset("__mro__", null, TypeDict::mroOf, null);
        table.getset("__module__", null, TypeDict::moduleOf, writesModule());
        table.getset(
                "__abstractmethods__",
                null,
                TypeDict::abstractMethods,
                filesAbstractMethods());
        table.getset("__dict__", null, TypeDict::dictOf, null);
        table.getset("__doc__", null, TypeDict::docOf, writes("__doc__"));
        table.getset("__text_signature__", null, TypeDict::signatureOfKind, null);
        table.getset("__annotations__", null, TypeDict::annotationsOf, writesAnnotations());
        table.getset("__annotate__", null, TypeDict::annotateOf, writesAnnotate());
        table.getset("__type_params__", null, TypeDict::typeParamsOf, writes("__type_params__"));
    }

    /**
     * {@code type_get_text_signature}: the table cut out of the type's own {@code tp_doc}.
     *
     * <p>The same text two knives read: {@code reversed.__doc__} is the sentence with its argument table cut
     * off the front, and {@code reversed.__text_signature__} is nothing but the table. A type written down
     * without one answers {@code None}, and the name it is looked for under is only the half of the type's
     * name after the last dot — which is how a class nested in another reports a table its body wrote as
     * {@code Nested(a)} and nothing at all when the same body wrote {@code Holder.Nested(a)}. Every type
     * reaches the field, heap or not, so a class Python wrote answers from the docstring {@code type_new}
     * copied at the build: it reports a table while {@code __doc__} and its own dictionary keep the string
     * whole, and a later {@code X.__doc__ = text} rewrites those two but not this answer, which stays the
     * table the text handed over when the class was made.
     */
    private static PyObject signatureOfKind(PyObject target) {
        PyType owner = (PyType) target;
        return PyNativeFunction.signatureOfType(
                owner.filedName(),
                owner.docText(),
                owner instanceof PyClass,
                owner.matches(ExceptionTypes.BASE_EXCEPTION));
    }

    /**
     * {@code mappingproxy}'s own dictionary: the twenty-five names a window answers itself with.
     *
     * <p>Seventeen are the slots that hand the <em>mapping</em> underneath to CPython rather than the
     * window — which is why {@code p | {}} answers a dict — and six are {@code PyMethodDef}s over the same
     * mapping. There is no {@code __setitem__} or {@code __delitem__} among them, and that absence is the
     * whole of why writing through a window complains about a missing attribute rather than about a type
     * that will not be written.
     */
    private static void proxyTable(PyDict into) {
        PyType owner = PyType.MAPPING_PROXY;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::proxyNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(args[0].hash()));
        table.wrapper("__str__", STR_DOC, args -> PyStr.of(args[0].str()));
        table.wrapper("__lt__", LT_DOC, (args, kw, q) -> windowed(args, CompareOp.LT));
        table.wrapper("__le__", LE_DOC, (args, kw, q) -> windowed(args, CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, (args, kw, q) -> windowed(args, CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, (args, kw, q) -> windowed(args, CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, (args, kw, q) -> windowed(args, CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, (args, kw, q) -> windowed(args, CompareOp.GE));
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__or__", OR_DOC, TypeDict::windowOr);
        table.wrapper("__ror__", ROR_DOC, TypeDict::windowOr);
        table.wrapper("__ior__", IOR_DOC, TypeDict::refuseIor);
        table.wrapper("__len__", LEN_DOC, args -> args[0].length());
        table.wrapper("__getitem__", GETITEM_DOC, (args, kw, q) -> args[0].getItem(args[1]));
        table.wrapper(
                "__contains__", CONTAINS_DOC, (args, kw, q) -> args[0].contains(args[1]));
        table.method("get", GET_DOC, TypeDict::proxyGet);
        table.method("keys", KEYS_DOC, args -> proxyCall(args[0], "keys"), METH_NOARGS);
        table.method("values", VALUES_DOC, args -> proxyCall(args[0], "values"), METH_NOARGS);
        table.method("items", ITEMS_DOC, args -> proxyCall(args[0], "items"), METH_NOARGS);
        table.method("copy", COPY_DOC, args -> proxyCall(args[0], "copy"), METH_NOARGS);
        table.genericSubscript(PROXY_CLASS_GETITEM_DOC);
        table.method("__reversed__", REVERSED_DOC, args -> reversedKeys(args[0]), METH_NOARGS);
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code builtin_function_or_method}'s own dictionary, as {@code methodobject.c} files it: sixteen
     * names.
     *
     * <p>Nine are slot wrappers — {@code tp_repr}, {@code tp_hash}, {@code tp_call} and the six halves of
     * {@code tp_richcompare} — and they are where {@code all.__repr__()} gets its answer and
     * {@code all.__repr__(all)} its complaint, because a wrapper hands the receiver as the first argument
     * and checks the count before calling anything. The four orderings decline the way
     * {@code method_richcompare} does: the six rows share one C function that answers only {@code ==} and
     * {@code !=}, so {@code all < any} is {@code NotImplemented} out of the wrapper even though the
     * operator itself has nowhere to go afterwards and raises.
     *
     * <p>{@code __reduce__} is the one {@code PyMethodDef} of the record and {@code __module__} the one
     * {@code PyMemberDef}, and that difference is the whole of why only one of the eleven can be written:
     * a member is storage over a field of the object, while every other name here is a read. The last five
     * are {@code PyGetSetDef}s over the same three fields, each answering what the value's own attribute
     * read answers, so the descriptor a dictionary lookup hands out and the string a person prints are cut
     * from one text.
     */
    private static void functionTable(PyDict into) {
        PyType owner = PyType.BUILTIN_FUNCTION;
        Table table = new Table(owner, into);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(args[0].hash()));
        table.wrapper(
                "__call__",
                CALL_DOC,
                (args, kwNames, qualified) ->
                        args[0].call(tail(args, kwNames), PyBoundMethod.keywordTuple(kwNames)));
        table.wrapper("__lt__", LT_DOC, functionCompare(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, functionCompare(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, functionCompare(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, functionCompare(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, functionCompare(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, functionCompare(CompareOp.GE));
        table.method("__reduce__", "__reduce__($self, /)\n--\n\n", args -> functionReduce(args[0]));
        table.member("__module__", null, TypeDict::moduleRead, TypeDict::moduleWrite);
        table.getset("__doc__", null, self -> self.getAttr("__doc__"), null);
        table.getset("__name__", null, self -> self.getAttr("__name__"), null);
        table.getset("__qualname__", null, self -> self.getAttr("__qualname__"), null);
        table.getset("__self__", null, self -> self.getAttr("__self__"), null);
        table.getset("__text_signature__", null, self -> self.getAttr("__text_signature__"), null);
    }

    /**
     * {@code method-wrapper}'s own dictionary, as {@code descrobject.c} files it: the same sixteen-name shape
     * {@link #functionTable} gives {@code builtin_function_or_method}, over a callable that is a bound slot —
     * {@code __self__} where that one has a writable {@code __module__}, and the value rather than the type in
     * what {@code __reduce__} names.
     *
     * <p>Nine rows are {@code add_operators} over the four slots this type fills — {@code tp_repr}, {@code
     * tp_hash}, {@code tp_call} and the six halves of {@code tp_richcompare} — and each runs the slot over the
     * value the wrapper holds while saying something about the wrapper: {@code wrapper_repr} words the
     * descriptor's name beside the value's class and address, {@code wrapper_hash} mixes the value's identity
     * with the descriptor's pointer, and {@code wrapper_call} hands {@code wp->self} to {@code
     * wrapperdescr_raw_call} with the tail of its own arguments, which is what makes {@code
     * (3).__add__.__call__(4)} the same 7 as {@code (3).__add__(4)}. The six ordering rows decline whatever they
     * are asked, because {@code wrapper_richcompare} ranks nothing and answers equality out of the descriptor
     * and the value together — the only pair a program has, since every read makes a fresh wrapper.
     *
     * <p>{@code __reduce__} and {@code __self__} are the record's one {@code PyMethodDef} and its one
     * {@code PyMemberDef}, and the pair is the difference from the unbound half of this family: where a
     * descriptor pickles as the type and the name, the wrapper that was bound from it pickles as the value and
     * the name, and {@code __self__} is the one name here a program can read but never write, since {@code
     * wrapper_members} registers it {@code Py_READONLY}. The five getsets after them read out of the
     * descriptor rather than the value — the name it was filed under, the class that filed it, the sentence and
     * the table its {@code ml_doc} carries — so a wrapper answers the same five reads as the descriptor it was
     * made from. This type files no {@code tp_doc}, so {@code type_dict_set_doc} leaves the dictionary alone
     * and the {@code __doc__} row is what a read of {@code method-wrapper.__doc__} hands out — the descriptor
     * itself.
     */
    private static void methodWrapperTable(PyDict into) {
        PyType owner = PyType.METHOD_WRAPPER;
        Table table = new Table(owner, into);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(args[0].hash()));
        table.wrapper(
                "__call__",
                CALL_DOC,
                (args, kwNames, qualified) ->
                        args[0].call(tail(args, kwNames), PyBoundMethod.keywordTuple(kwNames)));
        table.wrapper("__lt__", LT_DOC, wrapperCompare(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, wrapperCompare(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, wrapperCompare(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, wrapperCompare(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, wrapperCompare(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, wrapperCompare(CompareOp.GE));
        table.method("__reduce__", null, TypeDict::wrapperReduce, METH_NOARGS);
        table.member("__self__", self -> self.getAttr("__self__"));
        table.getset("__objclass__", null, self -> self.getAttr("__objclass__"), null);
        table.getset("__name__", null, self -> self.getAttr("__name__"), null);
        table.getset("__qualname__", null, self -> self.getAttr("__qualname__"), null);
        table.getset("__doc__", null, self -> self.getAttr("__doc__"), null);
        table.getset(
                "__text_signature__", null, self -> self.getAttr("__text_signature__"), null);
    }

    /**
     * {@code method_descriptor}'s own dictionary, as {@code descrobject.c} files it: nine names.
     *
     * <p>{@code type_ready_fill_dict} runs {@code add_operators} first, and that copies each filled slot of
     * the type into its dictionary as a {@code wrapper_descriptor}, which is why three of the nine are slot
     * rows before {@code descr_methods}'s one row and {@code descr_members}' two fields: {@code __repr__}
     * and {@code __call__} are what {@code method_repr} and {@code PyVectorcall_Call} leave behind, and
     * {@code __get__} is {@code method_get}. The two members and the three getsets after them are the
     * same lists every other kind of this family files, and the last of the three is the one name this
     * kind has that the {@code PyDescrObject} family's two writable kinds do not.
     */
    private static void methodDescrTable(PyDict into) {
        PyType owner = PyType.METHOD_DESCRIPTOR;
        Table table = new Table(owner, into);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper(
                "__call__",
                CALL_DOC,
                (args, kwNames, qualified) ->
                        args[0].call(tail(args, kwNames), PyBoundMethod.keywordTuple(kwNames)));
        table.wrapper("__get__", DESCR_GET_DOC, TypeDict::descrRead);
        table.method("__reduce__", null, TypeDict::descrReduce, METH_NOARGS);
        table.member("__objclass__", self -> self.getAttr("__objclass__"));
        table.member("__name__", self -> self.getAttr("__name__"));
        table.getset("__doc__", null, self -> self.getAttr("__doc__"), null);
        table.getset("__qualname__", null, self -> self.getAttr("__qualname__"), null);
        table.getset("__text_signature__", null, self -> self.getAttr("__text_signature__"), null);
    }

    /**
     * {@code wrapper_descriptor}'s dictionary: the nine names of {@link #methodDescrTable}, under the
     * type a slot wrapper is kept in.
     *
     * <p>{@code PyWrapperDescr_Type} files the same {@code descr_methods} and {@code descr_members} lists
     * and a {@code wrapperdescr_getset} whose three sentences are read off {@code d_base->doc} — the slot
     * definition's own text — rather than off a {@code PyMethodDef}. That is why the two kinds are one
     * shape here, and why {@code object.__dict__["__init__"].__doc__} and {@code
     * wrapper_descriptor.__dict__["__doc__"].__doc__} answer from the same table: {@code
     * wrapperdescr_get_doc} is {@code _PyType_GetDocFromInternalDoc} with a different struct to read.
     */
    private static void wrapperDescrTable(PyDict into) {
        PyType owner = PyType.WRAPPER_DESCRIPTOR;
        Table table = new Table(owner, into);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper(
                "__call__",
                CALL_DOC,
                (args, kwNames, qualified) ->
                        args[0].call(tail(args, kwNames), PyBoundMethod.keywordTuple(kwNames)));
        table.wrapper("__get__", DESCR_GET_DOC, TypeDict::descrRead);
        table.method("__reduce__", null, TypeDict::descrReduce, METH_NOARGS);
        table.member("__objclass__", self -> self.getAttr("__objclass__"));
        table.member("__name__", self -> self.getAttr("__name__"));
        table.getset("__doc__", null, self -> self.getAttr("__doc__"), null);
        table.getset("__qualname__", null, self -> self.getAttr("__qualname__"), null);
        table.getset("__text_signature__", null, self -> self.getAttr("__text_signature__"), null);
    }

    /**
     * {@code classmethod_descriptor}'s dictionary: eight names, the nine above without pickle's one.
     *
     * <p>{@code PyClassMethodDescr_Type} files no {@code tp_methods} at all, so {@code
     * object.__dict__["__subclasshook__"].__reduce__} reaches past this dictionary to {@code object}'s and
     * refuses the pickle in {@code object_reduce}'s words — "cannot pickle 'classmethod_descriptor'
     * object" — where its two neighbours answer {@code (getattr, (<class 'object'>, '__subclasshook__'))}.
     * The {@code __call__} row is {@code classmethoddescr_call}, which binds the class it was handed and
     * calls the result, so the argument that names no class at all is refused with this type's own
     * sentence rather than the one the method's parameter list would write.
     */
    private static void classMethodDescrTable(PyDict into) {
        PyType owner = PyType.CLASS_METHOD_DESCRIPTOR;
        Table table = new Table(owner, into);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper(
                "__call__",
                CALL_DOC,
                (args, kwNames, qualified) ->
                        args[0].call(tail(args, kwNames), PyBoundMethod.keywordTuple(kwNames)));
        table.wrapper("__get__", DESCR_GET_DOC, TypeDict::descrRead);
        table.member("__objclass__", self -> self.getAttr("__objclass__"));
        table.member("__name__", self -> self.getAttr("__name__"));
        table.getset("__doc__", null, self -> self.getAttr("__doc__"), null);
        table.getset("__qualname__", null, self -> self.getAttr("__qualname__"), null);
        table.getset("__text_signature__", null, self -> self.getAttr("__text_signature__"), null);
    }

    /**
     * {@code getset_descriptor}'s dictionary: eight names, and the first of the two kinds that can write.
     *
     * <p>{@code tp_descr_set} is filled here, so {@code add_operators} files it twice over — once as {@code
     * __set__} and once as {@code __delete__}, two entries of {@code slotdefs} over the one slot with {@code
     * wrap_descr_delete} handing {@code PyArg_UnpackTuple} a {@code NULL} where {@code wrap_descr_set} hands
     * a name. There is no {@code tp_call} and no {@code tp_methods}, so
     * neither {@code __call__} nor pickle's {@code __reduce__} is a name this dictionary holds, and
     * {@code getset_getset} stops at the two names it shares with {@code member_getset}.
     */
    private static void getsetDescrTable(PyDict into) {
        PyType owner = PyType.GETSET_DESCRIPTOR;
        Table table = new Table(owner, into);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__get__", DESCR_GET_DOC, TypeDict::descrRead);
        table.wrapper("__set__", DESCR_SET_DOC, TypeDict::descrWrite);
        table.wrapper("__delete__", DESCR_DELETE_DOC, TypeDict::descrRemove);
        table.member("__objclass__", self -> self.getAttr("__objclass__"));
        table.member("__name__", self -> self.getAttr("__name__"));
        table.getset("__doc__", null, self -> self.getAttr("__doc__"), null);
        table.getset("__qualname__", null, self -> self.getAttr("__qualname__"), null);
    }

    /**
     * {@code member_descriptor}'s dictionary: the eight of {@link #getsetDescrTable} plus pickle's row.
     *
     * <p>Only {@code tp_methods} separates the two writing kinds: {@code PyMemberDescr_Type} files {@code
     * descr_methods} where {@code PyGetSetDescr_Type} files none, so {@code del} and the write reach the
     * field's own refusal — "readonly attribute", the sentence {@code PyMember_SetOne} has for a {@code
     * Py_READONLY} table — and {@code __reduce__} answers from this dictionary instead of inheriting
     * {@code object}'s complaint.
     */
    private static void memberDescrTable(PyDict into) {
        PyType owner = PyType.MEMBER_DESCRIPTOR;
        Table table = new Table(owner, into);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__get__", DESCR_GET_DOC, TypeDict::descrRead);
        table.wrapper("__set__", DESCR_SET_DOC, TypeDict::descrWrite);
        table.wrapper("__delete__", DESCR_DELETE_DOC, TypeDict::descrRemove);
        table.method("__reduce__", null, TypeDict::descrReduce, METH_NOARGS);
        table.member("__objclass__", self -> self.getAttr("__objclass__"));
        table.member("__name__", self -> self.getAttr("__name__"));
        table.getset("__doc__", null, self -> self.getAttr("__doc__"), null);
        table.getset("__qualname__", null, self -> self.getAttr("__qualname__"), null);
    }

    /**
     * {@code staticmethod}'s own dictionary, as {@code funcobject.c} files it: thirteen names.
     *
     * <p>{@code add_operators} runs first, and this is the first type of the four whose slots it fills
     * here that has a {@code tp_call}: {@code sm_call} is why {@code Scores.__dict__["weight"](9)} is a
     * call of the wrapped function rather than a complaint, and it is the single row that separates these
     * thirteen from {@code classmethod}'s twelve. {@code tp_descr_get} is {@code sm_descr_get}, which
     * hands back the field without binding it, and {@code tp_init} is {@code sm_init} — whose two gates
     * name the type plainly in the legacy family's words, "staticmethod expected 1 argument, got 0",
     * because {@code PyArg_UnpackTuple} is handed "staticmethod" and {@code _PyArg_NoKeywords} the same.
     *
     * <p>The two members are one {@code _Py_T_OBJECT} offset read twice over, both {@code Py_READONLY}, so
     * {@code __func__} and {@code __wrapped__} answer the same callable from two descriptors that are not
     * equal to each other. The four getsets after them are the wrapper's dictionary: {@code __dict__} is
     * the generic pair, {@code __annotations__} and {@code __annotate__} are read off the callable and
     * cached into it, and {@code __isabstractmethod__} — like {@code property}'s — has no writing half.
     */
    private static void staticMethodTable(PyDict into) {
        PyType owner = PyType.STATIC_METHOD;
        Table table = new Table(owner, into);
        table.raw(
                "__new__", NEW_DOC, (args, kwNames, qualified) -> wrapperNew(owner, args, kwNames));
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper(
                "__call__",
                CALL_DOC,
                (args, kwNames, qualified) ->
                        Slots.call(
                                ((PyCallableWrapper) args[0]).wrapped(),
                                tail(args, kwNames),
                                PyBoundMethod.keywordTuple(kwNames)));
        table.wrapper("__get__", DESCR_GET_DOC, TypeDict::descrRead);
        table.wrapper(
                "__init__",
                INIT_DOC,
                (args, kwNames, qualified) -> wrapperInit(owner, args, kwNames));
        table.genericSubscript(null);
        table.member("__func__", self -> ((PyCallableWrapper) self).wrapped());
        table.member("__wrapped__", self -> ((PyCallableWrapper) self).wrapped());
        table.getset(
                "__isabstractmethod__",
                null,
                self -> ((PyCallableWrapper) self).abstractFlag(),
                null);
        table.getset(
                "__dict__",
                null,
                self -> ((PyCallableWrapper) self).held(),
                (self, value) -> ((PyCallableWrapper) self).replaceDict(value));
        table.getset(
                "__annotations__",
                null,
                self -> ((PyCallableWrapper) self).wrappedAttribute("__annotations__"),
                (self, value) ->
                        ((PyCallableWrapper) self)
                                .writeWrappedAttribute("__annotations__", value));
        table.getset(
                "__annotate__",
                null,
                self -> ((PyCallableWrapper) self).wrappedAttribute("__annotate__"),
                (self, value) ->
                        ((PyCallableWrapper) self).writeWrappedAttribute("__annotate__", value));
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code classmethod}'s dictionary: the thirteen above without {@code tp_call}, so twelve.
     *
     * <p>{@code PyClassMethod_Type} fills no {@code tp_call}, which is the whole difference between the
     * two — {@code C.__dict__["m"]()} refuses as {@code TypeError: 'classmethod' object is not callable}
     * where the same read of a staticmethod row calls. {@code cm_descr_get} is the other half that
     * differs, and it is a row of the same shape: {@code PyMethod_New} over the field and the class, which
     * is why binding a wrapper around {@code None} still answers a {@code method}.
     */
    private static void classMethodTable(PyDict into) {
        PyType owner = PyType.CLASS_METHOD;
        Table table = new Table(owner, into);
        table.raw(
                "__new__", NEW_DOC, (args, kwNames, qualified) -> wrapperNew(owner, args, kwNames));
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__get__", DESCR_GET_DOC, TypeDict::descrRead);
        table.wrapper(
                "__init__",
                INIT_DOC,
                (args, kwNames, qualified) -> wrapperInit(owner, args, kwNames));
        table.genericSubscript(null);
        table.member("__func__", self -> ((PyCallableWrapper) self).wrapped());
        table.member("__wrapped__", self -> ((PyCallableWrapper) self).wrapped());
        table.getset(
                "__isabstractmethod__",
                null,
                self -> ((PyCallableWrapper) self).abstractFlag(),
                null);
        table.getset(
                "__dict__",
                null,
                self -> ((PyCallableWrapper) self).held(),
                (self, value) -> ((PyCallableWrapper) self).replaceDict(value));
        table.getset(
                "__annotations__",
                null,
                self -> ((PyCallableWrapper) self).wrappedAttribute("__annotations__"),
                (self, value) ->
                        ((PyCallableWrapper) self)
                                .writeWrappedAttribute("__annotations__", value));
        table.getset(
                "__annotate__",
                null,
                self -> ((PyCallableWrapper) self).wrappedAttribute("__annotate__"),
                (self, value) ->
                        ((PyCallableWrapper) self).writeWrappedAttribute("__annotate__", value));
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code property}'s own dictionary, as {@code descrobject.c} files it: fifteen names.
     *
     * <p>Two of the four wrappers after {@code __new__} are the halves of one slot: {@code property} has a
     * {@code tp_descr_set} whatever it holds, and {@code add_operators} copies that pointer twice over, as
     * the {@code __set__} and the {@code __delete__} row. {@code __init__} is the one row of these fifteen
     * that takes keywords at all — {@code wrap_init} hands the whole argument list to {@code property_init}
     * — and it is the only route to the five fields, which is why a value made by {@code __new__} alone has
     * nothing in any of them and reads {@code None} for the three functions and no {@code __name__} at all.
     *
     * <p>The three members and the {@code __doc__} beside them are one {@code _Py_T_OBJECT} offset each, and
     * only the last is written with anything but {@code Py_READONLY}: the docstring a property carries is
     * storage a program may rewrite and empty, and {@code del p.__doc__} leaves {@code None} behind rather
     * than complaining. The two getsets are the name {@code __set_name__} was handed and the abstract flag
     * read off the three functions, and the first of those has a setter while the second has none — which is
     * why {@code p.__name__ = 'x'} answers {@code None} and {@code p.__isabstractmethod__ = True} says the
     * field is not writable. There is no {@code __repr__} and no {@code __call__} row, because the struct
     * fills neither slot.
     */
    private static void propertyTable(PyDict into) {
        PyType owner = PyType.PROPERTY;
        Table table = new Table(owner, into);
        table.raw(
                "__new__",
                NEW_DOC,
                (args, kwNames, qualified) -> {
                    declaredClass(owner, args, kwNames);
                    return new PyProperty();
                });
        table.wrapper("__get__", DESCR_GET_DOC, TypeDict::descrRead);
        table.wrapper("__set__", DESCR_SET_DOC, TypeDict::propertyWrite);
        table.wrapper("__delete__", DESCR_DELETE_DOC, TypeDict::propertyRemove);
        table.wrapper("__init__", INIT_DOC, TypeDict::propertyInit);
        table.method(
                "getter",
                PROPERTY_GETTER_DOC,
                (args, kwNames, qualified) ->
                        propertyCopy(args, kwNames, qualified, PyProperty.READ),
                PyNativeFunction.METH_O);
        table.method(
                "setter",
                PROPERTY_SETTER_DOC,
                (args, kwNames, qualified) ->
                        propertyCopy(args, kwNames, qualified, PyProperty.WRITE),
                PyNativeFunction.METH_O);
        table.method(
                "deleter",
                PROPERTY_DELETER_DOC,
                (args, kwNames, qualified) ->
                        propertyCopy(args, kwNames, qualified, PyProperty.REMOVE),
                PyNativeFunction.METH_O);
        table.method("__set_name__", PROPERTY_SET_NAME_DOC, TypeDict::propertySetName);
        table.member("fget", self -> ((PyProperty) self).function(PyProperty.READ));
        table.member("fset", self -> ((PyProperty) self).function(PyProperty.WRITE));
        table.member("fdel", self -> ((PyProperty) self).function(PyProperty.REMOVE));
        table.member(
                "__doc__",
                self -> ((PyProperty) self).documentation(),
                (self, value) -> ((PyProperty) self).writeDocumentation(value));
        table.getset(
                "__name__",
                null,
                self -> ((PyProperty) self).nameValue(),
                (self, value) -> ((PyProperty) self).writeName(value));
        table.getset(
                "__isabstractmethod__",
                null,
                self -> ((PyProperty) self).abstractFlag(),
                null);
    }

    /**
     * {@code weakref.ref}'s own dictionary: the creator, the five rows its subclasses call back into, and
     * the read-only {@code __callback__}.
     *
     * <p>The rows live here rather than in a {@link Members} table because they have to be reached the way
     * a class dictionary is reached — {@code WeakMethod.__call__}'s {@code super().__call__()} goes through
     * {@link Specials#declared}, and {@code __hash__ = ref.__hash__} copies the descriptor out of this
     * dictionary. {@link Members} already holds the bodies and hands each of them either a plain {@code
     * PyWeakRef} or a subclass instance, which is what lets one row serve both.
     *
     * <p>{@code __new__} is filed as a {@code raw} row, because {@code WeakMethod}'s own {@code __new__}
     * calls {@code ref.__new__(cls, obj, callback)}: the first argument is the subclass to build rather
     * than the object to refer to, and {@link #declaredClass} is what validates it before the reference is
     * made.
     */
    private static void weakRefTable(PyDict into) {
        Table table = new Table(PyType.WEAK_REFERENCE, into);
        table.raw(
                "__new__",
                NEW_DOC,
                (args, kwNames, qualified) -> {
                    PyType declared = declaredClass(PyType.WEAK_REFERENCE, args, kwNames);
                    return Weakref.newRef(declared, tail(args, kwNames), kwNames);
                });
        // `weakref_init` is a no-op of its own rather than `object_init`: the reference is made by
        // `tp_new` out of the receiver's arguments, so the initializer accepts anything and ignores it.
        table.wrapper("__init__", INIT_DOC, TypeDict::referenceInit);
        table.named("__call__");
        table.named("__repr__");
        table.named("__hash__");
        table.named("__eq__");
        table.named("__ne__");
        // `weakref.ReferenceType[int]` is a generic alias in the reference, and `weakref.ref` is the
        // same type, so both spellings reach this row.
        table.genericSubscript(null);
        table.member(
                "__callback__", null, self -> Weakref.callbackOf((Weakref.Holder) self), null);
        table.value("__doc__", docValue(PyType.WEAK_REFERENCE));
    }

    /**
     * {@code cell}: one member, and the one member has a deleting half that is not a refusal.
     *
     * <p>{@code cell_contents} reads through the box; an empty box is a value the reader can reach — a
     * closure cell before its scope has bound the name — and the read is where the reference says
     * {@code Cell is empty}. Writing fills it, and deleting hands the setter a null, which here means the
     * same thing: empty it, whether or not it held anything. That last half is why this is a getset and
     * not a member: deleting must be accepted, and a member descriptor would refuse it.
     */
    private static void cellTable(PyDict into) {
        Table table = new Table(PyType.CELL, into);
        table.getset(
                "cell_contents",
                null,
                self -> {
                    PyObject held = ((PyCell) self).value();
                    if (held == null) {
                        throw Slots.valueError("Cell is empty");
                    }
                    return held;
                },
                (self, value) -> ((PyCell) self).set(value));
        table.value("__doc__", docValue(PyType.CELL));
    }

    /**
     * {@code property_init} over the receiver the {@code __init__} row was handed.
     *
     * <p>The parser's own name is the bare type, not the qualified row: clinic writes {@code .fname =
     * "property"} for this one, so a fifth argument is refused as {@code property() takes at most 4
     * arguments (5 given)} whether the call came through {@code type(...)} or through the slot wrapper.
     * What the four arguments say is refilled over the same object, and the docstring is not among them
     * unless one of them is it — see {@link PyProperty#refill}.
     */
    private static PyObject propertyInit(PyObject[] args, String[] kwNames, String unused) {
        PyObject[] given =
                Arguments.unpackKeywords(
                        PyType.PROPERTY.name(), tail(args, kwNames), kwNames,
                        PyProperty.PARAMETERS, 0, PyProperty.PARAMETERS.length);
        ((PyProperty) args[0]).refill(given[0], given[1], given[2], given[3]);
        return PyNone.INSTANCE;
    }

    /**
     * {@code property_getter}, {@code _setter} and {@code _deleter}: three names for one copy.
     *
     * <p>Each is {@code METH_O}, so the argument count and the keyword refusal are the same pair every
     * built-in method answers — and both name the row as Python reads it, {@code property.getter()}, which
     * is the qualified name rather than the bare one {@code property_init} counts under.
     */
    private static PyObject propertyCopy(
            PyObject[] args, String[] kwNames, String qualified, int which) {
        Arguments.exactlyOne(qualified + "()", tail(args, kwNames), kwNames);
        return ((PyProperty) args[0]).copied(args[1], which);
    }

    /**
     * {@code property_set_name} over the {@code __set_name__} row.
     *
     * <p>The count is written into the C function rather than parsed, so it names itself bare — {@code
     * __set_name__() takes 2 positional arguments but 1 were given} — and it counts what arrived after the
     * receiver, which is one less than the argument list the row was handed. Keywords are refused ahead of
     * that, by {@code methoddescr_call} over the qualified name.
     */
    private static PyObject propertySetName(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.noKeywords(qualified + "()", kwNames);
        int given = Arguments.positional(args, kwNames) - 1;
        if (given != 2) {
            throw Slots.typeError(
                    "__set_name__() takes 2 positional arguments but %d were given", given);
        }
        ((PyProperty) args[0]).setName(args[2]);
        return PyNone.INSTANCE;
    }

    /** {@code property_descr_set} with a value in hand, behind the {@code __set__} row. */
    private static PyObject propertyWrite(PyObject[] args, String[] kwNames, String unused) {
        ((PyProperty) args[0]).write(args[1], args[2]);
        return PyNone.INSTANCE;
    }

    /** The same slot from the {@code __delete__} row, which CPython reaches with nothing handed over. */
    private static PyObject propertyRemove(PyObject[] args, String[] kwNames, String unused) {
        ((PyProperty) args[0]).write(args[1], null);
        return PyNone.INSTANCE;
    }

    /**
     * {@code sm_new} and {@code cm_new} behind {@code tp_new_wrapper}'s four gates.
     *
     * <p>Neither creates anything from its arguments: both allocate and file {@code None} in the callable,
     * which is what {@code staticmethod.__new__(staticmethod)} answers and why the field only appears once
     * {@code __init__} has been run over the object — separately by {@code type(...)}, together by a call
     * of the type.
     */
    private static PyObject wrapperNew(
            PyType declaring, PyObject[] args, String[] kwNames) {
        declaredClass(declaring, args, kwNames);
        return declaring == PyType.STATIC_METHOD
                ? new PyStaticMethod()
                : new PyClassMethod();
    }

    /**
     * {@code sm_init} and {@code cm_init} written in place: the same object, refilled.
     *
     * <p>The two gates are {@code _PyArg_NoKeywords} with the type's name and {@code PyArg_UnpackTuple}
     * with the same, which puts this row in the legacy family that names itself bare — "staticmethod
     * expected 1 argument, got 4" — while the call that reaches here through {@code type(...)} refuses
     * keywords as {@code staticmethod() takes no keyword arguments} from the very same pair. What follows
     * is {@code functools_wraps}, so an {@code __init__} run by hand over a wrapper {@code __new__} made
     * fills both the field and the four names beside it.
     */
    private static PyObject wrapperInit(
            PyType declaring, PyObject[] args, String[] kwNames) {
        PyObject[] given = tail(args, kwNames);
        Arguments.noKeywords(declaring.name() + "()", kwNames);
        Arguments.exactly(declaring.name(), given, kwNames, 1);
        ((PyCallableWrapper) args[0]).initialise(given[0]);
        return PyNone.INSTANCE;
    }

    /**
     * {@code wrap_descr_get}: the field or the method the descriptor stands for, asked of the receiver the
     * call names.
     *
     * <p>The row's own receiver is the descriptor, and the argument list it was handed begins after it, so
     * {@link Descriptors#called} runs the same two gates {@code PyArg_UnpackTuple} runs on that tail —
     * {@code __get__} counted between one and two, either of them {@code None} read as not given, and the
     * pair of them missing at once refused by name.
     */
    private static PyObject descrRead(PyObject[] args, String[] kwNames, String qualified) {
        return Descriptors.called(args[0], tail(args, kwNames), kwNames);
    }

    /**
     * {@code wrap_descr_set}: {@code tp_descr_set} with the value still in the list.
     *
     * <p>The count is the wrapper's — two arguments and no keyword — and what happens next is the
     * descriptor's own business: a field that is {@code Py_READONLY} complains about itself, and a getset
     * with no setter complains in the words its type files the name under.
     */
    private static PyObject descrWrite(PyObject[] args, String[] kwNames, String qualified) {
        Descriptors.set(args[0], args[1], args[2]);
        return PyNone.INSTANCE;
    }

    /** {@code wrap_descr_delete}: the same pointer with nothing handed over. */
    private static PyObject descrRemove(PyObject[] args, String[] kwNames, String qualified) {
        Descriptors.delete(args[0], args[1]);
        return PyNone.INSTANCE;
    }

    /**
     * {@code descr_reduce}: {@code (getattr, (the type the descriptor belongs to, its name))}.
     *
     * <p>One row of {@code descr_methods} behind all three kinds that file it, and a format string that
     * nests: the two names go into the second half of the pair, which is what pickle calls with the
     * instance it restores. A {@code classmethod_descriptor} and a {@code getset_descriptor} answer
     * nothing of this, because the first files no {@code tp_methods} and the second files none either.
     *
     * <p>Its {@code METH_NOARGS} is what refuses a call that brought anything beside the descriptor — and
     * it refuses only after {@code methoddescr_call} has found a receiver of the right kind among the
     * arguments, so {@code method_descriptor.__reduce__("junk", 1)} complains about the {@code str} and
     * never counts the one argument that came with it.
     */
    private static PyObject descrReduce(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        PyObject self = args[0];
        PyObject getattr = PyRuntime.builtins().get(PyStr.interned("getattr"));
        return PyTuple.of(
                getattr,
                PyTuple.of(self.getAttr("__objclass__"), self.getAttr("__name__")));
    }

    /**
     * {@code wrapper_reduce}: {@code (getattr, (the value the wrapper holds, the slot's name))}.
     *
     * <p>The one {@code PyMethodDef} of the wrapper record, and the reason a bound slot pickles where {@code
     * object_reduce} refuses it: {@code (3).__add__.__reduce__()} names the {@code 3} beside the name, while
     * {@link #descrReduce} — pickle's row of the three unbound kinds, over {@code descr_methods} rather than
     * this list — names the {@code int} the descriptor belongs to instead. Both hand the pair to {@code
     * getattr}, which is the half that makes the restored value the same method rather than a copy of
     * nothing.
     */
    private static PyObject wrapperReduce(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        PyObject wrapper = args[0];
        PyObject getattr = PyRuntime.builtins().get(PyStr.interned("getattr"));
        return PyTuple.of(
                getattr,
                PyTuple.of(wrapper.getAttr("__self__"), wrapper.getAttr("__name__")));
    }

    /**
     * {@code wrapper_richcompare} behind the six ordering rows of a bound slot: the same two answers
     * {@link #functionCompare} gives, over the pair of identities a wrapper is made of.
     *
     * <p>The four orderings have no ranking to offer, so {@code (3).__add__.__lt__(other)} declines and the
     * operator that called it complains. Equality is the descriptor and the value together, never the
     * wrapper alone — and since every read makes a fresh wrapper, the pair is the only thing a program has
     * to compare.
     */
    private static Method wrapperCompare(CompareOp cmp) {
        boolean deciding = cmp == CompareOp.EQ || cmp == CompareOp.NE;
        return (args, kwNames, qualified) ->
                deciding && args[1].getType() == PyType.METHOD_WRAPPER
                        ? args[0].richCompare(cmp, args[1])
                        : PyNotImplemented.INSTANCE;
    }

    /**
     * {@code method_richcompare} behind the six ordering wrappers: two answers, and only between two of
     * this very type.
     *
     * <p>The four orderings the record has no way of ranking — no {@code ml_meth} sorts before another —
     * decline whatever they are asked, which is why {@code all.__lt__(any)} reads {@code NotImplemented}
     * out of the wrapper while {@code all < any} reaches past the decline and complains about {@code >}.
     * {@code ==} and {@code !=} answer the identity of the body and of the owner the body was reached
     * through, and hand the question back unanswered for an operand that is not a built-in function at
     * all, so {@code all.__eq__(1)} is {@code NotImplemented} where {@code all == 1} is {@code False}.
     */
    private static Method functionCompare(CompareOp cmp) {
        boolean deciding = cmp == CompareOp.EQ || cmp == CompareOp.NE;
        return (args, kwNames, qualified) ->
                deciding && args[1].getType() == PyType.BUILTIN_FUNCTION
                        ? args[0].richCompare(cmp, args[1])
                        : PyNotImplemented.INSTANCE;
    }

    /**
     * {@code meth_reduce}: the name alone for a function whose owner is a module, and a {@code getattr}
     * for one whose owner is a class or a value.
     *
     * <p>{@code all} pickles as the string {@code 'all'} because the module underneath it is already the
     * place a name is looked up, while {@code int.mro} pickles as {@code getattr(int, 'mro')} and
     * {@code b''.upper} as {@code getattr(b'', 'upper')} — the receiver the method was read through is
     * what has to be named for the call to be rebuilt.
     */
    private static PyObject functionReduce(PyObject self) {
        PyObject name = self.getAttr("__name__");
        PyObject owner = ((FunctionFields) self).functionSelf();
        if (owner == null || owner instanceof PyModule) {
            return name;
        }
        PyObject getattr = PyRuntime.builtins().get(PyStr.interned("getattr"));
        return PyTuple.of(getattr, PyTuple.of(owner, name));
    }

    /** {@code m_module}: the field a member descriptor reads, where {@code NULL} reads as {@code None}. */
    private static PyObject moduleRead(PyObject self) {
        PyObject stored = ((FunctionFields) self).moduleValue();
        return stored == null ? PyNone.INSTANCE : stored;
    }

    /** {@code PyMember_SetOne} over that field, with null for the delete that empties it. */
    private static void moduleWrite(PyObject self, PyObject value) {
        ((FunctionFields) self).writeModule(value);
    }

    /**
     * {@code bytes}'s own dictionary: the sixty-five names an octet run files.
     *
     * <p>Nineteen of them are slot wrappers. CPython copies a static type's {@code tp_as_sequence} and
     * {@code tp_as_number} halves into that type's own dictionary instead of leaving them inherited, so
     * {@code bytes.__dict__['__len__']} is a name a program can read while this runtime's {@code int} has
     * no such entry — the asymmetry the plan has carried since slice 11. {@code __buffer__} is the private
     * one of the nineteen: the slot a {@code memoryview} is built from, and the only name here a person has
     * no ordinary way to call. The two method descriptors before the methods are pickle's {@code
     * __getnewargs__} and {@code __bytes__}, declared by the value class so that a read of {@code
     * b''.__bytes__} and the dictionary's own entry are one method; the forty-four after them are the rest
     * of {@link PyBytes}'s table, filed in the order the reference interpreter's dictionary shows them —
     * which is not the order its {@code bytes_methods} list was written in, and not this runtime's
     * declaration order either.
     */
    private static void bytesTable(PyDict into) {
        PyType owner = PyType.BYTES;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::octetsNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(args[0].hash()));
        table.wrapper("__str__", STR_DOC, args -> PyStr.of(args[0].str()));
        table.wrapper("__lt__", LT_DOC, comparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, comparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, comparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, comparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, comparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, comparing(CompareOp.GE));
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__buffer__", BUFFER_DOC, TypeDict::exposeBuffer);
        table.wrapper("__mod__", MOD_DOC, TypeDict::modulo);
        table.wrapper("__rmod__", RMOD_DOC, TypeDict::reflectedMod);
        table.wrapper("__len__", LEN_DOC, args -> args[0].length());
        table.wrapper("__getitem__", GETITEM_DOC, args -> args[0].getItem(args[1]));
        table.wrapper("__add__", ADD_DOC, TypeDict::joined);
        table.wrapper("__mul__", MUL_DOC, TypeDict::repeated);
        table.wrapper("__rmul__", RMUL_DOC, TypeDict::repeated);
        table.wrapper("__contains__", CONTAINS_DOC, args -> args[0].contains(args[1]));
        table.named("__getnewargs__", "__bytes__");
        table.named(
                "capitalize", "center", "count", "decode", "endswith", "expandtabs", "find", "fromhex",
                "hex", "index", "isalnum", "isalpha", "isascii", "isdigit", "islower", "isspace", "istitle",
                "isupper", "join", "ljust", "lower", "lstrip", "maketrans", "partition", "replace",
                "removeprefix", "removesuffix", "rfind", "rindex", "rjust", "rpartition", "rsplit", "rstrip",
                "split", "splitlines", "startswith", "strip", "swapcase", "title", "translate", "upper",
                "zfill");
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code bytearray}'s dictionary: the eighty-two names a writable run files.
     *
     * <p>The same slots {@code bytes} files for reading — including {@code __buffer__}, {@code __mod__}
     * and {@code __rmod__}, which the writable type takes from the same rows — plus the three that make
     * the run writable: {@code __init__}, {@code __setitem__} and {@code __delitem__}, and the two
     * in-place repeats. The mutating methods ({@code append} through {@code resize}) and the read-only
     * ones {@code bytes} already has are both filed in the alphabetical run at the end, since CPython's
     * own table sorts them that way; {@code __reduce__} and {@code __reduce_ex__} open that run, after
     * {@code __alloc__}. The dictionary closes with the sentence and then, alone among these tables,
     * {@code __hash__ = None} — a type with no hash keeps the name so that {@code hash(run)} is refused
     * rather than inherited from {@code object}.
     */
    private static void bytearrayTable(PyDict into) {
        PyType owner = PyType.BYTEARRAY;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::bytearraysNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__str__", STR_DOC, args -> PyStr.of(args[0].str()));
        table.wrapper("__lt__", LT_DOC, comparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, comparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, comparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, comparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, comparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, comparing(CompareOp.GE));
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__init__", INIT_DOC, TypeDict::bytearrayInit);
        table.wrapper("__buffer__", BUFFER_DOC, TypeDict::exposeWritableBuffer);
        table.wrapper("__release_buffer__", RELEASE_BUFFER_DOC, TypeDict::releaseBuffer);
        table.wrapper("__mod__", MOD_DOC, TypeDict::modulo);
        table.wrapper("__rmod__", RMOD_DOC, TypeDict::reflectedMod);
        table.wrapper("__len__", LEN_DOC, args -> args[0].length());
        table.wrapper("__getitem__", GETITEM_DOC, args -> args[0].getItem(args[1]));
        table.wrapper("__setitem__", SETITEM_DOC, args -> args[0].setItem(args[1], args[2]));
        table.wrapper("__delitem__", DELITEM_DOC, args -> args[0].delItem(args[1]));
        table.wrapper("__add__", ADD_DOC, TypeDict::joined);
        table.wrapper("__mul__", MUL_DOC, TypeDict::repeated);
        table.wrapper("__rmul__", RMUL_DOC, TypeDict::repeated);
        table.wrapper("__contains__", CONTAINS_DOC, args -> args[0].contains(args[1]));
        table.wrapper("__iadd__", IADD_DOC, TypeDict::joinedInPlace);
        table.wrapper("__imul__", IMUL_DOC, TypeDict::repeatedInPlace);
        table.named("__alloc__");
        table.method("__reduce__", OCTETS_REDUCE_DOC, TypeDict::bytearrayReduce);
        table.method("__reduce_ex__", OCTETS_REDUCE_EX_DOC, TypeDict::bytearrayReduceEx);
        table.named(
                "__sizeof__",
                "append",
                "capitalize",
                "center",
                "clear",
                "copy",
                "count",
                "decode",
                "endswith",
                "expandtabs",
                "extend",
                "find",
                "fromhex",
                "hex",
                "index",
                "insert",
                "isalnum",
                "isalpha",
                "isascii",
                "isdigit",
                "islower",
                "isspace",
                "istitle",
                "isupper",
                "join",
                "ljust",
                "lower",
                "lstrip",
                "maketrans",
                "partition",
                "pop",
                "remove",
                "replace",
                "removeprefix",
                "removesuffix",
                "resize",
                "reverse",
                "rfind",
                "rindex",
                "rjust",
                "rpartition",
                "rsplit",
                "rstrip",
                "split",
                "splitlines",
                "startswith",
                "strip",
                "swapcase",
                "title",
                "translate",
                "upper",
                "zfill");
        table.value("__doc__", docValue(owner));
        table.value("__hash__", PyNone.INSTANCE);
    }

    /** The sentence {@code array.array} writes over {@code __class_getitem__}. */
    private static final String ARRAY_CLASS_GETITEM_DOC =
            "Arrays are generic over the type of their elements";

    /** {@code typecode} and {@code itemsize}: the two {@code PyGetSetDef} rows of {@code array.array}. */
    private static final String ARRAY_TYPECODE_DOC =
            "the typecode character used to create the array";

    private static final String ARRAY_ITEMSIZE_DOC = "the size, in bytes, of one array item";

    /**
     * {@code array.array}'s type dictionary, in the order the reference prints it.
     *
     * <p>A buffer type reaches Python through slots rather than through a dictionary, so the seventeen
     * wrappers here are the only way {@code value.__getitem__}, {@code super().__new__(cls, ...)} and
     * {@code isinstance(value, collections.abc.MutableSequence)} — whose own hook asks the type for
     * {@code __setitem__} and {@code insert} — can see what the C type does. The methods
     * {@code PyArray}'s member table writes are filed beside them so {@code array.array.append} is the
     * same descriptor {@code value.append} binds.
     */
    private static void arrayTable(PyDict into) {
        PyType owner = PyType.ARRAY;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::arraysNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__getattribute__", GETATTR_DOC, TypeDict::objectGetAttribute);
        table.wrapper("__lt__", LT_DOC, comparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, comparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, comparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, comparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, comparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, comparing(CompareOp.GE));
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__buffer__", BUFFER_DOC, TypeDict::exposeWritableBuffer);
        table.wrapper("__release_buffer__", RELEASE_BUFFER_DOC, TypeDict::releaseBuffer);
        table.wrapper("__len__", LEN_DOC, args -> args[0].length());
        table.wrapper("__getitem__", GETITEM_DOC, args -> ((PyArray) args[0]).baseItem(args[1]));
        table.wrapper("__setitem__", SETITEM_DOC, args -> args[0].setItem(args[1], args[2]));
        table.wrapper("__delitem__", DELITEM_DOC, args -> args[0].delItem(args[1]));
        table.wrapper("__add__", ADD_DOC, TypeDict::joined);
        table.wrapper("__mul__", MUL_DOC, TypeDict::repeated);
        table.wrapper("__rmul__", RMUL_DOC, TypeDict::repeated);
        table.wrapper("__contains__", CONTAINS_DOC, args -> args[0].contains(args[1]));
        table.wrapper("__iadd__", IADD_DOC, TypeDict::joinedInPlace);
        table.wrapper("__imul__", IMUL_DOC, TypeDict::repeatedInPlace);
        table.named("append", "buffer_info", "byteswap", "clear", "__copy__", "count");
        table.named("__deepcopy__", "extend", "fromfile", "fromlist", "frombytes", "fromunicode");
        table.named("index", "insert", "pop");
        table.method("__reduce_ex__", OCTETS_REDUCE_EX_DOC, TypeDict::arrayReduceEx);
        table.named("remove", "reverse", "tofile", "tolist", "tobytes", "tounicode", "__sizeof__");
        table.genericSubscript(ARRAY_CLASS_GETITEM_DOC);
        table.getset(
                "typecode",
                ARRAY_TYPECODE_DOC,
                self -> PyStr.of(String.valueOf(((PyArray) self).typecodeValue())),
                null);
        table.getset(
                "itemsize",
                ARRAY_ITEMSIZE_DOC,
                self -> PyInt.of(((PyArray) self).itemSizeValue()),
                null);
        table.value("__doc__", docValue(owner));
        table.value("__hash__", PyNone.INSTANCE);
    }

    /**
     * {@code mmap.mmap}'s dictionary: the window's slots, its one attribute, and the methods a person
     * calls.
     *
     * <p>The members live in {@link PyMmap} rather than in a {@link Members} table because every one of
     * them is a Python-level method of the C type; what the type needs is the descriptor, and
     * {@code method} files that. {@code resize} is filed even though it always answers
     * {@code SystemError} here, because the reference on macOS does the same.
     */
    private static void mmapTable(PyDict into) {
        PyType owner = PyType.MMAP;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::mmapNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__len__", LEN_DOC, args -> args[0].length());
        table.wrapper("__getitem__", GETITEM_DOC, args -> args[0].getItem(args[1]));
        table.wrapper("__setitem__", SETITEM_DOC, args -> args[0].setItem(args[1], args[2]));
        table.wrapper("__delitem__", DELITEM_DOC, args -> args[0].delItem(args[1]));
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.method("__enter__", null, PyMmap::enter, METH_NOARGS);
        table.method("__exit__", null, PyMmap::exit);
        table.method("read", null, (args, kwNames, qualified) -> PyMmap.read(args, kwNames));
        table.method("read_byte", null, (args, kwNames, qualified) -> PyMmap.readByte(args, kwNames));
        table.method("readline", null, (args, kwNames, qualified) -> PyMmap.readline(args, kwNames));
        table.method("write", null, (args, kwNames, qualified) -> PyMmap.write(args, kwNames));
        table.method("write_byte", null, (args, kwNames, qualified) -> PyMmap.writeByte(args, kwNames));
        table.method("seek", null, (args, kwNames, qualified) -> PyMmap.seek(args, kwNames));
        table.method("tell", null, (args, kwNames, qualified) -> PyMmap.tell(args, kwNames));
        table.method("size", null, (args, kwNames, qualified) -> PyMmap.size(args, kwNames));
        table.method("resize", null, (args, kwNames, qualified) -> PyMmap.resize(args, kwNames));
        table.method("flush", null, (args, kwNames, qualified) -> PyMmap.flush(args, kwNames));
        table.method("close", null, (args, kwNames, qualified) -> PyMmap.close(args, kwNames));
        table.method("find", null, (args, kwNames, qualified) -> PyMmap.find(args, kwNames));
        table.method("rfind", null, (args, kwNames, qualified) -> PyMmap.rfind(args, kwNames));
        table.method("move", null, (args, kwNames, qualified) -> PyMmap.move(args, kwNames));
        table.method("madvise", null, (args, kwNames, qualified) -> PyMmap.madvise(args, kwNames));
        table.method("seekable", null, (args, kwNames, qualified) -> PyMmap.seekable(args, kwNames));
        table.getset(
                "closed",
                MMAP_CLOSED_DOC,
                self -> PyBool.of(((PyMmap) self).isClosed()),
                null);
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code mmap.mmap.__new__(cls, fileno, length, ...)}: {@code mmap_new} with the class taken out.
     *
     * <p>The keyword tail is handed on untouched — {@code trackfd} only ever arrives that way — and what
     * is left is {@link PyMmap}'s constructor.
     */
    private static PyObject mmapNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.MMAP, args, kwNames);
        return PyMmap.subclass(kind, Arrays.copyOfRange(args, 1, args.length), kwNames);
    }

    private static final String MMAP_CLOSED_DOC = "True if the file is currently closed";

    /** The twelve {@code PyGetSetDef} sentences, one for each field of the buffer header. */
    private static final String MEMORYVIEW_OBJ_DOC = "The underlying object of the memoryview.";

    private static final String MEMORYVIEW_NBYTES_DOC =
            "The amount of space in bytes that the array would use in\n a contiguous representation.";

    private static final String MEMORYVIEW_READONLY_DOC =
            "A bool indicating whether the memory is read only.";

    private static final String MEMORYVIEW_ITEMSIZE_DOC =
            "The size in bytes of each element of the memoryview.";

    private static final String MEMORYVIEW_FORMAT_DOC =
            "A string containing the format (in struct module style)\n for each element in the view.";

    private static final String MEMORYVIEW_NDIM_DOC =
            "An integer indicating how many dimensions of a multi-dimensional\n array the memory represents.";

    private static final String MEMORYVIEW_SHAPE_DOC =
            "A tuple of ndim integers giving the shape of the memory\n as an N-dimensional array.";

    private static final String MEMORYVIEW_STRIDES_DOC =
            "A tuple of ndim integers giving the size in bytes to access\n each element for each dimension of"
                    + " the array.";

    private static final String MEMORYVIEW_SUBOFFSETS_DOC =
            "A tuple of integers used internally for PIL-style arrays.";

    private static final String MEMORYVIEW_C_CONTIGUOUS_DOC =
            "A bool indicating whether the memory is C contiguous.";

    private static final String MEMORYVIEW_F_CONTIGUOUS_DOC =
            "A bool indicating whether the memory is Fortran contiguous.";

    private static final String MEMORYVIEW_CONTIGUOUS_DOC =
            "A bool indicating whether the memory is contiguous.";

    /** {@code memory.release}'s clinic text, which {@code __exit__} repeats under its own table. */
    private static final String MEMORYVIEW_RELEASE_DOC =
            "release($self, /)\n--\n\nRelease the underlying buffer exposed by the memoryview object.";

    private static final String MEMORYVIEW_EXIT_DOC =
            "__exit__($self, /, *exc_info)\n--\n\n"
                    + "Release the underlying buffer exposed by the memoryview object.";

    private static final String MEMORYVIEW_TOBYTES_DOC =
            "tobytes($self, /, order='C')\n--\n\n"
                    + "Return the data in the buffer as a byte string.\n\n"
                    + "Order can be {'C', 'F', 'A'}.  When order is 'C' or 'F', the data of\n"
                    + "the original array is converted to C or Fortran order.  For\n"
                    + "contiguous views, 'A' returns an exact copy of the physical memory.\n"
                    + "In particular, in-memory Fortran order is preserved.  For\n"
                    + "non-contiguous views, the data is converted to C first.  order=None\n"
                    + "is the same as order='C'.";

    private static final String MEMORYVIEW_TOLIST_DOC =
            "Return the data in the buffer as a list of elements.";

    private static final String MEMORYVIEW_CAST_DOC =
            "cast($self, /, format, shape=<unrepresentable>)\n--\n\n"
                    + "Cast a memoryview to a new format or shape.";

    private static final String MEMORYVIEW_TOREADONLY_DOC =
            "toreadonly($self, /)\n--\n\nReturn a readonly version of the memoryview.";

    private static final String MEMORYVIEW_FROM_FLAGS_DOC =
            "_from_flags($type, /, object, flags)\n--\n\n"
                    + "Create a new memoryview object which references the given object.";

    private static final String MEMORYVIEW_HEX_DOC =
            "hex($self, /, sep=<unrepresentable>, bytes_per_sep=1)\n--\n\n"
                    + "Return the data in the buffer as a str of hexadecimal numbers.\n\n"
                    + "  sep\n"
                    + "    An optional single character or byte to separate hex bytes.\n"
                    + "  bytes_per_sep\n"
                    + "    How many bytes between separators.  Positive values count from\n"
                    + "    the right, negative values count from the left.\n\n"
                    + "Example:\n"
                    + ">>> value = memoryview(b'\\xb9\\x01\\xef')\n"
                    + ">>> value.hex()\n"
                    + "'b901ef'\n"
                    + ">>> value.hex(':')\n"
                    + "'b9:01:ef'\n"
                    + ">>> value.hex(':', 2)\n"
                    + "'b9:01ef'\n"
                    + ">>> value.hex(':', -2)\n"
                    + "'b901:ef'";

    private static final String MEMORYVIEW_COUNT_DOC =
            "count($self, value, /)\n--\n\n" + "Count the number of occurrences of a value.";

    private static final String MEMORYVIEW_INDEX_DOC =
            "index($self, value, start=0, stop=sys.maxsize, /)\n--\n\n"
                    + "Return the index of the first occurrence of a value.\n\n"
                    + "Raises ValueError if the value is not present.";

    /** {@code __class_getitem__}'s PEP 585 note, which is the whole sentence beside the flag. */
    private static final String MEMORYVIEW_CLASS_GETITEM_DOC =
            "memoryviews are generic over the type of their underlying data";

    /**
     * {@code memoryview}'s own dictionary, as {@code Objects/memoryobject.c} files it: forty-one names.
     *
     * <p>The slices so far file the skeleton and the window's own facts: the slots that make a view
     * printable and sized ({@code __new__}, {@code __repr__}, {@code __len__}), the twelve read-only
     * {@code getset_descriptor}s over the fields a buffer exporter filled in, the three subscript slots,
     * and the seven rows the comparison and iteration protocols contribute — {@code __hash__}, the six
     * rich comparisons and {@code __iter__}. The comparisons come in one {@code tp_richcompare}
     * ({@code memory_richcompare}) that answers only for equality and declines the four orderings, so the
     * six rows differ only in the operator they pass on. The rows that make a released view reachable —
     * {@code release} and the {@code with} pair — sit right where the reference keeps them, after
     * {@code __delitem__}, and the two copies follow before {@code __enter__}, which is the reference's
     * order too. The two buffer protocol rows sit between {@code __iter__} and {@code __len__}, and the
     * three conversions that make another header — {@code cast}, {@code toreadonly} and the constructor
     * the protocol reaches, {@code _from_flags} — follow {@code tolist}. The four read-only names the
     * window answers with — {@code hex}, {@code count}, {@code index} and {@code __class_getitem__} —
     * fill the last gaps where the reference keeps them, so this dictionary is the reference's
     * forty-one names in the reference's order rather than a prefix of them.
     *
     * <p>{@code __doc__} closes the dictionary, which is where the reference keeps it too. That is unlike
     * {@code bytes} and {@code bytearray}, whose sentences sit after the slots and before the named
     * methods: {@code memoryview}'s is the last entry of all.
     */
    private static void memoryviewTable(PyDict into) {
        PyType owner = PyType.MEMORYVIEW;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::memoryviewsNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(args[0].hash()));
        table.wrapper("__lt__", LT_DOC, comparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, comparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, comparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, comparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, comparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, comparing(CompareOp.GE));
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__buffer__", BUFFER_DOC, TypeDict::exposeMemoryBuffer);
        table.wrapper("__release_buffer__", RELEASE_BUFFER_DOC, TypeDict::memoryviewReleaseBuffer);
        table.wrapper("__len__", LEN_DOC, args -> args[0].length());
        table.wrapper("__getitem__", GETITEM_DOC, args -> args[0].getItem(args[1]));
        table.wrapper("__setitem__", SETITEM_DOC, args -> args[0].setItem(args[1], args[2]));
        table.wrapper("__delitem__", DELITEM_DOC, args -> args[0].delItem(args[1]));
        table.method("release", MEMORYVIEW_RELEASE_DOC, TypeDict::memoryviewRelease, METH_NOARGS);
        table.method("tobytes", MEMORYVIEW_TOBYTES_DOC, TypeDict::memoryviewTobytes);
        table.method("hex", MEMORYVIEW_HEX_DOC, TypeDict::memoryviewHex);
        table.method("tolist", MEMORYVIEW_TOLIST_DOC, TypeDict::memoryviewTolist, METH_NOARGS);
        table.method("cast", MEMORYVIEW_CAST_DOC, TypeDict::memoryviewCast);
        table.method("toreadonly", MEMORYVIEW_TOREADONLY_DOC, TypeDict::memoryviewToreadonly);
        table.classMethod(
                "_from_flags",
                MEMORYVIEW_FROM_FLAGS_DOC,
                TypeDict::memoryviewFromFlags,
                METH_O_ON_TYPE);
        table.method(
                "count", MEMORYVIEW_COUNT_DOC, TypeDict::memoryviewCount, PyNativeFunction.METH_O);
        table.method("index", MEMORYVIEW_INDEX_DOC, TypeDict::memoryviewIndex);
        table.method("__enter__", null, TypeDict::memoryviewEnter, METH_NOARGS);
        table.method("__exit__", MEMORYVIEW_EXIT_DOC, TypeDict::memoryviewExit);
        table.genericSubscript(MEMORYVIEW_CLASS_GETITEM_DOC);
        table.getset("obj", MEMORYVIEW_OBJ_DOC, self -> memoryview(self).viewed(), null);
        table.getset(
                "nbytes", MEMORYVIEW_NBYTES_DOC, self -> PyInt.of(memoryview(self).bytes()), null);
        table.getset(
                "readonly",
                MEMORYVIEW_READONLY_DOC,
                self -> PyBool.of(memoryview(self).readonly()),
                null);
        table.getset(
                "itemsize",
                MEMORYVIEW_ITEMSIZE_DOC,
                self -> PyInt.of(memoryview(self).itemsize()),
                null);
        table.getset("format", MEMORYVIEW_FORMAT_DOC, self -> PyStr.of(memoryview(self).format()), null);
        table.getset("ndim", MEMORYVIEW_NDIM_DOC, self -> PyInt.of(memoryview(self).ndim()), null);
        table.getset("shape", MEMORYVIEW_SHAPE_DOC, self -> memoryview(self).shape(), null);
        table.getset("strides", MEMORYVIEW_STRIDES_DOC, self -> memoryview(self).strides(), null);
        table.getset(
                "suboffsets", MEMORYVIEW_SUBOFFSETS_DOC, self -> memoryview(self).suboffsets(), null);
        table.getset(
                "c_contiguous",
                MEMORYVIEW_C_CONTIGUOUS_DOC,
                self -> PyBool.of(memoryview(self).contiguous()),
                null);
        table.getset(
                "f_contiguous",
                MEMORYVIEW_F_CONTIGUOUS_DOC,
                self -> PyBool.of(memoryview(self).contiguous()),
                null);
        table.getset(
                "contiguous",
                MEMORYVIEW_CONTIGUOUS_DOC,
                self -> PyBool.of(memoryview(self).contiguous()),
                null);
        table.value("__doc__", docValue(owner));
    }

    /** The window a descriptor's getter was handed, already checked against the declaring class. */
    private static PyMemoryView memoryview(PyObject self) {
        return (PyMemoryView) self;
    }

    /**
     * {@code memoryview.release()}: the {@code METH_NOARGS} flag names the signature; the body refuses
     * arguments itself, as every table body here does.
     */
    private static PyObject memoryviewRelease(
            PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        memoryview(args[0]).release();
        return PyNone.INSTANCE;
    }

    /**
     * {@code memoryview.__enter__()}: entering answers the same window, after the released check.
     *
     * <p>The reference files this row with a {@code NULL} doc and {@code METH_NOARGS}, so its signature
     * comes from the flag and its {@code __doc__} is {@code None}; the arity refusal is still the body's.
     */
    private static PyObject memoryviewEnter(
            PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        return memoryview(args[0]).enter();
    }

    /**
     * {@code memoryview.__exit__(*exc_info)}: any number of positional arguments, and a release.
     *
     * <p>{@code METH_VARARGS} takes the three exception values as a tuple the reference ignores, so there
     * is no upper bound here; keywords are still refused before the release runs.
     */
    private static PyObject memoryviewExit(
            PyObject[] args, String[] kwNames, String qualified) {
        Arguments.noKeywords(qualified + "()", kwNames);
        memoryview(args[0]).exit();
        return PyNone.INSTANCE;
    }

    /**
     * {@code memoryview.tobytes(order='C')}: one keyword, whose three accepted values copy the same way
     * for the one-dimensional views modelled here.
     *
     * <p>The arity and keyword refusals name {@code tobytes} without the class, which is what the
     * clinic-generated parser says, while the sentence for a bad value names the parameter. The type of
     * {@code order} is settled here, before the view is looked at, but the released check and the
     * spelling of the letter belong to the view: a spent window refuses a wrong letter as released
     * rather than as an order.
     */
    private static PyObject memoryviewTobytes(
            PyObject[] args, String[] kwNames, String qualified) {
        PyObject[] given =
                Arguments.parameters(
                        "tobytes",
                        tail(args, kwNames),
                        kwNames,
                        new String[] {"order"},
                        new PyObject[] {PyStr.of("C")},
                        0);
        String order = memoryviewOrder(given[0]);
        return memoryview(args[0]).toBytes(order);
    }

    /**
     * {@code memoryview.tolist()}: no arguments, and unlike {@code tobytes} the refusal carries the
     * class, because this row is hand-written rather than parsed from a clinic table.
     */
    private static PyObject memoryviewTolist(
            PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        return memoryview(args[0]).toList();
    }

    /**
     * The {@code order} argument's conversion: {@code None} becomes {@code null}, a string passes its
     * spelling on, and anything else names its type the way the converter does.
     *
     * <p>This is only the type check. Whether the spelling is one of the three letters is the view's
     * question, asked after the released check.
     */
    private static String memoryviewOrder(PyObject value) {
        if (value == PyNone.INSTANCE) {
            return null;
        }
        if (!(value instanceof PyStr order)) {
            throw Slots.typeError(
                    "tobytes() argument 'order' must be str or None, not %s",
                    Slots.argumentName(value));
        }
        return order.getValue();
    }

    /**
     * {@code memoryview.cast(format, shape=None)}: another header over the same run.
     *
     * <p>The parser is the clinic one, so the two refusals about the call name the bare row — a missing
     * {@code format} counts positions from one and a surplus argument counts the whole call. The format is
     * converted here, before the view is looked at, which is why a spent window refuses a non-string
     * format as a type rather than as released. The shape passes through as given: whether it is a list or
     * a tuple, and whether its elements are positive indices, is the view's question.
     */
    private static PyObject memoryviewCast(PyObject[] args, String[] kwNames, String qualified) {
        PyObject[] given =
                Arguments.unpackKeywords(
                        "cast",
                        tail(args, kwNames),
                        kwNames,
                        new String[] {"format", "shape"},
                        1,
                        2);
        if (!(given[0] instanceof PyStr destination)) {
            throw Slots.typeError(
                    "cast() argument 'format' must be str, not %s", Slots.argumentName(given[0]));
        }
        PyObject shape = given[1] == null || given[1] == PyNone.INSTANCE ? null : given[1];
        return memoryview(args[0]).cast(destination.getValue(), shape);
    }

    /** {@code memoryview.toreadonly()}: a fresh read-only header over the same run. */
    private static PyObject memoryviewToreadonly(
            PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        return memoryview(args[0]).toReadonly();
    }

    /**
     * {@code memoryview._from_flags(object, flags)}: the constructor the buffer protocol reaches.
     *
     * <p>The receiver is the class the descriptor bound, and the two arguments are required. The flags are
     * a C {@code int}, refused by the converter when they will not fit, and ignored once the value is a
     * view — which is the one place the two constructors differ.
     */
    private static PyObject memoryviewFromFlags(
            PyObject[] args, String[] kwNames, String qualified) {
        classReceiver("_from_flags", PyType.MEMORYVIEW, args, kwNames);
        PyObject[] given =
                Arguments.unpackKeywords(
                        "_from_flags",
                        tail(args, kwNames),
                        kwNames,
                        new String[] {"object", "flags"},
                        2,
                        2);
        return PyMemoryView.fromFlags(given[0], Numbers.cInteger(given[1]));
    }

    /**
     * {@code memoryview.hex(sep, bytes_per_sep)}: the window's octets as hexadecimal text.
     *
     * <p>The table runs to two optional parameters, so both arrive by keyword as easily as by position;
     * the first is left absent rather than defaulted, which is how the row of {@code bytes.hex} says it.
     * The count is settled here, before the view is asked anything, which is why a released view called
     * with three arguments raises the {@code TypeError} rather than the release's {@code ValueError}.
     */
    private static PyObject memoryviewHex(PyObject[] args, String[] kwNames, String qualified) {
        PyObject[] given =
                Arguments.parameters(
                        "hex", tail(args, kwNames), kwNames, PyBytes.HEX, PyBytes.HEX_DEFAULTS, 0);
        return memoryview(args[0]).hex(given);
    }

    /**
     * {@code memoryview.count(value)}: how many elements equal the value.
     *
     * <p>One argument and no keyword, and the row is registered {@code METH_O} for the signature alone —
     * the count is checked here so that the sentence names the method the reference names it by.
     */
    private static PyObject memoryviewCount(PyObject[] args, String[] kwNames, String qualified) {
        PyObject[] given = tail(args, kwNames);
        Arguments.exactlyOne("memoryview.count()", given, kwNames);
        return memoryview(args[0]).count(given[0]);
    }

    /**
     * {@code memoryview.index(value, start=0, stop=sys.maxsize)}: where the first such element sits.
     *
     * <p>The three parameters are positional only, and the two bounds are unpacked as a legacy call does
     * — the count first, in the bare-named wording {@code index expected at least 1 argument}, and the
     * keyword refusal before it, since the reference refuses a name before it counts.
     */
    private static PyObject memoryviewIndex(PyObject[] args, String[] kwNames, String qualified) {
        PyObject[] given = tail(args, kwNames);
        Arguments.noKeywords("memoryview.index()", kwNames);
        Arguments.between("index", given, null, 1, 3);
        return memoryview(args[0])
                .index(
                        given[0],
                        given.length > 1 ? given[1] : null,
                        given.length > 2 ? given[2] : null);
    }

    /**
     * {@code memoryview.__buffer__(flags)}: export a header over this view's run.
     *
     * <p>{@code wrap_buffer} settles the number first — it is a machine word, and then the {@code int} the
     * flags are kept in — before the view is handed the bits. The released check and the three refusals
     * about the window itself belong to the view.
     */
    private static PyObject exposeMemoryBuffer(
            PyObject[] args, String[] kwNames, String qualified) {
        long flags = Numbers.repeat(args[1]);
        if (flags < Integer.MIN_VALUE || flags > Integer.MAX_VALUE) {
            throw Slots.overflowError("buffer flags out of range");
        }
        return memoryview(args[0]).exposeBuffer((int) flags);
    }

    /** {@code memoryview.__release_buffer__(buffer)}: take back a header this view exported. */
    private static PyObject memoryviewReleaseBuffer(
            PyObject[] args, String[] kwNames, String qualified) {
        return memoryview(args[0]).releaseBuffer(args[1]);
    }

    /**
     * {@code memory_iterator}'s dictionary: the three names its type files.
     *
     * <p>{@code Objects/memoryobject.c} gives the cursor no {@code tp_methods} and no {@code tp_doc}; the
     * two names it has are the slot wrappers every iterator carries, and the third is the {@code None} a
     * missing docstring leaves, which is why this table is shorter than {@link #cursorTable}'s: there is no
     * {@code __length_hint__} to estimate with and no pickle pair to save with. The cursor itself is
     * therefore as thin as CPython's — the view, the length it started with and the index reached so far.
     */
    private static void memoryIteratorTable(PyDict into) {
        PyType owner = PyType.MEMORY_ITERATOR;
        Table table = new Table(owner, into);
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__next__", NEXT_DOC, args -> ((PyIterator) args[0]).stepped());
        table.value("__doc__", docValue(owner));
    }

    /**
     * The {@link PyStr} behind a {@code str} slot's first argument, as an exact {@code str}.
     *
     * <p>A subclass's text is the one thing it does not decide: {@code str.__repr__} and
     * {@code str.__str__} are slots of the text, so they read the field and never ask the class.
     */
    private static PyStr textOf(PyObject self) {
        return PyStr.of(((PyStr) self).getValue());
    }

    /** {@code unicode_str}: the text itself when it is an exact str, a plain copy when it is not. */
    private static PyObject textStripped(PyObject self) {
        return self.getType() == PyType.STR ? self : textOf(self);
    }

    /**
     * {@code str}'s own dictionary: the seventy names a run of text files.
     *
     * <p>The same nineteen slots as {@code bytes}, less {@code __buffer__} — a string has no memory to
     * expose, which is why {@code memoryview('ab')} is refused while {@code memoryview(b'ab')} is not — and
     * then forty-six methods, four of which sit after them in the dictionary rather than inside the list:
     * {@code __format__} and {@code maketrans} and the two names pickle uses, {@code __sizeof__} and {@code
     * __getnewargs__}. {@code maketrans} is filed as the {@code staticmethod} its table holds, so the
     * dictionary reads as a wrapper while {@code str.maketrans} reads as the function underneath it.
     */
    private static void strTable(PyDict into) {
        PyType owner = PyType.STR;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::textNew);
        // The text is read off the value rather than asked of the receiver. `unicode_repr` and
        // `unicode_str` are slots of the text itself, so `str.__repr__` of a subclass prints the
        // subclass's text and `str.__str__` of one answers a plain str copy — and that is also what
        // keeps `__str__ = str.__str__` (which `enum` writes onto `StrEnum`) from calling back into
        // the subclass's own `__str__` for ever.
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(textOf(args[0]).repr()));
        // `unicode_hash` reads the text field, so `str.__hash__` of a subclass hashes the text it
        // carries rather than asking the class, which is what keeps `__hash__ = str.__hash__` from
        // calling back into itself.
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(textOf(args[0]).hash()));
        table.wrapper("__str__", STR_DOC, args -> textStripped(args[0]));
        table.wrapper("__lt__", LT_DOC, comparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, comparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, comparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, comparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, comparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, comparing(CompareOp.GE));
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__mod__", MOD_DOC, TypeDict::modulo);
        table.wrapper("__rmod__", RMOD_DOC, TypeDict::reflectedMod);
        table.wrapper("__len__", LEN_DOC, args -> args[0].length());
        table.wrapper(
                "__getitem__",
                GETITEM_DOC,
                args -> PyStr.textItem((PyStr) args[0], args[1]));
        table.wrapper("__add__", ADD_DOC, TypeDict::joined);
        table.wrapper("__mul__", MUL_DOC, TypeDict::repeated);
        table.wrapper("__rmul__", RMUL_DOC, TypeDict::repeated);
        table.wrapper("__contains__", CONTAINS_DOC, args -> args[0].contains(args[1]));
        table.named(
                "encode", "replace", "split", "rsplit", "join", "capitalize", "casefold", "title", "center",
                "count", "expandtabs", "find", "partition", "index", "ljust", "lower", "lstrip", "rfind",
                "rindex", "rjust", "rstrip", "rpartition", "splitlines", "strip", "swapcase", "translate",
                "upper", "startswith", "endswith", "removeprefix", "removesuffix", "isascii", "islower",
                "isupper", "istitle", "isspace", "isdecimal", "isdigit", "isnumeric", "isalpha", "isalnum",
                "isidentifier", "isprintable", "zfill", "format", "format_map");
        table.named("__format__");
        table.named("maketrans");
        table.named("__sizeof__", "__getnewargs__");
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code list}'s own dictionary: the thirty-six names a mutable sequence files.
     *
     * <p>Eighteen of them are slots, and the two that differ from an octet run's are the interesting ones.
     * {@code __hash__} is not a slot at all: a list is mutable, so CPython files {@code None} under the name
     * and the inherited {@code object.__hash__} is out of reach — {@code list.__hash__ is None} is the whole
     * of why {@code hash([])} complains about unhashability rather than about a missing name. And
     * {@code __getitem__} is a {@code METH_O} method here, not the {@code sq_item} copy {@code bytes} and
     * {@code tuple} file, because {@code list_subscript} answers a slice as well as an index and is written
     * down in {@code list_methods} rather than copied out of the sequence protocol. The two in-place slots
     * sit after {@code __contains__}, and the eleven methods a person calls are the entries of
     * {@code list_methods} that follow them, with {@code sort} — the one with two keyword parameters — last.
     */
    private static void listTable(PyDict into) {
        PyType owner = PyType.LIST;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::listsNew);
        table.wrapper(
                "__repr__",
                REPR_DOC,
                args -> PyStr.of(
                        args[0] instanceof PyListInstance instance
                                ? instance.baseRepr()
                                : args[0].repr()));
        table.value("__hash__", PyNone.INSTANCE);
        table.wrapper("__lt__", LT_DOC, comparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, comparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, comparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, comparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, comparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, comparing(CompareOp.GE));
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__init__", INIT_DOC, TypeDict::listInit);
        table.wrapper("__len__", LEN_DOC, args -> args[0].length());
        table.named("__getitem__");
        table.wrapper("__setitem__", SETITEM_DOC, args -> args[0].setItem(args[1], args[2]));
        table.wrapper("__delitem__", DELITEM_DOC, args -> args[0].delItem(args[1]));
        table.wrapper("__add__", ADD_DOC, TypeDict::joined);
        table.wrapper("__mul__", MUL_DOC, TypeDict::repeated);
        table.wrapper("__rmul__", RMUL_DOC, TypeDict::repeated);
        table.wrapper("__contains__", CONTAINS_DOC, args -> args[0].contains(args[1]));
        table.wrapper("__iadd__", IADD_DOC, TypeDict::joinedInPlace);
        table.wrapper("__imul__", IMUL_DOC, TypeDict::repeatedInPlace);
        table.named("__reversed__", "__sizeof__");
        table.named(
                "clear", "copy", "append", "insert", "extend", "pop", "remove", "index", "count", "reverse",
                "sort");
        table.genericSubscript(LIST_CLASS_GETITEM_DOC);
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code collections.deque}'s own dictionary: the names {@code _collectionsmodule.c} files.
     *
     * <p>Eighteen are slots. {@code __hash__} is {@code None} for the reason a list's is: the deque is
     * mutable, so the inherited identity hash is out of reach and {@code hash(deque())} complains about
     * unhashability. {@code __getitem__}, {@code __setitem__} and {@code __delitem__} are the sequence
     * protocol's three, all present because a deque supports indexing at both ends while refusing slices
     * with the sequence-index sentence. The two in-place slots come after {@code __contains__}, and the
     * methods a person calls follow them in {@code deque_methods}' order, with {@code __reduce__} filed
     * between {@code popleft} and {@code remove} exactly where CPython puts it.
     *
     * <p>Every wrapper calls the base body rather than the virtual slot. A class written over
     * {@code deque} reaches this row before it reaches {@code super()}, so routing a wrapper through the
     * virtual slot would send it back to the subclass that asked; the {@code base*} entry points are the
     * same bodies under names no subclass overrides.
     */
    private static void dequeTable(PyDict into) {
        PyType owner = PyType.DEQUE;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::dequesNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(((PyDeque) args[0]).baseRepr()));
        table.value("__hash__", PyNone.INSTANCE);
        table.wrapper("__getattribute__", GETATTR_DOC, TypeDict::objectGetAttribute);
        table.wrapper("__lt__", LT_DOC, dequeComparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, dequeComparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, dequeComparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, dequeComparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, dequeComparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, dequeComparing(CompareOp.GE));
        table.wrapper("__iter__", ITER_DOC, args -> ((PyDeque) args[0]).baseIterator());
        table.named("__init__");
        table.wrapper("__len__", LEN_DOC, args -> ((PyDeque) args[0]).baseLength());
        table.wrapper("__add__", ADD_DOC, args -> ((PyDeque) args[0]).baseBinaryOp(BinaryOp.ADD, args[1]));
        table.wrapper("__mul__", MUL_DOC, args -> ((PyDeque) args[0]).baseBinaryOp(BinaryOp.MUL, args[1]));
        table.wrapper(
                "__rmul__", RMUL_DOC, args -> ((PyDeque) args[0]).baseReflectedOp(BinaryOp.MUL, args[1]));
        table.wrapper("__getitem__", GETITEM_DOC, args -> ((PyDeque) args[0]).baseItem(args[1]));
        table.wrapper(
                "__setitem__",
                SETITEM_DOC,
                args -> ((PyDeque) args[0]).baseSetItem(args[1], args[2]));
        table.wrapper("__delitem__", DELITEM_DOC, args -> ((PyDeque) args[0]).baseDelItem(args[1]));
        table.wrapper(
                "__contains__", CONTAINS_DOC, args -> ((PyDeque) args[0]).baseContains(args[1]));
        table.wrapper("__iadd__", IADD_DOC, args -> ((PyDeque) args[0]).baseInplaceOp(BinaryOp.ADD, args[1]));
        table.wrapper(
                "__imul__",
                IMUL_DOC,
                args -> ((PyDeque) args[0]).baseInplaceOp(BinaryOp.MUL, PyInt.of(Numbers.repeat(args[1]))));
        table.named(
                "append", "appendleft", "clear", "__copy__", "copy", "count", "extend", "extendleft",
                "index", "insert", "pop", "popleft", "__reduce__", "remove", "__reversed__", "reverse",
                "rotate");
        table.genericSubscript(DEQUE_CLASS_GETITEM_DOC);
        table.named("maxlen");
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code _queue.SimpleQueue}'s type dictionary: the six methods plus {@code __new__} and the
     * generic subscription.
     *
     * <p>The reference's type has no {@code __len__}, no comparison and no {@code __iter__}, so a
     * program asks {@code qsize}/{@code empty}; adding them would be a new surface rather than this
     * type.
     */
    private static void simpleQueueTable(PyDict into) {
        PyType owner = PyType.SIMPLE_QUEUE;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::simpleQueueNew);
        table.named("put", "put_nowait", "get", "get_nowait", "empty", "qsize");
        table.genericSubscript(SIMPLE_QUEUE_CLASS_GETITEM_DOC);
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code _thread._local}'s two write slots.
     *
     * <p>{@code local_setattro} is reached by name too — {@code loop.__setattr__(name, value)} — so the
     * type files a wrapper for it rather than leaving the name to {@code object}. What the wrapper adds
     * is the managed-dictionary guard: the reference tests the name with
     * {@code PyObject_RichCompareBool(name, "__dict__", Py_EQ)}, so a non-string whose {@code __eq__}
     * answers True is refused as the dictionary's name, and only a name that is really a string reaches
     * the generic write (which is what complains about the others). The dictionary the write lands in is
     * the running thread's, passed explicitly exactly as {@code local_setattro} passes {@code ldict}.
     */
    private static void localTable(PyDict into) {
        PyType owner = PyType.LOCAL;
        Table table = new Table(owner, into);
        table.wrapper("__setattr__", SETATTR_DOC, TypeDict::localSetAttribute);
        table.wrapper("__delattr__", DELATTR_DOC, TypeDict::localDelAttribute);
        table.value("__doc__", docValue(owner));
    }

    private static PyObject localSetAttribute(
            PyObject[] args, String[] kwNames, String qualified) {
        ThreadModule.Local local = localReceiver("__setattr__", args[0]);
        PyObject name = args[1];
        if (localDictionaryName(name)) {
            throw localDictionaryReadOnly(local, name);
        }
        GenericAttributes.write(local, attributeName(name), args[2], local.threadDict());
        return PyNone.INSTANCE;
    }

    private static PyObject localDelAttribute(
            PyObject[] args, String[] kwNames, String qualified) {
        ThreadModule.Local local = localReceiver("__delattr__", args[0]);
        PyObject name = args[1];
        if (localDictionaryName(name)) {
            throw localDictionaryReadOnly(local, name);
        }
        GenericAttributes.delete(local, attributeName(name), local.threadDict());
        return PyNone.INSTANCE;
    }

    private static ThreadModule.Local localReceiver(String name, PyObject receiver) {
        if (receiver instanceof ThreadModule.Local local) {
            return local;
        }
        throw Slots.typeError(
                "descriptor '%s' requires a '%s' object but received a '%s'",
                name, PyType.LOCAL.filedName(), receiver.getType().name());
    }

    /** {@code PyObject_RichCompareBool(name, "__dict__", Py_EQ)}: a rich test, not a string test. */
    private static boolean localDictionaryName(PyObject name) {
        return Slots.compare(CompareOp.EQ, name, PyStr.interned("__dict__")) == PyBool.TRUE;
    }

    private static PyRaise localDictionaryReadOnly(PyObject local, PyObject name) {
        return Slots.attributeError(
                "'%s' object attribute %s is read-only",
                local.getType().filedName(),
                named(name));
    }

    /** {@code deque.__lt__} and the rest: the contents' comparison, never the virtual slot again. */
    private static Method dequeComparing(CompareOp cmp) {
        return (args, kwNames, qualified) -> ((PyDeque) args[0]).baseCompare(cmp, args[1]);
    }

    /**
     * {@code tuple}'s own dictionary: the twenty-one names an immutable sequence files.
     *
     * <p>Fifteen slots, and every one of them the sequence protocol's — {@code __getitem__} is the
     * {@code sq_item} copy here, where {@code list} files a method, because {@code tuple_subscript} is
     * {@code PySequence_GetItem} over the same slot. {@code __hash__} is a slot and not {@code None}, which
     * is the whole difference between a dictionary key and the {@code TypeError} a list gets. Then pickle's
     * {@code __getnewargs__} — the one entry in either table whose clinic {@code ml_doc} is nothing but a
     * signature header, so {@code _PyType_GetDocFromInternalDoc} has nothing left to hand back and the name
     * says nothing about itself — then {@code index} and {@code count}, the only two
     * methods a value of this type has, then the generic subscript and the type's own sentence. There is no
     * {@code __init__}: a tuple is built by {@code __new__} alone, which is why {@code (1,).__init__} is the
     * one inherited from {@code object} and refuses a second argument.
     */
    private static void tupleTable(PyDict into) {
        PyType owner = PyType.TUPLE;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::tuplesNew);
        table.wrapper(
                "__repr__",
                REPR_DOC,
                args -> PyStr.of(
                        args[0] instanceof PyTupleSubclass subclass
                                ? subclass.baseRepr()
                                : args[0].repr()));
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(args[0].hash()));
        table.wrapper("__lt__", LT_DOC, comparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, comparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, comparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, comparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, comparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, comparing(CompareOp.GE));
        table.wrapper(
                "__iter__",
                ITER_DOC,
                args -> args[0] instanceof PyTupleSubclass subclass
                        ? subclass.baseIterator()
                        : args[0].iterator());
        table.wrapper("__len__", LEN_DOC, args -> args[0].length());
        table.wrapper(
                "__getitem__",
                GETITEM_DOC,
                args -> args[0] instanceof PyTupleSubclass subclass
                        ? subclass.baseItem(args[1])
                        : args[0].getItem(args[1]));
        table.wrapper("__add__", ADD_DOC, TypeDict::joined);
        table.wrapper("__mul__", MUL_DOC, TypeDict::repeated);
        table.wrapper("__rmul__", RMUL_DOC, TypeDict::repeated);
        table.wrapper("__contains__", CONTAINS_DOC, args -> args[0].contains(args[1]));
        table.named("__getnewargs__");
        table.named("index", "count");
        table.genericSubscript(TUPLE_CLASS_GETITEM_DOC);
        table.value("__doc__", docValue(owner));
    }

    /**
     * The module type's slots, as {@code Objects/moduleobject.c} files them.
     *
     * <p>{@code __new__} is raw because {@code M.__new__(M)} names the class it wants; the rest bind,
     * which is what makes {@code MT.__init__(self, name)} and {@code self.__getattribute__(name)} two
     * spellings of the same call. {@code __dir__} is here so that a module answers only its
     * dictionary, which is the reference's {@code module_dir} and the difference a class replacing
     * {@code __dict__} with a non-mapping turns into a refusal.
     */
    private static void moduleTable(PyDict into) {
        Table table = new Table(PyType.MODULE, into);
        table.raw("__new__", NEW_DOC, PyModule::allocate);
        table.wrapper(
                "__init__", INIT_DOC, (args, kwNames, qualified) -> PyModule.initialise(args, kwNames));
        table.wrapper(
                "__getattribute__",
                GETATTR_DOC,
                (args, kwNames, qualified) -> PyModule.read(args, kwNames));
        table.wrapper(
                "__setattr__", SETATTR_DOC, (args, kwNames, qualified) -> PyModule.write(args, kwNames));
        table.wrapper(
                "__delattr__", DELATTR_DOC, (args, kwNames, qualified) -> PyModule.delete(args, kwNames));
        table.method("__dir__", DIR_DOC, (args, kwNames, qualified) -> PyModule.names(args, kwNames));
        table.value("__doc__", docValue(PyType.MODULE));
    }

    /**
     * {@code dict}'s own dictionary: the thirty-four names a mapping files.
     *
     * <p>Fifteen of them are slot wrappers, and the shape of the other nineteen is the story of this table.
     * Four of the nineteen are slots that CPython writes down as {@code PyMethodDef}s instead of copying out
     * of a protocol — {@code __getitem__} because {@code dict_subscript} answers a missing key as loudly as
     * a hit, {@code __contains__} because {@code dict_as_sequence} has nothing but that test, {@code
     * __sizeof__} and {@code __reversed__} because neither is a protocol at all — and so all four count
     * their arguments as methods do, naming themselves qualified where a wrapper says only {@code expected 1
     * argument, got 0}. Two more are {@code METH_CLASS}: {@code fromkeys}, which is a mapping's constructor
     * spelled out as a method, and {@code __class_getitem__}, the generic subscript every one of these four
     * collection types now files. The thirteen left are the methods a person calls, and they are filed
     * between the two class methods rather than in one run: {@code update} ends the first twelve and
     * {@code clear} starts the last two.
     *
     * <p>Three names a reader might look for are not here. {@code __hash__} is filed as the value {@code
     * None}, as it is for {@code list}: a dict is mutable, and {@code hash({})} is refused by the dictionary
     * rather than by a callable. There is no {@code __str__}, because {@code dict} leaves {@code tp_str} null
     * and inherits {@code PyObject_Str}, where {@code bytes} and {@code str} each keep a sentence of their
     * own. And all six comparisons are filed although only the two that ask whether the entries match can
     * answer: {@code {} < {}} is a decline, and the operator that got it says so in its own words.
     */
    private static void dictTable(PyDict into) {
        PyType owner = PyType.DICT;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::dictsNew);
        table.wrapper(
                "__repr__",
                REPR_DOC,
                args -> PyStr.of(
                        args[0] instanceof PyDictInstance instance
                                ? instance.baseRepr()
                                : args[0].repr()));
        table.value("__hash__", PyNone.INSTANCE);
        table.wrapper("__lt__", LT_DOC, dictComparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, dictComparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, dictComparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, dictComparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, dictComparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, dictComparing(CompareOp.GE));
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__init__", INIT_DOC, TypeDict::dictInit);
        table.wrapper("__or__", OR_DOC, TypeDict::merged);
        table.wrapper("__ror__", ROR_DOC, TypeDict::reflectedMerge);
        table.wrapper("__ior__", IOR_DOC, TypeDict::mergedInPlace);
        table.wrapper("__len__", LEN_DOC, args -> args[0].length());
        table.named("__getitem__");
        table.wrapper("__setitem__", SETITEM_DOC, TypeDict::dictSetItem);
        table.wrapper("__delitem__", DELITEM_DOC, TypeDict::dictDelItem);
        table.named("__contains__", "__sizeof__");
        table.named("get", "setdefault", "pop", "popitem", "keys", "items", "values", "update");
        table.named("fromkeys");
        table.named("clear", "copy", "__reversed__");
        table.genericSubscript(DICT_CLASS_GETITEM_DOC);
        table.value("__doc__", docValue(owner));
    }

    /**
     * The dictionary one of the three dict views files: twenty-three names for the two set-like ones, six
     * for {@code dict_values}.
     *
     * <p>The order is {@code type_ready}'s walk of the struct, and it is the same walk that gives a dict
     * its own: {@code tp_repr}, then the six of {@code tp_richcompare}, then {@code tp_iter}, then the
     * eight of {@code tp_as_number}, then {@code tp_length}, then {@code sq_contains}. After the slots come
     * the two {@code PyMethodDef}s — {@code isdisjoint} and {@code __reversed__} — and then {@code
     * dictview_getset}, which is the one name here that is neither a slot nor a method. The sentence the
     * type carries is filed last and is {@code None} in all three, because all three write {@code 0} for
     * {@code tp_doc}; and the two set-like views file a trailing {@code None} for {@code __hash__} after it,
     * which {@code type_ready_set_hash} appends when it finds neither a {@code tp_hash} nor a {@code
     * __hash__} row of their own.
     *
     * <p>What {@code dict_values} leaves out is the whole of the difference between the three. Its struct
     * fills no {@code tp_richcompare} and no {@code tp_as_number}, so it files neither the six comparisons
     * nor the eight operators — and because the pair the inheritance rule copies is a {@code tp_richcompare}
     * and a {@code tp_hash} together, leaving the first null is what lets it keep {@code object}'s identity
     * hash and be the one dict view a program can put in a set. It files one method rather than two, since
     * {@code dictvalues_methods} is {@code dictkeys_methods} without {@code isdisjoint}.
     */
    private static void dictViewTable(PyType owner, boolean setLike, PyDict into) {
        Table table = new Table(owner, into);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        if (setLike) {
            table.wrapper("__lt__", LT_DOC, comparing(CompareOp.LT));
            table.wrapper("__le__", LE_DOC, comparing(CompareOp.LE));
            table.wrapper("__eq__", EQ_DOC, comparing(CompareOp.EQ));
            table.wrapper("__ne__", NE_DOC, comparing(CompareOp.NE));
            table.wrapper("__gt__", GT_DOC, comparing(CompareOp.GT));
            table.wrapper("__ge__", GE_DOC, comparing(CompareOp.GE));
        }
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        if (setLike) {
            table.wrapper("__sub__", SUB_DOC, operating(BinaryOp.SUB));
            table.wrapper("__rsub__", RSUB_DOC, reflectedOperating(BinaryOp.SUB));
            table.wrapper("__and__", AND_DOC, operating(BinaryOp.AND));
            table.wrapper("__rand__", RAND_DOC, reflectedOperating(BinaryOp.AND));
            table.wrapper("__xor__", XOR_DOC, operating(BinaryOp.XOR));
            table.wrapper("__rxor__", RXOR_DOC, reflectedOperating(BinaryOp.XOR));
            table.wrapper("__or__", OR_DOC, operating(BinaryOp.OR));
            table.wrapper("__ror__", ROR_DOC, reflectedOperating(BinaryOp.OR));
        }
        table.wrapper("__len__", LEN_DOC, args -> args[0].length());
        if (setLike) {
            table.wrapper("__contains__", CONTAINS_DOC, args -> args[0].contains(args[1]));
            table.named("isdisjoint", "__reversed__");
        } else {
            table.named("__reversed__");
        }
        table.getset("mapping", MAPPING_DOC, DictViews::mappingOf, null);
        table.value("__doc__", docValue(owner));
        if (setLike) {
            table.value("__hash__", PyNone.INSTANCE);
        }
    }

    /**
     * {@code set}'s own dictionary: the forty-six names a mutable collection of uniques files.
     *
     * <p>Twenty-two of them are slot wrappers, and they are the reason this table looks unlike the other
     * collections'. A set's operators are {@code PyNumberMethods} entries — {@code nb_subtract} for {@code
     * -}, {@code nb_and} for {@code &}, {@code nb_or} for {@code |}, {@code nb_xor} for {@code ^}, each with
     * a reflected twin and, for the mutable half of the family, an in-place one — so a set files
     * {@code __sub__} where a list files {@code __add__}, and the four in-place slots sit between the
     * forward operators and {@code __len__}. {@code __hash__} is filed as the value {@code None}, as for
     * {@code list} and {@code dict}: a set changes, and {@code hash({1})} is refused by that entry rather
     * than by a callable.
     *
     * <p>{@code __contains__} is the twenty-third name that is not a wrapper. {@code sq_contains} is
     * {@code set_contains}, and the clinic block beside it is marked {@code @coexist}, so the method writes
     * over the slot's entry instead of adding a second one: the name keeps its place right after {@code
     * __len__} while reading as a {@code method_descriptor} and counting its argument in method words
     * ({@code set.__contains__() takes exactly one argument (0 given)}) rather than in the wrapper's bare
     * {@code expected 1 argument, got 0}. {@code __reduce__} and {@code __sizeof__} are the other two
     * methods among the slots' names, and neither is a protocol at all.
     *
     * <p>The nineteen method rows after it are {@code set_methods}, which is written in alphabetical order
     * and so reads as no grouping at all: {@code add} and {@code clear} come first, {@code pop} and {@code
     * remove} and {@code update} are scattered among them, and the four {@code *_update} names are not
     * together. {@code __init__} is a slot here although {@code frozenset} leaves it inherited, and
     * {@code set.__new__} is the one constructor in this family that ignores its argument outright.
     */
    private static void setTable(PyDict into) {
        PyType owner = PyType.SET;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::setsNew);
        table.wrapper(
                "__repr__",
                REPR_DOC,
                args -> PyStr.of(
                        args[0] instanceof PySetSubclass subclass
                                ? subclass.baseRepr()
                                : args[0].repr()));
        table.value("__hash__", PyNone.INSTANCE);
        table.wrapper("__lt__", LT_DOC, comparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, comparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, comparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, comparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, comparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, comparing(CompareOp.GE));
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__init__", INIT_DOC, TypeDict::setInit);
        table.wrapper("__sub__", SUB_DOC, operating(BinaryOp.SUB));
        table.wrapper("__rsub__", RSUB_DOC, reflectedOperating(BinaryOp.SUB));
        table.wrapper("__and__", AND_DOC, operating(BinaryOp.AND));
        table.wrapper("__rand__", RAND_DOC, reflectedOperating(BinaryOp.AND));
        table.wrapper("__xor__", XOR_DOC, operating(BinaryOp.XOR));
        table.wrapper("__rxor__", RXOR_DOC, reflectedOperating(BinaryOp.XOR));
        table.wrapper("__or__", OR_DOC, operating(BinaryOp.OR));
        table.wrapper("__ror__", ROR_DOC, reflectedOperating(BinaryOp.OR));
        table.wrapper("__isub__", ISUB_DOC, operatingInPlace(BinaryOp.SUB));
        table.wrapper("__iand__", IAND_DOC, operatingInPlace(BinaryOp.AND));
        table.wrapper("__ixor__", IXOR_DOC, operatingInPlace(BinaryOp.XOR));
        table.wrapper("__ior__", IOR_DOC, operatingInPlace(BinaryOp.OR));
        table.wrapper("__len__", LEN_DOC, args -> args[0].length());
        table.named("__contains__");
        table.named(
                "add", "clear", "copy", "discard", "difference", "difference_update", "intersection",
                "intersection_update", "isdisjoint", "issubset", "issuperset", "pop", "__reduce__",
                "remove", "__sizeof__", "symmetric_difference", "symmetric_difference_update", "union",
                "update");
        table.genericSubscript(SET_CLASS_GETITEM_DOC);
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code frozenset}'s own dictionary: the thirty-two names an immutable one files.
     *
     * <p>The same table less the eight names that change a value — {@code add}, {@code clear}, {@code
     * discard}, {@code pop}, {@code remove}, and the three {@code *_update} methods the in-place slots call —
     * and less {@code __init__}, which {@code frozenset} leaves null so that {@code f.__init__(1, 2)} is the
     * inherited {@code object.__init__} ignoring extras rather than a refusal. Its {@code __hash__} is the
     * slot, not {@code None}: {@code hash(frozenset())} answers, and that single difference is the whole of
     * why a frozenset is a dictionary key and a set is not. The four in-place operators are absent from the
     * number half as well, which is why {@code f |= other} names a new frozenset instead of complaining.
     *
     * <p>Two rows are the frozenset's own {@code PyMethodDef}s rather than the shared {@code SET_*} ones —
     * {@code __contains__} and {@code copy} — and both carry the sentence the set's version carries, because
     * CPython's clinic blocks repeat it verbatim. The ten method rows are {@code frozenset_methods}, and the
     * one name a reader looks for and does not find is {@code update}: a frozenset has no way to be given
     * more values, only the eight that return a set with them in.
     */
    private static void frozenSetTable(PyDict into) {
        PyType owner = PyType.FROZENSET;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::frozenSetsNew);
        table.wrapper(
                "__repr__",
                REPR_DOC,
                args -> PyStr.of(
                        args[0] instanceof PyFrozenSetSubclass subclass
                                ? subclass.baseRepr()
                                : args[0].repr()));
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(args[0].hash()));
        table.wrapper("__lt__", LT_DOC, comparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, comparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, comparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, comparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, comparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, comparing(CompareOp.GE));
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__sub__", SUB_DOC, operating(BinaryOp.SUB));
        table.wrapper("__rsub__", RSUB_DOC, reflectedOperating(BinaryOp.SUB));
        table.wrapper("__and__", AND_DOC, operating(BinaryOp.AND));
        table.wrapper("__rand__", RAND_DOC, reflectedOperating(BinaryOp.AND));
        table.wrapper("__xor__", XOR_DOC, operating(BinaryOp.XOR));
        table.wrapper("__rxor__", RXOR_DOC, reflectedOperating(BinaryOp.XOR));
        table.wrapper("__or__", OR_DOC, operating(BinaryOp.OR));
        table.wrapper("__ror__", ROR_DOC, reflectedOperating(BinaryOp.OR));
        table.wrapper("__len__", LEN_DOC, args -> args[0].length());
        table.named("__contains__");
        table.named(
                "copy", "difference", "intersection", "isdisjoint", "issubset", "issuperset",
                "__reduce__", "__sizeof__", "symmetric_difference", "union");
        table.genericSubscript(FROZENSET_CLASS_GETITEM_DOC);
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code int}'s own dictionary: the sixty-two names a number files.
     *
     * <p>Three groups, in the order {@code type_ready} walks the struct. First the constructor, which is
     * {@code int.__new__} written by clinic rather than a {@code tp_new_wrapper} over a slot. Then the
     * forty-two {@code PyNumberMethods} and {@code tp_repr}/{@code tp_hash}/{@code tp_richcompare} rows —
     * twenty-eight of them in the order {@code slotdefs.py} emits, which puts {@code __int__} and {@code
     * __float__} between {@code __ror__} and {@code __floordiv__} because the coercion slots come before
     * the rest of the number block. Then the fourteen {@code long_methods} and the four {@code
     * long_getseters}, and the sentence the type carries for itself.
     *
     * <p>What is <em>not</em> here is worth as much as what is: there is no {@code __str__}, because {@code
     * int} leaves {@code tp_str} to {@code object} and {@code object.__repr__} is the number's own digits
     * through {@code tp_repr}; and there is no {@code __init__}, because a number is already full by the
     * time its creator hands it back. The comparisons are {@code long_richcompare}, which opens with {@code
     * CHECK_BINOP}, so {@code int.__eq__(5, 5.0)} reports the decline the operator would have answered for
     * itself, and the four coercion slots answer with {@code long_long} where CPython does: {@code +5},
     * {@code int(5)} and {@code operator.index(5)} all hand back the very same object, while {@code +True}
     * hands back the integer the bool stands for.
     */
    private static void intTable(PyDict into) {
        PyType owner = PyType.INT;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::intsNew);
        table.wrapper("__repr__", REPR_DOC, TypeDict::integerRepr);
        // `wrap_hashfunc` runs `long_hash` over the embedded value, so a class written under `int`
        // that overrides `__hash__` still gets the number's hash from `int.__hash__` itself.
        table.wrapper(
                "__hash__",
                HASH_DOC,
                args -> PyInt.of(PyHash.intHash(Numbers.asInteger(args[0]))));
        table.wrapper("__lt__", LT_DOC, integerComparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, integerComparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, integerComparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, integerComparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, integerComparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, integerComparing(CompareOp.GE));
        table.wrapper("__add__", ADD_DOC, integerOperating(BinaryOp.ADD));
        table.wrapper("__radd__", RADD_DOC, reflectedIntegerOperating(BinaryOp.ADD));
        table.wrapper("__sub__", SUB_DOC, integerOperating(BinaryOp.SUB));
        table.wrapper("__rsub__", RSUB_DOC, reflectedIntegerOperating(BinaryOp.SUB));
        table.wrapper("__mul__", MUL_DOC, integerOperating(BinaryOp.MUL));
        table.wrapper("__rmul__", RMUL_DOC, reflectedIntegerOperating(BinaryOp.MUL));
        table.wrapper("__mod__", MOD_DOC, integerOperating(BinaryOp.MOD));
        table.wrapper("__rmod__", RMOD_DOC, reflectedIntegerOperating(BinaryOp.MOD));
        table.wrapper("__divmod__", DIVMOD_DOC, TypeDict::dividing);
        table.wrapper("__rdivmod__", RDIVMOD_DOC, TypeDict::reflectedDividing);
        table.wrapper("__pow__", POW_DOC, TypeDict::raising);
        table.wrapper("__rpow__", RPOW_DOC, TypeDict::reflectedRaising);
        table.wrapper("__neg__", NEG_DOC, args -> Numeric.unary(UnaryOp.NEGATIVE, args[0]));
        table.wrapper("__pos__", POS_DOC, args -> Numeric.unary(UnaryOp.POSITIVE, args[0]));
        table.wrapper("__abs__", ABS_DOC, args -> Numeric.unary(UnaryOp.ABSOLUTE, args[0]));
        table.wrapper("__bool__", TRUTH_DOC, args -> args[0].truth());
        table.wrapper("__invert__", INVERT_DOC, args -> Numeric.unary(UnaryOp.INVERT, args[0]));
        table.wrapper("__lshift__", LSHIFT_DOC, integerOperating(BinaryOp.LSHIFT));
        table.wrapper("__rlshift__", RLSHIFT_DOC, reflectedIntegerOperating(BinaryOp.LSHIFT));
        table.wrapper("__rshift__", RSHIFT_DOC, integerOperating(BinaryOp.RSHIFT));
        table.wrapper("__rrshift__", RRSHIFT_DOC, reflectedIntegerOperating(BinaryOp.RSHIFT));
        table.wrapper("__and__", AND_DOC, integerOperating(BinaryOp.AND));
        table.wrapper("__rand__", RAND_DOC, reflectedIntegerOperating(BinaryOp.AND));
        table.wrapper("__xor__", XOR_DOC, integerOperating(BinaryOp.XOR));
        table.wrapper("__rxor__", RXOR_DOC, reflectedIntegerOperating(BinaryOp.XOR));
        table.wrapper("__or__", OR_DOC, integerOperating(BinaryOp.OR));
        table.wrapper("__ror__", ROR_DOC, reflectedIntegerOperating(BinaryOp.OR));
        table.wrapper("__int__", TO_INT_DOC, args -> Numeric.unary(UnaryOp.POSITIVE, args[0]));
        table.wrapper("__float__", TO_FLOAT_DOC, args -> PyFloat.of(Numeric.asDouble(args[0])));
        table.wrapper("__floordiv__", FLOORDIV_DOC, integerOperating(BinaryOp.FLOORDIV));
        table.wrapper("__rfloordiv__", RFLOORDIV_DOC, reflectedIntegerOperating(BinaryOp.FLOORDIV));
        table.wrapper("__truediv__", TRUEDIV_DOC, integerOperating(BinaryOp.TRUEDIV));
        table.wrapper("__rtruediv__", RTRUEDIV_DOC, reflectedIntegerOperating(BinaryOp.TRUEDIV));
        table.wrapper("__index__", INDEX_DOC, args -> Numeric.unary(UnaryOp.POSITIVE, args[0]));
        table.named(
                "conjugate", "bit_length", "bit_count", "to_bytes", "from_bytes", "as_integer_ratio",
                "__trunc__", "__floor__", "__ceil__", "__round__", "__getnewargs__", "__format__",
                "__sizeof__", "is_integer");
        table.getset("real", REAL_DOC, PyInt::longLong, null);
        table.getset("imag", IMAG_DOC, self -> PyInt.ZERO, null);
        table.getset("numerator", NUMERATOR_DOC, PyInt::longLong, null);
        table.getset("denominator", DENOMINATOR_DOC, self -> PyInt.ONE, null);
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code bool}'s own dictionary: the ten names a truth value files, which is all it has of its own.
     *
     * <p>{@code boolobject.c} fills three slots of the number struct and nothing else: {@code nb_invert}
     * and the three bitwise pairs. The consequence is that a bool borrows everything it actually does —
     * {@code bool.__hash__} and {@code bool.__eq__} are {@code int}'s wrappers, and reading them prints
     * {@code of 'int' objects} — and that {@code bool.__dict__} holds neither. Its {@code __new__} is the
     * one constructor here that refuses keywords <em>before</em> it counts arguments, because {@code
     * bool_new} asks {@code _PyArg_NoKeywords} first and {@code PyArg_UnpackTuple} second.
     *
     * <p>The seven bitwise rows are the pair of C functions that answer a bool with a bool and anything
     * else with {@code long}'s slot, so {@code bool.__and__(True, True)} is {@code True} while {@code
     * bool.__and__(True, 2)} is the integer {@code 0}.
     */
    private static void boolTable(PyDict into) {
        PyType owner = PyType.BOOL;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::boolsNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__invert__", INVERT_DOC, args -> {
            PyBool.warnInverted();
            return Numeric.unary(UnaryOp.INVERT, args[0]);
        });
        table.wrapper("__and__", AND_DOC, boolBit(BinaryOp.AND));
        table.wrapper("__rand__", RAND_DOC, reflectedBoolBit(BinaryOp.AND));
        table.wrapper("__xor__", XOR_DOC, boolBit(BinaryOp.XOR));
        table.wrapper("__rxor__", RXOR_DOC, reflectedBoolBit(BinaryOp.XOR));
        table.wrapper("__or__", OR_DOC, boolBit(BinaryOp.OR));
        table.wrapper("__ror__", ROR_DOC, reflectedBoolBit(BinaryOp.OR));
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code float}'s own dictionary: the forty-seven names a real number files.
     *
     * <p>Three groups again, in the order {@code type_ready} walks the struct: the constructor, then the
     * thirty {@code PyFloatMethods} rows in the order {@code slotdefs.py} emits them, then the thirteen
     * {@code float_methods} sentences and the two {@code float_getset}. There is no {@code __str__} and
     * no {@code __init__}, for the two reasons {@link #intTable} gives, and there is no {@code
     * __invert__}, {@code __lshift__} or {@code __and__} either: {@code floatobject.c} fills no bitwise slot
     * at all, which is what makes {@code float.__and__(1.5, 3)} a name that is simply not there rather than
     * one that is there and declines.
     *
     * <p>Two of the thirty are the identity cases. {@code nb_positive}, {@code tp_float}, {@code
     * float.conjugate} and the {@code real} read are all the very same C function, {@code float_float}, and
     * each hands back the value it was given rather than a copy — {@code +x is x} and {@code x.real is x}
     * both say true — while {@code imag} is the one of the four that builds a fresh zero. {@code nb_int} is
     * {@code float.__trunc__} and nothing else, which is why the wrapper truncates toward zero and refuses
     * the two values that have no integer part.
     *
     * <p>The comparisons are {@code float_richcompare}, which opens with {@code CHECK_BINOP} like {@code
     * long_richcompare} does, so {@code float.__eq__(1.5, 'x')} reports the decline; what that function does
     * with an integer it cannot name is the four-test ladder in {@link Numeric#floatCompare}, and it is the
     * reason {@code 9007199254740992.0 == 2**53 + 1} is false where the two are the same double.
     */
    private static void floatTable(PyDict into) {
        PyType owner = PyType.FLOAT;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::floatsNew);
        table.wrapper("__repr__", REPR_DOC, TypeDict::floatRepr);
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(args[0].hash()));
        table.wrapper("__lt__", LT_DOC, floatComparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, floatComparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, floatComparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, floatComparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, floatComparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, floatComparing(CompareOp.GE));
        table.wrapper("__add__", ADD_DOC, floatOperating(BinaryOp.ADD));
        table.wrapper("__radd__", RADD_DOC, reflectedFloatOperating(BinaryOp.ADD));
        table.wrapper("__sub__", SUB_DOC, floatOperating(BinaryOp.SUB));
        table.wrapper("__rsub__", RSUB_DOC, reflectedFloatOperating(BinaryOp.SUB));
        table.wrapper("__mul__", MUL_DOC, floatOperating(BinaryOp.MUL));
        table.wrapper("__rmul__", RMUL_DOC, reflectedFloatOperating(BinaryOp.MUL));
        table.wrapper("__mod__", MOD_DOC, floatOperating(BinaryOp.MOD));
        table.wrapper("__rmod__", RMOD_DOC, reflectedFloatOperating(BinaryOp.MOD));
        table.wrapper("__divmod__", DIVMOD_DOC, TypeDict::floatDividing);
        table.wrapper("__rdivmod__", RDIVMOD_DOC, TypeDict::reflectedFloatDividing);
        table.wrapper("__pow__", POW_DOC, TypeDict::floatRaising);
        table.wrapper("__rpow__", RPOW_DOC, TypeDict::reflectedFloatRaising);
        table.wrapper("__neg__", NEG_DOC, args -> Numeric.unary(UnaryOp.NEGATIVE, args[0]));
        table.wrapper("__pos__", POS_DOC, args -> Numeric.unary(UnaryOp.POSITIVE, args[0]));
        table.wrapper("__abs__", ABS_DOC, args -> Numeric.unary(UnaryOp.ABSOLUTE, args[0]));
        table.wrapper("__bool__", TRUTH_DOC, args -> args[0].truth());
        table.wrapper(
                "__int__",
                TO_INT_DOC,
                args -> Numeric.longFromDouble(((PyFloat) args[0]).getValue()));
        table.wrapper("__float__", TO_FLOAT_DOC, args -> Numeric.floatFloat(args[0]));
        table.wrapper("__floordiv__", FLOORDIV_DOC, floatOperating(BinaryOp.FLOORDIV));
        table.wrapper("__rfloordiv__", RFLOORDIV_DOC, reflectedFloatOperating(BinaryOp.FLOORDIV));
        table.wrapper("__truediv__", TRUEDIV_DOC, floatOperating(BinaryOp.TRUEDIV));
        table.wrapper("__rtruediv__", RTRUEDIV_DOC, reflectedFloatOperating(BinaryOp.TRUEDIV));
        table.named(
                "from_number",
                "conjugate",
                "__trunc__",
                "__floor__",
                "__ceil__",
                "__round__",
                "as_integer_ratio",
                "fromhex",
                "hex",
                "is_integer",
                "__getnewargs__",
                "__getformat__",
                "__format__");
        table.getset("real", REAL_DOC, Numeric::floatFloat, null);
        table.getset("imag", IMAG_DOC, self -> PyFloat.of(0.0), null);
        table.value("__doc__", docValue(owner));
    }

    /** {@code float_richcompare}: the gate is {@code CHECK_BINOP}, so a non-number is declined. */
    private static Method floatComparing(CompareOp cmp) {
        return (args, kwNames, qualified) -> Numeric.floatCompare(cmp, args[0], args[1]);
    }

    /** {@code float_add} and its seven siblings: the two-operand slot of the receiver, decline included. */
    private static Method floatOperating(BinaryOp op) {
        return (args, kwNames, qualified) -> Numeric.floatSlot(op, args[0], args[1]);
    }

    /** {@code RBINSLOT}'s swap: the same C function with the operands the other way round. */
    private static Method reflectedFloatOperating(BinaryOp op) {
        return (args, kwNames, qualified) -> Numeric.floatSlot(op, args[1], args[0]);
    }

    /** {@code float_divmod}: the pair, which no {@link BinaryOp} computes. */
    private static PyObject floatDividing(PyObject[] args, String[] kwNames, String qualified) {
        return Numeric.floatDivmod(args[0], args[1]);
    }

    private static PyObject reflectedFloatDividing(
            PyObject[] args, String[] kwNames, String qualified) {
        return Numeric.floatDivmod(args[1], args[0]);
    }

    /** {@code float_pow}: the third argument may only be the absence it defaults to. */
    private static PyObject floatRaising(PyObject[] args, String[] kwNames, String qualified) {
        return Numeric.floatPower(args[0], args[1], modulus(args));
    }

    private static PyObject reflectedFloatRaising(
            PyObject[] args, String[] kwNames, String qualified) {
        return Numeric.floatPower(args[1], args[0], modulus(args));
    }

    /** {@code float_new} over a {@code tp_new} reached through the dictionary: the class gates first. */
    private static PyObject floatsNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType subtype = declaredClass(PyType.FLOAT, args, kwNames);
        // `float_new` refuses keywords only when the class has no `__init__` of its own; otherwise they
        // belong to that `__init__` and the positional prefix is all this call reads.
        boolean initTakesKeywords = subtype != PyType.FLOAT
                && Specials.member(subtype, "__init__") != null
                && Specials.member(subtype, "__init__") != Specials.member(PyType.FLOAT, "__init__");
        PyFloat made = (PyFloat) Constructors.floating(
                tail(args, kwNames), initTakesKeywords ? null : kwNames);
        if (subtype == PyType.FLOAT || made.getType() == subtype) {
            return made;
        }
        return new PyFloatSubclass(made.getValue(), subtype);
    }

    /**
     * The thirty-one rows {@code complex} files for itself.
     *
     * <p>Two C lists and one dictionary entry, in the order {@code __dict__} shows them: the twenty-two
     * slot wrappers behind {@code complex_as_number}, then the five of {@code complex_methods}
     * (Objects/complexobject.c:1331) and the two of {@code complex_members}, and above all of them the
     * {@code __new__} clinic writes. The number struct leaves four slots empty, which is why this type
     * files no {@code __mod__}, no {@code __floordiv__} and no {@code __divmod__} where {@code float} and
     * {@code int} both file nine arithmetic rows.
     *
     * <p>{@code real} and {@code imag} are a {@code Py_T_DOUBLE} field of the value's own struct marked
     * {@code Py_READONLY}, and so are {@code member_descriptor}s — the same two reads and the same refusal
     * of a write that {@code float} and {@code int} answer through a {@code getset_descriptor}, which is
     * what {@code vars(complex)['real'].__class__.__name__} says and what makes the four names of the
     * descriptor kind ({@code __objclass__} among them) answer here. The four orderings are filed because
     * {@code tp_richcompare} is, and answer the decline it answers: {@code complex.__lt__(1+2j, 3)} is
     * {@code NotImplemented}, where the operator over the same pair names both types. The type's own
     * sentence is {@code tp_doc} with the argument table cut out of it.
     */
    private static void complexTable(PyDict into) {
        PyType owner = PyType.COMPLEX;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::complexesNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(args[0].hash()));
        table.wrapper("__lt__", LT_DOC, complexComparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, complexComparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, complexComparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, complexComparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, complexComparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, complexComparing(CompareOp.GE));
        table.wrapper("__add__", ADD_DOC, complexOperating(BinaryOp.ADD));
        table.wrapper("__radd__", RADD_DOC, reflectedComplexOperating(BinaryOp.ADD));
        table.wrapper("__sub__", SUB_DOC, complexOperating(BinaryOp.SUB));
        table.wrapper("__rsub__", RSUB_DOC, reflectedComplexOperating(BinaryOp.SUB));
        table.wrapper("__mul__", MUL_DOC, complexOperating(BinaryOp.MUL));
        table.wrapper("__rmul__", RMUL_DOC, reflectedComplexOperating(BinaryOp.MUL));
        table.wrapper("__pow__", POW_DOC, TypeDict::complexRaising);
        table.wrapper("__rpow__", RPOW_DOC, TypeDict::reflectedComplexRaising);
        table.wrapper("__neg__", NEG_DOC, args -> Numeric.unary(UnaryOp.NEGATIVE, args[0]));
        table.wrapper("__pos__", POS_DOC, args -> Numeric.unary(UnaryOp.POSITIVE, args[0]));
        table.wrapper("__abs__", ABS_DOC, args -> Numeric.unary(UnaryOp.ABSOLUTE, args[0]));
        table.wrapper("__bool__", TRUTH_DOC, args -> args[0].truth());
        table.wrapper("__truediv__", TRUEDIV_DOC, complexOperating(BinaryOp.TRUEDIV));
        table.wrapper("__rtruediv__", RTRUEDIV_DOC, reflectedComplexOperating(BinaryOp.TRUEDIV));
        table.named(
                "from_number", "conjugate", "__complex__", "__getnewargs__", "__format__");
        table.member("real", REAL_DOC, self -> PyFloat.of(((PyComplex) self).real()), null);
        table.member("imag", IMAG_DOC, self -> PyFloat.of(((PyComplex) self).imaginary()), null);
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code complex_richcompare} over the row: the two equalities, and the four orderings declined.
     *
     * <p>{@code CHECK_BINOP} here is {@code PyNumber_Check} over both operands, so a complex is compared
     * with an integer — {@code complex.__eq__(1+2j, 1)} is {@code False} rather than a refusal — while a
     * string is declined the way {@code float} declines it.
     */
    private static Method complexComparing(CompareOp cmp) {
        return (args, kwNames, qualified) -> Numeric.complexCompare(cmp, args[0], args[1]);
    }

    /** {@code complex_add} and its five siblings: the two-operand slot of the receiver, decline included. */
    private static Method complexOperating(BinaryOp op) {
        return (args, kwNames, qualified) -> Numeric.complexSlot(op, args[0], args[1]);
    }

    /** {@code RBINSLOT}'s swap: the same C function with the operands the other way round. */
    private static Method reflectedComplexOperating(BinaryOp op) {
        return (args, kwNames, qualified) -> Numeric.complexSlot(op, args[1], args[0]);
    }

    /** {@code complex_pow}: the modulus is refused before either operand is read, in the family's own words. */
    private static PyObject complexRaising(PyObject[] args, String[] kwNames, String qualified) {
        return Numeric.complexPower(args[0], args[1], modulus(args));
    }

    private static PyObject reflectedComplexRaising(
            PyObject[] args, String[] kwNames, String qualified) {
        return Numeric.complexPower(args[1], args[0], modulus(args));
    }

    /**
     * {@code actual_complex_new} over a {@code tp_new} reached through the dictionary.
     *
     * <p>The class gate is {@code tp_new_wrapper}'s, so {@code complex.__new__(int)} names the subtype it
     * was handed; what follows is the constructor's own two stages, which is what makes
     * {@code complex.__new__(complex, 1+2j)} the very value it was given.
     */
    private static PyObject complexesNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType subtype = declaredClass(PyType.COMPLEX, args, kwNames);
        PyComplex made = (PyComplex) Constructors.complexing(tail(args, kwNames), kwNames);
        if (subtype == PyType.COMPLEX || made.getType() == subtype) {
            return made;
        }
        // `complex.__new__(Sub, ...)` allocates the subtype, exactly as `tp_alloc` does for the
        // subtype `tp_new` was handed; the pair itself is the one the base constructor settled.
        return new PyComplexSubclass(made.real(), made.imaginary(), subtype);
    }

    /**
     * The fifteen rows {@code slice} files for itself.
     *
     * <p>Three C lists and one dictionary entry, in the order {@code __dict__} shows them: the eight slot
     * wrappers behind {@code PySlice_Type}'s own {@code tp_repr}, {@code tp_hash} and {@code
     * tp_richcompare}, then the two of {@code slice_methods} (Objects/sliceobject.c:571) and the three of
     * {@code slice_members} ({@code :367}), and above all of them the {@code __new__} {@code tp_new_wrapper}
     * installs. The number of names a program sees through {@code dir()} grows by four and not by fifteen
     * because eleven of these rows are dunders {@code object} already files — {@code slice}'s are the same
     * names, filed again with this type's own C functions behind them.
     *
     * <p>The three fields are {@code _Py_T_OBJECT} offsets marked {@code Py_READONLY}, so they are {@code
     * member_descriptor}s with no writing half: {@code s.start} is the value the slice was built with and
     * nothing else, {@code s.start = 1} is the descriptor's own {@code readonly attribute}, and the same
     * write through the class is refused one level up, by {@code type_setattro}'s rule that a static type
     * has no attributes to set. The six orderings are filed because {@code tp_richcompare} is, and answer
     * the declination it answers — {@code slice(1) == (1, None, None)} is false because neither side will
     * compare, not because the three fields disagree. The type's own sentence is {@code tp_doc} whole, since
     * it carries no argument table for the knife to cut.
     */
    private static void sliceTable(PyDict into) {
        PyType owner = PyType.SLICE;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::slicesNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(args[0].hash()));
        table.wrapper("__lt__", LT_DOC, sliceComparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, sliceComparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, sliceComparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, sliceComparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, sliceComparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, sliceComparing(CompareOp.GE));
        table.named("indices", "__reduce__");
        table.member("start", null, self -> ((PySlice) self).start(), null);
        table.member("stop", null, self -> ((PySlice) self).stop(), null);
        table.member("step", null, self -> ((PySlice) self).step(), null);
        table.value("__doc__", docValue(owner));
    }

    /** {@code slice_richcompare}: the two operands have to both be slices, and nothing else. */
    private static Method sliceComparing(CompareOp cmp) {
        return (args, kwNames, qualified) -> Slices.compare(cmp, args[0], args[1]);
    }

    /**
     * The ten rows {@code Template} files for itself, in {@code __dict__} order.
     *
     * <p>{@code __reduce__} is a {@code method_descriptor} with no sentence at all, which is why the
     * doc column is {@code null} rather than empty: CPython's {@code template_methods} carries
     * {@code NULL} there. Everything else is the slot wrapper a value reaches through
     * {@code Specials}, and the four pieces of state are read-only members.
     */
    private static void templateTable(PyDict into) {
        PyType owner = PyType.TEMPLATE;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::templateNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__add__", ADD_DOC, args -> args[0].binaryOp(BinaryOp.ADD, args[1]));
        table.method("__reduce__", null, args -> ((PyTemplate) args[0]).reduce(), METH_NOARGS);
        table.genericSubscript("Template supports [] for generic usage");
        table.member("strings", "Strings", self -> ((PyTemplate) self).strings(), null);
        table.member(
                "interpolations",
                "Interpolations",
                self -> ((PyTemplate) self).interpolations(),
                null);
        table.getset("values", "Values of interpolations", self -> ((PyTemplate) self).values(), null);
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code template_new} behind {@code tp_new_wrapper}: the class gate, then the merge.
     *
     * <p>{@code Template()} is legal and answers the empty template, so the gate only refuses keyword
     * arguments — the pieces are positional by construction.
     */
    private static PyObject templateNew(PyObject[] args, String[] kwNames, String qualified) {
        declaredClass(PyType.TEMPLATE, args, kwNames);
        if (kwNames != null && kwNames.length > 0) {
            throw Slots.typeError("Template.__new__ only accepts *args arguments");
        }
        return PyTemplate.merged(tail(args, kwNames));
    }

    /**
     * The ten rows {@code Interpolation} files for itself, in {@code __dict__} order.
     *
     * <p>The four state reads are members rather than getsets, and {@code __reduce__} keeps the one
     * sentence its {@code PyMethodDef} row carries. {@code __match_args__} comes last because a
     * pattern match reads the names in the order the value was constructed.
     */
    private static void interpolationTable(PyDict into) {
        PyType owner = PyType.INTERPOLATION;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::interpolationNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.method(
                "__reduce__",
                "__reduce__() -> (cls, state)",
                args -> ((PyInterpolation) args[0]).reduce(),
                METH_NOARGS);
        table.genericSubscript("Interpolations are generic over the types of their values");
        table.member("value", "Value", self -> ((PyInterpolation) self).value(), null);
        table.member("expression", "Expression", self -> ((PyInterpolation) self).expression(), null);
        table.member("conversion", "Conversion", self -> ((PyInterpolation) self).conversion(), null);
        table.member("format_spec", "Format specifier", self -> ((PyInterpolation) self).formatSpec(), null);
        table.value("__doc__", docValue(owner));
        table.value("__match_args__", PyTuple.of(
                PyStr.of("value"), PyStr.of("expression"), PyStr.of("conversion"),
                PyStr.of("format_spec")));
    }

    /** {@code interpolation_new}: the same gate, then the clinic's four-argument unpack. */
    private static PyObject interpolationNew(PyObject[] args, String[] kwNames, String qualified) {
        declaredClass(PyType.INTERPOLATION, args, kwNames);
        return PyInterpolation.creating(tail(args, kwNames), kwNames);
    }

    /** The cursor {@code iter(template)} answers with, which no Python code can construct. */
    private static void templateIterTable(PyDict into) {
        PyType owner = PyType.TEMPLATE_ITERATOR;
        Table table = new Table(owner, into);
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__next__", NEXT_DOC, args -> ((PyIterator) args[0]).stepped());
        table.value("__doc__", docValue(owner));
    }

    /** The token cursor {@code _tokenize} hands out; it steps until the ENDMARKER token. */
    private static void tokenizerIterTable(PyDict into) {
        PyType owner = PyType.TOKENIZER_ITER;
        Table table = new Table(owner, into);
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__next__", NEXT_DOC, args -> ((PyIterator) args[0]).stepped());
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code slice_new} over a {@code tp_new_wrapper}: the class gates, then the legacy unpack.
     *
     * <p>The swap that turns one argument into {@code slice(None, x, None)} belongs to the constructor, so
     * it runs here too — {@code slice.__new__(slice, 5)} is the very slice {@code slice(5)} is. The three
     * refusals after the gate are {@code PyArg_UnpackTuple}'s and {@code _PyArg_NoKeywords}'s, both naming
     * {@code slice} rather than the subtype that was handed over.
     */
    private static PyObject slicesNew(PyObject[] args, String[] kwNames, String qualified) {
        declaredClass(PyType.SLICE, args, kwNames);
        return Constructors.slicing(tail(args, kwNames), kwNames);
    }

    /**
     * The twenty-two rows {@code range} files for itself.
     *
     * <p>Three C lists and one dictionary entry, in the order {@code __dict__} shows them: the thirteen slot
     * wrappers behind {@code PyRange_Type}'s own {@code tp_repr}, {@code tp_hash}, {@code tp_richcompare},
     * {@code tp_iter} and {@code nb_bool}, and the four its two protocol tables are read through — {@code
     * sq_length} and {@code mp_length} being one {@code range_length} filed as one {@code __len__}, {@code
     * __getitem__} being {@code mp_subscript}'s {@code range_subscript} rather than {@code sq_item}'s
     * machine-word {@code range_item}, and {@code __contains__} being {@code sq_contains}. Then the four of
     * {@code range_methods} (Objects/rangeobject.c:766) and the three of {@code range_members} ({@code :774}),
     * and above all of them the {@code __new__} {@code tp_new_wrapper} installs. Eleven of the twenty-two are
     * names {@code object} does not file, which is why {@code dir(range)} counts thirty-five rather than
     * forty-six.
     *
     * <p>{@code __len__} and {@code __getitem__} are the two rows of the thirteen that disagree about width:
     * the length is read as a {@code Py_ssize_t} and so {@code len(range(2 ** 70))} overflows, while the
     * subscript is read as an index of any size and so {@code range(10)[2 ** 70]} is merely out of range. The
     * three fields are {@code Py_T_OBJECT_EX} offsets marked {@code Py_READONLY}, so a read hands back the
     * very parameter the range was built with — the same object twice for the same range — and a write is
     * the descriptor's own {@code readonly attribute}. The type's sentence is {@code tp_doc} whole, since
     * eight lines of arithmetic carry no argument table for the knife to cut.
     */
    private static void rangeTable(PyDict into) {
        PyType owner = PyType.RANGE;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::rangesNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(args[0].hash()));
        table.wrapper("__lt__", LT_DOC, rangeComparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, rangeComparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, rangeComparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, rangeComparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, rangeComparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, rangeComparing(CompareOp.GE));
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__bool__", TRUTH_DOC, args -> args[0].truth());
        table.wrapper("__len__", LEN_DOC, args -> args[0].length());
        table.wrapper("__getitem__", GETITEM_DOC, args -> args[0].getItem(args[1]));
        table.wrapper("__contains__", CONTAINS_DOC, args -> args[0].contains(args[1]));
        table.named("__reversed__", "__reduce__", "count", "index");
        table.member("start", null, self -> ((PyRange) self).start(), null);
        table.member("stop", null, self -> ((PyRange) self).stop(), null);
        table.member("step", null, self -> ((PyRange) self).step(), null);
        table.value("__doc__", docValue(owner));
    }

    /** {@code range_richcompare}: the two equalities answered, and the four orderings declined. */
    private static Method rangeComparing(CompareOp cmp) {
        return (args, kwNames, qualified) -> PyRange.compare(cmp, args[0], args[1]);
    }

    /**
     * {@code range_new} over a {@code tp_new_wrapper}: the class gates, then the constructor's own count.
     *
     * <p>The three refusals after the gate name {@code range} rather than the subtype handed over, and the
     * first of them is not {@code PyArg_UnpackTuple}'s but {@code range_new}'s own — {@code range()} says
     * {@code range expected at least 1 argument, got 0} in the words the C function writes, whether it was
     * reached as {@code range()} or as {@code range.__new__(range)}.
     */
    private static PyObject rangesNew(PyObject[] args, String[] kwNames, String qualified) {
        declaredClass(PyType.RANGE, args, kwNames);
        return Constructors.ranging(tail(args, kwNames), kwNames);
    }

    /**
     * The thirty-seven rows {@code code} files: the one its {@code tp_new} slot installs, eight copied out of
     * the slots it fills, seven from its method table, the twenty of its storage, and its sentence.
     *
     * <p>Three C lists, one generated table and one row no list writes. {@code add_operators} writes the
     * eight wrappers first, from {@code tp_repr}, {@code tp_hash} and the single {@code tp_richcompare} that
     * becomes six names; {@code code_methods} then files {@code __sizeof__}, the three cursors and {@code
     * dis}'s private {@code _varname_from_oparg}, with {@code replace} and its private twin beside them. The
     * rest of the split between the two C lists is the split between a field and a computation: the fourteen
     * of {@code code_members} are offsets the object already holds — six counts, three name runs, the file,
     * the two names and the line it opens on, and the two byte tables the format stores outright — while the
     * six of {@code code_getseters} are made by the read: {@code co_code} and {@code _co_code_adaptive} out
     * of the instruction array, {@code co_lnotab} out of the line runs, and the three name runs of the
     * localsplus block. Every one of the twenty reads through the value's own attribute slot, so the row and
     * the attribute answer one question the same way, and a name the format keeps is asked of the reader that
     * unmarshalled it.
     *
     * <p>The {@code __new__} at the head of the dictionary is written by no list at all: {@code
     * update_one_slot} installs {@code tp_new_wrapper} over a type's {@code tp_new} whenever the MRO finds
     * one, which is why {@code code.__new__} is a {@code builtin_function_or_method} bound to the type rather
     * than a method descriptor bound to a value, why its own sentence is the generic one about creating an
     * object rather than the eighteen fields, and why it is the first name of thirty-seven while the eight
     * wrappers copied out of slots follow it.
     *
     * <p>None of the thirty-seven can be written, and the three kinds say so in two sentences. A member is
     * {@code Py_READONLY} and complains {@code readonly attribute} of a write and of a delete alike, because
     * {@code member_set} is the slot both halves run; a getset whose {@code gd_set} is {@code NULL} still owns
     * the name — {@code PyDescr_IsData} asks the descriptor's own type for a writing slot and this kind always
     * has one — so it says {@code attribute 'X' of 'code' objects is not writable} for both halves, the same
     * pointer handed nothing; and a row with no writing half of its own, of either family above it, is refused
     * one level up by {@code _PyObject_GenericSetAttrWithDict}'s rule that a value with no dictionary to put
     * the name in calls the attribute read-only. Reached through the type rather than through one of its
     * values, all thirty-seven are refused a level further up still, by {@code type_setattro}'s rule that a
     * static type has no attributes to set — the one sentence for the {@code __new__} row as for every other
     * name, since a fresh creator would change what every code object in the process is built by.
     *
     * <p>The class's own sentence is {@code tp_doc} whole: four lines of eighteen fields, the most the clinic
     * ever welded here, and the reason a code object can be rebuilt by hand field by field. What {@code
     * code.__new__} answers with those eighteen is {@link CodeMembers#construct}, and the reason it is the
     * only row of these thirty-seven whose body lives outside this table is that a constructor has no
     * receiver to take a code format from — see the frame it asks instead.
     */
    private static void codeTable(PyDict into) {
        PyType owner = PyType.CODE;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::codeNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(args[0].hash()));
        table.wrapper("__lt__", LT_DOC, codeComparing(CompareOp.LT));
        table.wrapper("__le__", LE_DOC, codeComparing(CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, codeComparing(CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, codeComparing(CompareOp.NE));
        table.wrapper("__gt__", GT_DOC, codeComparing(CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, codeComparing(CompareOp.GE));
        table.named(
                "__sizeof__",
                "co_lines",
                "co_branches",
                "co_positions",
                "replace",
                "_varname_from_oparg",
                "__replace__");
        table.member("co_argcount", self -> self.getAttr("co_argcount"));
        table.member("co_posonlyargcount", self -> self.getAttr("co_posonlyargcount"));
        table.member("co_kwonlyargcount", self -> self.getAttr("co_kwonlyargcount"));
        table.member("co_stacksize", self -> self.getAttr("co_stacksize"));
        table.member("co_flags", self -> self.getAttr("co_flags"));
        table.member("co_nlocals", self -> self.getAttr("co_nlocals"));
        table.member("co_consts", self -> self.getAttr("co_consts"));
        table.member("co_names", self -> self.getAttr("co_names"));
        table.member("co_filename", self -> self.getAttr("co_filename"));
        table.member("co_name", self -> self.getAttr("co_name"));
        table.member("co_qualname", self -> self.getAttr("co_qualname"));
        table.member("co_firstlineno", self -> self.getAttr("co_firstlineno"));
        table.member("co_linetable", self -> self.getAttr("co_linetable"));
        table.member("co_exceptiontable", self -> self.getAttr("co_exceptiontable"));
        table.getset("co_lnotab", null, self -> self.getAttr("co_lnotab"), null);
        table.getset("_co_code_adaptive", null, self -> self.getAttr("_co_code_adaptive"), null);
        table.getset("co_varnames", null, self -> self.getAttr("co_varnames"), null);
        table.getset("co_cellvars", null, self -> self.getAttr("co_cellvars"), null);
        table.getset("co_freevars", null, self -> self.getAttr("co_freevars"), null);
        table.getset("co_code", null, self -> self.getAttr("co_code"), null);
        table.value("__doc__", docValue(owner));
    }

    /** {@code code_richcompare}: two answers, and only between two code objects. */
    private static Method codeComparing(CompareOp cmp) {
        return (args, kwNames, qualified) -> CodeMembers.compare(cmp, args[0], args[1]);
    }

    /**
     * {@code code_new} over a {@code tp_new_wrapper}: the class gates, then the eighteen fields.
     *
     * <p>The four refusals {@link #declaredClass} makes come before anything of {@code code_new}'s, and all
     * four name {@code code} rather than the class handed over: {@code code.__new__(int, …)} is told that
     * {@code int} is not a subtype of {@code code}, and {@code code.__new__(code)} — one argument, and the
     * wrapper has consumed it — is told that {@code code} expected at least sixteen. What is left after the
     * gates is the same eighteen the type itself takes when it is called, which is what makes {@code
     * CodeType(*fields)} and {@code CodeType.__new__(CodeType, *fields)} one answer.
     *
     * <p>The third gate can never be the one that refuses here, because nothing is a subtype of {@code code}:
     * the class leaves {@code Py_TPFLAGS_BASETYPE} unset, so {@code class Sub(code)} is refused before a
     * class is ever built, and no subclass exists whose creator the fourth gate could compare.
     */
    private static PyObject codeNew(PyObject[] args, String[] kwNames, String qualified) {
        declaredClass(PyType.CODE, args, kwNames);
        return CodeMembers.construct(tail(args, kwNames), kwNames);
    }

    /**
     * The three rows each of the three location cursors files for itself — and nothing beside them.
     *
     * <p>{@code _PyLineIterator}, {@code _PyPositionsIterator} ({@code Objects/codeobject.c:1421} and {@code
     * :1518}) and {@code _PyBranchesIterator} ({@code Python/instrumentation.c:3155}) are written the same
     * way: no {@code tp_methods}, no {@code tp_members}, no {@code tp_getset}, no {@code tp_doc} and no
     * {@code tp_new}. So the book is the two slot copies that {@code update_one_slot} makes from {@code
     * tp_iter} and {@code tp_iternext} — {@code PyObject_SelfIter} and the file's own step, the same pair the
     * other sixteen cursor books here copy — and the {@code __doc__} entry that a zero {@code tp_doc} leaves
     * as the value {@code None}. Two of the three names are not ones {@code object} files, which is why {@code
     * dir()} of one is twenty-six against {@code object}'s twenty-four rather than the twenty-eight a sequence
     * cursor reaches: those eight have a {@code PyMethodDef} table, and a walk over a code object's locations
     * has no estimate to give, no pickle to make and nothing to put back.
     *
     * <p>What the two slot rows answer is the cursor's own walk, so {@code it.__next__()} raises the end where
     * {@code FOR_ITER} would simply stop, and {@code type(it).__iter__(it)} hands back the cursor it was given
     * — the same identity {@code iter(it)} has. Reading the row from the other one of the two types that share
     * the name {@code line_iterator} is refused in a sentence that says that name twice, which is only
     * CPython's {@code check_self} comparing the type rather than the name; the runtime's two types are as
     * distinct as the reference's, so the sentence reads the same way here.
     */
    private static void locationCursorTable(PyType owner, PyDict into) {
        Table table = new Table(owner, into);
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__next__", NEXT_DOC, args -> ((PyIterator) args[0]).stepped());
        table.value("__doc__", docValue(owner));
    }

    /**
     * Whether {@code owner} is one of the six cursors the sequence types hand out.
     *
     * <p>Six of them over four C files: {@code listobject.c} writes the pair that walks a list, {@code
     * tupleobject.c}, {@code bytesobject.c} and {@code unicodeobject.c} one apiece, and the string file two
     * over the same struct, which {@code unicode_iter} chooses between by asking the string whether it is
     * ASCII. Every one of the six {@code tp_methods} lists is the same three {@code PyMethodDef} rows with
     * the same three sentences, so the bodies are six {@link Members} tables over one table shape.
     */
    private static boolean isSequenceCursor(PyType owner) {
        return owner == PyType.LIST_ITERATOR
                || owner == PyType.LIST_REVERSE_ITERATOR
                || owner == PyType.TUPLE_ITERATOR
                || owner == PyType.BYTES_ITERATOR
                || owner == PyType.BYTEARRAY_ITERATOR
                || owner == PyType.STR_ITERATOR
                || owner == PyType.STR_ASCII_ITERATOR;
    }

    /**
     * The six rows each of the eight cursors files for itself — the two a range hands out and the six the
     * sequences do.
     *
     * <p>Each is one dictionary written many times over: {@code rangeiter_methods} ({@code
     * Objects/rangeobject.c:910}) and {@code longrangeiter_methods} ({@code :1087}) are the same three rows
     * twice, and {@code listiter_methods}, {@code listreviter_methods}, {@code tupleiter_methods}, {@code
     * striter_methods} and {@code unicodeiter_methods} are those same three names and sentences five more
     * times, in the five C files that need a cursor. The {@code tp_iter} and {@code tp_iternext} beside them
     * are copied out as the same two slot wrappers, {@code PyObject_SelfIter} and the file's own step, which
     * is what makes {@code iter(it) is it} true for all eight.
     *
     * <p>Four of the six names are not ones {@code object} already files — {@code __reduce__} and
     * {@code __doc__} it does — which is why {@code dir()} of a cursor is twenty-eight against
     * {@code object}'s twenty-four. There is no {@code __new__} row: {@code tp_new} is null in all eight
     * types, so a cursor is refused before its arguments are read and {@code
     * object.__new__(list_iterator)} with it. Nor is there a sentence: {@code tp_doc} is zero in all eight,
     * which is what makes the {@code __doc__} entry the value {@code None} rather than a string, and the type
     * read its doc as {@code None} while {@code None.__doc__} says something else entirely. A value of any of
     * them has no dictionary either — {@code tp_dictoffset} is zero — so {@code vars(it)} is refused and
     * {@code it.__dict__} names the type.
     */
    private static void cursorTable(PyType owner, PyDict into) {
        Table table = new Table(owner, into);
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__next__", NEXT_DOC, args -> ((PyIterator) args[0]).stepped());
        table.named("__length_hint__", "__reduce__", "__setstate__");
        table.value("__doc__", docValue(owner));
    }

    /**
     * Whether {@code owner} is one of the seven cursors the two hash tables hand out.
     *
     * <p>Six of them walk a {@code dict} and are named for which of its three walks they are and which end
     * they start at; the seventh is one type for {@code set}, {@code frozenset} and the keys of a {@code
     * mappingproxy} alike. CPython writes the book for the six once — {@code dictiter_methods} ({@code
     * Objects/dictobject.c:5211}), filed by all six {@code tp_methods} slots — and again for the seventh,
     * {@code setiter_methods} ({@code Objects/setobject.c:895}), and the two are the same two rows.
     */
    private static boolean isHashTableCursor(PyType owner) {
        return owner == PyType.DICT_KEY_ITERATOR
                || owner == PyType.DICT_VALUE_ITERATOR
                || owner == PyType.DICT_ITEM_ITERATOR
                || owner == PyType.DICT_REVERSE_KEY_ITERATOR
                || owner == PyType.DICT_REVERSE_VALUE_ITERATOR
                || owner == PyType.DICT_REVERSE_ITEM_ITERATOR
                || owner == PyType.SET_ITERATOR;
    }

    /**
     * The five names each of the seven hash-table cursors files — three short of what a sequence cursor
     * files, because none of these seven can be put back.
     *
     * <p>{@code dictiter_methods} and {@code setiter_methods} are two {@code PyMethodDef} rows apiece, the
     * estimate and the pickle, and the two slot wrappers beside them are the same {@code PyObject_SelfIter}
     * and the file's own step, which is what makes {@code iter(it) is it} true for all seven. Three of the
     * five names are not ones {@code object} already files — {@code __reduce__} and {@code __doc__} it does
     * — so {@code dir()} of one of these is twenty-seven against {@code object}'s twenty-four and
     * twenty-eight for the sequence cursors, which file {@code __setstate__} as well.
     *
     * <p>{@code tp_new} is null in all seven, and so a cursor cannot be made from Python at all; {@code
     * tp_doc} is zero, which makes the tail entry the value {@code None}; and {@code tp_dictoffset} is zero,
     * so a cursor has no dictionary of its own.
     */
    private static void hashCursorTable(PyType owner, PyDict into) {
        Table table = new Table(owner, into);
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__next__", NEXT_DOC, args -> ((PyIterator) args[0]).stepped());
        table.named("__length_hint__", "__reduce__");
        table.value("__doc__", docValue(owner));
    }

    /**
     * The seven names {@code reversed} files — a sequence cursor's six, and the constructor above them.
     *
     * <p>One row longer than the six a sequence cursor files and two longer than the five a hash cursor
     * does, and the row above all of them is the difference: {@code enumobject.c} writes a {@code tp_new}
     * ({@code reversed_new}, {@code :380}) where the fifteen cursors that walk a source write a null
     * pointer, and the builtin {@code reversed} <em>is</em> the type — its {@code tp_vectorcall} is {@code
     * reversed_vectorcall} ({@code :424}), which is why {@code reversed(x)} and {@code reversed.__new__
     * (reversed, x)} refuse a bad call in the same words. {@code reversediter_methods} ({@code :538}) is the
     * three {@code method_descriptor} rows, and the two slot wrappers beside them are again {@code
     * PyObject_SelfIter} and the file's own step.
     *
     * <p>Four of the seven are names {@code object} does not already file — {@code __reduce__} and {@code
     * __doc__} it does — so {@code dir()} of the cursor is twenty-eight, the same four a sequence cursor
     * gains. The tail entry is a string rather than the {@code None} the fifteen walking cursors file,
     * because {@code tp_doc} is the constructor's own sentence, and a value reads the very same text through
     * it. {@code tp_dictoffset} is zero as it is for all twenty cursor books, so {@code vars()} of a cursor
     * is still refused.
     */
    private static void reversedTable(PyDict into) {
        PyType owner = PyType.REVERSED;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::reversedsNew);
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__next__", NEXT_DOC, args -> ((PyIterator) args[0]).stepped());
        table.named("__length_hint__", "__reduce__", "__setstate__");
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code reversed_new} over a {@code tp_new_wrapper}: the class gates, then the constructor's count.
     *
     * <p>The two refusals after the gate are the clinic table's, and they keep the order {@code
     * reversed_vectorcall} asks them in — the keywords first, since {@code sequence} is positional-only, and
     * the count after — so {@code reversed.__new__(reversed, [1], [2])} says exactly what {@code reversed([1],
     * [2])} says. What is left after the two is the sequence, and {@link Reversed#over} asks it its own
     * questions.
     */
    private static PyObject reversedsNew(PyObject[] args, String[] kwNames, String qualified) {
        declaredClass(PyType.REVERSED, args, kwNames);
        return Constructors.reversing(tail(args, kwNames), kwNames);
    }

    /**
     * The six names {@code enumerate} files — the two slot wrappers, the pickle and the sentence three of
     * its siblings share, the constructor all four share, and an alias row of its own.
     *
     * <p>{@code enum_methods} ({@code enumobject.c:307}) is two rows: the pickle and {@code
     * __class_getitem__}, the latter over {@code Py_GenericAlias} with {@code METH_O|METH_CLASS} — the same
     * shape {@code list}, {@code tuple}, {@code dict}, {@code set} and {@code frozenset} file theirs with.
     * {@code enumerate} is the only generic of the four: {@code zip}, {@code map} and {@code filter} file no
     * such row, so {@code enumerate[int]} builds an alias and {@code zip[int]} answers that a {@code zip} is
     * not subscriptable. {@code dir()} is twenty-seven: the two slots and {@code __class_getitem__} are the
     * three names {@code object} does not file — {@code __new__} and the pickle it files already, and the
     * sentence too, though not the same one.
     */
    private static void enumerateTable(PyDict into) {
        PyType owner = PyType.ENUMERATE;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::enumeratesNew);
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__next__", NEXT_DOC, args -> ((PyIterator) args[0]).stepped());
        table.named("__reduce__");
        table.genericSubscript("'enumerate' objects are generic over the type of their values");
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code enumerate_new}: the clinic table, where the vectorcall path is a count by hand.
     *
     * <p>The two refusals a wrong call brings back differ between the spellings because the two paths are
     * written separately in the C: {@code enumerate_vectorcall} ({@code :104}) counts its arguments itself and
     * says {@code enumerate() missing required argument 'iterable'}, while {@code enumerate.__new__} runs
     * {@code _PyArg_UnpackKeywords}, which names the position too. The class argument is dropped here and not
     * there, which is the only reason the two would ever disagree about a good call.
     */
    private static PyObject enumeratesNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.ENUMERATE, args, kwNames);
        return Enumerate.viaNew(kind, tail(args, kwNames), kwNames);
    }

    /**
     * The six names {@code zip} and {@code map} file, one of them the {@code strict} the cursor keeps.
     *
     * <p>{@code zip_methods} ({@code bltinmodule.c:3293}) and {@code map_methods} ({@code :1612}) are the
     * same two rows — the pickle and the restart — that the eight sequence cursors file, and not the rows the
     * seven hash cursors file, which have no restart at all. What the restart puts back is where the two
     * kinds differ: a sequence cursor keeps a position, and {@code reversed} keeps one, while here it is the
     * flag. {@code strict} is state that a pickle has to carry and the argument list of {@code zip(*sources)}
     * cannot, so {@code __reduce__} answers a third item when the flag is on and {@code __setstate__} reads it
     * back with {@code PyObject_IsTrue}. {@code dir()} is twenty-seven: the two slots and the restart are the
     * three names above {@code object}'s twenty-four, the constructor and the pickle being names {@code
     * object} files already.
     */
    private static void zipMapTable(PyType owner, PyDict into) {
        Table table = new Table(owner, into);
        Method creator = owner == PyType.ZIP ? TypeDict::zipsNew : TypeDict::mapsNew;
        table.raw("__new__", NEW_DOC, creator);
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__next__", NEXT_DOC, args -> ((PyIterator) args[0]).stepped());
        table.named("__reduce__", "__setstate__");
        table.value("__doc__", docValue(owner));
    }

    /** {@code zip_new}: the class gates, then the same {@code *} over the sources and the flag. */
    private static PyObject zipsNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.ZIP, args, kwNames);
        return BuiltinCursors.zipping(kind, tail(args, kwNames), kwNames);
    }

    /** {@code map_new}: the class gates, then the same {@code function} and one source at least. */
    private static PyObject mapsNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.MAP, args, kwNames);
        return BuiltinCursors.mapping(kind, tail(args, kwNames), kwNames);
    }

    /**
     * The five names {@code filter} files — one short of {@code zip} and {@code map}, and one short of
     * {@code enumerate} for a reason that is not the same.
     *
     * <p>{@code filter_methods} ({@code bltinmodule.c:629}) files the pickle alone, since the predicate and
     * the iterator in {@code filter(function, iterable)} are everything the cursor is made of: there is no
     * flag to carry. The type is still callable and the builtin is still the type, so {@code __new__} is
     * filed here even though {@code filter}'s {@code tp_new} ({@code filter_new}) is the one that refuses a
     * keyword argument before it looks at anything else. {@code dir()} is twenty-six, the shortest of the
     * four and the only one that gains just the two slot names.
     */
    private static void filterTable(PyDict into) {
        PyType owner = PyType.FILTER;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::filtersNew);
        table.wrapper("__iter__", ITER_DOC, args -> args[0].iterator());
        table.wrapper("__next__", NEXT_DOC, args -> ((PyIterator) args[0]).stepped());
        table.named("__reduce__");
        table.value("__doc__", docValue(owner));
    }

    /** {@code filter_new}: the class gates, then {@code PyArg_UnpackTuple} over exactly two. */
    private static PyObject filtersNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.FILTER, args, kwNames);
        return BuiltinCursors.filtering(kind, tail(args, kwNames), kwNames);
    }

    /**
     * {@code NoneType}'s own dictionary: the eleven names the singleton's type files.
     *
     * <p>Nine of them are the slot wrappers {@code type_new} copies out of {@code object} for a static type
     * that writes its own {@code tp_as_richcompare} — which is why {@code dir(type(None))} is the twenty-five
     * the reference answers and not the twenty-four a type with one row reaches. {@code __bool__} is the tenth
     * and the only one that is not inherited: {@code none_bool} answers for the value outright, and the row
     * cannot be reached the way the other nine are, because binding a wrapper to {@code None} by hand is the
     * same as binding it to nothing at all — {@code NoneType.__dict__['__bool__'].__get__(None)} complains
     * {@code __get__(None, None) is invalid}.
     *
     * <p>The order is the slots' own rather than the one a person would write: {@code __hash__}, then the six
     * of {@code tp_richcompare}, then {@code nb_bool}, then the sentence. {@code NotImplementedType} files the
     * same truth row in the same place in that order — directly after its {@code __repr__} — and reaches it
     * with six fewer names, because it files no comparison of its own.
     */
    private static void noneTypeTable(PyDict into) {
        PyType owner = PyType.NONE;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::noneNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__hash__", HASH_DOC, args -> PyInt.of(args[0].hash()));
        table.wrapper("__lt__", LT_DOC, (args, kw, q) -> identity(args, CompareOp.LT));
        table.wrapper("__le__", LE_DOC, (args, kw, q) -> identity(args, CompareOp.LE));
        table.wrapper("__eq__", EQ_DOC, (args, kw, q) -> identity(args, CompareOp.EQ));
        table.wrapper("__ne__", NE_DOC, TypeDict::objectNe);
        table.wrapper("__gt__", GT_DOC, (args, kw, q) -> identity(args, CompareOp.GT));
        table.wrapper("__ge__", GE_DOC, (args, kw, q) -> identity(args, CompareOp.GE));
        table.wrapper("__bool__", TRUTH_DOC, args -> PyBool.FALSE);
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code _IOBase}'s own dictionary: the twenty-five names the reference files less {@code __module__}.
     *
     * <p>The first three are slot wrappers, and the rest are the rows of the C method table plus the two
     * getsets. The order is the reference's — {@code vars(_io._IOBase)} reads it that way — and the three
     * wrappers are first because {@code type_new} files the slots before the methods.
     */
    private static void ioBaseTable(PyType owner, PyDict into) {
        Table table = new Table(owner, into);
        table.wrapper("__iter__", null, (args, kwNames, qualified) -> IoBases.iterate(args[0]));
        table.wrapper("__next__", null, (args, kwNames, qualified) -> IoBases.advance(args[0]));
        table.wrapper("__del__", null, (args, kwNames, qualified) -> IoBases.finalize(args[0]));
        table.named(
                "seek",
                "tell",
                "truncate",
                "flush",
                "close",
                "seekable",
                "readable",
                "writable",
                "_checkClosed",
                "_checkSeekable",
                "_checkReadable",
                "_checkWritable",
                "fileno",
                "isatty",
                "__enter__",
                "__exit__",
                "readline",
                "readlines",
                "writelines");
        table.getset("__dict__", null, IoBases::dictionary, null);
        table.getset("closed", "True if the file is closed", IoBases::closed, null);
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code _TextIOBase}'s own dictionary: four stubs and the three fields a bare value answers with
     * {@code None}, because only {@code TextIOWrapper} fills them.
     */
    private static void textIOBaseTable(PyType owner, PyDict into) {
        Table table = new Table(owner, into);
        table.named("detach", "read", "readline", "write");
        table.getset(
                "encoding",
                "Encoding of the text stream.\n\nSubclasses should override.",
                IoBases::absentField,
                null);
        table.getset(
                "newlines",
                "Line endings translated so far.\n\nOnly line endings translated during reading are"
                        + " considered.\n\nSubclasses should override.",
                IoBases::absentField,
                null);
        table.getset(
                "errors",
                "The error setting of the decoder or encoder.\n\nSubclasses should override.",
                IoBases::absentField,
                null);
        table.value("__doc__", docValue(owner));
    }

    /** {@code _RawIOBase}'s own dictionary: two stubs that refuse with {@code NotImplementedError}. */
    private static void rawIOBaseTable(PyType owner, PyDict into) {
        Table table = new Table(owner, into);
        table.named("read", "readall", "readinto", "write");
        table.value("__doc__", docValue(owner));
    }

    /** {@code _BufferedIOBase}'s own dictionary: six stubs, the two {@code readinto} forms included. */
    private static void bufferedIOBaseTable(PyType owner, PyDict into) {
        Table table = new Table(owner, into);
        table.named("detach", "read", "read1", "readinto", "readinto1", "write");
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code _io.TextIOWrapper}'s own dictionary: the thirty names the reference files less
     * {@code __module__}.
     *
     * <p>Three wrappers, nineteen methods, four members and six getsets, in the order
     * {@code vars(_io.TextIOWrapper)} reads them. The wrappers are the three slots {@code type_new}
     * gives a type that writes {@code tp_repr}, {@code tp_iternext} and {@code tp_init}; the members are
     * the four fields {@code PyMemberDef} declares, of which {@code encoding}, {@code line_buffering} and
     * {@code write_through} are read-only while {@code _finalizing} takes a bool and nothing else; and the
     * getsets are the six rows of {@code textio_getsetlist}, of which only {@code _CHUNK_SIZE} writes.
     *
     * <p>Every read and write goes back through {@link PyStream}'s own answers, so a name read through
     * the descriptor and the same name read through the instance cannot disagree. What is not here is
     * {@code __module__}, which no type of this runtime files.
     */
    private static void textIOWrapperTable(PyType owner, PyDict into) {
        Table table = new Table(owner, into);
        table.wrapper("__repr__", WRAPPER_REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper(
                "__next__",
                WRAPPER_NEXT_DOC,
                (args, kwNames, qualified) -> IoBases.advance(args[0]));
        table.wrapper("__init__", WRAPPER_INIT_DOC, TypeDict::initializeTextStream);
        table.named(
                "detach",
                "reconfigure",
                "write",
                "read",
                "readline",
                "flush",
                "close",
                "fileno",
                "seekable",
                "readable",
                "writable",
                "isatty",
                "seek",
                "tell",
                "truncate",
                "__getstate__");
        table.member("encoding", null, self -> Slots.getAttr(self, "encoding"), null);
        table.member("line_buffering", null, self -> Slots.getAttr(self, "line_buffering"), null);
        table.member("write_through", null, self -> Slots.getAttr(self, "write_through"), null);
        table.member(
                "_finalizing",
                null,
                self -> Slots.getAttr(self, "_finalizing"),
                (self, value) -> {
                    if (value == null) {
                        throw Slots.typeError("can't delete numeric/char attribute");
                    }
                    ((PyStream) self).setAttr("_finalizing", value);
                });
        table.getset("name", null, self -> Slots.getAttr(self, "name"), null);
        table.getset("closed", null, self -> Slots.getAttr(self, "closed"), null);
        table.getset("newlines", null, self -> Slots.getAttr(self, "newlines"), null);
        table.getset("errors", null, self -> Slots.getAttr(self, "errors"), null);
        table.getset(
                "_CHUNK_SIZE",
                null,
                self -> Slots.getAttr(self, "_CHUNK_SIZE"),
                (self, value) -> {
                    if (value == null) {
                        ((PyStream) self).delAttr("_CHUNK_SIZE");
                    } else {
                        ((PyStream) self).setAttr("_CHUNK_SIZE", value);
                    }
                });
        // The getter must reach the field through the stream's own switch: `Slots.getAttr` would look
        // the descriptor up again and hand the same lambda back, which is an unbounded recursion
        // rather than the buffer.
        table.getset("buffer", null, self -> ((PyStream) self).getAttr("buffer"), null);
        table.value("__doc__", docValue(owner));
    }

    /**
     * {@code TextIOWrapper.__init__}: the argument table {@code textio.c} files, as an already-built
     * stream meets it.
     *
     * <p>The reference checks and replaces every field in one impl, so the call is handed whole to
     * {@link PyStream#reinitialize}: a second {@code __init__} swaps the buffer and rebuilds the codec
     * rather than being a no-op, and a call that fails part-way leaves the stream uninitialized until
     * another call succeeds.
     */
    private static PyObject initializeTextStream(PyObject[] args, String[] kwNames, String qualified) {
        return ((PyStream) args[0]).reinitialize(Arrays.copyOfRange(args, 1, args.length), kwNames);
    }

    /** {@code none_new}: the class gates, and then nothing at all is asked of the arguments. */
    private static PyObject noneNew(PyObject[] args, String[] kwNames, String qualified) {
        declaredClass(PyType.NONE, args, kwNames);
        return Constructors.instantiate(
                PyType.NONE, tail(args, kwNames), PyBoundMethod.keywordTuple(kwNames));
    }

    /**
     * {@code NotImplementedType}'s five names, and the tenth {@code __bool__} of the family.
     *
     * <p>Here the truth row does not answer: {@code notimplemented_bool} raises {@code TypeError} with the
     * sentence every boolean read of the singleton reaches, so the row and {@code bool(NotImplemented)} are
     * the same complaint in the same words. {@code __reduce__} is a {@code PyMethodDef} and says nothing —
     * a null sentence, which is the table alone as the read hands it out.
     */
    private static void notImplementedTable(PyDict into) {
        PyType owner = PyType.NOTIMP;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::notImplementedNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.wrapper("__bool__", TRUTH_DOC, args -> notImplementedTruth());
        table.method("__reduce__", "__reduce__($self, /)\n--\n\n", args -> PyStr.of("NotImplemented"));
        table.value("__doc__", docValue(owner));
    }

    /** {@code notimplemented_new}: the class gates, then the one value again. */
    private static PyObject notImplementedNew(
            PyObject[] args, String[] kwNames, String qualified) {
        declaredClass(PyType.NOTIMP, args, kwNames);
        return Constructors.instantiate(
                PyType.NOTIMP, tail(args, kwNames), PyBoundMethod.keywordTuple(kwNames));
    }

    /**
     * {@code ellipsis}'s four names — the one book of the three that files no {@code __bool__} at all.
     *
     * <p>{@code Ellipsis} is true the way every object without a truth slot is, which is why the reference's
     * {@code dir(type(Ellipsis))} is the plain twenty-four and the two rows this one adds over {@code
     * ellipsis.__new__} and {@code __doc__} are a {@code __reduce__} and a {@code __repr__} of its own.
     */
    private static void ellipsisTable(PyDict into) {
        PyType owner = PyType.ELLIPSIS;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::ellipsisNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        table.method("__reduce__", "__reduce__($self, /)\n--\n\n", args -> PyStr.of("Ellipsis"));
        table.value("__doc__", docValue(owner));
    }

    /** {@code ellipsis_new}: the class gates, then the one value again. */
    private static PyObject ellipsisNew(PyObject[] args, String[] kwNames, String qualified) {
        declaredClass(PyType.ELLIPSIS, args, kwNames);
        return Constructors.instantiate(
                PyType.ELLIPSIS, tail(args, kwNames), PyBoundMethod.keywordTuple(kwNames));
    }

    /** The one complaint the three boolean reads of {@code NotImplemented} all make. */
    private static PyObject notImplementedTruth() {
        throw Slots.typeError("NotImplemented should not be used in a boolean context");
    }

    /**
     * {@code super}'s nine names: five slots, three fields and one sentence that is all recipe.
     *
     * <p>Four of the five are {@code add_operators}' slot wrappers — {@code tp_repr}, {@code tp_getattro},
     * {@code tp_descr_get} and {@code tp_init} — and the fifth, {@code super_new}, is a {@code
     * PyMethodDef} filed as a plain static, so it is the one row of the book that binds to nothing:
     * {@code super(int, 3).__new__} is the row itself, and {@code super.__new__ is super.__new__} holds.
     * The three fields are {@code PyMemberDef}s marked read-only, and the sentence is the type's own.
     *
     * <p>Only four names stand above the twenty-four of {@code object} — the three fields and {@code
     * __get__}, which {@code super} is the one non-descriptor type to file — and the order the dictionary
     * keeps is the struct's declaration order rather than the order a person would write: all five slots
     * first, and {@code __self__} before {@code __self_class__} although {@code supercheck} works out the
     * second from the first.
     *
     * <p>{@code super_getattro} reads its own type's book only after the walk has passed, so a proxy that
     * was given a value answers {@code object} before it answers any of these five rows: {@code super(3)
     * .__doc__} is the base class's sentence of a hundred and seventy-three characters, and {@code
     * super(int).__doc__} the four hundred and seventy-one of {@code super} itself.
     */
    private static void superTable(PyDict into) {
        PyType owner = PyType.SUPER;
        Table table = new Table(owner, into);
        table.raw("__new__", NEW_DOC, TypeDict::superNew);
        table.wrapper("__repr__", REPR_DOC, args -> PyStr.of(args[0].repr()));
        // `wrap_getattro` is the same wrapper for every type that files the name: it asks the receiver's
        // own `tp_getattro`, which for a proxy is `super_getattro` and so runs the walk before the book.
        table.wrapper("__getattribute__", GETATTR_DOC, TypeDict::objectGetAttribute);
        table.wrapper("__get__", DESCR_GET_DOC, TypeDict::descrRead);
        table.wrapper("__init__", INIT_DOC, TypeDict::superInit);
        table.member("__thisclass__", SUPER_CLASS_DOC, self -> asProxy(self).reportedClass(), null);
        table.member("__self__", SUPER_SELF_DOC, self -> asProxy(self).reportedValue(), null);
        table.member("__self_class__", SUPER_ORDER_DOC, self -> asProxy(self).reportedOrder(), null);
        table.value("__doc__", docValue(owner));
    }

    /** The proxy a member of this book was asked of, which {@code descr_check} has already vouched for. */
    private static PySuper asProxy(PyObject self) {
        if (self instanceof PySuper proxy) {
            return proxy;
        }
        throw Slots.attributeError("readonly attribute");
    }

    /**
     * {@code super_new}: a proxy with nothing in it, whatever the call went on to hand over.
     *
     * <p>{@code declaredClass} runs the two gates CPython runs before it allocates — a class, and that class
     * below {@code super} — and then the rest of the arguments simply drop, because this creator fills no
     * field. {@code super.__new__(super, int, 3)} therefore prints {@code NULL} twice exactly as {@code
     * super.__new__(super)} does, and the only route to a proxy with a value is the initializer or the call
     * that reaches it. That call asks the frame on the way in, which is {@link Constructors}'s business
     * and not this row's: {@code super.__new__()} is refused for want of a class, not for want of a frame.
     */
    private static PyObject superNew(PyObject[] args, String[] kwNames, String qualified) {
        declaredClass(PyType.SUPER, args, kwNames);
        return PySuper.empty();
    }

    /**
     * {@code super_init}: the receiver filled again in place, past three gates in CPython's own order.
     *
     * <p>Both this row and {@link PySuper#fromFrame()} refuse the empty call with {@code RuntimeError:
     * super(): no arguments}, and the frame is asked even when the proxy already holds a value — so {@code
     * p.__init__()} inside a method moves the walk to the class that body's own {@code __class__} cell
     * names, whichever class {@code p} was built with.
     *
     * <p>The two refusals this row shares with the constructor differ by how each of them counts. {@code
     * super(int, 3, 4)} says {@code expected at most 2 arguments, got 3} because {@code type.__call__}
     * reaches {@code _PyArg_CheckPositional}, while the row itself unpacks with {@code PyArg_UnpackTuple}
     * and says {@code takes at most 2 arguments (3 given)}; and the first argument that is not a class is
     * refused as {@code must be type} here where the constructor, checking it in {@code super_new}, has
     * room for the article. What is the same in both is {@code supercheck}'s sentence about the second.
     *
     * <p>One argument is the spelling that loses the value: {@code super_init} hands {@code None} for the
     * second slot whenever the call gave nothing, so {@code p.__init__(Base)} leaves the proxy as valueless
     * as {@code super(Base)} and only the starting class survives. A refused call changes nothing at all,
     * because the three fields are assigned only once {@code supercheck} has answered.
     */
    private static PyObject superInit(PyObject[] args, String[] kwNames, String qualified) {
        PySuper proxy = asProxy(args[0]);
        PyObject[] given = tail(args, kwNames);
        if (hasKeywords(kwNames)) {
            throw Slots.typeError("super() takes no keyword arguments");
        }
        if (given.length > 2) {
            throw Slots.typeError("super() takes at most 2 arguments (%d given)", given.length);
        }
        if (given.length == 0) {
            proxy.refill(PySuper.fromFrame());
        } else if (given.length == 1) {
            proxy.refill(PySuper.withoutValue(initType(given[0])));
        } else {
            proxy.refill(PySuper.of(initType(given[0]), given[1]));
        }
        return PyNone.INSTANCE;
    }

    /** {@code super_init_impl}'s first gate, which names the article {@code super_new}'s version adds. */
    private static PyType initType(PyObject type) {
        if (type instanceof PyType kind) {
            return kind;
        }
        throw Slots.typeError("super() argument 1 must be type, not %s", type.getType().name());
    }

    /** {@code long_repr}: the digits of the value, which a bool is asked for as the integer it stands for. */
    private static PyObject integerRepr(PyObject[] args) {
        return PyStr.of(Numbers.asInteger(args[0]).toString());
    }

    /**
     * {@code float.__repr__(x)}: the double's text, not the receiver's own {@code __repr__}.
     *
     * <p>{@code float_repr} formats the value, so a class written under {@code float} that overrides
     * {@code __repr__} still gets the plain number from the unbound base method — which is what
     * {@code json.encoder._floatstr}'s {@code float.__repr__(o)} relies on for a {@code float} enum.
     */
    private static PyObject floatRepr(PyObject[] args) {
        if (!(args[0] instanceof PyFloat value)) {
            throw Slots.typeError(
                    "descriptor '__repr__' requires a 'float' object but received a '%s'",
                    args[0].getType().filedName());
        }
        return PyStr.of(PyFloat.format(value.getValue()));
    }

    /**
     * {@code long_new} over a {@code tp_new_wrapper}: the class gates, then clinic's own argument table.
     *
     * <p>The arguments after the class reach the constructor rather than the vectorcall fast path, which is
     * what makes the two spellings of an over-long call disagree: {@code int(2, 3, 4)} says {@code int
     * expected at most 2 arguments, got 3} and {@code int.__new__(int, 2, 3, 4)} says {@code int() takes at
     * most 2 arguments (3 given)}.
     */
    private static PyObject intsNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.INT, args, kwNames);
        PyInt made = (PyInt) Constructors.parsedInteger(tail(args, kwNames), kwNames);
        return kind == PyType.INT ? made : new PyIntSubclass(made.getValue(), kind);
    }

    /**
     * {@code bool_new}: keywords, then count, then the truth of whatever was left.
     *
     * <p>Both refusals name {@code bool} rather than the class handed over, and neither of them is about the
     * value: {@code bool.__new__(bool, [])} is {@code False} because {@code PyObject_IsTrue} says so, and
     * the answer is always one of the two singletons, so {@code bool.__new__(bool, 1) is True} holds however
     * the number was written. A call that gave nothing asks the truth of {@code bool_new}'s own default,
     * which is {@code Py_False} — the same answer {@code bool()} gives, and not the truth of the class.
     */
    private static PyObject boolsNew(PyObject[] args, String[] kwNames, String qualified) {
        declaredClass(PyType.BOOL, args, kwNames);
        if (hasKeywords(kwNames)) {
            throw Slots.typeError("bool() takes no keyword arguments");
        }
        int given = Arguments.positional(args, kwNames) - 1;
        if (given > 1) {
            throw Slots.typeError("bool expected at most 1 argument, got %d", given);
        }
        return PyBool.of(given > 0 && Slots.truth(args[1]));
    }

    /** {@code long_richcompare}: the gate is {@code CHECK_BINOP}, so a float pair is declined. */
    private static Method integerComparing(CompareOp cmp) {
        return (args, kwNames, qualified) -> Numeric.integerCompare(cmp, args[0], args[1]);
    }

    /** {@code long_<em>op</em>}: the two-operand slot of the receiver, decline included. */
    private static Method integerOperating(BinaryOp op) {
        return (args, kwNames, qualified) -> Numeric.integerSlot(op, args[0], args[1]);
    }

    /** {@code RBINSLOT}'s swap: the same C function with the operands the other way round. */
    private static Method reflectedIntegerOperating(BinaryOp op) {
        return (args, kwNames, qualified) -> Numeric.integerSlot(op, args[1], args[0]);
    }

    /** {@code long_divmod}: the pair, which no {@link BinaryOp} computes. */
    private static PyObject dividing(PyObject[] args, String[] kwNames, String qualified) {
        return Numeric.integerDivmod(args[0], args[1]);
    }

    private static PyObject reflectedDividing(PyObject[] args, String[] kwNames, String qualified) {
        return Numeric.integerDivmod(args[1], args[0]);
    }

    /**
     * {@code long_pow}: the one wrapper handed a third argument, which may be {@code None}.
     *
     * <p>{@code wrap_ternaryfunc} reads it out of a one-or-two-long argument list and defaults it to {@code
     * Py_None}, which is why {@code int.__pow__(2, 3)} and {@code int.__pow__(2, 3, None)} answer the same
     * eight and why the count this wrapper refuses is stated as a range: {@code expected 1 or 2 arguments,
     * got 0}.
     */
    private static PyObject raising(PyObject[] args, String[] kwNames, String qualified) {
        return Builtins.integerPower(args[0], args[1], modulus(args));
    }

    private static PyObject reflectedRaising(PyObject[] args, String[] kwNames, String qualified) {
        return Builtins.integerPower(args[1], args[0], modulus(args));
    }

    /** The third argument of a power slot, which {@code wrap_ternaryfunc} leaves as {@code None}. */
    private static PyObject modulus(PyObject[] args) {
        return args.length > 2 ? args[2] : PyNone.INSTANCE;
    }

    /** {@code bool_and} and its two siblings: a bool out of two bools, {@code long}'s slot out of any other. */
    private static Method boolBit(BinaryOp op) {
        return (args, kwNames, qualified) -> bitwiseOfTruth(op, args[0], args[1]);
    }

    private static Method reflectedBoolBit(BinaryOp op) {
        return (args, kwNames, qualified) -> bitwiseOfTruth(op, args[1], args[0]);
    }

    /**
     * The bitwise slot of {@code boolobject.c}, which is written twice over.
     *
     * <p>The pair of tests is what a reader would expect and the fall-through is not: a bool asked of a
     * float declines, because {@code long_and} has nothing to read, but a bool asked of a number answers
     * with an {@code int} — {@code True & 2} is {@code 0} and not {@code False} — so the only calls that
     * keep the answer a truth value are the ones where both sides already are one.
     */
    private static PyObject bitwiseOfTruth(BinaryOp op, PyObject left, PyObject right) {
        if (left instanceof PyBool first && right instanceof PyBool second) {
            return PyBool.of(
                    switch (op) {
                        case AND -> first.getValue() && second.getValue();
                        case OR -> first.getValue() || second.getValue();
                        default -> first.getValue() != second.getValue();
                    });
        }
        return Numeric.integerSlot(op, left, right);
    }

    /**
     * {@code set_new}: the class is checked and the rest of the call is thrown away.
     *
     * <p>{@code set_new} hands {@code make_new_set} a null iterable whatever it was given, so {@code
     * set.__new__(set, 'ab')} is an empty set where {@code set('ab')} is two characters, and {@code
     * set.__new__(set, x=1)} answers without so much as refusing the keyword. It is the only constructor in
     * this family that ignores an argument outright: {@code list_new} and {@code dict_new} still read one to
     * size the value, and {@code frozenset_new} parses it because a frozen value has to be full before it
     * can be hashed.
     */
    private static PyObject setsNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.SET, args, kwNames);
        return kind == PyType.SET ? PySet.empty() : new PySetSubclass(new LinkedHashSet<>(), kind);
    }

    /**
     * {@code frozenset_new}: one argument, no keywords, and the argument read by the value being made.
     *
     * <p>The two refusals come in CPython's order and name different things. Keywords are refused for the
     * class whose dictionary holds the slot — and only for a class that does not bring its own {@code
     * tp_init}, which is what lets a subclass of {@code frozenset} have an initializer of its own — while
     * the count is unpacked against {@code type->tp_name}, the class that was handed over. What is left is
     * {@code make_new_frozenset}, whose one extra rule is that a frozenset handed to its own type comes back
     * as itself.
     */
    private static PyObject frozenSetsNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.FROZENSET, args, kwNames);
        return frozenSetOfType(kind, tail(args, kwNames), kwNames);
    }

    /**
     * {@code make_new_frozenset} for the class being made: the argument becomes the contents, and a class
     * under {@code frozenset} keeps them in a value of that class. The count complaint names the receiver
     * — {@code FS expected at most 1 argument, got 2} — which is {@code type->tp_name}, not the built-in.
     */
    static PyObject frozenSetOfType(PyType kind, PyObject[] args, String[] kwNames) {
        // A class that brings its own `__init__` has a `tp_init` of its own, which is CPython's test
        // for skipping the keyword refusal; a class that only inherits `object.__init__` does not.
        if (Specials.lookUp(kind, "__init__") == null) {
            Arguments.noKeywords("frozenset()", kwNames);
        }
        Arguments.atMost(kind.name(), args, kwNames, 1);
        PySet made = PyFrozenSet.collected(args.length == 0 ? null : args[0]);
        return kind == PyType.FROZENSET
                ? made
                : new PyFrozenSetSubclass(new LinkedHashSet<>(made.getItems()), kind);
    }

    /**
     * {@code set_init}: emptied first, then filled, in that order.
     *
     * <p>Both refusals come before anything is touched — the keyword one names the class the slot was
     * written for and the count one the receiver's own type, because {@code PyArg_UnpackTuple} is handed
     * {@code Py_TYPE(self)->tp_name}. After them the values already in the set go, which is what makes
     * {@code s.__init__(s)} an empty set where {@code s.union(s)} holds everything it started with, and
     * {@code s.__init__(5)} a refusal that still leaves an empty set behind. {@code frozenset} files no such
     * name: its {@code tp_init} is null, so {@code f.__init__([1])} is {@code object}'s answer of {@code
     * None} and a frozenset that keeps whatever it had.
     */
    private static PyObject setInit(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.noKeywords("set()", kwNames);
        PyObject[] rest = tail(args, kwNames);
        Arguments.atMost(args[0].getType().name(), rest, kwNames, 1);
        ((PySet) args[0]).initialized(rest.length == 0 ? null : rest[0]);
        return PyNone.INSTANCE;
    }

    /**
     * {@code nb_subtract} and its three siblings, filed as the slots the number protocol copies.
     *
     * <p>A set's operators are the only ones here to arrive through {@code tp_as_number}, and they gate on
     * their operand the way {@code set_sub} does: {@code s - [1]} is a decline, not an iterable error, so
     * the operator goes on to try the list's own {@code __rsub__} and reports the pair it could not make
     * work. {@code s.union([1])} takes the same list without complaint, and that is the whole difference
     * between the method and the slot.
     */
    private static Method operating(BinaryOp op) {
        return (args, kwNames, qualified) -> args[0].binaryOp(op, args[1]);
    }

    /** {@code RBINSLOT} over the same four C functions, with the operands the other way round. */
    private static Method reflectedOperating(BinaryOp op) {
        return (args, kwNames, qualified) -> args[1].binaryOp(op, args[0]);
    }

    /** {@code nb_inplace_*}: the receiver changed and handed back, which is what {@code s -= t} binds. */
    private static Method operatingInPlace(BinaryOp op) {
        return (args, kwNames, qualified) -> args[0].inplaceOp(op, args[1]);
    }

    /**
     * {@code dict_init}: the one argument the constructor takes, merged into a dictionary that already
     * exists.
     *
     * <p>Not a clear-then-fill: {@code dict_update_common} merges over the receiver, which is why {@code
     * d.__init__()} leaves {@code d} exactly as it was and {@code d.__init__(d)} is a no-op rather than an
     * accident. The complaint about a second positional argument names the class rather than the method,
     * because {@code dict_init} passes {@code "dict"} as the name {@code _PyArg_CheckPositional} writes.
     */
    private static PyObject dictInit(PyObject[] args, String[] kwNames, String qualified) {
        PyDict.bodyOf(args[0]).mergeFrom(tail(args, kwNames), kwNames, "dict");
        return PyNone.INSTANCE;
    }

    /**
     * {@code dict_new}: the class is checked and nothing else is read.
     *
     * <p>{@code dict.__new__(dict, 'ab')} is an empty dict where {@code dict('ab')} is a {@code
     * TypeError}, because the constructor also runs {@code dict_init} over the argument and the slot does
     * not — the same difference {@code list} files, and the same one {@code int} and {@code str} do not,
     * since those two need their argument just to know how big to make the value. A class written under
     * {@code dict} gets a value of that class, as CPython's {@code dict_new} allocates the subtype it was
     * handed.
     */
    private static PyObject dictsNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.DICT, args, kwNames);
        return kind == PyType.DICT ? PyDict.empty() : new PyDictInstance(kind);
    }

    /**
     * {@code dict.__setitem__}: the entries themselves, past any {@code __setitem__} the class wrote.
     *
     * <p>{@code collections.OrderedDict.__setitem__} keeps {@code dict.__setitem__} as a default argument
     * and calls it to put the pair in the base mapping. Taking the ordinary slot would walk back into the
     * override and never reach the storage, so the entries are written directly — which is what CPython's
     * {@code dict_setitem} does by not going through {@code tp_setattro}'s override at all.
     */
    private static PyObject dictSetItem(PyObject[] args) {
        PyDict body = PyDict.bodyOf(args[0]);
        return body == null ? args[0].setItem(args[1], args[2]) : body.setItem(args[1], args[2]);
    }

    /** {@code dict.__delitem__}: the same bypass {@link #dictSetItem} takes, for a removal. */
    private static PyObject dictDelItem(PyObject[] args) {
        PyDict body = PyDict.bodyOf(args[0]);
        return body == null ? args[0].delItem(args[1]) : body.delItem(args[1]);
    }

    /**
     * {@code nb_or}, {@code nb_inplace_or} and the {@code RBINSLOT} beside them.
     *
     * <p>PEP 584 gave a mapping three of the four, and the reflected one is the odd pair: {@code
     * d.__ror__(e)} is CPython handing {@code nb_or} its two operands the other way round, so the answer
     * starts from {@code e}, keeps {@code e}'s order, and lets the entries of {@code d} override — the order
     * the two dictionaries were asked, not the order they were written.
     */
    private static PyObject merged(PyObject[] args) {
        return args[0].binaryOp(BinaryOp.OR, args[1]);
    }

    private static PyObject reflectedMerge(PyObject[] args) {
        return args[1].binaryOp(BinaryOp.OR, args[0]);
    }

    /** {@code nb_inplace_or}: the receiver, merged into, and handed back as the same dictionary. */
    private static PyObject mergedInPlace(PyObject[] args) {
        return args[0].inplaceOp(BinaryOp.OR, args[1]);
    }

    /**
     * {@code list(iterable)} as a slot wrapper: the same one argument the constructor takes, read as the slot
     * takes it.
     *
     * <p>{@code list___init___impl} parses the argument, empties the receiver and then extends it, so the
     * iterable is read <em>after</em> anything was thrown away — which is why {@code l.__init__(l)} is an
     * empty list where {@code l.extend(l)} doubles one, and why {@code l.__init__(5)} refuses and still
     * leaves an empty list behind. The two refusals come first, so a wrong count changes nothing.
     */
    private static PyObject listInit(PyObject[] args, String[] kwNames, String qualified) {
        PyList.bodyOf(args[0]).initialized(Constructors.listed(tail(args, kwNames), kwNames));
        return PyNone.INSTANCE;
    }

    /**
     * {@code list.__new__}: the class is checked and the rest of the call is thrown away.
     *
     * <p>{@code list_new} reads one argument, and only to work out how much to allocate — so {@code
     * list.__new__(list, 'ab')} is an empty list where {@code list('ab')} is {@code ['a', 'b']}, the
     * difference being that the constructor also runs {@code __init__} and the slot does not.
     */
    private static PyObject listsNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.LIST, args, kwNames);
        return kind == PyType.LIST ? PyList.empty() : new PyListInstance(kind);
    }

    /**
     * {@code deque.__new__}: the class is checked and the arguments are dropped.
     *
     * <p>{@code deque_new} allocates the blocks and leaves both arguments to {@code deque.__init__}, so
     * {@code deque.__new__(deque, 'ab', 3)} is an empty, unbounded deque — the constructor is the pair,
     * and the slot alone is only the allocation.
     */
    private static PyObject dequesNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.DEQUE, args, kwNames);
        return kind == PyType.DEQUE ? new PyDeque() : new PyDequeSubclass(kind, -1);
    }

    /**
     * {@code SimpleQueue.__new__}: allocate only, and take no arguments beyond the class.
     *
     * <p>{@code simplequeue_new} is clinic-parsed with one positional-only parameter, so the refusals
     * are the constructor's: extra positionals say {@code SimpleQueue() takes no positional
     * arguments}, and any keyword says {@code takes no keyword arguments}.
     */
    private static PyObject simpleQueueNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.SIMPLE_QUEUE, args, kwNames);
        String[] names = kwNames == null ? new String[0] : kwNames;
        if (Arguments.positional(args, names) > 1) {
            throw Slots.typeError("SimpleQueue() takes no positional arguments");
        }
        if (names.length > 0) {
            throw Slots.typeError("SimpleQueue() takes no keyword arguments");
        }
        return new PySimpleQueue(kind);
    }

    /**
     * {@code bytearray.__init__}: the constructor's filling, run over a value that already exists.
     *
     * <p>{@code bytearray_new} allocates an empty run and leaves the arguments to this slot, so the only
     * work here is {@link Constructors#fillByteArray}, which clears first and then reads the source in the
     * constructor's own order.
     */
    private static PyObject bytearrayInit(PyObject[] args, String[] kwNames, String qualified) {
        Constructors.fillByteArray((PyByteArray) args[0], tail(args, kwNames), kwNames);
        return PyNone.INSTANCE;
    }

    /**
     * {@code bytearray.__new__}: the class is checked and the arguments are dropped.
     *
     * <p>{@code bytearray.__new__(bytearray, b'ab')} is an empty run, exactly as
     * {@code list.__new__(list, 'ab')} is an empty list: the constructor is {@code __new__} plus
     * {@code __init__}, and the slot alone is only the first half.
     */
    private static PyObject bytearraysNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.BYTEARRAY, args, kwNames);
        return kind == PyType.BYTEARRAY ? PyByteArray.empty() : new PyByteArraySubclass(kind);
    }

    /** {@code array.__new__(cls, typecode[, initializer])}: {@code array_new} consumes both. */
    private static PyObject arraysNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.ARRAY, args, kwNames);
        // array_new reads the positional prefix only; a keyword is the class's __init__ to interpret,
        // so `Sub('b', newarg=1)` builds an empty array rather than iterating over 1.
        int given = Arguments.positional(args, kwNames);
        PyObject[] positional = Arrays.copyOfRange(args, 1, given);
        return PyArray.subclass(kind, positional, kwNames);
    }

    /**
     * {@code array.__reduce_ex__(protocol)}: what a pickle writes.
     *
     * <p>Before protocol three the state is the list of items, which any 3.x can rebuild; from protocol
     * three on it is the machine format code and the raw octets, which is why the reference keeps a
     * module-level {@code _array_reconstructor} to read them back.
     */
    private static PyObject arrayReduceEx(PyObject[] args, String[] kwNames, String qualified) {
        PyArray array = (PyArray) args[0];
        PyObject[] given = tail(args, kwNames);
        if (given.length == 0) {
            throw Slots.typeError(
                    "__reduce_ex__() takes exactly 1 positional argument (0 given)");
        }
        if (given.length > 1) {
            throw Slots.typeError(
                    "__reduce_ex__() takes at most 1 argument (%d given)", given.length);
        }
        BigInteger protocol;
        if (given[0] instanceof PyInt number) {
            protocol = number.getValue();
        } else if (given[0] instanceof PyBool flag) {
            protocol = flag.getValue() ? BigInteger.ONE : BigInteger.ZERO;
        } else {
            throw Slots.typeError("__reduce_ex__ argument should be an integer");
        }
        PyObject state = PyNone.INSTANCE;
        if (array instanceof PyArraySubclass made && made.attributeStore().size() > 0) {
            state = made.attributeStore();
        }
        String typecode = String.valueOf(array.typecodeValue());
        if (protocol.compareTo(BigInteger.valueOf(3)) < 0) {
            return PyTuple.of(
                    array.getType(),
                    PyTuple.of(PyStr.of(typecode), array.toList()),
                    state);
        }
        return PyTuple.of(
                ArrayModule.reconstructor(),
                PyTuple.of(
                        array.getType(),
                        PyStr.of(typecode),
                        PyInt.of(PyArray.machineFormatOf(array.typecodeValue())),
                        array.toBytes()),
                state);
    }

    /**
     * {@code memoryview.__new__}: the four {@code tp_new_wrapper} checks, then the constructor's own one
     * argument.
     *
     * <p>{@code memoryview.__new__(memoryview, b"ab")} answers a window, and {@code
     * memoryview.__new__(bytes, b"ab")} is refused before the buffer is asked for.
     */
    private static PyObject memoryviewsNew(PyObject[] args, String[] kwNames, String qualified) {
        return constructorNew(PyType.MEMORYVIEW, args, kwNames);
    }

    private static PyObject tuplesNew(PyObject[] args, String[] kwNames, String qualified) {
        return constructorNew(PyType.TUPLE, args, kwNames);
    }

    /**
     * {@code C[key]} for the types that file {@code __class_getitem__}: the key, kept as the arguments.
     *
     * <p>Nothing about the key is checked, which is why {@code list[3]} is an alias of {@code 3} and not a
     * complaint; a tuple key is the argument list itself, so {@code list[()]} keeps none. The class the read
     * bound to is the origin, and that is the only part of the answer that has to be a class.
     *
     * <p>A {@code classmethod_descriptor} is called through {@code classmethoddescr_call}, which takes the
     * class out of the argument list before the body counts anything — so an entry read straight from the
     * dictionary and given nothing complains that the descriptor needs an argument, one given a non-class says
     * the class would have been its second, and one given a class that could never hold the values it builds
     * says so before the key is read at all. A read through the type supplies that class itself, and the
     * refusals after that point are the wrapped {@code METH_O}'s own.
     */
    private static PyObject classGetItem(
            PyType declaring, PyObject[] args, String[] kwNames, String qualified) {
        String name = qualified.substring(qualified.lastIndexOf('.') + 1);
        if (Arguments.positional(args, kwNames) < 1) {
            throw Slots.typeError(
                    "descriptor '%s' of '%s' object needs an argument", name, declaring.name());
        }
        if (!(args[0] instanceof PyType origin)) {
            throw Slots.typeError(
                    "descriptor '%s' for type '%s' needs a type, not a '%s' as arg 2",
                    name, declaring.filedName(), args[0].getType().filedName());
        }
        if (!origin.matches(declaring)) {
            throw Slots.typeError(
                    "descriptor '%s' requires a subtype of '%s' but received '%s'",
                    name, declaring.filedName(), origin.filedName());
        }
        Arguments.exactlyOne(qualified + "()", tail(args, kwNames), kwNames);
        return PyGenericAlias.of(origin, args[1]);
    }

    /** {@code sq_inplace_concat}, filed as {@code __iadd__}: the receiver, extended. */
    private static PyObject joinedInPlace(PyObject[] args) {
        return args[0].inplaceOp(BinaryOp.ADD, args[1]);
    }

    /**
     * {@code sq_inplace_repeat}, filed as {@code __imul__}: the count is read as an index first.
     *
     * <p>{@code wrap_indexargfunc} converts before the slot sees anything, so this is
     * {@link Numbers#repeat}'s face and not the operator's: a float is refused for what it is rather
     * than for the pair, and a count too wide for a machine word names the value asked. Handing the
     * number it read on to {@code *=} keeps the sequence's own refusal of the result's length.
     */
    private static PyObject repeatedInPlace(PyObject[] args) {
        return args[0].inplaceOp(BinaryOp.MUL, PyInt.of(Numbers.repeat(args[1])));
    }

    /**
     * {@code tp_new_wrapper} over a value type: the four gates, then the constructor.
     *
     * <p>The gates are {@link #declaredClass}'s, and every one of the four refusals names the type whose
     * dictionary holds them rather than the one handed over: {@code bytes.__new__(int, 3)} says {@code int}
     * is not a subtype of {@code bytes}. What is left then goes to that type's own constructor, which is what
     * makes {@code bytes.__new__(bytes, 'ab', 'utf8')} an octet run and {@code bytes.__new__(bytes, 'ab')}
     * the {@code TypeError} about a missing encoding.
     */
    private static PyObject constructorNew(PyType declaring, PyObject[] args, String[] kwNames) {
        PyType kind = declaredClass(declaring, args, kwNames);
        PyObject made =
                Constructors.instantiate(
                        declaring, tail(args, kwNames), PyBoundMethod.keywordTuple(kwNames));
        // The immutable values that carry their run beside them: `str`, `tuple` and `bytes` keep the
        // same shape when a class Python wrote is the type asking, and the other two types on this path
        // build their own structs and are never derived from.
        if (declaring == PyType.STR && kind != PyType.STR && made instanceof PyStr text) {
            return new PyStrSubclass(text.getValue(), kind);
        }
        if (declaring == PyType.TUPLE && kind != PyType.TUPLE && made instanceof PyTuple tuple) {
            return new PyTupleSubclass(tuple.getArray(), kind);
        }
        if (declaring == PyType.BYTES && kind != PyType.BYTES && made instanceof PyBytes octets) {
            return new PyBytesSubclass(octets.getValue(), kind);
        }
        return made;
    }

    /**
     * {@code tp_new_wrapper}'s four refusals, before any class is asked to build anything.
     *
     * <p>The first three name the type whose dictionary holds the {@code __new__} rather than the one
     * handed over: {@code bytes.__new__(int, 3)} says {@code int} is not a subtype of {@code bytes}, and a
     * call with nothing at all says the type's own {@code __new__} was not given enough arguments.
     *
     * <p>The fourth reads the creator behind the name. {@code tp_new_wrapper} walks back from the subtype
     * to the nearest class whose {@code tp_new} is written in C and refuses when that creator is not the
     * one the call was made through — so {@code int.__new__(bool)} complains that {@code bool} builds its
     * values a different way, while {@code Exception.__new__(ValueError, 'x')} answers because the two
     * exception classes hold the very same {@code BaseException_new}. What is left after the four is the
     * subtype the constructor is asked to build.
     */
    private static PyType declaredClass(PyType declaring, PyObject[] args, String[] kwNames) {
        if (Arguments.positional(args, kwNames) < 1) {
            throw Slots.typeError("%s.__new__(): not enough arguments", declaring.filedName());
        }
        if (!(args[0] instanceof PyType subtype)) {
            throw Slots.typeError(
                    "%s.__new__(X): X is not a type object (%s)",
                    declaring.filedName(), args[0].getType().name());
        }
        if (!subtype.matches(declaring)) {
            throw Slots.typeError(
                    "%s.__new__(%s): %s is not a subtype of %s",
                    declaring.filedName(), subtype.filedName(), subtype.filedName(), declaring.filedName());
        }
        PyType staticBase = staticBaseOf(subtype);
        if (staticBase.declaresNoInstances()) {
            // The walk reached a class with no creator at all — the one refusal that names nothing else.
            throw Slots.typeError("cannot create '%s' instances", staticBase.filedName());
        }
        if (creatorOf(staticBase) != creatorOf(declaring) && !inheritsObjectNew(staticBase)) {
            throw Slots.typeError(
                    "%s.__new__(%s) is not safe, use %s.__new__()",
                    declaring.filedName(), subtype.filedName(), staticBase.filedName());
        }
        return subtype;
    }

    /**
     * Whether this type's {@code tp_new} is {@code object_new} itself, which is what makes
     * {@code object.__new__(kind)} legal.
     *
     * <p>Six {@code _io} types are allocated by {@code object_new} in the reference even though the layer
     * that fills them is written in C: the three buffered ones, {@code BufferedRWPair},
     * {@code TextIOWrapper} and {@code IncrementalNewlineDecoder}. Its own safety check is therefore
     * satisfied, and the call answers a cleared value rather than refusing.
     */
    private static boolean inheritsObjectNew(PyType kind) {
        // A class Python wrote keeps the creator it inherited, so the walk continues to the C type at
        // the bottom of its chain — `object.__new__(MyTextIO)` is as legal as
        // `object.__new__(TextIOWrapper)`.
        PyType base = kind;
        while (base instanceof PyClass held && held.parent() != null) {
            base = held.parent();
        }
        return base == PyType.BUFFERED_READER
                || base == PyType.BUFFERED_WRITER
                || base == PyType.BUFFERED_RANDOM
                || base == PyType.BUFFERED_RW_PAIR
                || base == PyType.INCREMENTAL_NEWLINE_DECODER
                || base == PyStream.TYPE
                || base == PyType.IO_BASE
                || base == PyType.RAW_IO_BASE
                || base == PyType.BUFFERED_IO_BASE
                || base == PyType.TEXT_IO_BASE;
    }

    /**
     * CPython's {@code staticbase} walk: the nearest class in the chain whose creator is written in C.
     *
     * <p>A class Python wrote with a {@code __new__} of its own has {@code slot_tp_new}, which is a
     * trampoline rather than a creator and is stepped over; a class that inherited a creator keeps it.
     * That is what makes {@code object.__new__(Plain)} allowed — {@code Plain} holds {@code object_new}
     * itself, so the two creators are one — while {@code object.__new__(E)} of an {@code E(Exception)} is
     * refused, and refuses under the name of the class the walk stopped at rather than of any of the ones
     * the call could have named.
     */
    private static PyType staticBaseOf(PyType kind) {
        for (PyType base = kind; base != null; base = base.parent()) {
            if (!runsPythonNew(base)) {
                return base;
            }
        }
        // `object` files a creator written in C, so a class with a parent chain always reaches one.
        throw Slots.runtimeError("no C creator behind '" + kind.name() + "'");
    }

    /**
     * Whether {@code tp_new} for this class is {@code slot_tp_new}, which is what {@code update_one_slot}
     * files whenever the {@code __new__} the order finds is not a creator's own wrapper.
     *
     * <p>The distinction is the entry rather than the name: {@code object} and {@code Exception} both
     * file {@code __new__} and both leave the slot in C, because what their dictionaries hold is the
     * {@code builtin_function_or_method} that wraps a creator. A Python function, a {@code staticmethod}
     * or a {@code classmethod} in that position is the trampoline.
     */
    private static boolean runsPythonNew(PyType kind) {
        if (!(kind instanceof PyClass)) {
            return false;
        }
        for (PyType owner : kind.mro()) {
            PyObject filed = owner.namespace().get(PyStr.interned("__new__"));
            if (filed != null) {
                return !(filed instanceof Member member && member.shape == Shape.RAW);
            }
        }
        return false;
    }

    /**
     * The class whose C creator {@code tp_new} holds for this type, which is how two siblings are compared.
     *
     * <p>A creator is shared more often than a name is: {@code BaseException_new} is the {@code tp_new} of
     * every exception that declares no behaviour of its own, {@code OSError_new} that of the whole {@code
     * OSError} subtree, and a class Python wrote that declares nothing keeps the pointer it was born with.
     * That is what lets {@code Exception.__new__(ValueError, 'x')} answer while {@code
     * BaseException.__new__(OSError)} refuses, in spite of an {@code OSError} being one of those too.
     */
    private static PyType creatorOf(PyType kind) {
        if (kind.matches(ExceptionTypes.OS_ERROR)) {
            return ExceptionTypes.OS_ERROR;
        }
        if (kind.matches(ExceptionTypes.BASE_EXCEPTION)) {
            return ExceptionTypes.BASE_EXCEPTION;
        }
        if (kind instanceof PyClass) {
            // An inherited pointer, which names the class it was copied from rather than this one.
            return creatorOf(kind.parent());
        }
        if (kind == PyType.TYPING_GENERIC) {
            // `Generic` is built with `PyType_FromSpec` and declares no `tp_new`, so it holds
            // `object_new`; a class based on `Generic[T]` therefore compares equal to `object` here.
            return PyType.OBJECT;
        }
        return kind;
    }

    private static PyObject octetsNew(PyObject[] args, String[] kwNames, String qualified) {
        return constructorNew(PyType.BYTES, args, kwNames);
    }

    private static PyObject textNew(PyObject[] args, String[] kwNames, String qualified) {
        return constructorNew(PyType.STR, args, kwNames);
    }

    /**
     * {@code tp_richcompare} as a slot wrapper: the value's own comparison, decline included.
     *
     * <p>The answer is what the slot gives and nothing is made of it afterwards, which is what puts
     * {@code NotImplemented} in front of a program that asks for the slot rather than running the
     * operator: {@code b'ab' < 3} is refused by the driver that tries the reflected slot next, while
     * {@code b'ab'.__lt__(3)} reports what the slot itself declined.
     */
    private static Method comparing(CompareOp cmp) {
        return (args, kwNames, qualified) -> args[0].baseCompare(cmp, args[1]);
    }

    /**
     * {@code dict_richcompare} as an unbound method: the mapping's comparison, whatever a subclass wrote.
     *
     * <p>{@code OrderedDict.__eq__} starts with {@code dict.__eq__(self, other)}, so the base method must
     * answer from the entries rather than dispatch back through {@code __eq__} — otherwise the two call
     * each other until the recursion limit.
     */
    private static Method dictComparing(CompareOp cmp) {
        return (args, kwNames, qualified) -> {
            if (args[0] instanceof PyDict dict) {
                return dict.richCompare(cmp, args[1]);
            }
            if (args[0] instanceof PyDictInstance instance) {
                return instance.entries().richCompare(cmp, args[1]);
            }
            return args[0].richCompare(cmp, args[1]);
        };
    }

    /** {@code sq_concat}, and {@code sq_repeat} in the same shape: the forward slot of the receiver. */
    private static PyObject joined(PyObject[] args) {
        PyObject answer = args[0].baseBinaryOp(BinaryOp.ADD, args[1]);
        if (Slots.declined(answer)) {
            // The operator itself declines so a right operand's `__radd__` can answer; the slot reached
            // as `x.__add__(y)` is where CPython keeps the concatenation refusal, so it is raised here.
            String concatenated = args[0].concatenationName();
            if (concatenated != null) {
                throw Slots.typeError(
                        "can only concatenate %s (not \"%s\") to %s",
                        concatenated, args[1].getType().filedName(), concatenated);
            }
        }
        return answer;
    }

    private static PyObject modulo(PyObject[] args) {
        return args[0].baseBinaryOp(BinaryOp.MOD, args[1]);
    }

    /**
     * {@code RBINSLOT}'s reflected wrapper, which hands the C function its operands the other way round.
     *
     * <p>That swap is the whole of {@code __rmod__}: {@code '%s'.__rmod__('ab')} is {@code 'ab' % '%s'} and
     * not a second way of asking the left-hand string, and a value on the right whose type has no modulo
     * slot at all leaves the wrapper with nothing to report but the decline.
     */
    private static PyObject reflectedMod(PyObject[] args) {
        PyObject self = args[0];
        PyObject other = args[1];
        boolean sameFamily = (self instanceof PyStr && other instanceof PyStr)
                || (self instanceof PyBytes && other instanceof PyBytes)
                || (self instanceof PyByteArray && other instanceof PyByteArray);
        return sameFamily ? other.binaryOp(BinaryOp.MOD, self) : PyNotImplemented.INSTANCE;
    }

    /**
     * {@code sq_repeat}: the count arrives as an index, which the operator's wording is not.
     *
     * <p>{@code b'ab' * 1.5} complains about multiplying a sequence, because the operator tries the int's
     * own {@code __mul__} and reports the pair that failed; {@code b'ab'.__mul__(1.5)} is the slot wrapper
     * {@code wrap_indexargfunc} asked directly, and its {@code PyNumber_AsSsize_t} says only what it could
     * not read — {@code 'float' object cannot be interpreted as an integer} — and, for a count too wide for
     * a machine word, {@code cannot fit 'Big' into an index-sized integer}. The number it reads is then
     * handed to the value's own repeat, which keeps the refusal of the length the result would come to.
     */
    private static PyObject repeated(PyObject[] args) {
        return args[0].baseBinaryOp(BinaryOp.MUL, PyInt.of(Numbers.repeat(args[1])));
    }

    /**
     * {@code wrap_buffer}: the one private slot a value type files, and the window its flags keep.
     *
     * <p>Three refusals arrive before any buffer is made, and all three are printable. A number that is
     * not one is {@code PyNumber_AsSsize_t}'s complaint about interpretation; a number too wide for a
     * machine word is {@link Numbers#repeat}'s complaint about an index-sized one, which is why
     * {@code __buffer__(2 ** 70)} says "index-sized" where {@code __buffer__(2 ** 31)} — a number that
     * fits the word but not the {@code int} the flags are kept in, which is the next test down in
     * {@code wrap_buffer} — says they are out of range. What is left is the flags themselves, and a
     * bytes or a str asks that its memory not be written to: {@code b''.__buffer__(-1)} asks for every flag
     * there is, including that one, and is refused as not writable.
     *
     * <p>The buffer a valid call answers with is a read-only {@code memoryview}: bytes exports one
     * without copying, and a view made from it reports the same run.
     */
    private static PyObject exposeBuffer(PyObject[] args, String[] kwNames, String qualified) {
        long flags = Numbers.repeat(args[1]);
        if (flags < Integer.MIN_VALUE || flags > Integer.MAX_VALUE) {
            throw Slots.overflowError("buffer flags out of range");
        }
        if (((int) flags & 1) != 0) {
            throw Slots.bufferError("Object is not writable.");
        }
        return PyMemoryView.of(args[0]);
    }

    /**
     * {@code bytearray.__buffer__}: the same row, kept here for what it does not check.
     *
     * <p>A run is writable, so the flag {@code wrap_buffer} reads as "do not write to me" is accepted
     * rather than refused; the only two complaints left are the ones about the number itself. What the
     * call answers is a writable {@code memoryview} over the run.
     */
    private static PyObject exposeWritableBuffer(PyObject[] args, String[] kwNames, String qualified) {
        long flags = Numbers.repeat(args[1]);
        if (flags < Integer.MIN_VALUE || flags > Integer.MAX_VALUE) {
            throw Slots.overflowError("buffer flags out of range");
        }
        return PyMemoryView.of(args[0]);
    }

    /**
     * {@code bytearray.__release_buffer__}: the other end of the protocol, which only takes a view.
     *
     * <p>{@code bytearray_releasebuffer} refuses anything that is not a {@code memoryview} before it
     * looks at the run at all, then requires the view's {@code .obj} to be this bytearray — a view of a
     * view is not taken back here — and refuses a header that was released already.
     */
    private static PyObject releaseBuffer(PyObject[] args, String[] kwNames, String qualified) {
        if (!(args[1] instanceof PyMemoryView view)) {
            throw Slots.typeError("expected a memoryview object");
        }
        if (view.reports() != args[0]) {
            throw Slots.valueError("memoryview's buffer is not this object");
        }
        if (view.isReleased()) {
            throw Slots.valueError("memoryview's buffer has already been released");
        }
        view.markReleased();
        return PyNone.INSTANCE;
    }

    /**
     * {@code bytearray.__reduce__} and {@code bytearray.__reduce_ex__}: a run rebuilt from its octets.
     *
     * <p>The third field is always {@code None}, because a run has no state beyond its bytes. Below
     * protocol 3 those bytes travel as text — {@code latin-1} is the one codec that maps every octet to
     * a character and back — while from protocol 3 on they travel as the {@code bytes} object itself.
     * An empty run needs no argument at all, which is why {@code bytearray()} is the only callable the
     * tuple names in that case.
     */
    private static PyObject bytearrayReduce(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        return reduced(args[0], 2);
    }

    private static PyObject bytearrayReduceEx(PyObject[] args, String[] kwNames, String qualified) {
        PyObject[] given = tail(args, kwNames);
        if (kwNames != null) {
            throw Slots.typeError("%s() takes no keyword arguments", qualified);
        }
        Arguments.atMost("__reduce_ex__", given, null, 1);
        return reduced(args[0], given.length == 0 ? 0 : Numbers.cInteger(given[0]));
    }

    /** The tuple {@code copyreg} would have built, for the protocol the caller asked about. */
    private static PyObject reduced(PyObject value, int protocol) {
        PyByteArray run = (PyByteArray) value;
        PyTuple arguments;
        if (run.size() == 0) {
            arguments = PyTuple.of();
        } else {
            byte[] octets = Arrays.copyOf(run.raw(), run.size());
            arguments = protocol < 3
                    ? PyTuple.of(PyStr.of(new String(octets, StandardCharsets.ISO_8859_1)),
                            PyStr.of("latin-1"))
                    : PyTuple.of(PyBytes.wrap(octets));
        }
        return PyTuple.of(PyType.BYTEARRAY, arguments, PyNone.INSTANCE);
    }

    /**
     * The dictionary one class of the exception family files.
     *
     * <p>The order is CPython's {@code type_ready_fill_dict}: {@code add_operators} first and so the slot
     * wrappers ahead of everything else, {@code tp_new}'s row over the class before them, then {@code
     * tp_methods}, {@code tp_members}, {@code tp_getset}, and the sentence last. {@code BaseException}'s
     * fifteen names, {@code KeyError}'s two and {@code OSError}'s ten are all of that; every other class of
     * the family files what it inherits and its own {@code __doc__}, except the ones that keep fields of
     * their own — {@code AttributeError} and {@code NameError}, {@code StopIteration} and {@code
     * SystemExit}, {@code ImportError}, {@code SyntaxError} and the three Unicode errors — and except the
     * two groups, which are the family's odd pair: {@code BaseExceptionGroup} writes {@code tp_repr} as
     * well as {@code tp_str} and so files two {@code wrapper_descriptor}s where its siblings file one, and
     * {@code ExceptionGroup} is the only class of the family made by {@code PyErr_NewException} rather than
     * declared as a static struct, which is why it is the only one whose dictionary holds a
     * {@code __module__} of its own.
     */
    private static void exceptionTable(PyType owner, PyDict into) {
        Table table = new Table(owner, into);
        if (owner == ExceptionTypes.BASE_EXCEPTION_GROUP) {
            table.put("__new__", GROUP_NEW);
            table.wrapper(
                    "__repr__", REPR_DOC, args -> PyStr.of(((PyBaseException) args[0]).represented()));
            table.wrapper(
                    "__str__", STR_DOC, args -> PyStr.of(((PyBaseException) args[0]).described()));
            table.put("__init__", GROUP_INIT);
            table.genericSubscript(GROUP_CLASS_GETITEM_DOC);
            table.put("derive", GROUP_DERIVE);
            table.put("split", GROUP_SPLIT);
            table.put("subgroup", GROUP_SUBGROUP);
            table.member(
                    "message",
                    "exception message",
                    self -> ((PyBaseExceptionGroup) self).groupMessage(),
                    null);
            table.member(
                    "exceptions",
                    "nested exceptions",
                    self -> ((PyBaseExceptionGroup) self).children(),
                    null);
            table.value("__doc__", docValue(owner));
            return;
        }
        if (owner == ExceptionTypes.BASE_EXCEPTION) {
            table.put("__new__", EXCEPTION_NEW);
            table.wrapper(
                    "__repr__", REPR_DOC, args -> PyStr.of(((PyBaseException) args[0]).represented()));
            table.wrapper(
                    "__str__", STR_DOC, args -> PyStr.of(((PyBaseException) args[0]).described()));
            table.put("__init__", EXCEPTION_INIT);
            table.put("__reduce__", EXCEPTION_REDUCE);
            table.put("__setstate__", EXCEPTION_SETSTATE);
            table.put("with_traceback", WITH_TRACEBACK);
            table.put("add_note", ADD_NOTE);
            // The five fields CPython keeps in `PyBaseExceptionObject`, filed in the order its tables put
            // them: `BaseException_members` before `BaseException_getset`, and inside the getsets
            // `__dict__` first because that is where the `PyGetSetDef` writes it.
            table.member(
                    "__suppress_context__",
                    self -> ((PyBaseException) self).suppressContext(),
                    (self, value) -> ((PyBaseException) self).writeSuppressContext(value));
            // The one storage `BaseException` keeps in a dictionary rather than in a C field, and the
            // reason a class under `Exception` files `__weakref__` but no `__dict__` of its own. CPython
            // declares no sentence beside it, and its deleting half refuses by name rather than by type.
            table.getset(
                    "__dict__",
                    null,
                    self -> ((PyBaseException) self).held(),
                    (self, value) -> ((PyBaseException) self).replaceDict(value));
            table.getset(
                    "args",
                    null,
                    self -> ((PyBaseException) self).args(),
                    (self, value) -> ((PyBaseException) self).writeArguments(value));
            table.getset(
                    "__traceback__",
                    null,
                    self -> ((PyBaseException) self).traceback(),
                    (self, value) -> ((PyBaseException) self).writeTraceback(value));
            table.getset(
                    "__context__",
                    null,
                    self -> ((PyBaseException) self).context(),
                    (self, value) -> ((PyBaseException) self).writeContext(value));
            table.getset(
                    "__cause__",
                    null,
                    self -> ((PyBaseException) self).cause(),
                    (self, value) -> ((PyBaseException) self).writeCause(value));
            table.value("__doc__", docValue(owner));
            return;
        }
        if (owner == ExceptionTypes.KEY_ERROR) {
            // A class of the family that writes a `tp_str` of its own, so the wrapper it files is a row
            // here rather than the base one it would otherwise inherit. `add_operators` puts that row
            // ahead of everything the class declares itself, and `KeyError` declares nothing else — which
            // is why `__str__` is the only name here besides the sentence.
            table.wrapper("__str__", STR_DOC, args -> PyStr.of(((PyBaseException) args[0]).keyErrorText()));
            table.value("__doc__", docValue(owner));
            return;
        }
        if (owner == ExceptionTypes.OS_ERROR) {
            table.raw(
                    "__new__",
                    NEW_DOC,
                    (args, kwNames, qualified) -> exceptionNew(owner, args, kwNames));
            table.wrapper(
                    "__str__", STR_DOC, args -> PyStr.of(((PyOSError) args[0]).errorText()));
            table.wrapper("__init__", INIT_DOC, TypeDict::oSErrorInit);
            table.put("__reduce__", OS_ERROR_REDUCE);
            // The four offsets and the one getset, in the order the two tables put them: `OSError_members`
            // before `OSError_getset`, and the members in the order `PyOSErrorObject` declares its fields.
            // The getset carries no sentence, as CPython's `PyGetSetDef` writes none for it.
            table.member(
                    "errno",
                    "POSIX exception code",
                    self -> ((PyOSError) self).memberField("errno"),
                    (self, value) -> ((PyOSError) self).writeMemberField("errno", value));
            table.member(
                    "strerror",
                    "exception strerror",
                    self -> ((PyOSError) self).memberField("strerror"),
                    (self, value) -> ((PyOSError) self).writeMemberField("strerror", value));
            table.member(
                    "filename",
                    "exception filename",
                    self -> ((PyOSError) self).memberField("filename"),
                    (self, value) -> ((PyOSError) self).writeMemberField("filename", value));
            table.member(
                    "filename2",
                    "second exception filename",
                    self -> ((PyOSError) self).memberField("filename2"),
                    (self, value) -> ((PyOSError) self).writeMemberField("filename2", value));
            table.getset(
                    "characters_written",
                    null,
                    self -> ((PyOSError) self).charactersWritten(),
                    (self, value) -> ((PyOSError) self).writeCharactersWritten(value));
            table.value("__doc__", docValue(owner));
            return;
        }
        if (owner == ExceptionTypes.ATTRIBUTE_ERROR) {
            // The two fields the class keeps, the state that carries one of them, and an initialiser that
            // reads its names out of a table no positional can reach — the three things that make {@code
            // AttributeError('a', name='n')} and {@code NameError('a', name='n')} the same call in two
            // different classes, and the reason this is the one leaf of the family with a `__getstate__`
            // of its own filed beside it.
            table.wrapper("__init__", INIT_DOC, TypeDict::attributeErrorInit);
            table.method(
                    "__getstate__", "__getstate__($self, /)\n--\n\n", TypeDict::attributeGetstate);
            table.method(
                    "__reduce__", "__reduce__($self, /)\n--\n\n", TypeDict::attributeReduce);
            table.member(
                    "name",
                    "attribute name",
                    self -> ((PyBaseException) self).memberField("name"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("name", value));
            table.member(
                    "obj",
                    "object",
                    self -> ((PyBaseException) self).memberField("obj"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("obj", value));
            table.value("__doc__", docValue(owner));
            return;
        }
        if (owner == ExceptionTypes.NAME_ERROR) {
            // `UnboundLocalError` derives from here and declares nothing, so it runs this initialiser and
            // files no row of its own — which is why a bad name handed to one of the two is complained
            // about in the words of `NameError()`, the C function behind the row, and not of the class.
            table.wrapper("__init__", INIT_DOC, TypeDict::nameErrorInit);
            table.member(
                    "name",
                    "name",
                    self -> ((PyBaseException) self).memberField("name"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("name", value));
            table.value("__doc__", docValue(owner));
            return;
        }
        if (owner == ExceptionTypes.STOP_ITERATION) {
            // The value a generator's `return` hands out, and the initialiser that fills it: this class is
            // the one of the five whose field is set from the first positional rather than named, and the
            // one that clears it back to `None` when a call gives nothing.
            table.wrapper("__init__", INIT_DOC, TypeDict::stopIterationInit);
            table.member(
                    "value",
                    "generator return value",
                    self -> ((PyBaseException) self).memberField("value"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("value", value));
            table.value("__doc__", docValue(owner));
            return;
        }
        if (owner == ExceptionTypes.SYSTEM_EXIT) {
            // `code`, and the only initialiser of the family that leaves its field alone rather than
            // filling it — `SystemExit()` clears nothing, and `e.__init__()` of a value that had a code
            // keeps it.
            table.wrapper("__init__", INIT_DOC, TypeDict::systemExitInit);
            table.member(
                    "code",
                    "exception code",
                    self -> ((PyBaseException) self).memberField("code"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("code", value));
            table.value("__doc__", docValue(owner));
            return;
        }
        if (owner == ExceptionTypes.IMPORT_ERROR) {
            // The one class of the family whose `str` reads a field rather than the arguments, and the one
            // whose reduction adds three of them to the state — `ModuleNotFoundError` runs this
            // initialiser, files no row of its own, and is named in none of its refusals.
            table.wrapper("__str__", STR_DOC, args -> PyStr.of(((PyBaseException) args[0]).importErrorText()));
            table.wrapper("__init__", INIT_DOC, TypeDict::importErrorInit);
            table.method(
                    "__reduce__", "__reduce__($self, /)\n--\n\n", TypeDict::importErrorReduce);
            table.member(
                    "msg",
                    "exception message",
                    self -> ((PyBaseException) self).memberField("msg"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("msg", value));
            table.member(
                    "name",
                    "module name",
                    self -> ((PyBaseException) self).memberField("name"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("name", value));
            table.member(
                    "path",
                    "module path",
                    self -> ((PyBaseException) self).memberField("path"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("path", value));
            table.member(
                    "name_from",
                    "name imported from module",
                    self -> ((PyBaseException) self).memberField("name_from"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("name_from", value));
            table.value("__doc__", docValue(owner));
            return;
        }
        if (owner == ExceptionTypes.SYNTAX_ERROR) {
            // The nine offsets, the display that reads two of them and the initialiser that fills eight, in
            // the order the two tables merge. There is no `__new__` row here: the class declares a `tp_init`
            // of its own, so `BaseException_new` is not copied into its table and `SyntaxError.__new__` is
            // the base's, reached through the method resolution order rather than filed beside it.
            table.wrapper(
                    "__str__", STR_DOC, args -> PyStr.of(((PyBaseException) args[0]).syntaxErrorText()));
            table.wrapper("__init__", INIT_DOC, TypeDict::syntaxErrorInit);
            table.member(
                    "msg",
                    "exception msg",
                    self -> ((PyBaseException) self).memberField("msg"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("msg", value));
            table.member(
                    "filename",
                    "exception filename",
                    self -> ((PyBaseException) self).memberField("filename"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("filename", value));
            table.member(
                    "lineno",
                    "exception lineno",
                    self -> ((PyBaseException) self).memberField("lineno"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("lineno", value));
            table.member(
                    "offset",
                    "exception offset",
                    self -> ((PyBaseException) self).memberField("offset"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("offset", value));
            table.member(
                    "text",
                    "exception text",
                    self -> ((PyBaseException) self).memberField("text"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("text", value));
            table.member(
                    "end_lineno",
                    "exception end lineno",
                    self -> ((PyBaseException) self).memberField("end_lineno"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("end_lineno", value));
            table.member(
                    "end_offset",
                    "exception end offset",
                    self -> ((PyBaseException) self).memberField("end_offset"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("end_offset", value));
            table.member(
                    "print_file_and_line",
                    "exception print_file_and_line",
                    self -> ((PyBaseException) self).memberField("print_file_and_line"),
                    (self, value) ->
                            ((PyBaseException) self).writeMemberField("print_file_and_line", value));
            table.member(
                    "_metadata",
                    "exception private metadata",
                    self -> ((PyBaseException) self).memberField("_metadata"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("_metadata", value));
            table.value("__doc__", docValue(owner));
            return;
        }
        if (owner == ExceptionTypes.UNICODE_ENCODE_ERROR
                || owner == ExceptionTypes.UNICODE_DECODE_ERROR
                || owner == ExceptionTypes.UNICODE_TRANSLATE_ERROR) {
            // One `PyMemberDef` table shared by the three leaves, which is why `UnicodeTranslateError` —
            // the class with no encoding to speak of — files `encoding` all the same and reads `None` from
            // it. The two sizes are the only `Py_T_PYSSIZET` offsets the family has besides {@code
            // OSError.characters_written}, and the creator is here because the three leaves declare a
            // `tp_new` of their own in C: `BaseException_new`, the same function the base keeps.
            table.raw(
                    "__new__",
                    NEW_DOC,
                    (args, kwNames, qualified) -> exceptionNew(owner, args, kwNames));
            table.wrapper(
                    "__str__",
                    STR_DOC,
                    args -> PyStr.of(((PyBaseException) args[0]).unicodeErrorText()));
            table.wrapper(
                    "__init__",
                    INIT_DOC,
                    (args, kwNames, qualified) -> unicodeErrorInit(owner, args, kwNames));
            table.member(
                    "encoding",
                    "exception encoding",
                    self -> ((PyBaseException) self).memberField("encoding"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("encoding", value));
            table.member(
                    "object",
                    "exception object",
                    self -> ((PyBaseException) self).memberField("object"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("object", value));
            table.member(
                    "start",
                    "exception start",
                    self -> PyInt.of(((PyBaseException) self).memberNumber("start")),
                    (self, value) -> ((PyBaseException) self).writeMemberNumber("start", value));
            table.member(
                    "end",
                    "exception end",
                    self -> PyInt.of(((PyBaseException) self).memberNumber("end")),
                    (self, value) -> ((PyBaseException) self).writeMemberNumber("end", value));
            table.member(
                    "reason",
                    "exception reason",
                    self -> ((PyBaseException) self).memberField("reason"),
                    (self, value) -> ((PyBaseException) self).writeMemberField("reason", value));
            table.value("__doc__", docValue(owner));
            return;
        }
        if (owner == ExceptionTypes.EXCEPTION_GROUP) {
            // The one class of the family that is not a static struct: `create_exception_group_class` hands
            // `builtins.ExceptionGroup` to `PyErr_NewException`, which writes the half before the dot into
            // the dictionary as `__module__` (errors.c:1321-1331) and then calls `type()` with the rest.
            table.value("__module__", PyStr.of("builtins"));
            // The one built-in of the exception family with a weak reference list of its own, in spite of
            // the fact that nothing under {@code BaseException} has one — which is why a class under {@code
            // ExceptionGroup} files neither name, taking both from here.
            table.getset(
                    "__weakref__",
                    "list of weak references to the object",
                    self -> PyNone.INSTANCE,
                    null);
            table.value("__doc__", docValue(owner));
            return;
        }
        if (ownsNew(owner)) {
            table.raw(
                    "__new__",
                    NEW_DOC,
                    (args, kwNames, qualified) -> exceptionNew(owner, args, kwNames));
        }
        table.value("__doc__", docValue(owner));
    }

    /**
     * The classes the reference interpreter files a {@code __new__} of their own for.
     *
     * <p>It is not the leaves that have one: {@code KeyError}, {@code NameError}, {@code StopIteration},
     * {@code SystemExit}, {@code SyntaxError}, {@code ImportError} and {@code AttributeError} answer with
     * {@code __init__} and their fields instead, and every class under {@code OSError} and under
     * {@code Warning} that declares nothing inherits. What decides it is CPython's own {@code tp_new} —
     * {@code BaseException_new} is copied into the static table of the types that have no behaviour of
     * their own, and the ones that do leave the slot to the class they came from.
     */
    private static boolean ownsNew(PyType owner) {
        return OWN_NEW.contains(owner.name());
    }

    private static final Set<String> OWN_NEW =
            Set.of(
                    "Exception",
                    "ArithmeticError",
                    "LookupError",
                    "OverflowError",
                    "ZeroDivisionError",
                    "FloatingPointError",
                    "ValueError",
                    "UnicodeError",
                    "UnicodeEncodeError",
                    "UnicodeDecodeError",
                    "UnicodeTranslateError",
                    "TypeError",
                    "IndexError",
                    "StopAsyncIteration",
                    "RuntimeError",
                    "RecursionError",
                    "NotImplementedError",
                    "PythonFinalizationError",
                    "ReferenceError",
                    "MemoryError",
                    "AssertionError",
                    "EOFError",
                    "BufferError",
                    "SystemError",
                    "OSError",
                    "Warning",
                    "BytesWarning",
                    "DeprecationWarning",
                    "EncodingWarning",
                    "FutureWarning",
                    "ImportWarning",
                    "PendingDeprecationWarning",
                    "ResourceWarning",
                    "RuntimeWarning",
                    "SyntaxWarning",
                    "UnicodeWarning",
                    "UserWarning",
                    "KeyboardInterrupt",
                    "GeneratorExit");

    /**
     * {@code function}'s two descriptor rows, which the fallback half of {@code types.py} reads when
     * {@code _types} is blocked: {@code GetSetDescriptorType} is the type of {@code
     * FunctionType.__code__} and {@code MemberDescriptorType} the type of {@code
     * FunctionType.__globals__}. The reference files {@code __doc__} between them, which is why the
     * sentence is added in the middle rather than after.
     */
    private static void functionObjectTable(PyDict into) {
        Table table = new Table(PyType.FUNCTION, into);
        table.getset(
                "__code__",
                null,
                self -> (PyObject) ((PyFunction) self).code(),
                (self, value) -> ((PyFunction) self).recode(value));
        fromTable(PyType.FUNCTION, into);
        table.member("__globals__", self -> ((PyFunction) self).globals());
        // `func.__call__` is not a function of its own: CPython files `tp_call` as a slot wrapper, so each
        // read makes a fresh method-wrapper bound to the function, exactly as `len.__call__` is one bound
        // to `len`. `hasattr(f, '__call__')` and `f.__call__.__self__ is f` both rest on this row.
        table.wrapper(
                "__call__",
                CALL_DOC,
                (args, kwNames, qualified) ->
                        args[0].call(tail(args, kwNames), PyBoundMethod.keywordTuple(kwNames)));
        // `func.__get__(obj[, owner])` is `function`'s own descriptor slot: `inspect.signature(cls)`
        // reaches for it through `getattr_static`, binding the class's `__init__` to the class so the
        // receiver drops out of the signature it prints.
        table.wrapper(
                "__get__",
                DESCR_GET_DOC,
                (args, kwNames, qualified) -> {
                    PyFunction function = (PyFunction) args[0];
                    PyObject obj = args.length > 1 ? args[1] : PyNone.INSTANCE;
                    if (obj == PyNone.INSTANCE) {
                        return function;
                    }
                    PyObject owner = args.length > 2 ? args[2] : obj.getType();
                    return function.asAttribute(obj, owner);
                });
    }

    /**
     * {@code method}'s own dictionary: the slot wrapper `tp_call` files and the one method
     * {@code method_methods} adds beside it.
     *
     * <p>A bound method is callable through {@code tp_call} like every other callable, so CPython's
     * {@code type_ready_fill_dict} copies that slot into the dictionary as a {@code wrapper_descriptor}.
     * A read of {@code m.__call__} therefore hands out a method-wrapper bound to {@code m} itself, and
     * {@code hasattr(m, '__call__')} is true — which is what {@code ThreadableTest} in the socket tests
     * asks before it waits for a worker thread's result.
     *
     * <p>{@code __reduce__} is {@code method_reduce}, which is what makes a bound method picklable at
     * all: {@code pickle} reads it before {@code object.__reduce_ex__} can answer with a
     * {@code __newobj__} recipe that no unpickler can apply to a method. A classmethod read off its
     * class is the case that matters in practice — {@code zoneinfo.ZoneInfo.__reduce__} names
     * {@code self.__class__._unpickle}, and every {@code test_zoneinfo} pickle test goes through it.
     */
    private static void methodObjectTable(PyDict into) {
        Table table = new Table(PyType.METHOD, into);
        fromTable(PyType.METHOD, into);
        table.wrapper(
                "__call__",
                CALL_DOC,
                (args, kwNames, qualified) ->
                        args[0].call(tail(args, kwNames), PyBoundMethod.keywordTuple(kwNames)));
        table.method("__reduce__", null, TypeDict::methodReduce, METH_NOARGS);
    }

    /**
     * {@code method_reduce}: the receiver and the function's own name, rebuilt through {@code getattr}.
     *
     * <p>The reference answers {@code (getattr, (self.__self__, self.__func__.__name__))} and not
     * {@code (getattr, (self.__self__, self.__name__))}: the receiver is what {@code getattr} is handed,
     * so a name that was rebound after the method was taken reduces under the name the object answers
     * now, as {@code method_reduce} reads it off {@code im_func}. The row is a {@code METH_NOARGS}, so
     * the argument check is the one {@code signature_from_flags} already describes: no keywords, and
     * nothing past the receiver.
     */
    private static PyObject methodReduce(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        PyObject owner = args[0].getAttr("__self__");
        PyObject name = args[0].getAttr("__func__").getAttr("__name__");
        PyObject getattr = PyRuntime.builtins().get(PyStr.interned("getattr"));
        return PyTuple.of(getattr, PyTuple.of(owner, name));
    }

    /**
     * The two methods {@code namespace_methods} files, and the sentence beside them.
     *
     * <p>{@code __reduce__} answers {@code (type(self), (), self.__dict__)}, which every pickle protocol
     * reaches through {@code object.__reduce_ex__} because this one is declared; {@code __replace__} is
     * what {@code copy.replace} calls, and both are inherited by a class derived from the type.
     */
    private static void namespaceTable(PyDict into) {
        Table table = new Table(PyType.NAMESPACE, into);
        // `namespace_getset`'s `__dict__`: a member the reference files with no writer, so the whole
        // dictionary reads back and replacing or dropping it is `AttributeError: readonly attribute`.
        table.member("__dict__", PyNamespace::contentsOf);
        table.raw("__new__", NEW_DOC, TypeDict::namespaceNew);
        table.method("__reduce__", NAMESPACE_REDUCE_DOC, TypeDict::namespaceReduce, METH_NOARGS);
        // `namespace_repr` as the base type's own slot: a class written over `SimpleNamespace`
        // inherits it, and the function's identity is what `pprint` dispatches on, so it must not be
        // the `object.__repr__` slot wrapper the type would otherwise inherit.
        table.wrapper("__repr__", REPR_DOC, args -> {
            PyObject self = args[0];
            PyType kind = self.getType();
            return PyStr.of(PyNamespace.display(
                    kind == PyType.NAMESPACE ? "namespace" : kind.name(),
                    PyNamespace.contentsOf(self), self));
        });
        fromTable(PyType.NAMESPACE, into);
        table.wrapper("__init__", INIT_DOC, TypeDict::namespaceInit);
        table.method("__replace__", NAMESPACE_REPLACE_DOC, TypeDict::namespaceReplace);
    }

    /**
     * {@code namespace_new}: the class checked, a value of it made, and the arguments left to
     * {@code namespace_init}.
     *
     * <p>{@code SimpleNamespace.__new__(SimpleNamespace, x=1)} is empty for that reason: the creator is
     * the first half of the constructor, and a class derived from the type reaches this row with
     * {@code super().__new__(cls)} — which is why the value it makes is of the class it was handed.
     */
    private static PyObject namespaceNew(PyObject[] args, String[] kwNames, String qualified) {
        return PyNamespace.empty(declaredClass(PyType.NAMESPACE, args, kwNames));
    }

    /** {@code namespace_init}: the one positional argument and the keywords, into the value's dictionary. */
    private static PyObject namespaceInit(PyObject[] args, String[] kwNames, String qualified) {
        PyNamespace.fill(args[0], tail(args, kwNames), kwNames);
        return PyNone.INSTANCE;
    }

    /** {@code namespace_reduce}: the type, no creator arguments, and the dictionary itself. */
    private static PyObject namespaceReduce(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        PyObject self = args[0];
        return PyTuple.of(self.getType(), PyTuple.of(), PyNamespace.contentsOf(self));
    }

    /**
     * {@code namespace_replace}: a fresh value of the receiver's class, then the receiver's pairs, then
     * the changes.
     *
     * <p>CPython calls the class before it reads the receiver, so an overridden {@code __new__} that
     * answers something else is refused rather than updated — the message names the type the method was
     * written for and the type the creator actually returned.
     */
    private static PyObject namespaceReplace(PyObject[] args, String[] kwNames, String qualified) {
        int keywords = kwNames == null ? 0 : kwNames.length;
        int positional = args.length - keywords;
        if (positional > 1) {
            throw Slots.typeError("__replace__() takes no positional arguments");
        }
        PyObject self = args[0];
        PyObject made = Classes.typeCall(self.getType(), new PyObject[0], PyTuple.of());
        if (!made.getType().matches(PyType.NAMESPACE)) {
            String kind = self.getType() instanceof PyClass declaring
                    ? declaring.dottedName()
                    : self.getType().filedName();
            throw Slots.typeError(
                    "expect %s type, but %s() returned '%s' object",
                    PyType.NAMESPACE.filedName(), kind, made.getType().name());
        }
        PyDict into = PyNamespace.contentsOf(made);
        into.putAll(PyNamespace.contentsOf(self));
        for (int i = 0; i < keywords; i++) {
            into.put(PyStr.interned(kwNames[i]), args[positional + i]);
        }
        return made;
    }

    /**
     * The dictionary a built-in value type files: its {@link Members} table, and the sentence beside it.
     *
     * <p>{@code int.__dict__} in the reference interpreter holds sixty-two names, because CPython copies
     * every inherited slot wrapper into every static type's dictionary. This runtime's tables hold the
     * methods Python calls by name and nothing else, so {@code len(int.__dict__)} is the shorter answer and
     * {@code dir(int)} with it — the deviation the plan has named since slice 11.
     */
    private static void fromTable(PyType owner, PyDict into) {
        Table table = new Table(owner, into);
        Members methods = Members.tableOf(owner);
        if (methods != null) {
            for (String name : methods.names()) {
                table.put(name, methods.describe(name));
            }
        }
        if (!table.holds("__doc__")) {
            table.value("__doc__", docValue(owner));
        }
    }

    /**
     * The {@code __doc__} entry of a static type: a string, or {@code None} where the type says nothing.
     *
     * <p>{@code PyType_Ready}'s {@code add_doc} files the sentence the same two knives cut for
     * {@code type_get_doc}, so the dictionary and the read of the name answer one text — which is what makes
     * {@code reversed.__dict__['__doc__'] == reversed.__doc__} true while {@code type}'s own entry is the
     * {@code getset_descriptor} {@code type_set_descriptors} installed instead.
     */
    private static PyObject docValue(PyType owner) {
        String text = owner.docText();
        return text == null ? PyNone.INSTANCE : PyNativeFunction.docOf(owner.filedName(), text);
    }

    /**
     * {@code type.__doc__}, and of every class: the sentence the type declares for itself.
     *
     * <p>CPython's {@code type_get_doc} has two halves, and which one answers depends on whether the type
     * was written down with a {@code tp_doc}. A class Python wrote — and a static type with no sentence of
     * its own — takes the second: read the {@code __doc__} entry the type files and run it through its own
     * descriptor, which is how {@code method_descriptor.__doc__} answers the {@code getset_descriptor} its
     * {@code tp_getset} lists rather than {@code None}. Running the entry is not a second-order case:
     * {@code getset_get} handed no instance returns the descriptor, so a kind's doc is its own row.
     */
    static PyObject docOf(PyObject target) {
        if (target instanceof PyClass declaring) {
            return described(declaring.namespace(), declaring);
        }
        PyType owner = (PyType) target;
        if (owner.docText() != null) {
            return docValue(owner);
        }
        return described(owner.namespace(), owner);
    }

    /** The {@code __doc__} a dictionary files, told as its descriptor tells it, or {@code None}. */
    private static PyObject described(PyDict from, PyType owner) {
        // `class D(C): pass` reports None however much C had to say about itself: the dictionary of the
        // type being asked is the only one read, and `type_get_doc` never walks a base for the name.
        PyObject filed = from.get(PyStr.interned("__doc__"));
        return filed == null ? PyNone.INSTANCE : Descriptors.get(filed, null, owner);
    }

    /** {@code type.__module__}: what the class was written down as, or what its body said. */
    private static PyObject moduleOf(PyObject target) {
        if (target instanceof PyClass declaring) {
            // `type_module` reads the dictionary only for a heap type: a static class answers the half of
            // `tp_name` before the last dot however its dictionary is filled, which is why
            // `builtin_function_or_method.__module__` is the word and not the member row it files.
            PyObject filed = declaring.namespace().get(PyStr.interned("__module__"));
            if (filed != null) {
                return filed;
            }
        }
        return PyStr.of(((PyType) target).moduleName());
    }

    /** {@code type.__abstractmethods__}: only ever set by {@code ABCMeta}, and refused while unset. */
    private static PyObject abstractMethods(PyObject target) {
        // `type` files this descriptor in its own dictionary, so reading it back through itself would
        // answer the descriptor rather than what a class set. CPython's `type_abstractmethods` refuses
        // that one receiver and reads the key out of every other type's dictionary.
        if (target != PyType.TYPE) {
            PyObject filed =
                    ((PyType) target).namespace().get(PyStr.interned("__abstractmethods__"));
            if (filed != null) {
                return filed;
            }
        }
        throw Slots.attributeError("__abstractmethods__");
    }

    /** {@code type.__annotations__}: the dictionary the body filled, made empty when nothing was annotated. */
    private static PyObject annotationsOf(PyObject target) {
        PyType kind = (PyType) target;
        PyObject filed = kind.namespace().get(PyStr.interned("__annotations_cache__"));
        if (filed != null) {
            return filed;
        }
        PyObject written = kind.namespace().get(PyStr.interned("__annotations__"));
        if (written != null) {
            return written;
        }
        if (!(kind instanceof PyClass)) {
            // A static type has no dictionary to annotate: the reference refuses the read with the
            // ordinary attribute error rather than answering an empty dictionary.
            throw Slots.attributeError("__annotations__");
        }
        // PEP 649: the body left an annotate function, not a dictionary, and the dictionary is made
        // when it is first asked for — then kept, which is why the second read hands out the same one.
        PyObject annotate = annotateOf(kind);
        PyObject built = annotate == PyNone.INSTANCE
                ? PyDict.empty()
                : annotate.call(new PyObject[] {PyInt.of(PyFunction.VALUE_FORMAT)}, null);
        if (!(built instanceof PyDict)) {
            throw Slots.typeError(
                    "__annotate__ returned non-dict of type '%s'", built.getType().filedName());
        }
        kind.namespace().put(PyStr.interned("__annotations_cache__"), built);
        return built;
    }

    /**
     * {@code type.__annotations__ = ...}: the reference keeps the written dictionary under {@code
     * __annotations_cache__} and forgets the annotate function, so the next read answers what was
     * written rather than what the body could compute.
     */
    private static PyGetSetDescriptor.Setter writesAnnotations() {
        return (target, value) -> {
            if (!(target instanceof PyClass kind)) {
                throw Slots.typeError(
                        "cannot set '__annotations__' attribute of immutable type '%s'",
                        immutableName(target));
            }
            PyStr cache = PyStr.interned("__annotations_cache__");
            if (value == null) {
                // `type_del_annotations` removes the cache and the annotate function, whichever name
                // the body filed it under. A class that was never read and never written has nothing
                // to remove, and the reference reports the ordinary read failure.
                PyObject removed = kind.namespace().remove(cache);
                kind.namespace().remove(PyStr.interned("__annotate_func__"));
                kind.namespace().remove(PyStr.interned("__annotate__"));
                if (removed == null) {
                    throw Slots.attributeError("__annotations__");
                }
                return;
            }
            kind.namespace().put(cache, value);
            kind.namespace().remove(PyStr.interned("__annotate_func__"));
            kind.namespace().remove(PyStr.interned("__annotate__"));
        };
    }

    /**
     * The setter of a name that takes any value and is filed in the class's own dictionary.
     *
     * <p>{@code __doc__} and {@code __type_params__} are the two: {@code type_set_doc} and {@code
     * type_set_type_params} each ask {@link #checkSpecial} first and then hand the value to the dictionary
     * without looking at it, which is why {@code C.__doc__ = 5} succeeds and the read afterwards reports an
     * {@code int}.
     */
    private static PyGetSetDescriptor.Setter writes(String name) {
        return (target, value) -> {
            checkSpecial(target, name, value);
            file((PyClass) target, name, value);
        };
    }

    /**
     * The setter of {@code __module__}, which is the one name a class files that also takes a filing off.
     *
     * <p>{@code type_set_module} pops {@code __firstlineno__} before it stores the new module, because the
     * line number was read out of the frame that built the class under the old one — so {@code
     * C.__module__ = 'other'} leaves {@code C.__firstlineno__} asking for its AttributeError.
     */
    private static PyGetSetDescriptor.Setter writesModule() {
        return (target, value) -> {
            checkSpecial(target, "__module__", value);
            PyClass kind = (PyClass) target;
            kind.namespace().remove(PyStr.interned("__firstlineno__"));
            file(kind, "__module__", value);
        };
    }

    /**
     * The setter of the two names of identity: {@code __name__} and {@code __qualname__}.
     *
     * <p>These are the only two a class keeps out of its dictionary — {@code C.__name__} is never in {@code
     * C.__dict__}, which is why {@link #writes} cannot serve them and why their text check lives on {@link
     * PyClass} beside the fields it writes.
     */
    private static PyGetSetDescriptor.Setter writesIdentity(String name) {
        return (target, value) -> {
            checkSpecial(target, name, value);
            PyClass kind = (PyClass) target;
            if (name.equals("__name__")) {
                kind.writeName(value);
            } else {
                kind.writeQualName(value);
            }
        };
    }

    /**
     * The setter of {@code __bases__}: {@code type_set_bases}, as far as this runtime takes it.
     *
     * <p>Three answers, in CPython's order. The two refusals of {@link #checkSpecial} come first, so {@code
     * del C.__bases__} complains about an immutable type rather than about a name. A value that is not a
     * tuple is then refused by name — {@code can only assign tuple to C.__bases__, not NoneType} — and a
     * tuple that is one is handed to {@link Classes#setBases}, which is {@code type_set_bases}'s body: the
     * per-item and cycle refusals, the layout compatibility check and the recomputed order all live there.
     */
    private static PyGetSetDescriptor.Setter writesBases() {
        return (target, value) -> {
            checkSpecial(target, "__bases__", value);
            if (!(value instanceof PyTuple)) {
                throw Slots.typeError(
                        "can only assign tuple to %s.__bases__, not %s",
                        ((PyType) target).filedName(), value.getType().name());
            }
            Classes.setBases((PyClass) target, (PyTuple) value);
            InternalCapiModule.rareSetBases();
        };
    }

    /**
     * {@code check_set_special_type_attr}: the two refusals every one of {@code type}'s setters asks
     * before it looks at the value it was handed.
     *
     * <p>A type Python did not build is refused before anything else is looked at, and the same words serve
     * a delete as a write — which is why {@code del int.__name__} says {@code cannot set}. A class that is
     * asked to take one of its identity names back out is refused in the delete's own words, because {@code
     * __name__}, {@code __qualname__}, {@code __module__}, {@code __doc__}, {@code __bases__}, {@code
     * __type_params__} and {@code __firstlineno__} are a type's own rather than entries it can lose.
     */
    private static void checkSpecial(PyObject target, String name, PyObject value) {
        if (!(target instanceof PyClass)) {
            throw Slots.typeError(
                    "cannot set '%s' attribute of immutable type '%s'", name, immutableName(target));
        }
        if (value == null) {
            throw Slots.typeError(
                    "cannot delete '%s' attribute of immutable type '%s'",
                    name,
                    ((PyType) target).filedName());
        }
    }

    /** The dictionary write a setter ends with, which is {@code type_update_dict}'s own step. */
    private static void file(PyClass kind, String name, PyObject value) {
        kind.namespace().put(PyStr.interned(name), value);
    }

    /**
     * The setter of a name a class keeps in its own dictionary and can take back out again.
     *
     * <p>{@code __annotations__} is the one left here, and it shares with {@link #filesAbstractMethods()}
     * the answer that is not any other name's: a delete of a filing that is not there is the bare {@code
     * AttributeError} naming the attribute, because CPython raises it from inside the setter when {@code
     * PyDict_Pop} reports nothing removed. A write takes any value at all.
     *
     * <p>Two things set this name beside {@code __abstractmethods__} apart. {@code
     * type_set_annotations} does ask {@code type_check_modifiable}, so a built-in type is refused in the
     * usual words, and {@code __annotations__} deviates on the write: the reference interpreter puts a value
     * there under {@code __annotations_cache__} when the dictionary holds no {@code __annotations__} yet, and
     * this runtime files the name itself, so the two disagree about what a following {@code C.__dict__}
     * lists.
     */
    private static PyGetSetDescriptor.Setter files(String name) {
        return (target, value) -> {
            if (!(target instanceof PyClass kind)) {
                throw Slots.typeError(
                        "cannot set '%s' attribute of immutable type '%s'", name, immutableName(target));
            }
            fileInto(kind.namespace(), name, value);
        };
    }

    /**
     * The setter of {@code __abstractmethods__}: the one name whose writer asks no gate of the type it was
     * handed.
     *
     * <p>{@code type_set_abstractmethods} is the only one of {@code type}'s setters that does not begin with
     * {@code type_check_modifiable}, so a built-in type takes the filing too — {@code
     * type.__dict__['__abstractmethods__'].__set__(int, 1)} answers {@code None} where every other name
     * answers {@code cannot set}, and the name then reads back out of {@code int}'s own book. The delete is
     * the same function with nothing handed over and the same bare {@code AttributeError} when the book holds
     * no such name, which is why {@code del C.__abstractmethods__} on a class that never set one names the
     * attribute instead of the type.
     */
    private static PyGetSetDescriptor.Setter filesAbstractMethods() {
        return (target, value) -> {
            PyDict book = ((PyType) target).namespace();
            fileInto(book, "__abstractmethods__", value);
            // type_set_abstractmethods flips Py_TPFLAGS_IS_ABSTRACT with the filing: a class is born
            // without the bit even when its namespace already names __abstractmethods__, and only a
            // write through this setter — what abc.ABCMeta does after the class exists — sets it.
            if (target instanceof PyClass held) {
                held.markAbstract(value != null && Slots.truth(value));
            }
        };
    }

    /** The two halves every {@code files} setter ends with: take the name away, or put a value under it. */
    private static void fileInto(PyDict book, String name, PyObject value) {
        PyStr key = PyStr.interned(name);
        if (value == null) {
            if (book.remove(key) == null) {
                throw Slots.attributeError(name);
            }
            return;
        }
        book.put(key, value);
    }

    /**
     * The setter of {@code __annotate__}: the callable a class body's annotations are kept behind.
     *
     * <p>Two refusals are this name's own and are worded unlike the other names': a delete drops the
     * quotes around the name <em>and</em> comes before the immutable-type check, so {@code del
     * int.__annotate__} is refused as {@code __annotate__} rather than as {@code int}; and a value that is
     * neither callable nor {@code None} is refused before it is filed. {@code type_set_annotate} files it
     * under {@code __annotate_func__} rather than under its own name, which this runtime does not have —
     * see the {@code __annotate__} entry in the plan.
     */
    private static PyGetSetDescriptor.Setter writesAnnotate() {
        return (target, value) -> {
            if (value == null) {
                throw Slots.typeError("cannot delete __annotate__ attribute");
            }
            checkSpecial(target, "__annotate__", value);
            if (value != PyNone.INSTANCE && !Slots.isCallable(value)) {
                throw Slots.typeError("__annotate__ must be callable or None");
            }
            PyClass kind = (PyClass) target;
            kind.namespace().remove(PyStr.interned("__annotate__"));
            kind.namespace().put(PyStr.interned("__annotate_func__"), value);
            if (value != PyNone.INSTANCE) {
                // A new callable answers the next read; `None` leaves the cached dictionary alone.
                kind.namespace().remove(PyStr.interned("__annotations_cache__"));
            }
        };
    }

    /** The name the two immutable-type refusals quote, which is a built-in type's as written down. */
    private static String immutableName(PyObject target) {
        return ((PyType) target).filedName();
    }

    /**
     * {@code x.__class__ = C}: the swap {@code object}'s getset answers with, and {@code del x.__class__},
     * which no value allows.
     */
    private static void writeClass(PyObject target, PyObject value) {
        if (value == null) {
            ClassAttribute.delete();
        }
        ClassAttribute.write(target, value);
    }

    /** {@code type.__name__} and {@code type.__qualname__}, which this runtime keeps as one name. */
    private static PyObject nameOf(PyObject target) {
        return ((PyType) target).nameObject();
    }

    /** {@code type.__bases__}: the tuple of the bases the type was declared over. */
    private static PyObject basesOf(PyObject target) {
        return PyTuple.of(((PyType) target).bases());
    }

    /** {@code type.__mro__}: the same order {@code mro()} answers with, as a tuple. */
    private static PyObject mroOf(PyObject target) {
        PyType owner = (PyType) target;
        return owner.filingOrder() ? PyNone.INSTANCE : PyTuple.of(owner.mro());
    }

    /** {@code type.__base__}: the first of those, or {@code None} for {@code object} itself. */
    private static PyObject baseOf(PyObject target) {
        PyType parent = ((PyType) target).parent();
        return parent == null ? PyNone.INSTANCE : parent;
    }

    /** {@code type.__dict__}: a fresh window over the one dictionary, every time. */
    private static PyObject dictOf(PyObject target) {
        return PyMappingProxy.of(((PyType) target).namespace());
    }

    /**
     * {@code type.__annotate__}: the function 3.14 files for a class body that annotated anything.
     *
     * <p>A class Python wrote answers {@code None} when its body said nothing, because {@code type_new}
     * files the name with nothing in it; a built-in type has no such entry and says so in the words the
     * attribute lookup uses, which is what {@code int.__annotate__} is.
     */
    private static PyObject annotateOf(PyObject target) {
        PyType kind = (PyType) target;
        if (!(kind instanceof PyClass)) {
            // `type_get_annotate` reaches the name through the type's own dictionary, which a static type
            // does not carry; the reference's miss is an `AttributeError`, so `getattr(T, name, None)`
            // answers the default rather than surfacing this as a `TypeError`.
            throw Slots.attributeError(
                    "type object '%s' has no attribute '__annotate__'", kind.filedName());
        }
        // A class body may write `__annotate__` itself; it stays under that name, and the reference
        // asks for it before the compiler's `__annotate_func__` entry.
        PyObject explicit = kind.namespace().get(PyStr.interned("__annotate__"));
        if (explicit != null) {
            return explicit;
        }
        PyStr key = PyStr.interned("__annotate_func__");
        PyObject filed = kind.namespace().get(key);
        if (filed == null) {
            // The read files the empty answer, which is how a class with nothing annotated comes to
            // carry the name at all.
            kind.namespace().put(key, PyNone.INSTANCE);
            return PyNone.INSTANCE;
        }
        return filed;
    }

    /**
     * {@code type.__type_params__}: the PEP 695 parameters, which this runtime never files.
     *
     * <p>A class answers the empty tuple because no {@code class C[T]} declaration has reached the runtime,
     * and a write of anything is filed like any other name — which is what makes the read afterwards give
     * back what was written.
     */
    private static PyObject typeParamsOf(PyObject target) {
        PyObject filed =
                ((PyType) target).namespace().get(PyStr.interned("__type_params__"));
        // `type`'s own dictionary holds this getset descriptor under the same name, and reading it
        // through `type` treats `type` as an instance of itself: the descriptor has to answer its
        // getter rather than be handed back as the value.
        if (filed instanceof PyGetSetDescriptor) {
            return PyTuple.EMPTY;
        }
        return filed == null ? PyTuple.EMPTY : filed;
    }

    /**
     * {@code object.__new__(cls)}: the one class a bare {@code object} creator is allowed to make.
     *
     * <p>Four gates, then {@code object_new}'s own fifth. The four are {@code tp_new_wrapper}'s and are the
     * ones every other constructor in this file runs: {@code object} is refused for anything whose creator
     * is not {@code object_new}, which is why {@code object.__new__(int)} complains that {@code int} builds
     * its values a different way while a class Python wrote with no {@code __new__} of its own is accepted,
     * and one with a {@code __new__} of its own is accepted too — {@code slot_tp_new} is stepped over on the
     * way back, and what is left at the end of the chain is {@code object} itself.
     *
     * <p>The fifth is inside {@code object_new} and looks at the arguments. Extra ones are refused twice over,
     * and the two refusals name different classes: a value type that reached here with its own creator says
     * the sentence about {@code object.__new__} taking one argument, and a class whose {@code tp_init} is
     * still {@code object_init} says {@code Plain() takes no arguments} in the name of the class being made.
     * A class with an {@code __init__} of its own takes the extras and throws them away, which is what {@code
     * object.__new__(C, 5)} is.
     */
    private static PyObject objectNew(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = declaredClass(PyType.OBJECT, args, kwNames);
        if (Arguments.positional(args, kwNames) > 1 || hasKeywords(kwNames)) {
            if (runsPythonNew(kind)) {
                throw Slots.typeError(
                        "object.__new__() takes exactly one argument (the type to instantiate)");
            }
            if (inheritsObjectInit(kind)) {
                throw Slots.typeError("%s() takes no arguments", kind.name());
            }
        }
        if (kind.matches(PyType.BUFFERED_READER)
                || kind.matches(PyType.BUFFERED_WRITER)
                || kind.matches(PyType.BUFFERED_RANDOM)) {
            return PyBufferedReader.shell(kind);
        }
        if (kind.matches(PyType.BUFFERED_RW_PAIR)) {
            return PyBufferedRWPair.shell(kind);
        }
        if (kind.matches(PyStream.TYPE)) {
            return PyStream.shell(kind);
        }
        if (kind.matches(PyType.INCREMENTAL_NEWLINE_DECODER)) {
            return PyIncrementalNewlineDecoder.shell(kind);
        }
        if (kind.matches(PyType.IO_BASE)
                || kind.matches(PyType.RAW_IO_BASE)
                || kind.matches(PyType.BUFFERED_IO_BASE)
                || kind.matches(PyType.TEXT_IO_BASE)) {
            return new IoBases.Value(kind);
        }
        return new PyInstance(kind);
    }

    /**
     * Whether {@code tp_init} for this class is still {@code object_init}, which is what {@code object_new}
     * asks when it decides whose arity complaint to make.
     *
     * <p>The answer is the first class in the order that files an {@code __init__} at all: a class Python
     * wrote that names none is left with {@code object}'s, and one that names one has a pointer of its own
     * in the slot even when what it says is only {@code pass}.
     */
    /**
     * {@code weakref_init}: the initializer {@code weakref.ReferenceType} owns.
     *
     * <p>It accepts the arguments {@code tp_new} has already consumed and does nothing, which is what
     * makes {@code super().__init__(ob, callback)} in a subclass legal where {@code object.__init__}
     * would count the extra arguments and refuse.
     */
    private static PyObject referenceInit(PyObject[] args, String[] kwNames, String qualified) {
        return PyNone.INSTANCE;
    }

    private static boolean inheritsObjectInit(PyType kind) {
        for (PyType owner : kind.mro()) {
            PyObject filed = owner.namespace().get(PyStr.interned("__init__"));
            if (filed != null) {
                // A row built from `OBJECT_INIT` is object's own initializer however a type came to
                // hold it: `weakref.ReferenceType` files a copy, and its `tp_init` is still
                // `object_init`. Only a row with a different body gives its values their own.
                return filed instanceof Member member && member.body == OBJECT_INIT;
            }
        }
        return true;
    }

    /**
     * {@code object.__init__}, which takes its receiver and nothing else — for a class whose values the
     * default creator makes.
     *
     * <p>{@code object_init} words the refusal in the order its two branches are written. A class that
     * wrote an initializer of its own owns the {@code tp_init} slot even when all it does is pass its
     * arguments up, so asking that class for {@code object.__init__(C(), 42)} reports the call to
     * {@code object.__init__} itself. Otherwise the question is whether the class also wrote
     * {@code __new__}: a type that fills its own {@code tp_new} — every built-in here, and any class
     * that wrote {@code __new__} — takes the arguments and throws them away, while one that inherited
     * both defaults gets the refusal naming its own class, {@code C.__init__() takes exactly one
     * argument}.
     */
    private static PyObject objectInit(PyObject[] args, String[] kwNames, String qualified) {
        if (args.length > 1) {
            PyType kind = args[0].getType();
            // `object_init`'s first branch: the class wrote an initializer of its own, so the complaint
            // is about the call to `object.__init__` itself.
            if (!inheritsObjectInit(kind)) {
                throw Slots.typeError(
                        "object.__init__() takes exactly one argument (the instance to initialize)");
            }
            // The second branch: no initializer of its own and no creator of its own either, so the
            // complaint names the class whose arity the caller got wrong.
            if (!makesItsOwnValues(kind)) {
                throw Slots.typeError(
                        "%s.__init__() takes exactly one argument (the instance to initialize)",
                        kind.name());
            }
        }
        return PyNone.INSTANCE;
    }

    private static boolean makesItsOwnValues(PyType kind) {
        if (kind == PyType.OBJECT) {
            return false;
        }
        if (!(kind instanceof PyClass)) {
            return true;
        }
        // `object.__init__` asks whether this class's `tp_new` is `object.__new__`. It is not when the
        // class writes `__new__` somewhere in its mro, and it is not for a class under an immutable
        // built-in either: `int`, `str` and `tuple` already consumed the arguments being complained
        // about, which is why `Meter(5)` is fine although `Meter` inherits `object.__init__`.
        if (Specials.lookUp(kind, "__new__") != null) {
            return true;
        }
        for (PyType owner : kind.mro()) {
            if (owner == PyType.INT
                    || owner == PyType.STR
                    || owner == PyType.TUPLE
                    // `complex.__new__` reads its one or two arguments before `object.__init__` is
                    // reached, which is why `class Z(complex): pass; Z(1, 2)` is fine.
                    || owner == PyType.COMPLEX
                    // `float` and `bytes` likewise read their arguments before `object.__init__` is
                    // reached: `class F(float): pass; F(1.5)` and `class B(bytes): pass; B(b"ab")`
                    // are fine without a `__new__` of their own.
                    || owner == PyType.FLOAT
                    || owner == PyType.BYTES
                    // `frozenset.__new__` reads its one argument before `frozenset`'s absent
                    // `__init__` gives way to `object.__init__`, so `class F(frozenset): pass; F([1])`
                    // is fine. `set` and `bytearray` fill in their own initialisers and never reach
                    // `object.__init__` at all.
                    || owner == PyType.FROZENSET
                    // `array_new` consumes both arguments, so a class under `array.array` reaches
                    // `object.__init__` with nothing left for it to complain about.
                    || owner == PyType.ARRAY
                    // `mmap_new` consumes its six positional arguments and one keyword, so a class under
                    // `mmap.mmap` reaches `object.__init__` with nothing left to refuse.
                    || owner == PyType.MMAP
                    // A subclass of `SimpleNamespace` has already read its one positional argument in
                    // `namespace_init`, so `object.__init__` is not the slot that complains about it.
                    || owner == PyType.NAMESPACE
                    // A subclass of `weakref.ref` inherits a creator written in C that has already taken
                    // the object it refers to and its callback, so `object.__init__` has nothing to refuse.
                    || owner == PyType.WEAK_REFERENCE
                    // A subclass of `GenericAlias` inherits `ga_new`, which took both arguments too.
                    || owner == PyType.GENERIC_ALIAS
                    // The `_io` family builds its value in the creator this runtime hands the class
                    // (`Classes.allocate`), so `super().__init__(raw)` in a subclass reaches
                    // `object.__init__` with the arguments already consumed — `tarfile`'s
                    // `ExFileObject.__init__` and `_apple_support`'s `SystemLog.__init__` both do it.
                    || owner == PyStream.TYPE
                    || owner == PyType.BYTES_IO
                    || owner == PyType.FILE_IO
                    || owner == PyType.BUFFERED_READER
                    || owner == PyType.BUFFERED_WRITER
                    || owner == PyType.BUFFERED_RANDOM
                    // `enumerate.__new__` and `partial`'s creator read their arguments before
                    // `object.__init__` is reached, so a class under either takes extras and throws
                    // them away: `class MyEnum(enumerate): pass; MyEnum('ab')` is fine.
                    || owner == PyType.ENUMERATE
                    || owner == PyType.PARTIAL
                    // The twelve cursors build their value in their creator, which has already consumed
                    // the arguments by the time `object.__init__` is reached — so `class S(cycle): pass;
                    // S([1, 2])` is fine and `S()` reaches the cursor's own complaint instead.
                    || Classes.isCursorType(owner)) {
                return true;
            }
        }
        return false;
    }

    /** {@code object.__repr__}: the address this runtime gives a value, which is not CPython's. */
    private static PyObject objectRepr(PyObject[] args, String[] kwNames, String qualified) {
        return PyStr.of(
                "<" + args[0].getType().filedName() + " object at 0x"
                        + Long.toHexString(System.identityHashCode(args[0]))
                        + ">");
    }

    /**
     * {@code object.__eq__} and its four ordering siblings: identity, and nothing else.
     *
     * <p>{@code base_object_richcompare} answers equality out of the pointer when the two are one object and
     * <em>declines</em> it otherwise, so {@code object.__eq__(3, 4)} hands back {@code NotImplemented} beside
     * {@code 3 == 4}, which is what makes the row of {@code type(None)} and a hand-written class agree that
     * the answer to a comparison with something else is not no but not-theirs. The four orderings are declined
     * outright, and the negation is not here at all: {@code __ne__} is the one of the six that CPython routes
     * through the value's own {@code __eq__} — see {@link #objectNe}.
     */
    private static PyObject identity(PyObject[] args, CompareOp cmp) {
        boolean same = args[0] == (args.length > 1 ? args[1] : null);
        return cmp == CompareOp.EQ && same ? PyBool.TRUE : PyNotImplemented.INSTANCE;
    }

    /**
     * {@code object.__ne__}: the negation of the value's own {@code __eq__}, which is what CPython's
     * {@code object_richcompare} does for {@code Py_NE} rather than testing identity.
     *
     * <p>That delegation is what a class declaring only {@code __eq__} rides on, and what
     * {@code unittest.mock._Call} asks for outright when it writes {@code __ne__ = object.__ne__}: the answer
     * is the {@code __eq__} it wrote, inverted. Only when that {@code __eq__} declines does the negation
     * decline too, leaving the operator's identity fallback to {@link Slots#compare} — so
     * {@code object.__ne__(a, b)} answers {@code NotImplemented} for two distinct objects, while
     * {@code a != b} is still {@code True}.
     */
    private static PyObject objectNe(PyObject[] args, String[] kwNames, String qualified) {
        PyObject self = args[0];
        PyObject other = args.length > 1 ? args[1] : null;
        PyObject equal = other == null ? Slots.DECLINED : Specials.invoke(self, "__eq__", other);
        if (equal == Slots.DECLINED) {
            // No `__eq__` of its own: the identity row answers, which is a True for one object and a
            // decline for two — the negation follows it, so only the pair of them is False.
            return self == other ? PyBool.FALSE : PyNotImplemented.INSTANCE;
        }
        if (Slots.declined(equal)) {
            return PyNotImplemented.INSTANCE;
        }
        return PyBool.of(!Slots.truth(equal));
    }

    /**
     * The same six for a window, with the mapping underneath doing the comparing.
     *
     * <p>{@code mappingproxy_richcompare} hands the mapping to CPython and leaves the other window wrapped,
     * so a second window is answered by its own reflected leg: its mapping against this one's, with the
     * operator swapped. Two windows are therefore equal when their mappings are equal, not when they are
     * windows over the one dictionary, and {@code p < p} escapes that leg's wording — {@code '>'} between
     * two dicts.
     */
    private static PyObject windowed(PyObject[] args, CompareOp cmp) {
        PyObject other = args.length > 1 ? args[1] : null;
        PyObject left = window(args[0]);
        if (other instanceof PyMappingProxy proxy) {
            return proxy.richCompare(cmp.reflected(), left);
        }
        return Slots.compare(cmp, left, other);
    }

    /** The mapping a window stands for, which is the operand CPython hands to every one of its slots. */
    private static PyObject window(PyObject value) {
        return ((PyMappingProxy) value).held();
    }

    /**
     * {@code reversed(p)}: the keys from the last one written back to the first.
     *
     * <p>{@code mappingproxy_reversed} does not build a walk of its own — it calls {@code __reversed__} on
     * the mapping it stands for, so the answer is the dictionary's own reverse cursor and carries its type
     * name, its estimate and its pickle with it. The order is the mapping's insertion order, not the sorted
     * order {@code dir()} takes, which is what makes {@code list(reversed(C.__dict__))} end with the two
     * names a class body writes last.
     */
    private static PyObject reversedKeys(PyObject value) {
        return ((PyMappingProxy) value).reversedKeysIterator();
    }

    /** {@code p | q} and {@code q | p} reached as the slot: the operands the window stands for. */
    private static PyObject windowOr(PyObject[] args, String[] kwNames, String qualified) {
        return Slots.binary(BinaryOp.OR, window(args[0]), args[1]);
    }

    /** {@code p |= q}: the one in-place slot the type fills, and it only refuses. */
    private static PyObject refuseIor(PyObject[] args, String[] kwNames, String qualified) {
        throw Slots.typeError("'|=' is not supported by mappingproxy; use '|' instead");
    }

    /**
     * {@code object.__getstate__}: the instance dictionary, or {@code None} where there is nothing.
     *
     * <p>A class whose values keep names outside the dictionary — one written with {@code __slots__}, or
     * one that filed a {@code __slotnames__} list — answers a pair instead: the dictionary (or
     * {@code None}) and the slots that were filled. The names come from {@code copyreg._slotnames}, so a
     * class that declares them in the only way this runtime understands is read here the same way pickle
     * reads it.
     *
     * <p>The name in its refusals is the one {@code object.c} writes, so {@code (3).__getstate__(x=1)}
     * says {@code object.__getstate__() takes no keyword arguments} where a read of the same method reports
     * itself as {@code int.__getstate__}.
     */
    private static PyObject objectState(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        return defaultState(args[0]);
    }

    /**
     * {@code object.__format__(format_spec)}: the empty spec, and the one sentence that names the value's
     * own class.
     *
     * <p>The arity complaint is written under {@code object} however the method was reached —
     * {@code A().__format__()} says {@code object.__format__() takes exactly one argument (0 given)} —
     * because CPython's {@code object.c} names its own function there, and not the class of the value it
     * was handed. The refusal of a spec that is not text is the one exception, and writes itself
     * {@code __format__()} bare.
     */
    private static PyObject objectFormat(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.exactlyOne(qualified + "()", tail(args, kwNames), kwNames);
        PyObject spec = tail(args, kwNames)[0];
        if (!(spec instanceof PyStr)) {
            throw Slots.typeError(
                    "__format__() argument must be str, not %s", Slots.argumentName(spec));
        }
        if (((PyStr) spec).getValue().isEmpty()) {
            return PyStr.of(args[0].str());
        }
        throw Slots.typeError(
                "unsupported format string passed to %s.__format__", args[0].getType().name());
    }

    /** {@code object.__sizeof__}: this runtime has no struct, so it counts nothing. */
    private static PyObject objectSize(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        return PyInt.of(0);
    }

    /** {@code object.__dir__}: the value's own dictionary and its class's order. */
    private static PyObject objectDir(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        return nameList(Dirs.valueNames(args[0]));
    }

    /** The list a {@code __dir__} answers with, in the order the merge kept the names. */
    private static PyObject nameList(List<String> names) {
        PyObject[] items = new PyObject[names.size()];
        for (int at = 0; at < items.length; at++) {
            items[at] = PyStr.of(names.get(at));
        }
        return PyList.of(items);
    }

    /** {@code cls.__subclasses__()}: the classes that name this one among their bases. */
    private static PyObject subclasses(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        List<PyObject> children = new ArrayList<>();
        for (PyType child : PyType.children()) {
            for (PyType base : child.bases()) {
                if (base == args[0]) {
                    children.add(child);
                    break;
                }
            }
        }
        return PyList.of(children.toArray(new PyObject[0]));
    }

    /**
     * {@code mappingproxy(mapping)}: a window over the mapping that was handed over.
     *
     * <p>{@code mappingproxy_new} accepts what {@code PyMapping_Check} accepts — anything with an {@code
     * __getitem__} — but refuses the two sequences that have one without being mappings. The value kept is
     * the argument itself rather than an entries table, which is what lets a {@code ChainMap}, a {@code
     * dict} subclass with {@code __missing__} or one that overrides {@code __contains__} answer through
     * the window in its own words.
     */
    static PyObject proxyNew(PyObject[] args, String[] kwNames, String qualified) {
        int given = Arguments.positional(args, kwNames);
        if (given != 1) {
            throw Slots.typeError("mappingproxy() takes exactly one argument (%d given)", given);
        }
        PyObject argument = args[0];
        boolean mapping = PyDict.bodyOf(argument) != null
                || argument instanceof PyMappingProxy
                || Specials.member(argument.getType(), "__getitem__") != null;
        boolean sequence = argument instanceof PyList
                || argument instanceof PyListInstance
                || argument instanceof PyTuple;
        if (!mapping || sequence) {
            throw Slots.typeError(
                    "mappingproxy() argument must be a mapping, not %s",
                    argument.getType().filedName());
        }
        return PyMappingProxy.ofMapping(argument);
    }

    /**
     * {@code p.get(key[, default])}: the mapping's own {@code get}, called with the arguments as given.
     *
     * <p>{@code mappingproxy_get} calls {@code get} on the mapping rather than reading an entry, so a
     * subclass that overrides it answers and a mapping that has one but is not a dict — a {@code ChainMap}
     * — works. The default is passed only when it was given, which is what makes the mapping's own
     * arity checks the ones a caller sees.
     */
    private static PyObject proxyGet(PyObject[] args, String[] kwNames, String qualified) {
        PyObject mapping = ((PyMappingProxy) args[0]).held();
        PyObject[] rest = tail(args, kwNames);
        if (rest.length < 1 || rest.length > 2) {
            throw Slots.typeError("get() takes at least 1 argument (%d given)", rest.length);
        }
        PyObject getter = Slots.getAttr(mapping, "get");
        PyObject[] callArgs = rest.length == 2 ? rest : new PyObject[] {rest[0]};
        return Slots.call(getter, callArgs, null);
    }

    /** {@code p.keys()}, {@code p.copy()} and their siblings: the mapping's own method of that name. */
    private static PyObject proxyCall(PyObject self, String name) {
        return Slots.call(
                Slots.getAttr(((PyMappingProxy) self).held(), name), new PyObject[0], null);
    }

    /**
     * A member of the class system, named by the class it was reached through.
     *
     * <p>The name arrives rather than being read off the first argument because CPython complains under
     * the name the read gave: {@code int.mro()} takes no arguments, and the same method called the long
     * way over says {@code type.mro()}.
     */
    private interface Method {
        PyObject apply(PyObject[] args, String[] kwNames, String qualified);
    }

    /**
     * {@code tp_new_wrapper}, then {@code type_new}.
     *
     * <p>The three refusals are CPython's and they come in this order: an argument list with nothing in
     * it is not even a metatype, the first argument has to be one, and the class being built has to be a
     * subclass of the type whose dictionary holds the method — which is why {@code type.__new__(int, ...)}
     * complains about {@code int} rather than building anything.
     */
    private static PyObject newMember(PyObject[] args, String[] kwNames, String qualified) {
        if (Arguments.positional(args, kwNames) < 1) {
            throw Slots.typeError("type.__new__(): not enough arguments");
        }
        PyObject first = args[0];
        if (!(first instanceof PyType subtype)) {
            throw Slots.typeError(
                    "type.__new__(X): X is not a type object (%s)", first.getType().name());
        }
        if (!subtype.matches(PyType.TYPE)) {
            throw Slots.typeError(
                    "type.__new__(%s): %s is not a subtype of type", subtype.name(), subtype.name());
        }
        return Classes.newType(subtype, tail(args, kwNames), kwNames);
    }

    /** {@code type_init}: the argument count is the whole of what a class's own initialiser checks. */
    private static PyObject initMember(PyObject[] args, String[] kwNames, String qualified) {
        wrapperReceiver("__init__", args, kwNames);
        Classes.typeInit(tail(args, kwNames), kwNames);
        return PyNone.INSTANCE;
    }

    /** {@code type_call} for the class given as the receiver. */
    private static PyObject callMember(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = wrapperReceiver("__call__", args, kwNames);
        return Classes.typeCall(kind, tail(args, kwNames), PyBoundMethod.keywordTuple(kwNames));
    }

    /** {@code cls.mro()}: the order as a list, of the class the method was read from. */
    private static PyObject mroMember(PyObject[] args, String[] kwNames, String qualified) {
        PyType owner = (PyType) methodReceiver("mro", PyType.TYPE, args, kwNames);
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        // `mro_implementation`, not `tp_mro`: while a custom `mro` is being asked for one the order is
        // still NULL, and this is the call a custom `mro` reaches for to get the C3 answer.
        PyType[] order = owner.filingOrder()
                ? Classes.linearize(owner, PyTuple.of(owner.bases()))
                : owner.mro();
        return PyList.of(order);
    }

    /** {@code isinstance} without a hook: the walk of the order, asked of the class itself. */
    private static PyObject instanceCheck(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind =
                (PyType) methodReceiver("__instancecheck__", PyType.TYPE, args, kwNames);
        PyObject[] rest = tail(args, kwNames);
        Arguments.exactlyOne(qualified + "()", rest, kwNames);
        return PyBool.of(Classes.plainInstanceOf(kind, rest[0]));
    }

    /** {@code issubclass} without a hook: the same walk, one class against another. */
    private static PyObject subclassCheck(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = (PyType) methodReceiver("__subclasscheck__", PyType.TYPE, args, kwNames);
        PyObject[] rest = tail(args, kwNames);
        Arguments.exactlyOne(qualified + "()", rest, kwNames);
        return PyBool.of(Classes.plainSubclass(kind, rest[0]));
    }

    /**
     * {@code BaseException_new}: a value of the class given, keeping the arguments as they were given.
     *
     * <p>The refusals are {@code tp_new_wrapper}'s, in its order, and name the class whose dictionary the
     * call was made through — {@code ValueError.__new__(KeyError, 'k')} says {@code KeyError} is not a
     * subtype of {@code ValueError} rather than of {@code BaseException}. Keywords are thrown away by
     * {@code BaseException_new}, which has no table to read them against: {@code Bare.__new__(Bare, flag=1)}
     * makes a value with no arguments at all. {@code OSError_new} is the exception that has one, so the
     * same call through the {@code OSError} row refuses — under the name of the class it was handed, which
     * is why {@code OSError.__new__(Sub, 1, "a", flag=2)} says {@code Sub()} — and refuses only when the
     * class parses here: the one that defers to its own {@code __init__} is past every question {@code
     * OSError_new} asks, and comes back empty.
     */
    private static PyObject exceptionNew(
            PyType declaring, PyObject[] args, String[] kwNames) {
        int given = Arguments.positional(args, kwNames);
        PyType kind = declaredClass(declaring, args, kwNames);
        PyObject[] rest = Arrays.copyOfRange(args, 1, given);
        if (creatorOf(declaring) != ExceptionTypes.OS_ERROR) {
            return new PyBaseException(kind, rest);
        }
        if (hasKeywords(kwNames) && !PyOSError.defersToInit(kind)) {
            throw Slots.typeError("%s() takes no keyword arguments", kind.name());
        }
        return PyOSError.create(kind, rest);
    }

    /**
     * {@code BaseException_init}: the arguments of the call, taken over as the value's own.
     *
     * <p>This is the method {@code super().__init__("boom")} reaches from inside an exception class, and
     * the reason an {@code __init__} that names its own arguments still leaves {@code e.args} and
     * therefore {@code str(e)} reading what that call said rather than what the class was called with.
     */
    private static PyObject exceptionInit(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        exceptionReceiver("__init__", ExceptionTypes.BASE_EXCEPTION, args, kwNames);
        if (hasKeywords(kwNames)) {
            throw Slots.typeError("%s() takes no keyword arguments", self.getType().name());
        }
        self.setArguments(tail(args, kwNames));
        return PyNone.INSTANCE;
    }

    /**
     * {@code BaseException_with_traceback}: the same value, with a traceback attached to it.
     *
     * <p>The one argument is checked as {@code __traceback__} is and the value answers with itself,
     * which is how {@code raise e.with_traceback(tb)} keeps reporting the exception it was handed. The
     * two refusals of the argument list name the method under the name the read gave it — so {@code
     * e.with_traceback()} of a {@code ValueError} says {@code BaseException.with_traceback()}, because
     * the method form of {@code LOAD_ATTR} calls the descriptor with the receiver rather than binding it,
     * while {@code m = e.with_traceback; m()} says {@code ValueError.with_traceback()}, because that
     * {@code m} is a bound copy that reads its name off the value it was made from.
     */
    private static PyObject withTraceback(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        methodReceiver(
                                "with_traceback", ExceptionTypes.BASE_EXCEPTION, args, kwNames);
        PyObject[] rest = tail(args, kwNames);
        Arguments.exactlyOne(qualified + "()", rest, kwNames);
        self.setTraceback(rest[0]);
        return self;
    }

    /**
     * {@code BaseException_add_note}: the note the argument table already accepted, put on a list.
     *
     * <p>The table runs first, so a note that is not text is complained about before anything looks at
     * {@code __notes__} — and in its own words, naming the method bare and the value's class, with
     * {@code None} spelled as the value rather than as {@code NoneType}. Then the list is read as an
     * attribute and written back as one: nothing is missing from the value until the first note, a class
     * that files a list under the name has every one of its instances append to <em>that</em> list, and a
     * {@code __setattr__} that swallows the write loses the note exactly as CPython's does. A
     * {@code __notes__} that is there and is not a list is refused without appending, which is why the
     * check is {@code PyList_Check} and not a walk of the sequence protocol.
     */
    private static PyObject addNote(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        methodReceiver("add_note", ExceptionTypes.BASE_EXCEPTION, args, kwNames);
        PyObject[] rest = tail(args, kwNames);
        Arguments.exactlyOne(qualified + "()", rest, kwNames);
        PyObject note = rest[0];
        if (!(note instanceof PyStr)) {
            throw Slots.typeError(
                    "add_note() argument must be str, not %s",
                    note == PyNone.INSTANCE ? "None" : note.getType().name());
        }
        PyObject found = Slots.findAttr(self, "__notes__");
        PyList notes;
        if (found == null) {
            notes = PyList.empty();
            Slots.setAttr(self, "__notes__", notes);
        } else if (found instanceof PyList list) {
            notes = list;
        } else {
            throw Slots.typeError("Cannot add note: __notes__ is not a list");
        }
        notes.add(note);
        return PyNone.INSTANCE;
    }

    /**
     * {@code BaseException_reduce}: the class, the arguments, and the dictionary only where there is one.
     *
     * <p>Two shapes and no third, because the test CPython makes is of two pointers rather than of two
     * contents: a value nothing has ever been written to reduces to a pair, and one that has — or whose
     * {@code __dict__} has only ever been <em>read</em>, which is enough to fill the field — to a triple.
     * {@code OSError} rewrites the middle of the pair and leaves this rule to stand.
     */
    private static PyObject exceptionReduce(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        methodReceiver("__reduce__", ExceptionTypes.BASE_EXCEPTION, args, kwNames);
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        return self.reduced();
    }

    /**
     * {@code BaseException_setstate}: the state, written back one entry at a time.
     *
     * <p>The refusal of a state that is neither {@code None} nor a dictionary is the method's own and comes
     * before anything is looked at; after that each entry is an ordinary assignment, so every name the
     * class files a descriptor for — {@code args}, {@code __class__}, one of an {@code OSError}'s five —
     * is written through it and never lands in the dictionary beside it. That is also how a state key that
     * is not text is found out about, in the words the attribute setter keeps for the name rather than in
     * this method's.
     */
    private static PyObject exceptionSetstate(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        methodReceiver("__setstate__", ExceptionTypes.BASE_EXCEPTION, args, kwNames);
        PyObject[] rest = tail(args, kwNames);
        Arguments.exactlyOne(qualified + "()", rest, kwNames);
        self.restored(rest[0]);
        return PyNone.INSTANCE;
    }

    /**
     * {@code OSError_init}: the arguments, but only for a class that left them to be parsed here.
     *
     * <p>{@code oserror_use_init} is the whole of the method for everything else — {@code OSError} itself
     * and every one of the classes under it included, since a value of one of those was made whole by
     * {@code OSError_new}. So {@code e.__init__(2, "b")} of a plain {@code OSError} answers {@code None}
     * and changes nothing at all, and only a class that declares an {@code __init__} of its own and no
     * {@code __new__} has the call re-read the arguments and re-fill the five fields.
     */
    private static PyObject oSErrorInit(PyObject[] args, String[] kwNames, String qualified) {
        PyOSError self =
                (PyOSError) exceptionReceiver("__init__", ExceptionTypes.OS_ERROR, args, kwNames);
        if (!PyOSError.defersToInit(self.getType())) {
            return PyNone.INSTANCE;
        }
        if (hasKeywords(kwNames)) {
            throw Slots.typeError("%s() takes no keyword arguments", self.getType().name());
        }
        self.initialize(tail(args, kwNames));
        return PyNone.INSTANCE;
    }

    /**
     * {@code OSError_reduce}: the same pair or triple, over the arguments the class was really called with.
     *
     * <p>Filed under {@code OSError} rather than inherited, which is what makes the refusal of a value of
     * another family name {@code OSError} and the qualified name of the row {@code OSError.__reduce__} even
     * for a {@code FileNotFoundError}.
     */
    private static PyObject oSErrorReduce(PyObject[] args, String[] kwNames, String qualified) {
        PyOSError self =
                (PyOSError) methodReceiver("__reduce__", ExceptionTypes.OS_ERROR, args, kwNames);
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        return self.reduced();
    }

    /**
     * {@code AttributeError_init}: the arguments taken over, then the two fields the call may name.
     *
     * <p>CPython reads the names against a tuple it has just made empty, so the positionals reach {@code
     * e.args} and nothing else — {@code AttributeError('a', 1, name='n')} is a value with two arguments and
     * a name — and the sentence that refuses a name the table does not have is the C function's, not the
     * class's: a {@code class Sub(AttributeError)} called with {@code bad=1} is refused as {@code
     * AttributeError()}, the way {@code UnboundLocalError} is refused as {@code NameError()}. Both fields
     * are written from the parse either way, which is what makes {@code e.__init__('z')} clear a name the
     * value had rather than leave it standing.
     */
    private static PyObject attributeErrorInit(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        exceptionReceiver("__init__", ExceptionTypes.ATTRIBUTE_ERROR, args, kwNames);
        self.setArguments(positionalsAfterReceiver(args, kwNames));
        PyObject[] fields =
                Arguments.keywordOnly("AttributeError", args, kwNames, new String[] {"name", "obj"});
        self.writeMemberField("name", fields[0]);
        self.writeMemberField("obj", fields[1]);
        return PyNone.INSTANCE;
    }

    /** {@code NameError_init}: the arguments taken over, and the one name a call may hand with them. */
    private static PyObject nameErrorInit(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        exceptionReceiver("__init__", ExceptionTypes.NAME_ERROR, args, kwNames);
        self.setArguments(positionalsAfterReceiver(args, kwNames));
        PyObject[] fields =
                Arguments.keywordOnly("NameError", args, kwNames, new String[] {"name"});
        self.writeMemberField("name", fields[0]);
        return PyNone.INSTANCE;
    }

    /**
     * {@code StopIteration_init}: the arguments, and the value the first of them is.
     *
     * <p>Two things separate this from {@code SystemExit_init}, which reads the same arguments: the field
     * is cleared to {@code None} when the call gives nothing, so {@code e.__init__()} on a value that had a
     * value loses it, and {@code StopIteration(1, 2).value} is the one argument and not a tuple of both.
     * Keywords are refused here rather than parsed, because {@code BaseException_init} is handed the call's
     * own keyword dictionary and answers it with {@code _PyArg_NoKeywords} — under the class the value was
     * made as, which is how a subclass gets its own name in the sentence.
     */
    private static PyObject stopIterationInit(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        exceptionReceiver("__init__", ExceptionTypes.STOP_ITERATION, args, kwNames);
        PyObject[] values = positionalsAfterReceiver(args, kwNames);
        if (hasKeywords(kwNames)) {
            throw Slots.typeError("%s() takes no keyword arguments", self.getType().name());
        }
        self.setArguments(values);
        self.writeMemberField("value", values.length == 0 ? PyNone.INSTANCE : values[0]);
        return PyNone.INSTANCE;
    }

    /**
     * {@code SystemExit_init}: the arguments, and the code they add up to.
     *
     * <p>One argument is the code, more than one are the code as a tuple, and none is the case that leaves
     * the field exactly as it was — {@code SystemExit('a').__init__()} keeps {@code 'a'} where the same
     * call on a {@code StopIteration} empties it. The exit status the launcher ends with is read from the
     * arguments rather than from this field, so the two only come apart when a code is written by hand.
     */
    private static PyObject systemExitInit(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        exceptionReceiver("__init__", ExceptionTypes.SYSTEM_EXIT, args, kwNames);
        PyObject[] values = positionalsAfterReceiver(args, kwNames);
        if (hasKeywords(kwNames)) {
            throw Slots.typeError("%s() takes no keyword arguments", self.getType().name());
        }
        self.setArguments(values);
        if (values.length == 1) {
            self.writeMemberField("code", values[0]);
        } else if (values.length > 1) {
            self.writeMemberField("code", PyTuple.of(values));
        }
        return PyNone.INSTANCE;
    }

    /**
     * {@code ImportError_init}: the arguments, the three names, and the message a one-argument call is.
     *
     * <p>{@code msg} is the only field of the family filled from the arguments rather than from a name,
     * and the only one filled by an {@code if} on the count: two arguments leave it empty, which is what
     * puts {@code str(ImportError('a', 'b'))} back on {@code BaseException_str} and out of the field the
     * class files for it. The three names all take any value — the parse is {@code |$OOO}, and no
     * converter looks at what arrives — so {@code ImportError('m', name=1)} keeps the {@code 1}.
     */
    private static PyObject importErrorInit(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        exceptionReceiver("__init__", ExceptionTypes.IMPORT_ERROR, args, kwNames);
        PyObject[] values = positionalsAfterReceiver(args, kwNames);
        self.setArguments(values);
        PyObject[] fields =
                Arguments.keywordOnly(
                        "ImportError", args, kwNames, new String[] {"name", "path", "name_from"});
        self.writeMemberField("name", fields[0]);
        self.writeMemberField("path", fields[1]);
        self.writeMemberField("name_from", fields[2]);
        self.writeMemberField("msg", values.length == 1 ? values[0] : null);
        return PyNone.INSTANCE;
    }

    /**
     * {@code SyntaxError_init}: the message the first argument is, and the seven the second one iterates to.
     *
     * <p>The second argument is not read as a tuple of fields but <em>as a sequence</em> — {@code
     * PySequence_Tuple} runs first, which is why {@code SyntaxError('m', "abcd")} names {@code 'a'} as its
     * file and why {@code SyntaxError('m', 42)} is the complaint about an int not being iterable rather than
     * about a field it cannot fill. The parse that follows is {@code OOOO|OOO} with no name after the colon,
     * so its two refusals say {@code function}, and no converter looks at a value: a {@code lineno} of
     * {@code 'x'} is kept, and only the display decides that it is not a line.
     *
     * <p>Three of the seven slots are written whether the call reached them or not, which is what makes
     * {@code e.__init__('m', ('f', 1, 2, 't'))} clear an {@code end_lineno} the value had. The rule about
     * {@code end_offset} is asked after all seven are written, so a call that names the end line and no end
     * offset leaves the value holding both — and then refuses the call.
     */
    private static PyObject syntaxErrorInit(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        exceptionReceiver("__init__", ExceptionTypes.SYNTAX_ERROR, args, kwNames);
        PyObject[] values = positionalsAfterReceiver(args, kwNames);
        if (hasKeywords(kwNames)) {
            throw Slots.typeError("%s() takes no keyword arguments", self.getType().name());
        }
        self.setArguments(values);
        if (values.length >= 1) {
            self.writeMemberField("msg", values[0]);
        }
        if (values.length == 2) {
            PyObject[] info = Constructors.materialise(values[1]).toArray(new PyObject[0]);
            Arguments.parsed(info.length, 4, 7);
            self.writeMemberField("filename", info[0]);
            self.writeMemberField("lineno", info[1]);
            self.writeMemberField("offset", info[2]);
            self.writeMemberField("text", info[3]);
            self.writeMemberField("end_lineno", info.length > 4 ? info[4] : null);
            self.writeMemberField("end_offset", info.length > 5 ? info[5] : null);
            self.writeMemberField("_metadata", info.length > 6 ? info[6] : null);
            if (info.length == 5) {
                throw Slots.typeError(
                        "end_offset must be provided when end_lineno is provided");
            }
        }
        return PyNone.INSTANCE;
    }

    /**
     * {@code UnicodeEncodeError_init}, {@code UnicodeDecodeError_init} and {@code
     * UnicodeTranslateError_init}: five names in three orders.
     *
     * <p>The parse is the legacy kind, so it counts only what arrived positionally and refuses by the
     * converter that broke — {@code argument 1 must be str, not bytes} for the {@code 'U'} of a call that
     * handed over octets, {@code 'float' object cannot be interpreted as an integer} for the {@code 'n'} of
     * a call that handed over a half. {@code UnicodeTranslateError} has four arguments and no encoding at
     * all, which is why this takes the class rather than reading one table: the leaf fills four of the five
     * offsets its {@code PyMemberDef} shares, and leaves {@code encoding} exactly as it found it.
     *
     * <p>{@code BaseException_init} runs first, as it does for every class of the family, so the arguments
     * of a refused call are still the value's own — and the object a decode was handed is converted
     * <em>after</em> the five have been read, which is why a float in the {@code start} of a call whose
     * object is a string is complained about as an index rather than as a buffer.
     */
    private static PyObject unicodeErrorInit(
            PyType owner, PyObject[] args, String[] kwNames) {
        PyBaseException self = (PyBaseException) exceptionReceiver("__init__", owner, args, kwNames);
        PyObject[] values = positionalsAfterReceiver(args, kwNames);
        if (hasKeywords(kwNames)) {
            throw Slots.typeError("%s() takes no keyword arguments", self.getType().name());
        }
        self.setArguments(values);
        boolean translate = owner == ExceptionTypes.UNICODE_TRANSLATE_ERROR;
        Arguments.parsed(values.length, translate ? 4 : 5, translate ? 4 : 5);
        PyObject encoding = null;
        PyObject object;
        long start;
        long end;
        PyObject reason;
        if (translate) {
            object = Arguments.text(1, values[0]);
            start = Numbers.size(values[1]);
            end = Numbers.size(values[2]);
            reason = Arguments.text(4, values[3]);
        } else {
            boolean decode = owner == ExceptionTypes.UNICODE_DECODE_ERROR;
            encoding = Arguments.text(1, values[0]);
            object = decode ? values[1] : Arguments.text(2, values[1]);
            start = Numbers.size(values[2]);
            end = Numbers.size(values[3]);
            reason = Arguments.text(5, values[4]);
            if (decode) {
                object = octets(object);
            }
        }
        if (!translate) {
            self.writeMemberField("encoding", encoding);
        }
        self.writeMemberField("object", object);
        self.writeUnicodeRange(start, end);
        self.writeMemberField("reason", reason);
        return PyNone.INSTANCE;
    }

    /** {@code PyBytes_Check} and then {@code PyObject_GetBuffer}: the object a decode keeps. */
    private static PyObject octets(PyObject object) {
        if (object instanceof PyBytes) {
            return object;
        }
        byte[] buffered = PyMemoryView.bufferIfAny(object);
        if (buffered != null) {
            // `UnicodeDecodeError_init` copies any other buffer into a fresh bytes, so a bytearray
            // argument is kept as the bytes it exported rather than refused.
            return PyBytes.wrap(buffered);
        }
        throw Slots.typeError(
                "a bytes-like object is required, not '%s'", object.getType().name());
    }

    /**
     * {@code AttributeError_getstate}: the fields beside the dictionary, in a copy of it.
     *
     * <p>The one {@code __getstate__} the family files for itself; every other class answers with {@code
     * object}'s, which looks at nothing but the dictionary. Reading it makes no dictionary — CPython reads
     * {@code self->dict} rather than asking for the attribute — and the state is a copy of what is there,
     * so {@code e.__getstate__() is e.__dict__} is false whichever way the value was made.
     */
    private static PyObject attributeGetstate(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        methodReceiver("__getstate__", ExceptionTypes.ATTRIBUTE_ERROR, args, kwNames);
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        return self.attributeState();
    }

    /**
     * {@code AttributeError_reduce}: always three places, because the state always has the arguments in it.
     *
     * <p>{@code BaseException}'s rule of two pointers cannot be this class's: {@code self->args} is a
     * tuple even for a call that gave no arguments, so the third place is never missing and the pair is
     * never the answer.
     */
    private static PyObject attributeReduce(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        methodReceiver("__reduce__", ExceptionTypes.ATTRIBUTE_ERROR, args, kwNames);
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        return self.attributeReduced();
    }

    /**
     * {@code ImportError_reduce}: the pair when no field is set and there is nothing to restore.
     *
     * <p>The state this class hands the third place is {@code ImportError_getstate}'s answer, which {@code
     * object}'s {@code __getstate__} is not: {@code msg} never counts, and {@code name}, {@code path} and
     * {@code name_from} count only as pointers — so deleting the name the call gave takes the third place
     * away again, and a value whose dictionary was only ever read still reduces to a pair.
     */
    private static PyObject importErrorReduce(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        methodReceiver("__reduce__", ExceptionTypes.IMPORT_ERROR, args, kwNames);
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        return self.importReduced();
    }

    /** The arguments of a call to one of the family's methods, with the receiver stripped off. */
    private static PyObject[] positionalsAfterReceiver(PyObject[] args, String[] kwNames) {
        return Arrays.copyOfRange(args, 1, Arguments.positional(args, kwNames));
    }

    /**
     * {@code BaseExceptionGroup_new}: the two arguments, and then the class the value is made as.
     *
     * <p>The class argument is stripped and the keywords thrown away, exactly as {@code tp_new_wrapper}
     * and a {@code PyArg_ParseTuple} that names no keyword table do, so the call that reaches here by
     * hand is checked by {@link PyBaseExceptionGroup#create} and nothing else.
     */
    private static PyObject groupNew(PyObject[] args, String[] kwNames, String qualified) {
        int given = Arguments.positional(args, kwNames);
        if (given < 1) {
            throw Slots.typeError("BaseExceptionGroup.__new__(): not enough arguments");
        }
        PyObject first = args[0];
        if (!(first instanceof PyType kind)) {
            throw Slots.typeError(
                    "BaseExceptionGroup.__new__(X): X is not a type object (%s)",
                    first.getType().name());
        }
        if (!kind.matches(ExceptionTypes.BASE_EXCEPTION_GROUP)) {
            throw Slots.typeError(
                    "BaseExceptionGroup.__new__(%s): %s is not a subtype of BaseExceptionGroup",
                    kind.name(), kind.name());
        }
        return PyBaseExceptionGroup.create(
                kind, Arrays.copyOfRange(args, 1, given), false);
    }

    /**
     * {@code BaseExceptionGroup_init}: the keyword refusal {@code BaseException_init} does not make,
     * worded under the class the value is.
     *
     * <p>A promoted group is therefore refused as {@code ExceptionGroup() takes no keyword arguments} —
     * {@code _PyArg_NoKeywords} reads {@code Py_TYPE(self)} after {@code __new__} has already decided
     * which of the two classes the value belongs to.
     */
    private static PyObject groupInit(PyObject[] args, String[] kwNames, String qualified) {
        PyBaseException self =
                (PyBaseException)
                        exceptionReceiver(
                                "__init__", ExceptionTypes.BASE_EXCEPTION_GROUP, args, kwNames);
        if (hasKeywords(kwNames)) {
            throw Slots.typeError("%s() takes no keyword arguments", self.getType().name());
        }
        self.setArguments(tail(args, kwNames));
        return PyNone.INSTANCE;
    }

    /**
     * {@code BaseExceptionGroup_derive}: a group of this one's shape, holding the children given.
     *
     * <p>Like {@link #withTraceback} and {@link #addNote}, this family's three name themselves by the read
     * that reached them: {@code g.split()} of an {@code ExceptionGroup} complains as {@code
     * BaseExceptionGroup.split()}, which is the descriptor called with the receiver, while {@code
     * m = g.split; m()} complains as {@code ExceptionGroup.split()}, which is the bound copy naming the
     * class of what it was made from.
     */
    private static PyObject groupDerive(PyObject[] args, String[] kwNames, String qualified) {
        PyObject self =
                methodReceiver("derive", ExceptionTypes.BASE_EXCEPTION_GROUP, args, kwNames);
        PyObject[] rest = tail(args, kwNames);
        Arguments.exactlyOne(qualified + "()", rest, kwNames);
        return PyBaseExceptionGroup.derive(self, rest[0]);
    }

    /** {@code BaseExceptionGroup_split}: the two halves a clause is built out of. */
    private static PyObject groupSplit(PyObject[] args, String[] kwNames, String qualified) {
        PyObject self = methodReceiver("split", ExceptionTypes.BASE_EXCEPTION_GROUP, args, kwNames);
        PyObject[] rest = tail(args, kwNames);
        Arguments.exactlyOne(qualified + "()", rest, kwNames);
        return PyBaseExceptionGroup.split(self, rest[0]);
    }

    /** {@code BaseExceptionGroup_subgroup}: the matching half alone, or {@code None}. */
    private static PyObject groupSubgroup(PyObject[] args, String[] kwNames, String qualified) {
        PyObject self =
                methodReceiver("subgroup", ExceptionTypes.BASE_EXCEPTION_GROUP, args, kwNames);
        PyObject[] rest = tail(args, kwNames);
        Arguments.exactlyOne(qualified + "()", rest, kwNames);
        return PyBaseExceptionGroup.subgroup(self, rest[0]);
    }

    /** Whether the call named anything, which a zero-length keyword list does not. */
    private static boolean hasKeywords(String[] kwNames) {
        return kwNames != null && kwNames.length > 0;
    }

    /**
     * The exception a {@code wrapper_descriptor} of an exception family was called on.
     *
     * <p>Same two refusals as {@link #wrapperReceiver}, in the declaring type's own words: an empty
     * argument list reaches the first, and anything that is not an exception the second. The type is the
     * one holding the method, so a group's {@code __init__} complains about {@code BaseExceptionGroup}
     * even when the value it was read from is an {@code ExceptionGroup}.
     */
    private static PyObject exceptionReceiver(
            String name, PyType declaring, PyObject[] args, String[] kwNames) {
        if (Arguments.positional(args, kwNames) < 1) {
            throw Slots.typeError(
                    "descriptor '%s' of '%s' object needs an argument", name, declaring.name());
        }
        if (!declaring.instanceOf(args[0])) {
            throw Slots.typeError(
                    "descriptor '%s' requires a '%s' object but received a '%s'",
                    name, declaring.name(), args[0].getType().name());
        }
        return args[0];
    }

    /**
     * The value a {@code method_descriptor} was called on, checked against the type that declares it.
     *
     * <p>{@code Bare.with_traceback()} says the receiver is missing in the unbound method's words, and
     * {@code Bare.with_traceback("x")} that the method does not apply to what was handed over.
     */
    private static PyObject methodReceiver(
            String name, PyType declaring, PyObject[] args, String[] kwNames) {
        if (Arguments.positional(args, kwNames) < 1) {
            throw Slots.typeError("unbound method %s.%s() needs an argument", declaring.name(), name);
        }
        if (!declaring.instanceOf(args[0])) {
            throw Slots.typeError(
                    "descriptor '%s' for '%s' objects doesn't apply to a '%s' object",
                    name, declaring.name(), args[0].getType().name());
        }
        return args[0];
    }

    /**
     * {@code object.__init_subclass__}, which takes nothing.
     *
     * <p>The two refusals name the class the hook was bound to by its qualified name —
     * {@code Outer.Inner.__init_subclass__() takes no keyword arguments} — because CPython builds that
     * name from the bound class when it binds a {@code METH_CLASS} method. Reached unbound, the class
     * arrives as the first argument instead, and so does the refusal of anything that is not a class.
     */
    private static PyObject initSubclass(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = classReceiver("__init_subclass__", PyType.OBJECT, args, kwNames);
        if (hasKeywords(kwNames)) {
            throw Slots.typeError("%s.__init_subclass__() takes no keyword arguments", kind.dottedName());
        }
        int given = Arguments.positional(args, kwNames) - 1;
        if (given > 0) {
            throw Slots.typeError(
                    "%s.__init_subclass__() takes no arguments (%d given)", kind.dottedName(), given);
        }
        return PyNone.INSTANCE;
    }

    /**
     * {@code type.__prepare__(mcs, name, bases, **kwds)}: a plain dict, whatever the body asked for.
     *
     * <p>No argument is checked, because {@code type_prepare} checks none: the reference interpreter
     * answers {@code {}} for {@code type.__prepare__('s', 'n', ())} as readily as for the call the class
     * statement makes. A metaclass that wants a different namespace overrides it, and the override is what
     * a program sees.
     */
    private static PyObject prepare(PyObject[] args, String[] kwNames, String qualified) {
        return PyDict.empty();
    }

    /**
     * The class a {@code wrapper_descriptor} was called on.
     *
     * <p>An unbound one takes its receiver as an argument rather than keeping it, and these two refusals
     * are {@code supercheck}'s own: the first is what reading the argument list empty reaches, the second
     * what reaches it with anything that is not a class.
     */
    private static PyType wrapperReceiver(String name, PyObject[] args, String[] kwNames) {
        if (Arguments.positional(args, kwNames) < 1) {
            throw Slots.typeError("descriptor '%s' of 'type' object needs an argument", name);
        }
        if (!(args[0] instanceof PyType kind)) {
            throw Slots.typeError(
                    "descriptor '%s' requires a 'type' object but received a '%s'",
                    name, args[0].getType().name());
        }
        return kind;
    }

    /** The arguments a wrapper consumed its receiver from, still in vectorcall layout. */
    private static PyObject[] tail(PyObject[] args, String[] kwNames) {
        PyObject[] rest = new PyObject[args.length - 1];
        System.arraycopy(args, 1, rest, 0, rest.length);
        return rest;
    }

    /** The same argument list with {@code receiver} in front of it, which is how a bound method runs. */
    private static PyObject[] prepend(PyObject receiver, PyObject[] args) {
        PyObject[] withReceiver = new PyObject[args.length + 1];
        withReceiver[0] = receiver;
        System.arraycopy(args, 0, withReceiver, 1, args.length);
        return withReceiver;
    }

    // --- the attribute slots ---------------------------------------------------------------

    /**
     * {@code object.__getattribute__(x, name)}: the generic lookup, never a declared hook.
     *
     * <p>The name is checked before anything is read, and the read is the generic walk — not the
     * {@code PyObject_GetAttr} a slot wrapper elsewhere performs. A class that declares
     * {@code __getattribute__} and delegates to this one would otherwise come back round to itself on
     * every read; {@link PyObject#genericGetAttr} is the half that skips that lookup, and every value
     * whose type writes no hook answers through it unchanged.
     */
    private static PyObject objectGetAttribute(PyObject[] args, String[] kwNames, String qualified) {
        return args[0].genericGetAttr(attributeName(args[1]));
    }

    /**
     * {@code object.__setattr__(x, name, value)}: {@link GenericAttributes}' write, and nothing above it.
     *
     * <p>This is the reason {@code super().__setattr__(name, value)} ends rather than comes back round: the
     * method a class declares is not consulted here, so the call reaches the descriptor the class files, or
     * the dictionary, exactly once. Going through {@link Slots} instead would run the value's own {@code
     * __setattr__} again from the top of the order and recurse.
     *
     * <p>The Carlo Verre hack comes first: {@code object.__setattr__(int, 'x', 1)} is refused rather than
     * allowed to land a name in a class dictionary behind {@code type_setattro}'s back. The sentence names
     * the receiver's <em>metatype</em>, which is why a class and a {@code type} subclass both answer {@code
     * type object}.
     */
    private static PyObject objectSetAttribute(PyObject[] args, String[] kwNames, String qualified) {
        hackChecked(args[0], "__setattr__");
        GenericAttributes.write(args[0], attributeName(args[1]), args[2]);
        return PyNone.INSTANCE;
    }

    /** {@code object.__delattr__(x, name)}: the same write with the name taken back out. */
    private static PyObject objectDelAttribute(PyObject[] args, String[] kwNames, String qualified) {
        hackChecked(args[0], "__delattr__");
        GenericAttributes.delete(args[0], attributeName(args[1]));
        return PyNone.INSTANCE;
    }

    /**
     * {@code hackcheck}: the guard {@code wrap_setattr} and {@code wrap_delattr} run before handing the
     * value to the slot they wrap.
     *
     * <p>It looks for the C-level function the receiver's type actually uses for the write and refuses the
     * call when the wrapped one it is about to make would jump over an override in between — for a class,
     * {@code type_setattro}. {@code object.__getattribute__} has no such guard, since reading is the same
     * function wherever in the MRO it came from.
     */
    private static void hackChecked(PyObject receiver, String what) {
        if (receiver instanceof PyType kind) {
            throw Slots.typeError("can't apply this %s to %s object", what, kind.getType().filedName());
        }
    }

    /**
     * {@code type.__getattribute__(cls, name)}: the metatype's order, asked of the class it was given.
     *
     * <p>The receiver has to be a class before the name is read, which is why {@code type.__getattribute__
     * ('x', 'upper')} complains about the {@code str} it was handed rather than about a name {@code str}
     * does answer.
     */
    private static PyObject typeGetAttribute(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = wrapperReceiver("__getattribute__", args, kwNames);
        String attribute = attributeName(args[1]);
        // The generic half: a class whose metatype declares a hook delegates here, so this must not
        // ask the hook again.
        PyObject answer = kind.genericGetAttr(attribute);
        if (answer == Slots.DECLINED) {
            throw Slots.failedRead(
                    kind,
                    attribute,
                    "type object '%s' has no attribute '%s'",
                    kind.filedName(),
                    attribute);
        }
        return answer;
    }

    /**
     * {@code type.__setattr__(cls, name, value)}: a class's own dictionary, or the gate above it.
     *
     * <p>{@code type_setattro} checks that the type is one Python built <em>before</em> it looks at the
     * name, so {@code type.__setattr__(int, 'x', 1)} and {@code type.__setattr__(int, 3, 4)} are both
     * refused as an immutable type, the second with the name printed in its own repr — the one place in
     * this file where a non-text name reaches that far.
     *
     * <p>The write is {@link PyClass#write} rather than {@link Slots#setAttr} because this is the half with
     * no hook in it: a metaclass's {@code super().__setattr__(name, value)} has to land the name, not look
     * the metaclass's own {@code __setattr__} up again.
     */
    private static PyObject typeSetAttribute(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = wrapperReceiver("__setattr__", args, kwNames);
        if (!(kind instanceof PyClass declaring)) {
            throw Slots.typeError(
                    "cannot set %s attribute of immutable type '%s'", named(args[1]), kind.filedName());
        }
        declaring.write(attributeName(args[1]), args[2]);
        return PyNone.INSTANCE;
    }

    /** {@code type.__delattr__(cls, name)}: the delete, refused with the <em>setting</em> sentence. */
    private static PyObject typeDelAttribute(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = wrapperReceiver("__delattr__", args, kwNames);
        if (!(kind instanceof PyClass declaring)) {
            throw Slots.typeError(
                    "cannot set %s attribute of immutable type '%s'", named(args[1]), kind.filedName());
        }
        declaring.write(attributeName(args[1]), null);
        return PyNone.INSTANCE;
    }

    /** The name an attribute slot was handed: text, or CPython's refusal of anything else. */
    private static String attributeName(PyObject value) {
        if (value instanceof PyStr text) {
            return text.getValue();
        }
        throw Slots.typeError("attribute name must be string, not '%s'", value.getType().name());
    }

    /** The name as {@code type_setattro} prints it: quoted for text, and in its own repr otherwise. */
    private static String named(PyObject value) {
        return value instanceof PyStr text ? "'" + text.getValue() + "'" : text(value);
    }

    private static String text(PyObject value) {
        try {
            return Slots.repr(value);
        } catch (PyRaise refused) {
            return "<unprintable " + value.getType().name() + " object>";
        }
    }

    /**
     * {@code object.__subclasshook__}: the test {@code issubclass} lets a class answer for itself.
     *
     * <p>It declines every question, because the abstract bases that would answer it are in the standard
     * library this runtime does not import. The name in the arity complaint is the class the read bound
     * the hook to, in its dotted form: {@code Outer.Inner.__subclasshook__()}.
     */
    private static PyObject subclassHook(PyObject[] args, String[] kwNames, String qualified) {
        PyType kind = classReceiver("__subclasshook__", PyType.OBJECT, args, kwNames);
        Arguments.exactlyOne(kind.dottedName() + ".__subclasshook__()", tail(args, kwNames), kwNames);
        return PyNotImplemented.INSTANCE;
    }

    /** {@code type.__dir__(cls)}: the class's own dictionary first, and never its metatype's. */
    private static PyObject typeDir(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        return nameList(Dirs.classNames((PyType) args[0]));
    }

    /** {@code type.__sizeof__(cls)}: the size of a type this runtime has no layout for. */
    private static PyObject typeSize(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        return PyInt.of(0);
    }

    /**
     * {@code object.__reduce_ex__(protocol)}: pickle's other helper.
     *
     * <p>Below protocol two the question goes back to {@code copyreg._reduce_ex}, which is the reference's
     * own answer: it picks the {@code _reconstructor} recipe's base as the first class in the value's order
     * a class statement did not write — {@code list} for a {@code list} subclass, {@code dict} for a
     * {@code dict} one, {@code object} for a plain instance — carries that base's contents as the
     * arguments, merges the instance dictionary and the filled slots into the state, and refuses a slots
     * class that inherits {@code object.__getstate__}. Two and above answers {@code copyreg.__newobj__}
     * built here, which is where a class's own {@code __getnewargs__}/{@code __getnewargs_ex__}, its state,
     * and the items a list or dict subclass carries enter. A class that wrote its own {@code __reduce__} is
     * asked that first.
     *
     * <p>Both halves name themselves {@code object.__reduce_ex__} however they were reached:
     * {@code A().__reduce_ex__(1, 2)} says {@code object.__reduce_ex__() takes exactly one argument (2
     * given)} although {@code A().__reduce_ex__.__qualname__} is {@code A.__reduce_ex__}, because the
     * sentence is written into {@code object.c} rather than built from the value.
     */
    private static PyObject objectReduceEx(PyObject[] args, String[] kwNames, String qualified) {
        PyObject[] given = tail(args, kwNames);
        Arguments.exactlyOne(qualified + "()", given, kwNames);
        PyObject value = args[0];
        // `object___reduce_ex___impl` first reads `self.__reduce__` with ordinary attribute lookup, so
        // an instance attribute shadows the class method — `_zoneinfo.ZoneInfo.from_file` files
        // `_file_reduce` on the instance that way. It then compares the type's `__reduce__` with
        // `object.__reduce__`: only a class that overrode it makes that instance-level member the
        // answer. A class that merely inherits `object.__reduce__` keeps the new-object recipe.
        PyObject reduce = optionalAttr(value, PyStr.of("__reduce__"));
        if (reduce != null) {
            PyObject declared = Specials.member(value.getType(), "__reduce__");
            if (declared != null && declared != objectReduceRow()) {
                return Slots.call(reduce, new PyObject[0], null);
            }
        }
        return reduceRecipe(value, Numbers.cInteger(given[0]));
    }

    private static PyObject objectReduce(PyObject[] args, String[] kwNames, String qualified) {
        Arguments.none(qualified + "()", tail(args, kwNames), kwNames);
        PyObject value = args[0];
        // `object_reduce` is `_common_reduce(self, 0)` and nothing else: it does not consult the type's
        // `__reduce__` slot the way `__reduce_ex__` does, which is what lets a class define
        // `__reduce__` in terms of `object.__reduce__(self)` without recursing into itself.
        return reduceRecipe(value, 0);
    }

    /** The row {@code object.__reduce__} is filed as, which a class that inherits it must not re-call. */
    private static PyObject objectReduceRow() {
        return PyType.OBJECT.namespace().get(PyStr.interned("__reduce__"));
    }

    /**
     * The recipe for a value, by protocol: the reference reads both halves as {@code _common_reduce},
     * which hands anything below two to {@code copyreg} and everything else to {@code reduce_newobj}.
     */
    private static PyObject reduceRecipe(PyObject value, int protocol) {
        // `memory_reduce`: a window holds no state a copy could rebuild — the octets live in the
        // exporter — so the reference refuses it from the type's reduce slot, which is inherited
        // rather than filed in `memoryview.__dict__`. A row here would show up in that dict.
        if (value instanceof PyMemoryView) {
            throw Slots.typeError("cannot pickle memoryview objects");
        }
        // `_random.Random` keeps its whole state in C fields the recipe cannot describe, so the
        // reference's `object.__reduce_ex__` refuses the value itself at every protocol; the old
        // two protocols name the type by `tp_name`, the newer ones by the module-qualified file.
        PyType random = value.getType();
        if (random == PyType.RANDOM) {
            throw Slots.typeError("cannot pickle '%s' object",
                    protocol < 2 ? random.name() : random.filedName());
        }
        if (protocol < 2) {
            PyObject copyreg = Copyreg.module();
            return Slots.call(
                    copyreg.getAttr("_reduce_ex"),
                    new PyObject[] {value, PyInt.of(protocol)},
                    null);
        }
        return newObjectRecipe(value);
    }

    /**
     * {@code copyreg._reduce_ex}: the three-part recipe protocols below two are answered with.
     *
     * <p>The walk finds the first base in the order that is not a heap type, and that base supplies the
     * second argument and, called with the value, the third: {@code int(3)} for an {@code int} subclass, and
     * {@code None} when the base is {@code object}. A base that is the value's own class is a type CPython
     * compiled but this runtime can still name, and reducing one is refused in CPython's sentence. The state
     * then replaces that third argument only when it is true: the class's own {@code __getstate__} answer, or
     * the instance dictionary. A slots class whose {@code __getstate__} is still {@code object}'s is refused,
     * because below protocol two there is nowhere to put the slots half of the two-part state; the refusal
     * text differs by whether the missing name raised {@code AttributeError} or was inherited.
     *
     * <p>CPython's second break — a heap type whose {@code __new__} is a builtin bound to it — is not modelled:
     * every order this runtime builds ends in {@code object}, whose flags end the walk first.
     */
    static PyObject legacyRecipe(PyObject value, int protocol, PyObject reconstructor) {
        PyType kind = value.getType();
        PyType base = PyType.OBJECT;
        for (PyType candidate : kind.mro()) {
            if (!TypeLayout.heap(candidate)) {
                base = candidate;
                break;
            }
        }
        PyObject state;
        if (base == PyType.OBJECT) {
            state = PyNone.INSTANCE;
        } else {
            if (base == kind) {
                throw Slots.typeError("cannot pickle '%s' object", kind.name());
            }
            state = Slots.call(base, new PyObject[] {value}, null);
        }
        PyTuple args = PyTuple.of(kind, base, state);
        PyObject getstate = optionalAttr(value, PyStr.of("__getstate__"));
        boolean slots = declaredSlots(value);
        PyObject carried;
        if (getstate == Slots.DECLINED) {
            if (slots) {
                throw Slots.typeError(
                        "cannot pickle '%s' object: a class that defines __slots__ without"
                                + " defining __getstate__ cannot be pickled with protocol %d",
                        kind.name(),
                        protocol);
            }
            carried = optionalAttr(value, PyStr.of("__dict__"));
        } else {
            if (slots && Specials.member(kind, "__getstate__") == objectGetstateRow()) {
                throw Slots.typeError(
                        "a class that defines __slots__ without defining __getstate__ cannot be"
                                + " pickled");
            }
            carried = Slots.call(getstate, new PyObject[0], null);
        }
        if (carried != null && carried != Slots.DECLINED && Slots.truth(carried)) {
            return PyTuple.of(reconstructor, args, carried);
        }
        return PyTuple.of(reconstructor, args);
    }

    /** {@code getattr(self, "__slots__", None)} read for its truth, with a missing name read as None. */
    private static boolean declaredSlots(PyObject value) {
        PyObject found = optionalAttr(value, PyStr.of("__slots__"));
        return found != null && found != Slots.DECLINED && Slots.truth(found);
    }


    /**
     * The arguments a {@code __newobj__} call is made with.
     *
     * <p>A null {@code positional} is CPython's {@code args == NULL}: neither hook exists, which is a
     * different fact from a hook that answered an empty tuple — the first decides whether the state has
     * to fit {@code object}'s own layout, the second does not.
     */
    private record NewArguments(PyObject positional, PyObject keywords) {}

    /**
     * {@code reduce_newobj}: the five-part recipe above protocol two.
     *
     * <p>The new call is {@code copyreg.__newobj__(cls, *args)}, or {@code __newobj_ex__(cls, args,
     * kwargs)} when the class asked for keyword arguments; the class is always the value's own, which is
     * what lets a subclass build itself without a constructor of its own. The state is
     * {@code __getstate__}'s answer, and the last two parts carry the items of a list subclass and of a
     * dict subclass — read through {@code iter(obj)} and {@code iter(obj.items())} — so that those values
     * survive a round trip their own state could not describe.
     *
     * <p>Before any of that, a value that asked for no arguments of its own and is neither a list nor a
     * dict must carry nothing beyond {@code object}'s layout plus the fields its type declares, which is
     * the gate {@link #refuseUnpicklableLayout} applies: a {@code module}, whose struct holds two more
     * pointers, is refused here rather than turned into a recipe whose new call would fail.
     */
    private static PyObject newObjectRecipe(PyObject value) {
        PyType kind = value.getType();
        // `reduce_newobj` refuses a type whose `tp_new` is empty before it reads any hook: an iterator,
        // a descriptor or a capsule has no way to be rebuilt from arguments, so the reference says so
        // in the type's own sentence rather than going on to look the class up in a module.
        if (kind.declaresNoInstances()) {
            throw Slots.typeError("cannot pickle '%s' object", kind.filedName());
        }
        NewArguments found = newArguments(value);
        boolean listed = value instanceof PyList || value instanceof PyListInstance;
        boolean mapping = value instanceof PyDict || value instanceof PyDictInstance;
        if (found.positional() == null && !listed && !mapping) {
            refuseUnpicklableLayout(kind);
        }
        PyTuple positional = found.positional() == null ? PyTuple.EMPTY : (PyTuple) found.positional();
        PyObject state = stateOf(value);
        PyObject listitems = listed ? Slots.iterator(value) : PyNone.INSTANCE;
        PyObject dictitems =
                mapping
                        ? Slots.iterator(
                                Slots.call(
                                        Slots.getAttr(value, "items"), new PyObject[0], null))
                        : PyNone.INSTANCE;
        PyObject copyreg = Copyreg.module();
        PyObject newobj;
        PyObject newargs;
        if (found.keywords() instanceof PyDict keywords && keywords.size() > 0) {
            newobj = copyreg.getAttr("__newobj_ex__");
            newargs = PyTuple.of(kind, positional, keywords);
        } else {
            newobj = copyreg.getAttr("__newobj__");
            PyObject[] withKind = new PyObject[positional.size() + 1];
            withKind[0] = kind;
            for (int i = 0; i < positional.size(); i++) {
                withKind[i + 1] = positional.at(i);
            }
            newargs = PyTuple.of(withKind);
        }
        return PyTuple.of(newobj, newargs, state, listitems, dictitems);
    }

    /**
     * The refusal {@code object_getstate}'s {@code required} branch makes: a value with no new arguments
     * of its own, and neither a list's nor a dict's items, may only carry what {@code object}'s own layout
     * plus its type's declared fields occupy.
     *
     * <p>The reference measures that as {@code tp_basicsize} against sixteen bytes of {@code object}, one
     * pointer for a real dictionary field, one for a real weak-reference field, and one per declared slot.
     * A type whose struct holds anything more — {@code module} keeps its dictionary and weak references at
     * sixteen and forty, which is eight bytes past the allowance — has state the recipe cannot describe, so
     * {@code object.__reduce_ex__} raises before building it. The managed offsets ({@code -1} and
     * {@code -32}) are not fields of the struct and add nothing, which is why an ordinary instance of a
     * class written in Python always fits.
     */
    private static void refuseUnpicklableLayout(PyType kind) {
        int allowance = TypeLayout.basicsize(PyType.OBJECT);
        if (TypeLayout.dictoffset(kind) > 0) {
            allowance += 8;
        }
        if (TypeLayout.weakrefoffset(kind) > 0) {
            allowance += 8;
        }
        if (slotNamesDirect(kind) instanceof PyList names) {
            allowance += 8 * names.size();
        }
        if (TypeLayout.basicsize(kind) > allowance) {
            throw Slots.typeError("cannot pickle '%s' object", kind.filedName());
        }
    }

    /**
     * {@code _PyObject_GetNewArguments}: what the class wants its new call made with.
     *
     * <p>{@code __getnewargs_ex__} answers a pair — a tuple of positional arguments and a dictionary of
     * keywords — and takes precedence over {@code __getnewargs__}, which answers the positional tuple
     * alone. Neither is found through the instance dictionary or {@code __getattr__}: the reference reads
     * both with {@code _PyObject_LookupSpecial}, so a class whose {@code __getattr__} would answer any
     * name cannot pretend to have one. A hook that answers the wrong shape is refused with the
     * reference's own sentence rather than passed on to the new call.
     */
    private static NewArguments newArguments(PyObject value) {
        PyObject pairHook = specialAttr(value, "__getnewargs_ex__");
        if (pairHook != null) {
            PyObject answer = Slots.call(pairHook, new PyObject[0], null);
            if (!(answer instanceof PyTuple pair)) {
                throw Slots.typeError(
                        "__getnewargs_ex__ should return a tuple, not '%s'",
                        answer.getType().filedName());
            }
            if (pair.size() != 2) {
                throw Slots.valueError(
                        "__getnewargs_ex__ should return a tuple of length 2, not %d", pair.size());
            }
            PyObject positional = pair.at(0);
            PyObject keywords = pair.at(1);
            if (!(positional instanceof PyTuple)) {
                throw Slots.typeError(
                        "__getnewargs_ex__ should return a tuple of (args, kwargs), but args is not"
                                + " a tuple");
            }
            if (!(keywords instanceof PyDict)) {
                throw Slots.typeError(
                        "__getnewargs_ex__ should return a tuple of (args, kwargs), but kwargs is not"
                                + " a dict");
            }
            return new NewArguments(positional, keywords);
        }
        PyObject argsHook = specialAttr(value, "__getnewargs__");
        if (argsHook == null) {
            return new NewArguments(null, null);
        }
        PyObject answer = Slots.call(argsHook, new PyObject[0], null);
        if (!(answer instanceof PyTuple positional)) {
            throw Slots.typeError(
                    "__getnewargs__ should return a tuple, not '%s'",
                    answer.getType().filedName());
        }
        return new NewArguments(positional, null);
    }

    /**
     * {@code _PyObject_LookupSpecial}: the member under {@code name} read off the type, bypassing the
     * instance dictionary and any {@code __getattr__} — the lookup the reference gives the two new
     * argument hooks, so that a class which answers every name cannot claim one.
     */
    private static PyObject specialAttr(PyObject value, String name) {
        PyObject member = Specials.member(value.getType(), name);
        return member == null ? null : Descriptors.get(member, value, value.getType());
    }

    /** The {@code __getstate__} row {@code object} files, which every class inherits unchanged. */
    private static PyObject objectGetstateRow() {
        return PyType.OBJECT.namespace().get(PyStr.interned("__getstate__"));
    }

    /**
     * The state an instance contributes to its reduce recipe: its own {@code __getstate__} when the
     * class writes one, or {@code object.__getstate__}'s answer otherwise.
     *
     * <p>The two are not the same question. A class that writes {@code __getstate__} decides what its
     * copy carries — the slots test is a class whose state is a dictionary built from its slots — and
     * the recipe asks it before anything else. The inherited one answers with the instance dictionary
     * and the slots that were filled, which is what a plain instance with no attributes contributes as
     * {@code None}.
     */
    static PyObject stateOf(PyObject value) {
        PyObject getstate = Specials.member(value.getType(), "__getstate__");
        if (getstate != null && getstate != objectGetstateRow()) {
            return Slots.call(Slots.getAttr(value, "__getstate__"), new PyObject[0], null);
        }
        return defaultState(value);
    }

    /**
     * {@code object_getstate_default}: the instance dictionary and the slots that were filled.
     *
     * <p>The names the state has to carry are the ones {@code copyreg._slotnames} finds; they are read
     * one by one with {@code PyObject_GetOptionalAttr}, so a name the value does not hold is left out
     * rather than written as {@code None}. The pair is only made when at least one slot was filled — an
     * empty slots dictionary carries nothing, and the reference then answers the instance dictionary (or
     * {@code None}) alone, which is why a plain instance and one whose slots are all unset have the same
     * state.
     */
    private static PyObject defaultState(PyObject value) {
        PyObject dict = instanceDict(value);
        PyObject names = slotNames(value.getType());
        if (!(names instanceof PyList held) || held.size() == 0) {
            return dict;
        }
        PyDict slots = PyDict.empty();
        for (int i = 0; i < held.size(); i++) {
            PyObject name = held.at(i);
            PyObject found = optionalAttr(value, name);
            if (found != null) {
                slots.put(name, found);
            }
        }
        return slots.size() == 0 ? dict : PyTuple.of(dict, slots);
    }

    /** {@code object.__getstate__}'s dictionary: the non-empty instance dictionary, or {@code None}. */
    private static PyObject instanceDict(PyObject value) {
        PyObject found = optionalAttr(value, PyStr.of("__dict__"));
        return found instanceof PyDict held && held.size() > 0 ? held : PyNone.INSTANCE;
    }

    /** {@code copyreg._slotnames}: the names a class's slots carry, which the reference caches on it. */
    private static PyObject slotNames(PyType kind) {
        PyObject copyreg = Copyreg.module();
        return Slots.call(copyreg.getAttr("_slotnames"), new PyObject[] {kind}, null);
    }

    /**
     * {@code copyreg._slotnames}'s body, for the stand-in module a launcher run without a stdlib reduces
     * against.
     *
     * <p>The names come out of each class dictionary in the order rather than off the class, because a slots
     * declaration is only that class's: reading {@code C.__slots__} through attribute lookup would find a
     * base's declaration once for every class above it. A string is one name, any other value is taken as
     * the iterable CPython takes it for, and a name that starts with two underscores and does not end with
     * two is mangled with the name of the class that declared it. {@code __dict__} and {@code __weakref__}
     * are where the two storages live rather than what they are called. The answer is cached on the class as
     * {@code __slotnames__} whenever the class lets it be, which is also how a class that writes that name
     * itself answers first.
     */
    static PyObject slotNamesDirect(PyType kind) {
        PyObject cached = kind.namespace().get(PyStr.interned("__slotnames__"));
        if (cached != null && cached != PyNone.INSTANCE) {
            return cached;
        }
        PyList names = PyList.empty();
        if (Slots.findAttr(kind, "__slots__") != Slots.DECLINED) {
            for (PyType held : kind.mro()) {
                PyObject declared = held.namespace().get(PyStr.interned("__slots__"));
                if (declared == null) {
                    continue;
                }
                if (declared instanceof PyStr single) {
                    slotName(names, held, single);
                    continue;
                }
                PyObject expanded =
                        Slots.call(
                                PyRuntime.builtin("list"), new PyObject[] {declared}, null);
                if (!(expanded instanceof PyList entries)) {
                    continue;
                }
                for (int i = 0; i < entries.size(); i++) {
                    slotName(names, held, entries.at(i));
                }
            }
        }
        try {
            Slots.setAttr(kind, "__slotnames__", names);
        } catch (PyRaise refused) {
            // The reference swallows every failure here: a type that takes no attributes keeps no cache.
        }
        return names;
    }

    /** One entry of a {@code __slots__} declaration, after the two special names and the mangling. */
    private static void slotName(PyList names, PyType held, PyObject name) {
        if (name instanceof PyStr written) {
            String text = written.getValue();
            if (text.equals("__dict__") || text.equals("__weakref__")) {
                return;
            }
            if (text.startsWith("__") && !text.endsWith("__")) {
                String stripped = held.name().replaceAll("^_+", "");
                if (!stripped.isEmpty()) {
                    names.add(PyStr.interned("_" + stripped + text));
                    return;
                }
            }
            names.add(written);
            return;
        }
        names.add(name);
    }

    /** {@code PyObject_GetOptionalAttr}: the member under {@code name}, or null when it is missing. */
    private static PyObject optionalAttr(PyObject value, PyObject name) {
        if (!(name instanceof PyStr written)) {
            return null;
        }
        try {
            return Slots.findAttr(value, written.getValue());
        } catch (PyRaise refused) {
            if (refused.value().exceptionType().matches(ExceptionTypes.ATTRIBUTE_ERROR)) {
                return null;
            }
            throw refused;
        }
    }

    /**
     * The class a {@code classmethod_descriptor} was called with.
     *
     * <p>The two refusals are {@code descr_classmethod_call}'s own: the first is what an empty argument
     * list reaches, the second what reaches it with anything that is not a type — which is why the message
     * counts the class as arg 2 and names the declaring type rather than the one asked.
     */
    private static PyType classReceiver(String name, PyType declaring, PyObject[] args, String[] kwNames) {
        if (Arguments.positional(args, kwNames) < 1) {
            throw Slots.typeError(
                    "descriptor '%s' of '%s' object needs an argument", name, declaring.name());
        }
        if (!(args[0] instanceof PyType kind)) {
            throw Slots.typeError(
                    "descriptor '%s' for type '%s' needs a type, not a '%s' as arg 2",
                    name, declaring.name(), args[0].getType().filedName());
        }
        return kind;
    }

    /**
     * {@code wrapperdescr_call}'s four gates, before a slot wrapper runs.
     *
     * <p>Two of the four gates run whatever slot is being called, and the other two only for the slots that
     * count their arguments. {@code tp_init} and {@code tp_call} hand the whole argument list, keywords
     * included, to the slot they wrap, so their own wrappers never complain about how the call was written
     * or how long the list is: {@code object.__init__(3, x=1)} answers {@code None} and
     * {@code type.__init__(A, x=1)} is refused by the count the slot itself makes. What they do not escape
     * is the emptiness and the receiver check, which {@code wrapperdescr_call} runs before it has worked
     * out which slot it is calling — {@code dict.__dict__['__init__'](3)} says the {@code int} is not a
     * {@code dict} rather than reaching the {@code dict_init} that would cast it.
     *
     * <p>The order of the rest is visible and not arbitrary: the receiver comes first, because
     * {@code bytes.__dict__['__len__'](3, x=1)} complains about the {@code int} rather than about the
     * keyword, and {@code (3, 4)} complains about the {@code int} rather than about the count. The keyword
     * comes next, because {@code bytes.__dict__['__len__'](b'', x=1)} has by then nothing left to complain
     * about except how the call was written.
     *
     * <p>Every type is checked against its own values. {@code object} files the {@code tp_*} slots of
     * everything and so refuses nothing, since every value is one of its own; {@code type} files the
     * metaclass slots, which a value cannot be asked for; and {@code bytes} and {@code str} each file the
     * seventeen sequence and number slots their structs fill in, which is where the phrase "requires a
     * 'bytes' object" comes from. {@code int} files the whole of its number struct bar the in-place half,
     * and the two coercions {@code __int__} and {@code __float__} sit in the middle of that block rather
     * than at the end.
     */
    private static void wrapperCall(
            PyType declaring, String name, PyObject[] args, String[] kwNames) {
        if (Arguments.positional(args, kwNames) < 1) {
            throw Slots.typeError(
                    "descriptor '%s' of '%s' object needs an argument", name, declaring.name());
        }
        if (!declaring.instanceOf(args[0])) {
            throw Slots.typeError(
                    "descriptor '%s' requires a '%s' object but received a '%s'",
                    name, declaring.name(), args[0].getType().name());
        }
        int extra = slotExtra(name);
        if (extra < 0) {
            return;
        }
        Arguments.noWrapperKeywords(name, kwNames);
        slotArity(name, extra, Arguments.positional(args, kwNames) - 1);
    }

    /**
     * The number of arguments a slot wrapper takes besides its receiver, which is a property of the slot
     * and not of the type that files it.
     *
     * <p>{@code wrapperdescr_call} counts them before it calls anything, and the two that answer a whole
     * argument list — {@code tp_init} and {@code tp_call} — are the ones it leaves uncounted. Every other
     * slot here is {@code PyObject_} something over the receiver plus one or two arguments; only
     * {@code tp_ass_subscript} is handed two, which is why a {@code list} that was told to set an item
     * without a value counts to one and says so. The seven that answer the receiver alone are the five
     * unary number slots and the two coercions beside them: {@code wrap_unaryfunc} and {@code
     * wrap_inquirypred} both call {@code check_num_args(args, 0)}.
     *
     * <p>{@code __get__} joins the uncounted two for a different reason: {@code wrap_descr_get} counts, but
     * counts a {@code PyArg_UnpackTuple} range — one or two — and the wrapper's own message has no shape for
     * "at least" and "at most" in one sentence. The body it reaches says those two, so the count is left to
     * it. {@code __set__} is the plain case of a slot handed two: {@code wrap_descr_set} unpacks exactly
     * {@code (instance, value)} and names itself while doing it, which is what {@link #slotArity} reads.
     */
    private static int slotExtra(String name) {
        return switch (name) {
            case "__setattr__", "__setitem__", "__set__" -> 2;
            case "__init__", "__call__", "__get__" -> -1;
            case "__repr__",
                    "__str__",
                    "__hash__",
                    "__iter__",
                    "__next__",
                    "__del__",
                    "__len__",
                    "__neg__",
                    "__pos__",
                    "__abs__",
                    "__bool__",
                    "__invert__",
                    "__int__",
                    "__float__",
                    "__index__" -> 0;
            default -> 1;
        };
    }

    /**
     * {@code wrapperdescr_call}'s refusal of the wrong count.
     *
     * <p>A slot that takes only its receiver says the number bare — {@code expected 0 arguments, got 1} —
     * because there is no method name that would help. Five wrappers name themselves, and each is the
     * because of the C function behind it: {@code wrap_setattr} hands {@code PyArg_UnpackTuple} the name
     * {@code __setattr__}, {@code wrap_ass_subscript} hands it {@code __setitem__}, {@code wrap_buffer}
     * hands it {@code __buffer__}, {@code wrap_descr_set} hands it {@code __set__} and the release half of
     * the buffer protocol hands it {@code __release_buffer__}. Everything else, including the {@code
     * __delattr__} and {@code __getattribute__} that sit beside the first and the {@code __delitem__}
     * beside the second, passes no name and so prints none.
     *
     * <p>{@code __pow__} and {@code __rpow__} are the two that state a range rather than a number, because
     * {@code check_pow_args} is written for a slot that may or may not be handed a modulus: {@code
     * int.__pow__(2)} says {@code expected 1 or 2 arguments, got 0} where every other one-argument slot
     * would say {@code expected 1 argument, got 0}.
     */
    private static void slotArity(String name, int need, int got) {
        if (got == need) {
            return;
        }
        if (name.equals("__pow__") || name.equals("__rpow__")) {
            if (got >= 1 && got <= 2) {
                return;
            }
            throw Slots.typeError("expected 1 or 2 arguments, got %d", got);
        }
        String plural = need == 1 ? "" : "s";
        if (name.equals("__setattr__")
                || name.equals("__setitem__")
                || name.equals("__set__")
                || name.equals("__buffer__")
                || name.equals("__release_buffer__")) {
            throw Slots.typeError(
                    "%s expected %d argument%s, got %d", name, need, plural, got);
        }
        throw Slots.typeError("expected %d argument%s, got %d", need, plural, got);
    }

    /**
     * The names one type files, written into the one dictionary every window over it shows.
     *
     * <p>Each of the seven ways is one of CPython's: a {@code PyMethodDef} with the {@code METH_*} flag
     * that decides what binds to it, a {@code PyGetSetDef}, a {@code PyMemberDef}, or the entry a
     * {@code tp_dict} holds outright. The tables above read as those lists, in the order {@code X.__dict__}
     * shows them.
     */
    private static final class Table {

        private final PyType owner;
        private final PyDict into;

        Table(PyType owner, PyDict into) {
            this.owner = owner;
            this.into = into;
        }

        /** Whether the name is filed already, which is how a type's own {@code __doc__} survives. */
        boolean holds(String name) {
            return into.get(PyStr.interned(name)) != null;
        }

        /** An entry another part of the runtime already keeps, filed as this type's own. */
        void put(String name, PyObject entry) {
            into.put(PyStr.interned(name), entry);
        }

        /** A value the dictionary holds outright: a string, a {@code None}, a class's own constant. */
        void value(String name, PyObject entry) {
            put(name, entry);
        }

        /** {@code slot_tp_*}: the C function behind a double-underscore slot. */
        void wrapper(String name, String doc, Method body) {
            put(name, new Member(owner, name, Shape.WRAPPER, null, doc, body));
        }

        void wrapper(String name, String doc, Receiver body) {
            wrapper(name, doc, (args, kwNames, qualified) -> body.apply(args));
        }

        /** {@code slot_tp_*} over a value, and no flag: the method a value of this type answers. */
        void method(String name, String doc, Method body) {
            put(name, new Member(owner, name, Shape.METHOD, null, doc, body));
        }

        void method(String name, String doc, Receiver body) {
            method(name, doc, (args, kwNames, qualified) -> body.apply(args));
        }

        /** {@code METH_CLASS}: binds the class the read ran on, and never a value. */
        void classMethod(String name, String doc, Method body) {
            put(name, new Member(owner, name, Shape.CLASSMETHOD, null, doc, body));
        }

        /**
         * A method of a value with the {@code PyMethodDef} flags its row is registered with, which is where
         * CPython reads a table from when the sentence names none.
         */
        void method(String name, String doc, Method body, int flags) {
            put(name, new Member(owner, name, Shape.METHOD, null, doc, body, flags));
        }

        void method(String name, String doc, Receiver body, int flags) {
            method(name, doc, (args, kwNames, qualified) -> body.apply(args), flags);
        }

        /** The same over the class rather than a value: {@code METH_O|METH_CLASS}, {@code METH_NOARGS}. */
        void classMethod(String name, String doc, Method body, int flags) {
            put(name, new Member(owner, name, Shape.CLASSMETHOD, null, doc, body, flags));
        }

        /**
         * {@code {"__class_getitem__", Py_GenericAlias, METH_O|METH_CLASS, doc}}: the generic subscript a
         * collection files for {@code list[int]} and {@code dict[str, int]} to reach.
         *
         * <p>Nine types file this one row. The seven collections write their sentence as a PEP 585 note
         * rather than as clinic output, so the table is the flag's work in every one of them, which is why
         * the row is built here rather than spelled out at each of the seven; the two wrappers — {@code
         * staticmethod} and {@code classmethod}, both {@code Py_GenericAlias} over a {@code METH_O|METH_CLASS}
         * with {@code NULL} beside it — file the row with no sentence at all, which is what a null doc reads
         * as.
         */
        void genericSubscript(String doc) {
            classMethod(
                    "__class_getitem__",
                    doc,
                    (args, kwNames, qualified) -> classGetItem(owner, args, kwNames, qualified),
                    METH_O_ON_TYPE);
        }

        /**
         * The names a {@link Members} table declares, filed in the order the dictionary shows them.
         *
         * <p>A table's order is its declaration order, and the reference interpreter does not keep one
         * order: {@code bytes} files {@code maketrans} between {@code lstrip} and {@code partition}, where
         * {@link Members#names} would collect it at the tail with the names that take no receiver, and
         * {@code str} puts {@code __format__} and {@code __sizeof__} after the forty-six methods a person
         * calls. Each entry is the one {@link Members#describe} hands out, so the dictionary and a read of
         * the type hold the same object rather than two that compare equal.
         */
        void named(String... names) {
            Members methods = Members.tableOf(owner);
            for (String name : names) {
                PyObject entry = methods.describe(name);
                if (entry == Slots.DECLINED) {
                    throw Slots.runtimeError(
                            "the " + owner.name() + " table files no member named '" + name + "'");
                }
                put(name, entry);
            }
        }

        /** {@code __new__}: a plain static method in the dictionary, which is not a descriptor at all. */
        void raw(String name, String doc, Method body) {
            put(name, new Member(owner, name, Shape.RAW, null, doc, body));
        }

        /** {@code PyGetSetDef}: two C functions, the second one null where the name cannot be written. */
        void getset(String name, String doc, PyGetSetDescriptor.Getter read, PyGetSetDescriptor.Setter write) {
            put(name, new PyGetSetDescriptor(owner, name, doc, read, write));
        }

        /**
         * {@code PyMemberDef} over a field of the type's own struct.
         *
         * <p>These are the offsets whose number the caller composes: the three sizes and two offsets are
         * asked of {@link TypeLayout}, and {@code __base__} is read from the class itself. A type here is
         * a Java object rather than a {@code PyTypeObject}, so the layout the numbers describe is the
         * reference's, kept in one place.
         */
        void member(String name) {
            member(name, self -> PyInt.of(0));
        }

        void member(String name, PyMemberDescriptor.Reader read) {
            member(name, null, read, null);
        }

        /**
         * An offset the reference interpreter lets a value be written through: {@code
         * BaseException.__suppress_context__} is a {@code T_BOOL}, the exception fields a {@code
         * _Py_T_OBJECT}.
         */
        void member(
                String name,
                PyMemberDescriptor.Reader read,
                PyMemberDescriptor.Writer write) {
            member(name, null, read, write);
        }

        /**
         * The same offset with the sentence its {@code PyMemberDef} carries: the four of {@code OSError}
         * each say what they are, and {@code BaseException.__suppress_context__} says nothing.
         */
        void member(
                String name,
                String doc,
                PyMemberDescriptor.Reader read,
                PyMemberDescriptor.Writer write) {
            put(name, new PyMemberDescriptor(owner, name, doc, read, write));
        }
    }

    /** A member that takes its receiver and nothing else, which most of {@code object}'s and {@code
     * mappingproxy}'s slots do. */
    private interface Receiver {
        PyObject apply(PyObject[] args);
    }

    /**
     * How CPython keeps one of these names, which is what decides what reading it hands out.
     *
     * <p>{@link #WRAPPER} and {@link #METHOD} bind to the value — or, for a lookup over a class's
     * order, to nothing at all; {@link #CLASSMETHOD} binds to the class the lookup ran on whatever else
     * it was given; {@link #RAW} is not a descriptor and so binds nothing.
     */
    private enum Shape {
        WRAPPER,
        METHOD,
        CLASSMETHOD,
        RAW;

        /** The type of the member as its dictionary holds it. */
        PyType describing() {
            return switch (this) {
                case WRAPPER -> PyType.WRAPPER_DESCRIPTOR;
                case METHOD -> PyType.METHOD_DESCRIPTOR;
                case CLASSMETHOD -> PyType.CLASS_METHOD_DESCRIPTOR;
                case RAW -> PyType.BUILTIN_FUNCTION;
            };
        }

        /** The type of the member once a class has been bound to it. */
        PyType bound() {
            return this == WRAPPER ? PyType.METHOD_WRAPPER : PyType.BUILTIN_FUNCTION;
        }
    }

    /**
     * A member of the class system, as the type's own dictionary holds it.
     *
     * <p>Reading it is the only work {@link #asAttribute} does: everything the runtime asks of these
     * names is either this object itself or a {@link Bound} copy of it with a class attached.
     */
    private static final class Member
            extends PyObject implements Descriptors.Protocol, FunctionFields {

        private final PyType declaring;
        private final String name;
        private final Shape shape;
        private final String qualified;
        private final String doc;
        private final Method body;

        /**
         * The {@code PyMethodDef} flags CPython keeps beside this row, as far as they carry a table.
         *
         * <p>The rows written by hand rather than by clinic — {@code object}'s two hooks, the five view
         * methods of {@code mappingproxy_methods} and the seven generic subscripts — are filed with a
         * sentence that names no arguments, and the reference interpreter reads their tables out of these
         * flags. Every other row of these dictionaries is registered with a calling convention that has no
         * table to read, and is filed here as nought, which is CPython's default case.
         */
        private final int flags;

        /** {@code m_module}, which the one writable name of this type's dictionary reads and writes. */
        private PyObject module;

        Member(PyType declaring, String name, Shape shape, Method body) {
            this(declaring, name, shape, null, null, body);
        }

        /**
         * The four-argument form with the qualified name spelled out, for the one member CPython names
         * for a different class than the one holding it — {@code BaseException.__new__}, whose argument
         * table says {@code Exception.__new__}.
         */
        Member(PyType declaring, String name, Shape shape, String qualified, Method body) {
            this(declaring, name, shape, qualified, null, body);
        }

        /**
         * The full form, which also says what CPython's {@code ml_doc} for this member holds and, when
         * the name it reports is not the declaring class's, what {@code __qualname__} is.
         */
        Member(PyType declaring, String name, Shape shape, String qualified, String doc, Method body) {
            this(declaring, name, shape, qualified, doc, body, 0);
        }

        /** The same with the flag the row was registered with, for the fourteen whose text names no table. */
        Member(
                PyType declaring,
                String name,
                Shape shape,
                String qualified,
                String doc,
                Method body,
                int flags) {
            super(shape.describing());
            this.declaring = declaring;
            this.name = name;
            this.shape = shape;
            this.qualified = qualified == null ? declaring.name() + "." + name : qualified;
            this.doc = doc;
            this.body = body;
            this.flags = flags;
        }

        @Override
        public PyObject call(PyObject[] args, PyTuple kwNames) {
            String[] keywords = PyBoundMethod.keywordNames(kwNames);
            switch (shape) {
                case WRAPPER -> wrapperCall(declaring, name, args, keywords);
                // `methoddescr_call` wants its receiver among the arguments it was handed and checks it
                // before the body counts anything: `object.__dir__(x=1)` is refused as an absent argument
                // rather than as a keyword.
                case METHOD -> methodReceiver(name, declaring, args, keywords);
                // A `classmethod_descriptor` takes its class out of the argument list, and the bodies that
                // bind one ask for it themselves; `__new__` binds nothing at all.
                case CLASSMETHOD, RAW -> {}
            }
            return body.apply(args, keywords, qualified);
        }

        /** Every kind a dictionary files is callable: a slot, a method, a class method, {@code __new__}. */
        @Override
        public boolean isCallable() {
            return true;
        }

        @Override
        public PyObject asAttribute(PyObject obj, PyObject owner) {
            PyObject receiver =
                    switch (shape) {
                        case CLASSMETHOD -> owner;
                        case RAW -> null;
                        // A read off the class hands back the row itself, which is what both `method_get`
                        // (Objects/descrobject.c:138) and `wrapperdescr_get` (`:204`) answer before they ask
                        // `descr_check` anything; a read off a value has to pass that check first.
                        case WRAPPER, METHOD -> obj == null ? null : checked(obj);
                    };
            return receiver == null ? this : new Bound(declaring, name, shape, body, receiver, doc, flags);
        }

        /**
         * {@code descr_check} (`:80`): a row binds only to a value of the class that files it.
         *
         * <p>The name the complaint quotes is the row's plain {@code ml_name} rather than its qualified
         * one, and both classes are quoted by {@code tp_name}, which is the whole name of a named sequence.
         * The test is {@code PyObject_TypeCheck}, which walks the value's own MRO and never asks a
         * metaclass, so a subclass of the filing class passes and a class handed as its own receiver does
         * not: {@code bytes.__len__.__get__(bytes)} names the receiver's type as {@code type}.
         */
        private PyObject checked(PyObject receiver) {
            if (!declaring.instanceOf(receiver)) {
                throw Slots.typeError(
                        "descriptor '%s' for '%s' objects doesn't apply to a '%s' object",
                        name, declaring.filedName(), receiver.getType().filedName());
            }
            return receiver;
        }

        @Override
        public PyObject getAttr(String attribute) {
            return switch (attribute) {
                case "__name__" -> PyStr.of(name);
                case "__qualname__" -> PyStr.of(qualified);
                case "__doc__" -> PyNativeFunction.docOf(name, doc);
                // Each of these texts is CPython's ml_doc for the row: the argument table, the rule under
                // it, then the sentence. The two reads are the two knives of typeobject.c run in opposite
                // directions over that rule, so a row whose clinic block named no sentence reads None for
                // __doc__ and keeps its table, and a row registered by hand — object's two hooks, the five
                // mappingproxy views and the seven __class_getitem__s — has a sentence and no table, so its
                // __doc__ is that whole text and its table comes from the METH_NOARGS or METH_O|METH_CLASS
                // the row carries, which is the short form the reference reads for the same fourteen names.
                case "__text_signature__" ->
                        PyNativeFunction.signatureOfMethod(declaring, name, doc, flags);
                case "__self__" -> shape == Shape.RAW ? declaring : Slots.DECLINED;
                case "__objclass__" -> shape == Shape.RAW ? Slots.DECLINED : declaring;
                // No `__get__` here: the three descriptor kinds each file the slot as their own
                // `wrapper_descriptor`, installed by `add_operators` over their filled
                // `tp_descr_get`, so the read of `bytes.hex.__get__` walks to that row and answers a
                // method-wrapper. `__new__` is the shape with no such row anywhere on its way — a
                // `builtin_function_or_method` is not a descriptor at all — and it is refused by the
                // missing name rather than by this switch.
                default -> Slots.DECLINED;
            };
        }

        @Override
        public PyObject functionSelf() {
            // Only `__new__` is a builtin_function_or_method at all; the three descriptor shapes keep
            // their own names for the declaring class and answer none of this dictionary's rows.
            return shape == Shape.RAW ? declaring : null;
        }

        @Override
        public Object functionDefinition() {
            return body;
        }

        @Override
        public PyObject moduleValue() {
            return module;
        }

        @Override
        public void writeModule(PyObject value) {
            module = value;
        }

        @Override
        public boolean eq(PyObject other) {
            // One member per name, shared by every read, so `type.__call__ is Meta.__call__` holds.
            return other == this;
        }

        @Override
        public long hash() {
            return System.identityHashCode(this);
        }

        @Override
        public String repr() {
            String owner = declaring.name();
            return switch (shape) {
                case WRAPPER -> "<slot wrapper '" + name + "' of '" + owner + "' objects>";
                case METHOD -> "<method '" + name + "' of '" + owner + "' objects>";
                case CLASSMETHOD -> "<method '" + name + "' of '" + owner + "' objects>";
                // CPython names the type of the receiver here, and a class's own type is `type` however
                // far down the exception hierarchy the static method sits.
                case RAW -> "<built-in method " + name + " of type object>";
            };
        }
    }

    /**
     * The same member with a class attached to it, which is what a read through a value's type hands out.
     *
     * <p>A fresh object every time, as CPython's {@code PyCFunction_NewEx} is: {@code int.mro is int.mro}
     * is false, and the argument the class supplies at the call is the receiver the body would otherwise
     * have been given by hand.
     */
    private static final class Bound extends PyObject implements FunctionFields {

        private final PyType declaring;
        private final String name;
        private final Shape shape;
        private final Method body;
        private final PyObject receiver;
        private final String doc;
        private final int flags;

        /** {@code m_module}, writable through this type's dictionary and nothing else. */
        private PyObject module;

        /** Whether the method form of {@code LOAD_ATTR} is the one holding this copy. */
        private final boolean leftUnbound;

        Bound(
                PyType declaring,
                String name,
                Shape shape,
                Method body,
                PyObject receiver,
                String doc,
                int flags) {
            this(declaring, name, shape, body, receiver, doc, flags, false);
        }

        Bound(
                PyType declaring,
                String name,
                Shape shape,
                Method body,
                PyObject receiver,
                String doc,
                int flags,
                boolean leftUnbound) {
            super(shape.bound());
            this.declaring = declaring;
            this.name = name;
            this.shape = shape;
            this.body = body;
            this.receiver = receiver;
            this.doc = doc;
            this.flags = flags;
            this.leftUnbound = leftUnbound;
        }

        /**
         * The copy the method form hands to {@code CALL}.
         *
         * <p>A {@code method_descriptor} is the one member CPython leaves unbound there — it puts the
         * descriptor and the receiver on the stack together — so a refusal made during that call is written
         * under the class that declares the method. Every other kind is already bound by the read, and a
         * read of {@code int.mro} or {@code e.args} gives the same answer either way.
         */
        @Override
        PyObject methodForm() {
            return shape == Shape.METHOD && !leftUnbound
                    ? new Bound(declaring, name, shape, body, receiver, doc, flags, true)
                    : this;
        }

        @Override
        public PyObject call(PyObject[] args, PyTuple kwNames) {
            String[] keywords = PyBoundMethod.keywordNames(kwNames);
            // The receiver reported by `__self__` and the one the body reads are two questions: a
            // method found on a built-in base that a Python class derives from was written against
            // the base's own value shape, and `adaptedFor` says what that is. It is also what keeps
            // `super().__setitem__(key, value)` from coming back to the override it started in.
            PyObject written =
                    receiver == null ? null : receiver.adaptedFor(declaring);
            PyObject[] withReceiver = prepend(written, args);
            if (shape == Shape.WRAPPER) {
                wrapperCall(declaring, name, withReceiver, keywords);
            }
            return body.apply(withReceiver, keywords, qualifiedName());
        }

        @Override
        public boolean isCallable() {
            return true;
        }

        /**
         * The name the arity complaint and {@code __qualname__} both use.
         *
         * <p>CPython's {@code meth_get__qualname__} reads the class of whatever the method bound to: a
         * value's own class, so {@code E("x").with_traceback} says {@code E.with_traceback} even though
         * {@code BaseException} is what declares the method, or the class itself when the receiver is one.
         * A bound wrapper is the exception — it keeps the name of the type that declares the slot, which
         * is why {@code Plain.__call__.__qualname__} is {@code type.__call__} while {@code C.mro} of a
         * class {@code C} is {@code C.mro}. The copy the method form of {@code LOAD_ATTR} leaves unbound is
         * the other exception, and only a call ever sees that name.
         */
        private String qualifiedName() {
            if (leftUnbound) {
                return declaring.name() + "." + name;
            }
            String owner =
                    shape == Shape.WRAPPER
                            ? declaring.name()
                            : receiver instanceof PyType kind
                                    ? kind.dottedName()
                                    : receiver.getType().dottedName();
            return owner + "." + name;
        }

        @Override
        public PyObject getAttr(String attribute) {
            return switch (attribute) {
                case "__name__" -> PyStr.of(name);
                case "__qualname__" -> PyStr.of(qualifiedName());
                case "__self__" -> receiver;
                // A bound row is cut from the same text as the descriptor it came from: CPython hands the
                // slot's own name and docstring to the same two reads, so `().__lt__.__doc__` is the
                // sentence and `().__lt__.__text_signature__` the table the unbound row reports.
                case "__doc__" -> PyNativeFunction.docOf(name, doc);
                case "__text_signature__" ->
                        PyNativeFunction.signatureOfMethod(declaring, name, doc, flags);
                // Only a bound slot wrapper keeps the type that declared its slot: CPython reads the class
                // out of the wrapper record a method-wrapper still points at, and a built-in method bound
                // to a value — `b''.upper`, `bytes.fromhex` — has no such record to read.
                case "__objclass__" ->
                        shape == Shape.WRAPPER ? declaring : Slots.DECLINED;
                default -> Slots.DECLINED;
            };
        }

        @Override
        public PyObject functionSelf() {
            return receiver;
        }

        @Override
        public Object functionDefinition() {
            return body;
        }

        @Override
        public PyObject moduleValue() {
            return module;
        }

        @Override
        public void writeModule(PyObject value) {
            module = value;
        }

        @Override
        public boolean eq(PyObject other) {
            // CPython's method_compare: the method it wraps and the object it wrapped, both by identity.
            // So two reads of the same member off the same value answer equal without being one object —
            // `named.split == named.split` is true and `named.split is named.split` is false, because
            // each read makes a fresh bound copy the way PyCFunction_NewEx does.
            return other instanceof Bound bound
                    && bound.declaring == declaring
                    && bound.name.equals(name)
                    && bound.receiver == receiver;
        }

        @Override
        public long hash() {
            // Consonant with eq above, which compares the receiver by identity: the hash must not ask
            // the receiver for its own, or `hash([].__add__)` would fail the way `hash([])` does.
            // CPython's method-wrapper hashes the object rather than what it points at, which is what
            // test_method_wrapper pins down when it hashes a list's __add__.
            return name.hashCode() * 31L + System.identityHashCode(receiver);
        }

        @Override
        public String repr() {
            return shape == Shape.WRAPPER
                    ? "<method-wrapper '" + name + "' of " + receiver.getType().name() + " object>"
                    : "<built-in method " + name + " of " + receiver.getType().name() + " object>";
        }
    }
}
