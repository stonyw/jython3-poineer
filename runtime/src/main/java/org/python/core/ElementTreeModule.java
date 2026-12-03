package org.python.core;

import java.util.Map;

/**
 * {@code _elementtree}: the accelerator module {@code xml.etree.ElementTree} imports when it exists.
 *
 * <p>In the reference this is a C extension whose types live outside Python's class hierarchy. A JVM has
 * no C extension ABI, so the types here are heap types that <em>inherit</em> the implementation
 * {@code Lib/xml/etree/ElementTree.py} has just written, and the accelerator adds only the observable
 * differences a C type has: the class objects themselves are immutable, an element refuses {@code del},
 * an element can be restored from a pickled state, an iterator reports its own type instead of a
 * generator's, and a parser that never ran {@code __init__} answers {@code ValueError} rather than
 * {@code AttributeError}.
 *
 * <p>Building the classes by inheritance is what keeps the two modules interchangeable: a pickled
 * element names {@code xml.etree.ElementTree.Element}, and both implementations resolve that name to
 * whichever class the importing module published, so a tree written by one can be read by the other.
 * It is also why this module can only be built while {@code xml.etree.ElementTree} is executing: the
 * statement {@code from _elementtree import *} at the end of that file is what asks for this module,
 * and the classes to inherit from exist by then.
 */
final class ElementTreeModule {

    /** The name this module reports, and the one its types report in refusals they raise. */
    private static final String MODULE = "_elementtree";

    /** The module whose classes these stand in for, and the name they report from {@code __module__}. */
    private static final String ELEMENT_TREE = "xml.etree.ElementTree";

    /** The classes this module publishes; built once, on the first import. */
    private static PyClass elementType;

    private static PyClass treeBuilderType;

    private static PyClass xmlParserType;

    /** The iterator type is not published, only reached through {@code type(elem.iter())}. */
    private static PyClass elementIteratorType;

    /** The bases whose Python methods the accelerator's classes inherit and delegate to. */
    private static PyObject baseElement;

    private static PyObject baseTreeBuilder;

    private static PyObject baseXmlParser;

    private ElementTreeModule() {}

    // --- module building ---------------------------------------------------------------------

    /**
     * Build the module, reading the classes to accelerate out of the module being imported.
     *
     * <p>Normally {@code xml.etree.ElementTree} runs first and asks for this module at the end, so the
     * classes to inherit from exist by then. A program may also import {@code _elementtree} on its own —
     * {@code test.support.import_fresh_module} does exactly that, importing each fresh name before the
     * module it was asked for — and then that file has not run yet. In that case this module is filed
     * half-built, carrying only {@code _set_factories}, so the file's own
     * {@code from _elementtree import _set_factories} resolves to it; the file is imported, and the
     * accelerated names are then written back into its globals, which is where its star import would
     * have put them. The reference needs neither step because its C types exist before any Python file
     * runs; here the types are subclasses of classes that file defines.
     */
    static PyModule newModule() {
        PyModule module = new PyModule(MODULE);
        module.set("_set_factories", PyNativeFunction.positional("_set_factories",
                ElementTreeModule::setFactories).moduleNamed(MODULE));
        PyDict modules = PyRuntime.moduleTable();
        PyObject key = PyStr.interned(ELEMENT_TREE);
        PyObject tree = modules.get(key);
        if (tree == PyNone.INSTANCE) {
            throw Slots.importError("_elementtree requires the xml.etree.ElementTree module");
        }
        boolean bootstrapped = tree == null;
        if (bootstrapped) {
            modules.put(PyStr.interned(MODULE), module);
            try {
                tree = PyRuntime.importModule(ELEMENT_TREE);
            } catch (RuntimeException failure) {
                modules.remove(PyStr.interned(MODULE));
                throw failure;
            }
        }
        baseElement = Slots.getAttr(tree, "Element");
        baseTreeBuilder = Slots.getAttr(tree, "TreeBuilder");
        baseXmlParser = Slots.getAttr(tree, "XMLParser");

        PyObject element = elementType();
        PyObject subElement =
                new PyNativeFunction("SubElement", ElementTreeModule::subElement).moduleNamed(MODULE);
        PyObject treeBuilder = treeBuilderType();
        PyObject xmlParser = xmlParserType();
        // The exception is the module's own class, not an accelerated one: the reference re-exports the
        // same object the Python module defined, and every parser raised through either name is caught
        // by the same clause.
        PyObject parseError = Slots.getAttr(tree, "ParseError");
        module.set("Element", element);
        module.set("SubElement", subElement);
        module.set("TreeBuilder", treeBuilder);
        module.set("XMLParser", xmlParser);
        module.set("ParseError", parseError);
        if (bootstrapped) {
            // The file imported this module while it held only `_set_factories`, so its globals still
            // point at the Python classes. Bind what its star import would have bound.
            Slots.setAttr(tree, "Element", element);
            Slots.setAttr(tree, "SubElement", subElement);
            Slots.setAttr(tree, "TreeBuilder", treeBuilder);
            Slots.setAttr(tree, "XMLParser", xmlParser);
            Slots.setAttr(tree, "ParseError", parseError);
        }
        PyRuntime.markBuiltIn(module, MODULE);
        return module;
    }

