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
    _field_types = {}
    # The reference builds these types in C, where `tp_init` receives the keyword mapping itself and a
    # key that is not a string reaches it. A Python `__init__` cannot name such a key, so the runtime
    # hands that call to `_init_from_mapping`; the marker is what tells it this type takes a mapping.
    _accepts_keyword_mapping = True

    def __init__(self, *args, **kwargs):
        fields = type(self)._fields
        if len(args) > len(fields):
            raise TypeError("%s constructor takes at most %d positional argument%s" % (
                type(self).__name__, len(fields), "" if len(fields) == 1 else "s"))
        allowed = set(fields) | set(type(self)._attributes)
        for name in kwargs:
            if name not in allowed:
                import warnings
                warnings.warn(
                    "%s.__init__ got an unexpected keyword argument %r. "
                    "Support for arbitrary keyword arguments is deprecated "
                    "and will be removed in Python 3.15." % (type(self).__name__, name),
                    DeprecationWarning)
        provided = set()
        for name, value in zip(fields, args):
            setattr(self, name, value)
            provided.add(name)
        for name, value in kwargs.items():
            setattr(self, name, value)
            provided.add(name)
        # `ast_type_init` fills what the caller left out: a list field is an empty list, an
        # expression-context field is the `Load` singleton, and an optional field is a class
        # attribute that is already `None`. A required field stays absent, which is the reference's
        # deprecation case rather than a default.
        field_types = type(self)._field_types
        for name in fields:
            if name in provided:
                continue
            if name == 'ctx':
                setattr(self, name, Load())
            elif field_types.get(name) is _ListField:
                setattr(self, name, [])
        for name in _IDENTIFIER_FIELDS.get(type(self).__name__, ()):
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
