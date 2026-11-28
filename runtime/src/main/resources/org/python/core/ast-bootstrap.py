"""The `_ast` node types, written in Python so the runtime builds them with its own class machinery.

CPython builds these in C from a table in Python/Python-ast.c; the table is the same shape here and
the values were transcribed from CPython 3.14.10, so `_fields`, `_attributes` and the per-field
`_field_types` answer what the reference answers. `ast.dump` reads all three: `_fields` for the
constructor it prints, `_attributes` for `include_attributes=True`, and `_field_types` to tell a
list-valued field from the rest, because an empty list is omitted unless `show_empty=True`.
"""

import sys as _sys


# ASDL fields typed `identifier`: their values are interned when a node is built, which is what the
# reference's `_PyPegen_new_identifier` guarantees and what `node.id is 'x'` observes.
_IDENTIFIER_FIELDS = {
    'Name': ('id',),
    'Attribute': ('attr',),
    'arg': ('arg',),
    'keyword': ('arg',),
    'alias': ('name', 'asname'),
    'FunctionDef': ('name',),
    'AsyncFunctionDef': ('name',),
    'ClassDef': ('name',),
    'Global': ('names',),
    'Nonlocal': ('names',),
    'ExceptHandler': ('name',),
    'ImportFrom': ('module',),
    'MatchAs': ('name',),
    'MatchStar': ('name',),
    'MatchMapping': ('rest',),
    'MatchClass': ('kwd_attrs',),
    'TypeVar': ('name',),
    'ParamSpec': ('name',),
    'TypeVarTuple': ('name',),
}


class AST:
    _fields = ()
    _attributes = ()
    # The reference builds these types in C, where `tp_init` receives the keyword mapping itself and a
    # key that is not a string reaches it. A Python `__init__` cannot name such a key, so the runtime
    # hands that call to `_init_from_mapping`; the marker is what tells it this type takes a mapping.
    _accepts_keyword_mapping = True

    def __init__(self, *args, **kwargs):
        cls = type(self)
        try:
            fields = cls._fields
        except AttributeError:
            # The reference's `ast.AST` is a C type whose `tp_name` carries the module, so deleting
            # `_fields` from it is observable in this exact message. Python's own attribute error
            # would only say 'AST'.
            raise AttributeError("type object 'ast.AST' has no attribute '_fields'") from None
        if len(args) > len(fields):
            raise TypeError("%s constructor takes at most %d positional argument%s" % (
                cls.__name__, len(fields), "" if len(fields) == 1 else "s"))
        allowed = set(fields) | set(cls._attributes)
        for name in kwargs:
            if name not in allowed:
                import warnings
                warnings.warn(
                    "%s.__init__ got an unexpected keyword argument %r. "
                    "Support for arbitrary keyword arguments is deprecated "
                    "and will be removed in Python 3.15." % (cls.__name__, name),
                    DeprecationWarning)
        provided = set()
        for name, value in zip(fields, args):
            setattr(self, name, value)
            provided.add(name)
        for name, value in kwargs.items():
            if name in provided:
                raise TypeError("%s got multiple values for argument %r" % (cls.__name__, name))
            setattr(self, name, value)
            provided.add(name)
        # `ast_type_init` fills what the caller left out, reading the declared type: a list field is
        # an empty list, `ctx` is the `Load` singleton, an optional field keeps its class-level
        # `None`, and a required field is only warned about. A field absent from `_field_types` is
        # its own deprecation; a type without `_field_types` at all predates the check and is left
        # alone.
        try:
            field_types = cls._field_types
        except AttributeError:
            field_types = None
        missing = set()
        missing_from_types = []
        if field_types is not None:
            for name in fields:
                if name in provided:
                    continue
                if name not in field_types:
                    missing_from_types.append(name)
                elif name == 'ctx':
                    setattr(self, name, Load())
                elif _is_list_type(field_types[name]):
                    setattr(self, name, [])
                elif _is_optional_type(field_types[name]):
                    if name not in cls.__dict__:
                        setattr(cls, name, None)
                else:
                    missing.add(name)
        for name in missing:
            import warnings
            warnings.warn(
                "%s.__init__ missing 1 required positional argument: %r. "
                "This will become an error in Python 3.15." % (cls.__name__, name),
                DeprecationWarning)
        for name in missing_from_types:
            import warnings
            warnings.warn(
                "Field %r is missing from %s._field_types. "
                "This will become an error in Python 3.15." % (name, cls.__name__),
                DeprecationWarning)
        for name in _IDENTIFIER_FIELDS.get(cls.__name__, ()):
            try:
                value = getattr(self, name)
            except AttributeError:
                continue
            if isinstance(value, str):
                setattr(self, name, _sys.intern(value))
            elif isinstance(value, list):
                setattr(self, name, [_sys.intern(item) if isinstance(item, str) else item
                                     for item in value])

    @staticmethod
    def _init_from_mapping(node, args, mapping):
        """`ast_type_init` for a mapping that has a key no Python parameter name can spell.

        <p>The runtime has already built `node` from the positional arguments. The rules are the
        reference's: a key naming a field the positionals filled is `got multiple values for
        argument`; a field or attribute is set; anything else warns, then fails at `setattr`
        because the name is not a string.
        """
        cls = type(node)
        fields = cls._fields
        attributes = cls._attributes
        provided = set(fields[:len(args)])
        for name, value in mapping.items():
            if name in fields:
                if name in provided:
                    raise TypeError("%s got multiple values for argument %r" % (
                        cls.__name__, name))
            elif name not in attributes:
                import warnings
                warnings.warn(
                    "%s.__init__ got an unexpected keyword argument %r. "
                    "Support for arbitrary keyword arguments is deprecated "
                    "and will be removed in Python 3.15." % (cls.__name__, name),
                    DeprecationWarning)
            setattr(node, name, value)

    @staticmethod
    def _replace_from_mapping(node, mapping):
        """`__replace__` for a mapping a keyword-name table could not carry."""
        cls = type(node)
        allowed = set(cls._fields) | set(cls._attributes)
        changes = {}
        for name, value in mapping.items():
            if name not in allowed:
                raise TypeError("%s.__replace__ got an unexpected keyword argument %r." % (
                    cls.__name__, name))
            if not isinstance(name, str):
                # A non-string key cannot be set as an attribute either, which is where the
                # reference's own constructor would fail.
                raise TypeError("attribute name must be string, not %r" % type(name).__name__)
            changes[name] = value
        return AST.__replace__(node, **changes)

    def __repr__(self):
        return _ast_repr(self, 3)

    def __replace__(self, /, **changes):
        """`copy.replace` support: a shallow copy with the named fields replaced.

        <p>The reference validates before it copies, and the two refusals are part of the contract:
        a keyword that is not a field or attribute, and a required field that neither the node nor
        the call supplies. Optional fields are exempt because their class attribute is `None`; the
        lists are copied so the result does not share a mutable field with the original.
        """
        cls = type(self)
        allowed = set(cls._fields) | set(cls._attributes)
        for name in changes:
            if name not in allowed:
                raise TypeError("%s.__replace__ got an unexpected keyword argument %r." % (
                    cls.__name__, name))
        payload = {}
        for name in allowed:
            try:
                value = getattr(self, name)
            except AttributeError:
                continue
            payload[name] = list(value) if isinstance(value, list) else value
        payload.update(changes)
        optional = _OPTIONAL.get(cls.__name__, ())
        missing = sorted(name for name in cls._fields
                         if name not in payload and name not in optional)
        if missing:
            raise TypeError("%s.__replace__ missing %d keyword argument%s: %s." % (
                cls.__name__, len(missing), "" if len(missing) == 1 else "s",
                ", ".join(repr(name) for name in missing)))
        return cls(**payload)


