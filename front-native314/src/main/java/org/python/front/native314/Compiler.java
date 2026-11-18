package org.python.front.native314;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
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
    private static final int CO_HAS_DOCSTRING = 0x4000000;

    private static final int SET_FUNCTION_DEFAULTS = 1;
    private static final int SET_FUNCTION_KWDEFAULTS = 2;
    private static final int SET_FUNCTION_CLOSURE = 8;

    private static final int INTRINSIC_LIST_TO_TUPLE = 6;
    private static final int INTRINSIC_UNARY_POSITIVE = 5;

    /** One scope's code, its symbol entry and the slot each local gets. */
    private final class Scope {
        final Scope parent;
        final Symtable.Entry entry;
        final boolean module;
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
            this.qualName = qualName;
            collectSymbols();
        }

        private void collectSymbols() {
            if (module) {
                return;
            }
            varNames.addAll(entry.varnames);
            for (Map.Entry<String, Integer> symbol : entry.symbols.entrySet()) {
                String name = symbol.getKey();
                int scope = (symbol.getValue() >> 12) & 0xF;
                if (scope == Symtable.LOCAL) {
                    if (!varNames.contains(name)) {
                        varNames.add(name);
                    }
                } else if (scope == Symtable.CELL) {
                    cellVars.add(name);
                } else if (scope == Symtable.FREE) {
                    freeVars.add(name);
                }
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
    }

    private static final class Loop {
        final CodeBuilder.Label breakLabel;
        final CodeBuilder.Label continueLabel;

        Loop(CodeBuilder.Label breakLabel, CodeBuilder.Label continueLabel) {
            this.breakLabel = breakLabel;
            this.continueLabel = continueLabel;
        }
    }

    private final String fileName;
    private Scope scope;
    private CodeBuilder builder;
    private Deque<Loop> loops = new ArrayDeque<>();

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
            case "Return" -> {
                Ast value = ast(node.field("value"));
                if (value == null) {
                    builder.at(node);
                    builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
                } else {
                    expression(value);
                }
                builder.at(node);
                builder.emit(Opcodes.RETURN_VALUE);
            }
            case "Global", "Nonlocal" -> {
                // The symbol table already resolved every use; the declaration emits nothing.
            }
            case "Assert" -> assertStatement(node);
            case "FunctionDef" -> functionDef(node);
            case "Break" -> {
                if (loops.isEmpty()) {
                    throw new IllegalStateException("break outside a loop");
                }
                builder.at(node);
                builder.emitJump(Opcodes.JUMP_FORWARD, loops.peek().breakLabel);
            }
            case "Continue" -> {
                if (loops.isEmpty()) {
                    throw new IllegalStateException("continue outside a loop");
                }
                builder.at(node);
                builder.emitJump(Opcodes.JUMP_BACKWARD, loops.peek().continueLabel);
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
            throw refuse(node, "annotated assignment");
        }
        if (node.field("value") == null) {
            throw refuse(node, "annotated assignment without a value");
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
        loops.push(new Loop(end, loop));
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
        storeTarget(ast(node.field("target")));
        loops.push(new Loop(end, loop));
        block(node.field("body"));
        loops.pop();
        builder.at(node);
        builder.emitJump(Opcodes.JUMP_BACKWARD, loop);
        builder.mark(exhausted);
        builder.emit(Opcodes.END_FOR);
        builder.emit(Opcodes.POP_ITER);
        block(node.field("orelse"));
        builder.mark(end);
    }

    private void assertStatement(Ast node) {
        expression(ast(node.field("test")));
        CodeBuilder.Label end = builder.newLabel();
        builder.at(node);
        builder.emitJump(Opcodes.POP_JUMP_IF_TRUE, end);
        builder.at(node);
        builder.emit(
                Opcodes.LOAD_GLOBAL, (builder.addName("AssertionError") << 1) | 1);
        Ast message = ast(node.field("msg"));
        if (message == null) {
            builder.emit(Opcodes.CALL, 0);
        } else {
            expression(message);
            builder.at(node);
            builder.emit(Opcodes.CALL, 1);
        }
        builder.at(node);
        builder.emit(Opcodes.RAISE_VARARGS, 1);
        builder.mark(end);
    }

    private void functionDef(Ast node) {
        if (node.field("decorator_list") != null
                && !seq(node.field("decorator_list")).isEmpty()) {
            throw refuse(node, "decorators");
        }
        if (node.field("returns") != null) {
            throw refuse(node, "function return annotations");
        }
        if (node.field("type_params") != null && !seq(node.field("type_params")).isEmpty()) {
            throw refuse(node, "type parameters");
        }
        Ast arguments = ast(node.field("args"));
        refuseAnnotations(arguments);
        List<Object> posonly = seq(arguments.field("posonlyargs"));
        List<Object> positional = seq(arguments.field("args"));
        List<Object> kwonly = seq(arguments.field("kwonlyargs"));
        Ast vararg = ast(arguments.field("vararg"));
        Ast kwarg = ast(arguments.field("kwarg"));
        int argCount = posonly.size() + positional.size();
        int posOnlyCount = posonly.size();
        int kwOnlyCount = kwonly.size();

        String name = str(node.field("name"));
        Symtable.Entry entry = scope.takeFunctionEntry(name, node);

        Scope parent = scope;
        CodeBuilder outer = builder;
        Deque<Loop> outerLoops = loops;
        String qualName =
                parent.module ? name : parent.qualName + ".<locals>." + name;
        Scope inner = new Scope(parent, entry, qualName);
        scope = inner;
        builder = inner.builder;
        loops = new ArrayDeque<>();

        List<Object> body = seq(node.field("body"));
        String docstring = docString(body);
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
        if (!parent.module) {
            flags |= CO_NESTED;
        }
        if (docstring != null) {
            flags |= CO_HAS_DOCSTRING;
        }
        int firstLine = node.lineno() < 0 ? 1 : node.lineno();
        builder.at(node);
        if (!inner.freeVars.isEmpty()) {
            builder.emit(Opcodes.COPY_FREE_VARS, inner.freeVars.size());
        }
        for (String cell : inner.cellVars) {
            builder.emit(Opcodes.MAKE_CELL, inner.slot(cell));
        }
        builder.emit(Opcodes.RESUME, 0);
        for (int i = docstring != null ? 1 : 0; i < body.size(); i++) {
            statement(ast(body.get(i)));
        }
        builder.at(node);
        builder.emit(Opcodes.LOAD_CONST, builder.addConst(PyNone.INSTANCE));
        builder.emit(Opcodes.RETURN_VALUE);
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
        boolean hasClosure = !inner.freeVars.isEmpty();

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
            for (String free : inner.freeVars) {
                builder.emit(Opcodes.LOAD_FAST, parent.slot(free));
            }
            builder.emit(Opcodes.BUILD_TUPLE, inner.freeVars.size());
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
        storeName(node, name);
    }

    private void refuseAnnotations(Ast arguments) {
        for (String field : new String[] {"posonlyargs", "args", "kwonlyargs"}) {
            for (Object parameter : seq(arguments.field(field))) {
                Ast arg = ast(parameter);
                if (arg.field("annotation") != null) {
                    throw refuse(arg, "parameter annotations");
                }
            }
        }
        for (String field : new String[] {"vararg", "kwarg"}) {
            Ast arg = ast(arguments.field(field));
            if (arg != null && arg.field("annotation") != null) {
                throw refuse(arg, "parameter annotations");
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

    private void loadName(Ast node, String name) {
        builder.at(node);
        if (scope.module) {
            builder.emit(Opcodes.LOAD_NAME, builder.addName(name));
            return;
        }
        switch (scope.scopeOf(name)) {
            case Symtable.LOCAL -> builder.emit(Opcodes.LOAD_FAST, scope.slot(name));
            case Symtable.CELL, Symtable.FREE ->
                    builder.emit(Opcodes.LOAD_DEREF, scope.slot(name));
            default -> builder.emit(Opcodes.LOAD_GLOBAL, builder.addName(name) << 1);
        }
    }

    private void storeName(Ast node, String name) {
        builder.at(node);
        if (scope.module) {
            builder.emit(Opcodes.STORE_NAME, builder.addName(name));
            return;
        }
        switch (scope.scopeOf(name)) {
            case Symtable.LOCAL -> builder.emit(Opcodes.STORE_FAST, scope.slot(name));
            case Symtable.CELL, Symtable.FREE ->
                    builder.emit(Opcodes.STORE_DEREF, scope.slot(name));
            default -> builder.emit(Opcodes.STORE_GLOBAL, builder.addName(name));
        }
    }

    private void deleteName(Ast node, String name) {
        builder.at(node);
        if (scope.module) {
            builder.emit(Opcodes.DELETE_NAME, builder.addName(name));
            return;
        }
        switch (scope.scopeOf(name)) {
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
            if ("GeneratorExp".equals(ast(arg).kind())) {
                throw refuse(ast(arg), "generator expression arguments");
            }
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