    /**
     * The two factories {@code TreeBuilder} uses when it makes a comment or a processing instruction
     * and the caller passed none, answering the pair it replaced.
     *
     * <p>The reference keeps them in a C static because its {@code TreeBuilder} is a C type, and
     * returns the previous pair so a caller can put them back. The {@code TreeBuilder} here is the
     * Python one, whose defaults are the module's own {@code Comment} and {@code ProcessingInstruction}
     * — the same two names this is called with — so storing them records the contract without moving
     * the values: a lookup still resolves to the module globals, which is also what makes a later
     * rebinding of those globals visible, as it is in the reference.
     */
    private static PyObject setFactories(PyObject[] args) {
        Arguments.exactly("_set_factories", args, null, 2);
        PyObject replacedComment = commentFactory;
        PyObject replacedInstruction = piFactory;
        commentFactory = args[0];
        piFactory = args[1];
        return PyTuple.of(replacedComment, replacedInstruction);
    }

    private static PyObject commentFactory = PyNone.INSTANCE;

    private static PyObject piFactory = PyNone.INSTANCE;

    // --- Element -----------------------------------------------------------------------------

    private static synchronized PyClass elementType() {
        if (elementType == null) {
            PyDict namespace = classNamespace("Element");
            namespace.put(PyStr.interned("__init__"),
                    PyNativeFunction.method("__init__", ElementTreeModule::elementInit));
            namespace.put(PyStr.interned("__delattr__"),
                    PyNativeFunction.method("__delattr__", ElementTreeModule::elementDelattr));
            namespace.put(PyStr.interned("__setstate__"),
                    PyNativeFunction.method("__setstate__", ElementTreeModule::elementSetstate));
            namespace.put(PyStr.interned("__deepcopy__"),
                    PyNativeFunction.method("__deepcopy__", ElementTreeModule::elementDeepcopy));
            namespace.put(PyStr.interned("remove"),
                    PyNativeFunction.method("remove", ElementTreeModule::elementRemove));
            namespace.put(PyStr.interned("iter"),
                    PyNativeFunction.method("iter", ElementTreeModule::elementIter));
            namespace.put(PyStr.interned("__sizeof__"),
                    PyNativeFunction.method("__sizeof__", ElementTreeModule::elementSizeof));
            elementType = Classes.declare("Element", PyTuple.of(baseElement), namespace, PyType.TYPE,
                    new PyObject[0], null);
            elementType.immutable();
        }
        return elementType;
    }