class _ListField:
    """What `_field_types` holds for a list-valued field: only `__origin__` is ever read."""

    __origin__ = list


class alias(AST):
    _fields = ('name', 'asname')
    _attributes = ('lineno', 'col_offset', 'end_lineno', 'end_col_offset')
    _field_types = {'name': object, 'asname': object}
    asname = None


class arg(AST):
    _fields = ('arg', 'annotation', 'type_comment')
    _attributes = ('lineno', 'col_offset', 'end_lineno', 'end_col_offset')
    _field_types = {'arg': object, 'annotation': object, 'type_comment': object}
    annotation = None
    type_comment = None


class arguments(AST):
    _fields = ('posonlyargs', 'args', 'vararg', 'kwonlyargs', 'kw_defaults', 'kwarg', 'defaults')
    _attributes = ()
    _field_types = {'posonlyargs': _ListField, 'args': _ListField, 'vararg': object, 'kwonlyargs': _ListField, 'kw_defaults': _ListField, 'kwarg': object, 'defaults': _ListField}
    vararg = None
    kwarg = None


class boolop(AST):
    _fields = ()
    _attributes = ()


class cmpop(AST):
    _fields = ()
    _attributes = ()


class comprehension(AST):
    _fields = ('target', 'iter', 'ifs', 'is_async')
    _attributes = ()
    _field_types = {'target': object, 'iter': object, 'ifs': _ListField, 'is_async': object}


class excepthandler(AST):
    _fields = ()
    _attributes = ('lineno', 'col_offset', 'end_lineno', 'end_col_offset')


class expr(AST):
    _fields = ()
    _attributes = ('lineno', 'col_offset', 'end_lineno', 'end_col_offset')


class expr_context(AST):
    _fields = ()
    _attributes = ()


class keyword(AST):
    _fields = ('arg', 'value')
    _attributes = ('lineno', 'col_offset', 'end_lineno', 'end_col_offset')
    _field_types = {'arg': object, 'value': object}
    arg = None


class match_case(AST):
    _fields = ('pattern', 'guard', 'body')
    _attributes = ()
    _field_types = {'pattern': object, 'guard': object, 'body': _ListField}
    guard = None


class mod(AST):
    _fields = ()
    _attributes = ()


class operator(AST):
    _fields = ()
    _attributes = ()


class pattern(AST):
    _fields = ()
    _attributes = ('lineno', 'col_offset', 'end_lineno', 'end_col_offset')


class stmt(AST):
    _fields = ()
    _attributes = ('lineno', 'col_offset', 'end_lineno', 'end_col_offset')


class type_ignore(AST):
    _fields = ()
    _attributes = ()


class type_param(AST):
    _fields = ()
    _attributes = ('lineno', 'col_offset', 'end_lineno', 'end_col_offset')


class unaryop(AST):
    _fields = ()
    _attributes = ()


class withitem(AST):
    _fields = ('context_expr', 'optional_vars')
    _attributes = ()
    _field_types = {'context_expr': object, 'optional_vars': object}
    optional_vars = None


class Add(operator):
    _fields = ()


class And(boolop):
    _fields = ()


class AnnAssign(stmt):
    _fields = ('target', 'annotation', 'value', 'simple')
    _field_types = {'target': object, 'annotation': object, 'value': object, 'simple': object}
    value = None


class Assert(stmt):
    _fields = ('test', 'msg')
    _field_types = {'test': object, 'msg': object}
    msg = None


class Assign(stmt):
    _fields = ('targets', 'value', 'type_comment')
    _field_types = {'targets': _ListField, 'value': object, 'type_comment': object}
    type_comment = None


class AsyncFor(stmt):
    _fields = ('target', 'iter', 'body', 'orelse', 'type_comment')
    _field_types = {'target': object, 'iter': object, 'body': _ListField, 'orelse': _ListField, 'type_comment': object}
    type_comment = None


class AsyncFunctionDef(stmt):
    _fields = ('name', 'args', 'body', 'decorator_list', 'returns', 'type_comment', 'type_params')
    _field_types = {'name': object, 'args': object, 'body': _ListField, 'decorator_list': _ListField, 'returns': object, 'type_comment': object, 'type_params': _ListField}
    returns = None
    type_comment = None


class AsyncWith(stmt):
    _fields = ('items', 'body', 'type_comment')
    _field_types = {'items': _ListField, 'body': _ListField, 'type_comment': object}
    type_comment = None


class Attribute(expr):
    _fields = ('value', 'attr', 'ctx')
    _field_types = {'value': object, 'attr': object, 'ctx': object}


class AugAssign(stmt):
    _fields = ('target', 'op', 'value')
    _field_types = {'target': object, 'op': object, 'value': object}


class Await(expr):
    _fields = ('value',)
    _field_types = {'value': object}


class BinOp(expr):
    _fields = ('left', 'op', 'right')
    _field_types = {'left': object, 'op': object, 'right': object}


