package org.python.front.native314;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The CPython 3.14 symbol table builder, ported from {@code Python/symtable.c}.
 *
 * <p>The two passes are kept apart exactly like the C code: {@link #visit} walks the AST and fills
 * every scope entry, {@link #analyze} resolves the raw flags into the scope bits that
 * {@code _symtable} exposes. The output text is the same line protocol the Stage A driver writes
 * ({@code B}/{@code S}/{@code V} lines), so it can be compared byte for byte with
 * {@code _symtable.symtable}.
 *
 * <p>Known divergence (named on purpose): when free variables are propagated into a scope, the C
 * code inserts them by iterating a {@code set}, whose order depends on the interpreter's string
 * hashing (and therefore on {@code PYTHONHASHSEED}). This port keeps the insertion order it built,
 * so the relative order of names whose only bits are {@code FREE << 12} is ours, not CPython's.
 * Everything else — child order, {@code varnames}, and the position of every other symbol — is
 * reproducible, and the differential test compares those exactly.
 */
public final class Symtable {

    // _Py_block_ty
    static final int FUNCTION_BLOCK = 0;
    static final int CLASS_BLOCK = 1;
    static final int MODULE_BLOCK = 2;
    static final int ANNOTATION_BLOCK = 3;
    static final int TYPE_ALIAS_BLOCK = 4;
    static final int TYPE_PARAMETERS_BLOCK = 5;
    static final int TYPE_VARIABLE_BLOCK = 6;

    // _Py_comprehension_ty
    static final int NO_COMPREHENSION = 0;
    static final int LIST_COMPREHENSION = 1;
    static final int DICT_COMPREHENSION = 2;
    static final int SET_COMPREHENSION = 3;
    static final int GENERATOR_EXPRESSION = 4;

    // Include/symtable.h
    static final int DEF_GLOBAL = 0x1;
    static final int DEF_LOCAL = 0x2;
    static final int DEF_PARAM = 0x4;
    static final int DEF_NONLOCAL = 0x8;
    static final int USE = 0x10;
    static final int DEF_FREE_CLASS = 0x40;
    static final int DEF_IMPORT = 0x80;
    static final int DEF_ANNOT = 0x100;
    static final int DEF_COMP_ITER = 0x200;
    static final int DEF_TYPE_PARAM = 0x400;
    static final int DEF_COMP_CELL = 0x800;

    static final int DEF_BOUND = DEF_LOCAL | DEF_PARAM | DEF_IMPORT;

    static final int SCOPE_OFFSET = 12;
    static final int LOCAL = 1;
    static final int GLOBAL_EXPLICIT = 2;
    static final int GLOBAL_IMPLICIT = 3;
    static final int FREE = 4;
    static final int CELL = 5;

    private static final String SYNTAX_ERROR = "SyntaxError";

    /** A source span; columns are UTF-8 byte offsets, like AST positions. */
    record Loc(int lineno, int col, int endLineno, int endCol) {
        static Loc of(Ast node) {
            return new Loc(node.lineno(), node.colOffset(), node.endLineno(), node.endColOffset());
        }
    }

    private record Directive(String name, Loc loc) {
    }

    static final class Entry {
        final int type;
        final String name;
        final int lineno;
        final Loc loc;
        boolean nested;
        boolean generator;
        boolean coroutine;
        boolean annotationsUsed;
        /** Whether this annotation block belongs to a function whose signature has annotations. */
        boolean signatureAnnotations;
        boolean varargs;
        boolean varkeywords;
        boolean returnsValue;
        boolean needsClassClosure;
        boolean needsClassdict;
        boolean hasConditionalAnnotations;
        boolean inConditionalBlock;
        boolean inUnevaluatedAnnotation;
        boolean compInlined;
        boolean compIterTarget;
        boolean canSeeClassScope;
        boolean hasDocstring;
        boolean method;
        int comprehension = NO_COMPREHENSION;
        int compIterExpr;
        String scopeInfo;
        Set<String> mangledNames;
        /** The annotation scope this scope's own {@code AnnAssign} statements write into. */
        Entry annotationBlock;
        /**
         * For a function entry, the annotation block its signature produced in the enclosing scope.
         *
         * <p>Kept apart from {@link #annotationBlock}: under {@code from __future__ import
         * annotations} the block is never appended to the enclosing scope's children, so the
         * compiler cannot find it by position.
         */
        Entry functionAnnotations;
        final LinkedHashMap<String, Integer> symbols = new LinkedHashMap<>();
        final List<String> varnames = new ArrayList<>();
        /**
         * Names an inlined comprehension binds here but that this block otherwise reaches as a
         * global. CPython gives the target its own fast local anyway, so the loop's writes stay
         * inside the comprehension; this list tells the compiler to reserve one.
         */
        final List<String> shadowTargets = new ArrayList<>();
        /**
         * Names whose only binding is an inlined comprehension's iteration target, mapped to the
         * scope they keep outside the loop. The loop writes a hidden fast local and restores the
         * name afterwards, so an ordinary read still sees the enclosing binding — a global, here.
         */
        final Map<String, Integer> compTargetOuter = new LinkedHashMap<>();
        final List<Entry> children = new ArrayList<>();
        final List<Directive> directives = new ArrayList<>();

        Entry(int type, String name, Loc loc) {
            this.type = type;
            this.name = name;
            this.loc = loc;
            this.lineno = loc.lineno();
        }
    }

    private final String filename;
    private final List<Entry> stack = new ArrayList<>();
    private Entry cur;
    private Entry global;
    private Entry top;
    private String priv;
    private final boolean futureAnnotations;
    private final Loc futureLoc;
    private final boolean allowTopLevelAwait;

    private Symtable(Ast module, String filename, int flags) {
        this.filename = filename;
        Future future = scanFuture(module);
        this.futureAnnotations = (flags & CO_FUTURE_ANNOTATIONS) != 0 || future.annotations;
        this.futureLoc = future.loc;
        this.allowTopLevelAwait = (flags & CO_ALLOW_TOP_LEVEL_AWAIT) != 0;
    }

    /** {@code CO_FUTURE_ANNOTATIONS}, the flag {@code compile()} can pass instead of an import. */
    static final int CO_FUTURE_ANNOTATIONS = 0x1000000;

    /** {@code PyCF_ALLOW_TOP_LEVEL_AWAIT}: a module body may await, async for and async with. */
    static final int CO_ALLOW_TOP_LEVEL_AWAIT = 0x2000;

    /** Builds the symbol table for a {@code Module}, {@code Expression} or {@code Interactive} root. */
    public static Symtable build(Ast module, String filename) {
        return build(module, filename, 0);
    }

    /** Builds the symbol table, seeding future features from the caller's compile flags. */
    public static Symtable build(Ast module, String filename, int flags) {
        Symtable st = new Symtable(module, filename, flags);
        st.top = st.enterBlock("top", MODULE_BLOCK, new Loc(0, 0, 0, 0));
        if (module.kind().equals("Expression")) {
            st.visitExpr(ast(module.field("body")));
        } else if (module.kind().equals("Module")) {
            List<Object> body = seq(module.field("body"));
            if (docString(body) != null) {
                st.cur.hasDocstring = true;
            }
            for (Object s : body) {
                st.visitStmt(ast(s));
            }
        } else if (module.kind().equals("Interactive")) {
            // `single` input is still a module scope, but its leading string is an expression to be
            // echoed, not a docstring, so nothing is marked here.
            for (Object s : seq(module.field("body"))) {
                st.visitStmt(ast(s));
            }
        } else {
            throw new IllegalArgumentException("unsupported root " + module.kind());
        }
        st.exitBlock();
        st.analyze();
        return st;
    }

    /** Whether {@code from __future__ import annotations} governs this compilation unit. */
    public boolean futureAnnotations() {
        return futureAnnotations;
    }

    /** The module scope entry (type {@code ModuleBlock}, name {@code top}). */
    public Entry top() {
        return top;
    }

    /** The {@code B}/{@code S}/{@code V} line protocol consumed by {@code _symtable}. */
    public String text() {
        StringBuilder sb = new StringBuilder();
        write(top, sb);
        return sb.toString();
    }

    private static void write(Entry e, StringBuilder sb) {
        sb.append("B\t").append(e.type).append('\t').append(e.lineno).append('\t')
                .append(e.nested ? 1 : 0).append('\t').append(b64(e.name)).append('\t')
                .append(e.symbols.size()).append('\t').append(e.varnames.size()).append('\t')
                .append(e.children.size()).append('\n');
        for (Map.Entry<String, Integer> s : e.symbols.entrySet()) {
            sb.append("S\t").append(b64(s.getKey())).append('\t').append(s.getValue()).append('\n');
        }
        for (String v : e.varnames) {
            sb.append("V\t").append(b64(v)).append('\n');
        }
        for (Entry c : e.children) {
            write(c, sb);
        }
    }

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------
    // Future features (Python/future.c)
    // ------------------------------------------------------------------

    private static final class Future {
        boolean annotations;
        Loc loc = new Loc(-1, -1, -1, -1);
    }

    private Future scanFuture(Ast module) {
        Future fut = new Future();
        // `compile(..., 'single')` parses an `Interactive` root, whose body is a statement list just
        // like a module's; the reference accepts a leading future import there too.
        if (!module.kind().equals("Module") && !module.kind().equals("Interactive")) {
            return fut;
        }
        List<Object> body = seq(module.field("body"));
        int start = docString(body) != null ? 1 : 0;
        for (int i = start; i < body.size(); i++) {
            Ast s = ast(body.get(i));
            if (!isFutureImport(s)) {
                break;
            }
            for (Object o : seq(s.field("names"))) {
                Ast a = ast(o);
                String name = (String) a.field("name");
                switch (name) {
                    case "nested_scopes", "generators", "division", "absolute_import",
                         "with_statement", "print_function", "unicode_literals",
                         "barry_as_FLUFL", "generator_stop" -> {
                        // Accepted; nothing in the symbol table depends on them.
                    }
                    case "annotations" -> fut.annotations = true;
                    case "braces" -> throw error(SYNTAX_ERROR,
                            "not a chance", Loc.of(a));
                    default -> throw error(SYNTAX_ERROR,
                            String.format("future feature %.100s is not defined", name),
                            Loc.of(a));
                }
            }
            fut.loc = Loc.of(s);
        }
        return fut;
    }

    private static boolean isFutureImport(Ast s) {
        if (!s.kind().equals("ImportFrom")) {
            return false;
        }
        Object module = s.field("module");
        Object level = s.field("level");
        int lvl = level instanceof Integer i ? i : 0;
        return "__future__".equals(module) && lvl == 0;
    }

    /** {@code _PyAST_GetDocString}: first statement is a string expression, or {@code null}. */
    private static String docString(List<Object> body) {
        if (body.isEmpty()) {
            return null;
        }
        Ast first = ast(body.get(0));
        if (!first.kind().equals("Expr")) {
            return null;
        }
        Ast value = ast(first.field("value"));
        if (!value.kind().equals("Constant")) {
            return null;
        }
        Object c = value.field("value");
        return c instanceof String s ? s : null;
    }

    // ------------------------------------------------------------------
    // Entries
    // ------------------------------------------------------------------

    private static boolean isFunctionLike(Entry e) {
        return e.type == FUNCTION_BLOCK || e.type == TYPE_ALIAS_BLOCK
                || e.type == TYPE_VARIABLE_BLOCK || e.type == ANNOTATION_BLOCK
                || e.type == TYPE_PARAMETERS_BLOCK;
    }

    private Entry newEntry(String name, int type, Loc loc) {
        Entry ste = new Entry(type, name, loc);
        ste.nested = cur != null && (cur.nested || isFunctionLike(cur));
        ste.method = cur != null && cur.type == CLASS_BLOCK && type == FUNCTION_BLOCK;
        return ste;
    }

    private void enterExisting(Entry ste, boolean addToChildren) {
        stack.add(ste);
        Entry prev = cur;
        if (prev != null) {
            ste.compIterExpr = prev.compIterExpr;
        }
        if (prev != null && prev.mangledNames != null && ste.type != CLASS_BLOCK) {
            ste.mangledNames = prev.mangledNames;
        }
        cur = ste;
        if (futureAnnotations && ste.type == ANNOTATION_BLOCK) {
            return;
        }
        if (ste.type == MODULE_BLOCK) {
            global = ste;
        }
        if (addToChildren && prev != null) {
            prev.children.add(ste);
        }
    }

    private Entry enterBlock(String name, int type, Loc loc) {
        Entry ste = newEntry(name, type, loc);
        enterExisting(ste, true);
        if (type == ANNOTATION_BLOCK || type == TYPE_VARIABLE_BLOCK || type == TYPE_ALIAS_BLOCK) {
            addDef(".format", DEF_PARAM, loc);
            addDef(".format", USE, loc);
        }
        return ste;
    }

    private void exitBlock() {
        cur = null;
        if (!stack.isEmpty()) {
            stack.remove(stack.size() - 1);
            if (!stack.isEmpty()) {
                cur = stack.get(stack.size() - 1);
            }
        }
    }

    // ------------------------------------------------------------------
    // Names, mangling, definitions
    // ------------------------------------------------------------------

    private static String maybeMangle(String privateObj, Entry ste, String name) {
        if (ste.mangledNames != null && !ste.mangledNames.contains(name)) {
            return name;
        }
        return mangle(privateObj, name);
    }

    /** {@code _Py_Mangle}. */
    static String mangle(String privateObj, String ident) {
        int len = ident.length();
        if (privateObj == null || len < 2 || ident.charAt(0) != '_' || ident.charAt(1) != '_') {
            return ident;
        }
        if (ident.charAt(len - 1) == '_' && ident.charAt(len - 2) == '_') {
            return ident;
        }
        if (ident.indexOf('.') >= 0) {
            return ident;
        }
        int ipriv = 0;
        while (ipriv < privateObj.length() && privateObj.charAt(ipriv) == '_') {
            ipriv++;
        }
        if (ipriv == privateObj.length()) {
            return ident;
        }
        return "_" + privateObj.substring(ipriv) + ident;
    }

    private int lookupEntry(Entry ste, String name) {
        return ste.symbols.getOrDefault(maybeMangle(priv, ste, name), 0);
    }

    private int lookup(String name) {
        return lookupEntry(cur, name);
    }

    private void addDef(String name, int flag, Loc loc) {
        addDefCtx(name, flag, loc, flag == USE ? "Load" : "Store");
    }

    private void addDefCtx(String name, int flag, Loc loc, String ctx) {
        if ((flag & (DEF_PARAM | DEF_LOCAL | DEF_IMPORT)) != 0) {
            checkName(name, loc, ctx);
        }
        if ((flag & DEF_TYPE_PARAM) != 0 && cur.mangledNames != null) {
            cur.mangledNames.add(name);
        }
        addDefHelper(name, flag, cur, loc);
    }

    private void addDefHelper(String name, int flag, Entry ste, Loc loc) {
        String mangled = maybeMangle(priv, cur, name);
        Integer existing = ste.symbols.get(mangled);
        int val;
        if (existing != null) {
            if ((flag & DEF_PARAM) != 0 && (existing & DEF_PARAM) != 0) {
                throw error(SYNTAX_ERROR,
                        String.format("duplicate argument '%s' in function definition", name), loc);
            }
            if ((flag & DEF_TYPE_PARAM) != 0 && (existing & DEF_TYPE_PARAM) != 0) {
                throw error(SYNTAX_ERROR, String.format("duplicate type parameter '%s'", name), loc);
            }
            val = existing | flag;
        } else {
            val = flag;
        }
        if (ste.compIterTarget) {
            if ((val & (DEF_GLOBAL | DEF_NONLOCAL)) != 0) {
                throw error(SYNTAX_ERROR, String.format(
                        "comprehension inner loop cannot rebind assignment expression target '%s'",
                        name), loc);
            }
            val |= DEF_COMP_ITER;
        }
        ste.symbols.put(mangled, val);

        if ((flag & DEF_PARAM) != 0) {
            ste.varnames.add(mangled);
        } else if ((flag & DEF_GLOBAL) != 0) {
            int g = global.symbols.getOrDefault(mangled, 0) | flag;
            global.symbols.put(mangled, g);
        }
    }

    private void checkName(String name, Loc loc, String ctx) {
        if (!name.equals("__debug__")) {
            return;
        }
        if (ctx == null || ctx.equals("Store")) {
            throw error(SYNTAX_ERROR, "cannot assign to __debug__", loc);
        } else if (ctx.equals("Del")) {
            throw error(SYNTAX_ERROR, "cannot delete __debug__", loc);
        }
    }

    private static String ctxName(Ast node) {
        Object ctx = node.field("ctx");
        return ctx == null ? null : ast(ctx).kind();
    }

    private void recordDirective(String name, Loc loc) {
        cur.directives.add(new Directive(maybeMangle(priv, cur, name), loc));
    }

    private ParseError error(String type, String msg, Loc loc) {
        // SET_ERROR_LOCATION uses the AST's UTF-8 byte columns and adds one; it does not convert
        // to character columns, and the reference shows the raw byte column in SyntaxError.offset.
        return new ParseError(type, msg, loc.lineno(), loc.col() + 1, loc.endLineno(),
                loc.endCol() + 1, null, filename);
    }

    private ParseError errorAtDirective(Entry ste, String name, String msg) {
        for (Directive d : ste.directives) {
            if (d.name().equals(name)) {
                return error(SYNTAX_ERROR, msg, d.loc());
            }
        }
        throw new IllegalStateException("missing directive for " + name);
    }

    // ------------------------------------------------------------------
    // Analysis (second pass)
    // ------------------------------------------------------------------

    private void analyze() {
        analyzeBlock(top, null, new LinkedHashSet<>(), new LinkedHashSet<>(),
                new LinkedHashSet<>(), null);
    }

    private static Set<String> copy(Set<String> src) {
        return src == null ? null : new LinkedHashSet<>(src);
    }

    private Set<String> analyzeChildBlock(Entry entry, Set<String> bound, Set<String> free,
                                          Set<String> globalNames, Set<String> typeParams,
                                          Entry classEntry) {
        Set<String> tempBound = copy(bound);
        Set<String> tempFree = copy(free);
        Set<String> tempGlobal = copy(globalNames);
        Set<String> tempTypeParams = copy(typeParams);
        analyzeBlock(entry, tempBound, tempFree, tempGlobal, tempTypeParams, classEntry);
        return tempFree;
    }

    private void analyzeBlock(Entry ste, Set<String> bound, Set<String> free,
                              Set<String> globalNames, Set<String> typeParams,
                              Entry classEntry) {
        Set<String> local = new LinkedHashSet<>();
        Map<String, Integer> scopes = new LinkedHashMap<>();
        Set<String> newglobal = new LinkedHashSet<>();
        Set<String> newfree = new LinkedHashSet<>();
        Set<String> newbound = new LinkedHashSet<>();
        Set<String> inlinedCells = new LinkedHashSet<>();

        if (ste.type == CLASS_BLOCK) {
            newglobal.addAll(globalNames);
            if (bound != null) {
                newbound.addAll(bound);
            }
        }

        for (Map.Entry<String, Integer> sym : List.copyOf(ste.symbols.entrySet())) {
            analyzeName(ste, scopes, sym.getKey(), sym.getValue(), bound, local, free,
                    globalNames, typeParams, classEntry);
        }

        if (ste.type != CLASS_BLOCK) {
            if (isFunctionLike(ste)) {
                newbound.addAll(local);
            }
            if (bound != null) {
                newbound.addAll(bound);
            }
            newglobal.addAll(globalNames);
        } else {
            newbound.add("__class__");
            newbound.add("__classdict__");
            newbound.add("__conditional_annotations__");
        }

        for (Entry entry : ste.children) {
            Entry newClassEntry = null;
            if (entry.canSeeClassScope) {
                if (ste.type == CLASS_BLOCK) {
                    newClassEntry = ste;
                } else if (classEntry != null) {
                    newClassEntry = classEntry;
                }
            }
            boolean inlineComp = entry.comprehension != NO_COMPREHENSION
                    && !entry.generator && !ste.canSeeClassScope;
            Set<String> childFree = analyzeChildBlock(entry, newbound, newfree, newglobal,
                    typeParams, newClassEntry);
            if (inlineComp) {
                inlineComprehension(ste, entry, scopes, childFree, inlinedCells);
                entry.compInlined = true;
            }
            newfree.addAll(childFree);
        }

        for (int i = ste.children.size() - 1; i >= 0; i--) {
            Entry entry = ste.children.get(i);
            if (entry.compInlined) {
                ste.children.remove(i);
                ste.children.addAll(i, entry.children);
            }
        }

        if (isFunctionLike(ste)) {
            for (Map.Entry<String, Integer> sym : ste.symbols.entrySet()) {
                String name = sym.getKey();
                if ((sym.getValue() & DEF_COMP_ITER) != 0 && !local.contains(name)
                        && scopes.get(name) == LOCAL) {
                    // The only reason this name looks local is an inlined comprehension's target.
                    // Outside that loop it is still a global, which is what the reference's
                    // temporary symbol swap leaves behind.
                    ste.compTargetOuter.put(name, GLOBAL_IMPLICIT);
                }
            }
            analyzeCells(scopes, newfree, inlinedCells);
        } else if (ste.type == CLASS_BLOCK) {
            dropClassFree(ste, newfree);
        }

        updateSymbols(ste, scopes, bound, newfree, inlinedCells,
                ste.type == CLASS_BLOCK || ste.canSeeClassScope);
        free.addAll(newfree);
    }

    private void analyzeName(Entry ste, Map<String, Integer> scopes, String name, int flags,
                             Set<String> bound, Set<String> local, Set<String> free,
                             Set<String> globalNames, Set<String> typeParams, Entry classEntry) {
        if ((flags & DEF_GLOBAL) != 0) {
            if ((flags & DEF_NONLOCAL) != 0) {
                throw errorAtDirective(ste, name,
                        String.format("name '%s' is nonlocal and global", name));
            }
            scopes.put(name, GLOBAL_EXPLICIT);
            globalNames.add(name);
            if (bound != null) {
                bound.remove(name);
            }
            return;
        }
        if ((flags & DEF_NONLOCAL) != 0) {
            if (bound == null) {
                throw errorAtDirective(ste, name,
                        "nonlocal declaration not allowed at module level");
            }
            if (!bound.contains(name)) {
                throw errorAtDirective(ste, name,
                        String.format("no binding for nonlocal '%s' found", name));
            }
            if (typeParams.contains(name)) {
                throw errorAtDirective(ste, name, String.format(
                        "nonlocal binding not allowed for type parameter '%s'", name));
            }
            scopes.put(name, FREE);
            free.add(name);
            return;
        }
        if ((flags & DEF_BOUND) != 0) {
            scopes.put(name, LOCAL);
            local.add(name);
            globalNames.remove(name);
            if ((flags & DEF_TYPE_PARAM) != 0) {
                typeParams.add(name);
            } else {
                typeParams.remove(name);
            }
            return;
        }
        if (classEntry != null) {
            int classFlags = classEntry.symbols.getOrDefault(name, 0);
            if ((classFlags & DEF_GLOBAL) != 0) {
                scopes.put(name, GLOBAL_EXPLICIT);
                return;
            }
            if ((classFlags & DEF_BOUND) != 0 && (classFlags & DEF_NONLOCAL) == 0) {
                scopes.put(name, GLOBAL_IMPLICIT);
                return;
            }
        }
        if (bound != null && bound.contains(name)) {
            scopes.put(name, FREE);
            free.add(name);
            return;
        }
        scopes.put(name, GLOBAL_IMPLICIT);
    }

    private static void analyzeCells(Map<String, Integer> scopes, Set<String> free,
                                     Set<String> inlinedCells) {
        for (Map.Entry<String, Integer> e : scopes.entrySet()) {
            if (e.getValue() != LOCAL) {
                continue;
            }
            String name = e.getKey();
            if (!free.contains(name) && !inlinedCells.contains(name)) {
                continue;
            }
            e.setValue(CELL);
            free.remove(name);
        }
    }

    private static void dropClassFree(Entry ste, Set<String> free) {
        if (free.remove("__class__")) {
            ste.needsClassClosure = true;
        }
        if (free.remove("__classdict__")) {
            ste.needsClassdict = true;
        }
        if (free.remove("__conditional_annotations__")) {
            ste.hasConditionalAnnotations = true;
        }
    }

    private static void updateSymbols(Entry ste, Map<String, Integer> scopes, Set<String> bound,
                                      Set<String> free, Set<String> inlinedCells,
                                      boolean classflag) {
        for (Map.Entry<String, Integer> e : ste.symbols.entrySet()) {
            String name = e.getKey();
            int flags = e.getValue();
            if (inlinedCells.contains(name)) {
                flags |= DEF_COMP_CELL;
            }
            Integer scope = scopes.get(name);
            if (scope == null) {
                throw new IllegalStateException("no scope for symbol " + name);
            }
            e.setValue(flags | (scope << SCOPE_OFFSET));
        }
        for (String name : List.copyOf(free)) {
            Integer existing = ste.symbols.get(name);
            if (existing != null) {
                if (classflag) {
                    ste.symbols.put(name, existing | DEF_FREE_CLASS);
                }
                continue;
            }
            if (bound != null && !bound.contains(name)) {
                continue;
            }
            ste.symbols.put(name, FREE << SCOPE_OFFSET);
        }
    }

    private void inlineComprehension(Entry ste, Entry comp, Map<String, Integer> scopes,
                                     Set<String> compFree, Set<String> inlinedCells) {
        boolean removeClass = false;
        boolean removeClassdict = false;
        boolean removeConditional = false;
        for (Map.Entry<String, Integer> e : comp.symbols.entrySet()) {
            String name = e.getKey();
            int compFlags = e.getValue();
            if ((compFlags & DEF_PARAM) != 0) {
                continue;
            }
            int scope = (compFlags >> SCOPE_OFFSET) & 0xF;
            int onlyFlags = compFlags & ((1 << SCOPE_OFFSET) - 1);
            if (scope == CELL || (onlyFlags & DEF_COMP_CELL) != 0) {
                inlinedCells.add(name);
            }
            boolean existing = ste.symbols.containsKey(name);
            if (scope == FREE && ste.type == CLASS_BLOCK
                    && (name.equals("__class__") || name.equals("__classdict__")
                    || name.equals("__conditional_annotations__"))) {
                scope = GLOBAL_IMPLICIT;
                boolean childNeedsFree = isFreeInAnyChild(comp, name);
                if (!childNeedsFree) {
                    compFree.remove(name);
                }
                if (name.equals("__class__")) {
                    removeClass = true;
                } else if (name.equals("__conditional_annotations__")) {
                    removeConditional = true;
                } else {
                    removeClassdict = true;
                }
            }
            if (!existing) {
                ste.symbols.put(name, onlyFlags);
                scopes.put(name, scope);
            } else {
                int flags = ste.symbols.get(name);
                // Propagate uses of enclosing bindings, but not class locals,
                // which are not visible to comprehensions. (3.14.10)
                if (scope == FREE && ste.type != CLASS_BLOCK
                        && (compFlags & USE) != 0 && (flags & USE) == 0) {
                    ste.symbols.put(name, flags | USE);
                    flags |= USE;
                }
                if ((flags & DEF_BOUND) != 0 && ste.type != CLASS_BLOCK) {
                    if (!isFreeInAnyChild(comp, name)) {
                        compFree.remove(name);
                    }
                }
            }
            if ((onlyFlags & DEF_COMP_ITER) != 0) {
                Integer parentScope = scopes.get(name);
                // A target this block only sees as a global still gets a fast local of its own:
                // CPython's inlined loop writes to it and restores the global afterwards. A
                // nonlocal target cannot be shadowed here because a localsplus entry carries one
                // name and this runtime keys its slots by name; that gap is named in the
                // hard-wall list.
                if (parentScope != null && parentScope != LOCAL && parentScope != CELL
                        && parentScope != FREE && !ste.shadowTargets.contains(name)) {
                    ste.shadowTargets.add(name);
                }
            }
        }
        if (removeClass) {
            comp.symbols.remove("__class__");
        }
        if (removeClassdict) {
            comp.symbols.remove("__classdict__");
        }
        if (removeConditional) {
            comp.symbols.remove("__conditional_annotations__");
        }
    }

    private static boolean isFreeInAnyChild(Entry entry, String name) {
        for (Entry child : entry.children) {
            int symbol = child.symbols.getOrDefault(name, 0);
            if (((symbol >> SCOPE_OFFSET) & 0xF) == FREE) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // First pass: the AST visitor
    // ------------------------------------------------------------------

    private static Ast ast(Object o) {
        return (Ast) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> seq(Object o) {
        return o == null ? List.of() : (List<Object>) o;
    }

    private static String str(Object o) {
        return (String) o;
    }

    private void visitStmt(Ast s) {
        switch (s.kind()) {
            case "FunctionDef", "AsyncFunctionDef" -> visitFunctionDef(s);
            case "ClassDef" -> visitClassDef(s);
            case "Return" -> {
                Object v = s.field("value");
                if (v != null) {
                    visitExpr(ast(v));
                    cur.returnsValue = true;
                }
            }
            case "Delete" -> visitSeqExpr(s.field("targets"));
            case "Assign" -> {
                visitSeqExpr(s.field("targets"));
                visitExpr(ast(s.field("value")));
            }
            case "TypeAlias" -> visitTypeAlias(s);
            case "AugAssign" -> {
                visitExpr(ast(s.field("target")));
                visitExpr(ast(s.field("value")));
            }
            case "AnnAssign" -> visitAnnAssign(s);
            case "For" -> {
                visitExpr(ast(s.field("target")));
                visitExpr(ast(s.field("iter")));
                conditional(() -> {
                    visitSeqStmt(s.field("body"));
                    visitSeqStmt(s.field("orelse"));
                });
            }
            case "AsyncFor" -> {
                if (allowsTopLevelAwait()) {
                    cur.coroutine = true;
                }
                raiseIfNotCoroutine("'async for' outside async function", Loc.of(s));
                visitExpr(ast(s.field("target")));
                visitExpr(ast(s.field("iter")));
                conditional(() -> {
                    visitSeqStmt(s.field("body"));
                    visitSeqStmt(s.field("orelse"));
                });
            }
            case "While" -> {
                visitExpr(ast(s.field("test")));
                conditional(() -> {
                    visitSeqStmt(s.field("body"));
                    visitSeqStmt(s.field("orelse"));
                });
            }
            case "If" -> {
                visitExpr(ast(s.field("test")));
                conditional(() -> {
                    visitSeqStmt(s.field("body"));
                    visitSeqStmt(s.field("orelse"));
                });
            }
            case "With" -> conditional(() -> {
                visitSeqWithitem(s.field("items"));
                visitSeqStmt(s.field("body"));
            });
            case "AsyncWith" -> {
                if (allowsTopLevelAwait()) {
                    cur.coroutine = true;
                }
                raiseIfNotCoroutine("'async with' outside async function", Loc.of(s));
                conditional(() -> {
                    visitSeqWithitem(s.field("items"));
                    visitSeqStmt(s.field("body"));
                });
            }
            case "Match" -> {
                visitExpr(ast(s.field("subject")));
                conditional(() -> {
                    for (Object c : seq(s.field("cases"))) {
                        visitMatchCase(ast(c));
                    }
                });
            }
            case "Raise" -> {
                Object exc = s.field("exc");
                if (exc != null) {
                    visitExpr(ast(exc));
                    Object cause = s.field("cause");
                    if (cause != null) {
                        visitExpr(ast(cause));
                    }
                }
            }
            case "Try", "TryStar" -> conditional(() -> {
                visitSeqStmt(s.field("body"));
                for (Object h : seq(s.field("handlers"))) {
                    visitExcepthandler(ast(h));
                }
                visitSeqStmt(s.field("orelse"));
                visitSeqStmt(s.field("finalbody"));
            });
            case "Assert" -> {
                visitExpr(ast(s.field("test")));
                Object msg = s.field("msg");
                if (msg != null) {
                    visitExpr(ast(msg));
                }
            }
            case "Import" -> {
                for (Object a : seq(s.field("names"))) {
                    visitAlias(ast(a));
                }
            }
            case "ImportFrom" -> {
                for (Object a : seq(s.field("names"))) {
                    visitAlias(ast(a));
                }
                checkImportFrom(s);
            }
            case "Global" -> {
                for (Object n : seq(s.field("names"))) {
                    visitGlobalOrNonlocal(str(n), DEF_GLOBAL, s);
                }
            }
            case "Nonlocal" -> {
                for (Object n : seq(s.field("names"))) {
                    visitGlobalOrNonlocal(str(n), DEF_NONLOCAL, s);
                }
            }
            case "Expr" -> visitExpr(ast(s.field("value")));
            case "Pass", "Break", "Continue" -> {
            }
            default -> throw new IllegalStateException("unvisited statement " + s.kind());
        }
    }

    private void visitFunctionDef(Ast s) {
        String name = str(s.field("name"));
        addDef(name, DEF_LOCAL, Loc.of(s));
        Ast args = ast(s.field("args"));
        visitSeqExpr(args.field("defaults"));
        visitSeqWithNull(args.field("kw_defaults"));
        visitSeqExpr(s.field("decorator_list"));
        List<Object> typeParams = seq(s.field("type_params"));
        boolean generic = !typeParams.isEmpty();
        if (generic) {
            // The type-parameter block inherits the enclosing private name; the reference does not
            // switch it to the function's name, so the function's parameters and body keep the
            // mangling of the class they are written in.
            enterTypeParamBlock(name, true, hasKwonlyDefaults(args), s.kind(), Loc.of(s));
            visitSeqTypeParam(typeParams);
        }
        Entry ste = newEntry(name, FUNCTION_BLOCK, Loc.of(s));
        ste.hasDocstring = docString(seq(s.field("body"))) != null;
        if (s.kind().equals("AsyncFunctionDef")) {
            ste.coroutine = true;
        }
        visitAnnotations(s, args, s.field("returns"), ste);
        enterExisting(ste, true);
        visitArguments(args);
        visitSeqStmt(s.field("body"));
        exitBlock();
        if (generic) {
            exitBlock();
        }
    }

    private static boolean hasKwonlyDefaults(Ast args) {
        for (Object d : seq(args.field("kw_defaults"))) {
            if (d != null) {
                return true;
            }
        }
        return false;
    }

    private void visitClassDef(Ast s) {
        String name = str(s.field("name"));
        addDef(name, DEF_LOCAL, Loc.of(s));
        visitSeqExpr(s.field("decorator_list"));
        String saved = priv;
        List<Object> typeParams = seq(s.field("type_params"));
        boolean generic = !typeParams.isEmpty();
        if (generic) {
            enterTypeParamBlock(name, false, false, "ClassDef", Loc.of(s));
            priv = name;
            cur.mangledNames = new LinkedHashSet<>();
            visitSeqTypeParam(typeParams);
        }
        visitSeqExpr(s.field("bases"));
        checkKeywords(s.field("keywords"));
        visitSeqKeyword(s.field("keywords"));
        enterBlock(name, CLASS_BLOCK, Loc.of(s));
        priv = name;
        if (generic) {
            addDef("__type_params__", DEF_LOCAL, Loc.of(s));
            addDef(".type_params", USE, Loc.of(s));
        }
        if (docString(seq(s.field("body"))) != null) {
            cur.hasDocstring = true;
        }
        visitSeqStmt(s.field("body"));
        exitBlock();
        if (generic) {
            exitBlock();
        }
        priv = saved;
    }

    private void visitTypeAlias(Ast s) {
        Ast nameNode = ast(s.field("name"));
        visitExpr(nameNode);
        String name = str(nameNode.field("id"));
        boolean isInClass = cur.type == CLASS_BLOCK;
        List<Object> typeParams = seq(s.field("type_params"));
        boolean generic = !typeParams.isEmpty();
        if (generic) {
            enterTypeParamBlock(name, false, false, "TypeAlias", Loc.of(s));
            visitSeqTypeParam(typeParams);
        }
        enterBlock(name, TYPE_ALIAS_BLOCK, Loc.of(s));
        cur.canSeeClassScope = isInClass;
        if (isInClass) {
            addDef("__classdict__", USE, Loc.of(ast(s.field("value"))));
        }
        visitExpr(ast(s.field("value")));
        exitBlock();
        if (generic) {
            exitBlock();
        }
    }

    private void visitAnnAssign(Ast s) {
        cur.annotationsUsed = true;
        Ast target = ast(s.field("target"));
        Object simpleObj = s.field("simple");
        boolean simple = simpleObj instanceof Integer i ? i != 0 : Boolean.TRUE.equals(simpleObj);
        Ast annotation = ast(s.field("annotation"));
        Object value = s.field("value");
        if (target.kind().equals("Name")) {
            String id = str(target.field("id"));
            int curFlags = lookup(id);
            if ((curFlags & (DEF_GLOBAL | DEF_NONLOCAL)) != 0 && cur != global && simple) {
                throw error(SYNTAX_ERROR, String.format(
                        "annotated name '%s' can't be %s", id,
                        (curFlags & DEF_GLOBAL) != 0 ? "global" : "nonlocal"), Loc.of(s));
            }
            if (simple) {
                addDef(id, DEF_ANNOT | DEF_LOCAL, Loc.of(target));
            } else if (value != null) {
                addDef(id, DEF_LOCAL, Loc.of(target));
            }
        } else {
            visitExpr(target);
        }
        visitAnnotation(annotation);
        if (value != null) {
            visitExpr(ast(value));
        }
    }

    private void visitGlobalOrNonlocal(String name, int flag, Ast s) {
        int curFlags = lookup(name);
        Loc loc = Loc.of(s);
        if ((curFlags & (DEF_PARAM | DEF_LOCAL | USE | DEF_ANNOT)) != 0) {
            String type = (curFlags & DEF_PARAM) != 0
                    ? "name '%s' is parameter and %s"
                    : (curFlags & USE) != 0
                            ? "name '%s' is used prior to %s declaration"
                            : (curFlags & DEF_ANNOT) != 0
                                    ? "annotated name '%s' can't be %s"
                                    : "name '%s' is assigned to before %s declaration";
            String kind = flag == DEF_GLOBAL ? "global" : "nonlocal";
            throw error(SYNTAX_ERROR, String.format(type, name, kind), loc);
        }
        addDef(name, flag, loc);
        recordDirective(name, loc);
    }

    private void checkImportFrom(Ast s) {
        if (!isFutureImport(s)) {
            return;
        }
        if (s.lineno() > futureLoc.lineno()
                || (s.lineno() == futureLoc.endLineno()
                        && s.colOffset() > futureLoc.endCol())) {
            throw error(SYNTAX_ERROR,
                    "from __future__ imports must occur at the beginning of the file", Loc.of(s));
        }
    }

    private void visitAlias(Ast a) {
        String name = str(a.field("name"));
        Object asname = a.field("asname");
        String storeName = asname != null ? str(asname) : name;
        int dot = storeName.indexOf('.');
        if (dot > 0) {
            storeName = storeName.substring(0, dot);
        }
        if (!name.equals("*")) {
            addDef(storeName, DEF_IMPORT, Loc.of(a));
        } else if (cur.type != MODULE_BLOCK) {
            throw error(SYNTAX_ERROR, "import * only allowed at module level", Loc.of(a));
        }
    }

    private void conditional(Runnable body) {
        // Nested conditionals restore the statement they were written in: an `if` inside a `try`
        // leaves the rest of the `try` body conditional too.
        boolean saved = cur.inConditionalBlock;
        cur.inConditionalBlock = true;
        try {
            body.run();
        } finally {
            cur.inConditionalBlock = saved;
        }
    }

    private void enterTypeParamBlock(String name, boolean hasDefaults,
                                     boolean hasKwonlyDefaults, String kind, Loc loc) {
        int currentType = cur.type;
        enterBlock(name, TYPE_PARAMETERS_BLOCK, loc);
        if (currentType == CLASS_BLOCK) {
            cur.canSeeClassScope = true;
            addDef("__classdict__", USE, loc);
        }
        if (kind.equals("ClassDef")) {
            addDef(".type_params", DEF_LOCAL, loc);
            addDef(".type_params", USE, loc);
            addDef(".generic_base", DEF_LOCAL, loc);
            addDef(".generic_base", USE, loc);
        }
        if (hasDefaults) {
            addDef(".defaults", DEF_PARAM, loc);
        }
        if (hasKwonlyDefaults) {
            addDef(".kwdefaults", DEF_PARAM, loc);
        }
    }

    private void visitTypeParam(Ast tp) {
        String name = str(tp.field("name"));
        addDef(name, DEF_TYPE_PARAM | DEF_LOCAL, Loc.of(tp));
        Object bound = tp.field("bound");
        String info = null;
        if (bound != null) {
            info = ast(bound).kind().equals("Tuple") ? "a TypeVar constraint" : "a TypeVar bound";
        }
        visitBoundOrDefault(bound, name, tp, info);
        if (tp.kind().equals("TypeVar")) {
            visitBoundOrDefault(tp.field("default_value"), name, tp, "a TypeVar default");
        } else if (tp.kind().equals("TypeVarTuple")) {
            visitBoundOrDefault(tp.field("default_value"), name, tp, "a TypeVarTuple default");
        } else if (tp.kind().equals("ParamSpec")) {
            visitBoundOrDefault(tp.field("default_value"), name, tp, "a ParamSpec default");
        }
    }

    private void visitBoundOrDefault(Object e, String name, Ast tp, String info) {
        if (name.equals("__classdict__")) {
            throw error(SYNTAX_ERROR, String.format(
                    "reserved name '%s' cannot be used for type parameter", name), Loc.of(tp));
        }
        if (e == null) {
            return;
        }
        Loc loc = Loc.of(ast(e));
        boolean isInClass = cur.canSeeClassScope;
        enterBlock(name, TYPE_VARIABLE_BLOCK, loc);
        cur.canSeeClassScope = isInClass;
        if (isInClass) {
            addDef("__classdict__", USE, loc);
        }
        cur.scopeInfo = info;
        visitExpr(ast(e));
        exitBlock();
    }

    private void visitArguments(Ast a) {
        visitParams(a.field("posonlyargs"));
        visitParams(a.field("args"));
        visitParams(a.field("kwonlyargs"));
        Object vararg = a.field("vararg");
        if (vararg != null) {
            addParam(ast(vararg));
            cur.varargs = true;
        }
        Object kwarg = a.field("kwarg");
        if (kwarg != null) {
            addParam(ast(kwarg));
            cur.varkeywords = true;
        }
    }

    private void visitParams(Object list) {
        for (Object o : seq(list)) {
            addParam(ast(o));
        }
    }

    private void addParam(Ast arg) {
        addDef(str(arg.field("arg")), DEF_PARAM, Loc.of(arg));
    }

    private void visitArgsAnnotations(Object list) {
        for (Object o : seq(list)) {
            Ast arg = ast(o);
            Object annotation = arg.field("annotation");
            if (annotation != null) {
                cur.annotationsUsed = true;
                visitExpr(ast(annotation));
            }
        }
    }

    private void visitAnnotations(Ast s, Ast args, Object returns, Entry function) {
        // CPython allocates an annotation block for every function, but only a signature with
        // annotations makes the compiler build an annotate function; the flag says which.
        boolean signature = hasSignatureAnnotation(args, returns);
        boolean isInClass = cur.canSeeClassScope;
        int currentType = cur.type;
        enterBlock("__annotate__", ANNOTATION_BLOCK, Loc.of(s));
        // The signature's annotation block belongs to the enclosing scope: its expressions are
        // evaluated there, and the function entry's own `annotationBlock` stays free for the
        // annotation scopes that `AnnAssign` statements in the body create.
        function.functionAnnotations = cur;
        cur.signatureAnnotations = signature;
        if (isInClass || currentType == CLASS_BLOCK) {
            cur.canSeeClassScope = true;
            addDef("__classdict__", USE, Loc.of(s));
        }
        visitArgsAnnotations(args.field("posonlyargs"));
        visitArgsAnnotations(args.field("args"));
        Object vararg = args.field("vararg");
        if (vararg != null && ast(vararg).field("annotation") != null) {
            cur.annotationsUsed = true;
            visitExpr(ast(ast(vararg).field("annotation")));
        }
        Object kwarg = args.field("kwarg");
        if (kwarg != null && ast(kwarg).field("annotation") != null) {
            cur.annotationsUsed = true;
            visitExpr(ast(ast(kwarg).field("annotation")));
        }
        visitArgsAnnotations(args.field("kwonlyargs"));
        if (returns != null) {
            cur.annotationsUsed = true;
            visitExpr(ast(returns));
        }
        exitBlock();
    }

    /** Whether any parameter or the return value carries an annotation. */
    private static boolean hasSignatureAnnotation(Ast args, Object returns) {
        if (returns != null) {
            return true;
        }
        for (String field : new String[] {"posonlyargs", "args", "kwonlyargs"}) {
            for (Object raw : seq(args.field(field))) {
                if (ast(raw).field("annotation") != null) {
                    return true;
                }
            }
        }
        for (String field : new String[] {"vararg", "kwarg"}) {
            Object raw = args.field(field);
            if (raw != null && ast(raw).field("annotation") != null) {
                return true;
            }
        }
        return false;
    }

    private void visitAnnotation(Ast annotation) {
        boolean isUnevaluated = cur.type == FUNCTION_BLOCK;
        if (((cur.type == CLASS_BLOCK && cur.inConditionalBlock) || cur.type == MODULE_BLOCK)
                && !cur.hasConditionalAnnotations) {
            cur.hasConditionalAnnotations = true;
            addDef("__conditional_annotations__", USE, Loc.of(annotation));
        }
        Entry parent = cur;
        if (parent.annotationBlock == null) {
            int currentType = parent.type;
            enterBlock("__annotate__", ANNOTATION_BLOCK, Loc.of(annotation));
            parent.annotationBlock = cur;
            if (currentType == CLASS_BLOCK && !futureAnnotations) {
                cur.canSeeClassScope = true;
                parent.needsClassdict = true;
                addDef("__classdict__", USE, Loc.of(annotation));
            }
        } else {
            enterExisting(parent.annotationBlock, false);
        }
        if (isUnevaluated) {
            cur.inUnevaluatedAnnotation = true;
        }
        visitExpr(annotation);
        if (isUnevaluated) {
            cur.inUnevaluatedAnnotation = false;
        }
        exitBlock();
    }

    private void visitComprehension(Ast c) {
        cur.compIterTarget = true;
        visitExpr(ast(c.field("target")));
        cur.compIterTarget = false;
        cur.compIterExpr++;
        visitExpr(ast(c.field("iter")));
        cur.compIterExpr--;
        visitSeqExpr(c.field("ifs"));
        if (bool(c.field("is_async"))) {
            cur.coroutine = true;
        }
    }

    private static boolean bool(Object o) {
        return o instanceof Boolean b ? b : o instanceof Integer i && i != 0;
    }

    private void visitComprehensionTail(Object gens, int start) {
        List<Object> list = seq(gens);
        for (int i = start; i < list.size(); i++) {
            visitComprehension(ast(list.get(i)));
        }
    }

    private void handleComprehension(Ast e, String scopeName, Object gens, Ast elt, Ast value,
                                     int kind, boolean isGenerator) {
        List<Object> list = seq(gens);
        Ast outer = ast(list.get(0));
        cur.compIterExpr++;
        visitExpr(ast(outer.field("iter")));
        cur.compIterExpr--;
        enterBlock(scopeName, FUNCTION_BLOCK, Loc.of(e));
        cur.comprehension = kind;
        if (bool(outer.field("is_async"))) {
            cur.coroutine = true;
        }
        implicitArg(0);
        cur.compIterTarget = true;
        visitExpr(ast(outer.field("target")));
        cur.compIterTarget = false;
        visitSeqExpr(outer.field("ifs"));
        visitComprehensionTail(gens, 1);
        if (value != null) {
            visitExpr(value);
        }
        visitExpr(elt);
        cur.generator = isGenerator;
        boolean isAsync = cur.coroutine && !isGenerator;
        exitBlock();
        if (isAsync && !(cur.type == FUNCTION_BLOCK && cur.coroutine)
                && cur.comprehension == NO_COMPREHENSION && !allowsTopLevelAwait()) {
            throw error(SYNTAX_ERROR,
                    "asynchronous comprehension outside of an asynchronous function", Loc.of(e));
        }
        if (isAsync) {
            cur.coroutine = true;
        }
    }

    private void implicitArg(int pos) {
        addDef("." + pos, DEF_PARAM, cur.loc);
    }

    private void visitExpr(Ast e) {
        switch (e.kind()) {
            case "NamedExpr" -> {
                raiseIfForbiddenScope("named expression", e);
                if (cur.compIterExpr > 0) {
                    throw error(SYNTAX_ERROR,
                            "assignment expression cannot be used in a comprehension iterable "
                                    + "expression", Loc.of(e));
                }
                if (cur.comprehension != NO_COMPREHENSION) {
                    Ast target = ast(e.field("target"));
                    extendNamedExprScope(target, Loc.of(target));
                }
                visitExpr(ast(e.field("value")));
                visitExpr(ast(e.field("target")));
            }
            case "BoolOp" -> visitSeqExpr(e.field("values"));
            case "BinOp" -> {
                visitExpr(ast(e.field("left")));
                visitExpr(ast(e.field("right")));
            }
            case "UnaryOp" -> visitExpr(ast(e.field("operand")));
            case "Lambda" -> {
                Ast a = ast(e.field("args"));
                visitSeqExpr(a.field("defaults"));
                visitSeqWithNull(a.field("kw_defaults"));
                enterBlock("lambda", FUNCTION_BLOCK, Loc.of(e));
                visitArguments(a);
                visitExpr(ast(e.field("body")));
                exitBlock();
            }
            case "IfExp" -> {
                visitExpr(ast(e.field("test")));
                visitExpr(ast(e.field("body")));
                visitExpr(ast(e.field("orelse")));
            }
            case "Dict" -> {
                visitSeqWithNull(e.field("keys"));
                visitSeqExpr(e.field("values"));
            }
            case "Set" -> visitSeqExpr(e.field("elts"));
            case "ListComp" -> handleComprehension(e, "listcomp", e.field("generators"),
                    ast(e.field("elt")), null, LIST_COMPREHENSION, false);
            case "SetComp" -> handleComprehension(e, "setcomp", e.field("generators"),
                    ast(e.field("elt")), null, SET_COMPREHENSION, false);
            case "DictComp" -> handleComprehension(e, "dictcomp", e.field("generators"),
                    ast(e.field("key")), ast(e.field("value")), DICT_COMPREHENSION, false);
            case "GeneratorExp" -> handleComprehension(e, "genexpr", e.field("generators"),
                    ast(e.field("elt")), null, GENERATOR_EXPRESSION, true);
            case "Await" -> {
                raiseIfForbiddenScope("await expression", e);
                if (!allowsTopLevelAwait()) {
                    if (!isFunctionLike(cur)) {
                        throw error(SYNTAX_ERROR, "'await' outside function", Loc.of(e));
                    }
                    if (!(cur.type == FUNCTION_BLOCK && cur.coroutine)
                            && cur.comprehension == NO_COMPREHENSION) {
                        throw error(SYNTAX_ERROR, "'await' outside async function", Loc.of(e));
                    }
                }
                visitExpr(ast(e.field("value")));
                cur.coroutine = true;
            }
            case "Yield" -> {
                raiseIfForbiddenScope("yield expression", e);
                Object v = e.field("value");
                if (v != null) {
                    visitExpr(ast(v));
                }
                cur.generator = true;
                if (cur.comprehension != NO_COMPREHENSION) {
                    throw error(SYNTAX_ERROR, yieldInsideComprehension(cur.comprehension),
                            Loc.of(e));
                }
            }
            case "YieldFrom" -> {
                raiseIfForbiddenScope("yield expression", e);
                visitExpr(ast(e.field("value")));
                cur.generator = true;
                if (cur.comprehension != NO_COMPREHENSION) {
                    throw error(SYNTAX_ERROR, yieldInsideComprehension(cur.comprehension),
                            Loc.of(e));
                }
            }
            case "Compare" -> {
                visitExpr(ast(e.field("left")));
                visitSeqExpr(e.field("comparators"));
            }
            case "Call" -> {
                visitExpr(ast(e.field("func")));
                visitSeqExpr(e.field("args"));
                checkKeywords(e.field("keywords"));
                visitSeqKeyword(e.field("keywords"));
            }
            case "FormattedValue", "Interpolation" -> {
                visitExpr(ast(e.field("value")));
                Object spec = e.field("format_spec");
                if (spec != null) {
                    visitExpr(ast(spec));
                }
            }
            case "JoinedStr", "TemplateStr" -> visitSeqExpr(e.field("values"));
            case "Constant" -> {
            }
            case "Attribute" -> {
                checkName(str(e.field("attr")), Loc.of(e), ctxName(e));
                visitExpr(ast(e.field("value")));
            }
            case "Subscript" -> {
                visitExpr(ast(e.field("value")));
                visitExpr(ast(e.field("slice")));
            }
            case "Starred" -> visitExpr(ast(e.field("value")));
            case "Name" -> {
                if (!cur.inUnevaluatedAnnotation) {
                    String id = str(e.field("id"));
                    String ctx = ctxName(e);
                    addDefCtx(id, ctx != null && ctx.equals("Load") ? USE : DEF_LOCAL,
                            Loc.of(e), ctx);
                    if (ctx != null && ctx.equals("Load") && isFunctionLike(cur)
                            && id.equals("super")) {
                        addDef("__class__", USE, Loc.of(e));
                    }
                }
            }
            case "List", "Tuple" -> visitSeqExpr(e.field("elts"));
            case "Slice" -> {
                Object lower = e.field("lower");
                if (lower != null) {
                    visitExpr(ast(lower));
                }
                Object upper = e.field("upper");
                if (upper != null) {
                    visitExpr(ast(upper));
                }
                Object step = e.field("step");
                if (step != null) {
                    visitExpr(ast(step));
                }
            }
            default -> throw new IllegalStateException("unvisited expression " + e.kind());
        }
    }

    /**
     * Mirrors {@code symtable_raise_if_annotation_block}: the constructs that need an
     * enclosing function are refused inside the four kinds of deferred-evaluation scope.
     */
    private void raiseIfForbiddenScope(String what, Ast e) {
        switch (cur.type) {
            case ANNOTATION_BLOCK -> throw error(SYNTAX_ERROR,
                    what + " cannot be used within an annotation", Loc.of(e));
            case TYPE_VARIABLE_BLOCK -> throw error(SYNTAX_ERROR,
                    what + " cannot be used within " + cur.scopeInfo, Loc.of(e));
            case TYPE_ALIAS_BLOCK -> throw error(SYNTAX_ERROR,
                    what + " cannot be used within a type alias", Loc.of(e));
            case TYPE_PARAMETERS_BLOCK -> throw error(SYNTAX_ERROR,
                    what + " cannot be used within the definition of a generic", Loc.of(e));
            default -> {
            }
        }
    }

    private static String yieldInsideComprehension(int kind) {
        return switch (kind) {
            case LIST_COMPREHENSION -> "'yield' inside list comprehension";
            case SET_COMPREHENSION -> "'yield' inside set comprehension";
            case DICT_COMPREHENSION -> "'yield' inside dict comprehension";
            default -> "'yield' inside generator expression";
        };
    }

    private void extendNamedExprScope(Ast target, Loc loc) {
        String name = str(target.field("id"));
        for (int i = stack.size() - 1; i >= 0; i--) {
            Entry ste = stack.get(i);
            if (ste.comprehension != NO_COMPREHENSION) {
                int flags = lookupEntry(ste, name);
                if ((flags & DEF_COMP_ITER) != 0 && (flags & DEF_LOCAL) != 0) {
                    throw error(SYNTAX_ERROR, String.format(
                            "assignment expression cannot rebind comprehension iteration "
                                    + "variable '%s'", name), loc);
                }
                continue;
            }
            if (ste.type == FUNCTION_BLOCK) {
                int local = lookupEntry(ste, name);
                if ((local & DEF_GLOBAL) != 0) {
                    addDef(name, DEF_GLOBAL, loc);
                } else {
                    addDef(name, DEF_NONLOCAL, loc);
                }
                recordDirective(name, loc);
                addDefHelper(name, DEF_LOCAL, ste, loc);
                return;
            }
            if (ste.type == MODULE_BLOCK) {
                addDef(name, DEF_GLOBAL, loc);
                recordDirective(name, loc);
                addDefHelper(name, DEF_GLOBAL, ste, loc);
                return;
            }
            if (ste.type == CLASS_BLOCK) {
                throw error(SYNTAX_ERROR,
                        "assignment expression within a comprehension cannot be used in a "
                                + "class body", loc);
            }
            if (ste.type == TYPE_PARAMETERS_BLOCK) {
                throw error(SYNTAX_ERROR,
                        "assignment expression within a comprehension cannot be used within "
                                + "the definition of a generic", loc);
            }
            if (ste.type == TYPE_VARIABLE_BLOCK) {
                throw error(SYNTAX_ERROR,
                        "assignment expression within a comprehension cannot be used in a "
                                + "TypeVar bound", loc);
            }
            if (ste.type == TYPE_ALIAS_BLOCK) {
                throw error(SYNTAX_ERROR,
                        "assignment expression within a comprehension cannot be used in a "
                                + "type alias", loc);
            }
        }
        throw new IllegalStateException("no scope for named expression");
    }

    private void visitSeqStmt(Object list) {
        for (Object o : seq(list)) {
            visitStmt(ast(o));
        }
    }

    private void visitSeqExpr(Object list) {
        for (Object o : seq(list)) {
            visitExpr(ast(o));
        }
    }

    private void visitSeqWithNull(Object list) {
        for (Object o : seq(list)) {
            if (o != null) {
                visitExpr(ast(o));
            }
        }
    }

    private void visitSeqTypeParam(Object list) {
        for (Object o : seq(list)) {
            visitTypeParam(ast(o));
        }
    }

    private void visitSeqKeyword(Object list) {
        for (Object o : seq(list)) {
            Ast k = ast(o);
            Object value = k.field("value");
            if (value != null) {
                visitExpr(ast(value));
            }
        }
    }

    private void visitSeqWithitem(Object list) {
        for (Object o : seq(list)) {
            Ast item = ast(o);
            visitExpr(ast(item.field("context_expr")));
            Object optional = item.field("optional_vars");
            if (optional != null) {
                visitExpr(ast(optional));
            }
        }
    }

    private void visitExcepthandler(Ast h) {
        Object type = h.field("type");
        if (type != null) {
            visitExpr(ast(type));
        }
        Object name = h.field("name");
        if (name != null) {
            addDef(str(name), DEF_LOCAL, Loc.of(h));
        }
        visitSeqStmt(h.field("body"));
    }

    private void visitMatchCase(Ast m) {
        visitPattern(ast(m.field("pattern")));
        Object guard = m.field("guard");
        if (guard != null) {
            visitExpr(ast(guard));
        }
        visitSeqStmt(m.field("body"));
    }

    private void visitPattern(Ast p) {
        switch (p.kind()) {
            case "MatchValue" -> visitExpr(ast(p.field("value")));
            case "MatchSingleton" -> {
            }
            case "MatchSequence" -> visitSeqPattern(p.field("patterns"));
            case "MatchStar" -> {
                Object name = p.field("name");
                if (name != null) {
                    addDef(str(name), DEF_LOCAL, Loc.of(p));
                }
            }
            case "MatchMapping" -> {
                visitSeqExpr(p.field("keys"));
                visitSeqPattern(p.field("patterns"));
                Object rest = p.field("rest");
                if (rest != null) {
                    addDef(str(rest), DEF_LOCAL, Loc.of(p));
                }
            }
            case "MatchClass" -> {
                visitExpr(ast(p.field("cls")));
                visitSeqPattern(p.field("patterns"));
                checkKwdPatterns(p);
                visitSeqPattern(p.field("kwd_patterns"));
            }
            case "MatchAs" -> {
                Object pattern = p.field("pattern");
                if (pattern != null) {
                    visitPattern(ast(pattern));
                }
                Object name = p.field("name");
                if (name != null) {
                    addDef(str(name), DEF_LOCAL, Loc.of(p));
                }
            }
            case "MatchOr" -> visitSeqPattern(p.field("patterns"));
            default -> throw new IllegalStateException("unvisited pattern " + p.kind());
        }
    }

    private void visitSeqPattern(Object list) {
        for (Object o : seq(list)) {
            visitPattern(ast(o));
        }
    }

    private void checkKeywords(Object keywords) {
        for (Object o : seq(keywords)) {
            Ast k = ast(o);
            Object arg = k.field("arg");
            if (arg != null) {
                checkName(str(arg), Loc.of(k), "Store");
            }
        }
    }

    private void checkKwdPatterns(Ast p) {
        List<Object> attrs = seq(p.field("kwd_attrs"));
        List<Object> patterns = seq(p.field("kwd_patterns"));
        for (int i = 0; i < attrs.size() && i < patterns.size(); i++) {
            checkName(str(attrs.get(i)), Loc.of(ast(patterns.get(i))), "Store");
        }
    }

    /**
     * Whether the module body itself may await: {@code PyCF_ALLOW_TOP_LEVEL_AWAIT} turns the whole
     * module scope into a coroutine, which is what {@code compile(..., flags=...)} asks for.
     */
    private boolean allowsTopLevelAwait() {
        return allowTopLevelAwait && cur.type == MODULE_BLOCK;
    }

    /** {@code IS_ASYNC_DEF}: only a coroutine function block accepts {@code async for/with}. */
    private void raiseIfNotCoroutine(String msg, Loc loc) {
        if (!cur.coroutine) {
            throw error(SYNTAX_ERROR, msg, loc);
        }
    }
}
