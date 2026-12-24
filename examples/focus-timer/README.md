# Focus timer

A full-screen terminal timer for focus sessions and breaks. Every fourth finished session earns a long break.

```sh
cd examples/focus-timer
formosa crystallize main.fz      # generates one small block with your configured model
./.formosa/build/go/main 25 5 15 # focus, short break and long break, in minutes (1 to 180)
```

You can also use `formosa run main.fz 25 5 15`. In v0.0.1.2 and earlier it doesn't pass key presses, so start the binary directly.

| Key | Action |
| --- | --- |
| space or p | Pause or resume |
| s | Skip to the next phase. A skipped session doesn't count. |
| r | Restart the current phase |
| q or Ctrl-C | Quit and restore the terminal |

Finished sessions are added to `focus-log.txt` in the current directory. Windows smaller than 46 columns by 18 rows get a
one-line view. Time stops counting while the computer sleeps. It needs macOS or Linux with `stty`, `awk`, `grep` and `date`.

## How it is built

- `timer.fz` has the phase, countdown and key rules, with tests. The two phase rules have contracts.
- `view.fz` builds each frame as one string, including the digits, colors and layout.
- `main.fz` handles the terminal, clock and log. Its `elapsedMs` block is the only generated code.

`formosa test main.fz` and `formosa verify main.fz` work without a model. The proofs cover the order of phases and have no
assumptions. Drawing, countdown and keys are tested. The terminal loop has no automated test.
