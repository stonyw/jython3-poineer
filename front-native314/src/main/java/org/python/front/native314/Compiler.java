package org.python.front.native314;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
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
import org.python.core.PyInt;
import org.python.core.PyNone;
import org.python.core.PyObject;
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
    private static final int CO_HAS_DOCSTRING = 0x4000000;

    private static final int SET_FUNCTION_DEFAULTS = 1;
    private static final int SET_FUNCTION_KWDEFAULTS = 2;
    private static final int SET_FUNCTION_CLOSURE = 8;

    private static final int INTRINSIC_LIST_TO_TUPLE = 6;
    private static final int INTRINSIC_UNARY_POSITIVE = 5;
    private static final int INTRINSIC_STOPITERATION_ERROR = 3;

    private static final int LOAD_SPECIAL_ENTER = 0;
    private static final int LOAD_SPECIAL_EXIT = 1;

    /** Hidden fast local that carries a {@code return} value across {@code finally}/{@code with}. */
    private static final String RETURN_TEMP = ".native_return";

    /** One scope's code, its symbol entry and the slot each local gets. */
    private final class Scope {
        final Scope parent;
        final Symtable.Entry entry;
        final boolean module;
        final boolean classBody;
        final String qualName;
        final CodeBuilder builder = new CodeBuilder();
        final List<String> varNames = new ArrayList<>();
        final List<String> cellVars = new ArrayList<>();
        final List<String> freeVars = new ArrayList<>();
        final Map<String, Integer> slots = new HashMap<>();
        final Set<Symtable.Entry> usedFunctions =
                Collections.newSetFromMap(new IdentityHashMap<>());

        Scope(Scope parent, Symtable.Entry entry, String qualName) {
            this.parent = parent;
            this.entry = entry;
            this.module = entry.type == Symtable.MODULE_BLOCK;
            this.classBody = entry.type == Symtable.CLASS_BLOCK;
            this.qualName = qualName;
            collectSymbols();
        }

        private void collectSymbols() {
            varNames.addAll(entry.varnames);
            for (Map.Entry<String, Integer> symbol : entry.symbols.entrySet()) {
                String name = symbol.getKey();
                int scope = (symbol.getValue() >> 12) & 0xF;
                if (scope == Symtable.LOCAL) {
                    // Module and class scopes only reach a fast slot for inlined comprehension
                    // targets, but giving every local a slot keeps the target lookup trivial.
                    if (!varNames.contains(name)) {
                        varNames.add(name);
                    }
                } else if (scope == Symtable.CELL) {
                    cellVars.add(name);
                } else if (scope == Symtable.FREE) {
                    freeVars.add(name);
                }
            }
            if (classBody && entry.needsClassClosure) {
                if (!cellVars.contains("__class__")) {
                    cellVars.add(0, "__class__");
                }
            }
            if (entry.type == Symtable.FUNCTION_BLOCK && !varNames.contains(RETURN_TEMP)) {
                varNames.add(RETURN_TEMP);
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
                }
            }
        }

        int scopeOf(String name) {
            Integer value = entry.symbols.get(name);
            return value == null ? -1 : (value >> 12) & 0xF;
        }

        int slot(String name) {
            Integer slot = slots.get(name);
            if (slot == null) {
                throw new IllegalStateException("no slot for '" + name + "' in " + this.qualName);
            }
            return slot;
        }

        Symtable.Entry takeFunctionEntry(String name, Ast node) {
            for (Symtable.Entry child : entry.children) {
                if (child.type == Symtable.FUNCTION_BLOCK
                        && child.name.equals(name)
                        && !usedFunctions.contains(child)) {
                    usedFunctions.add(child);
                    return child;
                }
            }
            throw new IllegalStateException(
                    "no symbol table entry for function '" + name + "' defined at line "
                            + node.lineno());
        }

        Symtable.Entry takeClassEntry(String name, Ast node) {
            for (Symtable.Entry child : entry.children) {
                if (child.type == Symtable.CLASS_BLOCK
                        && child.name.equals(name)
                        && !usedFunctions.contains(child)) {
                    usedFunctions.add(child);
                    return child;
                }
            }
            throw new IllegalStateException(
                    "no symbol table entry for class '" + name + "' defined at line "
                            + node.lineno());
        }
    }

    private static final class Loop {
        final CodeBuilder.Label breakLabel;
        final CodeBuilder.Label continueLabel;
        final boolean forLoop;
        final int cleanupDepth;

        Loop(
                CodeBuilder.Label breakLabel,
                CodeBuilder.Label continueLabel,
                boolean forLoop,
                int cleanupDepth) {
            this.breakLabel = breakLabel;
            this.continueLabel = continueLabel;
            this.forLoop = forLoop;
            this.cleanupDepth = cleanupDepth;
        }
    }

    /** A deferred piece of stack cleanup that a {@code return}/{@code break}/{@code continue} runs. */
    private interface Cleanup {}

    /** Ends an {@code except ... as name} clause: restore the exception state, drop the name. */
    private static final class HandlerCleanup implements Cleanup {
        final String name;

        HandlerCleanup(String name) {
            this.name = name;
        }
    }

    /** A {@code with} level whose {@code __exit__} has to be called before leaving. */
    private static final class WithCleanup implements Cleanup {}

    /** A {@code finally} body copied to an exit site together with its enclosing context. */
    private static final class FinallyCleanup implements Cleanup {
        final List<Object> body;
        final int outerBase;
        final List<Loop> outerLoops;
        final List<Cleanup> outerCleanups;

        FinallyCleanup(
                List<Object> body, int outerBase, List<Loop> outerLoops, List<Cleanup> outerCleanups) {
            this.body = body;
            this.outerBase = outerBase;
            this.outerLoops = outerLoops;
            this.outerCleanups = outerCleanups;
        }
    }

    private final String fileName;
    private Scope scope;
    private CodeBuilder builder;
    private Deque<Loop> loops = new ArrayDeque<>();

    /** Cleanups that a structured exit inside the current region must run, innermost last. */
    private final List<Cleanup> cleanups = new ArrayList<>();

    /** How many values the enclosing statement-level constructs keep on the stack. */
    private int stackBase;

    /** Names bound by the inlined comprehension being compiled, which use fast slots. */
    private Set<String> fastHidden = Set.of();

    /** Non-zero while compiling the element and filters of an inlined comprehension. */
    private int inlinedComp;

    private Compiler(String fileName) {
        this.fileName = fileName;
    }

    /** Compiles a parsed module into a code object. */
    public static NativeCode compile(Ast module, String fileName) {
        return new Compiler(fileName).compileModule(module);
    }

    private NativeCode compileModule(Ast module) {
        if (!"Module".equals(module.kind())) {
            throw new IllegalArgumentException("expected Module, got " + module.kind());
        }
        Symtable table = Symtable.build(module, fileName);
        scope = new Scope(null, table.top(), "<module>");
        builder = scope.builder;

        List<Object> body = seq(module.field("body"));
        String docstring = docString(body);
        builder.at(module);
        builder.emit(Opcodes.RESUME, 0);
        int start = 0;
        if (docstring != null) {
            builder.at(module);
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(docstring)));
            builder.emit(Opcodes.STORE_NAME, builder.addName("__doc__"));
            start = 1;
        }
        for (int i = start; i < body.size(); i++) {
            statement(ast(body.get(i)));
        }
        builder.at(module);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        builder.emit(Opcodes.RETURN_VALUE);
        return builder.build(
                fileName,
                "<module>",
                "<module>",
                1,
                0,
                0,
                0,
                0,
                scope.varNames,
                scope.cellVars,
                scope.freeVars);
    }

    // ------------------------------------------------------------------
    // Statements
    // ------------------------------------------------------------------

    private void statement(Ast node) {
        switch (node.kind()) {
            case "Expr" -> {
                expression(ast(node.field("value")));
                builder.at(node);
                builder.emit(Opcodes.POP_TOP);
            }
            case "Assign" -> assign(node);
            case "AugAssign" -> augAssign(node);
            case "AnnAssign" -> annAssign(node);
            case "Delete" -> delete(node);
            case "Pass" -> {
                builder.at(node);
                builder.emit(Opcodes.NOP);
            }
            case "If" -> ifStatement(node);
            case "While" -> whileStatement(node);
            case "For" -> forStatement(node);
            case "Try" -> tryStatement(node);
            case "With" -> withStatement(node);
            case "Raise" -> raiseStatement(node);
            case "TryStar" -> throw refuseLater(node, "except* statements", "5b-3");
            case "AsyncWith" -> throw refuseLater(node, "async with statements", "5b-4");
            case "AsyncFor" -> throw refuseLater(node, "async for statements", "5b-4");
            case "AsyncFunctionDef" -> throw refuseLater(node, "async def statements", "5b-4");
            case "Import", "ImportFrom" -> throw refuseLater(node, "import statements", "5b-3");
            case "Match" -> throw refuseLater(node, "match statements", "5b-4");
            case "TypeAlias" -> throw refuseLater(node, "type alias statements", "5b-3");
            case "Return" -> returnStatement(node);
            case "Global", "Nonlocal" -> {
                // The symbol table already resolved every use; the declaration emits nothing.
            }
            case "Assert" -> assertStatement(node);
            case "FunctionDef" -> functionDef(node);
            case "ClassDef" -> classDef(node);
            case "Break" -> {
                if (loops.isEmpty()) {
                    throw new IllegalStateException("break outside a loop");
                }
                Loop loop = loops.peek();
                emitCleanups(loop.cleanupDepth, node);
                if (loop.forLoop) {
                    builder.at(node);
                    builder.emit(Opcodes.POP_TOP);
                }
                builder.at(node);
                builder.emitJump(Opcodes.JUMP_FORWARD, loop.breakLabel);
            }
            case "Continue" -> {
                if (loops.isEmpty()) {
                    throw new IllegalStateException("continue outside a loop");
                }
                Loop loop = loops.peek();
                emitCleanups(loop.cleanupDepth, node);
                builder.at(node);
                builder.emitJump(Opcodes.JUMP_BACKWARD, loop.continueLabel);
            }
            default -> throw refuse(node, node.kind() + " statements");
        }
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
        switch (target.kind()) {
            case "Name" -> {
                loadName(target, str(target.field("id")));
                expression(value);
                builder.at(node);
                builder.emit(Opcodes.BINARY_OP, op);
                storeName(node, str(target.field("id")));
            }
            case "Attribute" -> {
                String attribute = str(target.field("attr"));
                expression(ast(target.field("value")));
                builder.at(target);
                builder.emit(Opcodes.COPY, 1);
                builder.emit(Opcodes.LOAD_ATTR, builder.addName(attribute) << 1);
                expression(value);
                builder.at(node);
                builder.emit(Opcodes.BINARY_OP, op);
                builder.emit(Opcodes.SWAP, 2);
                builder.emit(Opcodes.STORE_ATTR, builder.addName(attribute));
            }
            case "Subscript" -> {
                expression(ast(target.field("value")));
                subscriptKey(ast(target.field("slice")));
                builder.at(target);
                builder.emit(Opcodes.COPY, 2);
                builder.emit(Opcodes.COPY, 2);
                builder.emit(Opcodes.BINARY_OP, BinaryOp.SUBSCR_ARG);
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
    }

    private void annAssign(Ast node) {
        if (node.field("annotation") != null) {
            throw refuseLater(node, "annotated assignment", "5b-3");
        }
        if (node.field("value") == null) {
            throw refuseLater(node, "annotated assignment without a value", "5b-3");
        }
        expression(ast(node.field("value")));
        storeTarget(ast(node.field("target")));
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
                builder.emit(Opcodes.DELETE_ATTR, builder.addName(str(target.field("attr"))));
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

    private void ifStatement(Ast node) {
        CodeBuilder.Label otherwise = builder.newLabel();
        expression(ast(node.field("test")));
        builder.at(node);
        builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, otherwise);
        block(node.field("body"));
        List<Object> orelse = seq(node.field("orelse"));
        if (orelse.isEmpty()) {
            builder.mark(otherwise);
        } else {
            CodeBuilder.Label end = builder.newLabel();
            builder.emitJump(Opcodes.JUMP_FORWARD, end);
            builder.mark(otherwise);
            block(node.field("orelse"));
            builder.mark(end);
        }
    }

    private void whileStatement(Ast node) {
        CodeBuilder.Label loop = builder.newLabel();
        CodeBuilder.Label otherwise = builder.newLabel();
        CodeBuilder.Label end = builder.newLabel();
        builder.mark(loop);
        expression(ast(node.field("test")));
        builder.at(node);
        builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, otherwise);
        loops.push(new Loop(end, loop, false, cleanups.size()));
        block(node.field("body"));
        loops.pop();
        builder.at(node);
        builder.emitJump(Opcodes.JUMP_BACKWARD, loop);
        builder.mark(otherwise);
        block(node.field("orelse"));
        builder.mark(end);
    }

    private void forStatement(Ast node) {
        expression(ast(node.field("iter")));
        builder.at(node);
        builder.emit(Opcodes.GET_ITER);
        CodeBuilder.Label loop = builder.newLabel();
        CodeBuilder.Label exhausted = builder.newLabel();
        CodeBuilder.Label end = builder.newLabel();
        builder.mark(loop);
        builder.emitJump(Opcodes.FOR_ITER, exhausted);
        int savedBase = stackBase;
        stackBase = savedBase + 1;
        storeTarget(ast(node.field("target")));
        loops.push(new Loop(end, loop, true, cleanups.size()));
        block(node.field("body"));
        loops.pop();
        stackBase = savedBase;
        builder.at(node);
        builder.emitJump(Opcodes.JUMP_BACKWARD, loop);
        builder.mark(exhausted);
        builder.emit(Opcodes.END_FOR);
        builder.emit(Opcodes.POP_ITER);
        block(node.field("orelse"));
        builder.mark(end);
    }

    private void returnStatement(Ast node) {
        Ast value = ast(node.field("value"));
        if (value != null) {
            expression(value);
        } else {
            builder.at(node);
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        }
        builder.at(node);
        if (cleanups.isEmpty()) {
            builder.emit(Opcodes.RETURN_VALUE);
            return;
        }
        int slot = scope.slot(RETURN_TEMP);
        builder.emit(Opcodes.STORE_FAST, slot);
        emitCleanups(0, node);
        builder.at(node);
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
            expression(cause);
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
        for (int i = cleanups.size() - 1; i >= depth; i--) {
            Cleanup cleanup = cleanups.get(i);
            if (cleanup instanceof WithCleanup) {
                emitWithExit(site);
            } else if (cleanup instanceof HandlerCleanup handler) {
                builder.at(site);
                builder.emit(Opcodes.POP_EXCEPT);
                if (handler.name != null) {
                    clearExceptName(site, handler.name);
                }
            } else if (cleanup instanceof FinallyCleanup fin) {
                compileFinallyBody(fin, fin.outerBase);
            }
        }
    }

    /** Runs a {@code finally} body with the loop/cleanup context that surrounded the try. */
    private void compileFinallyBody(FinallyCleanup fin, int base) {
        Deque<Loop> savedLoops = loops;
        List<Cleanup> savedCleanups = new ArrayList<>(cleanups);
        int savedBase = stackBase;
        loops = new ArrayDeque<>(fin.outerLoops);
        cleanups.clear();
        cleanups.addAll(fin.outerCleanups);
        stackBase = base;
        block(fin.body);
        stackBase = savedBase;
        cleanups.clear();
        cleanups.addAll(savedCleanups);
        loops = savedLoops;
    }

    private void tryStatement(Ast node) {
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
                            new ArrayList<>(cleanups));
            cleanups.add(fin);
        }

        CodeBuilder.Handler bodyRange = null;
        CodeBuilder.Label dispatch = builder.newLabel();
        if (!handlers.isEmpty()) {
            bodyRange = builder.startHandler(dispatch, base, false);
        }
        block(body);
        if (bodyRange != null) {
            builder.endHandler(bodyRange);
        }
        block(orelse);
        builder.at(node);
        builder.emitJump(Opcodes.JUMP_FORWARD, hasFinally ? normalFinally : end);

        if (!handlers.isEmpty()) {
            builder.mark(dispatch);
            compileExceptHandlers(node, handlers, base, hasFinally ? normalFinally : end);
        }

        if (hasFinally) {
            cleanups.remove(cleanups.size() - 1);
            builder.endHandler(finallyRange);
            builder.mark(normalFinally);
            compileFinallyBody(fin, base);
            builder.at(node);
            builder.emitJump(Opcodes.JUMP_FORWARD, end);

            builder.mark(finallyHandler);
            builder.at(node);
            builder.emit(Opcodes.PUSH_EXC_INFO);
            CodeBuilder.Label guardCleanup = builder.newLabel();
            CodeBuilder.Handler guard =
                    builder.startHandler(guardCleanup, base + 1, true);
            compileFinallyBody(fin, base + 2);
            builder.endHandler(guard);
            builder.at(node);
            // Restore the exception that was being handled before this finally ran, then re-raise
            // the one that entered it.
            builder.emit(Opcodes.SWAP, 2);
            builder.emit(Opcodes.POP_EXCEPT);
            builder.emit(Opcodes.RERAISE, 0);
            builder.mark(guardCleanup);
            builder.emit(Opcodes.COPY, 3);
            builder.emit(Opcodes.POP_EXCEPT);
            builder.emit(Opcodes.RERAISE, 1);
        }
        builder.mark(end);
    }

    private void compileExceptHandlers(
            Ast node, List<Object> handlers, int base, CodeBuilder.Label normalTarget) {
        builder.at(node);
        builder.emit(Opcodes.PUSH_EXC_INFO);
        // Everything from here to the last branch — the type expressions, the matches, and the
        // clause bodies that have no bound name — unwinds into one cleanup that puts the previous
        // exception back before re-raising.
        CodeBuilder.Label genericCleanup = builder.newLabel();
        CodeBuilder.Handler genericGuard =
                builder.startHandler(genericCleanup, base + 1, true);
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

            cleanups.add(new HandlerCleanup(name));
            CodeBuilder.Label cleanup = null;
            CodeBuilder.Handler clauseRange = null;
            if (name != null) {
                // A named clause clears its name on the way out, so an exception raised by the
                // body first binds None over the name and deletes it, then re-raises.
                cleanup = builder.newLabel();
                clauseRange = builder.startHandler(cleanup, base + 1, true);
            }
            block(handler.field("body"));
            if (clauseRange != null) {
                builder.endHandler(clauseRange);
            }
            cleanups.remove(cleanups.size() - 1);

            builder.at(handler);
            builder.emit(Opcodes.POP_EXCEPT);
            if (name != null) {
                clearExceptName(handler, name);
            }
            builder.at(handler);
            builder.emitJump(Opcodes.JUMP_FORWARD, normalTarget);

            if (name != null) {
                builder.mark(cleanup);
                builder.at(handler);
                clearExceptName(handler, name);
                builder.emit(Opcodes.COPY, 3);
                builder.emit(Opcodes.POP_EXCEPT);
                builder.emit(Opcodes.RERAISE, 1);
            }
            stackBase = savedBase;
            if (next != null) {
                builder.mark(next);
            }
        }
        // The no-match re-raise is outside the guard: it runs with only the exception left on the
        // stack, which the guard's stack level does not describe, and must reach an enclosing handler.
        builder.endHandler(genericGuard);
        builder.at(node);
        builder.emit(Opcodes.SWAP, 2);
        builder.emit(Opcodes.POP_EXCEPT);
        builder.emit(Opcodes.RERAISE, 0);

        builder.mark(genericCleanup);
        builder.emit(Opcodes.COPY, 3);
        builder.emit(Opcodes.POP_EXCEPT);
        builder.emit(Opcodes.RERAISE, 1);
    }

    /** Retires an {@code except ... as name} binding the way 3.14 does: store None, then delete. */
    private void clearExceptName(Ast node, String name) {
        builder.at(node);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        storeName(node, name);
        builder.at(node);
        deleteName(node, name);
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
        cleanups.add(new WithCleanup());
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
        cleanups.remove(cleanups.size() - 1);
        builder.endHandler(bodyRange);

        emitWithExit(node);
        builder.at(node);
        builder.emitJump(Opcodes.JUMP_FORWARD, end);

        builder.mark(handler);
        CodeBuilder.Label cleanup = builder.newLabel();
        CodeBuilder.Handler guard =
                builder.startHandler(cleanup, savedBase + 4, true);
        builder.at(node);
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

    private void assertStatement(Ast node) {
        expression(ast(node.field("test")));
        CodeBuilder.Label end = builder.newLabel();
        builder.at(node);
        builder.emitJump(Opcodes.POP_JUMP_IF_TRUE, end);
        builder.at(node);
        builder.emit(Opcodes.LOAD_COMMON_CONSTANT, 0);
        Ast message = ast(node.field("msg"));
        if (message == null) {
            builder.emit(Opcodes.RAISE_VARARGS, 1);
        } else {
            expression(message);
            builder.at(node);
            builder.emit(Opcodes.CALL, 0);
            builder.emit(Opcodes.RAISE_VARARGS, 1);
        }
        builder.mark(end);
    }

    private void functionDef(Ast node) {
        if (node.field("returns") != null) {
            throw refuseLater(node, "function return annotations", "5b-3");
        }
        if (node.field("type_params") != null && !seq(node.field("type_params")).isEmpty()) {
            throw refuseLater(node, "type parameters", "5b-3");
        }
        Ast arguments = ast(node.field("args"));
        refuseAnnotations(arguments);

        String name = str(node.field("name"));
        List<Object> decorators = seq(node.field("decorator_list"));
        // Decorator expressions are evaluated before the defaults, top to bottom.
        for (Object decorator : decorators) {
            expression(ast(decorator));
        }
        Symtable.Entry entry = scope.takeFunctionEntry(name, node);
        String qualName = qualifiedName(name);
        int firstLine = firstLine(node);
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
        emitFunctionValue(node, arguments, code, freeVarsOf(entry));
        // CALL 0 takes the function below as its self slot and the decorator as its callable, so
        // the decorators are applied bottom up before the result is stored.
        for (int i = 0; i < decorators.size(); i++) {
            builder.at(node);
            builder.emit(Opcodes.CALL, 0);
        }
        storeName(node, name);
    }

    private void classDef(Ast node) {
        if (node.field("type_params") != null && !seq(node.field("type_params")).isEmpty()) {
            throw refuseLater(node, "type parameters", "5b-3");
        }
        String name = str(node.field("name"));
        List<Object> decorators = seq(node.field("decorator_list"));
        for (Object decorator : decorators) {
            expression(ast(decorator));
        }

        Symtable.Entry entry = scope.takeClassEntry(name, node);
        String qualName = qualifiedName(name);
        int firstLine = firstLine(node);
        NativeCode code =
                classCode(node, entry, name, qualName, firstLine, seq(node.field("body")));

        List<Object> bases = seq(node.field("bases"));
        List<Object> keywords = seq(node.field("keywords"));
        List<String> classFree = freeVarsOf(entry);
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
        // Same CALL 0 convention as a decorated function: the class sits in the self slot.
        for (int i = 0; i < decorators.size(); i++) {
            builder.at(node);
            builder.emit(Opcodes.CALL, 0);
        }
        storeName(node, name);
    }

    private NativeCode classCode(
            Ast node,
            Symtable.Entry entry,
            String name,
            String qualName,
            int firstLine,
            List<Object> body) {
        Scope parent = scope;
        CodeBuilder outer = builder;
        Deque<Loop> outerLoops = loops;
        List<Cleanup> outerCleanups = new ArrayList<>(cleanups);
        int outerBase = stackBase;
        Scope inner = new Scope(parent, entry, qualName);
        scope = inner;
        builder = inner.builder;
        loops = new ArrayDeque<>();
        cleanups.clear();
        stackBase = 0;

        String docstring = docString(body);
        builder.at(node);
        if (!inner.freeVars.isEmpty()) {
            builder.emit(Opcodes.COPY_FREE_VARS, inner.freeVars.size());
        }
        for (String cell : inner.cellVars) {
            builder.emit(Opcodes.MAKE_CELL, inner.slot(cell));
        }
        builder.emit(Opcodes.RESUME, 0);
        builder.emit(Opcodes.LOAD_NAME, builder.addName("__name__"));
        builder.emit(Opcodes.STORE_NAME, builder.addName("__module__"));
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(qualName)));
        builder.emit(Opcodes.STORE_NAME, builder.addName("__qualname__"));
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyInt.of(firstLine)));
        builder.emit(Opcodes.STORE_NAME, builder.addName("__firstlineno__"));
        int start = 0;
        if (docstring != null) {
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(docstring)));
            builder.emit(Opcodes.STORE_NAME, builder.addName("__doc__"));
            start = 1;
        }
        for (int i = start; i < body.size(); i++) {
            statement(ast(body.get(i)));
        }

        boolean hasClassCell = inner.cellVars.contains("__class__");
        builder.at(node);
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
                        0,
                        inner.varNames,
                        inner.cellVars,
                        inner.freeVars);
        scope = parent;
        builder = outer;
        loops = outerLoops;
        cleanups.clear();
        cleanups.addAll(outerCleanups);
        stackBase = outerBase;
        return code;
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
        Scope inner = new Scope(parent, entry, qualName);
        scope = inner;
        builder = inner.builder;
        loops = new ArrayDeque<>();
        cleanups.clear();
        stackBase = 0;

        String docstring = expressionBody == null ? docString(body) : null;
        if (docstring != null) {
            builder.addConst(PyStr.of(docstring));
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
        if (generator) {
            flags |= CO_GENERATOR;
        }
        if (docstring != null) {
            flags |= CO_HAS_DOCSTRING;
        }
        builder.at(node);
        if (!inner.freeVars.isEmpty()) {
            builder.emit(Opcodes.COPY_FREE_VARS, inner.freeVars.size());
        }
        for (String cell : inner.cellVars) {
            builder.emit(Opcodes.MAKE_CELL, inner.slot(cell));
        }
        if (generator) {
            // A generator function hands a parked frame back before its body runs: the first
            // instruction builds the generator, and the POP_TOP consumes the None the call was
            // making, exactly as CPython 3.14 lays the prologue out.
            builder.emit(Opcodes.RETURN_GENERATOR);
            builder.emit(Opcodes.POP_TOP);
        }
        CodeBuilder.Handler guard = null;
        CodeBuilder.Label guardCleanup = null;
        if (generator) {
            // The whole body is guarded by the StopIteration wrapper, including the implicit
            // `return None`, so a StopIteration raised in the body becomes a RuntimeError.
            guardCleanup = builder.newLabel();
            guard = builder.startHandler(guardCleanup, 0, true);
        }
        builder.emit(Opcodes.RESUME, 0);
        if (expressionBody != null) {
            expression(expressionBody);
            builder.at(node);
            builder.emit(Opcodes.RETURN_VALUE);
        } else {
            for (int i = docstring != null ? 1 : 0; i < body.size(); i++) {
                statement(ast(body.get(i)));
            }
            builder.at(node);
            builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
            builder.emit(Opcodes.RETURN_VALUE);
        }
        if (guard != null) {
            builder.endHandler(guard);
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
                        flags,
                        inner.varNames,
                        inner.cellVars,
                        inner.freeVars);
        scope = parent;
        builder = outer;
        loops = outerLoops;
        cleanups.clear();
        cleanups.addAll(outerCleanups);
        stackBase = outerBase;
        return code;
    }

    private void emitFunctionValue(
            Ast node, Ast arguments, NativeCode code, List<String> freeVars) {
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
        if (hasDefaults) {
            for (Object value : defaults) {
                expression(ast(value));
            }
            builder.emit(Opcodes.BUILD_TUPLE, defaults.size());
        }
        if (hasKwDefaults) {
            builder.emit(Opcodes.BUILD_MAP, 0);
            for (int i = 0; i < kwDefaults.size(); i++) {
                Object value = kwDefaults.get(i);
                if (value == null) {
                    continue;
                }
                String parameter = str(ast(kwonly.get(i)).field("arg"));
                builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyStr.of(parameter)));
                expression(ast(value));
                builder.at(node);
                builder.emit(Opcodes.MAP_ADD, 1);
            }
        }
        if (hasClosure) {
            for (String free : freeVars) {
                builder.emit(Opcodes.LOAD_FAST, scope.slot(free));
            }
            builder.emit(Opcodes.BUILD_TUPLE, freeVars.size());
        }
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(code));
        builder.emit(Opcodes.MAKE_FUNCTION);
        if (hasClosure) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_CLOSURE);
        }
        if (hasKwDefaults) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_KWDEFAULTS);
        }
        if (hasDefaults) {
            builder.emit(Opcodes.SET_FUNCTION_ATTRIBUTE, SET_FUNCTION_DEFAULTS);
        }
    }

    private String qualifiedName(String name) {
        if (scope.module) {
            return name;
        }
        if (scope.classBody) {
            return scope.qualName + "." + name;
        }
        return scope.qualName + ".<locals>." + name;
    }

    private static int firstLine(Ast node) {
        List<Object> decorators = seq(node.field("decorator_list"));
        Ast first = decorators.isEmpty() ? node : ast(decorators.get(0));
        return first.lineno() < 0 ? 1 : first.lineno();
    }

    private static List<String> freeVarsOf(Symtable.Entry entry) {
        List<String> names = new ArrayList<>();
        for (Map.Entry<String, Integer> symbol : entry.symbols.entrySet()) {
            if (((symbol.getValue() >> 12) & 0xF) == Symtable.FREE) {
                names.add(symbol.getKey());
            }
        }
        return names;
    }

    private void refuseAnnotations(Ast arguments) {
        for (String field : new String[] {"posonlyargs", "args", "kwonlyargs"}) {
            for (Object parameter : seq(arguments.field(field))) {
                Ast arg = ast(parameter);
                if (arg.field("annotation") != null) {
                    throw refuseLater(arg, "parameter annotations", "5b-3");
                }
            }
        }
        for (String field : new String[] {"vararg", "kwarg"}) {
            Ast arg = ast(arguments.field(field));
            if (arg != null && arg.field("annotation") != null) {
                throw refuseLater(arg, "parameter annotations", "5b-3");
            }
        }
    }

    // ------------------------------------------------------------------
    // Targets and names
    // ------------------------------------------------------------------

    private void storeTarget(Ast target) {
        switch (target.kind()) {
            case "Name" -> storeName(target, str(target.field("id")));
            case "Attribute" -> {
                expression(ast(target.field("value")));
                builder.at(target);
                builder.emit(Opcodes.STORE_ATTR, builder.addName(str(target.field("attr"))));
            }
            case "Subscript" -> {
                expression(ast(target.field("value")));
                subscriptKey(ast(target.field("slice")));
                builder.at(target);
                builder.emit(Opcodes.STORE_SUBSCR);
            }
            case "Tuple", "List" -> unpack(target, seq(target.field("elts")));
            case "Starred" -> storeTarget(ast(target.field("value")));
            default -> throw refuse(target, "assignment to " + target.kind());
        }
    }

    private void unpack(Ast node, List<Object> elements) {
        int star = -1;
        for (int i = 0; i < elements.size(); i++) {
            if ("Starred".equals(ast(elements.get(i)).kind())) {
                star = i;
                break;
            }
        }
        builder.at(node);
        if (star < 0) {
            builder.emit(Opcodes.UNPACK_SEQUENCE, elements.size());
        } else {
            int before = star;
            int after = elements.size() - star - 1;
            builder.emit(Opcodes.UNPACK_EX, before | (after << 8));
        }
        for (Object element : elements) {
            Ast item = ast(element);
            storeTarget("Starred".equals(item.kind()) ? ast(item.field("value")) : item);
        }
    }

    private boolean fastHidden(String name) {
        return inlinedComp > 0 && fastHidden.contains(name);
    }

    private void loadFastName(String name) {
        if (scope.scopeOf(name) == Symtable.CELL) {
            builder.emit(Opcodes.LOAD_DEREF, scope.slot(name));
        } else {
            builder.emit(Opcodes.LOAD_FAST, scope.slot(name));
        }
    }

    private void loadName(Ast node, String name) {
        builder.at(node);
        int where = scope.scopeOf(name);
        if (scope.classBody && inlinedComp > 0) {
            // A class namespace is not visible inside an inlined comprehension: only the
            // comprehension's own targets and genuine free variables stay in the frame.
            if (fastHidden(name)) {
                loadFastName(name);
            } else if (where == Symtable.CELL || where == Symtable.FREE) {
                builder.emit(Opcodes.LOAD_DEREF, scope.slot(name));
            } else {
                builder.emit(Opcodes.LOAD_GLOBAL, builder.addName(name) << 1);
            }
            return;
        }
        if (scope.module || scope.classBody) {
            if (fastHidden(name)) {
                loadFastName(name);
            } else if (where == Symtable.CELL) {
                builder.emit(Opcodes.LOAD_DEREF, scope.slot(name));
            } else if (scope.classBody && where == Symtable.FREE) {
                builder.emit(Opcodes.LOAD_LOCALS);
                builder.emit(Opcodes.LOAD_FROM_DICT_OR_DEREF, scope.slot(name));
            } else if (scope.classBody && where == Symtable.GLOBAL_EXPLICIT) {
                builder.emit(Opcodes.LOAD_GLOBAL, builder.addName(name) << 1);
            } else {
                builder.emit(Opcodes.LOAD_NAME, builder.addName(name));
            }
            return;
        }
        switch (where) {
            case Symtable.LOCAL -> builder.emit(Opcodes.LOAD_FAST, scope.slot(name));
            case Symtable.CELL, Symtable.FREE ->
                    builder.emit(Opcodes.LOAD_DEREF, scope.slot(name));
            default -> builder.emit(Opcodes.LOAD_GLOBAL, builder.addName(name) << 1);
        }
    }

    private void storeName(Ast node, String name) {
        builder.at(node);
        int where = scope.scopeOf(name);
        if (fastHidden(name)) {
            if (where == Symtable.CELL) {
                builder.emit(Opcodes.STORE_DEREF, scope.slot(name));
            } else {
                builder.emit(Opcodes.STORE_FAST, scope.slot(name));
            }
            return;
        }
        if (scope.module) {
            if (where == Symtable.CELL) {
                builder.emit(Opcodes.STORE_DEREF, scope.slot(name));
            } else {
                builder.emit(Opcodes.STORE_NAME, builder.addName(name));
            }
            return;
        }
        if (scope.classBody) {
            if (where == Symtable.CELL) {
                builder.emit(Opcodes.STORE_DEREF, scope.slot(name));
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
        builder.at(node);
        int where = scope.scopeOf(name);
        if (scope.module) {
            if (where == Symtable.CELL) {
                builder.emit(Opcodes.DELETE_DEREF, scope.slot(name));
            } else {
                builder.emit(Opcodes.DELETE_NAME, builder.addName(name));
            }
            return;
        }
        if (scope.classBody) {
            if (where == Symtable.CELL) {
                builder.emit(Opcodes.DELETE_DEREF, scope.slot(name));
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

    private void expression(Ast node) {
        switch (node.kind()) {
            case "Constant" -> constant(node);
            case "Name" -> loadName(node, str(node.field("id")));
            case "BinOp" -> {
                expression(ast(node.field("left")));
                expression(ast(node.field("right")));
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
                Ast value = ast(node.field("value"));
                if (value == null) {
                    builder.at(node);
                    builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
                } else {
                    expression(value);
                }
                builder.at(node);
                builder.emit(Opcodes.YIELD_VALUE, 0);
                builder.emit(Opcodes.RESUME, 5);
            }
            case "YieldFrom" -> yieldFrom(node);
            case "Await" -> throw refuseLater(node, "await expressions", "5b-4");
            case "TemplateStr", "Interpolation" ->
                    throw refuseLater(node, "template strings", "5b-4");
            case "JoinedStr" -> joinedStr(node);
            case "FormattedValue" -> formattedValue(node);
            case "Attribute" -> {
                expression(ast(node.field("value")));
                builder.at(node);
                builder.emit(Opcodes.LOAD_ATTR, builder.addName(str(node.field("attr"))) << 1);
            }
            case "Subscript" -> {
                expression(ast(node.field("value")));
                subscriptKey(ast(node.field("slice")));
                builder.at(node);
                builder.emit(Opcodes.BINARY_OP, BinaryOp.SUBSCR_ARG);
            }
            case "List", "Tuple", "Set", "Dict" -> display(node);
            case "Starred" -> throw refuse(
                    node, "starred expressions outside calls, displays and targets");
            default -> throw refuse(node, node.kind() + " expressions");
        }
    }

    private void constant(Ast node) {
        Object value = node.field("value");
        PyObject constant;
        if (value == null) {
            constant = PyNone.INSTANCE;
        } else if (value instanceof Boolean bool) {
            constant = PyBool.of(bool);
        } else if (value instanceof BigInteger integer) {
            constant = PyInt.of(integer);
        } else if (value instanceof Double floating) {
            constant = PyFloat.of(floating);
        } else if (value instanceof String text) {
            constant = PyStr.of(text);
        } else if (value instanceof byte[] bytes) {
            constant = PyBytes.of(bytes);
        } else if (value instanceof Ast.Complex complex) {
            constant = PyComplex.of(complex.real(), complex.imag());
        } else if (value == Ast.ELLIPSIS) {
            constant = PyEllipsis.INSTANCE;
        } else {
            throw new IllegalStateException("unsupported constant " + value);
        }
        builder.at(node);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(constant));
    }

    private void lambdaDef(Ast node) {
        Ast arguments = ast(node.field("args"));
        refuseAnnotations(arguments);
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
        emitFunctionValue(node, arguments, code, freeVarsOf(entry));
    }

    /** Compiles a list/set/dict comprehension into an inlined loop, like CPython 3.14. */
    private void comprehension(Ast node) {
        List<Object> generators = seq(node.field("generators"));
        for (Object generator : generators) {
            if (Boolean.TRUE.equals(ast(generator).field("is_async"))) {
                throw refuse(node, "asynchronous comprehensions");
            }
        }
        Ast first = ast(generators.get(0));
        expression(ast(first.field("iter")));
        builder.at(node);
        builder.emit(Opcodes.GET_ITER);

        List<String> targets = new ArrayList<>();
        for (Object generator : generators) {
            collectTargetNames(ast(ast(generator).field("target")), targets);
        }
        for (String target : targets) {
            builder.emit(Opcodes.LOAD_FAST_AND_CLEAR, scope.slot(target));
            if (scope.scopeOf(target) == Symtable.CELL) {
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
        hidden.addAll(targets);
        fastHidden = hidden;
        inlinedComp++;
        comprehensionLoop(node, generators, 0, targets.size() + 1);
        inlinedComp--;
        fastHidden = saved;

        builder.emit(Opcodes.SWAP, targets.size() + 1);
        for (int i = targets.size() - 1; i >= 0; i--) {
            // CPython's STORE_FAST_MAYBE_NULL is a pseudo opcode that assembles to STORE_FAST;
            // storing the null handed back by LOAD_FAST_AND_CLEAR is what clears the slot again.
            builder.emit(Opcodes.STORE_FAST, scope.slot(targets.get(i)));
        }
    }

    private void comprehensionLoop(Ast node, List<Object> generators, int index, int depth) {
        Ast generator = ast(generators.get(index));
        CodeBuilder.Label loop = builder.newLabel();
        CodeBuilder.Label exhausted = builder.newLabel();
        CodeBuilder.Label next = builder.newLabel();
        builder.at(generator);
        builder.mark(loop);
        builder.emitJump(Opcodes.FOR_ITER, exhausted);
        storeTarget(ast(generator.field("target")));
        for (Object condition : seq(generator.field("ifs"))) {
            expression(ast(condition));
            builder.at(generator);
            builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, next);
        }
        if (index + 1 < generators.size()) {
            Ast inner = ast(generators.get(index + 1));
            expression(ast(inner.field("iter")));
            builder.at(inner);
            builder.emit(Opcodes.GET_ITER);
            comprehensionLoop(node, generators, index + 1, depth);
        } else {
            switch (node.kind()) {
                case "ListComp" -> {
                    expression(ast(node.field("elt")));
                    builder.at(node);
                    builder.emit(Opcodes.LIST_APPEND, depth);
                }
                case "SetComp" -> {
                    expression(ast(node.field("elt")));
                    builder.at(node);
                    builder.emit(Opcodes.SET_ADD, depth);
                }
                default -> {
                    expression(ast(node.field("key")));
                    expression(ast(node.field("value")));
                    builder.at(node);
                    builder.emit(Opcodes.MAP_ADD, depth);
                }
            }
        }
        builder.mark(next);
        builder.emitJump(Opcodes.JUMP_BACKWARD, loop);
        builder.mark(exhausted);
        builder.emit(Opcodes.END_FOR);
        builder.emit(Opcodes.POP_ITER);
    }

    /** Compiles a generator expression as its own generator scope, like CPython. */
    private void generatorExpression(Ast node) {
        for (Object generator : seq(node.field("generators"))) {
            if (Boolean.TRUE.equals(ast(generator).field("is_async"))) {
                throw refuseLater(node, "asynchronous comprehensions", "5b-4");
            }
        }
        Symtable.Entry entry = scope.takeFunctionEntry("genexpr", node);
        String qualName = qualifiedName("<genexpr>");
        NativeCode code = genexprCode(node, entry, qualName);
        emitFunctionValue(node, Ast.node("arguments", "posonlyargs", List.of(),
                "args", List.of(), "vararg", null, "kwonlyargs", List.of(),
                "kw_defaults", List.of(), "kwarg", null, "defaults", List.of()), code,
                freeVarsOf(entry));
        expression(ast(ast(seq(node.field("generators")).get(0)).field("iter")));
        builder.at(node);
        builder.emit(Opcodes.GET_ITER);
        builder.emit(Opcodes.CALL, 0);
    }

    private NativeCode genexprCode(Ast node, Symtable.Entry entry, String qualName) {
        List<Object> generators = seq(node.field("generators"));
        Scope parent = scope;
        CodeBuilder outer = builder;
        Deque<Loop> outerLoops = loops;
        List<Cleanup> outerCleanups = new ArrayList<>(cleanups);
        int outerBase = stackBase;
        Scope inner = new Scope(parent, entry, qualName);
        scope = inner;
        builder = inner.builder;
        loops = new ArrayDeque<>();
        cleanups.clear();
        stackBase = 0;

        int flags = CO_OPTIMIZED | CO_NEWLOCALS | CO_GENERATOR;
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
        genexprLoop(node, generators, 0);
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
                        flags,
                        inner.varNames,
                        inner.cellVars,
                        inner.freeVars);
        scope = parent;
        builder = outer;
        loops = outerLoops;
        cleanups.clear();
        cleanups.addAll(outerCleanups);
        stackBase = outerBase;
        return code;
    }

    private void genexprLoop(Ast node, List<Object> generators, int index) {
        Ast generator = ast(generators.get(index));
        CodeBuilder.Label loop = builder.newLabel();
        CodeBuilder.Label exhausted = builder.newLabel();
        CodeBuilder.Label next = builder.newLabel();
        builder.at(generator);
        builder.mark(loop);
        builder.emitJump(Opcodes.FOR_ITER, exhausted);
        storeTarget(ast(generator.field("target")));
        for (Object condition : seq(generator.field("ifs"))) {
            expression(ast(condition));
            builder.at(generator);
            builder.emitJump(Opcodes.POP_JUMP_IF_FALSE, next);
        }
        if (index + 1 < generators.size()) {
            Ast inner = ast(generators.get(index + 1));
            expression(ast(inner.field("iter")));
            builder.at(inner);
            builder.emit(Opcodes.GET_ITER);
            genexprLoop(node, generators, index + 1);
        } else {
            expression(ast(node.field("elt")));
            builder.at(node);
            builder.emit(Opcodes.YIELD_VALUE, 0);
            builder.emit(Opcodes.RESUME, 5);
            builder.emit(Opcodes.POP_TOP);
        }
        builder.mark(next);
        builder.emitJump(Opcodes.JUMP_BACKWARD, loop);
        builder.mark(exhausted);
        builder.emit(Opcodes.END_FOR);
        builder.emit(Opcodes.POP_ITER);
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
        for (Object value : values) {
            Ast part = ast(value);
            if ("Constant".equals(part.kind())) {
                constant(part);
            } else {
                formattedValue(part);
            }
        }
        if (values.size() > 1) {
            builder.at(node);
            builder.emit(Opcodes.BUILD_STRING, values.size());
        }
    }

    private void formattedValue(Ast node) {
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
            joinedStr(specification);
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
        expression(ast(node.field("operand")));
        builder.at(node);
        switch (str(ast(node.field("op")).kind())) {
            case "USub" -> builder.emit(Opcodes.UNARY_NEGATIVE);
            case "Invert" -> builder.emit(Opcodes.UNARY_INVERT);
            case "Not" -> {
                builder.emit(Opcodes.TO_BOOL);
                builder.emit(Opcodes.UNARY_NOT);
            }
            case "UAdd" -> builder.emit(Opcodes.CALL_INTRINSIC_1, INTRINSIC_UNARY_POSITIVE);
            default -> throw refuse(node, "unary operator " + ast(node.field("op")).kind());
        }
    }

    private void boolOp(Ast node) {
        List<Object> values = seq(node.field("values"));
        boolean conjunction = "And".equals(ast(node.field("op")).kind());
        CodeBuilder.Label end = builder.newLabel();
        expression(ast(values.get(0)));
        for (int i = 1; i < values.size(); i++) {
            builder.at(node);
            builder.emit(Opcodes.COPY, 1);
            builder.emit(Opcodes.TO_BOOL);
            builder.emitJump(
                    conjunction ? Opcodes.POP_JUMP_IF_FALSE : Opcodes.POP_JUMP_IF_TRUE, end);
            builder.emit(Opcodes.POP_TOP);
            expression(ast(values.get(i)));
        }
        builder.mark(end);
    }

    private void compare(Ast node) {
        List<Object> ops = seq(node.field("ops"));
        List<Object> comparators = seq(node.field("comparators"));
        expression(ast(node.field("left")));
        if (ops.size() == 1) {
            expression(ast(comparators.get(0)));
            builder.at(node);
            comparison(ast(ops.get(0)));
            return;
        }
        CodeBuilder.Label cleanup = builder.newLabel();
        CodeBuilder.Label end = builder.newLabel();
        for (int i = 0; i < ops.size(); i++) {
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

    private void call(Ast node) {
        expression(ast(node.field("func")));
        List<Object> args = seq(node.field("args"));
        List<Object> keywords = seq(node.field("keywords"));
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
        builder.at(node);
        builder.emit(Opcodes.PUSH_NULL);
        if (!expands) {
            for (Object arg : args) {
                expression(ast(arg));
            }
            if (keywords.isEmpty()) {
                builder.at(node);
                builder.emit(Opcodes.CALL, args.size());
            } else {
                for (Object keyword : keywords) {
                    expression(ast(ast(keyword).field("value")));
                }
                builder.at(node);
                builder.emit(
                        Opcodes.LOAD_CONST, builder.addConst(keywordNames(keywords)));
                builder.emit(Opcodes.CALL_KW, args.size() + keywords.size());
            }
            return;
        }
        builder.at(node);
        builder.emit(Opcodes.BUILD_LIST, 0);
        for (Object arg : args) {
            Ast item = ast(arg);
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
        if (keywords.isEmpty()) {
            // CALL_FUNCTION_EX reads a null keyword slot, not None: the runtime checks Java null
            // before it checks the mapping type.
            builder.emit(Opcodes.PUSH_NULL);
        } else {
            builder.emit(Opcodes.BUILD_MAP, 0);
            for (Object keyword : keywords) {
                Ast item = ast(keyword);
                if (item.field("arg") == null) {
                    expression(ast(item.field("value")));
                    builder.at(item);
                    builder.emit(Opcodes.DICT_UPDATE, 1);
                } else {
                    builder.emit(
                            Opcodes.LOAD_CONST, builder.addConst(PyStr.of(str(item.field("arg")))));
                    expression(ast(item.field("value")));
                    builder.at(item);
                    builder.emit(Opcodes.MAP_ADD, 1);
                }
            }
        }
        builder.emit(Opcodes.CALL_FUNCTION_EX, keywords.isEmpty() ? 0 : 1);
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
        switch (node.kind()) {
            case "List" -> {
                builder.at(node);
                builder.emit(Opcodes.BUILD_LIST, 0);
                for (Object element : elements) {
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
                for (Object element : elements) {
                    starred |= "Starred".equals(ast(element).kind());
                }
                if (!starred) {
                    for (Object element : elements) {
                        expression(ast(element));
                    }
                    builder.at(node);
                    builder.emit(Opcodes.BUILD_TUPLE, elements.size());
                } else {
                    builder.at(node);
                    builder.emit(Opcodes.BUILD_LIST, 0);
                    for (Object element : elements) {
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
                        expression(ast(values.get(i)));
                        builder.at(node);
                        builder.emit(Opcodes.DICT_UPDATE, 1);
                    } else {
                        expression(ast(keys.get(i)));
                        expression(ast(values.get(i)));
                        builder.at(node);
                        builder.emit(Opcodes.MAP_ADD, 1);
                    }
                }
            }
            default -> throw refuse(node, node.kind() + " displays");
        }
    }

    /** Pushes the subscript key: an ordinary expression, or a slice object. */
    private void subscriptKey(Ast slice) {
        if (!"Slice".equals(slice.kind())) {
            expression(slice);
            return;
        }
        Ast lower = ast(slice.field("lower"));
        Ast upper = ast(slice.field("upper"));
        Ast step = ast(slice.field("step"));
        loadOrNone(lower, slice);
        loadOrNone(upper, slice);
        builder.at(slice);
        if (step == null) {
            builder.emit(Opcodes.BUILD_SLICE, 2);
        } else {
            expression(step);
            builder.emit(Opcodes.BUILD_SLICE, 3);
        }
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
        for (Object statement : seq(body)) {
            statement(ast(statement));
        }
    }

    private CompileError refuse(Ast node, String construct) {
        return new CompileError(construct + " is not implemented until slice 5b", node, fileName);
    }

    private CompileError refuseLater(Ast node, String construct, String slice) {
        return new CompileError(
                construct + " is not implemented until slice " + slice, node, fileName);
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
}