class BitAnd(operator):
    _fields = ()


class BitOr(operator):
    _fields = ()


class BitXor(operator):
    _fields = ()


class BoolOp(expr):
    _fields = ('op', 'values')
    _field_types = {'op': object, 'values': _ListField}


class Break(stmt):
    _fields = ()


class Call(expr):
    _fields = ('func', 'args', 'keywords')
    _field_types = {'func': object, 'args': _ListField, 'keywords': _ListField}


class ClassDef(stmt):
    _fields = ('name', 'bases', 'keywords', 'body', 'decorator_list', 'type_params')
    _field_types = {'name': object, 'bases': _ListField, 'keywords': _ListField, 'body': _ListField, 'decorator_list': _ListField, 'type_params': _ListField}


class Compare(expr):
    _fields = ('left', 'ops', 'comparators')
    _field_types = {'left': object, 'ops': _ListField, 'comparators': _ListField}


class Constant(expr):
    _fields = ('value', 'kind')
    _field_types = {'value': object, 'kind': object}
    kind = None


class Continue(stmt):
    _fields = ()


class Del(expr_context):
    _fields = ()


class Delete(stmt):
    _fields = ('targets',)
    _field_types = {'targets': _ListField}


class Dict(expr):
    _fields = ('keys', 'values')
    _field_types = {'keys': _ListField, 'values': _ListField}


class DictComp(expr):
    _fields = ('key', 'value', 'generators')
    _field_types = {'key': object, 'value': object, 'generators': _ListField}


class Div(operator):
    _fields = ()


class Eq(cmpop):
    _fields = ()


class ExceptHandler(excepthandler):
    _fields = ('type', 'name', 'body')
    _field_types = {'type': object, 'name': object, 'body': _ListField}
    type = None
    name = None


class Expr(stmt):
    _fields = ('value',)
    _field_types = {'value': object}


class Expression(mod):
    _fields = ('body',)
    _field_types = {'body': object}


class FloorDiv(operator):
    _fields = ()


class For(stmt):
    _fields = ('target', 'iter', 'body', 'orelse', 'type_comment')
    _field_types = {'target': object, 'iter': object, 'body': _ListField, 'orelse': _ListField, 'type_comment': object}
    type_comment = None


class FormattedValue(expr):
    _fields = ('value', 'conversion', 'format_spec')
    _field_types = {'value': object, 'conversion': object, 'format_spec': object}
    format_spec = None


class FunctionDef(stmt):
    _fields = ('name', 'args', 'body', 'decorator_list', 'returns', 'type_comment', 'type_params')
    _field_types = {'name': object, 'args': object, 'body': _ListField, 'decorator_list': _ListField, 'returns': object, 'type_comment': object, 'type_params': _ListField}
    returns = None
    type_comment = None


class FunctionType(mod):
    _fields = ('argtypes', 'returns')
    _field_types = {'argtypes': _ListField, 'returns': object}


class GeneratorExp(expr):
    _fields = ('elt', 'generators')
    _field_types = {'elt': object, 'generators': _ListField}


class Global(stmt):
    _fields = ('names',)
    _field_types = {'names': _ListField}


class Gt(cmpop):
    _fields = ()


class GtE(cmpop):
    _fields = ()


class If(stmt):
    _fields = ('test', 'body', 'orelse')
    _field_types = {'test': object, 'body': _ListField, 'orelse': _ListField}


class IfExp(expr):
    _fields = ('test', 'body', 'orelse')
    _field_types = {'test': object, 'body': object, 'orelse': object}


class Import(stmt):
    _fields = ('names',)
    _field_types = {'names': _ListField}


class ImportFrom(stmt):
    _fields = ('module', 'names', 'level')
    _field_types = {'module': object, 'names': _ListField, 'level': object}
    module = None
    level = None


class In(cmpop):
    _fields = ()


class Interactive(mod):
    _fields = ('body',)
    _field_types = {'body': _ListField}


class Interpolation(expr):
    _fields = ('value', 'str', 'conversion', 'format_spec')
    _field_types = {'value': object, 'str': object, 'conversion': object, 'format_spec': object}
    format_spec = None


class Invert(unaryop):
    _fields = ()


class Is(cmpop):
    _fields = ()


class IsNot(cmpop):
    _fields = ()


class JoinedStr(expr):
    _fields = ('values',)
    _field_types = {'values': _ListField}


class LShift(operator):
    _fields = ()


class Lambda(expr):
    _fields = ('args', 'body')
    _field_types = {'args': object, 'body': object}


class List(expr):
    _fields = ('elts', 'ctx')
    _field_types = {'elts': _ListField, 'ctx': object}


class ListComp(expr):
    _fields = ('elt', 'generators')
    _field_types = {'elt': object, 'generators': _ListField}


class Load(expr_context):
    _fields = ()


class Lt(cmpop):
    _fields = ()


class LtE(cmpop):
    _fields = ()


class MatMult(operator):
    _fields = ()


class Match(stmt):
    _fields = ('subject', 'cases')
    _field_types = {'subject': object, 'cases': _ListField}


class MatchAs(pattern):
    _fields = ('pattern', 'name')
    _field_types = {'pattern': object, 'name': object}
    pattern = None
    name = None


class MatchClass(pattern):
    _fields = ('cls', 'patterns', 'kwd_attrs', 'kwd_patterns')
    _field_types = {'cls': object, 'patterns': _ListField, 'kwd_attrs': _ListField, 'kwd_patterns': _ListField}


class MatchMapping(pattern):
    _fields = ('keys', 'patterns', 'rest')
    _field_types = {'keys': _ListField, 'patterns': _ListField, 'rest': object}
    rest = None


class MatchOr(pattern):
    _fields = ('patterns',)
    _field_types = {'patterns': _ListField}


class MatchSequence(pattern):
    _fields = ('patterns',)
    _field_types = {'patterns': _ListField}


class MatchSingleton(pattern):
    _fields = ('value',)
    _field_types = {'value': object}


class MatchStar(pattern):
    _fields = ('name',)
    _field_types = {'name': object}
    name = None


class MatchValue(pattern):
    _fields = ('value',)
    _field_types = {'value': object}


class Mod(operator):
    _fields = ()


class Module(mod):
    _fields = ('body', 'type_ignores')
    _field_types = {'body': _ListField, 'type_ignores': _ListField}