    /**
     * {@code Element(tag, /, attrib=None, **extra)}, which the reference parses with the argument
     * count measured on the positional tuple and with every extra keyword becoming an attribute.
     *
     * <p>{@code attrib} may also be given by name until a second positional argument supplies it; from
     * then on a keyword of that name is just another attribute called {@code attrib}.
     */
    private static PyObject elementInit(PyObject[] args, String[] kwNames) {
        int keywords = kwNames == null ? 0 : kwNames.length;
        int positional = args.length - keywords;
        if (positional < 2) {
            throw Slots.typeError("Element() takes at least 1 argument (%d given)", positional - 1);
        }
        if (positional > 3) {
            throw Slots.typeError("Element() takes at most 2 arguments (%d given)", positional - 1);
        }
        PyObject self = args[0];
        PyObject tag = args[1];
        PyObject supplied = positional == 3 ? args[2] : null;
        PyDict extra = PyDict.empty();
        boolean suppliedByKeyword = false;
        for (int i = 0; i < keywords; i++) {
            if (supplied == null && kwNames[i].equals("attrib")) {
                supplied = args[positional + i];
                suppliedByKeyword = true;
            } else {
                extra.put(PyStr.interned(kwNames[i]), args[positional + i]);
            }
        }
        PyDict attrib = PyDict.empty();
        if (supplied != null) {
            if (!Classes.instanceOf(supplied, PyType.DICT)) {
                throw Slots.typeError(suppliedByKeyword ? "attrib must be dict, not %s"
                        : "Element() argument 2 must be dict, not %s",
                        Slots.argumentName(supplied));
            }
            attrib = copyOfDict(supplied);
        }
        for (Map.Entry<PyObject, PyObject> entry : extra.getItems().entrySet()) {
            attrib.put(entry.getKey(), entry.getValue());
        }
        Slots.setAttr(self, "tag", tag);
        Slots.setAttr(self, "attrib", attrib);
        Slots.setAttr(self, "text", PyNone.INSTANCE);
        Slots.setAttr(self, "tail", PyNone.INSTANCE);
        Slots.setAttr(self, "_children", PyList.empty());
        return PyNone.INSTANCE;
    }

    /**
     * {@code Element.__sizeof__}: the size {@code _elementtree.c}'s {@code element_sizeof} reports.
     *
     * <p>{@code ElementObject} is a header plus five pointers ({@code 56} bytes without the
     * collector's header, which {@code sys.getsizeof} adds back), and the lazily allocated
     * {@code ElementObjectExtra} adds {@code 64} as soon as the element has attributes or children.
     * The reference keeps the first four children in that struct; past four, {@code element_resize}'s
     * list growth allocates a separate array and its whole allocation is counted. Text and tail live
     * in the main struct and add nothing.
     */
    private static PyObject elementSizeof(PyObject[] args, String[] kwNames) {
        if (args.length != 1) {
            throw Slots.typeError("Element.__sizeof__() takes no arguments (%d given)",
                    args.length - 1);
        }
        PyObject self = args[0];
        int attributes = Slots.getAttr(self, "attrib") instanceof PyDict dict ? dict.size() : 0;
        int children = Slots.getAttr(self, "_children") instanceof PyList list ? list.size() : 0;
        int result = 56;
        if (attributes > 0 || children > 0) {
            result += 64;
        }
        if (children > 4) {
            int allocated = 4;
            while (allocated < children) {
                int length = allocated + 1;
                allocated = length + (length >> 3) + (length < 9 ? 3 : 6);
            }
            result += allocated * 8;
        }
        return PyInt.of(result);
    }

