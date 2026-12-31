# Milestone 7: terminal toolkit

Snake, the focus timer and console pong each contain their own colors, key decoding and drawing. One shared toolkit should
replace all three.

**Status: not started.** Steps 1 and 2 can start now.

**Needs** [enums with values](03-enum-values.md) for key events.
[Back to the roadmap](../../ROADMAP.md)

The full list is in [batteries included](../plans/batteries-included.md#second-a-terminal-toolkit).

## Contents

| Module | What it gives | Written as |
| --- | --- | --- |
| `styles` | Colors, bold and dim text, removing styles, and support for `NO_COLOR` | Flows |
| `screens` | Full screen on and off, cursor movement, and `frame(lines)` that draws without flicker | Flows |
| `keys` | `readEvent(timeoutMs) -> Option<Key>` | Builtin |
| `canvases` | A grid of cells with points, rectangles, text and large digits | Flows over lists |
| `prompts` | Choose from a list, confirm, read a secret, show progress and tables | Flows and builtins |

```fz
enum Key
  Char(code: int)
  Up
  Down
  Left
  Right
  Enter
  Escape
  Backspace
```

- Existing programs keep `readKey`, which returns single bytes.
- `size()` must not start a process. The current `terminalSize` runs `stty` on every call.
- Key release events exist only in some terminals. Offer them as a separate function that reports whether they work.

## Order of work

| Step | Change | Size |
| --- | --- | --- |
| 1 | `styles` and `screens` | S |
| 2 | Terminal size without a process | S |
| 3 | `keys` | M |
| 4 | `canvases` | M |
| 5 | `prompts` | M |

Steps 1 and 2 need no other milestone, so they can ship now.

## Checks

- Rewrite snake, the focus timer and pong. None of them contains an escape code or a key decoder afterwards.
- Frames match the current ones, compared as text.
- Feed recorded bytes to the key reader, including an escape sequence split over two reads.
- The terminal is restored after a normal exit, a failure and Ctrl-C.
- Drawing a full 200 by 60 canvas takes less than 10 ms, so games can run at 30 frames per second.

## Out of scope

Windows consoles, images, sound, and a layout system with widgets.