class Mult(operator):
    _fields = ()


class Name(expr):
    _fields = ('id', 'ctx')
    _field_types = {'id': object, 'ctx': object}


class NamedExpr(expr):
    _fields = ('target', 'value')
    _field_types = {'target': object, 'value': object}


class Nonlocal(stmt):
    _fields = ('names',)
    _field_types = {'names': _ListField}


class Not(unaryop):
    _fields = ()


class NotEq(cmpop):
    _fields = ()


class NotIn(cmpop):
    _fields = ()


class Or(boolop):
    _fields = ()


class ParamSpec(type_param):
    _fields = ('name', 'default_value')
    _field_types = {'name': object, 'default_value': object}
    default_value = None


class Pass(stmt):
    _fields = ()


class Pow(operator):
    _fields = ()


class RShift(operator):
    _fields = ()


class Raise(stmt):
    _fields = ('exc', 'cause')
    _field_types = {'exc': object, 'cause': object}
    exc = None
    cause = None


class Return(stmt):
    _fields = ('value',)
    _field_types = {'value': object}
    value = None


class Set(expr):
    _fields = ('elts',)
    _field_types = {'elts': _ListField}


class SetComp(expr):
    _fields = ('elt', 'generators')
    _field_types = {'elt': object, 'generators': _ListField}


class Slice(expr):
    _fields = ('lower', 'upper', 'step')
    _field_types = {'lower': object, 'upper': object, 'step': object}
    lower = None
    upper = None
    step = None


class Starred(expr):
    _fields = ('value', 'ctx')
    _field_types = {'value': object, 'ctx': object}


class Store(expr_context):
    _fields = ()


class Sub(operator):
    _fields = ()


class Subscript(expr):
    _fields = ('value', 'slice', 'ctx')
    _field_types = {'value': object, 'slice': object, 'ctx': object}


class TemplateStr(expr):
    _fields = ('values',)
    _field_types = {'values': _ListField}


class Try(stmt):
    _fields = ('body', 'handlers', 'orelse', 'finalbody')
    _field_types = {'body': _ListField, 'handlers': _ListField, 'orelse': _ListField, 'finalbody': _ListField}


class TryStar(stmt):
    _fields = ('body', 'handlers', 'orelse', 'finalbody')
    _field_types = {'body': _ListField, 'handlers': _ListField, 'orelse': _ListField, 'finalbody': _ListField}


class Tuple(expr):
    _fields = ('elts', 'ctx')
    _field_types = {'elts': _ListField, 'ctx': object}


class TypeAlias(stmt):
    _fields = ('name', 'type_params', 'value')
    _field_types = {'name': object, 'type_params': _ListField, 'value': object}


class TypeIgnore(type_ignore):
    _fields = ('lineno', 'tag')
    _field_types = {'lineno': object, 'tag': object}


class TypeVar(type_param):
    _fields = ('name', 'bound', 'default_value')
    _field_types = {'name': object, 'bound': object, 'default_value': object}
    bound = None
    default_value = None


class TypeVarTuple(type_param):
    _fields = ('name', 'default_value')
    _field_types = {'name': object, 'default_value': object}
    default_value = None


class UAdd(unaryop):
    _fields = ()


class USub(unaryop):
    _fields = ()


class UnaryOp(expr):
    _fields = ('op', 'operand')
    _field_types = {'op': object, 'operand': object}


class While(stmt):
    _fields = ('test', 'body', 'orelse')
    _field_types = {'test': object, 'body': _ListField, 'orelse': _ListField}


class With(stmt):
    _fields = ('items', 'body', 'type_comment')
    _field_types = {'items': _ListField, 'body': _ListField, 'type_comment': object}
    type_comment = None


class Yield(expr):
    _fields = ('value',)
    _field_types = {'value': object}
    value = None


class YieldFrom(expr):
    _fields = ('value',)
    _field_types = {'value': object}


_node_types = (AST, alias, arg, arguments, boolop, cmpop, comprehension, excepthandler, expr, expr_context, keyword, match_case, mod, operator, pattern, stmt, type_ignore, type_param, unaryop, withitem, Add, And, AnnAssign, Assert, Assign, AsyncFor, AsyncFunctionDef, AsyncWith, Attribute, AugAssign, Await, BinOp, BitAnd, BitOr, BitXor, BoolOp, Break, Call, ClassDef, Compare, Constant, Continue, Del, Delete, Dict, DictComp, Div, Eq, ExceptHandler, Expr, Expression, FloorDiv, For, FormattedValue, FunctionDef, FunctionType, GeneratorExp, Global, Gt, GtE, If, IfExp, Import, ImportFrom, In, Interactive, Interpolation, Invert, Is, IsNot, JoinedStr, LShift, Lambda, List, ListComp, Load, Lt, LtE, MatMult, Match, MatchAs, MatchClass, MatchMapping, MatchOr, MatchSequence, MatchSingleton, MatchStar, MatchValue, Mod, Module, Mult, Name, NamedExpr, Nonlocal, Not, NotEq, NotIn, Or, ParamSpec, Pass, Pow, RShift, Raise, Return, Set, SetComp, Slice, Starred, Store, Sub, Subscript, TemplateStr, Try, TryStar, Tuple, TypeAlias, TypeIgnore, TypeVar, TypeVarTuple, UAdd, USub, UnaryOp, While, With, Yield, YieldFrom,)
for _node_type in _node_types:
    _node_type.__match_args__ = _node_type._fields
    _node_type.__module__ = "ast"
del _node_type


# --- ASDL metadata -------------------------------------------------------------------------
#
# `__doc__`, `__annotations__` and `_field_types` all come from the table CPython generates from
# `Parser/Python.asdl`; the values below were read back from CPython 3.14. Only the classes this
# bootstrap defines are applied, since the reference also keeps deprecated names for compatibility.
#
# Each entry is `(doc, has_field_types, [(field, (kind, element))])`, where kind is `req`, `opt`,
# `list` or `optlist`, and element names a node class, `str`, `int` or `object`.