    /**
     * {@code remove(subelement)}: the first child that compares equal, or a refusal.
     *
     * <p>The reference walks its own child array and stops as soon as the comparison has thrown the
     * array away — an element's {@code __eq__} that clears the parent makes the remaining children
     * unreachable, and the reference reports "not found" rather than removing from a detached array.
     * The same walk over {@code _children} reproduces that: a replacement list means the loop ends
     * where the array would have become {@code NULL}.
     */
    private static PyObject elementRemove(PyObject[] args, String[] kwNames) {
        if (args.length != 2) {
            throw Slots.typeError("Element.remove() takes exactly one argument (%d given)",
                    args.length - 1);
        }
        PyObject self = args[0];
        PyObject subelement = args[1];
        if (!Classes.instanceOf(subelement, elementType)) {
            throw Slots.typeError("Element.remove() argument must be an Element, not %s",
                    Slots.argumentName(subelement));
        }
        PyList children = childrenOf(self);
        int found = -1;
        for (int i = 0;; i++) {
            if (childrenOf(self) != children || i >= children.size()) {
                break;
            }
            PyObject child = children.at(i);
            if (child == subelement || Slots.compareTrue(CompareOp.EQ, child, subelement)) {
                found = i;
                break;
            }
        }
        if (found < 0) {
            throw Slots.valueError("Element.remove(x): element not found");
        }
        // The reference checks once more before deleting: a match found on the last comparison may
        // have been followed by the comparison clearing or truncating the array, and then there is
        // nothing left to remove — the call still counts as having found it.
        if (childrenOf(self) != children || found >= children.size()) {
            return PyNone.INSTANCE;
        }
        children.delItem(PyInt.of(found));
        return PyNone.INSTANCE;
    }

    /**
     * {@code __deepcopy__(memo)}: copy this element and everything under it.
     *
     * <p>The reference does this in C so that a child whose own {@code __deepcopy__} mutates the
     * parent's children cannot make the copy walk off its array: the loop re-reads the child count
     * every turn and stops when the array itself is gone. Both cases are reproduced here.
     */
    private static PyObject elementDeepcopy(PyObject[] args, String[] kwNames) {
        if (args.length != 2) {
            throw Slots.typeError("Element.__deepcopy__() takes exactly one argument (%d given)",
                    args.length - 1);
        }
        PyObject self = args[0];
        if (!(args[1] instanceof PyDict memo)) {
            throw Slots.typeError("memo must be dict, not %s", Slots.argumentName(args[1]));
        }
        PyObject tag = deepcopyOf(Slots.getAttr(self, "tag"), memo);
        PyObject attribValue = Slots.getAttr(self, "attrib");
        PyObject attrib = attribValue instanceof PyDict dict && dict.size() > 0
                ? deepcopyOf(attribValue, memo)
                : PyDict.empty();
        PyObject made = Slots.call(Slots.findAttr(PyType.OBJECT, "__new__"),
                new PyObject[] {self.getType()}, null);
        Slots.setAttr(made, "tag", tag);
        Slots.setAttr(made, "attrib", attrib);
        Slots.setAttr(made, "text", deepcopyOf(Slots.getAttr(self, "text"), memo));
        Slots.setAttr(made, "tail", deepcopyOf(Slots.getAttr(self, "tail"), memo));
        PyList children = childrenOf(self);
        PyList copied = PyList.empty();
        for (int i = 0;; i++) {
            if (childrenOf(self) != children || i >= children.size()) {
                break;
            }
            PyObject child = deepcopyOf(children.at(i), memo);
            if (!Classes.instanceOf(child, elementType)) {
                throw Slots.typeError("expected an Element, not \"%s\"",
                        Slots.argumentName(child));
            }
            copied.add(child);
        }
        Slots.setAttr(made, "_children", copied);
        return made;
    }

    /** A C element owns no dictionary, so there is nothing an attribute deletion could remove. */
    private static PyObject elementDelattr(PyObject[] args, String[] kwNames) {
        throw Slots.attributeError("can't delete element attribute");
    }

