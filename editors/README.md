# Formosa in Zed and Neovim

Both integrations recognize `.fz` files, highlight Formosa syntax with the active theme, use two
spaces per indentation level and support `//` line comments. Highlighting runs locally without the
Formosa compiler or a language server. Static assets use string highlighting
with Formosa references and placeholders highlighted separately. Embedded languages, folding and automatic
indentation are outside this release.

Run the setup commands from the repository root.

## Neovim 0.11 or newer

On macOS or Linux, install Neovim and a C compiler (`cc`, or set `CC` to the executable).
Use the standard Neovim runtime with filetype plugins enabled.

```sh
./editors/neovim/install.sh
nvim examples/calorie-goal.fz
```

The script compiles the checked-in C sources and installs a native package in
`stdpath("data")/site/pack/formosa/start/formosa`. It respects `NVIM_APPNAME` and XDG paths.
No Node.js, plugin manager or nvim-treesitter dependency is needed. Restart Neovim after changes.
Check `:set filetype?` for `formosa` and use `:Inspect` over a token to see captures.

```sh
./editors/neovim/install.sh update
./editors/neovim/install.sh uninstall
```

## Zed

From a Git checkout, prepare a [Zed development extension](https://zed.dev/docs/extensions/languages).

```sh
./editors/zed/local.sh
```

In **Zed → Extensions → Install Dev Extension**, select the directory printed by the script.
On macOS, press Cmd-Shift-G in the folder picker to paste the path.
Zed uses Git and may download the WASI SDK on the first build. Open `examples/calorie-goal.fz` and check
that the language selector says **Formosa**.

The script copies the language configuration and queries and points Zed at this checkout via
`file://`. Zed builds the parser from the current commit, so commit grammar changes first.
After a grammar or query update, rerun the script. If Zed already built a parser in
`.formosa/zed/formosa`, the script prepares a separate directory for the new version.
Remove the old development extension in Zed and install the printed directory.
The tracked `editors/zed` manifest also works directly once its pinned revision is available
on GitHub. No Rust extension code is needed.

If you have the WASI SDK, you can rebuild the default development extension in place.

```sh
WASI_SDK_PATH=/path/to/wasi-sdk ./editors/zed/local.sh
```

If Zed stops recognizing `.fz` and its log reports an invalid node type in `highlights.scm`,
the compiled parser and highlighting query disagree. Rebuild them together with the command
above and restart Zed, or install a fresh development extension as described above.

## Maintain the grammar

Use the Scala parser in `modules/core/src/main/scala/lang/parser` as the syntax reference.
Edit `grammar.js` and `src/scanner.c` as needed. Edit only the shared `queries/highlights.scm`
and change the mappings in `sync-queries.sh` if an editor needs different capture names.

```sh
cd editors/tree-sitter-formosa
npm ci
npm run generate
../sync-queries.sh
npm test
find ../../examples ../../modules/core/src/main/resources/stdlib -name '*.fz' -print0 |
  xargs -0 node_modules/.bin/tree-sitter parse --quiet --stat
../neovim/test.sh
```

The lockfile pins the CLI. Keep ABI 14 and commit the generated files under `src/` with the
grammar. Then set `[grammars.formosa]`'s `rev` in `editors/zed/extension.toml` to that full commit
SHA and include the synchronized queries. CI checks regeneration, queries, parsing and a temporary
Neovim installation. The smoke test compares incremental edits with fresh CRLF parses without
a final newline.

For visual checks, switch between light and dark themes in each editor. Check flow signatures and tests
in `examples/calculator.fz`, comments and operators in `calorie-goal.fz`, mutation in
`focus-timer/main.fz`, control flow in `console-snake.fz`, contracts in `verified-clamp.fz`, and literal
text versus references in `flight-control-system/ui.fz`, and placeholders in `http-todo.fz`. Temporarily leave a call unfinished and check the next declaration.
