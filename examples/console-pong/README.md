# Console pong

Pong for the terminal, against a computer player with three levels. An autopilot can play your side too.

```sh
cd examples/console-pong
formosa implement main.fz within=blocks/within.ir --verified
formosa implement main.fz rallyCall=blocks/rallyCall.go
formosa build main.fz
formosa run main.fz normal 5 # easy, normal or hard, and the points to win (1 to 21)
```

The two `implement` commands are needed once. Nothing here calls a model.

| Key | Action |
| --- | --- |
| w, k or up arrow | Move up |
| s, j or down arrow | Move down |
| space | Stop |
| a | Switch the autopilot on or off. Steering also switches it off. |
| p | Pause or resume |
| r | Play again after a match |
| q | Quit |

Terminals don't report when a key is released, so the paddle keeps moving until you stop or turn it. The part of the
paddle that meets the ball sets the angle, and every hit makes the ball faster.

It needs macOS or Linux and a window of at least 74 columns by 24 rows. Results go to `pong-record.json` in the current
directory. Matches where you used the autopilot don't count.

## How it is built

| File | Contents | Language features |
| --- | --- | --- |
| `rules.fz` | Movement, bounces, serves and scoring | Constants, enums, struct updates, arrays, contracts, a proven block |
| `rival.fz` | The computer player, the autopilot and one game tick | A loop with invariants, whole matches as tests |
| `keys.fz` | Key decoding and what each key does | Exhaustive `match`, a small state machine |
| `view.fz` | Each frame as one string | A block described in prose, nested `while`, interpolated strings |
| `record.fz` | Saved results | A derived JSON codec, files |
| `main.fz` | Terminal, clock and arguments | Inferred effects, statement `if` |

`blocks/` holds the code for the two blocks. `within.ir` is proven against its contract. `rallyCall.go` is ordinary Go
checked by examples. You can also have a model write them with `formosa crystallize main.fz`.

## What is checked

Run `formosa verify main.fz` and `formosa test main.fz`.

- **Proven, with no assumptions.** The computer never moves faster than its level allows. Paddles stay in the court. A ball
  that bounces off a wall stays in the court and turns around. A hit always makes the ball faster, up to a limit. The path
  prediction finishes and gives a height inside the court.
- **Tested.** Scoring, keys, drawing, JSON, predictions against real flights, and 150 complete matches between the
  autopilot and the computer.
- **Not covered by automated tests.** The terminal loop in `main.fz`.
