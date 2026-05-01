# Foundation String Functionality

Essential pure string predicate helpers.

### eqString(left: string, right: string) -> result: bool
Returns `true` when `left` and `right` contain the same text.

#### Tests

##### equal
expect eqString("formosa", "formosa")

##### different
expect eqString("formosa", "foundation") == false

##### empty
expect eqString("", "")

### neqString(left: string, right: string) -> result: bool
Returns `true` when `left` and `right` contain different text.

#### Tests

##### different
expect neqString("formosa", "foundation")

##### equal
expect neqString("formosa", "formosa") == false

##### empty mismatch
expect neqString("", "foundation")

### isEmptyString(value: string) -> result: bool
Returns `true` when `value` is the empty string.

#### Tests

##### empty
expect isEmptyString("")

##### whitespace
expect isEmptyString(" ") == false

##### non-empty
expect isEmptyString("foundation") == false

### concatString(left: string, right: string) -> result: string
Concatenates `left` and `right` strings.

#### Tests

##### concat
expect concatString("formosa", "foundation") == "formosafoundation"

##### concat empty left
expect concatString("", "foundation") == "foundation"

##### concat empty right
expect concatString("foundation", "") == "foundation"

##### concat whitespace
expect concatString(" ", "foundation") == " foundation"

