(identifier) @variable
["const" "enum" "struct" "builtin" "flow" "static" "asset" "as" "private"
 "var" "while" "for" "if" "then" "else" "match" "case" "default" "loop"
 "do" "yield" "recur" "with" "expect" (test_keyword)] @keyword

["@module" "@import" "@asset" "@derives" "@effects" "@content-type"
 "@requires" "@ensures" "@invariant" "@decreases" "@proof"] @attribute

(signature name: (identifier) @function)
(asset_import name: (identifier) @function)
(call (identifier) @function)
(method_call method: (identifier) @function)
(lambda_parameter (identifier) @variable)
(asset_reference name: (identifier) @function)
(parameter (identifier) @variable)
(named_argument (identifier) @variable)
(field (identifier) @property)
(field_value (identifier) @property)
(access property: (identifier) @property)
(enum_declaration name: (identifier) @type)
(constant_declaration name: (identifier) @constant)
(variant (identifier) @constant)
(case_clause (identifier) @constant)
(struct_declaration (identifier) @type)
(named_type (identifier) @type)
(type_parameters (identifier) @type)
(module_statement name: (identifier) @type)
(primitive_type) @type
(list_type ["list<" ">"] @type)

(test_name) @title
[(description_text) (asset_text) (string) (format_string) (path) (metadata_value)] @string
(field_value . (string) @property)
(format_value ["{" "}"] @punctuation.special)
(asset_reference [(reference_start) "}}"] @punctuation.special)
(placeholder [(placeholder_start) "}}"] @punctuation.special)
(placeholder "json" @keyword)
(placeholder property: (identifier) @property)
(number) @number
(boolean) @constant.builtin
"unit" @constant.builtin
(comment) @comment
["->" "=>" "=" ":=" "==" "!=" "<" "<=" ">" ">=" "+" "-" "*" "/" "%"
 ".." "in" "and" "or" "not" "implies"] @operator
