# File data-transform AST (`file_read` `expr` mode)

`file_read` keeps its normal text/image/PDF/Office behavior. With `expr`, it parses the file as
`json` (default), `csv` (RFC 4180, first row = header), `lines`, or `text`, then evaluates a pure,
bounded JSON AST and returns the result. `file_write` supports the same `from`/`as`/`expr` path:
read `from`, parse/transform it, and write the rendered result to `path`. The AST cannot perform
I/O, spawn processes, access the network, use environment/time, define functions, assign variables,
or recurse; it only transforms the parsed value supplied by the caller.

## Grammar

- Non-object JSON values (strings, numbers, booleans, null, arrays) are literals.
- Object literals use `{"lit": {...}}`; expression objects have exactly one operator key.
- `{"path": [keyOrIndex, ...]}` navigates the current value; a missing field/index yields `null`.
- `{"get": [valueExpr, keyExpr]}` dynamic field/index access (negative array indices allowed).
- `{"map": [arrayExpr, itemExpr]}` / `{"filter": [arrayExpr, condExpr]}` evaluate the second
  expression with each item as the current value.
- `{"object": {"key": expr}}`, `{"array": [expr, ...]}` build values.
- `{"op": [args...]}` operators:
  `eq ne lt le gt ge and or not if coalesce concat lower upper trim replace split join contains
  startsWith endsWith length sum min max avg sort unique keys values has type to_number to_string
  reverse flatten slice all some add sub mul div mod`.

`if`, `and`, `or`, `all`, `some`, and `coalesce` are lazy/short-circuit; the other operators evaluate
their arguments strictly. `eq`/`ne` compare JSON values structurally (numeric equality uses decimal
comparison); `lt/le/gt/ge` and `sum` accept finite numbers; `min`/`max` accept numbers or strings;
`sort` supports an optional second key expression. Booleans are strict (`true`/`false`), not
truthiness coercion. `to_number` is the explicit bridge for CSV string cells; `has` distinguishes a
present key from a key whose value is null.

## Limits and errors

- Maximum expression nodes 200, nesting depth 32, evaluation steps 100,000, collection size
  20,000, produced string length 200,000, input file size 8 MiB, returned result 100,000 chars.
- Unknown operators, malformed nodes, wrong arity, and type errors fail closed with stable codes:
  `transform_unknown_op`, `transform_syntax`, `transform_type`, `transform_value` (e.g. division
  by zero), `transform_limit`, `invalid_input`, `result_too_large`, `file_too_large`, `not_text`.
- The target file still goes through `FileTools.resolve`, so SAF roots/home boundaries and the
  risk of the tool are unchanged (`file_read` stays read-only; `file_write` stays write with the
  existing path scope/outward approval); the expression has no path or filesystem access.