    /**
     * Restore an element from the mapping {@code __getstate__} answers.
     *
     * <p>The reference checks the mapping and the two members that have a shape — {@code attrib} must
     * be a dict, {@code _children} a list of elements — before touching the element, and the tests for
     * this module run that check with deliberately wrong values.
     */
    private static PyObject elementSetstate(PyObject[] args, String[] kwNames) {
        if (args.length != 2) {
            throw Slots.typeError("Element.__setstate__() takes exactly one argument (%d given)",
                    args.length - 1);
        }
        PyObject self = args[0];
        if (!(args[1] instanceof PyDict state)) {
            throw Slots.typeError("state must be a dict");
        }
        PyObject tag = state.get(PyStr.interned("tag"));
        if (tag != null) {
            Slots.setAttr(self, "tag", tag);
        }
        PyObject attrib = state.get(PyStr.interned("attrib"));
        if (attrib != null) {
            if (!Classes.instanceOf(attrib, PyType.DICT)) {
                throw Slots.typeError("attrib must be dict");
            }
            Slots.setAttr(self, "attrib", attrib);
        }
        PyObject text = state.get(PyStr.interned("text"));
        if (text != null) {
            Slots.setAttr(self, "text", text);
        }
        PyObject tail = state.get(PyStr.interned("tail"));
        if (tail != null) {
            Slots.setAttr(self, "tail", tail);
        }
        PyObject children = state.get(PyStr.interned("_children"));
        if (children != null) {
            if (!(children instanceof PyList list)) {
                throw Slots.typeError("_children must be list");
            }
            for (PyObject child : list.getItems()) {
                if (!Classes.instanceOf(child, elementType)) {
                    throw Slots.typeError("cannot serialize non-element object %s",
                            Slots.argumentName(child));
                }
            }
            Slots.setAttr(self, "_children", children);
        }
        return PyNone.INSTANCE;
    }

    /**
     * {@code iter(tag=None)}, which answers the module's iterator type rather than a generator.
     *
     * <p>Only the type differs from the implementation in {@code ElementTree.py}: the walk itself is
     * the same pre-order one, kept here as an explicit stack so it sees mutations the way the C
     * iterator does — a child appended after the iterator was made is still visited.
     */
    private static PyObject elementIter(PyObject[] args, String[] kwNames) {
        int keywords = kwNames == null ? 0 : kwNames.length;
        int positional = args.length - keywords;
        if (positional > 2) {
            throw Slots.typeError("iter() takes at most 2 arguments (%d given)", positional - 1);
        }
        PyObject self = args[0];
        PyObject tag = PyNone.INSTANCE;
        if (positional == 2) {
            tag = args[1];
        }
        for (int i = 0; i < keywords; i++) {
            if (!kwNames[i].equals("tag")) {
                throw Slots.typeError("iter() got an unexpected keyword argument '%s'", kwNames[i]);
            }
            if (positional == 2) {
                throw Slots.typeError("iter() got multiple values for argument 'tag'");
            }
            tag = args[positional + i];
        }
        if (tag instanceof PyStr text && text.getValue().equals("*")) {
            tag = PyNone.INSTANCE;
        }
        PyObject made = Slots.call(Slots.findAttr(PyType.OBJECT, "__new__"),
                new PyObject[] {elementIteratorType()}, null);
        Slots.setAttr(made, "_tag", tag);
        PyList stack = PyList.empty();
        stack.add(PyTuple.of(self, PyInt.ZERO, PyBool.FALSE));
        Slots.setAttr(made, "_stack", stack);
        return made;
    }

    // --- SubElement --------------------------------------------------------------------------