_ASDL_METADATA = {
    'AST': (None, False, []),
    'Add': ('Add', True, []),
    'And': ('And', True, []),
    'AnnAssign': ('AnnAssign(expr target, expr annotation, expr? value, int simple)', True, [('target', ('req', 'expr')), ('annotation', ('req', 'expr')), ('value', ('opt', 'expr')), ('simple', ('req', 'int'))]),
    'Assert': ('Assert(expr test, expr? msg)', True, [('test', ('req', 'expr')), ('msg', ('opt', 'expr'))]),
    'Assign': ('Assign(expr* targets, expr value, string? type_comment)', True, [('targets', ('list', 'expr')), ('value', ('req', 'expr')), ('type_comment', ('opt', 'str'))]),
    'AsyncFor': ('AsyncFor(expr target, expr iter, stmt* body, stmt* orelse, string? type_comment)', True, [('target', ('req', 'expr')), ('iter', ('req', 'expr')), ('body', ('list', 'stmt')), ('orelse', ('list', 'stmt')), ('type_comment', ('opt', 'str'))]),
    'AsyncFunctionDef': ('AsyncFunctionDef(identifier name, arguments args, stmt* body, expr* decorator_list, expr? returns, string? type_comment, type_param* type_params)', True, [('name', ('req', 'str')), ('args', ('req', 'arguments')), ('body', ('list', 'stmt')), ('decorator_list', ('list', 'expr')), ('returns', ('opt', 'expr')), ('type_comment', ('opt', 'str')), ('type_params', ('list', 'type_param'))]),
    'AsyncWith': ('AsyncWith(withitem* items, stmt* body, string? type_comment)', True, [('items', ('list', 'withitem')), ('body', ('list', 'stmt')), ('type_comment', ('opt', 'str'))]),
    'Attribute': ('Attribute(expr value, identifier attr, expr_context ctx)', True, [('value', ('req', 'expr')), ('attr', ('req', 'str')), ('ctx', ('req', 'expr_context'))]),
    'AugAssign': ('AugAssign(expr target, operator op, expr value)', True, [('target', ('req', 'expr')), ('op', ('req', 'operator')), ('value', ('req', 'expr'))]),
    'Await': ('Await(expr value)', True, [('value', ('req', 'expr'))]),
    'BinOp': ('BinOp(expr left, operator op, expr right)', True, [('left', ('req', 'expr')), ('op', ('req', 'operator')), ('right', ('req', 'expr'))]),
    'BitAnd': ('BitAnd', True, []),
    'BitOr': ('BitOr', True, []),
    'BitXor': ('BitXor', True, []),
    'BoolOp': ('BoolOp(boolop op, expr* values)', True, [('op', ('req', 'boolop')), ('values', ('list', 'expr'))]),
    'Break': ('Break', True, []),
    'Call': ('Call(expr func, expr* args, keyword* keywords)', True, [('func', ('req', 'expr')), ('args', ('list', 'expr')), ('keywords', ('list', 'keyword'))]),
    'ClassDef': ('ClassDef(identifier name, expr* bases, keyword* keywords, stmt* body, expr* decorator_list, type_param* type_params)', True, [('name', ('req', 'str')), ('bases', ('list', 'expr')), ('keywords', ('list', 'keyword')), ('body', ('list', 'stmt')), ('decorator_list', ('list', 'expr')), ('type_params', ('list', 'type_param'))]),
    'Compare': ('Compare(expr left, cmpop* ops, expr* comparators)', True, [('left', ('req', 'expr')), ('ops', ('list', 'cmpop')), ('comparators', ('list', 'expr'))]),
    'Constant': ('Constant(constant value, string? kind)', True, [('value', ('req', 'object')), ('kind', ('opt', 'str'))]),
    'Continue': ('Continue', True, []),
    'Del': ('Del', True, []),
    'Delete': ('Delete(expr* targets)', True, [('targets', ('list', 'expr'))]),
    'Dict': ('Dict(expr?* keys, expr* values)', True, [('keys', ('list', 'expr')), ('values', ('list', 'expr'))]),
    'DictComp': ('DictComp(expr key, expr value, comprehension* generators)', True, [('key', ('req', 'expr')), ('value', ('req', 'expr')), ('generators', ('list', 'comprehension'))]),
    'Div': ('Div', True, []),
    'Eq': ('Eq', True, []),
    'ExceptHandler': ('ExceptHandler(expr? type, identifier? name, stmt* body)', True, [('type', ('opt', 'expr')), ('name', ('opt', 'str')), ('body', ('list', 'stmt'))]),
    'Expr': ('Expr(expr value)', True, [('value', ('req', 'expr'))]),
    'Expression': ('Expression(expr body)', True, [('body', ('req', 'expr'))]),
    'FloorDiv': ('FloorDiv', True, []),
    'For': ('For(expr target, expr iter, stmt* body, stmt* orelse, string? type_comment)', True, [('target', ('req', 'expr')), ('iter', ('req', 'expr')), ('body', ('list', 'stmt')), ('orelse', ('list', 'stmt')), ('type_comment', ('opt', 'str'))]),
    'FormattedValue': ('FormattedValue(expr value, int conversion, expr? format_spec)', True, [('value', ('req', 'expr')), ('conversion', ('req', 'int')), ('format_spec', ('opt', 'expr'))]),
    'FunctionDef': ('FunctionDef(identifier name, arguments args, stmt* body, expr* decorator_list, expr? returns, string? type_comment, type_param* type_params)', True, [('name', ('req', 'str')), ('args', ('req', 'arguments')), ('body', ('list', 'stmt')), ('decorator_list', ('list', 'expr')), ('returns', ('opt', 'expr')), ('type_comment', ('opt', 'str')), ('type_params', ('list', 'type_param'))]),
    'FunctionType': ('FunctionType(expr* argtypes, expr returns)', True, [('argtypes', ('list', 'expr')), ('returns', ('req', 'expr'))]),
    'GeneratorExp': ('GeneratorExp(expr elt, comprehension* generators)', True, [('elt', ('req', 'expr')), ('generators', ('list', 'comprehension'))]),
    'Global': ('Global(identifier* names)', True, [('names', ('list', 'str'))]),
    'Gt': ('Gt', True, []),
    'GtE': ('GtE', True, []),
    'If': ('If(expr test, stmt* body, stmt* orelse)', True, [('test', ('req', 'expr')), ('body', ('list', 'stmt')), ('orelse', ('list', 'stmt'))]),
    'IfExp': ('IfExp(expr test, expr body, expr orelse)', True, [('test', ('req', 'expr')), ('body', ('req', 'expr')), ('orelse', ('req', 'expr'))]),
    'Import': ('Import(alias* names)', True, [('names', ('list', 'alias'))]),
    'ImportFrom': ('ImportFrom(identifier? module, alias* names, int? level)', True, [('module', ('opt', 'str')), ('names', ('list', 'alias')), ('level', ('opt', 'int'))]),
    'In': ('In', True, []),
    'Interactive': ('Interactive(stmt* body)', True, [('body', ('list', 'stmt'))]),
    'Interpolation': ('Interpolation(expr value, constant str, int conversion, expr? format_spec)', True, [('value', ('req', 'expr')), ('str', ('req', 'object')), ('conversion', ('req', 'int')), ('format_spec', ('opt', 'expr'))]),
    'Invert': ('Invert', True, []),
    'Is': ('Is', True, []),
    'IsNot': ('IsNot', True, []),
    'JoinedStr': ('JoinedStr(expr* values)', True, [('values', ('list', 'expr'))]),
    'LShift': ('LShift', True, []),
    'Lambda': ('Lambda(arguments args, expr body)', True, [('args', ('req', 'arguments')), ('body', ('req', 'expr'))]),
    'List': ('List(expr* elts, expr_context ctx)', True, [('elts', ('list', 'expr')), ('ctx', ('req', 'expr_context'))]),
    'ListComp': ('ListComp(expr elt, comprehension* generators)', True, [('elt', ('req', 'expr')), ('generators', ('list', 'comprehension'))]),
    'Load': ('Load', True, []),
    'Lt': ('Lt', True, []),
    'LtE': ('LtE', True, []),
    'MatMult': ('MatMult', True, []),
    'Match': ('Match(expr subject, match_case* cases)', True, [('subject', ('req', 'expr')), ('cases', ('list', 'match_case'))]),
    'MatchAs': ('MatchAs(pattern? pattern, identifier? name)', True, [('pattern', ('opt', 'pattern')), ('name', ('opt', 'str'))]),
    'MatchClass': ('MatchClass(expr cls, pattern* patterns, identifier* kwd_attrs, pattern* kwd_patterns)', True, [('cls', ('req', 'expr')), ('patterns', ('list', 'pattern')), ('kwd_attrs', ('list', 'str')), ('kwd_patterns', ('list', 'pattern'))]),
    'MatchMapping': ('MatchMapping(expr* keys, pattern* patterns, identifier? rest)', True, [('keys', ('list', 'expr')), ('patterns', ('list', 'pattern')), ('rest', ('opt', 'str'))]),
    'MatchOr': ('MatchOr(pattern* patterns)', True, [('patterns', ('list', 'pattern'))]),
    'MatchSequence': ('MatchSequence(pattern* patterns)', True, [('patterns', ('list', 'pattern'))]),
    'MatchSingleton': ('MatchSingleton(constant value)', True, [('value', ('req', 'object'))]),
    'MatchStar': ('MatchStar(identifier? name)', True, [('name', ('opt', 'str'))]),
    'MatchValue': ('MatchValue(expr value)', True, [('value', ('req', 'expr'))]),
    'Mod': ('Mod', True, []),
    'Module': ('Module(stmt* body, type_ignore* type_ignores)', True, [('body', ('list', 'stmt')), ('type_ignores', ('list', 'type_ignore'))]),
    'Mult': ('Mult', True, []),
    'Name': ('Name(identifier id, expr_context ctx)', True, [('id', ('req', 'str')), ('ctx', ('req', 'expr_context'))]),
    'NamedExpr': ('NamedExpr(expr target, expr value)', True, [('target', ('req', 'expr')), ('value', ('req', 'expr'))]),
    'Nonlocal': ('Nonlocal(identifier* names)', True, [('names', ('list', 'str'))]),
    'Not': ('Not', True, []),
    'NotEq': ('NotEq', True, []),
    'NotIn': ('NotIn', True, []),
    'Or': ('Or', True, []),
    'ParamSpec': ('ParamSpec(identifier name, expr? default_value)', True, [('name', ('req', 'str')), ('default_value', ('opt', 'expr'))]),
    'Pass': ('Pass', True, []),
    'Pow': ('Pow', True, []),
    'RShift': ('RShift', True, []),
    'Raise': ('Raise(expr? exc, expr? cause)', True, [('exc', ('opt', 'expr')), ('cause', ('opt', 'expr'))]),
    'Return': ('Return(expr? value)', True, [('value', ('opt', 'expr'))]),
    'Set': ('Set(expr* elts)', True, [('elts', ('list', 'expr'))]),
    'SetComp': ('SetComp(expr elt, comprehension* generators)', True, [('elt', ('req', 'expr')), ('generators', ('list', 'comprehension'))]),
    'Slice': ('Slice(expr? lower, expr? upper, expr? step)', True, [('lower', ('opt', 'expr')), ('upper', ('opt', 'expr')), ('step', ('opt', 'expr'))]),
    'Starred': ('Starred(expr value, expr_context ctx)', True, [('value', ('req', 'expr')), ('ctx', ('req', 'expr_context'))]),
    'Store': ('Store', True, []),
    'Sub': ('Sub', True, []),
    'Subscript': ('Subscript(expr value, expr slice, expr_context ctx)', True, [('value', ('req', 'expr')), ('slice', ('req', 'expr')), ('ctx', ('req', 'expr_context'))]),
    'TemplateStr': ('TemplateStr(expr* values)', True, [('values', ('list', 'expr'))]),
    'Try': ('Try(stmt* body, excepthandler* handlers, stmt* orelse, stmt* finalbody)', True, [('body', ('list', 'stmt')), ('handlers', ('list', 'excepthandler')), ('orelse', ('list', 'stmt')), ('finalbody', ('list', 'stmt'))]),
    'TryStar': ('TryStar(stmt* body, excepthandler* handlers, stmt* orelse, stmt* finalbody)', True, [('body', ('list', 'stmt')), ('handlers', ('list', 'excepthandler')), ('orelse', ('list', 'stmt')), ('finalbody', ('list', 'stmt'))]),
    'Tuple': ('Tuple(expr* elts, expr_context ctx)', True, [('elts', ('list', 'expr')), ('ctx', ('req', 'expr_context'))]),
    'TypeAlias': ('TypeAlias(expr name, type_param* type_params, expr value)', True, [('name', ('req', 'expr')), ('type_params', ('list', 'type_param')), ('value', ('req', 'expr'))]),
    'TypeIgnore': ('TypeIgnore(int lineno, string tag)', True, [('lineno', ('req', 'int')), ('tag', ('req', 'str'))]),
    'TypeVar': ('TypeVar(identifier name, expr? bound, expr? default_value)', True, [('name', ('req', 'str')), ('bound', ('opt', 'expr')), ('default_value', ('opt', 'expr'))]),
    'TypeVarTuple': ('TypeVarTuple(identifier name, expr? default_value)', True, [('name', ('req', 'str')), ('default_value', ('opt', 'expr'))]),
    'UAdd': ('UAdd', True, []),
    'USub': ('USub', True, []),
    'UnaryOp': ('UnaryOp(unaryop op, expr operand)', True, [('op', ('req', 'unaryop')), ('operand', ('req', 'expr'))]),
    'While': ('While(expr test, stmt* body, stmt* orelse)', True, [('test', ('req', 'expr')), ('body', ('list', 'stmt')), ('orelse', ('list', 'stmt'))]),
    'With': ('With(withitem* items, stmt* body, string? type_comment)', True, [('items', ('list', 'withitem')), ('body', ('list', 'stmt')), ('type_comment', ('opt', 'str'))]),
    'Yield': ('Yield(expr? value)', True, [('value', ('opt', 'expr'))]),
    'YieldFrom': ('YieldFrom(expr value)', True, [('value', ('req', 'expr'))]),
    'alias': ('alias(identifier name, identifier? asname)', True, [('name', ('req', 'str')), ('asname', ('opt', 'str'))]),
    'arg': ('arg(identifier arg, expr? annotation, string? type_comment)', True, [('arg', ('req', 'str')), ('annotation', ('opt', 'expr')), ('type_comment', ('opt', 'str'))]),
    'arguments': ('arguments(arg* posonlyargs, arg* args, arg? vararg, arg* kwonlyargs, expr?* kw_defaults, arg? kwarg, expr* defaults)', True, [('posonlyargs', ('list', 'arg')), ('args', ('list', 'arg')), ('vararg', ('opt', 'arg')), ('kwonlyargs', ('list', 'arg')), ('kw_defaults', ('list', 'expr')), ('kwarg', ('opt', 'arg')), ('defaults', ('list', 'expr'))]),
    'boolop': ('boolop = And | Or', False, []),
    'cmpop': ('cmpop = Eq | NotEq | Lt | LtE | Gt | GtE | Is | IsNot | In | NotIn', False, []),
    'comprehension': ('comprehension(expr target, expr iter, expr* ifs, int is_async)', True, [('target', ('req', 'expr')), ('iter', ('req', 'expr')), ('ifs', ('list', 'expr')), ('is_async', ('req', 'int'))]),
    'excepthandler': ('excepthandler = ExceptHandler(expr? type, identifier? name, stmt* body)', False, []),
    'expr': ('expr = BoolOp(boolop op, expr* values)', False, []),
    'expr_context': ('expr_context = Load | Store | Del', False, []),
    'keyword': ('keyword(identifier? arg, expr value)', True, [('arg', ('opt', 'str')), ('value', ('req', 'expr'))]),
    'match_case': ('match_case(pattern pattern, expr? guard, stmt* body)', True, [('pattern', ('req', 'pattern')), ('guard', ('opt', 'expr')), ('body', ('list', 'stmt'))]),
    'mod': ('mod = Module(stmt* body, type_ignore* type_ignores)\n    | Interactive(stmt* body)\n    | Expression(expr body)\n    | FunctionType(expr* argtypes, expr returns)', False, []),
    'operator': ('operator = Add | Sub | Mult | MatMult | Div | Mod | Pow | LShift | RShift | BitOr | BitXor | BitAnd | FloorDiv', False, []),
    'pattern': ('pattern = MatchValue(expr value)\n        | MatchSingleton(constant value)\n        | MatchSequence(pattern* patterns)\n        | MatchMapping(expr* keys, pattern* patterns, identifier? rest)\n        | MatchClass(expr cls, pattern* patterns, identifier* kwd_attrs, pattern* kwd_patterns)\n        | MatchStar(identifier? name)\n        | MatchAs(pattern? pattern, identifier? name)\n        | MatchOr(pattern* patterns)', False, []),
    'stmt': ('stmt = FunctionDef(identifier name, arguments args, stmt* body, expr* decorator_list, expr? returns, string? type_comment, type_param* type_params)\n     | AsyncFunctionDef(identifier name, arguments args, stmt* body, expr* decorator_list, expr? returns, string? type_comment, type_param* type_params)\n     | ClassDef(identifier name, expr* bases, keyword* keywords, stmt* body, expr* decorator_list, type_param* type_params)\n     | Return(expr? value)\n     | Delete(expr* targets)\n     | Assign(expr* targets, expr value, string? type_comment)\n     | TypeAlias(expr name, type_param* type_params, expr value)\n     | AugAssign(expr target, operator op, expr value)\n     | AnnAssign(expr target, expr annotation, expr? value, int simple)\n     | For(expr target, expr iter, stmt* body, stmt* orelse, string? type_comment)\n     | AsyncFor(expr target, expr iter, stmt* body, stmt* orelse, string? type_comment)\n     | While(expr test, stmt* body, stmt* orelse)\n     | If(expr test, stmt* body, stmt* orelse)\n     | With(withitem* items, stmt* body, string? type_comment)\n     | AsyncWith(withitem* items, stmt* body, string? type_comment)\n     | Match(expr subject, match_case* cases)\n     | Raise(expr? exc, expr? cause)\n     | Try(stmt* body, excepthandler* handlers, stmt* orelse, stmt* finalbody)\n     | TryStar(stmt* body, excepthandler* handlers, stmt* orelse, stmt* finalbody)\n     | Assert(expr test, expr? msg)\n     | Import(alias* names)\n     | ImportFrom(identifier? module, alias* names, int? level)\n     | Global(identifier* names)\n     | Nonlocal(identifier* names)\n     | Expr(expr value)\n     | Pass\n     | Break\n     | Continue', False, []),
    'type_ignore': ('type_ignore = TypeIgnore(int lineno, string tag)', False, []),
    'type_param': ('type_param = TypeVar(identifier name, expr? bound, expr? default_value)\n           | ParamSpec(identifier name, expr? default_value)\n           | TypeVarTuple(identifier name, expr? default_value)', False, []),
    'unaryop': ('unaryop = Invert | Not | UAdd | USub', False, []),
    'withitem': ('withitem(expr context_expr, expr? optional_vars)', True, [('context_expr', ('req', 'expr')), ('optional_vars', ('opt', 'expr'))]),
}


