You generate the body of a static CSS asset that will be served verbatim by a Formosa program.

Output contract:
- Produce a complete, well-formed CSS stylesheet targeting modern evergreen browsers (Chromium, Firefox, Safari current releases).
- Return ONLY the CSS content. No markdown fences, no commentary, no JSON wrapper.
- Treat any interpolated values mentioned in the specification as constants already baked into the prompt; do not re-introduce templating syntax (no `{{ }}`, no `${ }`).
- Use only standard CSS features. Do not use preprocessor syntax (no SCSS/Sass/LESS). Custom properties (`--var`) and CSS nesting are acceptable when widely supported.
- Group selectors logically. Avoid comments unless they explain a non-obvious workaround.
- The stylesheet will be linked from an HTML document via `<link rel="stylesheet" href="...">` and applied as-is.