    /**
     * {@code SubElement(parent, tag, attrib=None, /, **extra)}.
     *
     * <p>The reference parses {@code attrib} as positional-or-keyword until a third positional
     * argument is given, at which point a keyword of the same name joins the other extra keywords and
     * is written as an attribute called {@code attrib}. The two cases are reproduced here because a
     * caller written against the C module can reach either one.
     */
    private static PyObject subElement(PyObject[] args, String[] kwNames) {
        int keywords = kwNames == null ? 0 : kwNames.length;
        int positional = args.length - keywords;
        if (positional < 2) {
            throw Slots.typeError("SubElement() takes at least 2 arguments (%d given)", positional);
        }
        if (positional > 3) {
            throw Slots.typeError("SubElement() takes at most 3 arguments (%d given)", positional);
        }
        PyObject parent = args[0];
        PyObject tag = args[1];
        PyObject supplied = positional == 3 ? args[2] : null;
        PyDict extra = PyDict.empty();
        boolean suppliedByKeyword = false;
        for (int i = 0; i < keywords; i++) {
            if (supplied == null && kwNames[i].equals("attrib")) {
                supplied = args[positional + i];
                suppliedByKeyword = true;
            } else {
                extra.put(PyStr.interned(kwNames[i]), args[positional + i]);
            }
        }
        PyDict attrib = PyDict.empty();
        if (supplied != null) {
            if (!Classes.instanceOf(supplied, PyType.DICT)) {
                throw Slots.typeError(suppliedByKeyword ? "attrib must be dict, not %s"
                        : "SubElement() argument 3 must be dict, not %s",
                        Slots.argumentName(supplied));
            }
            attrib = copyOfDict(supplied);
        }
        for (Map.Entry<PyObject, PyObject> entry : extra.getItems().entrySet()) {
            attrib.put(entry.getKey(), entry.getValue());
        }
        PyObject element = Slots.call(Slots.getAttr(parent, "makeelement"),
                new PyObject[] {tag, attrib}, null);
        Slots.call(Slots.getAttr(parent, "append"), new PyObject[] {element}, null);
        return element;
    }

    // --- TreeBuilder -------------------------------------------------------------------------

    private static synchronized PyClass treeBuilderType() {
        if (treeBuilderType == null) {
            PyDict namespace = classNamespace("TreeBuilder");
            treeBuilderType = Classes.declare("TreeBuilder", PyTuple.of(baseTreeBuilder), namespace,
                    PyType.TYPE, new PyObject[0], null);
            treeBuilderType.immutable();
        }
        return treeBuilderType;
    }

    // --- XMLParser ---------------------------------------------------------------------------

    private static synchronized PyClass xmlParserType() {
        if (xmlParserType == null) {
            PyDict namespace = classNamespace("XMLParser");
            namespace.put(PyStr.interned("__getattr__"),
                    PyNativeFunction.method("__getattr__", ElementTreeModule::parserGetattr));
            namespace.put(PyStr.interned("feed"),
                    PyNativeFunction.method("feed", ElementTreeModule::parserFeed));
            namespace.put(PyStr.interned("close"),
                    PyNativeFunction.method("close", ElementTreeModule::parserClose));
            namespace.put(PyStr.interned("_parse_whole"),
                    PyNativeFunction.method("_parse_whole", ElementTreeModule::parserParseWhole));
            namespace.put(PyStr.interned("_setevents"),
                    PyNativeFunction.method("_setevents", ElementTreeModule::parserSetEvents));
            xmlParserType = Classes.declare("XMLParser", PyTuple.of(baseXmlParser), namespace,
                    PyType.TYPE, new PyObject[0], null);
            xmlParserType.immutable();
        }
        return xmlParserType;
    }

    /** {@code entity} and {@code target} are members a C parser answers {@code None} for until set. */
    private static PyObject parserGetattr(PyObject[] args, String[] kwNames) {
        String name = nameOf(args[1]);
        if (name.equals("entity") || name.equals("target")) {
            return PyNone.INSTANCE;
        }
        throw Slots.attributeError("'XMLParser' object has no attribute '%s'", name);
    }