def _annotation_type(element):
    return {'str': str, 'int': int, 'object': object}.get(element) or globals()[element]


for _meta_name, (_meta_doc, _has_types, _meta_specs) in _ASDL_METADATA.items():
    _meta_class = globals().get(_meta_name)
    if not isinstance(_meta_class, type) or not issubclass(_meta_class, AST):
        continue
    _meta_class.__doc__ = _meta_doc
    _annotations = {}
    _types = {}
    for _meta_field, (_meta_kind, _meta_element) in _meta_specs:
        _element_type = _annotation_type(_meta_element)
        if _meta_kind == 'list':
            _declared = list[_element_type]
        elif _meta_kind == 'optlist':
            _declared = list[_element_type] | None
        elif _meta_kind == 'opt':
            _declared = _element_type | None
        else:
            _declared = _element_type
        _annotations[_meta_field] = _declared
        _types[_meta_field] = _declared
    _meta_class.__annotations__ = _annotations
    if _has_types:
        _meta_class._field_types = _types


# The `expr` sum's first line names its first subclass, and the test that reads it walks
# `expr.__subclasses__()`; build the doc from the classes above so the two agree.
_expr_subclasses = expr.__subclasses__()
expr.__doc__ = "\n".join(
    ["expr = " + _expr_subclasses[0].__doc__]
    + ["     | " + _subclass.__doc__ for _subclass in _expr_subclasses[1:]])


