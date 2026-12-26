# Milestone 0 findings

Date: 2026-12-14. Engine: Forge 2.0.16, prebuilt release from GitHub, unpacked with its own
installer. Spike code: `engine-forge/spike/`. All timings are from a small 2-core cloud
machine with a 2 GB heap; expect a desktop to be several times faster. Nothing here was
measured on a Steam Deck yet.

**Verdict: go with Forge.** The engine runs headless from our own code, a human seat works
through a small interface, and a complete text-mode game against the AI is playable today.
One serious problem was found: the AI gets very slow on wide boards.

## What was tested

| # | Question | Result |
|---|----------|--------|
| 1 | Can Forge run with no GUI from our own `main`? | **Yes.** `Headless.java` fakes Forge's GUI interface with a dynamic proxy. Boot about 7 s, about 180 MB heap after loading all cards |
| 2 | Can AIs play a full game? | **Yes.** Two-player games finish in 1 to 5 s. A four-player Commander game ran 38 turns in 190 s, heap about 230 MB |
| 3 | Can a human seat be driven from outside? | **Yes, and more simply than planned.** See "The seam" below. Five full games with a random autopilot in the human seat: no errors |
| 4 | Can two human seats share one host process? | **Yes.** `StressEngine.java` runs two human seats side by side |
| 5 | Does the engine cope with thousands of permanents? | **No.** Cost grows faster than linearly. See "Wide boards" |
| 6 | Does the AI cope with wide boards? | **No, and this is the bigger problem.** See "Wide boards" |
| 7 | Is there a hook to limit token creation? | **Yes, in the engine's design; not yet exercised.** See "Token limit hook" |
| 8 | Can two players share a library and graveyard (Dandan)? | **Yes mechanically.** Five full AI games on one shared library and graveyard, no errors. The stock AI plays it badly |
| 9 | Shared team turns for Horde? | **Present in the engine** (Two-Headed Giant is a built-in variant with shared team turns). Not run |
| 10 | Is libGDX available without Maven Central? | **Yes.** The Forge release ships a libGDX desktop build inside `forge-gui-mobile-dev-*-jar-with-dependencies.jar` |

Not tested: Steam Deck numbers, lazy card loading, several matches in one JVM, the Horde
rule changes, the owner-is-caster rule for Dandan, the token reserve refill.

## The seam (changes the design)

The architecture assumed we would write our own player controller with a very large number
of decision methods. That is not needed. Forge already separates a human player into two
small interfaces:

- `IGuiGame`: what the engine asks of a player's screen. Extending Forge's
  `AbstractGuiGame` leaves **26 methods** to implement (`SeatGui.java`).
- `IGameController`: what the player can do: press OK or Cancel, select a card, a player or
  a stack item.

Forge's `HostedMatch` takes a map of player to `IGuiGame`, so one host process serves
several humans plus AIs with no engine changes. Prompts arrive as a message, two labelled
buttons and a `Selection` listing the cards and targets that may be picked. With the
preference `UI_SHOW_ACTIONABLE_HIGHLIGHTS` on, Forge also lists which cards are playable
right now. Every prompt in the test games reduced to "pick from these labelled options",
which is what the protocol's `View.Prompt` already models.

Forge 2.0.16 also contains a newer network layer of its own (`ProtocolGuiGame`,
delta sync). We still use our own protocol, but its code is a useful reference for which
calls matter.

Wrinkles to handle in the real adapter:

- Forge expects a GUI thread. The spike uses one dedicated thread as a stand-in.
- `GameType` and other enums need Forge booted before first use.
- Forge writes preferences and logs to its own user directory; give it a private profile.
- Forge's `main` starts crash reporting to a Forge server. Our own `main` never calls it.
- Spike shortcuts to replace: combat damage assignment, ordering, scry and sideboarding
  are answered automatically.

## Wide boards

Each player starts with N vanilla 2/2 creatures (same engine load as tokens).

Engine only, two human seats that just pass priority:

| N per player | Time per priority pass |
|--------------|------------------------|
| 0            | about 15 ms (mostly the spike's own polling) |
| 200          | about 45 ms |
| 1,000        | about 400 ms |
| 5,000        | more than 6 s; turn 1 did not finish in 95 s |

With AI players:

| N per player | AI turn time |
|--------------|--------------|
| 0            | 0.2 to 0.4 s |
| 25           | 6 to 11 s |
| 50           | 5 to 35 s |
| 100          | 26 to 45 s, then over 48 s |
| 200          | 42 s |

Stack samples show the AI in combat prediction (`ComputerUtilCombat.canDestroyAttacker`,
`AiBlockController.getKillingBlockers`), comparing attackers and blockers pairwise and
rescanning every card for each pair, until Forge's own decision timeout cuts it off.

Consequences:

1. **The object limit must be far lower than planned.** 5,000 real permanents per player is
   unplayable. New provisional defaults: 250 per player and 1,000 per table on desktop, 150
   and 600 on handheld. The token reserve (the placeholder stack) carries everything above
   that, so it matters much more than first thought.
2. **AI on wide boards needs work regardless of the limit.** 25 creatures a side is an
   ordinary Commander board. Options, cheapest first: lower Forge's AI decision timeout;
   re-measure on real hardware; carry a patch that caches combat predictions per kind of
   creature, so 200 identical tokens cost the same as one.

## Token limit hook

Token creation passes through the engine's replacement system as a `CreateToken` event
carrying a table of player, token and amount, the same mechanism token-doubling cards use.
A replacement effect on a hidden rules card can rewrite those amounts, and the engine's
maths already has a "limit to maximum" operator. To record the overflow for the reserve the
replacement must run our Java code, which Forge's ability classes allow. Designed from
reading the source; **not yet run**.

## Dandan

`SharedZones.java` points player 2's library and graveyard at player 1's zone objects
before the game starts. The deck has to be brought by the player whose zones are prepared
last, otherwise the shared library is emptied during setup. The test used reflection on a
private field, so the real version is a small engine patch. In all five games the AIs
decked out at 20 life each, never attacking: the stock AI does not understand the format.

## Play it now (text mode)

On the PC: install Java 17 or newer, then in `engine-forge\spike` run `setup.bat` once
(unpacks Forge into `third_party\forge-app`) and `play.bat` to play. You type the number of
the option you want. Pass two `.dck` files to `play.bat` to use other decks.
