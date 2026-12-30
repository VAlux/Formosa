# Focus timer

A full-screen terminal timer for focus sessions and breaks. Every fourth finished session earns a long break.

```sh
cd examples/focus-timer
formosa build main.fz
formosa run main.fz 25 5 15 # focus, short break and long break, in minutes (1 to 180)
```

| Key | Action |
| --- | --- |
| space or p | Pause or resume |
| s | Skip to the next phase. A skipped session doesn't count. |
| r | Restart the current phase |
| q | Quit and show how many sessions you finished |
| Ctrl-C | Stop at once and restore the terminal |

Finished sessions are added to `focus-log.txt` in the current directory. Windows smaller than 46 columns by 18 rows get a
one-line view. Time stops counting while the computer sleeps. It needs macOS or Linux.

## How it is built

- `timer.fz` is the module `timers`. It has the phase, countdown and key rules, with tests. The rule for the next phase
  has contracts.
- `view.fz` is the module `frames`. It builds each frame as one string, including the digits, colors and layout. Everything
  except `frames.render` is private.
- `main.fz` handles the terminal, clock and log.

Check it with `formosa test main.fz` and `formosa verify main.fz`. The proofs cover the order of phases and have no
assumptions. Drawing, countdown and keys are tested. The terminal loop has no automated test.
