# Architecture

Working title: **Mulligan** (a codename; rename freely, but keep Wizards of the Coast
trademarks out of the name, see §10).

Status: design, revised after the Milestone 0 spike. [M0-FINDINGS.md](M0-FINDINGS.md) records
what was tested. Things still marked **[verify]** have not been run yet.

## 1. What we are building

A free, open-source desktop client for playing the card game with full rules enforcement:

- solo against one or more AI opponents
- online with friends, up to four-player Commander pods mixing humans and AI
- many formats (Standard, Pauper, Modern, Commander, both Highlanders, more as data)
- special modes: co-operative Horde and shared-deck Dandan, both with AI
- decks imported from deck sites or built in the app
- Windows, macOS, Linux and Steam Deck from one codebase
- plain, fast UI with short, optional animations
- must stay responsive no matter how many tokens a combo makes

Decisions already taken with the project owner are logged in [DECISIONS.md](DECISIONS.md).

## 2. The one big idea

**The client never runs rules. A separate "game host" does, and the client only ever talks
to a host through one protocol.**

```
                      +-------------------- game host --------------------+
 client (renderer) <--| protocol | match host | engine-api | Forge engine |
                      +---------------------------------------------------+
```

The same host code runs in three places:

| Mode            | Where the host runs                  | Transport              |
|-----------------|--------------------------------------|------------------------|
| Solo vs AI      | inside your own client process       | in-memory queues       |
| Hosted table    | inside one player's client           | WebSocket, direct or relayed |
| Dedicated table | headless container on the Unraid box | WebSocket              |

Because solo play uses the identical path with a different transport, every solo game
exercises the multiplayer code, and "add multiplayer later" never becomes a rewrite.

## 3. Rules engine: reuse Forge

