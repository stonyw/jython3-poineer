package org.python.front.native314;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.python.core.BinaryOp;
import org.python.core.CompareOp;
import org.python.core.Opcodes;
import org.python.core.PyBool;
import org.python.core.PyBytes;
import org.python.core.PyComplex;
import org.python.core.PyEllipsis;
import org.python.core.PyFloat;
import org.python.core.PyFrozenSet;
import org.python.core.PyInt;
import org.python.core.PyNone;
import org.python.core.PyObject;
import org.python.core.PyRuntime;
import org.python.core.PyStr;
import org.python.core.PyTuple;

/**
 * Compiles a native parse tree into a {@link NativeCode}.
 *
 * <p>Slice 5a covers expressions, assignments, control flow and plain function definitions. A name
 * is looked up through the symbol table built by {@link Symtable}: at module level through
 * {@code LOAD_NAME}/{@code STORE_NAME}, inside a function through the fast-local, dereference or
 * global opcode the symbol's scope selects.
 *
 * <p>Everything outside that list is refused with a {@link CompileError} naming the construct and
 * slice 5b, rather than guessed at.
 */
public final class Compiler {

    private static final int CO_OPTIMIZED = 0x1;
    private static final int CO_NEWLOCALS = 0x2;
    private static final int CO_VARARGS = 0x4;
    private static final int CO_VARKEYWORDS = 0x8;
    private static final int CO_NESTED = 0x10;
    private static final int CO_GENERATOR = 0x20;
    private static final int CO_COROUTINE = 0x80;
    private static final int CO_ASYNC_GENERATOR = 0x200;
    private static final int CO_HAS_DOCSTRING = 0x4000000;

    private static final int SET_FUNCTION_DEFAULTS = 1;
    private static final int SET_FUNCTION_KWDEFAULTS = 2;
    private static final int SET_FUNCTION_CLOSURE = 8;
    private static final int SET_FUNCTION_ANNOTATE = 16;

    private static final int INTRINSIC_PRINT = 1;
    private static final int INTRINSIC_IMPORT_STAR = 2;
    private static final int INTRINSIC_LIST_TO_TUPLE = 6;
    private static final int INTRINSIC_UNARY_POSITIVE = 5;
    private static final int INTRINSIC_STOPITERATION_ERROR = 3;
    private static final int INTRINSIC_ASYNC_GEN_WRAP = 4;

    /** {@code CALL_INTRINSIC_2 1}: turns the group and the list of parts into what to reraise. */
    private static final int INTRINSIC_PREP_RERAISE_STAR = 1;
    private static final int INTRINSIC_TYPEVAR_WITH_BOUND = 2;
    private static final int INTRINSIC_TYPEVAR_WITH_CONSTRAINTS = 3;
    private static final int INTRINSIC_SET_FUNCTION_TYPE_PARAMS = 4;
    private static final int INTRINSIC_SET_TYPEPARAM_DEFAULT = 5;
    private static final int INTRINSIC_TYPEVAR = 7;
    private static final int INTRINSIC_PARAMSPEC = 8;
    private static final int INTRINSIC_TYPEVARTUPLE = 9;
    private static final int INTRINSIC_SUBSCRIPT_GENERIC = 10;
    private static final int INTRINSIC_TYPEALIAS = 11;

    /** Bit 4 of a {@code COMPARE_OP} argument: the comparison's result is replaced by its truth value. */
    private static final int COMPARE_BOOL = 16;

    private static final int LOAD_SPECIAL_ENTER = 0;
    private static final int LOAD_SPECIAL_EXIT = 1;
    private static final int LOAD_SPECIAL_AENTER = 2;
    private static final int LOAD_SPECIAL_AEXIT = 3;

    /** Hidden fast local that carries a {@code return} value across {@code finally}/{@code with}. */
    private static final String RETURN_TEMP = ".native_return";

    /** Hidden fast local holding one pattern-matching capture until the whole pattern has matched. */
    private static final String CAPTURE_TEMP = ".native_cap.";

    /** Hidden fast locals a mapping pattern with {@code **rest} uses for its keys and values. */
    private static final String MATCH_KEYS_TEMP = ".native_match_keys";

    private static final String MATCH_VALS_TEMP = ".native_match_vals";

    /** Hidden fast local holding the copy a mapping pattern with {@code **rest} deletes keys from. */
    private static final String MATCH_REST_TEMP = ".native_match_rest";

    /** One scope's code, its symbol entry and the slot each local gets. */
    private final class Scope {
        final Scope parent;
        final Symtable.Entry entry;
        final boolean module;
        final boolean classBody;
        final boolean annotationScope;
        final boolean typeParamsScope;
        final boolean typeParamValueScope;
        final boolean canSeeClassScope;
        final String qualName;
        final CodeBuilder builder = new CodeBuilder();
        final List<String> varNames = new ArrayList<>();
        final List<String> cellVars = new ArrayList<>();
        final List<String> freeVars = new ArrayList<>();
        final Map<String, Integer> slots = new HashMap<>();
        /**
         * Free variables whose name is also a fast local here, which only happens in an annotate
         * function: its parameter is filed as {@code .format} and emitted as {@code format}, and a
         * closure the annotations name can carry the same spelling. The two boxes need distinct slots.
         */
        final Map<String, Integer> freeSlots = new HashMap<>();
        final Set<Symtable.Entry> usedFunctions =
                Collections.newSetFromMap(new IdentityHashMap<>());
        /** {@code self.X = ...} names this class body saw, for {@code __static_attributes__}. */
        final Set<String> staticAttributes = new LinkedHashSet<>();
        /** The entry each definition node already owns; a {@code finally} body is compiled twice. */
        final Map<Ast, Symtable.Entry> entryByNode = new IdentityHashMap<>();
        /** The annotation block each definition node already owns, and whether it was resolved. */
        final Map<Ast, Symtable.Entry> annotationByNode = new IdentityHashMap<>();
        final Set<Ast> annotationResolved =
                Collections.newSetFromMap(new IdentityHashMap<>());

        Scope(Scope parent, Symtable.Entry entry, String qualName, List<Object> body) {
            this.parent = parent;
            this.entry = entry;
            this.module = entry.type == Symtable.MODULE_BLOCK;
            this.classBody = entry.type == Symtable.CLASS_BLOCK;
            this.annotationScope = entry.type == Symtable.ANNOTATION_BLOCK;
            this.typeParamsScope = entry.type == Symtable.TYPE_PARAMETERS_BLOCK;
            this.typeParamValueScope =
                    entry.type == Symtable.TYPE_ALIAS_BLOCK
                            || entry.type == Symtable.TYPE_VARIABLE_BLOCK;
            this.canSeeClassScope = entry.canSeeClassScope;
            this.qualName = qualName;
            collectSymbols(body);
        }

        private void collectSymbols(List<Object> body) {
            varNames.addAll(entry.varnames);
            if (annotationScope) {
                // The symbol table spells the annotate function's format parameter ".format";
                // CPython emits it as the ordinary parameter name "format".
                varNames.replaceAll(name -> name.equals(".format") ? "format" : name);
            }
            for (Map.Entry<String, Integer> symbol : entry.symbols.entrySet()) {
                String name = symbol.getKey();
                int scope = (symbol.getValue() >> 12) & 0xF;
                boolean freeClass = (symbol.getValue() & Symtable.DEF_FREE_CLASS) != 0;
                if (freeClass && !freeVars.contains(name)) {
                    // `dictbytype(..., FREE, DEF_FREE_CLASS, ...)`: a name a nested scope closes over
                    // is a free variable of this block even when this block's own lookup goes to the
                    // class namespace or the globals. That is how a generator expression inside a
                    // method's annotation reaches the type parameter while `y: T` beside it still
                    // reads the class attribute: the annotate function carries T's cell for the
                    // generator, and its own load of T stays a class-dict-or-globals one.
                    freeVars.add(name);
                }
                if (classBody && freeClass) {
                    // A class body that also binds a name the enclosing function owns keeps the
                    // assignment in the class dictionary (STORE_NAME) but still needs the enclosing
                    // cell: a comprehension in the body and any method that closes over the name
                    // reach it as a free variable. CPython lists it in co_freevars, not co_varnames.
                    continue;
                }
                if (scope == Symtable.LOCAL) {
                    if (annotationScope && name.equals(".format")) {
                        continue;
                    }
                    // Module and class scopes only reach a fast slot for inlined comprehension
                    // targets, but giving every local a slot keeps the target lookup trivial.
                    if (!varNames.contains(name)) {
                        varNames.add(name);
                    }
                } else if (scope == Symtable.CELL) {
                    cellVars.add(name);
                } else if (scope == Symtable.FREE) {
                    if (!freeVars.contains(name)) {
                        freeVars.add(name);
                    }
                }
                if ((symbol.getValue() & Symtable.DEF_COMP_CELL) != 0
                        && !cellVars.contains(name)) {
                    // A comprehension's iteration target that something inside the comprehension
                    // closes over stays a fast local of the enclosing scope, but CPython also makes
                    // it a cell so the closure can reach it: it is listed in both co_varnames and
                    // co_cellvars and gets a MAKE_CELL in the prologue.
                    cellVars.add(name);
                }
            }
            if (classBody && entry.needsClassClosure) {
                if (!cellVars.contains("__class__")) {
                    cellVars.add(0, "__class__");
                }
            }
            if (classBody && entry.needsClassdict && !cellVars.contains("__classdict__")) {
                cellVars.add("__classdict__");
            }
            if (classBody && entry.hasConditionalAnnotations
                    && !cellVars.contains("__conditional_annotations__")) {
                cellVars.add("__conditional_annotations__");
            }
            if (entry.type == Symtable.FUNCTION_BLOCK && !varNames.contains(RETURN_TEMP)) {
                varNames.add(RETURN_TEMP);
            }
            for (String name : entry.shadowTargets) {
                // An inlined comprehension's target gets its own fast local even where this block
                // only reaches the name as a global; the loop saves and restores it, so the
                // global itself is untouched.
                if (!varNames.contains(name)) {
                    varNames.add(name);
                }
            }
            if (body != null) {
                // Pattern-matching captures live in hidden fast locals until the whole pattern has
                // matched, so a structurally failed case never leaks a binding: bindings CPython
                // really does leak (a guard that evaluates false after a structural match) are
                // copied across before the guard is evaluated.
                Set<String> captures = new HashSet<>();
                boolean[] mappingRest = new boolean[1];
                collectMatchTemps(body, captures, mappingRest);
                for (String name : captures) {
                    String temp = CAPTURE_TEMP + name;
                    if (!varNames.contains(temp)) {
                        varNames.add(temp);
                    }
                }
                if (mappingRest[0]) {
                    for (String temp : new String[] {MATCH_KEYS_TEMP, MATCH_VALS_TEMP, MATCH_REST_TEMP}) {
                        if (!varNames.contains(temp)) {
                            varNames.add(temp);
                        }
                    }
                }
            }
            // CPython's dictbytype() sorts the symbol table's keys before numbering the cell and
            // free storage, so co_freevars is alphabetical and co_cellvars is the fast locals that
            // are cells in varname order followed by the rest alphabetically. The slot numbers below
            // inherit that order, which is what disassemblies and co_cellvars report.
            List<String> orderedCells = new ArrayList<>();
            for (String name : varNames) {
                if (cellVars.contains(name)) {
                    orderedCells.add(name);
                }
            }
            List<String> pureCells = new ArrayList<>();
            for (String name : cellVars) {
                if (!varNames.contains(name)) {
                    pureCells.add(name);
                }
            }
            pureCells.sort(null);
            orderedCells.addAll(pureCells);
            cellVars.clear();
            cellVars.addAll(orderedCells);
            freeVars.sort(null);
            if (annotationScope && parent != null && parent.classBody
                    && parent.entry.annotationBlock == entry
                    && parent.entry.hasConditionalAnnotations
                    && !freeVars.contains("__conditional_annotations__")) {
                // The annotate function asks whether a conditional statement actually ran; the
                // class body owns the set, and CPython appends this compiler-owned name after the
                // sorted free variables rather than sorting it with them.
                freeVars.add("__conditional_annotations__");
            }
            int next = 0;
            for (String name : varNames) {
                slots.put(name, next++);
            }
            for (String name : cellVars) {
                if (!slots.containsKey(name)) {
                    slots.put(name, next++);
                }
            }
            for (String name : freeVars) {
                if (!slots.containsKey(name)) {
                    slots.put(name, next++);
                } else {
                    freeSlots.put(name, next++);
                }
            }
        }

        int scopeOf(String name) {
            Integer value = entry.symbols.get(name);
            return value == null ? -1 : (value >> 12) & 0xF;
        }

        /**
         * The scope a lookup outside the inlined loop must use. An iteration target that is only
         * bound by the loop reads its enclosing binding here (a global), while the loop itself
         * addresses the name through {@link #fastHidden}.
         */
        int effectiveScopeOf(String name) {
            Integer outer = entry.compTargetOuter.get(name);
            return outer == null ? scopeOf(name) : outer;
        }

        /**
         * Whether a name occupies a cell slot, which includes an inlined comprehension's iteration
         * target closed over from inside the comprehension: that one keeps a LOCAL scope bit but
         * carries {@code DEF_COMP_CELL}, and every read or write of it dereferences the cell.
         */
        boolean isCell(String name) {
            Integer value = entry.symbols.get(name);
            return scopeOf(name) == Symtable.CELL
                    || (value != null && (value & Symtable.DEF_COMP_CELL) != 0);
        }

        /** A class-body name the enclosing function owns that the body also binds. */
        boolean isClassFree(String name) {
            Integer value = entry.symbols.get(name);
            return classBody && value != null && (value & Symtable.DEF_FREE_CLASS) != 0;
        }

        int slot(String name) {
            Integer slot = slots.get(name);
            if (slot == null) {
                throw new IllegalStateException("no slot for '" + name + "' in " + this.qualName);
            }
            return slot;
        }

        /** The slot a deref of {@code name} uses, accounting for a free variable that shares a spelling. */
        int derefSlot(String name) {
            Integer free = freeSlots.get(name);
            return free == null ? slot(name) : free;
        }

        /** The fast slot the name owns here, or {@code -1} when it owns none (global, free, …). */
        int slotOrNone(String name) {
            Integer slot = slots.get(name);
            return slot == null ? -1 : slot;
        }

        Symtable.Entry takeFunctionEntry(String name, Ast node) {
            return takeEntry(Symtable.FUNCTION_BLOCK, name, node, "function");
        }

        /**
         * The function entry a comprehension node owns, or {@code null} when the symbol table
         * inlined it into this block.
         *
         * <p>Inlining is decided in the symbol table ({@code compiler_comprehension} asks the same
         * question of {@code ste_can_see_class_scope}), and an inlined entry is spliced out of the
         * children. A comprehension entry that is still there is one the compiler must give a code
         * object of its own.
         */
        Symtable.Entry findFunctionEntry(String name, Ast node) {
            Symtable.Entry bound = entryByNode.get(node);
            if (bound != null) {
                return bound;
            }
            for (Symtable.Entry child : entry.children) {
                if (child.type == Symtable.FUNCTION_BLOCK
                        && child.name.equals(name)
                        && !usedFunctions.contains(child)) {
                    usedFunctions.add(child);
                    entryByNode.put(node, child);
                    return child;
                }
            }
            return null;
        }

        Symtable.Entry takeClassEntry(String name, Ast node) {
            return takeEntry(Symtable.CLASS_BLOCK, name, node, "class");
        }

        Symtable.Entry takeTypeParamsEntry(String name, Ast node) {
            return takeEntry(
                    Symtable.TYPE_PARAMETERS_BLOCK, name, node, "type parameters of");
        }

        Symtable.Entry takeTypeAliasEntry(String name, Ast node) {
            return takeEntry(Symtable.TYPE_ALIAS_BLOCK, name, node, "type alias");
        }

        Symtable.Entry takeTypeVariableEntry(String name, Ast node) {
            return takeEntry(
                    Symtable.TYPE_VARIABLE_BLOCK, name, node, "type parameter value");
        }

        /**
         * Returns the entry a definition node owns.
         *
         * <p>A {@code try ... finally} body is generated once per exit path, but it is the same
         * AST subtree both times, so the node keeps the entry it took the first time instead of
         * failing on the second visit. Repeated definitions of one name stay distinct because the
         * binding is keyed by node identity.
         */
        private Symtable.Entry takeEntry(int type, String name, Ast node, String label) {
            Symtable.Entry bound = entryByNode.get(node);
            if (bound != null) {
                return bound;
            }
            // Several definitions may share a name in one block. The one whose start position matches
            // the node is the one it owns: a lambda in another lambda's default is visited before the
            // enclosing lambda gets its block, so both end up as siblings named "lambda" and only the
            // position tells them apart.
            Symtable.Entry only = null;
            Symtable.Entry byPosition = null;
            int candidates = 0;
            for (Symtable.Entry child : entry.children) {
                if (child.type == type
                        && child.name.equals(name)
                        && !usedFunctions.contains(child)) {
                    candidates++;
                    if (only == null) {
                        only = child;
                    }
                    if (child.lineno == node.lineno() && child.loc.col() == node.colOffset()) {
                        byPosition = child;
                    }
                }
            }
            Symtable.Entry chosen = candidates > 1 && byPosition != null ? byPosition : only;
            if (chosen != null) {
                usedFunctions.add(chosen);
                entryByNode.put(node, chosen);
                return chosen;
            }
            throw new IllegalStateException(
                    "no symbol table entry for " + label + " '" + name + "' defined at line "
                            + node.lineno());
        }

        /**
         * Returns the annotation block that belongs to {@code functionEntry}.
         *
         * <p>The symbol table records annotations as an {@code __annotate__} block created right
         * before the function block, so it is the immediately preceding sibling. A class or module
         * body shares one annotation block between all its {@code AnnAssign} statements; that block
         * is never the predecessor of a function and is excluded explicitly. As with {@link
         * #takeEntry}, the answer is remembered per definition node so the second copy of a {@code
         * finally} body finds the same block.
         */
        Symtable.Entry takeFunctionAnnotationEntry(Ast node, Symtable.Entry functionEntry) {
            if (annotationResolved.contains(node)) {
                return annotationByNode.get(node);
            }
            annotationResolved.add(node);
            Symtable.Entry own = functionEntry.functionAnnotations;
            if (own != null && own.signatureAnnotations && !usedFunctions.contains(own)) {
                usedFunctions.add(own);
                annotationByNode.put(node, own);
                return own;
            }
            int at = entry.children.indexOf(functionEntry);
            if (at <= 0) {
                return null;
            }
            Symtable.Entry previous = entry.children.get(at - 1);
            if (previous.type != Symtable.ANNOTATION_BLOCK
                    || !previous.signatureAnnotations
                    || previous == entry.annotationBlock
                    || usedFunctions.contains(previous)) {
                return null;
            }
            usedFunctions.add(previous);
            annotationByNode.put(node, previous);
            return previous;
        }
    }

    private static final class Loop {
        final CodeBuilder.Label breakLabel;
        final CodeBuilder.Label continueLabel;
        final boolean forLoop;
        final int cleanupDepth;
        /** Nesting order shared with {@link Cleanup}, so a {@code return} can unwind both together. */
        final int level;
        /** The line of the last {@code break} that leaves this loop, or -1 while none was seen. */
        int breakLine = -1;

        Loop(
                CodeBuilder.Label breakLabel,
                CodeBuilder.Label continueLabel,
                boolean forLoop,
                int cleanupDepth,
                int level) {
            this.breakLabel = breakLabel;
            this.continueLabel = continueLabel;
            this.forLoop = forLoop;
            this.cleanupDepth = cleanupDepth;
            this.level = level;
        }
    }

    /** A deferred piece of stack cleanup that a {@code return}/{@code break}/{@code continue} runs. */
    private interface Cleanup {
        /** Nesting order, larger for the more deeply nested entry. */
        int level();
    }

    /** Ends an {@code except ... as name} clause: restore the exception state, drop the name. */
    private static final class HandlerCleanup implements Cleanup {
        final String name;
        final int level;

        HandlerCleanup(String name, int level) {
            this.name = name;
            this.level = level;
        }

        @Override
        public int level() {
            return level;
        }
    }

    /**
     * The exception state a {@code finally} pushed after {@code PUSH_EXC_INFO}, popped before a
     * structured exit leaves that copy.
     *
     * <p>A {@code finally} body runs three ways: after the normal completion of the body (no handler
     * state), from an exit inside the body (again none, the exit already ran it), and from the
     * handler an exception entered. The third copy begins after {@code PUSH_EXC_INFO}, so a
     * {@code return} written in it has to restore the outer exception state first — CPython emits
     * {@code POP_EXCEPT} before {@code RETURN_VALUE} for exactly that reason. Without it the
     * exception that led into the finally stays visible to {@code sys.exc_info()} after the function
     * has answered.
     */
    private static final class FinallyStateCleanup implements Cleanup {
        final int level;

        FinallyStateCleanup(int level) {
            this.level = level;
        }

        @Override
        public int level() {
            return level;
        }
    }

    /** A {@code with} level whose {@code __exit__} has to be called before leaving. */
    private static final class WithCleanup implements Cleanup {
        /** The {@code with} statement, whose line the reference gives the {@code __exit__} call. */
        final Ast node;
        final int level;

        WithCleanup(Ast node, int level) {
            this.node = node;
            this.level = level;
        }

        @Override
        public int level() {
            return level;
        }
    }

    /** A {@code with} level whose {@code __aexit__} has to be awaited before leaving. */
    private static final class AsyncWithCleanup implements Cleanup {
        final int level;

        AsyncWithCleanup(int level) {
            this.level = level;
        }

        @Override
        public int level() {
            return level;
        }
    }

    /** A {@code finally} body copied to an exit site together with its enclosing context. */
    private static final class FinallyCleanup implements Cleanup {
        final List<Object> body;
        final int outerBase;
        final List<Loop> outerLoops;
        final List<Cleanup> outerCleanups;
        final int level;
        /**
         * The guarded range of the {@code try} this finally belongs to.
         *
         * <p>A copy of the body runs after the try has been left, so an exception it raises must
         * reach an enclosing handler rather than re-enter this try's own finally. While the copy is
         * emitted the range is suspended, which splits it into the instructions before and after the
         * copy.
         */
        CodeBuilder.Handler range;

        FinallyCleanup(
                List<Object> body, int outerBase, List<Loop> outerLoops, List<Cleanup> outerCleanups,
                int level) {
            this.body = body;
            this.outerBase = outerBase;
            this.outerLoops = outerLoops;
            this.outerCleanups = outerCleanups;
            this.level = level;
        }

        @Override
        public int level() {
            return level;
        }
    }

    private final String fileName;
    private Scope scope;
    private CodeBuilder builder;

    /**
     * Whether the unit being compiled is {@code single} input, where an expression statement shows.
     *
     * <p>The reference sets the same flag for an {@code Interactive} root and tests it in
     * {@code codegen_stmt_expr}, where the test is "module scope", not "first level": an expression
     * statement inside a {@code with} or an {@code if} in the same code unit is shown too, while one
     * in a function or class body is not. {@code scope.parent == null} is that same test here,
     * because every nested unit pushes a scope.
     */
    private boolean interactiveUnit;

    /**
     * The class whose body is being compiled, for private-name mangling; {@code null} outside one.
     *
     * <p>CPython's compiler carries the same value and nothing but a class block changes it, so it
     * stays in force through every function and lambda nested in the body: {@code self.__x} in a
     * method of {@code C} is {@code self._C__x}. A nested class sets its own name and restores the
     * outer one when its body is done.
     */
    private String privateName;

    /**
     * The class name a PEP 695 type parameter's <em>binding</em> is mangled with, or {@code null}.
     *
     * <p>A generic class's parameters live in the implicit type-parameters function, whose cells are
     * named with the class — {@code class C[__T]} stores {@code _C__T}, as the reference does. The
     * expressions that produce their bounds, defaults and the class's bases are compiled with
     * {@code privateName} cleared, because they run in a function scope and use the enclosing names
     * ({@code class C[T: __X]} reads the module's {@code __X}, not {@code _C__X}).
     */
    private String typeParamBinding;

    private Deque<Loop> loops = new ArrayDeque<>();

    /**
     * The code object each function or class entry already produced.
     *
     * <p>A {@code finally} body is generated once per exit path, so a definition in it is visited
     * twice. CPython keeps one code object per symbol table entry and references it from both
     * copies; rebuilding it would leave two equal but distinct objects in {@code co_consts} and
     * consume the entry's children twice.
     */
    private final Map<Symtable.Entry, NativeCode> codeByEntry = new IdentityHashMap<>();

    /** The annotate function each annotation block already produced, for the same reason. */
    private final Map<Symtable.Entry, Annotation> annotationByEntry = new IdentityHashMap<>();

    /** Cleanups that a structured exit inside the current region must run, innermost last. */
    private final List<Cleanup> cleanups = new ArrayList<>();

    /** Allocation counter shared by loops and cleanups, so a {@code return} can order the unwind. */
    private int nestLevel;

    /** How many values the enclosing statement-level constructs keep on the stack. */
    private int stackBase;

    /**
     * Whether the statements being compiled after the current one can never run.
     *
     * <p>Set when a {@code while} whose test is a true constant and whose body never breaks has been
     * compiled: the rest of that block is unreachable, and the reference gives it no source line at
     * all. {@link #block} consumes the flag, so it never leaks into an enclosing block.
     */
    private boolean deadCode;

    /**
     * How many values the expressions around the one being compiled have pushed above {@link
     * #stackBase}, so that an exception table entry can name the depth it really keeps.
     *
     * <p>Statement-level code records its stack in {@code stackBase}; an expression that evaluates
     * subexpressions one after another — call arguments, the two sides of an operator, the items of a
     * display — leaves values on the stack that {@code stackBase} does not count. An {@code async for}
     * or {@code await} nested in one of those subexpressions has to trim the stack to a depth that
     * includes them, and this is what says how many there are. {@link #expression} restores the value
     * on the way out, so only the node that pushed a value sees it.
     */
    private int exprDepth;

    /** Names bound by the inlined comprehension being compiled, which use fast slots. */
    private Set<String> fastHidden = Set.of();

    /** Non-zero while compiling the element and filters of an inlined comprehension. */
    private int inlinedComp;

    /** The reference's {@code CO_MAXBLOCKS} and the static block nesting reached so far. */
    private static final int CO_MAXBLOCKS = 21;

    private int blockDepth;

    /** Starts one statically nested block, refusing the one past the reference's limit. */
    private void pushBlock(Ast node) {
        if (blockDepth >= CO_MAXBLOCKS) {
            throw syntaxError(node, "too many statically nested blocks");
        }
        blockDepth++;
    }

    private void popBlock() {
        blockDepth--;
    }

    /**
     * Whether the statement being compiled sits inside an {@code except*} body.
     *
     * <p>CPython refuses {@code return}, {@code break} and {@code continue} anywhere in such a body,
     * including nested loops and {@code with} statements; the flag is cleared again for a nested
     * function, lambda, class or comprehension body, which are separate scopes.
     */
    private boolean inExceptStar;

    /** Index of each simple annotated assignment in the current module or class body. */
    private Map<Ast, Integer> annotationIndex = new IdentityHashMap<>();

    /** Annotated assignments whose statement might not run (they sit in a branch or loop). */
    private Set<Ast> conditionalAnnotations =
            Collections.newSetFromMap(new IdentityHashMap<>());

    /** Where {@code SyntaxWarning}s go, or {@code null} when the caller does not collect them. */
    private List<CompileWarning> warnings;

    /** The warnings already emitted, keyed by line and text so duplicated bodies report once. */
    private final Set<String> reportedWarnings = new HashSet<>();

    /** Whether {@code from __future__ import annotations} turns every annotation into text. */
    private boolean futureAnnotations;

    /** The caller's {@code compile()} flags, of which only the future flags are read here. */
    private int compileFlags;

    /** The optimization level; at 2 a docstring is not stored, as {@code -OO} requires. */
    private int optimize;

    /** The innermost control-flow context, mirroring CPython's AST pre-processing stack. */
    private final Deque<ControlContext> controlContexts = new ArrayDeque<>();

    private record ControlContext(boolean inFinally, boolean inFunction, boolean inLoop) {}

    private Compiler(String fileName) {
        this.fileName = fileName;
    }

    /**
     * Compiles one parsed root into a code object, in the mode its kind names.
     *
     * <p>{@code Module} is {@code exec}, {@code Expression} is {@code eval} and {@code Interactive} is
     * {@code single}; the root is what the parser chose, so callers never pass a mode string.
     */
    public static NativeCode compile(Ast root, String fileName) {
        return compile(root, fileName, null);
    }

    /**
     * Compiles one parsed root, appending the {@code SyntaxWarning}s CPython would emit to {@code
     * warnings}.
     *
     * <p>The warnings are collected in emission order. The {@code return}/{@code break}/{@code
     * continue}-in-{@code finally} family is raised by CPython's AST pre-processing pass, which runs
     * before the symbol table is built, so those come first and survive a later compile error; the
     * {@code "is"} comparison and parenthesized-assertion warnings are raised while code is
     * generated, in statement order. A {@code null} list turns collection off.
     */
    public static NativeCode compile(
            Ast root, String fileName, List<CompileWarning> warnings) {
        return compile(root, fileName, warnings, 0);
    }

    /**
     * Compiles one parsed root with the caller's {@code compile()} flags.
     *
     * <p>Only the future flags matter here: {@code CO_FUTURE_ANNOTATIONS} makes annotations text
     * even when the source carries no {@code from __future__ import annotations} line, which is how
     * {@code compile(src, flags=__future__.annotations.compiler_flag)} behaves in the reference.
     */
    public static NativeCode compile(
            Ast root, String fileName, List<CompileWarning> warnings, int flags) {
        return compile(root, fileName, warnings, flags, 0);
    }

    /** Compiles one parsed root with the caller's flags and optimization level. */
    public static NativeCode compile(
            Ast root, String fileName, List<CompileWarning> warnings, int flags, int optimize) {
        Compiler compiler = new Compiler(fileName);
        compiler.warnings = warnings;
        compiler.compileFlags = flags;
        compiler.optimize = optimize;
        // The reference always runs the pass that warns about control flow in a `finally`; the
        // warning filters, not this flag, decide whether anything is shown.
        compiler.warnControlFlowInFinally(root);
        return switch (root.kind()) {
            case "Module" -> compiler.compileModule(root);
            case "Expression" -> compiler.compileExpression(root);
            case "Interactive" -> compiler.compileInteractive(root);
            default -> throw new IllegalArgumentException(
                    "expected Module, Expression or Interactive, got " + root.kind());
        };
    }

    /**
     * Emits the control-flow warnings CPython's pre-processing pass raises before the symbol table is
     * built.
     *
     * <p>The pass only needs statements: {@code return}, {@code break} and {@code continue} cannot
     * appear inside an expression, and a nested function or loop pushes a context that hides the
     * enclosing {@code finally}. A class body pushes nothing, matching {@code ast_preprocess.c}, so a
     * {@code return} written directly in one still sees the surrounding {@code finally}.
     */
    private void warnControlFlowInFinally(Ast root) {
        controlContexts.clear();
        switch (root.kind()) {
            case "Module", "Interactive" -> warnStatements(seq(root.field("body")));
            default -> {}
        }
    }

    private void warnStatements(List<Object> body) {
        for (Object statement : body) {
            warnStatement(ast(statement));
        }
    }

    private void warnStatement(Ast node) {
        switch (node.kind()) {
            case "FunctionDef", "AsyncFunctionDef" -> {
                controlContexts.push(new ControlContext(false, true, false));
                warnStatements(seq(node.field("body")));
                controlContexts.pop();
            }
            case "ClassDef" -> warnStatements(seq(node.field("body")));
            case "For", "AsyncFor", "While" -> {
                controlContexts.push(new ControlContext(false, false, true));
                warnStatements(seq(node.field("body")));
                controlContexts.pop();
                warnStatements(seq(node.field("orelse")));
            }
            case "If" -> {
                warnStatements(seq(node.field("body")));
                warnStatements(seq(node.field("orelse")));
            }
            case "With", "AsyncWith" -> warnStatements(seq(node.field("body")));
            case "Try", "TryStar" -> {
                warnStatements(seq(node.field("body")));
                for (Object handler : seq(node.field("handlers"))) {
                    warnStatements(seq(ast(handler).field("body")));
                }
                warnStatements(seq(node.field("orelse")));
                controlContexts.push(new ControlContext(true, false, false));
                warnStatements(seq(node.field("finalbody")));
                controlContexts.pop();
            }
            case "Match" -> {
                for (Object matchCase : seq(node.field("cases"))) {
                    warnStatements(seq(ast(matchCase).field("body")));
                }
            }
            case "Return" -> {
                ControlContext top = controlContexts.peek();
                if (top != null && top.inFinally() && !top.inFunction()) {
                    warning(node, "'return' in a 'finally' block");
                }
            }
            case "Break", "Continue" -> {
                ControlContext top = controlContexts.peek();
                if (top != null && top.inFinally() && !top.inLoop()) {
                    warning(
                            node,
                            ("Break".equals(node.kind()) ? "'break'" : "'continue'")
                                    + " in a 'finally' block");
                }
            }
            default -> {}
        }
    }

    /** Appends one warning at {@code node}'s first line, as {@code warnings} reports it. */
    private void warning(Ast node, String message) {
        // The reference raises these once per AST node from its pre-processing pass. Code generation
        // duplicates some bodies (a `finally` block is emitted again for the unwinding path), so the
        // same node would otherwise report twice; a set keyed by position and text keeps one copy.
        if (!reportedWarnings.add(node.lineno() + "\u0000" + message)) {
            return;
        }
        if (warnings != null) {
            warnings.add(new CompileWarning("SyntaxWarning", message, node.lineno()));
        }
        // The reference raises these from its pre-processing pass, so `compile()` hands them to the
        // warnings machinery at the caller's position rather than storing them on the code object.
        PyRuntime.issueCompileWarning(fileName, node.lineno(), "SyntaxWarning", message);
    }

    /** A CPython {@code SyntaxError} raised while generating code, in Symtable's report shape. */
    private ParseError syntaxError(Ast node, String message) {
        return new ParseError(
                "SyntaxError",
                message,
                node.lineno(),
                node.colOffset() + 1,
                node.endLineno(),
                node.endColOffset() + 1,
                null,
                fileName);
    }

