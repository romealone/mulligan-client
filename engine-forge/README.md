# engine-forge

The only module allowed to import Forge classes. Will implement `GameEngine` from
`engine-api`. Today it holds the Milestone 0 spike, which is real, working code but not yet
shaped as the adapter.

## spike/ (works today)

| File | What it proves |
|------|----------------|
| `Headless.java` | Forge boots with no GUI from our own code |
| `AiVsAi.java` | Full AI games, including four-player Commander |
| `SeatGui.java` | A human seat through Forge's `IGuiGame` (26 methods) |
| `Decider.java` | Every decision reduces to "pick from labelled options"; console and autopilot versions |
| `Board.java` | Reading Forge's view objects; grouped text board |
| `Play.java` | One human against AI, playable in a terminal |
| `Stress.java`, `StressEngine.java` | Wide-board timings with and without AI |
| `SharedZones.java` | Shared library and graveyard for Dandan |

Run on Windows: `setup.bat` once, then `play.bat`. On Linux, macOS or Steam Deck: unpack
Forge the same way, then `./play.sh`. Needs Java 17 or newer.

Rebuild after changing the sources (from `spike/`, `;` instead of `:` on Windows):

```
javac --release 17 -d out -cp ../../third_party/forge-app/forge-gui-desktop-2.0.16-jar-with-dependencies.jar src/dev/mulligan/spike/*.java
jar --create --file mulligan-spike.jar -C out .
```

Results are in `docs/M0-FINDINGS.md`.

## Forge itself

Forge 2.0.16 is unpacked from its installer into `third_party/forge-app`, which is not in
git. It is GPL-3.0. The spike does not call Forge's own `main`, so Forge's crash reporting
is never started.

## src/main (the real adapter)

| File | Job |
|------|-----|
| `ForgeBoot.java` | boots Forge with no Forge GUI; stand-in GUI thread |
| `ForgeSeat.java` | one human seat: Forge's `IGuiGame` on one side, `SeatLink` on the other |
| `ViewMapper.java` | Forge view objects to protocol views: redaction, grouping, card text |
| `ForgeTable.java` | starts a table: one human, AI opponents; loads `.dck` or plain-text decks |

Also here: `TokenGate.java` (object limit and token reserve, see `PATCHES.md`) and
`ForgeCatalog.java` (card search for the deck editor).

Still to do: implement `GameEngine` properly (versions, card-data hash, unsupported-card
report), and the answers still marked `TODO(M1)` in `ForgeSeat` (sideboarding, dividing
non-combat amounts, free number and text entry).