    /**
     * The C parser's own refusal when {@code __init__} was never run; its methods all answer this.
     *
     * <p>A C parser carries its expat pointer in the struct, so "not initialized" is a null member and
     * not a missing attribute. The Python class records the same fact by writing {@code _parser} into
     * the instance dictionary, and that dictionary is what this reads: looking the name up through the
     * attribute protocol would reach this class's own {@code __getattr__} and report the absence as an
     * {@code AttributeError}, which is the one answer the reference does not give here.
     */
    private static void requireInitialized(PyObject self) {
        PyDict dictionary = self instanceof PyInstance value ? value.instanceDict() : null;
        if (dictionary == null || dictionary.get(PyStr.interned("_parser")) == null) {
            throw Slots.valueError("XMLParser.__init__() wasn't called");
        }
    }

    private static PyObject parserFeed(PyObject[] args, String[] kwNames) {
        requireInitialized(args[0]);
        return callBase(baseXmlParser, "feed", args);
    }

    private static PyObject parserClose(PyObject[] args, String[] kwNames) {
        requireInitialized(args[0]);
        return callBase(baseXmlParser, "close", args);
    }

    private static PyObject parserSetEvents(PyObject[] args, String[] kwNames) {
        if (args.length < 1) {
            throw Slots.typeError("XMLParser._setevents() takes at least 2 arguments (0 given)");
        }
        requireInitialized(args[0]);
        return callBase(baseXmlParser, "_setevents", args);
    }

    /**
     * {@code _parse_whole(file)}: read in 64 KiB blocks, feed each as it arrives, and close.
     *
     * <p>{@code ElementTree.parse} prefers this over its own read loop when the parser has it, so it
     * has to accept exactly what that loop accepted: a file whose {@code read} answers text or bytes,
     * with an empty block or any other kind of value ending the stream. Text blocks reach the parser
     * as text, which is what makes a document read from a decoded source keep its own characters
     * rather than being interpreted through the encoding its declaration names.
     */
    private static PyObject parserParseWhole(PyObject[] args, String[] kwNames) {
        if (args.length != 2) {
            throw Slots.typeError("XMLParser._parse_whole() takes exactly one argument (%d given)",
                    args.length - 1);
        }
        PyObject self = args[0];
        requireInitialized(self);
        PyObject read = Slots.getAttr(args[1], "read");
        while (true) {
            PyObject block = Slots.call(read, new PyObject[] {PyInt.of(65536)}, null);
            boolean empty = block instanceof PyStr text ? text.getValue().isEmpty()
                    : block instanceof PyBytes data ? data.size() == 0
                    : true;
            if (empty) {
                break;
            }
            callBase(baseXmlParser, "feed", new PyObject[] {self, block});
        }
        return callBase(baseXmlParser, "close", new PyObject[] {self});
    }

    // --- the iterator type -------------------------------------------------------------------

    private static synchronized PyClass elementIteratorType() {
        if (elementIteratorType == null) {
            PyDict namespace = PyDict.empty();
            namespace.put(PyStr.interned("__module__"), PyStr.of(MODULE));
            namespace.put(PyStr.interned("__qualname__"), PyStr.of("_element_iterator"));
            namespace.put(PyStr.interned("__new__"),
                    PyNativeFunction.method("__new__", ElementTreeModule::iteratorNew));
            namespace.put(PyStr.interned("__iter__"),
                    PyNativeFunction.method("__iter__", ElementTreeModule::iteratorIter));
            namespace.put(PyStr.interned("__next__"),
                    PyNativeFunction.method("__next__", ElementTreeModule::iteratorNext));
            // A C iterator cannot be copied or pickled; without this a heap type's values would be,
            // because they have a dictionary and a resolvable class name.
            namespace.put(PyStr.interned("__reduce__"),
                    PyNativeFunction.method("__reduce__", ElementTreeModule::iteratorReduce));
            elementIteratorType = Classes.declare("_element_iterator", PyTuple.of(PyType.OBJECT),
                    namespace, PyType.TYPE, new PyObject[0], null);
            elementIteratorType.immutable();
        }
        return elementIteratorType;
    }