    /** Whether the current scope accepts {@code return}, {@code yield} and {@code yield from}. */
    private boolean inFunctionLikeScope() {
        if (scope == null || scope.entry == null) {
            return false;
        }
        return switch (scope.entry.type) {
            case Symtable.FUNCTION_BLOCK,
                    Symtable.ANNOTATION_BLOCK,
                    Symtable.TYPE_ALIAS_BLOCK,
                    Symtable.TYPE_VARIABLE_BLOCK,
                    Symtable.TYPE_PARAMETERS_BLOCK -> true;
            default -> false;
        };
    }

    private NativeCode compileModule(Ast module) {
        List<Object> body = seq(module.field("body"));
        Symtable table = Symtable.build(module, fileName, compileFlags);
        futureAnnotations = table.futureAnnotations();
        scope = new Scope(null, table.top(), "<module>", body);
        builder = scope.builder;

        List<Ast> annotations = futureAnnotations ? List.of() : scanAnnotations(body);
        Annotation annotate =
                annotations.isEmpty()
                        ? null
                        : annotationCode(
                                module,
                                scope.entry.annotationBlock,
                                "__annotate__",
                                1,
                                null,
                                null,
                                annotations);

        boolean docstringStatement = docString(body) != null;
        String docstring = docstringStatement && optimize < 2 ? docString(body) : null;
        // A module compiled with PyCF_ALLOW_TOP_LEVEL_AWAIT is itself a coroutine: its body parks
        // before running, exactly as a function body's does, and the reference's prefix instructions
        // put RETURN_GENERATOR/POP_TOP ahead of everything the source produces.
        boolean parkedModule = scope.entry.coroutine;
        if (parkedModule) {
            builder.atLine(1);
            builder.emit(Opcodes.RETURN_GENERATOR);
            builder.emit(Opcodes.POP_TOP);
        }
        builder.atModuleEntry(1);
        builder.emit(Opcodes.RESUME, 0);
        AnnotationStore annotation = emitAnnotationPrologue(module, annotate);
        if (scope.entry.hasConditionalAnnotations) {
            builder.at(module);
            builder.emit(Opcodes.BUILD_SET, 0);
            builder.emit(Opcodes.STORE_NAME, builder.addName("__conditional_annotations__"));
        }
        if (futureAnnotations && scope.entry.annotationsUsed) {
            builder.at(module);
            builder.emit(Opcodes.SETUP_ANNOTATIONS);
        }
        int start = docstringStatement ? 1 : 0;
        if (docstring != null) {
            builder.at(module);
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(cleanDoc(docstring))));
            builder.emit(Opcodes.STORE_NAME, builder.addName("__doc__"));
        }
        boolean outerDead = deadCode;
        deadCode = false;
        statements(body, start);
        deadCode = outerDead;
        return finishModule(annotate, annotation, scope, "<module>", 1,
                scope.entry.coroutine ? CO_COROUTINE : 0);
    }

    /** Compiles a parsed {@code eval} expression into a code object. */
    private NativeCode compileExpression(Ast expression) {
        Ast body = ast(expression.field("body"));
        Symtable table = Symtable.build(expression, fileName);
        scope = new Scope(null, table.top(), "<module>", List.of());
        builder = scope.builder;

        builder.at(expression);
        builder.emit(Opcodes.RESUME, 0);
        builder.at(body);
        expression(body);
        builder.at(expression);
        builder.emit(Opcodes.RETURN_VALUE);
        return build(scope, "<module>", 1, 0);
    }

    /**
     * Compiles a parsed {@code single} statement into a code object.
     *
     * <p>The reference echoes expression statements through {@code CALL_INTRINSIC_1 1} instead of
     * dropping them, and treats no leading string literal as a docstring: {@code single} input is one
     * interactive line, not a module whose {@code __doc__} persists.
     */
    private NativeCode compileInteractive(Ast interactive) {
        List<Object> body = seq(interactive.field("body"));
        Symtable table = Symtable.build(interactive, fileName, compileFlags);
        futureAnnotations = table.futureAnnotations();
        scope = new Scope(null, table.top(), "<module>", body);
        builder = scope.builder;

        List<Ast> annotations = futureAnnotations ? List.of() : scanAnnotations(body);
        Annotation annotate =
                annotations.isEmpty()
                        ? null
                        : annotationCode(
                                interactive,
                                scope.entry.annotationBlock,
                                "__annotate__",
                                1,
                                null,
                                null,
                                annotations);

        if (scope.entry.coroutine) {
            builder.atLine(1);
            builder.emit(Opcodes.RETURN_GENERATOR);
            builder.emit(Opcodes.POP_TOP);
        }
        builder.atModuleEntry(1);
        builder.emit(Opcodes.RESUME, 0);
        interactiveUnit = true;
        AnnotationStore annotation = emitAnnotationPrologue(interactive, annotate);
        if (scope.entry.hasConditionalAnnotations) {
            builder.at(interactive);
            builder.emit(Opcodes.BUILD_SET, 0);
            builder.emit(Opcodes.STORE_NAME, builder.addName("__conditional_annotations__"));
        }
        if (futureAnnotations && scope.entry.annotationsUsed) {
            builder.at(interactive);
            builder.emit(Opcodes.SETUP_ANNOTATIONS);
        }
        for (Object statement : body) {
            statement(ast(statement));
        }
        return finishModule(annotate, annotation, scope, "<module>", 1,
                scope.entry.coroutine ? CO_COROUTINE : 0);
    }

    /**
     * Emits the {@code __annotate__} store that opens a module body, returning the two slots the
     * annotation pass fills in later.
     *
     * <p>The store has to come first — the body may read the name — but the reference creates both
     * its name and its code constant only after the body, because its annotation pass runs last.
     * Deferring both ends up with the same instruction stream and the reference's {@code co_names}
     * and {@code co_consts} order.
     */
    private AnnotationStore emitAnnotationPrologue(Ast node, Annotation annotate) {
        if (annotate == null) {
            return null;
        }
        int load = emitAnnotationObjectStart(node, annotate);
        emitAnnotationObjectEnd(annotate);
        builder.at(node);
        int store = builder.emit(Opcodes.STORE_NAME, 0);
        return new AnnotationStore(load, store);
    }

    /** The instruction indices a deferred module annotation pass still has to fill in. */
    private record AnnotationStore(int load, int store) {
    }

    /** The {@code None} return and the deferred annotation constant that close a module body. */
    private NativeCode finishModule(
            Annotation annotate,
            AnnotationStore annotation,
            Scope owner,
            String qualName,
            int firstLine,
            int flags) {
        if (annotate != null) {
            builder.setArg(annotation.load(), builder.addConst(annotate.code));
            builder.setArg(annotation.store(), builder.addName("__annotate__"));
        }
        // `_PyCodegen_AddReturnAtEnd` gives this return no location, and the reference's
        // `propagate_line_numbers` fills it from the instruction before it — the last statement the
        // body ran, or the module's line-0 resume when the body is empty. Leaving the builder's
        // location alone is that inheritance for the linear case.
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        builder.emit(Opcodes.RETURN_VALUE);
        return build(owner, qualName, firstLine, flags);
    }

    /** Adds the future flag every code object carries when annotations are strings. */
    private int codeFlags(int flags) {
        return futureAnnotations ? flags | Symtable.CO_FUTURE_ANNOTATIONS : flags;
    }

    private NativeCode build(Scope owner, String qualName, int firstLine, int flags) {
        return builder.build(
                fileName,
                "<module>",
                qualName,
                firstLine,
                0,
                0,
                0,
                codeFlags(flags),
                owner.varNames,
                owner.cellVars,
                owner.freeVars);
    }

    // ------------------------------------------------------------------
    // Statements
    // ------------------------------------------------------------------

    private void statement(Ast node) {
        statement(node, false);
    }

    /**
     * Compiles one statement.
     *
     * @param tail whether this is the last statement of a block that falls through to the implicit
     *     {@code return None}; a compound statement then emits that return itself on every path it
     *     can leave normally, which is how the reference places the return on the last line each
     *     path actually reached
     * @return whether the statement placed the implicit return on all its fall-through paths
     */
    private boolean statement(Ast node, boolean tail) {
        switch (node.kind()) {
            case "Expr" -> {
                expression(ast(node.field("value")));
                builder.at(node);
                if (interactiveUnit && scope.parent == null) {
                    builder.emit(Opcodes.CALL_INTRINSIC_1, INTRINSIC_PRINT);
                }
                builder.emit(Opcodes.POP_TOP);
            }
            case "Assign" -> assign(node);
            case "AugAssign" -> augAssign(node);
            case "AnnAssign" -> annAssign(node);
            case "Delete" -> delete(node);
            case "Pass" -> {
                // The reference gives `pass` an instruction of its own — a `NOP` — so tracing
                // reports its line. In tail position the implicit return carries that line instead,
                // and the reference drops the now-redundant `NOP`, so this branch leaves that case
                // to the caller.
                if (!tail) {
                    builder.at(node);
                    builder.emit(Opcodes.NOP);
                }
            }
            case "If" -> {
                return ifStatement(node, tail);
            }
            case "While" -> {
                return whileStatement(node, tail);
            }
            case "For" -> {
                return forStatement(node, tail);
            }
            case "Try" -> {
                return tryStatement(node, tail);
            }
            case "With" -> withStatement(node);
            case "Raise" -> {
                raiseStatement(node);
                deadCode = true;
            }
            case "TryStar" -> {
                return tryStarStatement(node, tail);
            }
            case "AsyncWith" -> asyncWithStatement(node);
            case "AsyncFor" -> asyncForStatement(node);
            case "AsyncFunctionDef" -> functionDef(node);
            case "Import", "ImportFrom" -> importStatement(node);
            case "Match" -> matchStatement(node);
            case "TypeAlias" -> typeAliasStatement(node);
            case "Return" -> {
                returnStatement(node);
                deadCode = true;
            }
            case "Global", "Nonlocal" -> {
                // The symbol table already resolved every use; the declaration emits nothing.
            }
            case "Assert" -> assertStatement(node);
            case "FunctionDef" -> functionDef(node);
            case "ClassDef" -> classDef(node);
            case "Break" -> {
                if (inExceptStar) {
                    throw inExceptStarExit(node);
                }
                if (loops.isEmpty()) {
                    throw syntaxError(node, "'break' outside loop");
                }
                Loop loop = loops.peek();
                boolean cleaning = cleanups.size() > loop.cleanupDepth;
                if (cleaning) {
                    // The reference marks the `break` line before running the `__exit__`/`finally`
                    // cleanups, so that line is reported even though the cleanups follow.
                    builder.at(node);
                    builder.emit(Opcodes.NOP);
                }
                emitCleanups(loop.cleanupDepth, node);
                int jumpLine = cleaning ? builder.line() : -1;
                if (loop.forLoop) {
                    if (jumpLine >= 0) {
                        builder.atLine(jumpLine);
                    } else {
                        builder.at(node);
                    }
                    builder.emit(Opcodes.POP_TOP);
                }
                if (jumpLine >= 0) {
                    builder.atLine(jumpLine);
                } else {
                    builder.at(node);
                }
                builder.emitJump(Opcodes.JUMP_FORWARD, loop.breakLabel);
                // The line the loop's own exit return takes when the loop is the last statement: the
                // reference puts the implicit return on the `break` line, where the exit falls in.
                loop.breakLine = node.lineno();
                deadCode = true;
            }
            case "Continue" -> {
                if (inExceptStar) {
                    throw inExceptStarExit(node);
                }
                if (loops.isEmpty()) {
                    throw syntaxError(node, "'continue' not properly in loop");
                }
                Loop loop = loops.peek();
                boolean cleaning = cleanups.size() > loop.cleanupDepth;
                if (cleaning) {
                    builder.at(node);
                    builder.emit(Opcodes.NOP);
                }
                emitCleanups(loop.cleanupDepth, node);
                if (cleaning && builder.line() >= 0) {
                    builder.atLine(builder.line());
                } else {
                    builder.at(node);
                }
                builder.emitJump(Opcodes.JUMP_BACKWARD, loop.continueLabel);
                deadCode = true;
            }
            default -> throw refuse(node, node.kind() + " statements");
        }
        return false;
    }

    /**
     * {@code _PyCompile_MaybeAddStaticAttributeToClass}: a {@code self.X = ...} target registers
     * {@code X} with the nearest enclosing class body, wherever the code sits — a method, a nested
     * function inside one, or the class body itself.
     */
    private void recordStaticAttribute(Ast attribute) {
        Ast owner = ast(attribute.field("value"));
        if (!"Name".equals(owner.kind()) || !"self".equals(str(owner.field("id")))) {
            return;
        }
        for (Scope candidate = scope; candidate != null; candidate = candidate.parent) {
            if (candidate.classBody) {
                candidate.staticAttributes.add(str(attribute.field("attr")));
                return;
            }
        }
    }

    /** The class unit's names as the sorted tuple the body stores in {@code __static_attributes__}. */
    private static PyObject staticAttributesTuple(Scope classScope) {
        List<String> names = new ArrayList<>(classScope.staticAttributes);
        Collections.sort(names);
        PyObject[] values = new PyObject[names.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = PyStr.of(names.get(i));
        }
        return PyTuple.of(values);
    }

    /** Emits the implicit {@code return None} at the line the block currently stands on. */
    private void emitImplicitReturn() {
        if (scope.classBody) {            // A class body's return is preceded by the metadata the reference duplicates into every
            // branch that can fall off the end: the static-attribute tuple, the classdict cell, and
            // the __class__ cell some bodies hand back. Each copy sits on its own branch's last line.
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(staticAttributesTuple(scope)));
            builder.emit(Opcodes.STORE_NAME, builder.addName("__static_attributes__"));
            if (scope.cellVars.contains("__classdict__")) {
                builder.emit(Opcodes.LOAD_FAST, scope.slot("__classdict__"));
                builder.emit(Opcodes.STORE_NAME, builder.addName("__classdictcell__"));
            }
            if (scope.cellVars.contains("__class__")) {
                builder.emit(Opcodes.LOAD_FAST, scope.slot("__class__"));
                builder.emit(Opcodes.COPY, 1);
                builder.emit(Opcodes.STORE_NAME, builder.addName("__classcell__"));
                builder.emit(Opcodes.RETURN_VALUE);
                return;
            }
        }
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        builder.emit(Opcodes.RETURN_VALUE);
    }

    private void assign(Ast node) {
        expression(ast(node.field("value")));
        List<Object> targets = seq(node.field("targets"));
        for (int i = 0; i < targets.size(); i++) {
            Ast target = ast(targets.get(i));
            if (i < targets.size() - 1) {
                builder.at(target);
                builder.emit(Opcodes.COPY, 1);
            }
            storeTarget(target);
        }
    }

    private void augAssign(Ast node) {
        Ast target = ast(node.field("target"));
        Ast value = ast(node.field("value"));
        int op = binaryArgument(ast(node.field("op")), true);
        int base = exprDepth;
        switch (target.kind()) {
            case "Name" -> {
                loadName(target, str(target.field("id")));
                exprDepth = base + 1;
                expression(value);
                builder.at(node);
                builder.emit(Opcodes.BINARY_OP, op);
                storeName(node, str(target.field("id")));
            }
            case "Attribute" -> {
                recordStaticAttribute(target);
                String attribute = mangle(str(target.field("attr")));
                expression(ast(target.field("value")));
                builder.at(target);
                builder.emit(Opcodes.COPY, 1);
                builder.emit(Opcodes.LOAD_ATTR, builder.addName(attribute) << 1);
                exprDepth = base + 2;
                expression(value);
                builder.at(node);
                builder.emit(Opcodes.BINARY_OP, op);
                builder.emit(Opcodes.SWAP, 2);
                builder.emit(Opcodes.STORE_ATTR, builder.addName(attribute));
            }
            case "Subscript" -> {
                int targetBase = base;
                expression(ast(target.field("value")));
                exprDepth = targetBase + 1;
                subscriptKey(ast(target.field("slice")));
                exprDepth = targetBase;
                builder.at(target);
                builder.emit(Opcodes.COPY, 2);
                builder.emit(Opcodes.COPY, 2);
                builder.emit(Opcodes.BINARY_OP, BinaryOp.SUBSCR_ARG);
                exprDepth = base + 3;
                expression(value);
                builder.at(node);
                builder.emit(Opcodes.BINARY_OP, op);
                builder.emit(Opcodes.SWAP, 3);
                builder.emit(Opcodes.SWAP, 2);
                builder.emit(Opcodes.STORE_SUBSCR);
            }
            default -> throw refuse(
                    target, "augmented assignment to " + target.kind());
        }
        exprDepth = base;
    }

    private void annAssign(Ast node) {
        Ast target = ast(node.field("target"));
        Object value = node.field("value");
        Object simpleField = node.field("simple");
        boolean simple = simpleField instanceof Integer i
                ? i != 0
                : Boolean.TRUE.equals(simpleField);
        if (simple && target.kind().equals("Name")) {
            // The value is stored first; the conditional-annotations marker follows it so that a
            // failing value expression leaves the annotation unmarked, like CPython.
            if (value != null) {
                expression(ast(value));
                storeName(target, str(target.field("id")));
            }
            if (futureAnnotations) {
                // `from __future__ import annotations` replaces the annotate function with a direct
                // store of the annotation's text into the namespace's `__annotations__` dict, which
                // SETUP_ANNOTATIONS created at the top of the body.
                if (scope.module || scope.classBody) {
                    builder.at(node);
                    builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(
                            AnnotationText.text(ast(node.field("annotation"))))));
                    builder.emit(Opcodes.LOAD_NAME, builder.addName("__annotations__"));
                    builder.emit(Opcodes.LOAD_CONST,
                            builder.addConst(PyStr.of(mangle(str(target.field("id"))))));
                    builder.emit(Opcodes.STORE_SUBSCR);
                }
                return;
            }
            Integer index = annotationIndex.get(node);
            if (index != null && marksAnnotation(node)) {
                emitAnnotationMark(node, index);
            }
            return;
        }
        if (value != null) {
            expression(ast(value));
            storeTarget(target);
            return;
        }
        // An annotation on an attribute or subscript with no value evaluates only the object the
        // attribute or item belongs to; the annotation expression itself is never evaluated.
        switch (target.kind()) {
            case "Attribute", "Subscript" -> {
                expression(ast(target.field("value")));
                builder.at(node);
                builder.emit(Opcodes.POP_TOP);
            }
            case "Name" -> {
                // A parenthesised name target is not "simple", so it stores nothing at all.
            }
            default -> throw refuse(
                    target, "annotated assignment target " + target.kind());
        }
    }

    private boolean marksAnnotation(Ast node) {
        if (scope.module) {
            // Module annotations are always conditional: a later module statement can fail
            // before the annotated one would have run.
            return true;
        }
        return scope.classBody && conditionalAnnotations.contains(node);
    }

    private void emitAnnotationMark(Ast node, int index) {
        builder.at(node);
        if (scope.classBody) {
            builder.emit(Opcodes.LOAD_DEREF, scope.slot("__conditional_annotations__"));
        } else {
            builder.emit(Opcodes.LOAD_NAME, builder.addName("__conditional_annotations__"));
        }
        builder.emit(Opcodes.LOAD_SMALL_INT, index);
        builder.emit(Opcodes.SET_ADD, 1);
        builder.emit(Opcodes.POP_TOP);
    }

    private void delete(Ast node) {
        for (Object target : seq(node.field("targets"))) {
            deleteTarget(ast(target));
        }
    }

    private void deleteTarget(Ast target) {
        switch (target.kind()) {
            case "Name" -> deleteName(target, str(target.field("id")));
            case "Attribute" -> {
                expression(ast(target.field("value")));
                builder.at(target);
                builder.emit(
                        Opcodes.DELETE_ATTR, builder.addName(mangle(str(target.field("attr")))));
            }
            case "Subscript" -> {
                expression(ast(target.field("value")));
                subscriptKey(ast(target.field("slice")));
                builder.at(target);
                builder.emit(Opcodes.DELETE_SUBSCR);
            }
            case "Tuple", "List" -> {
                for (Object element : seq(target.field("elts"))) {
                    deleteTarget(ast(element));
                }
            }
            case "Starred" -> deleteTarget(ast(target.field("value")));
            default -> throw refuse(target, "deletion of " + target.kind());
        }
    }

    private boolean ifStatement(Ast node, boolean tail) {
        CodeBuilder.Label otherwise = builder.newLabel();
        expression(ast(node.field("test")));
        builder.at(node);
        builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, otherwise);
        block(node.field("body"), tail);
        List<Object> orelse = seq(node.field("orelse"));
        if (orelse.isEmpty()) {
            builder.mark(otherwise);
            if (tail) {
                // With no `else` the false path falls straight through, so the reference returns
                // there on the `if` line.
                builder.at(node);
                emitImplicitReturn();
            }
        } else if (tail) {
            // Both arms return, so neither has to jump over the other.
            builder.mark(otherwise);
            block(node.field("orelse"), true);
        } else {
            CodeBuilder.Label end = builder.newLabel();
            builder.emitJump(Opcodes.JUMP_FORWARD, end);
            builder.mark(otherwise);
            block(node.field("orelse"));
            builder.mark(end);
        }
        return tail;
    }

    private boolean whileStatement(Ast node, boolean tail) {
        CodeBuilder.Label loop = builder.newLabel();
        CodeBuilder.Label otherwise = builder.newLabel();
        CodeBuilder.Label end = builder.newLabel();
        // A loop body inside an `except*` block may break or continue: the jump never leaves the
        // handler, so the reference's refusal (checked by `break`/`continue`/`return`) does not
        // apply here. A `try ... except*` nested in the body sets the flag again for its handlers.
        boolean outerExceptStar = inExceptStar;
        inExceptStar = false;
        builder.mark(loop);
        expression(ast(node.field("test")));
        builder.at(node);
        builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, otherwise);
        Loop state = new Loop(end, loop, false, cleanups.size(), ++nestLevel);
        loops.push(state);
        pushBlock(node);
        block(node.field("body"));
        popBlock();
        loops.pop();
        builder.at(node);
        builder.emitJump(Opcodes.JUMP_BACKWARD, loop);
        builder.mark(otherwise);
        List<Object> orelse = seq(node.field("orelse"));
        boolean infinite = alwaysTrue(ast(node.field("test"))) && orelse.isEmpty();
        if (tail && !infinite && !orelse.isEmpty()) {
            // The loop can leave through its `else`, which is the only thing left on that path.
            block(node.field("orelse"), true);
        } else {
            block(node.field("orelse"));
        }
        if (tail && !infinite && orelse.isEmpty()) {
            // The loop can also fall out the bottom: its own return, on the `while` line.
            builder.at(node);
            emitImplicitReturn();
        }
        builder.mark(end);
        if (tail && state.breakLine >= 0) {
            // A `break` exits at the end of the loop; when the loop is the block's last statement
            // the reference returns there on the `break` line.
            builder.atLine(state.breakLine);
            emitImplicitReturn();
        }
        if (infinite && !breaksHere(seq(node.field("body")))) {
            // `while True:` with no way out: the reference compiles the loop and nothing after it, not
            // even the conditional jump, so the rest of the block has no source line to land on.
            deadCode = true;
        }
        inExceptStar = outerExceptStar;
        return tail;
    }

    /** Whether a loop test is a constant Python treats as true, which is when the loop cannot end. */
    private static boolean alwaysTrue(Ast test) {
        if (!"Constant".equals(test.kind())) {
            return false;
        }
        Object value = test.field("value");
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof BigInteger integer) {
            return integer.signum() != 0;
        }
        if (value instanceof Double floating) {
            return floating != 0.0;
        }
        if (value instanceof String text) {
            return !text.isEmpty();
        }
        if (value instanceof byte[] bytes) {
            return bytes.length > 0;
        }
        return false;
    }

    /**
     * Whether {@code body} holds a {@code break} that leaves its own loop.
     *
     * <p>A break in a nested loop, function, class or lambda belongs to that inner scope, so it does
     * not make this loop able to fall through. Everything else — an {@code if}, a {@code try} and its
     * handlers, a {@code with}, a {@code match} — runs in this loop's scope and counts.
     */
    private static boolean breaksHere(List<Object> body) {
        for (Object statement : body) {
            Ast node = ast(statement);
            switch (node.kind()) {
                case "Break" -> {
                    return true;
                }
                case "FunctionDef", "AsyncFunctionDef", "ClassDef", "While", "For", "AsyncFor" -> {
                    // A nested scope has its own loop to break out of.
                }
                case "If" -> {
                    if (breaksHere(seq(node.field("body")))
                            || breaksHere(seq(node.field("orelse")))) {
                        return true;
                    }
                }
                case "With", "AsyncWith" -> {
                    if (breaksHere(seq(node.field("body")))) {
                        return true;
                    }
                }
                case "Try", "TryStar" -> {
                    if (breaksHere(seq(node.field("body")))
                            || breaksHere(seq(node.field("orelse")))
                            || breaksHere(seq(node.field("finalbody")))) {
                        return true;
                    }
                    for (Object handler : seq(node.field("handlers"))) {
                        if (breaksHere(seq(ast(handler).field("body")))) {
                            return true;
                        }
                    }
                }
                case "Match" -> {
                    for (Object matchCase : seq(node.field("cases"))) {
                        if (breaksHere(seq(ast(matchCase).field("body")))) {
                            return true;
                        }
                    }
                }
                default -> {
                }
            }
        }
        return false;
    }

    private boolean forStatement(Ast node, boolean tail) {
        expression(ast(node.field("iter")));
        builder.at(node);
        builder.emit(Opcodes.GET_ITER);
        CodeBuilder.Label loop = builder.newLabel();
        CodeBuilder.Label exhausted = builder.newLabel();
        CodeBuilder.Label end = builder.newLabel();
        // `break`/`continue` in a loop nested in an `except*` handler never leave the handler, so
        // the refusal does not reach them; see `whileStatement`.
        boolean outerExceptStar = inExceptStar;
        inExceptStar = false;
        builder.mark(loop);
        builder.emitJump(Opcodes.FOR_ITER, exhausted);
        int savedBase = stackBase;
        stackBase = savedBase + 1;
        storeTarget(ast(node.field("target")));
        Loop state = new Loop(end, loop, true, cleanups.size(), ++nestLevel);
        loops.push(state);
        pushBlock(node);
        block(node.field("body"));
        popBlock();
        loops.pop();
        stackBase = savedBase;
        builder.at(node);
        builder.emitJump(Opcodes.JUMP_BACKWARD, loop);
        builder.mark(exhausted);
        builder.emit(Opcodes.END_FOR);
        builder.emit(Opcodes.POP_ITER);
        List<Object> orelse = seq(node.field("orelse"));
        if (tail && !orelse.isEmpty()) {
            block(node.field("orelse"), true);
        } else {
            block(node.field("orelse"));
        }
        if (tail && orelse.isEmpty()) {
            // Exhausting the iterator falls out of the loop on the `for` line.
            builder.at(node);
            emitImplicitReturn();
        }
        builder.mark(end);
        if (tail && state.breakLine >= 0) {
            // A `break` exits at the end of the loop, where the reference returns on the `break` line.
            builder.atLine(state.breakLine);
            emitImplicitReturn();
        }
        inExceptStar = outerExceptStar;
        return tail;
    }

    /**
     * {@code async for}: the {@code SEND} loop {@code await} uses is inlined at the iteration, and
     * the exception table routes the {@code StopAsyncIteration} the awaited {@code __anext__} raises
     * into {@code END_ASYNC_FOR}, exactly like CPython 3.14.
     */
    private void asyncForStatement(Ast node) {
        expression(ast(node.field("iter")));
        builder.at(node);
        builder.emit(Opcodes.GET_AITER);
        // Same rule as the two synchronous loops: a loop inside an `except*` handler may break.
        boolean outerExceptStar = inExceptStar;
        inExceptStar = false;

        int savedBase = stackBase;
        CodeBuilder.Label loop = builder.newLabel();
        CodeBuilder.Label send = builder.newLabel();
        CodeBuilder.Label endSend = builder.newLabel();
        CodeBuilder.Label cleanup = builder.newLabel();
        CodeBuilder.Label exhausted = builder.newLabel();
        CodeBuilder.Label end = builder.newLabel();
        builder.at(node);
        builder.mark(loop);
        CodeBuilder.Handler iterHandler =
                builder.startHandler(exhausted, savedBase + 1, false);
        builder.emit(Opcodes.GET_ANEXT);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        builder.mark(send);
        builder.emitJump(Opcodes.SEND, endSend);
        builder.endHandler(iterHandler);
        CodeBuilder.Handler throwHandler =
                builder.startHandler(cleanup, savedBase + 3, false);
        builder.emit(Opcodes.YIELD_VALUE, 1);
        builder.endHandler(throwHandler);
        CodeBuilder.Handler resumeHandler =
                builder.startHandler(exhausted, savedBase + 1, false);
        builder.emit(Opcodes.RESUME, 3);
        builder.emitJump(Opcodes.JUMP_BACKWARD_NO_INTERRUPT, send);
        builder.endHandler(resumeHandler);

        builder.mark(endSend);
        builder.emit(Opcodes.END_SEND);
        stackBase = savedBase + 1;
        storeTarget(ast(node.field("target")));
        loops.push(new Loop(end, loop, true, cleanups.size(), ++nestLevel));
        pushBlock(node);
        block(node.field("body"));
        popBlock();
        loops.pop();
        stackBase = savedBase;
        builder.at(node);
        builder.emitJump(Opcodes.JUMP_BACKWARD, loop);

        builder.mark(cleanup);
        builder.emit(Opcodes.CLEANUP_THROW);
        builder.emitJump(Opcodes.JUMP_BACKWARD_NO_INTERRUPT, endSend);

        builder.mark(exhausted);
        builder.emit(Opcodes.END_ASYNC_FOR);
        block(node.field("orelse"));
        builder.mark(end);
        inExceptStar = outerExceptStar;
    }

    private void returnStatement(Ast node) {
        if (!inFunctionLikeScope()) {
            throw syntaxError(node, "'return' outside function");
        }
        Ast value = ast(node.field("value"));
        if (value != null && inAsyncGenerator()) {
            throw syntaxError(node, "'return' with value in async generator");
        }
        if (inExceptStar) {
            throw inExceptStarExit(node);
        }
        if (value != null) {
            expression(value);
        } else {
            builder.at(node);
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        }
        builder.at(node);
        boolean hasForLoop = false;
        for (Loop loop : loops) {
            hasForLoop |= loop.forLoop;
        }
        if (cleanups.isEmpty() && !hasForLoop) {
            builder.emit(Opcodes.RETURN_VALUE);
            return;
        }
        int slot = scope.slot(RETURN_TEMP);
        builder.emit(Opcodes.STORE_FAST, slot);
        emitReturnUnwind(node);
        // The value comes back after the `finally` body, so the reference puts the final
        // `RETURN_VALUE` on that body's last line, not on the `return` statement's line.
        int afterCleanups = builder.line();
        if (afterCleanups >= 0) {
            builder.atLine(afterCleanups);
        } else {
            builder.at(node);
        }
        builder.emit(Opcodes.LOAD_FAST, slot);
        builder.emit(Opcodes.RETURN_VALUE);
    }

    private void raiseStatement(Ast node) {
        Ast exc = ast(node.field("exc"));
        Ast cause = ast(node.field("cause"));
        builder.at(node);
        if (exc == null) {
            builder.emit(Opcodes.RAISE_VARARGS, 0);
            return;
        }
        expression(exc);
        if (cause == null) {
            builder.at(node);
            builder.emit(Opcodes.RAISE_VARARGS, 1);
        } else {
            exprDepth = 1;
            expression(cause);
            exprDepth = 0;
            builder.at(node);
            builder.emit(Opcodes.RAISE_VARARGS, 2);
        }
    }

    /**
     * Emits every cleanup from the innermost one down to (but excluding) {@code depth}: {@code with}
     * levels call {@code __exit__}, {@code except}-clause scopes restore the exception state, and
     * {@code finally} bodies are compiled again at this exit site.
     */
    private void emitCleanups(int depth, Ast site) {
        List<CodeBuilder.Handler> suspended = suspendCopiedRanges(depth);
        try {
            for (int i = cleanups.size() - 1; i >= depth; i--) {
                emitCleanup(cleanups.get(i), site);
            }
        } finally {
            resumeCopiedRanges(suspended);
        }
    }

    /**
     * Suspends the guarded range of every {@code try} whose finally is about to be copied.
     *
     * <p>The copies run after their try has been left, so an exception they raise must reach an
     * enclosing handler; leaving the range armed would send it back to the same finally, which then
     * runs again. CPython gets this by popping each {@code fblock} before emitting its copy.
     */
    private List<CodeBuilder.Handler> suspendCopiedRanges(int depth) {
        List<CodeBuilder.Handler> suspended = new ArrayList<>();
        for (int i = cleanups.size() - 1; i >= depth; i--) {
            if (cleanups.get(i) instanceof FinallyCleanup fin && fin.range != null) {
                fin.range.suspend(builder.position());
                suspended.add(fin.range);
            }
        }
        return suspended;
    }

    private void resumeCopiedRanges(List<CodeBuilder.Handler> suspended) {
        for (int i = suspended.size() - 1; i >= 0; i--) {
            suspended.get(i).resume(builder.position());
        }
    }

    /** Runs one deferred cleanup. */
    private void emitCleanup(Cleanup cleanup, Ast site) {
        if (cleanup instanceof WithCleanup with) {
            emitWithExit(with.node);
        } else if (cleanup instanceof AsyncWithCleanup) {
            emitAsyncWithExit(site);
        } else if (cleanup instanceof HandlerCleanup handler) {
            builder.at(site);
            builder.emit(Opcodes.POP_EXCEPT);
            if (handler.name != null) {
                clearExceptName(site, handler.name);
            }
        } else if (cleanup instanceof FinallyStateCleanup) {
            // The handler copy runs with the entered exception and the saved state above the
            // base, so both go: the value first (CPython's POP_TOP), then the state.
            builder.at(site);
            builder.emit(Opcodes.POP_TOP);
            builder.emit(Opcodes.POP_EXCEPT);
        } else if (cleanup instanceof FinallyCleanup fin) {
            compileFinallyBody(fin, fin.outerBase);
        }
    }

    /**
     * Unwinds every loop and cleanup a {@code return} leaves, innermost first.
     *
     * <p>A {@code for} keeps its iterator on the value stack for as long as its body runs, so a
     * {@code return} from inside one has to drop the iterator before an enclosing {@code with} can
     * call {@code __exit__} on the pair that sits under it. CPython's
     * {@code codegen_unwind_fblock_stack} walks the block stack in exactly that order; here the two
     * stacks are merged by the shared {@link Loop#level}/{@link Cleanup#level()} counter.
     */
    private void emitReturnUnwind(Ast site) {
        List<Object> order = new ArrayList<>(cleanups);
        for (Loop loop : loops) {
            if (loop.forLoop) {
                order.add(loop);
            }
        }
        order.sort((left, right) -> Integer.compare(unwindLevel(right), unwindLevel(left)));
        List<CodeBuilder.Handler> suspended = new ArrayList<>();
        try {
            for (Object action : order) {
                if (action instanceof Loop) {
                    builder.at(site);
                    builder.emit(Opcodes.POP_TOP);
                } else {
                    Cleanup cleanup = (Cleanup) action;
                    if (cleanup instanceof FinallyCleanup fin && fin.range != null) {
                        fin.range.suspend(builder.position());
                        suspended.add(fin.range);
                    }
                    emitCleanup(cleanup, site);
                }
            }
        } finally {
            resumeCopiedRanges(suspended);
        }
    }

    private static int unwindLevel(Object action) {
        return action instanceof Loop loop ? loop.level : ((Cleanup) action).level();
    }

    /** Runs a {@code finally} body with the loop/cleanup context that surrounded the try. */
    private void compileFinallyBody(FinallyCleanup fin, int base) {
        compileFinallyBody(fin, base, false);
    }

    /**
     * Runs a {@code finally} body, optionally as the copy the exception handler entered.
     *
     * <p>{@code handlerCopy} marks the copy compiled after {@code PUSH_EXC_INFO}: a structured exit
     * from it — {@code return}, {@code break}, {@code continue} — has to pop the exception state it
     * pushed before it goes, which is what {@link FinallyStateCleanup} does. The other copies run
     * with no handler state and add nothing.
     */
    private void compileFinallyBody(FinallyCleanup fin, int base, boolean handlerCopy) {
        Deque<Loop> savedLoops = loops;
        List<Cleanup> savedCleanups = new ArrayList<>(cleanups);
        int savedBase = stackBase;
        loops = new ArrayDeque<>(fin.outerLoops);
        cleanups.clear();
        cleanups.addAll(fin.outerCleanups);
        if (handlerCopy) {
            cleanups.add(new FinallyStateCleanup(++nestLevel));
        }
        stackBase = base;
        block(fin.body);
        stackBase = savedBase;
        cleanups.clear();
        cleanups.addAll(savedCleanups);
        loops = savedLoops;
    }

    private boolean tryStatement(Ast node, boolean tail) {
        List<Object> body = seq(node.field("body"));
        List<Object> handlers = seq(node.field("handlers"));
        List<Object> orelse = seq(node.field("orelse"));
        List<Object> finalBody = seq(node.field("finalbody"));
        boolean hasFinally = !finalBody.isEmpty();
        int base = stackBase;

        CodeBuilder.Label end = builder.newLabel();
        CodeBuilder.Label normalFinally = hasFinally ? builder.newLabel() : null;
        CodeBuilder.Label finallyHandler = hasFinally ? builder.newLabel() : null;

        CodeBuilder.Handler finallyRange = null;
        if (hasFinally) {
            finallyRange = builder.startHandler(finallyHandler, base, false);
        }
        FinallyCleanup fin = null;
        if (hasFinally) {
            fin =
                    new FinallyCleanup(
                            finalBody,
                            base,
                            new ArrayList<>(loops),
                            new ArrayList<>(cleanups),
                            ++nestLevel);
            fin.range = finallyRange;
            cleanups.add(fin);
        }

        // The reference gives the `try:` line an instruction of its own — a `NOP` — so a traced
        // program sees that line before the body. It also sits outside the guarded range.
        builder.at(node);
        builder.emit(Opcodes.NOP);

        CodeBuilder.Handler bodyRange = null;
        CodeBuilder.Label dispatch = builder.newLabel();
        if (!handlers.isEmpty()) {
            bodyRange = builder.startHandler(dispatch, base, false);
        }
        pushBlock(node);
        // The body falls through to the `else`, the `finally`, or the statement after the try; only
        // the last of those is the implicit return, so only then does the body itself end in tail
        // position and let its own last statement place the return.
        block(body, tail && !hasFinally && orelse.isEmpty());
        if (bodyRange != null) {
            builder.endHandler(bodyRange);
        }
        block(orelse, tail && !hasFinally);
        // The reference has no jump after a try body: the body simply falls through to whatever
        // follows. This jump is only here because the handlers are emitted inline, so it gets no
        // source line and cannot show up as a line event or a jump target. In tail position the
        // fall-through is the implicit return instead, on the line the body ended on.
        int afterBody = builder.line();
        if (tail && !hasFinally) {
            builder.atLine(afterBody);
            emitImplicitReturn();
        } else {
            builder.atLine(-1);
            builder.emitJump(Opcodes.JUMP_FORWARD, hasFinally ? normalFinally : end);
            builder.atLine(afterBody);
        }

        if (!handlers.isEmpty()) {
            if (!hasFinally) {
                popBlock();
            }
            // The handler section is one more statically nested block; each named clause adds its
            // own cleanup block inside it.
            pushBlock(node);
            builder.mark(dispatch);
            compileExceptHandlers(node, handlers, base, hasFinally ? normalFinally : end, tail && !hasFinally);
            popBlock();
        }

        if (hasFinally) {
            popBlock();
            cleanups.remove(cleanups.size() - 1);
            builder.endHandler(finallyRange);
            builder.mark(normalFinally);
            compileFinallyBody(fin, base);
            int finLine = builder.line();
            if (tail) {
                // The normal path leaves through the finally body, which ends on this line.
                builder.atLine(finLine);
                emitImplicitReturn();
            } else {
                // Falls through to the code after the statement in the reference; the jump exists
                // only because the exception-path copy is emitted inline, so it carries no line.
                builder.atLine(-1);
                builder.emitJump(Opcodes.JUMP_FORWARD, end);
                builder.atLine(finLine);
            }

            builder.mark(finallyHandler);
            // The reference gives a handler's prologue no source line.
            builder.atLine(-1);
            builder.emit(Opcodes.PUSH_EXC_INFO);
            CodeBuilder.Label guardCleanup = builder.newLabel();
            CodeBuilder.Handler guard =
                    builder.startHandler(guardCleanup, base + 1, true);
            compileFinallyBody(fin, base + 2, true);
            builder.endHandler(guard);
            // Restore the exception that was being handled before this finally ran, then re-raise
            // the one that entered it. The whole epilogue stays in the finally body's last line run,
            // so neither the swap nor the re-raise starts a line event, and a frame that leaves
            // through the re-raise reports that line as its `return` — which is what the reference
            // does for `close()`.
            int tailLine = builder.line();
            builder.atLine(tailLine);
            builder.emit(Opcodes.SWAP, 2);
            builder.emit(Opcodes.POP_EXCEPT);
            builder.emit(Opcodes.RERAISE, 0);
            builder.atLine(-1);
            builder.mark(guardCleanup);
            builder.emit(Opcodes.COPY, 3);
            builder.emit(Opcodes.POP_EXCEPT);
            builder.emit(Opcodes.RERAISE, 1);
            builder.atLine(tailLine);
        }
        if (handlers.isEmpty() && !hasFinally) {
            popBlock();
        }
        builder.mark(end);
        return tail;
    }

    /**
     * {@code try ... except* ...} — CPython's {@code TRY_STAR} statement.
     *
     * <p>The body runs under the same guard an ordinary {@code try} uses, but the dispatch is the
     * exception-group protocol: each clause splits what is left into the part it answers and the
     * part it does not, the body runs for the matched part only, and everything left over — the
     * unmatched remainder plus whatever a clause body raised — is handed to {@code
     * INTRINSIC_PREP_RERAISE_STAR}. An {@code else} runs when the body left normally, and a
     * {@code finally} wraps it exactly as it wraps a plain {@code try}; CPython rejects
     * {@code return}/{@code break}/{@code continue} inside an {@code except*} body rather than
     * making that combination meaningful.
     */
    private boolean tryStarStatement(Ast node, boolean tail) {
        List<Object> body = seq(node.field("body"));
        List<Object> handlers = seq(node.field("handlers"));
        List<Object> orelse = seq(node.field("orelse"));
        List<Object> finalBody = seq(node.field("finalbody"));
        boolean hasFinally = !finalBody.isEmpty();
        int base = stackBase;

        CodeBuilder.Label end = builder.newLabel();
        CodeBuilder.Label normalFinally = hasFinally ? builder.newLabel() : null;
        CodeBuilder.Label finallyHandler = hasFinally ? builder.newLabel() : null;

        CodeBuilder.Handler finallyRange = null;
        if (hasFinally) {
            finallyRange = builder.startHandler(finallyHandler, base, false);
        }
        FinallyCleanup fin = null;
        if (hasFinally) {
            fin =
                    new FinallyCleanup(
                            finalBody,
                            base,
                            new ArrayList<>(loops),
                            new ArrayList<>(cleanups),
                            ++nestLevel);
            fin.range = finallyRange;
            cleanups.add(fin);
        }

        // The reference gives the `try:` line an instruction of its own — a `NOP` — so a traced
        // program sees that line before the body. It also sits outside the guarded range.
        builder.at(node);
        builder.emit(Opcodes.NOP);

        CodeBuilder.Label dispatch = builder.newLabel();
        CodeBuilder.Handler bodyRange = builder.startHandler(dispatch, base, false);
        block(body, tail && !hasFinally && orelse.isEmpty());
        builder.endHandler(bodyRange);
        // The `else` runs only when the body left normally and sits inside the range `finally`
        // guards, which is the layout the reference gives a plain `try` as well: the group-splitting
        // dispatch below is reached only through the body's own handler.
        block(orelse, tail && !hasFinally);
        // The reference has no jump after a try body: the body simply falls through to whatever
        // follows. This jump is only here because the handlers are emitted inline, so it gets no
        // source line and cannot show up as a line event or a jump target. In tail position the
        // fall-through is the implicit return instead, on the line the body ended on.
        int afterBody = builder.line();
        if (tail && !hasFinally) {
            builder.atLine(afterBody);
            emitImplicitReturn();
        } else {
            builder.atLine(-1);
            builder.emitJump(Opcodes.JUMP_FORWARD, hasFinally ? normalFinally : end);
            builder.atLine(afterBody);
        }

        builder.mark(dispatch);
        compileExceptStarHandlers(node, handlers, base, hasFinally ? normalFinally : end, tail && !hasFinally);

        if (hasFinally) {
            cleanups.remove(cleanups.size() - 1);
            builder.endHandler(finallyRange);
            builder.mark(normalFinally);
            compileFinallyBody(fin, base);
            int finLine = builder.line();
            if (tail) {
                builder.atLine(finLine);
                emitImplicitReturn();
            } else {
                builder.atLine(-1);
                builder.emitJump(Opcodes.JUMP_FORWARD, end);
                builder.atLine(finLine);
            }

            builder.mark(finallyHandler);
            // The reference gives a handler's prologue no source line.
            builder.atLine(-1);
            builder.emit(Opcodes.PUSH_EXC_INFO);
            CodeBuilder.Label guardCleanup = builder.newLabel();
            CodeBuilder.Handler guard = builder.startHandler(guardCleanup, base + 1, true);
            compileFinallyBody(fin, base + 2, true);
            builder.endHandler(guard);
            int tailLine = builder.line();
            builder.atLine(-1);
            builder.emit(Opcodes.SWAP, 2);
            builder.emit(Opcodes.POP_EXCEPT);
            builder.emit(Opcodes.RERAISE, 0);
            builder.mark(guardCleanup);
            builder.emit(Opcodes.COPY, 3);
            builder.emit(Opcodes.POP_EXCEPT);
            builder.emit(Opcodes.RERAISE, 1);
            builder.atLine(tailLine);
        }
        builder.mark(end);
        return tail;
    }

    /**
     * The dispatch of {@code except*}: splitting, bodies, and the final reraise, on the stack the
     * interpreter's exception delivery leaves.
     *
     * <p>From {@code PUSH_EXC_INFO} onward the stack carries four values — the exception that was
     * being handled, the group being split, the list of parts to reraise, and the unmatched
     * remainder — so it grows and shrinks by exactly one around each clause. The instructions
     * mirror CPython 3.14's own sequence: {@code COPY}/{@code POP_JUMP_IF_NONE} around {@code
     * CHECK_EG_MATCH}, {@code LIST_APPEND 3} in the body's handler (an exception raised there is
     * appended to the reraise list, not re-raised at once), and {@code CALL_INTRINSIC_2 1}
     * ({@code INTRINSIC_PREP_RERAISE_STAR}) at the end.
     */
    private void compileExceptStarHandlers(
            Ast node,
            List<Object> handlers,
            int base,
            CodeBuilder.Label normalTarget,
            boolean tail) {
        CodeBuilder.Label genericCleanup = builder.newLabel();
        // The guard starts at PUSH_EXC_INFO, like CPython's: an error while splitting or evaluating
        // a clause type has to put the previous exception back before it re-raises.
        CodeBuilder.Handler genericGuard = builder.startHandler(genericCleanup, base + 1, true);
        // The reference gives a handler's prologue no source line.
        builder.atLine(-1);
        builder.emit(Opcodes.PUSH_EXC_INFO);
        builder.emit(Opcodes.BUILD_LIST, 0);
        builder.emit(Opcodes.COPY, 2);

        int last = handlers.size() - 1;
        int lastBodyLine = -1;
        CodeBuilder.Label dispatchEnd = builder.newLabel();
        CodeBuilder.Label nextClause = builder.newLabel();
        for (int index = 0; index <= last; index++) {
            builder.mark(nextClause);
            nextClause = builder.newLabel();
            Ast handler = ast(handlers.get(index));
            Ast type = ast(handler.field("type"));
            String name = handler.field("name") == null ? null : str(handler.field("name"));

            CodeBuilder.Label noMatch = builder.newLabel();
            if (type == null) {
                builder.at(handler);
                builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
            } else {
                expression(type);
            }
            builder.at(handler);
            builder.emit(Opcodes.CHECK_EG_MATCH);
            builder.emit(Opcodes.COPY, 1);
            builder.emitJump(Opcodes.POP_JUMP_IF_NONE, noMatch);

            int savedBase = stackBase;
            stackBase = base + 4;
            if (name == null) {
                builder.at(handler);
                builder.emit(Opcodes.POP_TOP);
            } else {
                storeName(handler, name);
            }

            CodeBuilder.Label clauseCleanup = builder.newLabel();
            CodeBuilder.Handler clauseRange =
                    builder.startHandler(clauseCleanup, base + 4, true);
            boolean outerExceptStar = inExceptStar;
            inExceptStar = true;
            block(handler.field("body"));
            inExceptStar = outerExceptStar;
            lastBodyLine = builder.line();
            builder.endHandler(clauseRange);

            // The dispatch plumbing after a clause body is invisible to tracing in the reference:
            // the clause body's last line is the last line event before the split continues.
            boolean was = builder.unlocated();
            builder.unlocated(true);
            try {
                if (name != null) {
                    clearExceptName(handler, name);
                }
                if (index == last) {
                    // Nothing after this clause will look at the remainder, so it is part of the reraise.
                    builder.emit(Opcodes.LIST_APPEND, 1);
                    builder.emitJump(Opcodes.JUMP_FORWARD, dispatchEnd);
                } else {
                    builder.emitJump(Opcodes.JUMP_FORWARD, nextClause);
                }

                builder.mark(clauseCleanup);
                if (name != null) {
                    clearExceptName(handler, name);
                }
                // The exception the clause body raised joins the reraise list; the lasti the handler
                // pushed is dropped next.
                builder.emit(Opcodes.LIST_APPEND, 3);
                builder.emit(Opcodes.POP_TOP);
                if (index == last) {
                    builder.emit(Opcodes.LIST_APPEND, 1);
                    builder.emitJump(Opcodes.JUMP_FORWARD, dispatchEnd);
                } else {
                    builder.emitJump(Opcodes.JUMP_FORWARD, nextClause);
                }

                builder.mark(noMatch);
                builder.emit(Opcodes.POP_TOP);
                if (index == last) {
                    builder.emit(Opcodes.LIST_APPEND, 1);
                    builder.emitJump(Opcodes.JUMP_FORWARD, dispatchEnd);
                }
            } finally {
                builder.unlocated(was);
            }
            stackBase = savedBase;
        }

        builder.mark(dispatchEnd);

        // The reraise itself is outside the guard: it runs with three values, which the guard's
        // stack level does not describe, and an error in it must reach an enclosing handler.
        builder.endHandler(genericGuard);
        boolean was = builder.unlocated();
        builder.unlocated(true);
        try {
            builder.emit(Opcodes.CALL_INTRINSIC_2, INTRINSIC_PREP_RERAISE_STAR);
            builder.emit(Opcodes.COPY, 1);
            CodeBuilder.Label reraise = builder.newLabel();
            builder.emitJump(Opcodes.POP_JUMP_IF_NOT_NONE, reraise);
            builder.emit(Opcodes.POP_TOP);
            builder.emit(Opcodes.POP_EXCEPT);
            if (tail) {
                // When no exception remains, the clause path returns on the last clause body's
                // line. The return stands here so the no-remainder path does not fall into the
                // re-raise block below.
                if (lastBodyLine >= 0) {
                    builder.atLine(lastBodyLine);
                }
                emitImplicitReturn();
            } else {
                builder.emitJump(Opcodes.JUMP_FORWARD, normalTarget);
            }

            builder.mark(reraise);
            builder.emit(Opcodes.SWAP, 2);
            builder.emit(Opcodes.POP_EXCEPT);
            builder.emit(Opcodes.RERAISE, 0);

            builder.mark(genericCleanup);
            builder.emit(Opcodes.COPY, 3);
            builder.emit(Opcodes.POP_EXCEPT);
            builder.emit(Opcodes.RERAISE, 1);
        } finally {
            builder.unlocated(was);
        }
        if (!tail) {
            // The dispatch ends with a re-raise that no path falls out of; whatever the caller emits
            // next must not inherit the `try` line, or the instruction after it would report a line
            // the exception path never reached (the nested `except*` case showed exactly that).
            builder.atLine(-1);
        }
    }

    /** CPython's refusal for a jump that would leave an {@code except*} body. */
    private CompileError inExceptStarExit(Ast node) {
        return new CompileError(
                "'break', 'continue' and 'return' cannot appear in an except* block",
                node,
                fileName);
    }

    private void compileExceptHandlers(
            Ast node,
            List<Object> handlers,
            int base,
            CodeBuilder.Label normalTarget,
            boolean tail) {
        for (int index = 0; index < handlers.size() - 1; index++) {
            Ast handler = ast(handlers.get(index));
            if (handler.field("type") == null) {
                // A bare `except:` catches everything, so a later clause could never run.
                throw syntaxError(handler, "default 'except:' must be last");
            }
        }
        // The reference gives a handler's prologue no source line.
        builder.atLine(-1);
        builder.emit(Opcodes.PUSH_EXC_INFO);
        // Everything from here to the last branch — the type expressions, the matches, and the
        // clause bodies that have no bound name — unwinds into one cleanup that puts the previous
        // exception back before re-raising.
        CodeBuilder.Label genericCleanup = builder.newLabel();
        CodeBuilder.Handler genericGuard =
                builder.startHandler(genericCleanup, base + 1, true);
        int lastBodyLine = -1;
        for (Object entry : handlers) {
            Ast handler = ast(entry);
            Ast type = ast(handler.field("type"));
            String name = handler.field("name") == null ? null : str(handler.field("name"));
            CodeBuilder.Label next = null;
            if (type != null) {
                next = builder.newLabel();
                expression(type);
                builder.at(handler);
                builder.emit(Opcodes.CHECK_EXC_MATCH);
                builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, next);
            }
            int savedBase = stackBase;
            stackBase = base + 1;
            if (name == null) {
                builder.at(handler);
                builder.emit(Opcodes.POP_TOP);
            } else {
                storeName(handler, name);
            }

            cleanups.add(new HandlerCleanup(name, ++nestLevel));
            CodeBuilder.Label cleanup = null;
            CodeBuilder.Handler clauseRange = null;
            if (name != null) {
                // A named clause clears its name on the way out, so an exception raised by the
                // body first binds None over the name and deletes it, then re-raises.
                cleanup = builder.newLabel();
                clauseRange = builder.startHandler(cleanup, base + 1, true);
            }
            pushBlock(handler);
            block(handler.field("body"));
            popBlock();
            if (clauseRange != null) {
                builder.endHandler(clauseRange);
            }
            cleanups.remove(cleanups.size() - 1);

            // The clause epilogue keeps the line the body left, which is where the reference puts
            // the `POP_EXCEPT` and the name clear, so the handler's own line is not reported a
            // second time.
            int bodyLine = builder.line();
            lastBodyLine = bodyLine;
            builder.emit(Opcodes.POP_EXCEPT);
            if (name != null) {
                // The name clear the normal path runs keeps the body's last line; only the header
                // line would otherwise be reported a second time.
                boolean wasHold = builder.hold();
                builder.hold(true);
                try {
                    clearExceptName(handler, name);
                } finally {
                    builder.hold(wasHold);
                }
                builder.atLine(bodyLine);
            }
            // This jump only exists because the handlers are emitted inline; the reference has no
            // counterpart, so it must not be reported as a line of its own. In tail position the
            // clause ends in the implicit return instead, on the body's last line.
            if (tail) {
                builder.atLine(bodyLine);
                emitImplicitReturn();
            } else {
                builder.atLine(-1);
                builder.emitJump(Opcodes.JUMP_FORWARD, normalTarget);
                builder.atLine(bodyLine);
            }

            if (name != null) {
                builder.mark(cleanup);
                // The cleanup that only runs when the body raised is invisible to tracing.
                boolean was = builder.unlocated();
                builder.unlocated(true);
                try {
                    clearExceptName(handler, name);
                    builder.emit(Opcodes.COPY, 3);
                    builder.emit(Opcodes.POP_EXCEPT);
                    builder.emit(Opcodes.RERAISE, 1);
                } finally {
                    builder.unlocated(was);
                }
            }
            stackBase = savedBase;
            if (next != null) {
                builder.mark(next);
            }
        }
        // The no-match re-raise is outside the guard: it runs with only the exception left on the
        // stack, which the guard's stack level does not describe, and must reach an enclosing handler.
        builder.endHandler(genericGuard);
        // The no-match `RERAISE 0` carries the last clause's own line, as the reference's does: a
        // traceback frame that leaves through it reports the `except` line, not `None`.
        builder.at(ast(handlers.get(handlers.size() - 1)));
        builder.emit(Opcodes.SWAP, 2);
        builder.emit(Opcodes.POP_EXCEPT);
        builder.emit(Opcodes.RERAISE, 0);

        // The cleanup that can only run while matching stays invisible: the reference keeps it in
        // the clause's last line run, and a new line would invent a line event.
        boolean was = builder.unlocated();
        builder.unlocated(true);
        builder.atLine(-1);
        try {
            builder.mark(genericCleanup);
            builder.emit(Opcodes.COPY, 3);
            builder.emit(Opcodes.POP_EXCEPT);
            builder.emit(Opcodes.RERAISE, 1);
        } finally {
            builder.unlocated(was);
        }
        // Whatever follows the try statement takes the last clause body's line, which is what the
        // reference's implicit return inherits there.
        if (lastBodyLine >= 0) {
            builder.atLine(lastBodyLine);
        }
    }

    /** Retires an {@code except ... as name} binding the way 3.14 does: store None, then delete. */
    private void clearExceptName(Ast node, String name) {
        builder.at(node);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        storeName(node, name);
        builder.at(node);
        deleteName(node, name);
    }

    /**
     * {@code import ...} and {@code from ... import ...}.
     *
     * <p>{@code IMPORT_NAME} pops the from-list and the level, in that stack order — level first, so
     * {@code LOAD_CONST level; LOAD_CONST fromlist; IMPORT_NAME module}. {@code import a.b} binds
     * the first component and keeps the module on the stack only long enough to reach the attribute
     * {@code a.b as c} wants; a star import asks {@code CALL_INTRINSIC_1 2}
     * ({@code INTRINSIC_IMPORT_STAR}) to copy the module's public names into the namespace.
     *
     * <p>A relative import is spelled the way CPython spells it: level 1 for {@code from . import x}
     * makes the module name {@code ""}, and {@code from ..pkg import y} passes {@code pkg} with
     * level 2. The runtime's {@code Import.importModule} does the resolution; the compiler only
     * has to hand over both values, which is what the module-name constant and the level constant
     * are.
     */
    private void importStatement(Ast node) {
        if (node.kind().equals("Import")) {
            for (Object entry : seq(node.field("names"))) {
                Ast alias = ast(entry);
                String name = str(alias.field("name"));
                String asname = alias.field("asname") == null ? null : str(alias.field("asname"));
                builder.at(node);
                builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyInt.of(0)));
                builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
                builder.emit(Opcodes.IMPORT_NAME, builder.addName(name));
                if (asname == null) {
                    storeName(node, name.indexOf('.') < 0 ? name : name.substring(0, name.indexOf('.')));
                } else if (name.indexOf('.') < 0) {
                    storeName(node, asname);
                } else {
                    // CPython walks the module one component at a time, dropping the parent between
                    // the steps: `import a.b.c as x` is IMPORT_FROM b, SWAP 2, POP_TOP,
                    // IMPORT_FROM c, STORE x, POP_TOP. Reaching straight for `c` on the top module
                    // asks the wrong object for the last name.
                    int dot = name.indexOf('.');
                    while (dot >= 0) {
                        int next = name.indexOf('.', dot + 1);
                        String component =
                                name.substring(dot + 1, next < 0 ? name.length() : next);
                        builder.at(node);
                        builder.emit(Opcodes.IMPORT_FROM, builder.addName(mangle(component)));
                        if (next < 0) {
                            storeName(node, asname);
                        } else {
                            builder.emit(Opcodes.SWAP, 2);
                            builder.emit(Opcodes.POP_TOP);
                        }
                        dot = next;
                    }
                    builder.at(node);
                    builder.emit(Opcodes.POP_TOP);
                }
            }
            return;
        }

        String module = node.field("module") == null ? null : str(node.field("module"));
        int level = ((Number) node.field("level")).intValue();
        List<Object> aliases = seq(node.field("names"));
        boolean star = false;
        List<PyObject> fromList = new ArrayList<>();
        for (Object entry : aliases) {
            String name = str(ast(entry).field("name"));
            fromList.add(PyStr.of(name));
            star |= name.equals("*");
        }
        builder.at(node);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyInt.of(level)));
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyTuple.of(fromList.toArray(new PyObject[0]))));
        builder.emit(Opcodes.IMPORT_NAME, builder.addName(module == null ? "" : module));
        if (star) {
            builder.at(node);
            builder.emit(Opcodes.CALL_INTRINSIC_1, INTRINSIC_IMPORT_STAR);
            builder.emit(Opcodes.POP_TOP);
            return;
        }
        for (Object entry : aliases) {
            Ast alias = ast(entry);
            String name = str(alias.field("name"));
            String asname = alias.field("asname") == null ? null : str(alias.field("asname"));
            builder.at(node);
            builder.emit(Opcodes.IMPORT_FROM, builder.addName(mangle(name)));
            storeName(node, asname == null ? name : asname);
        }
        builder.at(node);
        builder.emit(Opcodes.POP_TOP);
    }

    /**
     * One {@code match} statement.
     *
     * <p>The subject is evaluated once and left on the stack for as long as a later case could
     * still look at it: each refutable case copies it with {@code COPY 1} and its failure path
     * drops only that copy. The last label drops the subject itself when no case matched, so a
     * statement following the match starts with the stack it started with.
     */
    private void matchStatement(Ast node) {
        validateMatch(node);
        List<Object> cases = seq(node.field("cases"));
        CodeBuilder.Label end = builder.newLabel();

        expression(ast(node.field("subject")));

        CodeBuilder.Label onFailure = builder.newLabel();
        for (Object entry : cases) {
            Ast block = ast(entry);
            builder.mark(onFailure);
            onFailure = builder.newLabel();
            // A `match_case` node has no line of its own; the pattern carries the case's line, which
            // is what every case-level instruction — the subject copy and the jumps above all — is
            // filed under in the reference.
            Ast pattern = ast(block.field("pattern"));
            builder.at(pattern);
            builder.emit(Opcodes.COPY, 1);
            compilePattern(pattern, onFailure);
            // Captures are deferred to hidden locals, so copy them to their real names once the
            // structure has matched and before the guard looks at them; a false guard leaves them
            // bound, which is what CPython does.
            bindCaptures(pattern);
            Ast guard = ast(block.field("guard"));
            if (guard != null) {
                expression(guard);
                builder.at(pattern);
                builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, onFailure);
            }
            builder.at(pattern);
            builder.emit(Opcodes.POP_TOP);
            block(block.field("body"));
            // The reference gives this jump no location of its own, so it keeps the body's last
            // one; that is what keeps a line trace from reporting the case line again.
            builder.emitJump(Opcodes.JUMP_FORWARD, end);
        }
        builder.mark(onFailure);
        // The fall-through drop belongs to the last case's line in the reference, which is what
        // keeps a failed match from reporting the `match` line again under a line trace.
        if (cases.isEmpty()) {
            builder.at(node);
        } else {
            builder.at(ast(ast(cases.get(cases.size() - 1)).field("pattern")));
        }
        builder.emit(Opcodes.POP_TOP);
        builder.mark(end);
    }

    /**
     * The {@code SyntaxError}s CPython reports while compiling a {@code match} statement.
     *
     * <p>The checks are the reference's, in its order: a case whose pattern is irrefutable may only
     * be the last one or carry a guard, alternatives of an or-pattern must bind the same names, a
     * name may be assigned once, a mapping key must be a literal or attribute lookup and no two
     * literal keys may be equal, and a class pattern may not repeat an attribute.
     */
    private void validateMatch(Ast node) {
        List<Object> cases = seq(node.field("cases"));
        int last = cases.size() - 1;
        boolean hasDefault = cases.size() > 1
                && isWildcard(ast(ast(cases.get(last)).field("pattern")));
        int compiled = hasDefault ? last : cases.size();
        for (int i = 0; i < compiled; i++) {
            Ast block = ast(cases.get(i));
            Ast pattern = ast(block.field("pattern"));
            boolean allowIrrefutable = block.field("guard") != null || i == last;
            validatePattern(pattern, allowIrrefutable, new ArrayList<>());
        }
    }

    /**
     * Validates one pattern, collecting the names it binds into {@code stores}.
     *
     * <p>{@code allowIrrefutable} mirrors the reference's check: a wildcard or bare capture reached
     * here without it would swallow every remaining alternative or case.
     */
    private void validatePattern(Ast pattern, boolean allowIrrefutable, List<String> stores) {
        switch (pattern.kind()) {
            case "MatchValue" -> {
                if (!matchValueExpression(ast(pattern.field("value")))) {
                    throw syntaxError(
                            pattern, "patterns may only match literals and attribute lookups");
                }
            }
            case "MatchSingleton" -> {}
            case "MatchStar" -> addPatternCapture(pattern, pattern.field("name"), stores);
            case "MatchAs" -> {
                Object nameField = pattern.field("name");
                Ast inner = ast(pattern.field("pattern"));
                if (inner == null) {
                    if (!allowIrrefutable) {
                        if (nameField == null) {
                            throw syntaxError(
                                    pattern, "wildcard makes remaining patterns unreachable");
                        }
                        throw syntaxError(pattern, "name capture "
                                + PyStr.of(str(nameField)).repr()
                                + " makes remaining patterns unreachable");
                    }
                    addPatternCapture(pattern, nameField, stores);
                } else {
                    validatePattern(inner, allowIrrefutable, stores);
                    addPatternCapture(pattern, nameField, stores);
                }
            }
            case "MatchSequence" -> {
                List<Object> items = seq(pattern.field("patterns"));
                int stars = 0;
                for (Object item : items) {
                    if (ast(item).kind().equals("MatchStar") && ++stars > 1) {
                        throw syntaxError(
                                pattern, "multiple starred names in sequence pattern");
                    }
                }
                for (Object item : items) {
                    validatePattern(ast(item), true, stores);
                }
            }
            case "MatchMapping" -> {
                List<Object> seen = new ArrayList<>();
                for (Object key : seq(pattern.field("keys"))) {
                    validateMappingKey(pattern, ast(key), seen);
                }
                for (Object item : seq(pattern.field("patterns"))) {
                    validatePattern(ast(item), true, stores);
                }
                addPatternCapture(pattern, pattern.field("rest"), stores);
            }
            case "MatchClass" -> {
                Set<String> attributes = new HashSet<>();
                for (Object attribute : seq(pattern.field("kwd_attrs"))) {
                    if (!attributes.add(str(attribute))) {
                        throw syntaxError(pattern,
                                "attribute name repeated in class pattern: " + str(attribute));
                    }
                }
                for (Object item : seq(pattern.field("patterns"))) {
                    validatePattern(ast(item), true, stores);
                }
                for (Object item : seq(pattern.field("kwd_patterns"))) {
                    validatePattern(ast(item), true, stores);
                }
            }
            case "MatchOr" -> {
                List<Object> alternatives = seq(pattern.field("patterns"));
                List<String> control = null;
                for (int i = 0; i < alternatives.size(); i++) {
                    List<String> alternativeStores = new ArrayList<>();
                    boolean allow = i == alternatives.size() - 1 && allowIrrefutable;
                    validatePattern(ast(alternatives.get(i)), allow, alternativeStores);
                    if (i == 0) {
                        control = alternativeStores;
                    } else if (!new HashSet<>(control).equals(new HashSet<>(alternativeStores))) {
                        throw syntaxError(pattern, "alternative patterns bind different names");
                    }
                }
                if (control != null) {
                    for (String name : control) {
                        addPatternCapture(pattern, name, stores);
                    }
                }
            }
            default -> {}
        }
    }

    /** Records one capture, refusing a name the same pattern already bound. */
    private void addPatternCapture(Ast node, Object nameField, List<String> stores) {
        if (nameField == null) {
            return;
        }
        String name = str(nameField);
        if (stores.contains(name)) {
            throw syntaxError(node,
                    "multiple assignments to name " + PyStr.of(name).repr() + " in pattern");
        }
        stores.add(name);
    }

    /** Whether a {@code MatchValue}'s expression is a literal or attribute lookup, folding numbers. */
    private static boolean matchValueExpression(Ast value) {
        return value.kind().equals("Constant")
                || value.kind().equals("Attribute")
                || foldPatternConstant(value) != NO_FOLD;
    }

    /** Validates one mapping key and remembers the literal keys already seen. */
    private void validateMappingKey(Ast pattern, Ast key, List<Object> seen) {
        Object value = foldPatternConstant(key);
        if (value == NO_FOLD) {
            if (key.kind().equals("Attribute")) {
                return;
            }
            throw syntaxError(
                    pattern, "mapping pattern keys may only match literals and attribute lookups");
        }
        for (Object other : seen) {
            if (samePatternKey(other, value)) {
                throw syntaxError(pattern, "mapping pattern checks duplicate key ("
                        + constantValue(value).repr() + ")");
            }
        }
        seen.add(value);
    }

    private static final Object NO_FOLD = new Object();

    /** A pattern literal's constant value, folding the arithmetic a complex literal is written with. */
    private static Object foldPatternConstant(Ast node) {
        switch (node.kind()) {
            case "Constant":
                return node.field("value");
            case "UnaryOp": {
                Object operand = foldPatternConstant(ast(node.field("operand")));
                if (operand == NO_FOLD) {
                    return NO_FOLD;
                }
                boolean negate = ast(node.field("op")).kind().equals("USub");
                if (operand instanceof BigInteger integer) {
                    return negate ? integer.negate() : integer;
                }
                if (operand instanceof Double floating) {
                    return negate ? -floating : floating;
                }
                if (operand instanceof Ast.Complex complex) {
                    return negate
                            ? new Ast.Complex(-complex.real(), -complex.imag())
                            : complex;
                }
                return NO_FOLD;
            }
            case "BinOp": {
                Object left = foldPatternConstant(ast(node.field("left")));
                Object right = foldPatternConstant(ast(node.field("right")));
                if (left == NO_FOLD || right == NO_FOLD) {
                    return NO_FOLD;
                }
                String op = ast(node.field("op")).kind();
                if (!op.equals("Add") && !op.equals("Sub")) {
                    return NO_FOLD;
                }
                return combinePatternNumbers(left, right, op.equals("Add"));
            }
            default:
                return NO_FOLD;
        }
    }

    /** Adds or subtracts two folded numeric literals with Python's int/float/complex promotion. */
    private static Object combinePatternNumbers(Object left, Object right, boolean add) {
        if (left instanceof Ast.Complex || right instanceof Ast.Complex) {
            Ast.Complex a = asComplex(left);
            Ast.Complex b = asComplex(right);
            if (a == null || b == null) {
                return NO_FOLD;
            }
            return new Ast.Complex(
                    add ? a.real() + b.real() : a.real() - b.real(),
                    add ? a.imag() + b.imag() : a.imag() - b.imag());
        }
        if (left instanceof Double || right instanceof Double) {
            Double a = asDouble(left);
            Double b = asDouble(right);
            if (a == null || b == null) {
                return NO_FOLD;
            }
            return add ? a + b : a - b;
        }
        if (left instanceof BigInteger a && right instanceof BigInteger b) {
            return add ? a.add(b) : a.subtract(b);
        }
        return NO_FOLD;
    }

    private static Ast.Complex asComplex(Object value) {
        if (value instanceof Ast.Complex complex) {
            return complex;
        }
        if (value instanceof BigInteger integer) {
            return new Ast.Complex(integer.doubleValue(), 0.0);
        }
        if (value instanceof Boolean bool) {
            return new Ast.Complex(bool ? 1.0 : 0.0, 0.0);
        }
        if (value instanceof Double floating) {
            return new Ast.Complex(floating, 0.0);
        }
        return null;
    }

    private static Double asDouble(Object value) {
        if (value instanceof Double floating) {
            return floating;
        }
        if (value instanceof BigInteger integer) {
            return integer.doubleValue();
        }
        if (value instanceof Boolean bool) {
            return bool ? 1.0 : 0.0;
        }
        return null;
    }

    /** Whether two mapping keys are equal the way the reference's set sees them. */
    private static boolean samePatternKey(Object first, Object second) {
        BigInteger firstInt = integralPatternValue(first);
        BigInteger secondInt = integralPatternValue(second);
        if (firstInt != null && secondInt != null) {
            return firstInt.equals(secondInt);
        }
        Ast.Complex a = asComplex(first);
        Ast.Complex b = asComplex(second);
        if (a != null && b != null) {
            return a.real() == b.real() && a.imag() == b.imag();
        }
        return java.util.Objects.equals(first, second);
    }

    private static BigInteger integralPatternValue(Object value) {
        if (value instanceof BigInteger integer) {
            return integer;
        }
        if (value instanceof Boolean bool) {
            return bool ? BigInteger.ONE : BigInteger.ZERO;
        }
        return null;
    }

    /**
     * Compiles one pattern against the subject on top of the stack.
     *
     * <p>The contract both directions share is that the subject is consumed: on success there is
     * nothing extra on the stack; on failure control reaches {@code fail} with exactly the stack
     * the pattern started with. Composite patterns pop whatever they unpacked before jumping, so a
     * failed case leaves nothing behind — including no capture, which is why captures are written
     * to hidden locals and copied to their names only after the whole structure matched.
     */
    private void compilePattern(Ast pattern, CodeBuilder.Label fail) {
        switch (pattern.kind()) {
            case "MatchValue" -> matchValue(pattern, fail);
            case "MatchSingleton" -> matchSingleton(pattern, fail);
            case "MatchSequence" -> matchSequence(pattern, fail);
            case "MatchMapping" -> matchMapping(pattern, fail);
            case "MatchClass" -> matchClass(pattern, fail);
            case "MatchOr" -> matchOr(pattern, fail);
            case "MatchAs" -> matchAs(pattern, fail);
            case "MatchStar" -> throw refuse(pattern, "a star pattern outside a sequence");
            default -> throw refuse(pattern, pattern.kind() + " patterns");
        }
    }

    /** {@code case 1:} and {@code case Color.RED:}: evaluate the value and compare with {@code ==}. */
    private void matchValue(Ast pattern, CodeBuilder.Label fail) {
        CodeBuilder.Label bad = builder.newLabel();
        CodeBuilder.Label done = builder.newLabel();
        builder.at(pattern);
        builder.emit(Opcodes.COPY, 1);
        expression(ast(pattern.field("value")));
        builder.at(pattern);
        builder.emit(Opcodes.COMPARE_OP, (CompareOp.EQ.ordinal() << 5) | COMPARE_BOOL);
        builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, bad);
        builder.emit(Opcodes.POP_TOP);
        builder.emitJump(Opcodes.JUMP_FORWARD, done);
        builder.mark(bad);
        builder.emit(Opcodes.POP_TOP);
        builder.emitJump(Opcodes.JUMP_FORWARD, fail);
        builder.mark(done);
    }

    /** {@code case None:}, {@code case True:} and {@code case False:}. */
    private void matchSingleton(Ast pattern, CodeBuilder.Label fail) {
        Object value = pattern.field("value");
        builder.at(pattern);
        if (value == null) {
            // POP_JUMP_IF_NOT_NONE pops the subject itself, so both paths already consumed it.
            builder.emitJump(Opcodes.POP_JUMP_IF_NOT_NONE, fail);
            return;
        }
        CodeBuilder.Label bad = builder.newLabel();
        CodeBuilder.Label done = builder.newLabel();
        builder.emit(Opcodes.COPY, 1);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyBool.of(Boolean.TRUE.equals(value))));
        builder.emit(Opcodes.IS_OP, 0);
        builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, bad);
        builder.emit(Opcodes.POP_TOP);
        builder.emitJump(Opcodes.JUMP_FORWARD, done);
        builder.mark(bad);
        builder.emit(Opcodes.POP_TOP);
        builder.emitJump(Opcodes.JUMP_FORWARD, fail);
        builder.mark(done);
    }

    /**
     * Whether {@code pattern} is the wildcard {@code _}, which binds nothing and therefore needs no
     * value taken off the subject.
     */
    private static boolean isWildcard(Ast pattern) {
        if (!pattern.kind().equals("MatchAs") || pattern.field("name") != null) {
            return false;
        }
        Object inner = pattern.field("pattern");
        return inner == null;
    }

    /** A list or tuple pattern, fixed-length or with a {@code *rest}. */
    private void matchSequence(Ast pattern, CodeBuilder.Label fail) {
        List<Object> patterns = seq(pattern.field("patterns"));
        int starIndex = -1;
        boolean onlyWildcard = true;
        boolean starWildcard = false;
        for (int i = 0; i < patterns.size(); i++) {
            Ast item = ast(patterns.get(i));
            if (item.kind().equals("MatchStar")) {
                starIndex = i;
                starWildcard = item.field("name") == null;
                onlyWildcard &= starWildcard;
                continue;
            }
            onlyWildcard &= isWildcard(item);
        }
        CodeBuilder.Label wrongShape = builder.newLabel();
        CodeBuilder.Label done = builder.newLabel();
        builder.at(pattern);
        builder.emit(Opcodes.MATCH_SEQUENCE);
        builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, wrongShape);
        if (starIndex < 0) {
            builder.emit(Opcodes.GET_LEN);
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyInt.of(patterns.size())));
            builder.emit(Opcodes.COMPARE_OP, (CompareOp.EQ.ordinal() << 5) | COMPARE_BOOL);
            builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, wrongShape);
        } else {
            int before = starIndex;
            int after = patterns.size() - starIndex - 1;
            // A star whose neighbours are all wildcards accepts any length, and the reference emits
            // no length check at all: `case [*_]` must not ask a registered sequence for `len()`.
            if (before + after > 0) {
                builder.emit(Opcodes.GET_LEN);
                builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyInt.of(before + after)));
                builder.emit(Opcodes.COMPARE_OP, (CompareOp.GE.ordinal() << 5) | COMPARE_BOOL);
                builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, wrongShape);
            }
        }
        if (onlyWildcard) {
            // `case [_, _]` / `case [_, *_]`: the shape check above is the whole pattern, and the
            // reference only pops the subject instead of taking it apart.
            builder.emit(Opcodes.POP_TOP);
        } else if (starWildcard) {
            // A star that binds nothing gets one subscript per named item: unpacking `range(1 << 30)`
            // into `x, y, *_` must not walk a billion items to discard them.
            for (int i = 0; i < patterns.size(); i++) {
                if (i == starIndex) {
                    continue;
                }
                Ast item = ast(patterns.get(i));
                if (isWildcard(item)) {
                    continue;
                }
                builder.at(item);
                builder.emit(Opcodes.COPY, 1);
                if (i < starIndex) {
                    builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyInt.of(i)));
                } else {
                    // The subject need not support negative indexing, so count from the front.
                    builder.emit(Opcodes.GET_LEN);
                    builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyInt.of(patterns.size() - i)));
                    builder.emit(Opcodes.BINARY_OP, BinaryOp.SUB.ordinal());
                }
                builder.emit(Opcodes.BINARY_OP, BinaryOp.SUBSCR_ARG);
                CodeBuilder.Label itemFail = builder.newLabel();
                compilePattern(item, itemFail);
                CodeBuilder.Label nextItem = builder.newLabel();
                builder.emitJump(Opcodes.JUMP_FORWARD, nextItem);
                builder.mark(itemFail);
                builder.emit(Opcodes.POP_TOP);
                builder.emitJump(Opcodes.JUMP_FORWARD, fail);
                builder.mark(nextItem);
            }
            builder.emit(Opcodes.POP_TOP);
        } else {
            if (starIndex < 0) {
                builder.emit(Opcodes.UNPACK_SEQUENCE, patterns.size());
            } else {
                int before = starIndex;
                int after = patterns.size() - starIndex - 1;
                builder.emit(Opcodes.UNPACK_EX, before | (after << 8));
            }
            // The unpack leaves the items in source order from the top down, so a sub-pattern that
            // fails still has every later item on the stack and has to pop them all before failing.
            for (int i = 0; i < patterns.size(); i++) {
                Ast item = ast(patterns.get(i));
                CodeBuilder.Label itemFail = builder.newLabel();
                if (item.kind().equals("MatchStar")) {
                    Object name = item.field("name");
                    if (name == null) {
                        builder.at(item);
                        builder.emit(Opcodes.POP_TOP);
                    } else {
                        storeCapture(item, str(name));
                    }
                } else {
                    compilePattern(item, itemFail);
                }
                CodeBuilder.Label nextItem = builder.newLabel();
                builder.emitJump(Opcodes.JUMP_FORWARD, nextItem);
                builder.mark(itemFail);
                for (int j = i + 1; j < patterns.size(); j++) {
                    builder.at(item);
                    builder.emit(Opcodes.POP_TOP);
                }
                builder.emitJump(Opcodes.JUMP_FORWARD, fail);
                builder.mark(nextItem);
            }
        }
        builder.emitJump(Opcodes.JUMP_FORWARD, done);
        builder.mark(wrongShape);
        builder.emit(Opcodes.POP_TOP);
        builder.emitJump(Opcodes.JUMP_FORWARD, fail);
        builder.mark(done);
    }

    /**
     * A mapping pattern: {@code MATCH_KEYS} answers the values in key order, and an unmatched key
     * list comes back as {@code None}/{@code None} rather than an error.
     *
     * <p>With {@code **rest} the remaining entries are built by copying the subject into a fresh
     * dict and deleting the matched keys, the same thing CPython does; the keys and values the
     * stack held are parked in hidden locals so the two can be separated.
     */
    private void matchMapping(Ast pattern, CodeBuilder.Label fail) {
        List<Object> keys = seq(pattern.field("keys"));
        List<Object> patterns = seq(pattern.field("patterns"));
        Object restField = pattern.field("rest");
        String rest = restField == null ? null : str(restField);
        int count = patterns.size();

        CodeBuilder.Label badShape = builder.newLabel();
        CodeBuilder.Label badKeys = builder.newLabel();
        builder.at(pattern);
        builder.emit(Opcodes.MATCH_MAPPING);
        builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, badShape);
        // `case {}` asks for no key, so the reference emits neither a length check nor `MATCH_KEYS`
        // and the subject need not answer `len()` or `keys()` — a registered mapping can be a plain
        // object. With `**rest` the empty key tuple is still matched, as the reference does.
        if (count > 0) {
            builder.emit(Opcodes.GET_LEN);
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyInt.of(count)));
            builder.emit(Opcodes.COMPARE_OP, (CompareOp.GE.ordinal() << 5) | COMPARE_BOOL);
            builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, badShape);
        }
        if (count > 0 || rest != null) {
            for (Object key : keys) {
                expression(ast(key));
            }
            builder.at(pattern);
            builder.emit(Opcodes.BUILD_TUPLE, count);
            builder.emit(Opcodes.MATCH_KEYS);
            builder.emit(Opcodes.COPY, 1);
            builder.emitJump(Opcodes.POP_JUMP_IF_NONE, badKeys);
        }

        if (rest == null) {
            if (count == 0) {
                builder.at(pattern);
                builder.emit(Opcodes.POP_TOP);
            } else {
                builder.emit(Opcodes.UNPACK_SEQUENCE, count);
                matchUnpacked(patterns, count, keysLeft -> {
                    builder.at(pattern);
                    builder.emit(Opcodes.POP_TOP);
                    builder.emit(Opcodes.POP_TOP);
                    builder.emitJump(Opcodes.JUMP_FORWARD, fail);
                });
                builder.at(pattern);
                builder.emit(Opcodes.POP_TOP);
                builder.emit(Opcodes.POP_TOP);
            }
        } else {
            int valsSlot = scope.slot(MATCH_VALS_TEMP);
            int keysSlot = scope.slot(MATCH_KEYS_TEMP);
            int restSlot = scope.slot(MATCH_REST_TEMP);
            builder.at(pattern);
            builder.emit(Opcodes.STORE_FAST, valsSlot);
            builder.emit(Opcodes.STORE_FAST, keysSlot);
            // A shallow copy of the subject, kept in a local because DELETE_SUBSCR consumes the
            // mapping as well as the key and the remaining keys still have to be read.
            builder.emit(Opcodes.COPY, 1);
            builder.emit(Opcodes.BUILD_MAP, 0);
            builder.emit(Opcodes.SWAP, 2);
            builder.emit(Opcodes.DICT_UPDATE, 1);
            builder.emit(Opcodes.STORE_FAST, restSlot);
            for (int i = 0; i < count; i++) {
                builder.at(pattern);
                builder.emit(Opcodes.LOAD_FAST, restSlot);
                builder.emit(Opcodes.LOAD_FAST, keysSlot);
                builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyInt.of(i)));
                builder.emit(Opcodes.BINARY_OP, BinaryOp.SUBSCR_ARG);
                builder.emit(Opcodes.DELETE_SUBSCR);
            }
            builder.emit(Opcodes.LOAD_FAST, restSlot);
            storeCapture(pattern, rest);
            builder.at(pattern);
            builder.emit(Opcodes.POP_TOP);
            builder.emit(Opcodes.LOAD_FAST, valsSlot);
            builder.emit(Opcodes.UNPACK_SEQUENCE, count);
            matchUnpacked(patterns, count, ignored -> builder.emitJump(Opcodes.JUMP_FORWARD, fail));
        }

        CodeBuilder.Label done = builder.newLabel();
        builder.emitJump(Opcodes.JUMP_FORWARD, done);
        builder.mark(badShape);
        builder.at(pattern);
        builder.emit(Opcodes.POP_TOP);
        builder.emitJump(Opcodes.JUMP_FORWARD, fail);
        builder.mark(badKeys);
        builder.at(pattern);
        builder.emit(Opcodes.POP_TOP);
        builder.emit(Opcodes.POP_TOP);
        builder.emit(Opcodes.POP_TOP);
        builder.emitJump(Opcodes.JUMP_FORWARD, fail);
        builder.mark(done);
    }

    /**
     * Matches {@code patterns} against the {@code count} values an unpack left on the stack, in
     * source order, calling {@code cleanup} to drop whatever the failed pattern still had beneath
     * {@code fail}'s expectations.
     */
    private void matchUnpacked(
            List<Object> patterns, int count, java.util.function.Consumer<Void> cleanup) {
        for (int i = 0; i < count; i++) {
            CodeBuilder.Label itemFail = builder.newLabel();
            compilePattern(ast(patterns.get(i)), itemFail);
            CodeBuilder.Label nextItem = builder.newLabel();
            builder.emitJump(Opcodes.JUMP_FORWARD, nextItem);
            builder.mark(itemFail);
            for (int j = i + 1; j < count; j++) {
                builder.emit(Opcodes.POP_TOP);
            }
            cleanup.accept(null);
            builder.mark(nextItem);
        }
    }

    /** {@code case C(a, b, k=c):}: {@code MATCH_CLASS} answers the attributes it read. */
    private void matchClass(Ast pattern, CodeBuilder.Label fail) {
        List<Object> patterns = seq(pattern.field("patterns"));
        List<Object> attributes = seq(pattern.field("kwd_attrs"));
        List<Object> keywordPatterns = seq(pattern.field("kwd_patterns"));
        int positional = patterns.size();
        List<PyObject> names = new ArrayList<>();
        for (Object attribute : attributes) {
            names.add(PyStr.of(str(attribute)));
        }
        CodeBuilder.Label bad = builder.newLabel();
        CodeBuilder.Label done = builder.newLabel();
        builder.at(pattern);
        expression(ast(pattern.field("cls")));
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyTuple.of(names.toArray(new PyObject[0]))));
        builder.emit(Opcodes.MATCH_CLASS, positional);
        builder.emit(Opcodes.COPY, 1);
        builder.emitJump(Opcodes.POP_JUMP_IF_NONE, bad);
        int total = positional + keywordPatterns.size();
        builder.emit(Opcodes.UNPACK_SEQUENCE, total);
        List<Object> all = new ArrayList<>(patterns);
        all.addAll(keywordPatterns);
        matchUnpacked(all, total, ignored -> builder.emitJump(Opcodes.JUMP_FORWARD, fail));
        builder.emitJump(Opcodes.JUMP_FORWARD, done);
        builder.mark(bad);
        builder.at(pattern);
        builder.emit(Opcodes.POP_TOP);
        builder.emitJump(Opcodes.JUMP_FORWARD, fail);
        builder.mark(done);
    }

    /** {@code case 1 | 2:}: one copy of the subject per alternative, all succeeding at one label. */
    private void matchOr(Ast pattern, CodeBuilder.Label fail) {
        List<Object> alternatives = seq(pattern.field("patterns"));
        CodeBuilder.Label done = builder.newLabel();
        for (Object alternative : alternatives) {
            CodeBuilder.Label altFail = builder.newLabel();
            builder.at(pattern);
            builder.emit(Opcodes.COPY, 1);
            compilePattern(ast(alternative), altFail);
            builder.emitJump(Opcodes.JUMP_FORWARD, done);
            builder.mark(altFail);
        }
        builder.emit(Opcodes.POP_TOP);
        builder.emitJump(Opcodes.JUMP_FORWARD, fail);
        builder.mark(done);
        builder.emit(Opcodes.POP_TOP);
    }

    /** A capture ({@code case x:}), a wildcard ({@code case _:}), or {@code P as name}. */
    private void matchAs(Ast pattern, CodeBuilder.Label fail) {
        Object nameField = pattern.field("name");
        String name = nameField == null ? null : str(nameField);
        Ast inner = ast(pattern.field("pattern"));
        if (inner == null) {
            builder.at(pattern);
            if (name == null) {
                builder.emit(Opcodes.POP_TOP);
            } else {
                storeCapture(pattern, name);
            }
            return;
        }
        if (name == null) {
            compilePattern(inner, fail);
            return;
        }
        CodeBuilder.Label innerFail = builder.newLabel();
        CodeBuilder.Label done = builder.newLabel();
        builder.at(pattern);
        builder.emit(Opcodes.COPY, 1);
        compilePattern(inner, innerFail);
        storeCapture(pattern, name);
        builder.emitJump(Opcodes.JUMP_FORWARD, done);
        builder.mark(innerFail);
        builder.emit(Opcodes.POP_TOP);
        builder.emitJump(Opcodes.JUMP_FORWARD, fail);
        builder.mark(done);
    }

    /** Writes one pattern capture into its hidden local, consuming the value on top of the stack. */
    private void storeCapture(Ast node, String name) {
        builder.at(node);
        builder.emit(Opcodes.STORE_FAST, scope.slot(CAPTURE_TEMP + name));
    }

    /** Copies every deferred capture of a matched pattern from its hidden local to its real name. */
    private void bindCaptures(Ast pattern) {
        switch (pattern.kind()) {
            case "MatchAs" -> {
                Ast inner = ast(pattern.field("pattern"));
                if (inner != null) {
                    bindCaptures(inner);
                }
                Object name = pattern.field("name");
                if (name != null) {
                    bindCapture(pattern, str(name));
                }
            }
            case "MatchStar" -> {
                Object name = pattern.field("name");
                if (name != null) {
                    bindCapture(pattern, str(name));
                }
            }
            case "MatchMapping" -> {
                for (Object inner : seq(pattern.field("patterns"))) {
                    bindCaptures(ast(inner));
                }
                Object rest = pattern.field("rest");
                if (rest != null) {
                    bindCapture(pattern, str(rest));
                }
            }
            case "MatchSequence", "MatchOr" -> {
                for (Object inner : seq(pattern.field("patterns"))) {
                    bindCaptures(ast(inner));
                }
            }
            case "MatchClass" -> {
                for (Object inner : seq(pattern.field("patterns"))) {
                    bindCaptures(ast(inner));
                }
                for (Object inner : seq(pattern.field("kwd_patterns"))) {
                    bindCaptures(ast(inner));
                }
            }
            default -> {}
        }
    }

    private void bindCapture(Ast node, String name) {
        builder.at(node);
        builder.emit(Opcodes.LOAD_FAST, scope.slot(CAPTURE_TEMP + name));
        storeName(node, name);
    }

    private void withStatement(Ast node) {
        withItem(node, seq(node.field("items")), 0);
    }

    private void withItem(Ast node, List<Object> items, int index) {
        Ast item = ast(items.get(index));
        expression(ast(item.field("context_expr")));
        builder.at(item);
        builder.emit(Opcodes.COPY, 1);
        builder.emit(Opcodes.LOAD_SPECIAL, LOAD_SPECIAL_EXIT);
        builder.emit(Opcodes.SWAP, 2);
        builder.emit(Opcodes.SWAP, 3);
        builder.emit(Opcodes.LOAD_SPECIAL, LOAD_SPECIAL_ENTER);
        builder.emit(Opcodes.CALL, 0);

        int savedBase = stackBase;
        stackBase = savedBase + 2;
        CodeBuilder.Label handler = builder.newLabel();
        CodeBuilder.Label end = builder.newLabel();
        // The guard starts at the `as` target assignment: a failed unpack still has to reach
        // __exit__ with the exception.
        CodeBuilder.Handler bodyRange = builder.startHandler(handler, stackBase, true);
        cleanups.add(new WithCleanup(node, ++nestLevel));
        pushBlock(item);
        Ast target = ast(item.field("optional_vars"));
        if (target != null) {
            storeTarget(target);
        } else {
            builder.at(item);
            builder.emit(Opcodes.POP_TOP);
        }
        if (index + 1 < items.size()) {
            withItem(node, items, index + 1);
        } else {
            block(node.field("body"));
        }
        popBlock();
        cleanups.remove(cleanups.size() - 1);
        builder.endHandler(bodyRange);

        emitWithExit(ast(item.field("context_expr")));
        builder.at(node);
        builder.emitJump(Opcodes.JUMP_FORWARD, end);

        builder.mark(handler);
        CodeBuilder.Label cleanup = builder.newLabel();
        CodeBuilder.Handler guard =
                builder.startHandler(cleanup, savedBase + 4, true);
        // The reference attributes the `__exit__` call to the context expression, so a raise from
        // `__exit__` points at `self.ExitRaises()` rather than the whole `with` statement.
        builder.at(ast(item.field("context_expr")));
        builder.emit(Opcodes.PUSH_EXC_INFO);
        builder.emit(Opcodes.WITH_EXCEPT_START);
        builder.emit(Opcodes.TO_BOOL);
        CodeBuilder.Label suppressed = builder.newLabel();
        builder.emitJump(Opcodes.POP_JUMP_IF_TRUE, suppressed);
        // Drop the previous exception below the re-raise without losing the saved offset the
        // RERAISE reads, so the handled exception goes back to what it was around this with.
        builder.emit(Opcodes.COPY, 2);
        builder.emit(Opcodes.POP_EXCEPT);
        builder.emit(Opcodes.RERAISE, 2);
        builder.mark(suppressed);
        builder.emit(Opcodes.POP_TOP);
        builder.endHandler(guard);
        builder.emit(Opcodes.POP_EXCEPT);
        builder.emit(Opcodes.POP_TOP);
        builder.emit(Opcodes.POP_TOP);
        builder.emit(Opcodes.POP_TOP);
        builder.at(node);
        builder.emitJump(Opcodes.JUMP_FORWARD, end);

        builder.mark(cleanup);
        builder.emit(Opcodes.COPY, 3);
        builder.emit(Opcodes.POP_EXCEPT);
        builder.emit(Opcodes.RERAISE, 1);

        builder.mark(end);
        stackBase = savedBase;
    }

    /** Calls the {@code __exit__} that sits under the current with body with three Nones. */
    private void emitWithExit(Ast site) {
        builder.at(site);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        builder.emit(Opcodes.CALL, 3);
        builder.emit(Opcodes.POP_TOP);
    }

    private void asyncWithStatement(Ast node) {
        asyncWithItem(node, seq(node.field("items")), 0);
    }

    /**
     * {@code async with}: the prefix loads {@code __aexit__} before {@code __aenter__} so the value
     * is protected the moment it exists, and both calls are awaited with the same {@code SEND} loop
     * {@code await} uses. The exception path matches {@code with}, with {@code WITH_EXCEPT_START}'s
     * answer awaited before it is tested for suppression.
     */
    private void asyncWithItem(Ast node, List<Object> items, int index) {
        Ast item = ast(items.get(index));
        expression(ast(item.field("context_expr")));
        builder.at(item);
        builder.emit(Opcodes.COPY, 1);
        builder.emit(Opcodes.LOAD_SPECIAL, LOAD_SPECIAL_AEXIT);
        builder.emit(Opcodes.SWAP, 2);
        builder.emit(Opcodes.SWAP, 3);
        builder.emit(Opcodes.LOAD_SPECIAL, LOAD_SPECIAL_AENTER);
        builder.emit(Opcodes.CALL, 0);
        builder.emit(Opcodes.GET_AWAITABLE, 1);
        emitAwaitLoop(item, stackBase + 4);

        int savedBase = stackBase;
        stackBase = savedBase + 2;
        CodeBuilder.Label handler = builder.newLabel();
        CodeBuilder.Label end = builder.newLabel();
        CodeBuilder.Handler bodyRange = builder.startHandler(handler, stackBase, true);
        cleanups.add(new AsyncWithCleanup(++nestLevel));
        pushBlock(item);
        Ast target = ast(item.field("optional_vars"));
        if (target != null) {
            storeTarget(target);
        } else {
            builder.at(item);
            builder.emit(Opcodes.POP_TOP);
        }
        if (index + 1 < items.size()) {
            asyncWithItem(node, items, index + 1);
        } else {
            block(node.field("body"));
        }
        popBlock();
        cleanups.remove(cleanups.size() - 1);
        builder.endHandler(bodyRange);

        emitAsyncWithExit(node);
        builder.at(node);
        builder.emitJump(Opcodes.JUMP_FORWARD, end);

        builder.mark(handler);
        CodeBuilder.Label cleanup = builder.newLabel();
        CodeBuilder.Handler guard =
                builder.startHandler(cleanup, savedBase + 4, true);
        builder.at(node);
        builder.emit(Opcodes.PUSH_EXC_INFO);
        builder.emit(Opcodes.WITH_EXCEPT_START);
        builder.emit(Opcodes.GET_AWAITABLE, 2);
        emitAwaitLoop(node, stackBase + 5);
        builder.emit(Opcodes.TO_BOOL);
        CodeBuilder.Label suppressed = builder.newLabel();
        builder.emitJump(Opcodes.POP_JUMP_IF_TRUE, suppressed);
        builder.emit(Opcodes.COPY, 2);
        builder.emit(Opcodes.POP_EXCEPT);
        builder.emit(Opcodes.RERAISE, 2);
        builder.mark(suppressed);
        builder.emit(Opcodes.POP_TOP);
        builder.endHandler(guard);
        builder.emit(Opcodes.POP_EXCEPT);
        builder.emit(Opcodes.POP_TOP);
        builder.emit(Opcodes.POP_TOP);
        builder.emit(Opcodes.POP_TOP);
        builder.at(node);
        builder.emitJump(Opcodes.JUMP_FORWARD, end);

        builder.mark(cleanup);
        builder.emit(Opcodes.COPY, 3);
        builder.emit(Opcodes.POP_EXCEPT);
        builder.emit(Opcodes.RERAISE, 1);

        builder.mark(end);
        stackBase = savedBase;
    }

    /** Calls the {@code __aexit__} that sits under the current {@code async with} body. */
    private void emitAsyncWithExit(Ast site) {
        builder.at(site);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        builder.emit(Opcodes.CALL, 3);
        builder.emit(Opcodes.GET_AWAITABLE, 2);
        emitAwaitLoop(site, stackBase);
        builder.emit(Opcodes.POP_TOP);
    }

    /**
     * The {@code SEND}/{@code YIELD_VALUE}/{@code RESUME} loop with the {@code CLEANUP_THROW}
     * handler, given the awaitable already on the stack. {@code level} is the stack depth the
     * {@code CLEANUP_THROW} handler keeps: the awaitable and the value {@code SEND} holds at the
     * {@code YIELD_VALUE}, plus everything already below them.
     */
    private void emitAwaitLoop(Ast site, int level) {
        builder.at(site);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        CodeBuilder.Label send = builder.newLabel();
        CodeBuilder.Label exhausted = builder.newLabel();
        CodeBuilder.Label cleanup = builder.newLabel();
        CodeBuilder.Label after = builder.newLabel();
        builder.mark(send);
        builder.emitJump(Opcodes.SEND, exhausted);
        CodeBuilder.Handler handler = builder.startHandler(cleanup, level, false);
        builder.emit(Opcodes.YIELD_VALUE, 1);
        builder.emit(Opcodes.RESUME, 3);
        builder.endHandler(handler);
        builder.emitJump(Opcodes.JUMP_BACKWARD_NO_INTERRUPT, send);
        builder.mark(exhausted);
        builder.emit(Opcodes.END_SEND);
        builder.emitJump(Opcodes.JUMP_FORWARD, after);
        builder.mark(cleanup);
        builder.emit(Opcodes.CLEANUP_THROW);
        builder.emitJump(Opcodes.JUMP_BACKWARD_NO_INTERRUPT, exhausted);
        builder.mark(after);
    }

    private void assertStatement(Ast node) {
        Ast test = ast(node.field("test"));
        if ("Tuple".equals(test.kind()) && !seq(test.field("elts")).isEmpty()) {
            warning(node, "assertion is always true, perhaps remove parentheses?");
        }
        // The warning is owed whatever the level; the test itself is not. `codegen_assert` asks
        // `OPTIMIZATION_LEVEL` before it emits the jump, so `compile(..., optimize=1)` drops the
        // statement while `ast.parse(..., optimize=1)` still shows it.
        if (optimize > 0) {
            return;
        }
        expression(test);
        CodeBuilder.Label end = builder.newLabel();
        // The failure belongs to the tested expression, not to the whole `assert` line: this is
        // what lets a traceback underline `1 > 2` (and stay quiet when the test spans two lines)
        // instead of pointing at the `assert` keyword.
        builder.at(test);
        builder.emitJump(Opcodes.POP_JUMP_IF_TRUE, end);
        builder.at(test);
        builder.emit(Opcodes.LOAD_COMMON_CONSTANT, 0);
        Ast message = ast(node.field("msg"));
        if (message == null) {
            builder.emit(Opcodes.RAISE_VARARGS, 1);
        } else {
            exprDepth = 1;
            expression(message);
            exprDepth = 0;
            builder.at(test);
            builder.emit(Opcodes.CALL, 0);
            builder.emit(Opcodes.RAISE_VARARGS, 1);
        }
        builder.mark(end);
    }

    private void functionDef(Ast node) {
        Ast arguments = ast(node.field("args"));
        Ast returns = node.field("returns") == null ? null : ast(node.field("returns"));

        String name = str(node.field("name"));
        List<Object> decorators = seq(node.field("decorator_list"));
        // Decorator expressions are evaluated before the defaults, top to bottom.
        for (Object decorator : decorators) {
            expression(ast(decorator));
        }
        if (!seq(node.field("type_params")).isEmpty()) {
            genericFunctionDef(node, arguments, returns, name, decorators);
            return;
        }
        Symtable.Entry entry = scope.takeFunctionEntry(name, node);
        Symtable.Entry annotationEntry = scope.takeFunctionAnnotationEntry(node, entry);
        String qualName = qualifiedName(name, true);
        String annotationQualName = qualifiedName("__annotate__");
        int firstLine = firstLine(node);
        Annotation annotate =
                annotationEntry == null
                        ? null
                        : annotationCode(
                                node,
                                annotationEntry,
                                annotationQualName,
                                firstLine,
                                arguments,
                                returns,
                                null);
        NativeCode code =
                functionCode(
                        node,
                        entry,
                        name,
                        qualName,
                        firstLine,
                        arguments,
                        null,
                        seq(node.field("body")));
        emitFunctionValue(node, arguments, code, closureFreeVars(code), annotate);
        // CALL 0 takes the function below as its self slot and the decorator as its callable, so
        // the decorators are applied bottom up before the result is stored. Each application keeps
        // its decorator expression's line, which is what a trace reports before the call.
        for (int i = 0; i < decorators.size(); i++) {
            builder.at(ast(decorators.get(decorators.size() - 1 - i)));
            builder.emit(Opcodes.CALL, 0);
        }
        storeName(node, name);
    }

    private void classDef(Ast node) {
        String name = str(node.field("name"));
        List<Object> decorators = seq(node.field("decorator_list"));
        for (Object decorator : decorators) {
            expression(ast(decorator));
        }
        if (!seq(node.field("type_params")).isEmpty()) {
            genericClassDef(node, name, decorators);
            return;
        }

        Symtable.Entry entry = scope.takeClassEntry(name, node);
        String qualName = qualifiedName(name, true);
        int firstLine = firstLine(node);
        NativeCode code =
                classCode(node, entry, name, qualName, firstLine, seq(node.field("body")));

        List<Object> bases = seq(node.field("bases"));
        List<Object> keywords = seq(node.field("keywords"));
        // A repeated literal keyword is `SyntaxError` at compile time, exactly as in a call.
        checkKeywordNames(keywords);
        // The class body's own free list, which for a name the body also binds is not the same as
        // the symbol table's scope bits: it arrives through DEF_FREE_CLASS. Building the tuple from
        // the finished code object keeps the two in step whatever the reason for the free variable.
        List<String> classFree = closureFreeVars(code);
        builder.at(node);
        builder.emit(Opcodes.LOAD_BUILD_CLASS);
        builder.emit(Opcodes.PUSH_NULL);
        if (!classFree.isEmpty()) {
            // A class defined inside a function closes over that function's cells, which the class
            // body reaches through COPY_FREE_VARS.
            for (String free : classFree) {
                builder.emit(Opcodes.LOAD_FAST, scope.slot(free));
            }
            builder.emit(Opcodes.BUILD_TUPLE, classFree.size());
        }
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(code));
        builder.emit(Opcodes.MAKE_FUNCTION);
        if (!classFree.isEmpty()) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_CLOSURE);
        }
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(name)));
        boolean expands = false;
        for (Object base : bases) {
            if ("Starred".equals(ast(base).kind())) {
                expands = true;
            }
        }
        for (Object keyword : keywords) {
            if (ast(keyword).field("arg") == null) {
                expands = true;
            }
        }
        if (!expands) {
            for (Object base : bases) {
                expression(ast(base));
            }
            int positional = 2 + bases.size();
            if (keywords.isEmpty()) {
                builder.at(node);
                builder.emit(Opcodes.CALL, positional);
            } else {
                List<String> names = new ArrayList<>();
                for (Object keyword : keywords) {
                    Ast value = ast(keyword);
                    expression(ast(value.field("value")));
                    names.add(str(value.field("arg")));
                }
                builder.at(node);
                builder.emit(
                        Opcodes.LOAD_CONST, builder.addConst(keywordNames(keywords)));
                builder.emit(Opcodes.CALL_KW, positional + names.size());
            }
        } else {
            // `__build_class__(func, name, *bases, **kwds)` is a star call like any other: the
            // two fixed arguments become a list, starred bases extend it, and the keyword mapping
            // gets the literal keys first and then every `**` mapping.
            builder.at(node);
            builder.emit(Opcodes.BUILD_LIST, 2);
            for (Object base : bases) {
                Ast value = ast(base);
                if ("Starred".equals(value.kind())) {
                    expression(ast(value.field("value")));
                    builder.at(node);
                    builder.emit(Opcodes.LIST_EXTEND, 1);
                } else {
                    expression(value);
                    builder.at(node);
                    builder.emit(Opcodes.LIST_APPEND, 1);
                }
            }
            builder.at(node);
            builder.emit(Opcodes.CALL_INTRINSIC_1, INTRINSIC_LIST_TO_TUPLE);
            int fixed = 0;
            for (Object keyword : keywords) {
                if (ast(keyword).field("arg") != null) {
                    fixed++;
                }
            }
            if (fixed > 0 || !keywords.isEmpty()) {
                for (Object keyword : keywords) {
                    Ast value = ast(keyword);
                    if (value.field("arg") != null) {
                        builder.emit(
                                Opcodes.LOAD_CONST,
                                builder.addConst(PyStr.of(str(value.field("arg")))));
                        expression(ast(value.field("value")));
                    }
                }
                builder.at(node);
                builder.emit(Opcodes.BUILD_MAP, fixed);
                for (Object keyword : keywords) {
                    Ast value = ast(keyword);
                    if (value.field("arg") == null) {
                        expression(ast(value.field("value")));
                        builder.at(node);
                        builder.emit(Opcodes.DICT_MERGE, 1);
                    }
                }
            } else {
                builder.emit(Opcodes.PUSH_NULL);
            }
            builder.at(node);
            builder.emit(Opcodes.CALL_FUNCTION_EX, keywords.isEmpty() ? 0 : 1);
        }
        // Same CALL 0 convention as a decorated function: the class sits in the self slot, and each
        // application keeps its decorator expression's line.
        for (int i = 0; i < decorators.size(); i++) {
            builder.at(ast(decorators.get(decorators.size() - 1 - i)));
            builder.emit(Opcodes.CALL, 0);
        }
        storeName(node, name);
    }

    // ------------------------------------------------------------------
    // PEP 695 type parameters and `type` aliases
    // ------------------------------------------------------------------

    /** Saved frame state while a helper code object is compiled in a nested scope. */
    private record ScopeState(
            Scope scope,
            CodeBuilder builder,
            Deque<Loop> loops,
            List<Cleanup> cleanups,
            int stackBase,
            int exprDepth,
            boolean inExceptStar,
            Map<Ast, Integer> annotationIndex,
            Set<Ast> conditionalAnnotations) {}

    private ScopeState pushScope(Symtable.Entry entry, String qualName) {
        ScopeState saved =
                new ScopeState(
                        scope,
                        builder,
                        loops,
                        new ArrayList<>(cleanups),
                        stackBase,
                        exprDepth,
                        inExceptStar,
                        annotationIndex,
                        conditionalAnnotations);
        scope = new Scope(scope, entry, qualName, null);
        builder = scope.builder;
        loops = new ArrayDeque<>();
        cleanups.clear();
        stackBase = 0;
        exprDepth = 0;
        inExceptStar = false;
        annotationIndex = new IdentityHashMap<>();
        conditionalAnnotations = Collections.newSetFromMap(new IdentityHashMap<>());
        return saved;
    }

    private void popScope(ScopeState saved) {
        scope = saved.scope();
        builder = saved.builder();
        loops = saved.loops();
        cleanups.clear();
        cleanups.addAll(saved.cleanups());
        stackBase = saved.stackBase();
        exprDepth = saved.exprDepth();
        inExceptStar = saved.inExceptStar();
        annotationIndex = saved.annotationIndex();
        conditionalAnnotations = saved.conditionalAnnotations();
    }

    private void emitClosureTuple(Ast node, List<String> freeVars) {
        if (freeVars.isEmpty()) {
            return;
        }
        builder.at(node);
        for (String free : freeVars) {
            builder.emit(Opcodes.LOAD_FAST, scope.slot(free));
        }
        builder.emit(Opcodes.BUILD_TUPLE, freeVars.size());
    }

    /** The lazy value function of a `type` alias or of a TypeVar bound/default. */
    private NativeCode typeValueCode(
            Ast node,
            Symtable.Entry entry,
            String name,
            String qualName,
            int firstLine,
            Ast value,
            boolean tupleResult) {
        ScopeState saved = pushScope(entry, qualName);
        if (!scope.freeVars.isEmpty()) {
            builder.emit(Opcodes.COPY_FREE_VARS, scope.freeVars.size());
        }
        for (String cell : scope.cellVars) {
            builder.emit(Opcodes.MAKE_CELL, scope.slot(cell));
        }
        builder.emit(Opcodes.RESUME, 0);

        // if format > 2: raise NotImplementedError
        CodeBuilder.Label supported = builder.newLabel();
        builder.emit(Opcodes.LOAD_FAST, scope.slot(".format"));
        builder.emit(Opcodes.LOAD_SMALL_INT, 2);
        builder.emit(Opcodes.COMPARE_OP, CompareOp.GT.ordinal() << 5);
        builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, supported);
        builder.emit(Opcodes.LOAD_COMMON_CONSTANT, 1);
        builder.emit(Opcodes.RAISE_VARARGS, 1);
        builder.mark(supported);

        if (tupleResult) {
            for (Object element : seq(value.field("elts"))) {
                expression(ast(element));
            }
            builder.emit(Opcodes.BUILD_TUPLE, seq(value.field("elts")).size());
        } else {
            // A `TypeVarTuple` default may be written `= *tuple[int]`, which is the same one-item
            // unpack an annotation's `*Ts` is; anything else falls through unchanged.
            annotationExpression(value);
        }
        builder.at(node);
        builder.emit(Opcodes.RETURN_VALUE);

        int flags = CO_OPTIMIZED | CO_NEWLOCALS;
        if (entry.nested) {
            flags |= CO_NESTED;
        }
        NativeCode code =
                builder.build(
                        fileName,
                        name,
                        qualName,
                        firstLine,
                        1,
                        1,
                        0,
                        codeFlags(flags),
                        scope.varNames,
                        scope.cellVars,
                        scope.freeVars);
        popScope(saved);
        return code;
    }

    private void emitTypeParamThunk(Ast node, NativeCode code, List<String> freeVars) {
        builder.at(node);
        builder.emit(
                Opcodes.LOAD_CONST,
                builder.addConst(PyTuple.of(new PyObject[] {PyInt.of(1)})));
        emitClosureTuple(node, freeVars);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(code));
        builder.emit(Opcodes.MAKE_FUNCTION);
        if (!freeVars.isEmpty()) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_CLOSURE);
        }
        builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_DEFAULTS);
    }

    /** Leaves one TypeVar, ParamSpec or TypeVarTuple on the stack. */
    private void emitTypeParam(Ast node, Ast typeParam, int firstLine) {
        String name = str(typeParam.field("name"));
        String kind = typeParam.kind();
        builder.at(typeParam);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(name)));

        Ast bound = typeParam.field("bound") == null ? null : ast(typeParam.field("bound"));
        if (bound != null) {
            boolean constraints = "Tuple".equals(bound.kind());
            Symtable.Entry boundEntry = scope.takeTypeVariableEntry(name, typeParam);
            NativeCode code =
                    typeValueCode(
                            typeParam,
                            boundEntry,
                            name,
                            qualifiedName(name),
                            firstLine,
                            bound,
                            constraints);
            emitTypeParamThunk(typeParam, code, closureFreeVars(code));
            builder.emit(
                    Opcodes.CALL_INTRINSIC_2,
                    constraints
                            ? INTRINSIC_TYPEVAR_WITH_CONSTRAINTS
                            : INTRINSIC_TYPEVAR_WITH_BOUND);
        } else {
            int intrinsic =
                    switch (kind) {
                        case "TypeVar" -> INTRINSIC_TYPEVAR;
                        case "ParamSpec" -> INTRINSIC_PARAMSPEC;
                        case "TypeVarTuple" -> INTRINSIC_TYPEVARTUPLE;
                        default -> throw refuse(typeParam, "type parameter " + kind);
                    };
            builder.emit(Opcodes.CALL_INTRINSIC_1, intrinsic);
        }

        Ast defaultValue =
                typeParam.field("default_value") == null
                        ? null
                        : ast(typeParam.field("default_value"));
        if (defaultValue != null) {
            Symtable.Entry defaultEntry = scope.takeTypeVariableEntry(name, typeParam);
            NativeCode code =
                    typeValueCode(
                            typeParam,
                            defaultEntry,
                            name,
                            qualifiedName(name),
                            firstLine,
                            defaultValue,
                            false);
            emitTypeParamThunk(typeParam, code, closureFreeVars(code));
            builder.emit(Opcodes.CALL_INTRINSIC_2, INTRINSIC_SET_TYPEPARAM_DEFAULT);
        }

        builder.emit(Opcodes.COPY, 1);
        // The TypeVar keeps the name the source spelled, but the binding goes to the symbol the
        // symbol table recorded: inside a class body a type parameter with two leading underscores
        // is mangled like any other name there, which is what `_Py_MaybeMangle` does for
        // `codegen_nameop` in the reference.
        String slotName = typeParamBinding == null
                ? mangle(name)
                : Symtable.mangle(typeParamBinding, name);
        if (scope.scopeOf(slotName) == Symtable.CELL) {
            builder.emit(Opcodes.STORE_DEREF, scope.slot(slotName));
        } else {
            builder.emit(Opcodes.STORE_FAST, scope.slot(slotName));
        }
    }

    /** Emits every type parameter and replaces them with the `__type_params__` tuple. */
    private void emitTypeParams(List<Object> typeParams, int firstLine) {
        boolean seenDefault = false;
        for (Object typeParam : typeParams) {
            Ast parameter = ast(typeParam);
            boolean hasDefault = parameter.field("default_value") != null;
            if (seenDefault && !hasDefault) {
                throw syntaxError(
                        parameter,
                        "non-default type parameter '" + str(parameter.field("name"))
                                + "' follows default type parameter");
            }
            seenDefault |= hasDefault;
            emitTypeParam(null, parameter, firstLine);
        }
        builder.emit(Opcodes.BUILD_TUPLE, typeParams.size());
    }

    private void typeAliasStatement(Ast node) {
        String name = str(ast(node.field("name")).field("id"));
        List<Object> typeParams = seq(node.field("type_params"));
        Ast value = ast(node.field("value"));
        String qualName = qualifiedName(name);
        int firstLine = firstLine(node);

        if (typeParams.isEmpty()) {
            Symtable.Entry aliasEntry = scope.takeTypeAliasEntry(name, node);
            NativeCode code =
                    typeValueCode(node, aliasEntry, name, qualName, firstLine, value, false);
            builder.at(node);
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(name)));
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
            emitTypeAliasObject(node, code, closureFreeVars(code));
        } else {
            Symtable.Entry typeParamsEntry = scope.takeTypeParamsEntry(name, node);
            String typeParamsQualName = qualifiedName("<generic parameters of " + name + ">");
            NativeCode code =
                    genericAliasParamsCode(
                            node,
                            typeParamsEntry,
                            name,
                            typeParamsQualName,
                            firstLine,
                            typeParams,
                            value);
            List<String> freeVars = closureFreeVars(code);
            builder.at(node);
            emitClosureTuple(node, freeVars);
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(code));
            builder.emit(Opcodes.MAKE_FUNCTION);
            if (!freeVars.isEmpty()) {
                builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_CLOSURE);
            }
            builder.emit(Opcodes.PUSH_NULL);
            builder.emit(Opcodes.CALL, 0);
        }
        storeName(node, name);
    }

    /** Assumes the alias name (and, for a generic alias, the type parameters) is on the stack. */
    private void emitTypeAliasObject(Ast node, NativeCode code, List<String> freeVars) {
        builder.emit(
                Opcodes.LOAD_CONST,
                builder.addConst(PyTuple.of(new PyObject[] {PyInt.of(1)})));
        emitClosureTuple(node, freeVars);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(code));
        builder.emit(Opcodes.MAKE_FUNCTION);
        if (!freeVars.isEmpty()) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_CLOSURE);
        }
        builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_DEFAULTS);
        builder.emit(Opcodes.BUILD_TUPLE, 3);
        builder.emit(Opcodes.CALL_INTRINSIC_1, INTRINSIC_TYPEALIAS);
    }

    private NativeCode genericAliasParamsCode(
            Ast node,
            Symtable.Entry entry,
            String name,
            String qualName,
            int firstLine,
            List<Object> typeParams,
            Ast value) {
        ScopeState saved = pushScope(entry, qualName);
        Symtable.Entry aliasEntry = scope.takeTypeAliasEntry(name, node);
        String aliasQualName = qualifiedName(name);
        NativeCode aliasCode =
                typeValueCode(
                        node, aliasEntry, name, aliasQualName, firstLine, value, false);

        builder.at(node);
        if (!scope.freeVars.isEmpty()) {
            builder.emit(Opcodes.COPY_FREE_VARS, scope.freeVars.size());
        }
        for (String cell : scope.cellVars) {
            builder.emit(Opcodes.MAKE_CELL, scope.slot(cell));
        }
        builder.emit(Opcodes.RESUME, 0);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(name)));
        emitTypeParams(typeParams, firstLine);
        emitTypeAliasObject(node, aliasCode, closureFreeVars(aliasCode));
        builder.at(node);
        builder.emit(Opcodes.RETURN_VALUE);

        NativeCode code = buildAuxCode(node, "<generic parameters of " + name + ">", qualName, firstLine, 0);
        popScope(saved);
        return code;
    }

    private NativeCode buildAuxCode(Ast node, String name, String qualName, int firstLine, int argCount) {
        int flags = CO_OPTIMIZED | CO_NEWLOCALS;
        if (scope.entry.nested) {
            flags |= CO_NESTED;
        }
        return builder.build(
                fileName,
                name,
                qualName,
                firstLine,
                argCount,
                0,
                0,
                codeFlags(flags),
                scope.varNames,
                scope.cellVars,
                scope.freeVars);
    }

    private boolean hasDefaults(Ast arguments) {
        return !seq(arguments.field("defaults")).isEmpty();
    }

    private boolean hasKwDefaults(Ast arguments) {
        for (Object value : seq(arguments.field("kw_defaults"))) {
            if (value != null) {
                return true;
            }
        }
        return false;
    }

    private void emitFunctionDefaults(Ast node, Ast arguments) {
        List<Object> defaults = seq(arguments.field("defaults"));
        if (!defaults.isEmpty()) {
            for (Object value : defaults) {
                expression(ast(value));
            }
            builder.at(node);
            builder.emit(Opcodes.BUILD_TUPLE, defaults.size());
        }
        List<Object> kwDefaults = seq(arguments.field("kw_defaults"));
        List<String> names = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        for (int i = 0; i < kwDefaults.size(); i++) {
            if (kwDefaults.get(i) != null) {
                names.add(mangle(str(ast(seq(arguments.field("kwonlyargs")).get(i)).field("arg"))));
                values.add(kwDefaults.get(i));
            }
        }
        if (!values.isEmpty()) {
            builder.at(node);
            builder.emit(Opcodes.BUILD_MAP, 0);
            for (int i = 0; i < values.size(); i++) {
                builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(names.get(i))));
                expression(ast(values.get(i)));
                builder.emit(Opcodes.MAP_ADD, 1);
            }
        }
    }

    private void genericFunctionDef(
            Ast node, Ast arguments, Ast returns, String name, List<Object> decorators) {
        boolean defaults = hasDefaults(arguments);
        boolean kwDefaults = hasKwDefaults(arguments);
        int defaultsCount = (defaults ? 1 : 0) + (kwDefaults ? 1 : 0);

        emitFunctionDefaults(node, arguments);

        Symtable.Entry entry = scope.takeTypeParamsEntry(name, node);
        String qualName = qualifiedName("<generic parameters of " + name + ">");
        int firstLine = firstLine(node);
        NativeCode code =
                genericFunctionParamsCode(
                        node, entry, name, arguments, returns, qualName, firstLine, defaults, kwDefaults);
        List<String> freeVars = closureFreeVars(code);

        builder.at(node);
        if (defaultsCount == 2) {
            builder.emit(Opcodes.SWAP, 2);
        }
        emitClosureTuple(node, freeVars);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(code));
        builder.emit(Opcodes.MAKE_FUNCTION);
        if (!freeVars.isEmpty()) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_CLOSURE);
        }
        if (defaultsCount == 0) {
            builder.emit(Opcodes.PUSH_NULL);
            builder.emit(Opcodes.CALL, 0);
        } else {
            builder.emit(Opcodes.SWAP, defaultsCount + 1);
            builder.emit(Opcodes.CALL, defaultsCount - 1);
        }
        for (int i = 0; i < decorators.size(); i++) {
            builder.at(ast(decorators.get(decorators.size() - 1 - i)));
            builder.emit(Opcodes.CALL, 0);
        }
        storeName(node, name);
    }

    private NativeCode genericFunctionParamsCode(
            Ast node,
            Symtable.Entry entry,
            String name,
            Ast arguments,
            Ast returns,
            String qualName,
            int firstLine,
            boolean defaults,
            boolean kwDefaults) {
        int defaultsCount = (defaults ? 1 : 0) + (kwDefaults ? 1 : 0);
        ScopeState saved = pushScope(entry, qualName);
        Symtable.Entry functionEntry = scope.takeFunctionEntry(name, node);
        Symtable.Entry annotationEntry = scope.takeFunctionAnnotationEntry(node, functionEntry);
        String functionQualName = qualifiedName(name, true);
        String annotationQualName = qualifiedName("__annotate__");
        Annotation annotate =
                annotationEntry == null
                        ? null
                        : annotationCode(
                                node,
                                annotationEntry,
                                annotationQualName,
                                firstLine,
                                arguments,
                                returns,
                                null);
        NativeCode functionCode =
                functionCode(
                        node,
                        functionEntry,
                        name,
                        functionQualName,
                        firstLine,
                        arguments,
                        null,
                        seq(node.field("body")));

        builder.at(node);
        if (!scope.freeVars.isEmpty()) {
            builder.emit(Opcodes.COPY_FREE_VARS, scope.freeVars.size());
        }
        for (String cell : scope.cellVars) {
            builder.emit(Opcodes.MAKE_CELL, scope.slot(cell));
        }
        builder.emit(Opcodes.RESUME, 0);
        emitTypeParams(seq(node.field("type_params")), firstLine);
        if (defaultsCount == 2) {
            builder.emit(Opcodes.LOAD_FAST, scope.slot(".defaults"));
            builder.emit(Opcodes.LOAD_FAST, scope.slot(".kwdefaults"));
        } else if (defaultsCount == 1) {
            builder.emit(Opcodes.LOAD_FAST, scope.slot(".defaults"));
        }
        if (annotate != null) {
            emitAnnotationObject(node, annotate);
        }
        List<String> functionFree = closureFreeVars(functionCode);
        if (!functionFree.isEmpty()) {
            emitClosureTuple(node, functionFree);
        }
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(functionCode));
        builder.emit(Opcodes.MAKE_FUNCTION);
        if (!functionFree.isEmpty()) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_CLOSURE);
        }
        if (annotate != null) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_ANNOTATE);
        }
        if (kwDefaults) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_KWDEFAULTS);
        }
        if (defaults) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_DEFAULTS);
        }
        builder.emit(Opcodes.SWAP, 2);
        builder.emit(Opcodes.CALL_INTRINSIC_2, INTRINSIC_SET_FUNCTION_TYPE_PARAMS);
        builder.at(node);
        builder.emit(Opcodes.RETURN_VALUE);

        NativeCode code =
                buildAuxCode(
                        node,
                        "<generic parameters of " + name + ">",
                        qualName,
                        firstLine,
                        defaultsCount);
        popScope(saved);
        return code;
    }

    private void genericClassDef(Ast node, String name, List<Object> decorators) {
        Symtable.Entry entry = scope.takeTypeParamsEntry(name, node);
        String qualName = qualifiedName("<generic parameters of " + name + ">");
        int firstLine = firstLine(node);
        NativeCode code = genericClassParamsCode(node, entry, name, qualName, firstLine);
        List<String> freeVars = closureFreeVars(code);

        builder.at(node);
        emitClosureTuple(node, freeVars);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(code));
        builder.emit(Opcodes.MAKE_FUNCTION);
        if (!freeVars.isEmpty()) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_CLOSURE);
        }
        builder.emit(Opcodes.PUSH_NULL);
        builder.emit(Opcodes.CALL, 0);
        for (int i = 0; i < decorators.size(); i++) {
            builder.at(ast(decorators.get(decorators.size() - 1 - i)));
            builder.emit(Opcodes.CALL, 0);
        }
        storeName(node, name);
    }

    private NativeCode genericClassParamsCode(
            Ast node, Symtable.Entry entry, String name, String qualName, int firstLine) {
        ScopeState saved = pushScope(entry, qualName);
        // The scope holding a generic class's type parameters carries the class's own name as its
        // private object, which is what `codegen_enter_scope(..., s->v.ClassDef.name, ...)` passes
        // in the reference; that is why `class C[__T]` mangles `__T` to `_C__T`.
        String outerPrivate = privateName;
        String outerBinding = typeParamBinding;
        privateName = name;
        Symtable.Entry classEntry = scope.takeClassEntry(name, node);
        String classQualName = qualifiedName(name, true);
        NativeCode classCode =
                classCode(node, classEntry, name, classQualName, firstLine, seq(node.field("body")));
        List<String> classFree = closureFreeVars(classCode);
        // The generic-parameters function is a function scope in the reference, entered with no
        // private object: a lambda written in a bound or a base does not mangle with the class name.
        // The parameter bindings still mangle (`typeParamBinding`), and `mangleForLoad` keeps that
        // spelling only for names this scope really binds.
        privateName = null;
        typeParamBinding = name;

        builder.at(node);
        if (!scope.freeVars.isEmpty()) {
            builder.emit(Opcodes.COPY_FREE_VARS, scope.freeVars.size());
        }
        for (String cell : scope.cellVars) {
            builder.emit(Opcodes.MAKE_CELL, scope.slot(cell));
        }
        builder.emit(Opcodes.RESUME, 0);
        emitTypeParams(seq(node.field("type_params")), firstLine);
        if (scope.scopeOf(".type_params") == Symtable.CELL) {
            builder.emit(Opcodes.STORE_DEREF, scope.slot(".type_params"));
        } else {
            builder.emit(Opcodes.STORE_FAST, scope.slot(".type_params"));
        }

        builder.emit(Opcodes.LOAD_BUILD_CLASS);
        builder.emit(Opcodes.PUSH_NULL);
        emitClosureTuple(node, classFree);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(classCode));
        builder.emit(Opcodes.MAKE_FUNCTION);
        if (!classFree.isEmpty()) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_CLOSURE);
        }
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(name)));
        if (scope.scopeOf(".type_params") == Symtable.CELL) {
            builder.emit(Opcodes.LOAD_DEREF, scope.slot(".type_params"));
        } else {
            builder.emit(Opcodes.LOAD_FAST, scope.slot(".type_params"));
        }
        builder.emit(Opcodes.CALL_INTRINSIC_1, INTRINSIC_SUBSCRIPT_GENERIC);
        builder.emit(Opcodes.STORE_FAST, scope.slot(".generic_base"));

        List<Object> bases = seq(node.field("bases"));
        List<Object> keywords = seq(node.field("keywords"));
        checkKeywordNames(keywords);
        boolean expands = false;
        for (Object base : bases) {
            if ("Starred".equals(ast(base).kind())) {
                expands = true;
            }
        }
        for (Object keyword : keywords) {
            if (ast(keyword).field("arg") == null) {
                expands = true;
            }
        }
        if (!expands) {
            for (Object base : bases) {
                expression(ast(base));
            }
            builder.emit(Opcodes.LOAD_FAST, scope.slot(".generic_base"));
            int positional = 2 + bases.size() + 1;
            if (keywords.isEmpty()) {
                builder.at(node);
                builder.emit(Opcodes.CALL, positional);
            } else {
                List<String> names = new ArrayList<>();
                for (Object keyword : keywords) {
                    Ast value = ast(keyword);
                    expression(ast(value.field("value")));
                    names.add(str(value.field("arg")));
                }
                builder.at(node);
                builder.emit(Opcodes.LOAD_CONST, builder.addConst(keywordNames(keywords)));
                builder.emit(Opcodes.CALL_KW, positional + names.size());
            }
        } else {
            builder.at(node);
            builder.emit(Opcodes.BUILD_LIST, 2);
            for (Object base : bases) {
                Ast value = ast(base);
                if ("Starred".equals(value.kind())) {
                    expression(ast(value.field("value")));
                    builder.at(node);
                    builder.emit(Opcodes.LIST_EXTEND, 1);
                } else {
                    expression(value);
                    builder.at(node);
                    builder.emit(Opcodes.LIST_APPEND, 1);
                }
            }
            builder.emit(Opcodes.LOAD_FAST, scope.slot(".generic_base"));
            builder.emit(Opcodes.LIST_APPEND, 1);
            builder.at(node);
            builder.emit(Opcodes.CALL_INTRINSIC_1, INTRINSIC_LIST_TO_TUPLE);
            int fixed = 0;
            for (Object keyword : keywords) {
                if (ast(keyword).field("arg") != null) {
                    fixed++;
                }
            }
            if (fixed > 0 || !keywords.isEmpty()) {
                for (Object keyword : keywords) {
                    Ast value = ast(keyword);
                    if (value.field("arg") != null) {
                        builder.emit(
                                Opcodes.LOAD_CONST,
                                builder.addConst(PyStr.of(str(value.field("arg")))));
                        expression(ast(value.field("value")));
                    }
                }
                builder.at(node);
                builder.emit(Opcodes.BUILD_MAP, fixed);
                for (Object keyword : keywords) {
                    Ast value = ast(keyword);
                    if (value.field("arg") == null) {
                        expression(ast(value.field("value")));
                        builder.at(node);
                        builder.emit(Opcodes.DICT_MERGE, 1);
                    }
                }
            } else {
                builder.emit(Opcodes.PUSH_NULL);
            }
            builder.at(node);
            builder.emit(Opcodes.CALL_FUNCTION_EX, keywords.isEmpty() ? 0 : 1);
        }
        builder.at(node);
        builder.emit(Opcodes.RETURN_VALUE);

        NativeCode code =
                buildAuxCode(node, "<generic parameters of " + name + ">", qualName, firstLine, 0);
        privateName = outerPrivate;
        typeParamBinding = outerBinding;
        popScope(saved);
        return code;
    }

    private NativeCode classCode(
            Ast node,
            Symtable.Entry entry,
            String name,
            String qualName,
            int firstLine,
            List<Object> body) {
        NativeCode memo = codeByEntry.get(entry);
        if (memo != null) {
            return memo;
        }
        Scope parent = scope;
        CodeBuilder outer = builder;
        Deque<Loop> outerLoops = loops;
        List<Cleanup> outerCleanups = new ArrayList<>(cleanups);
        int outerBase = stackBase;
        int outerExprDepth = exprDepth;
        boolean outerExceptStar = inExceptStar;
        Map<Ast, Integer> outerAnnotationIndex = annotationIndex;
        Set<Ast> outerConditionalAnnotations = conditionalAnnotations;
        String outerPrivate = privateName;
        privateName = name;
        Scope inner = new Scope(parent, entry, qualName, body);
        scope = inner;
        builder = inner.builder;
        loops = new ArrayDeque<>();
        cleanups.clear();
        stackBase = 0;
        exprDepth = 0;
        inExceptStar = false;
        annotationIndex = new IdentityHashMap<>();
        conditionalAnnotations = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Ast> annotations = futureAnnotations ? List.of() : scanAnnotations(body);

        boolean docstringStatement = docString(body) != null;
        String docstring = docstringStatement && optimize < 2 ? docString(body) : null;
        builder.atLine(firstLine);
        if (!inner.freeVars.isEmpty()) {
            builder.emit(Opcodes.COPY_FREE_VARS, inner.freeVars.size());
        }
        for (String cell : inner.cellVars) {
            builder.emit(Opcodes.MAKE_CELL, inner.slot(cell));
        }
        builder.atLine(firstLine);
        builder.emit(Opcodes.RESUME, 0);
        builder.emit(Opcodes.LOAD_NAME, builder.addName("__name__"));
        builder.emit(Opcodes.STORE_NAME, builder.addName("__module__"));
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(qualName)));
        builder.emit(Opcodes.STORE_NAME, builder.addName("__qualname__"));
        // A class body that declares `__firstlineno__` nonlocal (or otherwise makes it a free
        // variable) keeps its own binding: the compiler's implicit line number is not written, so
        // `vars(C)` has no `__firstlineno__` and `inspect.getsource(C)` refuses the class.
        if (!inner.freeVars.contains("__firstlineno__")) {
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyInt.of(firstLine)));
            builder.emit(Opcodes.STORE_NAME, builder.addName("__firstlineno__"));
        }
        if (inner.freeVars.contains(".type_params")) {
            builder.emit(Opcodes.LOAD_LOCALS);
            builder.emit(Opcodes.LOAD_FROM_DICT_OR_DEREF, inner.slot(".type_params"));
            builder.emit(Opcodes.STORE_NAME, builder.addName("__type_params__"));
        }
        boolean hasClassdict = inner.cellVars.contains("__classdict__");
        if (hasClassdict) {
            builder.emit(Opcodes.LOAD_LOCALS);
            builder.emit(Opcodes.STORE_DEREF, inner.slot("__classdict__"));
        }
        if (inner.cellVars.contains("__conditional_annotations__")) {
            builder.emit(Opcodes.BUILD_SET, 0);
            builder.emit(Opcodes.STORE_DEREF, inner.slot("__conditional_annotations__"));
        }
        if (futureAnnotations && entry.annotationsUsed) {
            builder.emit(Opcodes.SETUP_ANNOTATIONS);
        }
        int start = docstringStatement ? 1 : 0;
        if (docstring != null) {
            // The docstring store carries the docstring's own line, not the `class` line.
            builder.at(ast(body.get(0)));
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(cleanDoc(docstring))));
            builder.emit(Opcodes.STORE_NAME, builder.addName("__doc__"));
        }
        boolean outerDead = deadCode;
        deadCode = false;
        // Without an annotation pass to run afterwards the body can take the tail treatment, which
        // is what makes the reference's per-branch copy of the class epilogue appear: every branch
        // that can fall off the end carries its own metadata and return on its own last line.
        statements(body, start, annotations.isEmpty());
        deadCode = outerDead;
        // Everything the class body adds after its statements — the static-attribute list, the
        // classdict cell, and the return — lands on the last statement's line, as the reference
        // compiles it. The `def` line would report a line the class body never reached.
        int classBodyLine = builder.line();
        if (classBodyLine < 0) {
            classBodyLine = firstLine;
        }

        builder.at(node);
        if (!annotations.isEmpty()) {
            Annotation annotate =
                    annotationCode(
                            node,
                            entry.annotationBlock,
                            qualName + ".__annotate__",
                            firstLine,
                            null,
                            null,
                            annotations);
            emitAnnotationObject(node, annotate);
            builder.at(node);
            builder.emit(Opcodes.STORE_NAME, builder.addName("__annotate_func__"));
        }
        boolean hasClassCell = inner.cellVars.contains("__class__");
        builder.atLine(classBodyLine);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(staticAttributesTuple(inner)));
        builder.emit(Opcodes.STORE_NAME, builder.addName("__static_attributes__"));
        if (hasClassdict) {
            builder.atLine(classBodyLine);
            builder.emit(Opcodes.LOAD_FAST, inner.slot("__classdict__"));
            builder.emit(Opcodes.STORE_NAME, builder.addName("__classdictcell__"));
        }
        builder.atLine(classBodyLine);
        if (hasClassCell) {
            // The class body returns its own __class__ cell so __build_class__ can fill it.
            builder.emit(Opcodes.LOAD_FAST, inner.slot("__class__"));
            builder.emit(Opcodes.COPY, 1);
            builder.emit(Opcodes.STORE_NAME, builder.addName("__classcell__"));
            builder.emit(Opcodes.RETURN_VALUE);
        } else {
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
            builder.emit(Opcodes.RETURN_VALUE);
        }
        NativeCode code =
                builder.build(
                        fileName,
                        name,
                        qualName,
                        firstLine,
                        0,
                        0,
                        0,
                        codeFlags(0),
                        inner.varNames,
                        inner.cellVars,
                        inner.freeVars);
        privateName = outerPrivate;
        scope = parent;
        builder = outer;
        loops = outerLoops;
        cleanups.clear();
        cleanups.addAll(outerCleanups);
        stackBase = outerBase;
        exprDepth = outerExprDepth;
        inExceptStar = outerExceptStar;
        annotationIndex = outerAnnotationIndex;
        conditionalAnnotations = outerConditionalAnnotations;
        codeByEntry.put(entry, code);
        return code;
    }

    /** An annotate function together with the free variables its closure must capture. */
    private record Annotation(NativeCode code, List<String> freeVars) {}

    /**
     * Collects the simple annotated assignments of a module or class body, in source order.
     *
     * <p>Order decides the index a statement writes into {@code __conditional_annotations__}, so
     * the walk follows CPython's statement order: branches, loop bodies, handler bodies and match
     * cases all count, while nested functions and classes belong to their own annotation scope.
     */
    private List<Ast> scanAnnotations(List<Object> body) {
        List<Ast> found = new ArrayList<>();
        scanAnnotations(body, false, found);
        return found;
    }

    private void scanAnnotations(List<Object> body, boolean conditional, List<Ast> found) {
        for (Object statement : body) {
            Ast node = ast(statement);
            switch (node.kind()) {
                case "AnnAssign" -> {
                    Object simpleField = node.field("simple");
                    boolean simple =
                            simpleField instanceof Integer i
                                    ? i != 0
                                    : Boolean.TRUE.equals(simpleField);
                    Ast target = ast(node.field("target"));
                    if (simple && target.kind().equals("Name")) {
                        annotationIndex.put(node, found.size());
                        if (conditional) {
                            conditionalAnnotations.add(node);
                        }
                        found.add(node);
                    }
                }
                case "If" -> {
                    scanAnnotations(seq(node.field("body")), true, found);
                    scanAnnotations(seq(node.field("orelse")), true, found);
                }
                case "While" -> {
                    scanAnnotations(seq(node.field("body")), true, found);
                    scanAnnotations(seq(node.field("orelse")), true, found);
                }
                case "For" -> {
                    scanAnnotations(seq(node.field("body")), true, found);
                    scanAnnotations(seq(node.field("orelse")), true, found);
                }
                case "With" -> scanAnnotations(seq(node.field("body")), true, found);
                case "Match" -> {
                    for (Object rawCase : seq(node.field("cases"))) {
                        scanAnnotations(seq(ast(rawCase).field("body")), true, found);
                    }
                }
                case "Try", "TryStar" -> {
                    scanAnnotations(seq(node.field("body")), true, found);
                    for (Object rawHandler : seq(node.field("handlers"))) {
                        scanAnnotations(seq(ast(rawHandler).field("body")), true, found);
                    }
                    scanAnnotations(seq(node.field("orelse")), true, found);
                    scanAnnotations(seq(node.field("finalbody")), true, found);
                }
                default -> {
                    // Nested functions/classes have annotation scopes of their own.
                }
            }
        }
    }

    /**
     * Builds an {@code __annotate__} code object.
     *
     * <p>{@code arguments} selects the two shapes CPython emits: a function's signature annotations
     * become a literal map, while a module's or class body's annotated assignments guard each entry
     * on {@code __conditional_annotations__} so that a statement skipped at runtime leaves no
     * annotation behind.
     */
    private Annotation annotationCode(
            Ast node,
            Symtable.Entry annotationEntry,
            String qualName,
            int firstLine,
            Ast arguments,
            Ast returns,
            List<Ast> annAssigns) {
        Annotation memo = annotationByEntry.get(annotationEntry);
        if (memo != null) {
            return memo;
        }
        Scope parent = scope;
        CodeBuilder outer = builder;
        Deque<Loop> outerLoops = loops;
        List<Cleanup> outerCleanups = new ArrayList<>(cleanups);
        int outerBase = stackBase;
        int outerExprDepth = exprDepth;
        boolean outerExceptStar = inExceptStar;
        Map<Ast, Integer> outerAnnotationIndex = annotationIndex;
        Set<Ast> outerConditionalAnnotations = conditionalAnnotations;

        Scope inner = new Scope(parent, annotationEntry, qualName, null);
        scope = inner;
        builder = inner.builder;
        loops = new ArrayDeque<>();
        cleanups.clear();
        stackBase = 0;
        exprDepth = 0;
        inExceptStar = false;
        annotationIndex = new IdentityHashMap<>();
        conditionalAnnotations = Collections.newSetFromMap(new IdentityHashMap<>());

        builder.at(node);
        if (!inner.freeVars.isEmpty()) {
            builder.emit(Opcodes.COPY_FREE_VARS, inner.freeVars.size());
        }
        for (String cell : inner.cellVars) {
            builder.emit(Opcodes.MAKE_CELL, inner.slot(cell));
        }
        builder.emit(Opcodes.RESUME, 0);

        // if format > 2: raise NotImplementedError
        CodeBuilder.Label supported = builder.newLabel();
        builder.emit(Opcodes.LOAD_FAST, inner.slot("format"));
        builder.emit(Opcodes.LOAD_SMALL_INT, 2);
        builder.emit(Opcodes.COMPARE_OP, CompareOp.GT.ordinal() << 5);
        builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, supported);
        builder.emit(Opcodes.LOAD_COMMON_CONSTANT, 1);
        builder.emit(Opcodes.RAISE_VARARGS, 1);
        builder.mark(supported);

        if (arguments != null) {
            List<String> keys = new ArrayList<>();
            List<Ast> values = new ArrayList<>();
            collectSignatureAnnotations(arguments, returns, keys, values);
            for (int i = 0; i < keys.size(); i++) {
                builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(keys.get(i))));
                if (futureAnnotations) {
                    builder.emit(Opcodes.LOAD_CONST, builder.addConst(
                            PyStr.of(AnnotationText.text(values.get(i)))));
                } else {
                    annotationExpression(values.get(i));
                }
            }
            builder.emit(Opcodes.BUILD_MAP, keys.size());
        } else {
            builder.emit(Opcodes.BUILD_MAP, 0);
            for (int i = 0; i < annAssigns.size(); i++) {
                Ast annotated = annAssigns.get(i);
                Ast target = ast(annotated.field("target"));
                // A module marks every simple annotated assignment when it runs, so its annotate
                // function asks about each entry. A class only records the assignments that sit in
                // a branch or loop, and only those need the membership test.
                boolean guarded =
                        parent.module || (parent.classBody
                                && outerConditionalAnnotations.contains(annotated));
                CodeBuilder.Label skipped = guarded ? builder.newLabel() : null;
                builder.at(annotated);
                if (guarded) {
                    builder.emit(Opcodes.LOAD_SMALL_INT, i);
                    if (inner.canSeeClassScope) {
                        builder.emit(
                                Opcodes.LOAD_DEREF,
                                inner.slot("__conditional_annotations__"));
                    } else {
                        builder.emit(
                                Opcodes.LOAD_GLOBAL,
                                builder.addName("__conditional_annotations__") << 1);
                    }
                    builder.emit(Opcodes.CONTAINS_OP, 0);
                    builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, skipped);
                    builder.at(annotated);
                }
                annotationExpression(ast(annotated.field("annotation")));
                builder.emit(Opcodes.COPY, 2);
                builder.emit(
                        Opcodes.LOAD_CONST,
                        builder.addConst(PyStr.of(mangle(str(target.field("id"))))));
                builder.emit(Opcodes.STORE_SUBSCR);
                if (guarded) {
                    builder.mark(skipped);
                }
            }
        }
        builder.emit(Opcodes.RETURN_VALUE);

        int flags = CO_OPTIMIZED | CO_NEWLOCALS;
        if (annotationEntry.nested) {
            flags |= CO_NESTED;
        }
        NativeCode code =
                inner.builder.build(
                        fileName,
                        "__annotate__",
                        qualName,
                        firstLine,
                        1,
                        1,
                        0,
                        codeFlags(flags),
                        inner.varNames,
                        inner.cellVars,
                        inner.freeVars);
        List<String> freeVars = List.copyOf(inner.freeVars);

        scope = parent;
        builder = outer;
        loops = outerLoops;
        cleanups.clear();
        cleanups.addAll(outerCleanups);
        stackBase = outerBase;
        exprDepth = outerExprDepth;
        inExceptStar = outerExceptStar;
        annotationIndex = outerAnnotationIndex;
        conditionalAnnotations = outerConditionalAnnotations;
        Annotation result = new Annotation(code, freeVars);
        annotationByEntry.put(annotationEntry, result);
        return result;
    }

    private void collectSignatureAnnotations(
            Ast arguments, Ast returns, List<String> keys, List<Ast> values) {
        for (Object argument : seq(arguments.field("posonlyargs"))) {
            addSignatureAnnotation(ast(argument), keys, values);
        }
        for (Object argument : seq(arguments.field("args"))) {
            addSignatureAnnotation(ast(argument), keys, values);
        }
        if (arguments.field("vararg") != null) {
            addSignatureAnnotation(ast(arguments.field("vararg")), keys, values);
        }
        for (Object argument : seq(arguments.field("kwonlyargs"))) {
            addSignatureAnnotation(ast(argument), keys, values);
        }
        if (arguments.field("kwarg") != null) {
            addSignatureAnnotation(ast(arguments.field("kwarg")), keys, values);
        }
        if (returns != null) {
            keys.add("return");
            values.add(returns);
        }
    }

    private void addSignatureAnnotation(Ast argument, List<String> keys, List<Ast> values) {
        if (argument.field("annotation") == null) {
            return;
        }
        keys.add(mangle(str(argument.field("arg"))));
        values.add(ast(argument.field("annotation")));
    }

    /**
     * An annotation's value, where {@code *Ts} is allowed.
     *
     * <p>{@code def f(*args: *Ts)} is the one place the grammar leaves a {@code Starred} node for an
     * expression to compile, and CPython's {@code codegen_argannotation} answers it by visiting the
     * starred value and then unpacking exactly one item out of it — which is how a bare
     * {@code TypeVarTuple} becomes {@code Unpack[Ts]}, and why {@code *a} with a two-item tuple raises
     * {@code ValueError: too many values to unpack}. Everywhere else a {@code Starred} is still refused
     * by {@link #expression}.
     */
    private void annotationExpression(Ast node) {
        if ("Starred".equals(node.kind())) {
            expression(ast(node.field("value")));
            builder.at(node);
            builder.emit(Opcodes.UNPACK_SEQUENCE, 1);
            return;
        }
        expression(node);
    }

    /** Emits the annotate function object, closing over the free variables it needs. */
    private void emitAnnotationObject(Ast node, Annotation annotate) {
        int slot = emitAnnotationObjectStart(node, annotate);
        emitAnnotationObjectEnd(annotate);
        builder.setArg(slot, builder.addConst(annotate.code));
    }

    /** Pushes the closure tuple, if any, and the placeholder load of the code object. */
    private int emitAnnotationObjectStart(Ast node, Annotation annotate) {
        builder.at(node);
        if (!annotate.freeVars.isEmpty()) {
            for (String free : annotate.freeVars) {
                builder.emit(Opcodes.LOAD_FAST, scope.slot(free));
            }
            builder.emit(Opcodes.BUILD_TUPLE, annotate.freeVars.size());
        }
        return builder.emitConstPlaceholder();
    }

    /** {@code MAKE_FUNCTION}, plus the closure attribute when the annotate function has free vars. */
    private void emitAnnotationObjectEnd(Annotation annotate) {
        builder.emit(Opcodes.MAKE_FUNCTION);
        if (!annotate.freeVars.isEmpty()) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_CLOSURE);
        }
    }

    private NativeCode functionCode(
            Ast node,
            Symtable.Entry entry,
            String name,
            String qualName,
            int firstLine,
            Ast arguments,
            Ast expressionBody,
            List<Object> body) {
        NativeCode memo = codeByEntry.get(entry);
        if (memo != null) {
            return memo;
        }
        List<Object> posonly = seq(arguments.field("posonlyargs"));
        List<Object> positional = seq(arguments.field("args"));
        List<Object> kwonly = seq(arguments.field("kwonlyargs"));
        int argCount = posonly.size() + positional.size();
        int posOnlyCount = posonly.size();
        int kwOnlyCount = kwonly.size();

        Scope parent = scope;
        CodeBuilder outer = builder;
        Deque<Loop> outerLoops = loops;
        List<Cleanup> outerCleanups = new ArrayList<>(cleanups);
        int outerBase = stackBase;
        int outerExprDepth = exprDepth;
        boolean outerExceptStar = inExceptStar;
        int outerBlockDepth = blockDepth;
        Map<Ast, Integer> outerAnnotationIndex = annotationIndex;
        Set<Ast> outerConditionalAnnotations = conditionalAnnotations;
        Scope inner = new Scope(parent, entry, qualName, body);
        scope = inner;
        builder = inner.builder;
        loops = new ArrayDeque<>();
        cleanups.clear();
        stackBase = 0;
        exprDepth = 0;
        inExceptStar = false;
        // A function body starts a fresh static block stack; a generator or coroutine also carries
        // the reference's StopIteration wrapper block for its whole body.
        blockDepth = 0;
        // Local variable annotations never reach __annotations__, so function bodies carry no
        // annotation indices of their own.
        annotationIndex = new IdentityHashMap<>();
        conditionalAnnotations = Collections.newSetFromMap(new IdentityHashMap<>());

        boolean docstringStatement = expressionBody == null && docString(body) != null;
        String docstring = docstringStatement && optimize < 2 ? docString(body) : null;
        if (docstring != null) {
            builder.addConst(PyStr.of(cleanDoc(docstring)));
        }
        int flags = CO_OPTIMIZED | CO_NEWLOCALS;
        if (entry.varargs) {
            flags |= CO_VARARGS;
        }
        if (entry.varkeywords) {
            flags |= CO_VARKEYWORDS;
        }
        if (!parent.module && !parent.classBody) {
            flags |= CO_NESTED;
        }
        boolean generator = entry.generator;
        boolean coroutine = entry.coroutine;
        if (coroutine && generator) {
            flags |= CO_ASYNC_GENERATOR;
        } else if (coroutine) {
            flags |= CO_COROUTINE;
        } else if (generator) {
            flags |= CO_GENERATOR;
        }
        boolean parkedBody = generator || coroutine;
        if (parkedBody) {
            blockDepth = 1;
        }
        if (docstring != null) {
            flags |= CO_HAS_DOCSTRING;
        }
        builder.atLine(firstLine);
        if (!inner.freeVars.isEmpty()) {
            builder.emit(Opcodes.COPY_FREE_VARS, inner.freeVars.size());
        }
        for (String cell : inner.cellVars) {
            builder.emit(Opcodes.MAKE_CELL, inner.slot(cell));
        }
        if (parkedBody) {
            // A generator or coroutine hands a parked frame back before its body runs: the first
            // instruction builds the frame, and the POP_TOP consumes the None the call was making,
            // exactly as CPython 3.14 lays the prologue out.
            builder.emit(Opcodes.RETURN_GENERATOR);
            builder.emit(Opcodes.POP_TOP);
        }
        CodeBuilder.Handler guard = null;
        CodeBuilder.Label guardCleanup = null;
        if (parkedBody) {
            // The whole body is guarded by the StopIteration wrapper, including the implicit
            // `return None`, so a StopIteration raised in the body becomes a RuntimeError.
            guardCleanup = builder.newLabel();
            guard = builder.startHandler(guardCleanup, 0, true);
        }
        builder.atLine(firstLine);
        builder.emit(Opcodes.RESUME, 0);
        if (expressionBody != null) {
            expression(expressionBody);
            builder.at(node);
            builder.emit(Opcodes.RETURN_VALUE);
        } else {
            boolean outerDead = deadCode;
            deadCode = false;
            // The body is in tail position: its last statement, if compound, places the implicit
            // `return None` on each path itself; otherwise it lands here on the last statement's line.
            statements(body, docstringStatement ? 1 : 0, true);
            deadCode = outerDead;
        }
        if (guard != null) {
            builder.endHandler(guard);
            // The wrapper's cleanup is not a source line of its own; giving it one would report a
            // line the body never reached when the guard fires.
            builder.atLine(-1);
            builder.mark(guardCleanup);
            builder.emit(Opcodes.CALL_INTRINSIC_1, INTRINSIC_STOPITERATION_ERROR);
            builder.emit(Opcodes.RERAISE, 1);
        }
        NativeCode code =
                builder.build(
                        fileName,
                        name,
                        qualName,
                        firstLine,
                        argCount,
                        posOnlyCount,
                        kwOnlyCount,
                        codeFlags(flags),
                        inner.varNames,
                        inner.cellVars,
                        inner.freeVars);
        scope = parent;
        builder = outer;
        loops = outerLoops;
        cleanups.clear();
        cleanups.addAll(outerCleanups);
        stackBase = outerBase;
        exprDepth = outerExprDepth;
        inExceptStar = outerExceptStar;
        blockDepth = outerBlockDepth;
        annotationIndex = outerAnnotationIndex;
        conditionalAnnotations = outerConditionalAnnotations;
        codeByEntry.put(entry, code);
        return code;
    }

    private void emitFunctionValue(
            Ast node,
            Ast arguments,
            NativeCode code,
            List<String> freeVars,
            Annotation annotate) {
        List<Object> kwonly = seq(arguments.field("kwonlyargs"));
        List<Object> defaults = seq(arguments.field("defaults"));
        List<Object> kwDefaults = seq(arguments.field("kw_defaults"));
        boolean hasDefaults = !defaults.isEmpty();
        boolean hasKwDefaults = false;
        for (Object value : kwDefaults) {
            if (value != null) {
                hasKwDefaults = true;
                break;
            }
        }
        boolean hasClosure = !freeVars.isEmpty();

        builder.at(node);
        int base = exprDepth;
        if (hasDefaults) {
            for (int i = 0; i < defaults.size(); i++) {
                exprDepth = base + i;
                expression(ast(defaults.get(i)));
            }
            builder.emit(Opcodes.BUILD_TUPLE, defaults.size());
        }
        if (hasKwDefaults) {
            builder.emit(Opcodes.BUILD_MAP, 0);
            int mapDepth = base + (hasDefaults ? 1 : 0) + 1;
            for (int i = 0; i < kwDefaults.size(); i++) {
                Object value = kwDefaults.get(i);
                if (value == null) {
                    continue;
                }
                String parameter = mangle(str(ast(kwonly.get(i)).field("arg")));
                builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(parameter)));
                exprDepth = mapDepth + 1;
                expression(ast(value));
                builder.at(node);
                builder.emit(Opcodes.MAP_ADD, 1);
            }
        }
        int attrDepth = base + (hasDefaults ? 1 : 0) + (hasKwDefaults ? 1 : 0);
        exprDepth = attrDepth;
        if (annotate != null) {
            emitAnnotationObject(node, annotate);
        }
        if (hasClosure) {
            for (String free : freeVars) {
                builder.emit(Opcodes.LOAD_FAST, scope.slot(free));
            }
            builder.emit(Opcodes.BUILD_TUPLE, freeVars.size());
        }
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(code));
        builder.emit(Opcodes.MAKE_FUNCTION);
        // The attributes were pushed defaults, kwdefaults, annotate, closure, so the closure is on
        // top and has to be consumed first; the reference's SET_FUNCTION_ATTRIBUTE order is closure,
        // annotations, annotate, kwdefaults, defaults.
        if (hasClosure) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_CLOSURE);
        }
        if (annotate != null) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_ANNOTATE);
        }
        if (hasKwDefaults) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_KWDEFAULTS);
        }
        if (hasDefaults) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_DEFAULTS);
        }
    }

    private String qualifiedName(String name) {
        return qualifiedName(name, false);
    }

    /**
     * The qualified name a new code object records, following {@code compiler_set_qualname}.
     *
     * <p>When {@code definition} is set the rule also asks whether the enclosing scope declares the
     * name {@code global}: such a definition binds a module-level name, so its qualified name is
     * just {@code name} instead of {@code outer.<locals>.name}. Only {@code def} and {@code class}
     * take that branch; annotations, lambdas, comprehensions, type parameters and type aliases do
     * not, matching the reference compiler's scope-type test.
     */
    private String qualifiedName(String name, boolean definition) {
        // `<generic parameters of f>` is an implementation detail: everything defined inside it
        // keeps the qualified name it would have had in the enclosing scope.
        Scope outer = scope;
        while (outer.typeParamsScope && outer.parent != null) {
            outer = outer.parent;
        }
        if (outer.module) {
            return name;
        }
        if (definition) {
            int symbol = outer.entry.symbols.getOrDefault(Symtable.mangle(privateName, name), 0);
            if (((symbol >> 12) & 0xF) == Symtable.GLOBAL_EXPLICIT) {
                return name;
            }
        }
        if (outer.classBody) {
            return outer.qualName + "." + name;
        }
        return outer.qualName + ".<locals>." + name;
    }

    private static int firstLine(Ast node) {
        List<Object> decorators = seq(node.field("decorator_list"));
        Ast first = decorators.isEmpty() ? node : ast(decorators.get(0));
        return first.lineno() < 0 ? 1 : first.lineno();
    }

    /**
     * The free variables a finished code object actually carries, in its own slot order.
     *
     * <p>A closure tuple has to be built in the child's order: the symbol table's insertion order is
     * not that order, because the cell and free storage is numbered from sorted names.
     */
    private static List<String> closureFreeVars(NativeCode code) {
        List<String> names = new ArrayList<>();
        for (PyObject name : code.freeVars().getArray()) {
            names.add(((PyStr) name).getValue());
        }
        return names;
    }

    // ------------------------------------------------------------------
    // Targets and names
    // ------------------------------------------------------------------

    private void storeTarget(Ast target) {
        switch (target.kind()) {
            case "Name" -> storeName(target, str(target.field("id")));
            case "Attribute" -> {
                recordStaticAttribute(target);
                expression(ast(target.field("value")));
                builder.at(target);
                builder.emit(Opcodes.STORE_ATTR, builder.addName(mangle(str(target.field("attr")))));
            }
            case "Subscript" -> {
                expression(ast(target.field("value")));
                subscriptKey(ast(target.field("slice")));
                builder.at(target);
                builder.emit(Opcodes.STORE_SUBSCR);
            }
            case "Tuple", "List" -> unpack(target, seq(target.field("elts")));
            // `codegen_expr`'s `Starred_kind`/`Store`: only a list or tuple unpack may hold a
            // starred target; `for *x in ...` and `{x for *x in ...}` stop here.
            case "Starred" -> throw syntaxError(
                    target, "starred assignment target must be in a list or tuple");
            default -> throw refuse(target, "assignment to " + target.kind());
        }
    }

    private void unpack(Ast node, List<Object> elements) {
        int star = -1;
        for (int i = 0; i < elements.size(); i++) {
            if ("Starred".equals(ast(elements.get(i)).kind())) {
                if (star >= 0) {
                    throw syntaxError(node, "multiple starred expressions in assignment");
                }
                star = i;
            }
        }
        builder.at(node);
        if (star < 0) {
            builder.emit(Opcodes.UNPACK_SEQUENCE, elements.size());
        } else {
            int before = star;
            int after = elements.size() - star - 1;
            // `UNPACK_EX` packs both counts into one oparg byte; the reference rejects the shapes
            // whose counts would not fit before emitting it.
            if (before >= (1 << 8) || after >= (Integer.MAX_VALUE >> 8)) {
                throw syntaxError(node, "too many expressions in star-unpacking assignment");
            }
            builder.emit(Opcodes.UNPACK_EX, before | (after << 8));
        }
        for (Object element : elements) {
            Ast item = ast(element);
            storeTarget("Starred".equals(item.kind()) ? ast(item.field("value")) : item);
        }
    }

    /**
     * {@code _Py_Mangle} as the compiler uses it: every name and attribute spelled in a class body
     * is rewritten for the innermost enclosing class before it reaches the symbol table or the
     * code's name table. The symbol table has already done the same to its own keys, which is what
     * makes the lookup agree.
     */
    private String mangle(String name) {
        return privateName == null ? name : Symtable.mangle(privateName, name);
    }

    /**
     * The spelling a load in a generic scope uses.
     *
     * <p>Inside a class, a name with two leading underscores is mangled with the class's name. That is
     * also how {@code class C[__T, __U: __T]} reaches its sibling parameter's cell: the symbol table
     * recorded {@code _C__T} there. But a name the generic scope does not bind is not the class's
     * business — {@code class C[T: __X]} reads the module's {@code __X}, not {@code _C__X}, and the
     * reference leaves it alone too. So the mangled spelling is kept only when the scope really has
     * that symbol.
     */
    private String mangleForLoad(String name) {
        if (typeParamBinding == null) {
            return mangle(name);
        }
        String mangled = Symtable.mangle(typeParamBinding, name);
        if (mangled.equals(name)) {
            return name;
        }
        int where = scope.scopeOf(mangled);
        return where == Symtable.LOCAL || where == Symtable.CELL || where == Symtable.FREE
                ? mangled
                : name;
    }

    private boolean fastHidden(String name) {
        return inlinedComp > 0 && fastHidden.contains(name);
    }

    private void loadFastName(String name) {
        if (scope.isCell(name)) {
            builder.emit(Opcodes.LOAD_DEREF, scope.slot(name));
        } else {
            builder.emit(Opcodes.LOAD_FAST, scope.slot(name));
        }
    }

    private void loadName(Ast node, String name) {
        name = mangleForLoad(name);
        builder.at(node);
        int where = scope.effectiveScopeOf(name);
        if (scope.classBody && inlinedComp > 0) {
            // A class namespace is not visible inside an inlined comprehension: only the
            // comprehension's own targets and genuine free variables stay in the frame.
            if (fastHidden(name) && where != Symtable.FREE) {
                loadFastName(name);
            } else if (scope.isClassFree(name) || where == Symtable.CELL
                    || where == Symtable.FREE) {
                builder.emit(Opcodes.LOAD_DEREF, scope.slot(name));
            } else {
                builder.emit(Opcodes.LOAD_GLOBAL, builder.addName(name) << 1);
            }
            return;
        }
        if (scope.annotationScope || scope.typeParamValueScope || scope.typeParamsScope) {
            if (fastHidden(name)) {
                loadFastName(name);
                return;
            }
            if (inlinedComp > 0) {
                if (where == Symtable.CELL || where == Symtable.FREE) {
                    builder.emit(Opcodes.LOAD_DEREF, scope.slot(name));
                } else {
                    builder.emit(Opcodes.LOAD_GLOBAL, builder.addName(name) << 1);
                }
                return;
            }
            if (scope.canSeeClassScope && scope.slots.containsKey("__classdict__")) {
                // Annotations attached to a class body prefer the class namespace and fall back
                // to globals, exactly like a LOAD_FROM_DICT_OR_GLOBALS lookup.
                switch (where) {
                    case Symtable.LOCAL -> builder.emit(Opcodes.LOAD_FAST, scope.slot(name));
                    case Symtable.CELL -> builder.emit(Opcodes.LOAD_DEREF, scope.slot(name));
                    case Symtable.FREE -> {
                        builder.emit(Opcodes.LOAD_DEREF, scope.slot("__classdict__"));
                        builder.emit(Opcodes.LOAD_FROM_DICT_OR_DEREF, scope.derefSlot(name));
                    }
                    case Symtable.GLOBAL_EXPLICIT ->
                            builder.emit(Opcodes.LOAD_GLOBAL, builder.addName(name) << 1);
                    default -> {
                        builder.emit(Opcodes.LOAD_DEREF, scope.slot("__classdict__"));
                        builder.emit(Opcodes.LOAD_FROM_DICT_OR_GLOBALS, builder.addName(name));
                    }
                }
                return;
            }
        }
        if (scope.module || scope.classBody) {
            if (fastHidden(name)) {
                loadFastName(name);
            } else if (where == Symtable.CELL) {
                builder.emit(Opcodes.LOAD_DEREF, scope.derefSlot(name));
            } else if (scope.classBody && where == Symtable.FREE) {
                builder.emit(Opcodes.LOAD_LOCALS);
                builder.emit(Opcodes.LOAD_FROM_DICT_OR_DEREF, scope.derefSlot(name));
            } else if (where == Symtable.GLOBAL_EXPLICIT) {
                // A name a nested scope declared `global` is the module's global even here, so the
                // module body must not look it up in `locals` (`LOAD_NAME`).
                builder.emit(Opcodes.LOAD_GLOBAL, builder.addName(name) << 1);
            } else {
                builder.emit(Opcodes.LOAD_NAME, builder.addName(name));
            }
            return;
        }
        if (fastHidden(name) && where != Symtable.FREE) {
            // Inside an inlined comprehension the loop's target shadows the same name's ordinary
            // binding here, including a global one. A free variable keeps its cell: the slot holds
            // the box, so `LOAD_FAST` would hand out the cell itself.
            loadFastName(name);
            return;
        }
        switch (where) {
            case Symtable.LOCAL -> builder.emit(Opcodes.LOAD_FAST, scope.slot(name));
            case Symtable.CELL -> builder.emit(Opcodes.LOAD_DEREF, scope.slot(name));
            case Symtable.FREE -> builder.emit(Opcodes.LOAD_DEREF, scope.derefSlot(name));
            default -> builder.emit(Opcodes.LOAD_GLOBAL, builder.addName(name) << 1);
        }
    }

    private void storeName(Ast node, String name) {
        name = mangle(name);
        builder.at(node);
        int where = scope.effectiveScopeOf(name);
        if (fastHidden(name)) {
            if (scope.isCell(name)) {
                builder.emit(Opcodes.STORE_DEREF, scope.slot(name));
            } else {
                builder.emit(Opcodes.STORE_FAST, scope.slot(name));
            }
            return;
        }
        if (scope.module) {
            if (where == Symtable.CELL) {
                builder.emit(Opcodes.STORE_DEREF, scope.slot(name));
            } else if (where == Symtable.GLOBAL_EXPLICIT) {
                builder.emit(Opcodes.STORE_GLOBAL, builder.addName(name));
            } else {
                builder.emit(Opcodes.STORE_NAME, builder.addName(name));
            }
            return;
        }
        if (scope.classBody) {
            if (where == Symtable.CELL) {
                // A body that writes a name it also hands to its methods (`nonlocal __class__;
                // __class__ = 42`) writes through the free slot — the enclosing function's cell —
                // while the class's own cell stays empty for the methods and `__classcell__`.
                builder.emit(Opcodes.STORE_DEREF, scope.derefSlot(name));
            } else if (where == Symtable.FREE) {
                // `nonlocal x` in a class body writes the enclosing function's cell, not the class
                // dictionary, so the assignment must not go through `STORE_NAME`.
                builder.emit(Opcodes.STORE_DEREF, scope.derefSlot(name));
            } else if (where == Symtable.GLOBAL_EXPLICIT) {
                builder.emit(Opcodes.STORE_GLOBAL, builder.addName(name));
            } else {
                builder.emit(Opcodes.STORE_NAME, builder.addName(name));
            }
            return;
        }
        switch (where) {
            case Symtable.LOCAL -> builder.emit(Opcodes.STORE_FAST, scope.slot(name));
            case Symtable.CELL, Symtable.FREE ->
                    builder.emit(Opcodes.STORE_DEREF, scope.slot(name));
            default -> builder.emit(Opcodes.STORE_GLOBAL, builder.addName(name));
        }
    }

    private void deleteName(Ast node, String name) {
        name = mangle(name);
        builder.at(node);
        int where = scope.effectiveScopeOf(name);
        if (scope.module) {
            if (where == Symtable.CELL) {
                builder.emit(Opcodes.DELETE_DEREF, scope.slot(name));
            } else if (where == Symtable.GLOBAL_EXPLICIT) {
                builder.emit(Opcodes.DELETE_GLOBAL, builder.addName(name));
            } else {
                builder.emit(Opcodes.DELETE_NAME, builder.addName(name));
            }
            return;
        }
        if (scope.classBody) {
            if (where == Symtable.CELL || where == Symtable.FREE) {
                builder.emit(Opcodes.DELETE_DEREF, scope.derefSlot(name));
            } else if (where == Symtable.GLOBAL_EXPLICIT) {
                builder.emit(Opcodes.DELETE_GLOBAL, builder.addName(name));
            } else {
                builder.emit(Opcodes.DELETE_NAME, builder.addName(name));
            }
            return;
        }
        switch (where) {
            case Symtable.LOCAL -> builder.emit(Opcodes.DELETE_FAST, scope.slot(name));
            case Symtable.CELL, Symtable.FREE ->
                    builder.emit(Opcodes.DELETE_DEREF, scope.slot(name));
            default -> builder.emit(Opcodes.DELETE_GLOBAL, builder.addName(name));
        }
    }

    // ------------------------------------------------------------------
    // Expressions
    // ------------------------------------------------------------------

    /**
     * Compiles one expression, which leaves exactly one value on the stack.
     *
     * <p>The depth the node was compiled at is restored afterwards: a value an inner expression left
     * behind is accounted for by {@code stackBase}, or by the node that pushed the surrounding ones,
     * and never by this one.
     */
    private void expression(Ast node) {
        int saved = exprDepth;
        try {
            emitExpression(node);
        } finally {
            exprDepth = saved;
        }
    }

    private void emitExpression(Ast node) {
        switch (node.kind()) {
            case "Constant" -> constant(node);
            case "Name" -> loadName(node, str(node.field("id")));
            case "BinOp" -> {
                int base = exprDepth;
                expression(ast(node.field("left")));
                exprDepth = base + 1;
                expression(ast(node.field("right")));
                exprDepth = base;
                builder.at(node);
                builder.emit(Opcodes.BINARY_OP, binaryArgument(ast(node.field("op")), false));
            }
            case "UnaryOp" -> unary(node);
            case "BoolOp" -> boolOp(node);
            case "Compare" -> compare(node);
            case "IfExp" -> ifExpression(node);
            case "NamedExpr" -> {
                Ast target = ast(node.field("target"));
                if (!"Name".equals(target.kind())) {
                    throw refuse(target, "assignment expression to " + target.kind());
                }
                expression(ast(node.field("value")));
                builder.at(node);
                builder.emit(Opcodes.COPY, 1);
                storeName(target, str(target.field("id")));
            }
            case "Call" -> call(node);
            case "Lambda" -> lambdaDef(node);
            case "ListComp", "SetComp", "DictComp" -> comprehension(node);
            case "GeneratorExp" -> generatorExpression(node);
            case "Yield" -> {
                if (!inFunctionLikeScope()) {
                    throw syntaxError(node, "'yield' outside function");
                }
                Ast value = ast(node.field("value"));
                if (value == null) {
                    builder.at(node);
                    builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
                } else {
                    expression(value);
                }
                builder.at(node);
                if (inAsyncGenerator()) {
                    builder.emit(Opcodes.CALL_INTRINSIC_1, INTRINSIC_ASYNC_GEN_WRAP);
                }
                builder.emit(Opcodes.YIELD_VALUE, 0);
                builder.emit(Opcodes.RESUME, 5);
            }
            case "YieldFrom" -> {
                if (!inFunctionLikeScope()) {
                    throw syntaxError(node, "'yield from' outside function");
                }
                if (scope.entry.coroutine) {
                    throw syntaxError(node, "'yield from' inside async function");
                }
                yieldFrom(node);
            }
            case "Await" -> awaitExpression(node);
            case "TemplateStr" -> templateStr(node);
            case "JoinedStr" -> joinedStr(node);
            case "FormattedValue" -> formattedValue(node);
            case "Attribute" -> {
                if (superAttribute(node, false)) {
                    return;
                }
                expression(ast(node.field("value")));
                builder.at(node);
                builder.emit(Opcodes.LOAD_ATTR, builder.addName(mangle(str(node.field("attr")))) << 1);
            }
            case "Subscript" -> {
                int base = exprDepth;
                Ast value = ast(node.field("value"));
                Ast slice = ast(node.field("slice"));
                checkSubscripter(value);
                if (!"Slice".equals(slice.kind())) {
                    checkIndex(value, slice);
                }
                expression(value);
                exprDepth = base + 1;
                subscriptKey(slice);
                exprDepth = base;
                builder.at(node);
                builder.emit(Opcodes.BINARY_OP, BinaryOp.SUBSCR_ARG);
            }
            case "List", "Tuple", "Set", "Dict" -> display(node);
            case "Starred" -> throw syntaxError(
                    node, "can't use starred expression here");
            default -> throw refuse(node, node.kind() + " expressions");
        }
    }

    private void constant(Ast node) {
        PyObject constant = constantValue(node.field("value"));
        builder.at(node);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(constant));
    }

    /** One constant value; tuple and frozenset constants nest, so recursion goes through here. */
    private static PyObject constantValue(Object value) {
        if (value == null) {
            return PyNone.INSTANCE;
        } else if (value instanceof Boolean bool) {
            return PyBool.of(bool);
        } else if (value instanceof BigInteger integer) {
            return PyInt.of(integer);
        } else if (value instanceof Double floating) {
            return PyFloat.of(floating);
        } else if (value instanceof String text) {
            return PyStr.of(text);
        } else if (value instanceof byte[] bytes) {
            return PyBytes.of(bytes);
        } else if (value instanceof Ast.Complex complex) {
            return PyComplex.of(complex.real(), complex.imag());
        } else if (value instanceof Ast.TupleConstant tuple) {
            return PyTuple.of(constants(tuple.items()));
        } else if (value instanceof Ast.FrozenSetConstant set) {
            return PyFrozenSet.of(constants(set.items()));
        } else if (value == Ast.ELLIPSIS) {
            return PyEllipsis.INSTANCE;
        }
        throw new IllegalStateException("unsupported constant " + value);
    }

    private static PyObject[] constants(List<Object> items) {
        PyObject[] out = new PyObject[items.size()];
        for (int i = 0; i < items.size(); i++) {
            out[i] = constantValue(items.get(i));
        }
        return out;
    }

    private void lambdaDef(Ast node) {
        Ast arguments = ast(node.field("args"));
        Symtable.Entry entry = scope.takeFunctionEntry("lambda", node);
        String qualName = qualifiedName("<lambda>");
        int firstLine = node.lineno() < 0 ? 1 : node.lineno();
        NativeCode code =
                functionCode(
                        node,
                        entry,
                        "<lambda>",
                        qualName,
                        firstLine,
                        arguments,
                        ast(node.field("body")),
                        List.of());
        emitFunctionValue(node, arguments, code, closureFreeVars(code), null);
    }

    /** Compiles a list/set/dict comprehension, inlined where the symbol table inlined it. */
    private void comprehension(Ast node) {
        String scopeName =
                switch (node.kind()) {
                    case "ListComp" -> "listcomp";
                    case "SetComp" -> "setcomp";
                    default -> "dictcomp";
                };
        Symtable.Entry entry = scope.findFunctionEntry(scopeName, node);
        if (entry != null) {
            // CPython inlines a comprehension only when the block holding it cannot see a class
            // namespace; in an annotation scope nested in a class the comprehension keeps its own
            // function, and the symbol table left that entry a child of this block.
            int base = exprDepth;
            NativeCode code = comprehensionCode(node, entry, scopeName);
            emitFunctionValue(node, implicitArguments(), code, closureFreeVars(code), null);
            List<Object> generators = seq(node.field("generators"));
            exprDepth = base + 1;
            expression(ast(ast(generators.get(0)).field("iter")));
            exprDepth = base;
            builder.at(node);
            builder.emit(
                    isAsync(ast(generators.get(0))) ? Opcodes.GET_AITER : Opcodes.GET_ITER);
            builder.emit(Opcodes.CALL, 0);
            return;
        }
        List<Object> generators = seq(node.field("generators"));
        int savedBase = stackBase;
        Ast first = ast(generators.get(0));
        expression(ast(first.field("iter")));
        // The iterator instruction carries the iterable expression's span, which is where a traceback
        // of a failing `__iter__`/`__next__` points, not the whole comprehension.
        builder.at(ast(first.field("iter")));
        builder.emit(isAsync(first) ? Opcodes.GET_AITER : Opcodes.GET_ITER);

        List<String> targetNames = new ArrayList<>();
        for (Object generator : generators) {
            collectTargetNames(ast(ast(generator).field("target")), targetNames);
        }
        // Only a name with a fast slot in the enclosing scope is saved and restored around the
        // inlined loop; a target that is global or nonlocal has nothing to hide (CPython's
        // comprehension codegen asks the same question of the outer scope's symbol table).
        List<String> targets = new ArrayList<>();
        for (String target : targetNames) {
            if (scope.slotOrNone(target) >= 0) {
                targets.add(target);
            }
        }
        for (String target : targets) {
            builder.emit(Opcodes.LOAD_FAST_AND_CLEAR, scope.slot(target));
            if (scope.isCell(target)) {
                builder.emit(Opcodes.MAKE_CELL, scope.slot(target));
            }
        }
        builder.emit(Opcodes.SWAP, targets.size() + 1);
        switch (node.kind()) {
            case "ListComp" -> builder.emit(Opcodes.BUILD_LIST, 0);
            case "SetComp" -> builder.emit(Opcodes.BUILD_SET, 0);
            default -> builder.emit(Opcodes.BUILD_MAP, 0);
        }
        builder.emit(Opcodes.SWAP, 2);

        Set<String> saved = fastHidden;
        Set<String> hidden = new HashSet<>(saved);
        hidden.addAll(targetNames);
        fastHidden = hidden;
        int outerBase = stackBase + exprDepth;
        int savedDepth = targets.size() + 1;
        int entryDepth = outerBase + savedDepth;
        int savedExprDepth = exprDepth;
        exprDepth = 0;
        inlinedComp++;
        pushBlock(node);
        stackBase = entryDepth;
        // The accumulator sits above the saved names and just below this level's iterators, so the
        // depth the append opcodes name is the number of iterators still on the stack plus the
        // element itself. Counting the saved names there instead is right only while there are as
        // many targets as iterators: `{x for x, y in pairs}` saves two names for one iterator, and
        // the extra name has already been swapped below the accumulator.
        comprehensionLoop(node, generators, 0, generators.size() + 1, entryDepth);
        inlinedComp--;
        popBlock();
        fastHidden = saved;

        stackBase = savedBase;
        builder.emit(Opcodes.SWAP, targets.size() + 1);
        for (int i = targets.size() - 1; i >= 0; i--) {
            // CPython's STORE_FAST_MAYBE_NULL is a pseudo opcode that assembles to STORE_FAST;
            // storing the null handed back by LOAD_FAST_AND_CLEAR is what clears the slot again.
            builder.emit(Opcodes.STORE_FAST, scope.slot(targets.get(i)));
        }
        // The values the enclosing expression had already pushed belong to its own accounting, which
        // exprDepth carries; stackBase is the statement's, and the comprehension gives it back
        // unchanged. Restoration never moves the target slots themselves, so the stores above are
        // unaffected.
        stackBase = savedBase;
        exprDepth = savedExprDepth;
    }

    /**
     * Compiles a comprehension the symbol table did not inline into its own function, the way
     * CPython's {@code compiler_comprehension} does.
     *
     * <p>The first iterator arrives as the implicit {@code .0} argument; the accumulating list, set
     * or dict is built here and returned, so the body is the same loop the inlined form emits, with
     * no saved target names underneath it.
     */
    private NativeCode comprehensionCode(Ast node, Symtable.Entry entry, String scopeName) {
        List<Object> generators = seq(node.field("generators"));
        String name = "<" + scopeName + ">";
        Scope parent = scope;
        CodeBuilder outer = builder;
        Deque<Loop> outerLoops = loops;
        List<Cleanup> outerCleanups = new ArrayList<>(cleanups);
        int outerBase = stackBase;
        int outerExprDepth = exprDepth;
        boolean outerExceptStar = inExceptStar;
        int outerBlockDepth = blockDepth;
        Scope inner = new Scope(parent, entry, qualifiedName(name), null);
        scope = inner;
        builder = inner.builder;
        loops = new ArrayDeque<>();
        cleanups.clear();
        stackBase = 0;
        exprDepth = 0;
        inExceptStar = false;
        blockDepth = 0;

        int flags = CO_OPTIMIZED | CO_NEWLOCALS;
        if (!parent.module && !parent.classBody) {
            flags |= CO_NESTED;
        }
        builder.at(node);
        if (!inner.freeVars.isEmpty()) {
            builder.emit(Opcodes.COPY_FREE_VARS, inner.freeVars.size());
        }
        for (String cell : inner.cellVars) {
            builder.emit(Opcodes.MAKE_CELL, inner.slot(cell));
        }
        builder.emit(Opcodes.RESUME, 0);
        switch (node.kind()) {
            case "ListComp" -> builder.emit(Opcodes.BUILD_LIST, 0);
            case "SetComp" -> builder.emit(Opcodes.BUILD_SET, 0);
            default -> builder.emit(Opcodes.BUILD_MAP, 0);
        }
        builder.emit(Opcodes.LOAD_FAST, inner.slot(".0"));
        comprehensionLoop(node, generators, 0, generators.size() + 1, 0);
        builder.at(node);
        builder.emit(Opcodes.RETURN_VALUE);

        NativeCode code =
                builder.build(
                        fileName,
                        name,
                        inner.qualName,
                        node.lineno() < 0 ? 1 : node.lineno(),
                        1,
                        0,
                        0,
                        codeFlags(flags),
                        inner.varNames,
                        inner.cellVars,
                        inner.freeVars);
        scope = parent;
        builder = outer;
        loops = outerLoops;
        cleanups.clear();
        cleanups.addAll(outerCleanups);
        stackBase = outerBase;
        exprDepth = outerExprDepth;
        inExceptStar = outerExceptStar;
        blockDepth = outerBlockDepth;
        return code;
    }

    /** An {@code arguments} node with no parameters, for calls whose one argument is implicit. */
    private static Ast implicitArguments() {
        return Ast.node(
                "arguments",
                "posonlyargs",
                List.of(),
                "args",
                List.of(),
                "vararg",
                null,
                "kwonlyargs",
                List.of(),
                "kw_defaults",
                List.of(),
                "kwarg",
                null,
                "defaults",
                List.of());
    }

    /**
     * One nesting level of an inlined comprehension. {@code entryDepth} is the number of values on
     * the stack below this level's iterator; absolute depths matter because the exception table of
     * an {@code async for} level is recorded in frame-stack terms. {@code appendDepth} is what the
     * innermost level names for its {@code LIST_APPEND}/{@code SET_ADD}/{@code MAP_ADD}.
     */
    private void comprehensionLoop(Ast node, List<Object> generators, int index, int appendDepth,
            int entryDepth) {
        Ast generator = ast(generators.get(index));
        Ast iterable = ast(generator.field("iter"));
        CodeBuilder.Label loop = builder.newLabel();
        CodeBuilder.Label exhausted = builder.newLabel();
        CodeBuilder.Label next = builder.newLabel();
        // FOR_ITER's position is the iterable expression; a raise from `next()` is reported there.
        builder.at(iterable);
        builder.mark(loop);
        AsyncLoop asyncLoop = null;
        if (isAsync(generator)) {
            asyncLoop = emitAsyncLoopHead(generator, exhausted, entryDepth);
        } else {
            builder.emitJump(Opcodes.FOR_ITER, exhausted);
        }
        storeTarget(ast(generator.field("target")));
        stackBase = entryDepth + 1;
        for (Object condition : seq(generator.field("ifs"))) {
            expression(ast(condition));
            builder.at(generator);
            builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, next);
        }
        if (index + 1 < generators.size()) {
            Ast inner = ast(generators.get(index + 1));
            expression(ast(inner.field("iter")));
            builder.at(ast(inner.field("iter")));
            builder.emit(isAsync(inner) ? Opcodes.GET_AITER : Opcodes.GET_ITER);
            comprehensionLoop(node, generators, index + 1, appendDepth, entryDepth + 1);
        } else {
            switch (node.kind()) {
                case "ListComp" -> {
                    expression(ast(node.field("elt")));
                    builder.at(node);
                    builder.emit(Opcodes.LIST_APPEND, appendDepth);
                }
                case "SetComp" -> {
                    expression(ast(node.field("elt")));
                    builder.at(node);
                    builder.emit(Opcodes.SET_ADD, appendDepth);
                }
                default -> {
                    int base = exprDepth;
                    expression(ast(node.field("key")));
                    // The key is still on the stack while the value is compiled; a value that is
                    // itself an inlined comprehension reads that pending depth to place its own
                    // iterator, so the one slot has to be counted here.
                    exprDepth = base + 1;
                    expression(ast(node.field("value")));
                    exprDepth = base;
                    builder.at(node);
                    builder.emit(Opcodes.MAP_ADD, appendDepth);
                }
            }
        }
        builder.mark(next);
        builder.emitJump(Opcodes.JUMP_BACKWARD, loop);
        if (isAsync(generator)) {
            emitAsyncLoopTail(exhausted, asyncLoop);
        } else {
            builder.mark(exhausted);
            builder.emit(Opcodes.END_FOR);
            builder.emit(Opcodes.POP_ITER);
        }
        stackBase = entryDepth;
    }

    private boolean inAsyncGenerator() {
        return scope.entry != null && scope.entry.coroutine && scope.entry.generator;
    }

    private static boolean isAsync(Ast generator) {
        Object value = generator.field("is_async");
        return value instanceof Number number && number.intValue() != 0;
    }

    private record AsyncLoop(CodeBuilder.Label endSend, CodeBuilder.Label cleanup) {}

    /**
     * The head of an inlined {@code async for}: {@code GET_ANEXT}, the {@code SEND} loop and its
     * exception handlers. The iterator itself is already on the stack; {@code base} counts the
     * values below it.
     */
    private AsyncLoop emitAsyncLoopHead(Ast site,
            CodeBuilder.Label exhausted, int base) {
        builder.at(site);
        CodeBuilder.Label send = builder.newLabel();
        CodeBuilder.Label endSend = builder.newLabel();
        CodeBuilder.Label cleanup = builder.newLabel();
        CodeBuilder.Handler iterHandler = builder.startHandler(exhausted, base + 1, false);
        builder.emit(Opcodes.GET_ANEXT);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        builder.mark(send);
        builder.emitJump(Opcodes.SEND, endSend);
        builder.endHandler(iterHandler);
        CodeBuilder.Handler throwHandler = builder.startHandler(cleanup, base + 3, false);
        builder.emit(Opcodes.YIELD_VALUE, 1);
        builder.endHandler(throwHandler);
        CodeBuilder.Handler resumeHandler = builder.startHandler(exhausted, base + 1, false);
        builder.emit(Opcodes.RESUME, 3);
        // A resume comes back to the SEND that parked, not to the GET_ANEXT: the value the step
        // handed back is what that SEND forwards into the awaitable it is still driving, and
        // asking `__anext__` again would start a second step of the same iteration.
        builder.emitJump(Opcodes.JUMP_BACKWARD_NO_INTERRUPT, send);
        builder.endHandler(resumeHandler);
        builder.mark(endSend);
        builder.emit(Opcodes.END_SEND);
        return new AsyncLoop(endSend, cleanup);
    }

    private void emitAsyncLoopTail(CodeBuilder.Label exhausted, AsyncLoop asyncLoop) {
        builder.mark(asyncLoop.cleanup());
        builder.emit(Opcodes.CLEANUP_THROW);
        builder.emitJump(Opcodes.JUMP_BACKWARD_NO_INTERRUPT, asyncLoop.endSend());
        builder.mark(exhausted);
        builder.emit(Opcodes.END_ASYNC_FOR);
    }

    /** Compiles a generator expression as its own generator scope, like CPython. */
    private void generatorExpression(Ast node) {
        List<Object> generators = seq(node.field("generators"));
        int base = exprDepth;
        Symtable.Entry entry = scope.takeFunctionEntry("genexpr", node);
        String qualName = qualifiedName("<genexpr>");
        NativeCode code = genexprCode(node, entry, qualName);
        emitFunctionValue(node, Ast.node("arguments", "posonlyargs", List.of(),
                "args", List.of(), "vararg", null, "kwonlyargs", List.of(),
                "kw_defaults", List.of(), "kwarg", null, "defaults", List.of()), code,
                closureFreeVars(code), null);
        exprDepth = base + 1;
        expression(ast(ast(generators.get(0)).field("iter")));
        exprDepth = base;
        builder.at(ast(ast(generators.get(0)).field("iter")));
        builder.emit(isAsync(ast(generators.get(0))) ? Opcodes.GET_AITER : Opcodes.GET_ITER);
        builder.emit(Opcodes.CALL, 0);
    }

    private NativeCode genexprCode(Ast node, Symtable.Entry entry, String qualName) {
        List<Object> generators = seq(node.field("generators"));
        Scope parent = scope;
        CodeBuilder outer = builder;
        Deque<Loop> outerLoops = loops;
        List<Cleanup> outerCleanups = new ArrayList<>(cleanups);
        int outerBase = stackBase;
        int outerExprDepth = exprDepth;
        boolean outerExceptStar = inExceptStar;
        Scope inner = new Scope(parent, entry, qualName, null);
        scope = inner;
        builder = inner.builder;
        loops = new ArrayDeque<>();
        cleanups.clear();
        stackBase = 0;
        exprDepth = 0;
        inExceptStar = false;

        int flags = CO_OPTIMIZED | CO_NEWLOCALS;
        if (entry.coroutine) {
            flags |= CO_ASYNC_GENERATOR;
        } else {
            flags |= CO_GENERATOR;
        }
        if (!parent.module && !parent.classBody) {
            flags |= CO_NESTED;
        }
        builder.at(node);
        if (!inner.freeVars.isEmpty()) {
            builder.emit(Opcodes.COPY_FREE_VARS, inner.freeVars.size());
        }
        for (String cell : inner.cellVars) {
            builder.emit(Opcodes.MAKE_CELL, inner.slot(cell));
        }
        builder.emit(Opcodes.RETURN_GENERATOR);
        builder.emit(Opcodes.POP_TOP);
        CodeBuilder.Label guardCleanup = builder.newLabel();
        CodeBuilder.Handler guard = builder.startHandler(guardCleanup, 0, true);
        builder.emit(Opcodes.RESUME, 0);

        // The outermost iterator arrives as the implicit `.0` argument; every nested generator
        // builds its own iterator here.
        builder.emit(Opcodes.LOAD_FAST, inner.slot(".0"));
        genexprLoop(node, generators, 0, 0);
        builder.at(node);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        builder.emit(Opcodes.RETURN_VALUE);

        builder.endHandler(guard);
        builder.mark(guardCleanup);
        builder.emit(Opcodes.CALL_INTRINSIC_1, INTRINSIC_STOPITERATION_ERROR);
        builder.emit(Opcodes.RERAISE, 1);

        NativeCode code =
                builder.build(
                        fileName,
                        "<genexpr>",
                        qualName,
                        node.lineno() < 0 ? 1 : node.lineno(),
                        1,
                        0,
                        0,
                        codeFlags(flags),
                        inner.varNames,
                        inner.cellVars,
                        inner.freeVars);
        scope = parent;
        builder = outer;
        loops = outerLoops;
        cleanups.clear();
        cleanups.addAll(outerCleanups);
        stackBase = outerBase;
        exprDepth = outerExprDepth;
        inExceptStar = outerExceptStar;
        return code;
    }

    private void genexprLoop(Ast node, List<Object> generators, int index, int entryDepth) {
        Ast generator = ast(generators.get(index));
        Ast iterable = ast(generator.field("iter"));
        CodeBuilder.Label loop = builder.newLabel();
        CodeBuilder.Label exhausted = builder.newLabel();
        CodeBuilder.Label next = builder.newLabel();
        // FOR_ITER's position is the iterable expression; a raise from `next()` is reported there.
        builder.at(iterable);
        builder.mark(loop);
        AsyncLoop asyncLoop = null;
        if (isAsync(generator)) {
            asyncLoop = emitAsyncLoopHead(generator, exhausted, entryDepth);
        } else {
            builder.emitJump(Opcodes.FOR_ITER, exhausted);
        }
        storeTarget(ast(generator.field("target")));
        stackBase = entryDepth + 1;
        for (Object condition : seq(generator.field("ifs"))) {
            expression(ast(condition));
            builder.at(generator);
            builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, next);
        }
        if (index + 1 < generators.size()) {
            Ast inner = ast(generators.get(index + 1));
            expression(ast(inner.field("iter")));
            builder.at(ast(inner.field("iter")));
            builder.emit(isAsync(inner) ? Opcodes.GET_AITER : Opcodes.GET_ITER);
            genexprLoop(node, generators, index + 1, entryDepth + 1);
        } else {
            expression(ast(node.field("elt")));
            builder.at(node);
            if (inAsyncGenerator()) {
                builder.emit(Opcodes.CALL_INTRINSIC_1, INTRINSIC_ASYNC_GEN_WRAP);
            }
            builder.emit(Opcodes.YIELD_VALUE, 0);
            builder.emit(Opcodes.RESUME, 5);
            builder.emit(Opcodes.POP_TOP);
        }
        builder.mark(next);
        builder.emitJump(Opcodes.JUMP_BACKWARD, loop);
        if (isAsync(generator)) {
            emitAsyncLoopTail(exhausted, asyncLoop);
        } else {
            builder.mark(exhausted);
            builder.emit(Opcodes.END_FOR);
            builder.emit(Opcodes.POP_ITER);
        }
        stackBase = entryDepth;
    }

    /** {@code await expr}: wrap the operand in an awaitable and drive it with {@code SEND}. */
    private void awaitExpression(Ast node) {
        expression(ast(node.field("value")));
        builder.at(node);
        builder.emit(Opcodes.GET_AWAITABLE, 0);
        // The awaitable is on the stack, and the loop pushes the None `SEND` starts with above it.
        emitAwaitLoop(node, stackBase + exprDepth + 2);
    }

    /** {@code yield from expr}: drive a sub-iterator and forward everything it yields. */
    private void yieldFrom(Ast node) {
        expression(ast(node.field("value")));
        builder.at(node);
        builder.emit(Opcodes.GET_YIELD_FROM_ITER);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        CodeBuilder.Label send = builder.newLabel();
        CodeBuilder.Label exhausted = builder.newLabel();
        CodeBuilder.Label cleanup = builder.newLabel();
        CodeBuilder.Label after = builder.newLabel();
        builder.mark(send);
        builder.emitJump(Opcodes.SEND, exhausted);
        CodeBuilder.Handler handler =
                builder.startHandler(cleanup, stackBase + 2, false);
        builder.emit(Opcodes.YIELD_VALUE, 1);
        builder.emit(Opcodes.RESUME, 2);
        builder.endHandler(handler);
        builder.emitJump(Opcodes.JUMP_BACKWARD_NO_INTERRUPT, send);
        builder.mark(exhausted);
        builder.emit(Opcodes.END_SEND);
        builder.emitJump(Opcodes.JUMP_FORWARD, after);
        builder.mark(cleanup);
        builder.emit(Opcodes.CLEANUP_THROW);
        builder.emitJump(Opcodes.JUMP_BACKWARD_NO_INTERRUPT, exhausted);
        builder.mark(after);
    }

    private static void collectTargetNames(Ast target, List<String> names) {
        switch (target.kind()) {
            case "Name" -> names.add(str(target.field("id")));
            case "Tuple", "List" -> {
                for (Object element : seq(target.field("elts"))) {
                    collectTargetNames(ast(element), names);
                }
            }
            case "Starred" -> collectTargetNames(ast(target.field("value")), names);
            // A comprehension target may be any assignment target; an attribute or subscript target
            // binds no fast local, so there is no name to save and restore around the loop.
            case "Attribute", "Subscript" -> { }
            default -> throw new IllegalStateException(
                    "unsupported comprehension target " + target.kind());
        }
    }
    private void joinedStr(Ast node) {
        List<Object> values = seq(node.field("values"));
        if (values.isEmpty()) {
            builder.at(node);
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of("")));
            return;
        }
        int base = exprDepth;
        for (int i = 0; i < values.size(); i++) {
            exprDepth = base + i;
            Ast part = ast(values.get(i));
            if ("Constant".equals(part.kind())) {
                constant(part);
            } else {
                formattedValue(part);
            }
        }
        exprDepth = base;
        if (values.size() > 1) {
            builder.at(node);
            builder.emit(Opcodes.BUILD_STRING, values.size());
        }
    }

    /**
     * Compiles a PEP 750 t-string: the literal texts become one constant tuple with exactly one more
     * entry than there are interpolations (an empty string stands in wherever nothing precedes an
     * interpolation or the literal ends on one), which {@code BUILD_TEMPLATE} pairs up with the
     * tuple of {@code Interpolation} values pushed after it.
     */
    private void templateStr(Ast node) {
        List<Object> values = seq(node.field("values"));
        List<PyObject> strings = new ArrayList<>();
        List<Ast> interpolations = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        for (Object value : values) {
            Ast part = ast(value);
            if ("Constant".equals(part.kind())) {
                text.append((String) part.field("value"));
            } else {
                strings.add(PyStr.of(text.toString()));
                text.setLength(0);
                interpolations.add(part);
            }
        }
        strings.add(PyStr.of(text.toString()));
        builder.at(node);
        builder.emit(Opcodes.LOAD_CONST,
                builder.addConst(PyTuple.of(strings.toArray(new PyObject[0]))));
        int base = exprDepth;
        for (int i = 0; i < interpolations.size(); i++) {
            exprDepth = base + 1 + i;
            compileInterpolation(interpolations.get(i));
        }
        exprDepth = base;
        builder.at(node);
        if (interpolations.isEmpty()) {
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyTuple.of()));
        } else {
            builder.emit(Opcodes.BUILD_TUPLE, interpolations.size());
        }
        builder.emit(Opcodes.BUILD_TEMPLATE);
    }

    /**
     * Compiles one {@code Interpolation}: the value, then the source text of the expression, then
     * the format specification when there is one. The argument matches CPython's
     * {@code codegen_interpolation}, which starts at 2 and adds {@code conversion << 2} and the low
     * bit for a specification; the runtime reads the conversion from the high bits and ignores bit
     * 1, so the encoding is the reference's even when there is no conversion.
     */
    private void compileInterpolation(Ast node) {
        int base = exprDepth;
        expression(ast(node.field("value")));
        Object conversion = node.field("conversion");
        int character = conversion instanceof Number number ? number.intValue() : -1;
        builder.at(node);
        builder.emit(Opcodes.LOAD_CONST,
                builder.addConst(PyStr.of(str(node.field("str")))));
        int argument = 2;
        if (character >= 0) {
            argument |= conversionArgument(character) << 2;
        }
        Ast specification = ast(node.field("format_spec"));
        if (specification != null) {
            // `codegen_interpolation` visits the specification as an expression. It is a
            // `JoinedStr` in a parsed f-string but a bare `Constant` in the tree `%`-formatting
            // folds to, and only the expression dispatch compiles both.
            exprDepth = base + 2;
            expression(specification);
            builder.at(node);
            argument |= 1;
        }
        exprDepth = base;
        builder.emit(Opcodes.BUILD_INTERPOLATION, argument);
    }

    private void formattedValue(Ast node) {
        int base = exprDepth;
        expression(ast(node.field("value")));
        Object conversion = node.field("conversion");
        int character = conversion instanceof Number number ? number.intValue() : -1;
        builder.at(node);
        if (character >= 0) {
            builder.emit(Opcodes.CONVERT_VALUE, conversionArgument(character));
        }
        Ast specification = ast(node.field("format_spec"));
        if (specification == null) {
            builder.emit(Opcodes.FORMAT_SIMPLE);
        } else {
            // `codegen_formatted_value` visits the specification as an expression; see
            // `compileInterpolation` for why a bare `Constant` must reach that dispatch too.
            exprDepth = base + 1;
            expression(specification);
            exprDepth = base;
            builder.at(node);
            builder.emit(Opcodes.FORMAT_WITH_SPEC);
        }
    }

    private static int conversionArgument(int conversion) {
        return switch (conversion) {
            case 's' -> 1;
            case 'r' -> 2;
            case 'a' -> 3;
            default -> throw new IllegalStateException(
                    "unsupported f-string conversion " + conversion);
        };
    }

    private void unary(Ast node) {
        Ast operand = ast(node.field("operand"));
        String kind = str(ast(node.field("op")).kind());
        if (operand.kind().equals("Constant")) {
            // `fold_unaryop`: a numeric literal under a unary sign becomes one constant. The sign
            // matters for zero, so `-0.0` must reach the pool as a negative zero.
            PyObject folded = foldUnaryConstant(kind, operand.field("value"));
            if (folded != null) {
                builder.at(node);
                builder.emit(Opcodes.LOAD_CONST, builder.addConst(folded));
                return;
            }
        }
        expression(operand);
        builder.at(node);
        switch (kind) {
            case "USub" -> builder.emit(Opcodes.UNARY_NEGATIVE);
            case "Invert" -> builder.emit(Opcodes.UNARY_INVERT);
            case "Not" -> {
                // `not (a is b)` leaves `IS_OP 0` on the stack. The reference's flow graph folds
                // `IS_OP; UNARY_NOT` by flipping the operand's flag, so the `TO_BOOL`/`UNARY_NOT`
                // pair is never emitted — a bytecode shape `test_positional_only_arg` reads.
                if (builder.negateLastIsOp()) {
                    return;
                }
                builder.emit(Opcodes.TO_BOOL);
                builder.emit(Opcodes.UNARY_NOT);
            }
            case "UAdd" -> builder.emit(Opcodes.CALL_INTRINSIC_1, INTRINSIC_UNARY_POSITIVE);
            default -> throw refuse(node, "unary operator " + ast(node.field("op")).kind());
        }
    }

    /** {@code fold_unaryop}: the value of a unary sign applied to a numeric constant, else null. */
    private static PyObject foldUnaryConstant(String kind, Object value) {
        switch (kind) {
            case "USub":
                if (value instanceof BigInteger integer) {
                    return PyInt.of(integer.negate());
                }
                if (value instanceof Double floating) {
                    return PyFloat.of(-floating);
                }
                if (value instanceof Ast.Complex complex) {
                    return PyComplex.of(-complex.real(), -complex.imag());
                }
                return null;
            case "UAdd":
                if (value instanceof BigInteger integer) {
                    return PyInt.of(integer);
                }
                if (value instanceof Double floating) {
                    return PyFloat.of(floating);
                }
                if (value instanceof Ast.Complex complex) {
                    return PyComplex.of(complex.real(), complex.imag());
                }
                return null;
            case "Invert":
                if (value instanceof BigInteger integer) {
                    return PyInt.of(integer.not());
                }
                // `eval_const_unaryop` refuses to fold `~bool`: the runtime emits the DeprecationWarning
                // there, and folding here would lose it (`~False` must stay `LOAD_CONST False` plus
                // `UNARY_INVERT`).
                return null;
            default:
                return null;
        }
    }

    private void boolOp(Ast node) {
        List<Object> values = seq(node.field("values"));
        boolean conjunction = "And".equals(ast(node.field("op")).kind());
        int base = exprDepth;
        CodeBuilder.Label end = builder.newLabel();
        expression(ast(values.get(0)));
        for (int i = 1; i < values.size(); i++) {
            builder.at(node);
            builder.emit(Opcodes.COPY, 1);
            builder.emit(Opcodes.TO_BOOL);
            builder.emitJump(
                    conjunction ? Opcodes.POP_JUMP_IF_FALSE : Opcodes.POP_JUMP_IF_TRUE, end);
            builder.emit(Opcodes.POP_TOP);
            exprDepth = base + 1;
            expression(ast(values.get(i)));
        }
        builder.mark(end);
        exprDepth = base;
    }

    private void compare(Ast node) {
        warnIdentityLiteral(node);
        List<Object> ops = seq(node.field("ops"));
        List<Object> comparators = seq(node.field("comparators"));
        int base = exprDepth;
        expression(ast(node.field("left")));
        if (ops.size() == 1) {
            exprDepth = base + 1;
            expression(ast(comparators.get(0)));
            exprDepth = base;
            builder.at(node);
            comparison(ast(ops.get(0)));
            return;
        }
        CodeBuilder.Label cleanup = builder.newLabel();
        CodeBuilder.Label end = builder.newLabel();
        for (int i = 0; i < ops.size(); i++) {
            exprDepth = base + 1;
            expression(ast(comparators.get(i)));
            builder.at(node);
            if (i == ops.size() - 1) {
                comparison(ast(ops.get(i)));
                break;
            }
            builder.emit(Opcodes.SWAP, 2);
            builder.emit(Opcodes.COPY, 2);
            comparison(ast(ops.get(i)));
            builder.emit(Opcodes.COPY, 1);
            builder.emit(Opcodes.TO_BOOL);
            builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, cleanup);
            builder.emit(Opcodes.POP_TOP);
        }
        builder.emitJump(Opcodes.JUMP_FORWARD, end);
        builder.mark(cleanup);
        builder.emit(Opcodes.SWAP, 2);
        builder.emit(Opcodes.POP_TOP);
        builder.mark(end);
        exprDepth = base;
    }

    /**
     * Mirrors {@code codegen_check_compare}: warns when an {@code is}/{@code is not} compares against
     * a constant literal, and points at the whole comparison.
     *
     * <p>Only {@code Constant} and tuples made entirely of constants count as literals, which is why
     * {@code x is [1]} stays silent; {@code None}, {@code True}, {@code False} and {@code ...} are
     * deliberately excluded, since identity is the intended test for them.
     */
    private void warnIdentityLiteral(Ast node) {
        List<Object> ops = seq(node.field("ops"));
        List<Object> comparators = seq(node.field("comparators"));
        Ast left = ast(node.field("left"));
        Ast leftNode = left;
        boolean leftConstant = isConstantLiteral(left);
        for (int i = 0; i < ops.size(); i++) {
            Ast right = ast(comparators.get(i));
            boolean rightConstant = isConstantLiteral(right);
            String op = ast(ops.get(i)).kind();
            if (("Is".equals(op) || "IsNot".equals(op)) && (leftConstant || rightConstant)) {
                Ast literal = leftConstant ? leftNode : right;
                String compare = "Is".equals(op) ? "\"is\"" : "\"is not\"";
                String suggestion = "Is".equals(op) ? "\"==\"" : "\"!=\"";
                warning(
                        node,
                        compare
                                + " with '"
                                + literalTypeName(literal)
                                + "' literal. Did you mean "
                                + suggestion
                                + "?");
                return;
            }
            leftConstant = rightConstant;
            leftNode = right;
        }
    }

    /** Whether an expression is a literal for {@code is}: a constant or a tuple of constants. */
    private static boolean isConstantLiteral(Ast node) {
        if ("Tuple".equals(node.kind())) {
            for (Object element : seq(node.field("elts"))) {
                if (!"Constant".equals(ast(element).kind())) {
                    return false;
                }
            }
            return true;
        }
        if (!"Constant".equals(node.kind())) {
            return false;
        }
        Object value = node.field("value");
        return value != null && value != Boolean.TRUE && value != Boolean.FALSE
                && value != Ast.ELLIPSIS;
    }

    /** The {@code tp_name} of a literal's type, as {@code infer_type} reports it. */
    private static String literalTypeName(Ast node) {
        if ("Tuple".equals(node.kind())) {
            return "tuple";
        }
        Object value = node.field("value");
        if (value instanceof Boolean) {
            return "bool";
        }
        if (value instanceof BigInteger) {
            return "int";
        }
        if (value instanceof Double) {
            return "float";
        }
        if (value instanceof String) {
            return "str";
        }
        if (value instanceof byte[]) {
            return "bytes";
        }
        if (value instanceof Ast.Complex) {
            return "complex";
        }
        return "NoneType";
    }

    /**
     * Warns when a call's callee is a display, which is almost always a missing comma.
     *
     * <p>{@code codegen.c}'s {@code check_caller}: the callee's inferred type names the warning, and
     * a lambda or name callee is not reported even though it could still be wrong.
     */
    private void checkCaller(Ast func) {
        String type = switch (func.kind()) {
            case "Tuple" -> "tuple";
            case "List", "ListComp" -> "list";
            case "Dict", "DictComp" -> "dict";
            case "Set", "SetComp" -> "set";
            case "GeneratorExp" -> "generator";
            case "JoinedStr", "FormattedValue" -> "str";
            case "TemplateStr", "Interpolation" -> "string.templatelib.Template";
            case "Constant" -> literalTypeName(func);
            default -> null;
        };
        if (type != null) {
            warning(func, "'" + type + "' object is not callable; perhaps you missed a comma?");
        }
    }

    /**
     * Warns when a subscript's value can never be subscripted, which is almost always a missing
     * comma. {@code codegen.c}'s {@code check_subscripter}.
     */
    private void checkSubscripter(Ast value) {
        boolean warn;
        switch (value.kind()) {
            case "Set", "SetComp", "GeneratorExp", "TemplateStr", "Interpolation", "Lambda" ->
                    warn = true;
            case "Constant" -> {
                Object constant = value.field("value");
                warn = constant == null || constant == Ast.ELLIPSIS
                        || constant instanceof Boolean || constant instanceof BigInteger
                        || constant instanceof Double || constant instanceof Ast.Complex;
            }
            default -> warn = false;
        }
        if (warn) {
            warning(value, "'" + inferredTypeName(value)
                    + "' object is not subscriptable; perhaps you missed a comma?");
        }
    }

    /**
     * Warns when an index has the wrong kind for the value, which a missing comma explains.
     * {@code codegen.c}'s {@code check_index}.
     */
    private void checkIndex(Ast value, Ast slice) {
        String indexType = inferredTypeName(slice);
        if (indexType == null || indexType.equals("int") || indexType.equals("bool")) {
            return;
        }
        boolean warn;
        switch (value.kind()) {
            case "Tuple", "List", "ListComp", "JoinedStr", "FormattedValue" -> warn = true;
            case "Constant" -> {
                Object constant = value.field("value");
                warn = constant instanceof String || constant instanceof byte[];
            }
            default -> warn = false;
        }
        if (warn) {
            warning(value, inferredTypeName(value) + " indices must be integers or slices, not "
                    + indexType + "; perhaps you missed a comma?");
        }
    }

    /** The {@code tp_name} {@code infer_type} gives an expression, or {@code null} when unknown. */
    private static String inferredTypeName(Ast node) {
        return switch (node.kind()) {
            case "Tuple" -> "tuple";
            case "List", "ListComp" -> "list";
            case "Set", "SetComp" -> "set";
            case "Dict", "DictComp" -> "dict";
            case "GeneratorExp" -> "generator";
            case "Lambda" -> "function";
            case "JoinedStr", "FormattedValue" -> "str";
            case "TemplateStr", "Interpolation" -> "string.templatelib.Template";
            case "Constant" -> constantTypeName(node);
            default -> null;
        };
    }

    /** The type name of a constant value, matching {@code Py_TYPE(value)->tp_name}. */
    private static String constantTypeName(Ast node) {
        Object value = node.field("value");
        if (value == null) {
            return "NoneType";
        }
        if (value == Ast.ELLIPSIS) {
            return "ellipsis";
        }
        if (value instanceof Boolean) {
            return "bool";
        }
        if (value instanceof BigInteger) {
            return "int";
        }
        if (value instanceof Double) {
            return "float";
        }
        if (value instanceof String) {
            return "str";
        }
        if (value instanceof byte[]) {
            return "bytes";
        }
        if (value instanceof Ast.Complex) {
            return "complex";
        }
        return "NoneType";
    }

    private void comparison(Ast op) {
        switch (op.kind()) {
            case "Lt" -> builder.emit(Opcodes.COMPARE_OP, CompareOp.LT.ordinal() << 5);
            case "LtE" -> builder.emit(Opcodes.COMPARE_OP, CompareOp.LE.ordinal() << 5);
            case "Eq" -> builder.emit(Opcodes.COMPARE_OP, CompareOp.EQ.ordinal() << 5);
            case "NotEq" -> builder.emit(Opcodes.COMPARE_OP, CompareOp.NE.ordinal() << 5);
            case "Gt" -> builder.emit(Opcodes.COMPARE_OP, CompareOp.GT.ordinal() << 5);
            case "GtE" -> builder.emit(Opcodes.COMPARE_OP, CompareOp.GE.ordinal() << 5);
            case "In" -> builder.emit(Opcodes.CONTAINS_OP, 0);
            case "NotIn" -> builder.emit(Opcodes.CONTAINS_OP, 1);
            case "Is" -> builder.emit(Opcodes.IS_OP, 0);
            case "IsNot" -> builder.emit(Opcodes.IS_OP, 1);
            default -> throw refuse(op, "comparison " + op.kind());
        }
    }

    private void ifExpression(Ast node) {
        CodeBuilder.Label otherwise = builder.newLabel();
        CodeBuilder.Label end = builder.newLabel();
        expression(ast(node.field("test")));
        builder.at(node);
        builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, otherwise);
        expression(ast(node.field("body")));
        builder.emitJump(Opcodes.JUMP_FORWARD, end);
        builder.mark(otherwise);
        expression(ast(node.field("orelse")));
        builder.mark(end);
    }

    /**
     * Emits {@code super(...).name} as {@code LOAD_SUPER_ATTR} where CPython does, else says no.
     *
     * <p>The instruction is handed the loaded {@code super}, the class and the value, and answers the
     * attribute itself; the method form also leaves the receiver slot a {@code CALL} expects. It is
     * used only while the builtin is what {@code super} resolves to: a module that names {@code super}
     * anywhere at its own level — even just to read it — keeps every such read on the ordinary call,
     * which is why the gate looks at the module's symbol table rather than the method's. The
     * one-argument {@code super(C)} form stays a call too, and so does the implicit form outside a
     * method, since that is exactly what the {@code __class__} cell being a free variable means.
     *
     * @return whether the attribute was emitted
     */
    private boolean superAttribute(Ast attribute, boolean methodForm) {
        Ast call = ast(attribute.field("value"));
        if (!"Call".equals(call.kind())) {
            return false;
        }
        Ast func = ast(call.field("func"));
        if (!"Name".equals(func.kind()) || !"super".equals(str(func.field("id")))) {
            return false;
        }
        List<Object> args = seq(call.field("args"));
        if (!seq(call.field("keywords")).isEmpty() || args.size() > 2) {
            return false;
        }
        for (Object arg : args) {
            if ("Starred".equals(ast(arg).kind())) {
                return false;
            }
        }
        int where = scope.scopeOf("super");
        if (where != -1 && where != Symtable.GLOBAL_IMPLICIT) {
            return false;
        }
        Scope root = scope;
        while (root.parent != null) {
            root = root.parent;
        }
        if (root.entry.symbols.containsKey("super")) {
            return false;
        }
        if (args.isEmpty()) {
            if (scope.entry.type != Symtable.FUNCTION_BLOCK
                    || scope.scopeOf("__class__") != Symtable.FREE
                    || scope.entry.varnames.isEmpty()) {
                return false;
            }
        } else if (args.size() == 1) {
            return false;
        }
        loadName(call, "super");
        if (args.isEmpty()) {
            loadName(call, "__class__");
            loadName(call, scope.entry.varnames.get(0));
        } else {
            expression(ast(args.get(0)));
            expression(ast(args.get(1)));
        }
        builder.at(attribute);
        builder.emit(
                Opcodes.LOAD_SUPER_ATTR,
                (builder.addName(mangle(str(attribute.field("attr")))) << 2)
                        | (args.size() == 2 ? 2 : 0)
                        | (methodForm ? 1 : 0));
        return true;
    }

    private void call(Ast node) {
        int base = exprDepth;
        Ast func = ast(node.field("func"));
        checkCaller(func);
        List<Object> args = seq(node.field("args"));
        List<Object> keywords = seq(node.field("keywords"));
        checkKeywordNames(keywords);
        boolean expands = false;
        for (Object arg : args) {
            if ("Starred".equals(ast(arg).kind())) {
                expands = true;
            }
        }
        for (Object keyword : keywords) {
            if (ast(keyword).field("arg") == null) {
                expands = true;
            }
        }
        // A call whose callee is an attribute asks LOAD_ATTR for the method form, which pushes the
        // attribute and the receiver slot together. That is what CPython does, and it matters for the
        // message of a refusal: a built-in method reached this way keeps the name of the class that
        // defines it (`BaseException.with_traceback()`), where the plain form names the instance's
        // class. The receiver slot it pushes is null in this runtime, so the argument count is the
        // same as for the plain form.
        boolean superCall =
                !expands && "Attribute".equals(func.kind()) && superAttribute(func, true);
        boolean methodForm = !superCall && !expands && "Attribute".equals(func.kind());
        if (methodForm) {
            expression(ast(func.field("value")));
            builder.at(func);
            builder.emit(
                    Opcodes.LOAD_ATTR, (builder.addName(mangle(str(func.field("attr")))) << 1) | 1);
        } else if (!superCall) {
            expression(func);
            builder.at(node);
            builder.emit(Opcodes.PUSH_NULL);
        }
        // Every form leaves the callable and its receiver slot above the values the caller had
        // already pushed, which is the depth the first argument is evaluated at.
        int argumentDepth = base + 2;
        // `_PY_STACK_USE_GUIDELINE`: a call with more than thirty argument slots is built as a list
        // and a keyword map and handed to CALL_FUNCTION_EX, which keeps the value stack shallow.
        if (!expands && args.size() + keywords.size() <= 30) {
            for (int i = 0; i < args.size(); i++) {
                exprDepth = argumentDepth + i;
                expression(ast(args.get(i)));
            }
            exprDepth = argumentDepth;
            if (keywords.isEmpty()) {
                builder.at(node);
                builder.emit(Opcodes.CALL, args.size());
            } else {
                int keywordDepth = argumentDepth + args.size();
                for (Object keyword : keywords) {
                    exprDepth = keywordDepth;
                    expression(ast(ast(keyword).field("value")));
                }
                builder.at(node);
                builder.emit(
                        Opcodes.LOAD_CONST, builder.addConst(keywordNames(keywords)));
                builder.emit(Opcodes.CALL_KW, args.size() + keywords.size());
            }
            exprDepth = base;
            return;
        }
        // A single `*operand` is handed to CALL_FUNCTION_EX as is, like the reference does: the
        // runtime checks it for iterability while knowing the callee, so a refusal names the
        // function instead of saying "Value after *".
        boolean loneStar = args.size() == 1 && "Starred".equals(ast(args.get(0)).kind());
        if (loneStar) {
            exprDepth = argumentDepth;
            expression(ast(ast(args.get(0)).field("value")));
            exprDepth = base;
        } else {
            builder.at(node);
            builder.emit(Opcodes.BUILD_LIST, 0);
            // The positional list sits above the callable and its slot; each item is evaluated with the
            // list on the stack and leaves it there, because the append pops only the item.
            int itemDepth = argumentDepth + 1;
            for (Object arg : args) {
                Ast item = ast(arg);
                exprDepth = itemDepth;
                if ("Starred".equals(item.kind())) {
                    expression(ast(item.field("value")));
                    builder.at(item);
                    builder.emit(Opcodes.LIST_EXTEND, 1);
                } else {
                    expression(item);
                    builder.at(node);
                    builder.emit(Opcodes.LIST_APPEND, 1);
                }
            }
            exprDepth = base;
            builder.emit(Opcodes.CALL_INTRINSIC_1, INTRINSIC_LIST_TO_TUPLE);
        }
        if (keywords.isEmpty()) {
            // CALL_FUNCTION_EX reads a null keyword slot, not None: the runtime checks Java null
            // before it checks the mapping type.
            builder.emit(Opcodes.PUSH_NULL);
        } else {
            builder.emit(Opcodes.BUILD_MAP, 0);
            // callable, receiver slot, positional tuple, keyword map.
            int mapDepth = argumentDepth + 2;
            // A run of explicit keywords becomes its own map and is merged like a `**` argument.
            // Merging is what refuses a name an earlier unpacking already supplied; adding each
            // pair with MAP_ADD would silently overwrite it.
            List<Object> explicit = new ArrayList<>();
            for (Object keyword : keywords) {
                Ast item = ast(keyword);
                if (item.field("arg") == null) {
                    flushKeywords(explicit, mapDepth);
                    explicit.clear();
                    exprDepth = mapDepth;
                    expression(ast(item.field("value")));
                    builder.at(item);
                    // A call's `**` merge names the callable in its refusal, which DICT_MERGE can
                    // still see under the dict; DICT_UPDATE would lose it.
                    builder.emit(Opcodes.DICT_MERGE, 1);
                } else {
                    explicit.add(item);
                }
            }
            flushKeywords(explicit, mapDepth);
        }
        exprDepth = base;
        builder.emit(Opcodes.CALL_FUNCTION_EX, keywords.isEmpty() ? 0 : 1);
    }

    /** Builds one map for a run of explicit keywords and merges it into the call's keyword map. */
    private void flushKeywords(List<Object> items, int mapDepth) {
        if (items.isEmpty()) {
            return;
        }
        // Each pair goes in with MAP_ADD, so the map stays at the bottom of its own run instead of
        // stacking every key and value for one BUILD_MAP — the reference keeps the value stack bounded
        // this way, and a large keyword call would otherwise report a stack size in the hundreds.
        builder.at(ast(items.get(0)));
        builder.emit(Opcodes.BUILD_MAP, 0);
        int runDepth = mapDepth + 1;
        for (int i = 0; i < items.size(); i++) {
            Ast item = ast(items.get(i));
            builder.at(item);
            builder.emit(
                    Opcodes.LOAD_CONST, builder.addConst(PyStr.of(str(item.field("arg")))));
            exprDepth = runDepth + 1;
            expression(ast(item.field("value")));
            builder.at(item);
            builder.emit(Opcodes.MAP_ADD, 1);
            exprDepth = runDepth;
        }
        builder.emit(Opcodes.DICT_MERGE, 1);
        exprDepth = mapDepth;
    }

    /**
     * Refuses a repeated keyword argument, which the reference reports at the second one.
     *
     * <p>An explicit keyword may repeat a name an earlier {@code **} unpacking supplies, so only the
     * {@code arg} names themselves are compared.
     */
    private void checkKeywordNames(List<Object> keywords) {
        Set<String> seen = new HashSet<>();
        for (Object keyword : keywords) {
            Object arg = ast(keyword).field("arg");
            if (arg != null && !seen.add(str(arg))) {
                throw syntaxError(ast(keyword), "keyword argument repeated: " + str(arg));
            }
        }
    }

    private static PyTuple keywordNames(List<Object> keywords) {
        List<PyObject> names = new ArrayList<>(keywords.size());
        for (Object keyword : keywords) {
            names.add(PyStr.of(str(ast(keyword).field("arg"))));
        }
        return PyTuple.of(names.toArray(new PyObject[0]));
    }

    private void display(Ast node) {
        List<Object> elements = seq(node.field("elts"));
        int base = exprDepth;
        switch (node.kind()) {
            case "List" -> {
                builder.at(node);
                builder.emit(Opcodes.BUILD_LIST, 0);
                for (Object element : elements) {
                    exprDepth = base + 1;
                    Ast item = ast(element);
                    if ("Starred".equals(item.kind())) {
                        expression(ast(item.field("value")));
                        builder.at(item);
                        builder.emit(Opcodes.LIST_EXTEND, 1);
                    } else {
                        expression(item);
                        builder.at(node);
                        builder.emit(Opcodes.LIST_APPEND, 1);
                    }
                }
            }
            case "Tuple" -> {
                boolean starred = false;
                boolean constants = true;
                for (Object element : elements) {
                    Ast item = ast(element);
                    boolean constant = item.kind().equals("Constant");
                    starred |= item.kind().equals("Starred");
                    constants &= constant;
                }
                if (!starred && constants) {
                    // A tuple of literals is one constant in the reference's code object, not a
                    // `BUILD_TUPLE` of separate constants; `dis` and `co_consts` both observe it.
                    java.util.List<PyObject> items = new ArrayList<>(elements.size());
                    for (Object element : elements) {
                        items.add(constantValue(ast(element).field("value")));
                    }
                    builder.at(node);
                    builder.emit(Opcodes.LOAD_CONST,
                            builder.addConst(PyTuple.of(items.toArray(new PyObject[0]))));
                    break;
                }
                if (!starred && elements.size() <= 30) {
                    for (int i = 0; i < elements.size(); i++) {
                        exprDepth = base + i;
                        expression(ast(elements.get(i)));
                    }
                    builder.at(node);
                    builder.emit(Opcodes.BUILD_TUPLE, elements.size());
                } else {
                    builder.at(node);
                    builder.emit(Opcodes.BUILD_LIST, 0);
                    for (Object element : elements) {
                        exprDepth = base + 1;
                        Ast item = ast(element);
                        if ("Starred".equals(item.kind())) {
                            expression(ast(item.field("value")));
                            builder.at(item);
                            builder.emit(Opcodes.LIST_EXTEND, 1);
                        } else {
                            expression(item);
                            builder.at(node);
                            builder.emit(Opcodes.LIST_APPEND, 1);
                        }
                    }
                    builder.emit(Opcodes.CALL_INTRINSIC_1, INTRINSIC_LIST_TO_TUPLE);
                }
            }
            case "Set" -> {
                builder.at(node);
                builder.emit(Opcodes.BUILD_SET, 0);
                for (Object element : elements) {
                    exprDepth = base + 1;
                    Ast item = ast(element);
                    if ("Starred".equals(item.kind())) {
                        expression(ast(item.field("value")));
                        builder.at(item);
                        builder.emit(Opcodes.SET_UPDATE, 1);
                    } else {
                        expression(item);
                        builder.at(node);
                        builder.emit(Opcodes.SET_ADD, 1);
                    }
                }
            }
            case "Dict" -> {
                List<Object> keys = seq(node.field("keys"));
                List<Object> values = seq(node.field("values"));
                builder.at(node);
                builder.emit(Opcodes.BUILD_MAP, 0);
                for (int i = 0; i < keys.size(); i++) {
                    if (keys.get(i) == null) {
                        exprDepth = base + 1;
                        expression(ast(values.get(i)));
                        builder.at(node);
                        builder.emit(Opcodes.DICT_UPDATE, 1);
                    } else {
                        exprDepth = base + 1;
                        expression(ast(keys.get(i)));
                        exprDepth = base + 2;
                        expression(ast(values.get(i)));
                        builder.at(node);
                        builder.emit(Opcodes.MAP_ADD, 1);
                    }
                }
            }
            default -> throw refuse(node, node.kind() + " displays");
        }
        exprDepth = base;
    }

    /** Pushes the subscript key: an ordinary expression, or a slice object. */
    private void subscriptKey(Ast slice) {
        if ("Tuple".equals(slice.kind())) {
            // A tuple key is the one place a slice can hide inside another expression:
            // `mv[0:2,]` is a one-element tuple whose element is a slice, and CPython builds the
            // slice inside the tuple. Nothing else in the tuple is special.
            List<Object> elements = seq(slice.field("elts"));
            boolean nestedSlice = false;
            boolean starred = false;
            for (Object element : elements) {
                String kind = ast(element).kind();
                nestedSlice |= "Slice".equals(kind);
                starred |= "Starred".equals(kind);
            }
            if (nestedSlice && !starred) {
                int base = exprDepth;
                for (int i = 0; i < elements.size(); i++) {
                    exprDepth = base + i;
                    sliceElement(ast(elements.get(i)));
                }
                builder.at(slice);
                builder.emit(Opcodes.BUILD_TUPLE, elements.size());
                return;
            }
        }
        sliceElement(slice);
    }

    /** One element of a subscript key: a slice builds a slice object, anything else is itself. */
    private void sliceElement(Ast slice) {
        if (!"Slice".equals(slice.kind())) {
            expression(slice);
            return;
        }
        Ast lower = ast(slice.field("lower"));
        Ast upper = ast(slice.field("upper"));
        Ast step = ast(slice.field("step"));
        int base = exprDepth;
        loadOrNone(lower, slice);
        exprDepth = base + 1;
        loadOrNone(upper, slice);
        exprDepth = base;
        builder.at(slice);
        if (step == null) {
            builder.emit(Opcodes.BUILD_SLICE, 2);
        } else {
            exprDepth = base + 2;
            expression(step);
            builder.emit(Opcodes.BUILD_SLICE, 3);
        }
        exprDepth = base;
    }

    private void loadOrNone(Ast node, Ast at) {
        if (node == null) {
            builder.at(at);
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        } else {
            expression(node);
        }
    }

    private int binaryArgument(Ast op, boolean augmented) {
        BinaryOp binary =
                switch (op.kind()) {
                    case "Add" -> BinaryOp.ADD;
                    case "Sub" -> BinaryOp.SUB;
                    case "Mult" -> BinaryOp.MUL;
                    case "Div" -> BinaryOp.TRUEDIV;
                    case "FloorDiv" -> BinaryOp.FLOORDIV;
                    case "Mod" -> BinaryOp.MOD;
                    case "Pow" -> BinaryOp.POW;
                    case "LShift" -> BinaryOp.LSHIFT;
                    case "RShift" -> BinaryOp.RSHIFT;
                    case "BitOr" -> BinaryOp.OR;
                    case "BitXor" -> BinaryOp.XOR;
                    case "BitAnd" -> BinaryOp.AND;
                    case "MatMult" -> BinaryOp.MATMUL;
                    default -> throw refuse(op, "binary operator " + op.kind());
                };
        return augmented ? binary.ordinal() + 13 : binary.ordinal();
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private void block(Object body) {
        block(body, false);
    }

    private void block(Object body, boolean tail) {
        boolean outerDead = deadCode;
        deadCode = false;
        statements(seq(body), 0, tail);
        // A block's unreachable end does not make its enclosing block's next statement unreachable:
        // only an `if True:` would, and that is not folded here.
        deadCode = outerDead;
    }

    /**
     * Compile {@code body} from {@code start}, giving unreachable statements no source line.
     *
     * <p>The reference drops statements after a loop that cannot fall through, so they get no line:
     * nothing can be traced there and no {@code f_lineno} write can land on them. They are still
     * compiled because scope analysis has already made what they name a local.
     */
    private void statements(List<Object> body, int start) {
        statements(body, start, false);
    }

    private void statements(List<Object> body, int start, boolean tail) {
        boolean any = false;
        for (int i = start; i < body.size(); i++) {
            Ast node = ast(body.get(i));
            any = true;
            boolean last = tail && i == body.size() - 1;
            if (deadCode) {
                boolean was = builder.unlocated();
                builder.unlocated(true);
                try {
                    statement(node);
                } finally {
                    builder.unlocated(was);
                }
            } else {
                boolean handled = statement(node, last);
                if (last && !handled) {
                    // The reference puts the implicit return on the line the block ends on, which
                    // is the last statement the block executed. A final `pass` emits nothing, so
                    // the line has to be set here; every other statement leaves an instruction
                    // that already carries it.
                    if ("Pass".equals(node.kind()) && node.endLineno() > 0) {
                        builder.atLine(node.endLineno());
                    }
                    emitImplicitReturn();
                }
            }
        }
        if (tail && !any) {
            // A body that is empty once the docstring is skipped still has to return.
            emitImplicitReturn();
        }
    }

    private CompileError refuse(Ast node, String construct) {
        return new CompileError(construct + " is not implemented until slice 5b", node, fileName);
    }

    private static String docString(List<Object> body) {
        if (body.isEmpty()) {
            return null;
        }
        Ast first = ast(body.get(0));
        if (!"Expr".equals(first.kind())) {
            return null;
        }
        Ast value = ast(first.field("value"));
        if (value == null || !"Constant".equals(value.kind())) {
            return null;
        }
        Object constant = value.field("value");
        return constant instanceof String text ? text : null;
    }

    /**
     * The text a leading string literal becomes once CPython has dedented it.
     *
     * <p>{@code _PyCompile_CleanDoc} rewrites the constant before it is stored as {@code __doc__}:
     * tabs are expanded to eight-column stops, the first line loses its leading spaces, and every
     * following line loses the indentation the least-indented non-blank line of that group carries.
     * Blank lines are cut the same way, so a line of three spaces in a body indented by two keeps
     * one. Nothing is stripped above or below, which is the difference from {@code
     * inspect.cleandoc}: a docstring that opens and closes on its own lines keeps both empty lines,
     * and a line of trailing spaces survives. Line breaks are read the way {@code splitlines} reads
     * them, so a {@code \r\n} docstring is stored with {@code \n} between its lines.
     */
    private static String cleanDoc(String doc) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < doc.length(); i++) {
            char c = doc.charAt(i);
            if (c == '\n' || c == '\r') {
                lines.add(expandTabs(doc.substring(start, i)));
                if (c == '\r' && i + 1 < doc.length() && doc.charAt(i + 1) == '\n') {
                    i++;
                }
                start = i + 1;
            }
        }
        lines.add(expandTabs(doc.substring(start)));

        int margin = Integer.MAX_VALUE;
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            int indent = 0;
            while (indent < line.length() && line.charAt(indent) == ' ') {
                indent++;
            }
            if (indent < line.length()) {
                margin = Math.min(margin, indent);
            }
        }

        StringBuilder cleaned = new StringBuilder();
        String first = lines.get(0);
        int skip = 0;
        while (skip < first.length() && first.charAt(skip) == ' ') {
            skip++;
        }
        cleaned.append(first, skip, first.length());
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            cleaned.append('\n');
            cleaned.append(line, margin == Integer.MAX_VALUE ? 0 : Math.min(margin, line.length()),
                    line.length());
        }
        return cleaned.toString();
    }

    /** {@code str.expandtabs(8)} on one line, whose column starts at zero. */
    private static String expandTabs(String line) {
        if (line.indexOf('\t') < 0) {
            return line;
        }
        StringBuilder expanded = new StringBuilder();
        int column = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\t') {
                do {
                    expanded.append(' ');
                    column++;
                } while (column % 8 != 0);
            } else {
                expanded.append(c);
                column++;
            }
        }
        return expanded.toString();
    }

    private static Ast ast(Object value) {
        return (Ast) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> seq(Object value) {
        return value == null ? List.of() : (List<Object>) value;
    }

    private static String str(Object value) {
        return (String) value;
    }

    // ------------------------------------------------------------------
    // Pattern-matching capture discovery
    // ------------------------------------------------------------------

    /**
     * Collects every capture name a match statement in {@code body} binds, so {@link Scope} can give
     * each one a hidden fast local before it hands out slots.
     *
     * <p>A nested function, lambda, class or comprehension body is a separate scope and is skipped:
     * it gets its own slots, and a match inside it is found when that body is walked.
     */
    private static void collectMatchTemps(
            List<Object> body, Set<String> captures, boolean[] mappingRest) {
        for (Object item : body) {
            Ast statement = ast(item);
            switch (statement.kind()) {
                case "FunctionDef", "AsyncFunctionDef", "ClassDef" -> {}
                case "If" -> {
                    collectMatchTemps(seq(statement.field("body")), captures, mappingRest);
                    collectMatchTemps(seq(statement.field("orelse")), captures, mappingRest);
                }
                case "While", "For", "AsyncFor" -> {
                    collectMatchTemps(seq(statement.field("body")), captures, mappingRest);
                    collectMatchTemps(seq(statement.field("orelse")), captures, mappingRest);
                }
                case "Try", "TryStar" -> {
                    collectMatchTemps(seq(statement.field("body")), captures, mappingRest);
                    collectMatchTemps(seq(statement.field("orelse")), captures, mappingRest);
                    collectMatchTemps(seq(statement.field("finalbody")), captures, mappingRest);
                    for (Object handler : seq(statement.field("handlers"))) {
                        collectMatchTemps(seq(ast(handler).field("body")), captures, mappingRest);
                    }
                }
                case "With", "AsyncWith" ->
                        collectMatchTemps(seq(statement.field("body")), captures, mappingRest);
                case "Match" -> {
                    for (Object entry : seq(statement.field("cases"))) {
                        Ast block = ast(entry);
                        collectPatternTemps(ast(block.field("pattern")), captures, mappingRest);
                        collectMatchTemps(seq(block.field("body")), captures, mappingRest);
                    }
                }
                default -> {}
            }
        }
    }

    private static void collectPatternTemps(
            Ast pattern, Set<String> captures, boolean[] mappingRest) {
        switch (pattern.kind()) {
            case "MatchAs" -> {
                Object name = pattern.field("name");
                if (name != null) {
                    captures.add(str(name));
                }
                Ast inner = ast(pattern.field("pattern"));
                if (inner != null) {
                    collectPatternTemps(inner, captures, mappingRest);
                }
            }
            case "MatchStar" -> {
                Object name = pattern.field("name");
                if (name != null) {
                    captures.add(str(name));
                }
            }
            case "MatchMapping" -> {
                Object rest = pattern.field("rest");
                if (rest != null) {
                    captures.add(str(rest));
                    mappingRest[0] = true;
                }
                for (Object inner : seq(pattern.field("patterns"))) {
                    collectPatternTemps(ast(inner), captures, mappingRest);
                }
            }
            case "MatchSequence", "MatchOr" -> {
                for (Object inner : seq(pattern.field("patterns"))) {
                    collectPatternTemps(ast(inner), captures, mappingRest);
                }
            }
            case "MatchClass" -> {
                for (Object inner : seq(pattern.field("patterns"))) {
                    collectPatternTemps(ast(inner), captures, mappingRest);
                }
                for (Object inner : seq(pattern.field("kwd_patterns"))) {
                    collectPatternTemps(ast(inner), captures, mappingRest);
                }
            }
            default -> {}
        }
    }
}