Writing a rules engine means implementing tens of thousands of cards. Forge
(<https://github.com/Card-Forge/forge>, GPL-3.0, Java 17+, Maven) already has that, plus AI
opponents for constructed and Commander. We reuse it as a library:

- `forge-core`: card database, deck and format data
- `forge-game`: the rules engine
- `forge-ai`: AI players
- card scripts and edition data from `forge-gui/res`

We do **not** use Forge's GUI or its network play. Forge's own netplay sends Java-serialized
objects over Netty, which ties both ends to identical builds and is unsafe to expose to
untrusted peers, and the Forge wiki itself describes online play as functional but
error-prone. Our protocol replaces it.

### The adapter seam (`engine-api` -> `engine-forge`)

Everything Forge-specific lives in one module behind `GameEngine`
(`engine-api/src/main/java/dev/mulligan/engineapi/GameEngine.java`).

- **Human seats.** Forge splits a human player into two small interfaces: `IGuiGame`
  (what the engine asks of the player's screen; 26 methods to implement on top of Forge's
  `AbstractGuiGame`) and `IGameController` (press a button, select a card, player or stack
  item). Forge's `HostedMatch` accepts one `IGuiGame` per human, alongside AI seats. The
  adapter implements `IGuiGame` once per seat and turns each call into a protocol `Prompt`.
  Confirmed in M0 with full games.
- **State.** Forge keeps view objects (`GameView`, `PlayerView`, `CardView`) for its own UI.
  The adapter reads those, removes what the viewer may not see, groups permanents (§6) and
  emits `View.Game` snapshots and deltas. Reading them is confirmed; redaction and deltas
  are M1 work.
- **Versioning.** Forge is pinned to a tagged release (currently 2.0.16, the prebuilt
  release unpacked under `third_party/forge-app`; a source submodule once we carry patches). Upgrading Forge is a deliberate step with a regression run
  (AI-vs-AI soak games). The handshake refuses to seat players whose engine version or card
  data hash differs from the host's.
- **Patches.** We need a few engine changes: shared zones for Dandan, and probably an AI
  speed-up for wide boards (§6). The token limit should not need one. Preference order: use an existing Forge extension point; upstream a
  hook to Forge; carry a minimal patch in our fork. Keep the patch list in
  `engine-forge/PATCHES.md`.

### Known costs of this choice

- **GPL-3.0.** Anything we distribute that links Forge must be GPL-3.0 with source
  available. Accepted (DECISIONS #2). A private repo during development is fine.
- **JVM.** The engine needs a Java runtime. We bundle a trimmed one (jlink) so users install
  nothing.
- **Startup and memory.** Measured in M0 on a small 2-core machine: about 7 s to load all
  cards, about 180 MB of heap after loading, about 230 MB in a four-player Commander game.
  Lazy loading is no longer needed for memory; it may still help startup. **[verify]** on a
  Steam Deck.
- **AI quality.** Forge's AI is competent, not expert, and weaker in multiplayer politics
  and combo decks. Fine for practice; set expectations in the UI.
- **Card coverage.** Not every card is implemented. Deck import reports unsupported cards
  up front (§7) instead of failing mid-game.

## 4. Technology

| Concern        | Choice                                   | Why |
|----------------|------------------------------------------|-----|
| Language       | Java 21 everywhere                       | Same language and runtime as the engine: solo play is in-process with no IPC, one toolchain, and Forge contributors can read our code. Records and sealed types keep the protocol terse. |
| Build          | Gradle multi-project                     | Core modules have zero dependencies and build offline. |
| Client rendering | libGDX on LWJGL3 (OpenGL)              | GPU-batched 2D, runs on all four targets, gamepad support, render-on-demand. Forge's mobile UI already proves engine + libGDX work together, and the Forge release bundles a libGDX desktop build we can compile against. |
| Transport      | WebSocket, TLS at the reverse proxy      | Works through home routers and proxies, trivial to relay. |
| Encoding       | JSON first, CBOR later if needed         | Debuggable while the protocol is still moving; deltas are small either way. |
| Packaging      | jpackage + jlink per OS                  | Self-contained installers; AppImage or Flatpak for Steam Deck (added as a non-Steam game). |
| Server         | Docker Compose on Unraid                 | Lobby, relay and dedicated hosts as containers. |

Rejected: Rust, Godot or a web shell for the client. Each would need the JVM engine as a
sidecar process anyway, giving two toolchains and an IPC layer in exchange for little, since
the performance-critical work is in the engine and in how little we draw, not in the
language of the renderer.

## 5. Modules

```
protocol/      messages and view model shared by everyone          (no deps, builds today)
deckio/        deck model, text parsing, site URLs, format shapes   (no deps, builds today)
engine-api/    GameEngine seam, object budget, permanent grouping   (builds today)
host/          match host, handshake, transports                    (builds today, partial)
client-core/   layout and animation budgeting, no rendering deps    (builds today)
engine-forge/  the Forge adapter                                    (placeholder, M0-M1)
client-gdx/    the desktop app                                      (placeholder, M1)
server/        lobby, relay, dedicated-host launcher, compose file  (placeholder, M3)
```

Dependency rule: `client-*` may depend on `protocol` and `deckio` only. The client app
embeds `host` for solo play and hosted tables, but talks to it through `Transport`, never
through engine types.

## 6. Surviving a billion tokens

This is a hard requirement, so it is designed in at three layers. No single layer is enough.

### Layer 1: the engine never holds unbounded objects (`ObjectBudget`)

A rules engine that tracks each permanent as its own object cannot hold a billion of them:
that would be tens of gigabytes, and every state-based check walks the battlefield. No
rendering trick fixes that. So the host enforces an **object budget** before objects exist:

- defaults: 250 permanents per player and 1,000 per table on desktop hosts; 150 and 600
  when the host is a handheld. These come from the M0 stress test: with 1,000 permanents
  per player the engine took about 0.4 s per priority pass, and with 5,000 it was
  unplayable. Provisional until measured on real hardware; configurable per table.
- when an effect would create more, the adapter creates only what fits and the rest goes
  into a **token reserve** (`TokenReserve`): a plain number per player and token kind,
  shown as one extra stack, for example "Saproling, +999,999,750 in reserve".
- the limit and the reserve rules are part of the table settings everyone sees before the
  game starts, so they are a known house rule, not a surprise.

**How the reserve behaves** (DECISIONS #13)

| Situation | What happens |
|-----------|--------------|
| Some real tokens of a kind are lost and others remain (combat deaths, sacrifice, targeted removal) | That many come in from the reserve the next time a player would get priority. They enter normally, so "whenever a creature enters" abilities see them. The player effectively never runs out |
| Every real token of that kind a player controls goes at once (board wipe) | The reserve of that kind is emptied too, without leave triggers |
| Attacking, blocking | Only real tokens do it. A few hundred attackers is lethal in any normal game |
| "Number of creatures you control" and similar | Counts real tokens only, so such effects top out at the limit |
| Token kinds | A reserve stack is per exact token kind as created. Tokens modified after creation (counters, auras) are real and are never in reserve |

Why the placeholder sits beside the engine instead of being one special token inside it: the
engine would treat a single object as a single creature. One blocker would stop a billion
tokens and one removal spell would kill them all. Keeping the count outside and feeding
real tokens in gives correct behaviour for everything that happens one token at a time,
and a stated approximation for the rest.

**Built and checked against the engine** (`TokenGate`, `engine-forge/PATCHES.md`). The limit
is one patched line in Forge's token code that asks the gate how many tokens may really be
made. In the check, an effect asking for 1,000,000,000 tokens made 119 in about 0.4 s with
the rest in reserve; exiling ten brought nine replacements in (a land had taken one slot);
exiling all at once emptied the reserve. Tables with AI seats currently use the tighter
limit of 150 per player because of the AI slowdown described below. Known gap: copies made
by effects other than token creation do not pass through the gate yet.

**AI on wide boards.** M0 found that Forge's AI slows down badly as boards widen: several
seconds per turn at 25 creatures a side and over 40 s at 100, because its combat prediction
compares creatures pairwise. This is independent of the object limit and affects ordinary
Commander boards. Plan: lower the AI decision timeout, re-measure on real hardware, and if
needed carry a patch that caches predictions per kind of creature.

Later improvement, not promised: "counted stacks" inside the engine, where N identical
tokens are one engine object that every rule understands. That is deep engine surgery and
is listed as research in the roadmap.

Numbers that are not objects are simply made wide and saturating: life totals, counters on
a permanent, mana in pool and damage are clamped rather than wrapped
(`ObjectBudget.saturatingAdd`), so "gain a trillion life" is harmless.

Infinite loops: mandatory loops are the engine's job to detect and draw. Optional loops are
bounded by the object budget plus prompt timeouts. A "repeat this N times" shortcut is a
later quality-of-life feature.

### Layer 2: the wire carries groups, not objects (`PermanentGrouper`)

The host collapses permanents that are indistinguishable (same card, controller, tapped
state, combat state, power/toughness, damage, counters, no attachments) into one
`PermanentGroup` with a count and a few sample ids. A board of 5,000 identical tokens is
one entry in a snapshot. Deltas are per group. Message size follows variety, not quantity.
The self test groups ten million permanents into two groups in well under a second.

### Layer 3: the client draws what fits on screen (`RowLayout`, `AnimationBudget`)

- one drawn card per group, with a count badge; clicking a stack opens a picker for
  "N of these" when individuals matter (choose 3 attackers out of 4,000)
- rows overlap, then scroll; only the visible slice is drawn, so frame cost depends on
  screen width, never on board size
- animations are cosmetic and never block state: up to 12 objects animate individually,
  more than that gets one aggregate animation, and a backlog or the user setting skips them
- render on demand: nothing redraws while nothing changes, which also saves battery
- card art is held in a size-capped LRU texture cache (target 256 MB on Steam Deck); the
  battlefield uses small images and only the zoom view loads a large one

### Budgets to hold ourselves to

| Metric (Steam Deck, 1280x800)                      | Target |
|----------------------------------------------------|--------|
| Frame time with every player at the object limit   | < 16 ms |
| Client + in-process host memory, 4-player Commander | < 1 GB (engine alone measured at about 230 MB) |
| Snapshot size at the object limit, identical tokens | < 50 KB |
| Input to visible response                          | < 100 ms |
| Animation length                                   | <= 150 ms, skippable |

A stress scenario (token doubling until the limit, four players) runs in CI from M2 on.

## 7. Decks and formats

**Import, in order of reliability**

1. **Paste or open a text file.** Always works; every deck site exports text.
   `DecklistParser` already handles MTGO, Arena and Archidekt dialects, sideboards,
   commanders, companions, printing hints and foil markers.
2. **Paste a URL.** `DeckSource` recognizes the site and picks a method:
   - Archidekt: JSON from `https://archidekt.com/api/decks/{id}/`. Unofficial and
     undocumented, public decks only, may change without notice.
   - MTGGoldfish: plain-text download of the deck, fed to the same parser. Endpoint to be
     confirmed against the live site in M2.
   - Moxfield: does not allow third-party fetching without their approval. The app says so
     and asks for a pasted text export. We can request approval later.
   - Any failure falls back to the paste box with a short explanation.
3. **Files from other clients** (Forge `.dck`, Cockatrice `.cod`, MTGO `.dek`): later.

Fetches come from the user's own machine, are rate-limited and identify the app honestly in
the User-Agent. We do not scrape pages.

**Resolution.** Card names are matched against the engine's card database. The import
result lists: cards not recognized (with suggestions), cards the engine cannot play yet, and
format problems. A deck can be saved with problems but not taken to a table.

**Formats are data.** `FormatRules` covers deck shape (size, copy limit, sideboard,
commanders). Card legality (sets, ban lists, Pauper rarity, colour identity, Highlander
points) is checked on the host against card data. Forge ships definitions for the
mainstream formats; ours live in `formats/*.toml` so community formats can be added or
updated without a release. Both Highlander variants are supported as separate formats:
Canadian (points list) and European (ban list), each with its own data file.

**Deck editor.** Search-as-you-type over the local card database (it fits in memory), a
list view first, with a visual grid later. Same validation as import.

## 7a. Special game modes

Formats change which decks are legal. These two change the rules of the game itself, so
each needs engine work beyond a data file. Both are planned after the core game works.

### Horde (co-operative, against an automated deck)

**As built (December 2026):** see decision 159 in `DECISIONS.md` and `engine-forge/.../Horde.java`. The
plan below is kept for the reasoning; two things turned out differently: the Horde is an ordinary AI seat
with a rules card (no separate controller was needed), and survivors keep separate life totals and turns.

Rules as commonly played: the players ("survivors") are one team with a shared life total
of 20 per player and three set-up turns before the horde acts. The horde has no pilot and
no life total. On its turn it reveals cards from its library until it hits a non-token
card and casts everything revealed for free. Its creatures have haste and must attack.
Damage dealt to the horde mills its library instead. Survivors win when the horde has no
library, hand or creatures; the horde wins when the team's life reaches zero.

How we build it:

- **The horde is a scripted seat, not an AI.** A `HordeController` follows the procedure
  above and makes any forced choice at random. This is cheaper and more faithful than
  asking a general AI to behave mindlessly.
- **Rules changes** are attached to the horde seat as a rules object in the command zone:
  damage-to-mill replacement, free casting, haste and must-attack, and the two win
  conditions. Forge users have built Horde this way with a custom card, which suggests the
  engine's existing effect system is enough. **[verify]**
- **Shared survivor turns and life.** The engine has Two-Headed Giant as a built-in
  variant with shared team turns (seen in the source in M0, not run). Fallback if it does
  not fit Horde: survivors take turns in
  sequence with a shared life total, and the horde acts after the last survivor.
- **AI teammates.** Empty survivor seats can be filled by the normal AI, so the mode works
  solo. The AI must treat the other survivors as allies.
- **Horde decks** import like any deck, with token cards listed in their own section.
  Difficulty settings: set-up turns, horde deck size, cards revealed per turn.
- Horde decks are mostly tokens, so this mode leans on the grouping and reserve in §6.

### Dandan (two players, one shared deck)

> **Built (December 2026):** playable solo and online. `SharedDeck` shares the zones and
> keeps ownership in line with who holds or controls each card. Not built: a Dandan-aware
> AI, the face-up top card convention, the format's mulligan rule.

Rules as commonly played: two players, 20 life each, sharing one 80-card library and one
graveyard. Anything that says "your library" or "your graveyard" means the shared one, and
the owner of a spell or permanent is whoever cast it.

How we build it:

- **Shared zones work.** In M0, pointing both players' library and graveyard at one zone
  let two AIs play five full games with no errors. It needs a small engine patch (the test
  used reflection) and the shared deck must belong to the seat set up last. Still to do:
  the owner-is-caster rule. **[verify]**
- **One deck per table.** The table host submits the shared list; `FormatRules.DANDAN`
  checks it is 80 cards. Known lists can be imported like any other deck.
- **AI.** In the M0 games the stock AI never attacked and both sides simply ran out of
  cards. It does not understand that the top of the library is also the opponent's next
  draw. A `dandan` AI profile adds heuristics on top:
  value top-of-library effects by who draws next, prefer putting bad cards on top before
  the opponent's draw, count Islands on both sides before committing an attacker. Expect a
  beatable opponent at first and improve it from recorded games.

## 8. Card data and images

- Nothing owned by Wizards is stored in this repository or in the installer.
- Rules text and card data come with the engine's card scripts.
- Card images are fetched from Scryfall on demand, by the user's own client, and cached on
  disk. We follow Scryfall's published rules: 50-100 ms between API requests, bulk data
  files instead of per-card lookups for building the local image index, full unmodified
  card images so artist and copyright stay visible, and no re-hosting or proxying through
  our server.
- Built in `CardImages`: one request at a time with a pause, an honest User-Agent, a disk
  cache under `data/cache/card-images`, and a cap on pictures held in memory (400 small, 40
  large). Tokens have no picture yet.
- Every card has a **text rendering** (name, cost, type line, rules text, P/T) drawn by the
  client. It shows instantly, while art loads, when offline, or always if the user turns
  images off. The whole game is playable in text mode.

## 9. Networking

> **Built so far (December 2026):** two ways in. Direct: the host's app listens on TCP port 47100 and joiners type its address (one network, a forwarded port, or a VPN). Relayed: the host registers with the relay (`server`, TCP port 47101) and gets a six-character join code; each joiner is paired with a fresh outbound connection from the host and the relay copies bytes between them. Every connection is encrypted between the two players' computers (X25519, then AES-256-GCM per frame), so the relay only forwards noise. A player who drops mid-game is held a seat for two minutes and rejoins with a ticket. Server tables exist: `DedicatedTable` is the table code with no host seat, registered with the relay as free; the first player to ask for one owns it. There is no lobby service: a fixed number of table containers run, one game per run. The messages are the ones described below, so the relay can carry them unchanged.

"Peer to peer" here means **host-authoritative**: one host runs the game and every client
connects to it. A true mesh, where every client runs the engine in lockstep, is ruled out
because the engine is not guaranteed deterministic across machines and hidden information
would have to live on every machine.

**Lobby and relay (Unraid).** A small service that:

- creates tables with a short join code. There is no public table list: joining is by
  code only (DECISIONS #14), which also removes the need for moderation tools in v1
- relays frames between clients and a host that cannot be reached directly
- starts dedicated host containers on request

**Connection ladder for a hosted table**

1. same LAN or directly reachable host: connect straight to it
2. otherwise: both sides connect outbound to the relay, which forwards frames

Game traffic is a few kilobytes per second at most and images never pass through the
server, so relaying everything is affordable on a home connection. NAT hole punching is an
optimization for later, only if relay load demands it.

**Trust model**

| Table type | Who can see hidden information | Use for |
|------------|-------------------------------|---------|
| Hosted     | the host player's machine holds full game state; a modified client could peek | friends |
| Dedicated  | only the server                | strangers, anything competitive |

Clients are never trusted in either mode: they send intents, the host validates them against
the current prompt, and views are redacted per seat before sending.

**Resilience.** Each client holds a resume token; on reconnect it gets a fresh snapshot.
Prompts have timeouts with a default action so one absent player cannot freeze a pod; an
absent player can be replaced by AI by table vote. If a hosting player quits, that game
ends (no host migration: the engine cannot be reliably serialized mid-game). Dedicated
tables do not have this problem.

**Safety of the public surface.** Frame size cap, per-connection rate limits, no Java
serialization anywhere, sanitized display names and chat, TLS terminated at a reverse proxy
or tunnel in front of the Unraid box, no account database in v1 (display name plus a locally
generated key pair for identity).

**Dedicated hosts.** One JVM per match with a fixed heap, so a runaway game cannot take
down others. The server has about 180 GB of RAM free, so at a provisional 1.5 GB per table
memory allows on the order of a hundred tables and is not the constraint; CPU cores and
upload bandwidth are. The starting cap is 40 concurrent dedicated tables, to be revised
once M0 gives real per-table numbers. Sharing one JVM between matches is therefore not
worth the risk.

## 10. Legal position (not legal advice)

- Wizards of the Coast's Fan Content Policy allows free, clearly unofficial fan content
  with a specific disclaimer, and forbids using their logos and trademarks as your own. A
  rules-enforcing game client is not something that policy clearly covers. Forge, XMage and
  Cockatrice have operated for years in this grey area, but none has permission, and a
  public release carries a real risk of a takedown request.
- What we do to stay as defensible as possible: free forever, no ads or donations tied to
  features, no Wizards trademarks in the name or icon, the disclaimer in the app and
  README, no card images or text in the repo or installers, images fetched by each user
  from Scryfall.
- Steam distribution is out of scope. "Runs on Steam Deck" means a Linux build added as a
  non-Steam game.
- Before going public, get an actual lawyer's read or at minimum accept the risk knowingly.

## 11. User interface

Minimal by rule: flat colours, one typeface, no textures, no sound by default. Layout for a
1280x800 screen first (Steam Deck), scaling up.

- table: opponents across the top (compact for 3+ opponents, expand on focus), your board
  and hand at the bottom, stack and prompt on the right, log collapsible
- every engine decision appears in one prompt panel with the same few widgets
- keyboard for everything (space = pass, numbers = choices); mouse and touch; gamepad
  mapping in M4
- auto-pass settings and stops per phase, since passing priority is most of what a player
  does
- zoom on hover or hold shows the full card image, or the text card

## 12. Testing

- core modules: unit tests (today dependency-free self tests, JUnit once CI has network)
- adapter: scripted games against known board states; AI-vs-AI soak runs on every Forge
  upgrade
- protocol: record and replay of real sessions; fuzzing of the decoder
- performance: the token stress scenario with frame-time and memory assertions
- network: relay tests with injected latency, loss and disconnects