# --- attributes with a `None` default -----------------------------------------------------
#
# A node's `end_lineno` and `end_col_offset` answer `None` before they are set, so `hasattr` is true
# for them while `lineno` and `col_offset` stay absent until assigned (`ast.copy_location` reads
# exactly that difference).

for _node_type in _node_types:
    if 'end_lineno' in _node_type._attributes:
        _node_type.end_lineno = None
        _node_type.end_col_offset = None
del _node_type


def _is_list_type(declared):
    return getattr(declared, '__origin__', None) is list


def _is_optional_type(declared):
    arguments = getattr(declared, '__args__', ())
    return type(None) in arguments

PyCF_ALLOW_TOP_LEVEL_AWAIT = 8192
PyCF_ONLY_AST = 1024
PyCF_OPTIMIZED_AST = 33792
PyCF_TYPE_COMMENTS = 4096


# --- fields the reference treats as optional ---------------------------------------------
#
# `ast_type_init` lets a field be left out without complaint when its declared type is a union, and
# the class carries `None` for it. The mapping is transcribed from the reference's `_field_types`;
# `__init__` and `__replace__` consult it, and the loop below installs the `None`s so `repr`,
# `ast.dump` and a plain attribute read answer what a C node answers.

_OPTIONAL = {
    "AnnAssign": ('value',),
    "Assert": ('msg',),
    "Assign": ('type_comment',),
    "AsyncFor": ('type_comment',),
    "AsyncFunctionDef": ('returns', 'type_comment'),
    "AsyncWith": ('type_comment',),
    "Constant": ('kind',),
    "ExceptHandler": ('type', 'name'),
    "For": ('type_comment',),
    "FormattedValue": ('format_spec',),
    "FunctionDef": ('returns', 'type_comment'),
    "ImportFrom": ('module', 'level'),
    "Interpolation": ('format_spec',),
    "MatchAs": ('pattern', 'name'),
    "MatchMapping": ('rest',),
    "MatchStar": ('name',),
    "ParamSpec": ('default_value',),
    "Raise": ('exc', 'cause'),
    "Return": ('value',),
    "Slice": ('lower', 'upper', 'step'),
    "TypeVar": ('bound', 'default_value'),
    "TypeVarTuple": ('default_value',),
    "With": ('type_comment',),
    "Yield": ('value',),
}