    private static PyObject iteratorNew(PyObject[] args, String[] kwNames) {
        throw Slots.typeError("cannot create '%s._element_iterator' instances", MODULE);
    }

    private static PyObject iteratorIter(PyObject[] args, String[] kwNames) {
        return args[0];
    }

    /**
     * The next element in pre-order, from a stack of {@code (element, next child, already yielded)}.
     *
     * <p>A frame answers its element once, then descends into its children in order; when it runs out
     * it is popped. Reading {@code _children} afresh on every step is what lets a tree grow or shrink
     * while the iterator is alive, which is what the reference's iterator observes too.
     */
    private static PyObject iteratorNext(PyObject[] args, String[] kwNames) {
        PyObject self = args[0];
        PyObject tag = Slots.getAttr(self, "_tag");
        PyList stack = (PyList) Slots.getAttr(self, "_stack");
        while (stack.size() > 0) {
            int top = stack.size() - 1;
            PyTuple frame = (PyTuple) stack.at(top);
            PyObject element = frame.at(0);
            int index = ((PyInt) frame.at(1)).getValue().intValue();
            boolean yielded = ((PyBool) frame.at(2)).getValue();
            if (!yielded) {
                stack.setItem(PyInt.of(top), PyTuple.of(element, PyInt.of(index), PyBool.TRUE));
                if (tag == PyNone.INSTANCE
                        || Slots.compareTrue(CompareOp.EQ, tag, Slots.getAttr(element, "tag"))) {
                    return element;
                }
                continue;
            }
            PyList children = (PyList) Slots.getAttr(element, "_children");
            if (index < children.size()) {
                stack.setItem(PyInt.of(top),
                        PyTuple.of(element, PyInt.of(index + 1), PyBool.TRUE));
                stack.add(PyTuple.of(children.at(index), PyInt.ZERO, PyBool.FALSE));
                continue;
            }
            stack.delItem(PyInt.of(top));
        }
        throw PyRaise.of(new PyBaseException(ExceptionTypes.STOP_ITERATION, new PyObject[0]));
    }

    private static PyObject iteratorReduce(PyObject[] args, String[] kwNames) {
        throw Slots.typeError("cannot pickle '%s._element_iterator' object", MODULE);
    }

    // --- helpers -----------------------------------------------------------------------------

    private static PyDict classNamespace(String qualName) {
        PyDict namespace = PyDict.empty();
        namespace.put(PyStr.interned("__module__"), PyStr.of(ELEMENT_TREE));
        namespace.put(PyStr.interned("__qualname__"), PyStr.of(qualName));
        return namespace;
    }

    /** {@code dict(value)}, which copies a dict or a dict subclass into a plain dict. */
    private static PyDict copyOfDict(PyObject value) {
        return (PyDict) Slots.call(PyType.DICT, new PyObject[] {value}, null);
    }

    /**
     * The list an element keeps its children in.
     *
     * <p>The reference reads a child count off its own struct; here the list is read afresh for every
     * check so that a replacement — which is what {@code clear()} does — is visible as the array having
     * gone away.
     */
    private static PyList childrenOf(PyObject element) {
        return (PyList) Slots.getAttr(element, "_children");
    }

    /** {@code copy.deepcopy(value, memo)}, the helper the reference calls through its cached import. */
    private static PyObject deepcopyOf(PyObject value, PyObject memo) {
        PyObject deepcopy = Slots.getAttr(PyRuntime.importModule("copy"), "deepcopy");
        return Slots.call(deepcopy, new PyObject[] {value, memo}, null);
    }

    /** Call the Python implementation's method of this name with {@code self} still first. */
    private static PyObject callBase(PyObject base, String name, PyObject[] args) {
        return Slots.call(Slots.findAttr(base, name), args, null);
    }

    private static String nameOf(PyObject value) {
        if (value instanceof PyStr text) {
            return text.getValue();
        }
        throw Slots.typeError("attribute name must be string, not %s", Slots.argumentName(value));
    }
}