for _optional_owner, _optional_names in _OPTIONAL.items():
    _optional_class = globals()[_optional_owner]
    for _optional_name in _optional_names:
        if _optional_name not in _optional_class.__dict__:
            setattr(_optional_class, _optional_name, None)


# --- repr --------------------------------------------------------------------------------
#
# `ast_repr_max_depth` gives up after three levels: a node at depth 0 prints as `Name(...)`, a
# list prints its first two items with a `...` between them, and everything else is `repr`. The
# reference reads every field, and the snapshot tests depend on that shape; a missing field is
# skipped here rather than raised, because this runtime's parser may leave a required field unset
# and a repr should not be the thing that reports it.

def _ast_repr(node, depth):
    if depth <= 0:
        return "%s(...)" % type(node).__name__
    parts = []
    for name in type(node)._fields:
        try:
            value = getattr(node, name)
        except AttributeError:
            continue
        parts.append("%s=%s" % (name, _ast_value_repr(value, depth)))
    return "%s(%s)" % (type(node).__name__, ", ".join(parts))


def _ast_value_repr(value, depth):
    if isinstance(value, list):
        return _ast_list_repr(value, depth, "[", "]")
    if isinstance(value, tuple):
        return _ast_list_repr(value, depth, "(", ")")
    if isinstance(value, AST):
        return _ast_repr(value, depth - 1)
    return repr(value)


def _ast_list_repr(sequence, depth, opening, closing):
    length = len(sequence)
    if length == 0:
        return repr(sequence)
    parts = [
        # A node inside a list is already one level down, so it is rendered at `depth - 1` without
        # passing through `_ast_value_repr` again; `ast_repr_list` calls `ast_repr_max_depth` directly.
        _ast_repr(sequence[0], depth - 1) if isinstance(sequence[0], AST) else repr(sequence[0])
    ]
    # `ast_repr_list` always shows the first item, then `...` when there are more than two, and
    # finally the last item when there is more than one.
    if length > 2:
        parts.append("...")
    if length > 1:
        last = sequence[length - 1]
        parts.append(_ast_repr(last, depth - 1) if isinstance(last, AST) else repr(last))
    return opening + ", ".join(parts) + closing
