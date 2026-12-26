# Roadmap

Each milestone ends with something you can run. Order matters more than dates.

## M0: Prove the engine seam (done 2026-12-14, see M0-FINDINGS.md)

- [x] Get Forge at a tagged release (2.0.16 prebuilt) and drive it from our own `main`
- [x] Headless AI-vs-AI game, then four-player Commander
- [x] Human seat answering decisions from the console (`engine-forge/spike/play.bat`)
- [x] Read Forge's view objects and print a board
- [x] Wide-board stress, engine alone and with AI. Result: object limit cut to 250 per player; AI is slow on wide boards
- [x] Find where token creation can be limited (`CreateToken` replacement event; read, not run)
- [x] Dandan feasibility: shared library and graveyard ran five full AI games
- [x] Horde feasibility: shared team turns exist in the engine (read, not run)
- [ ] Measure on a Steam Deck and on the owner's PC
- [ ] Run the token limit hook and the reserve refill
- [ ] Run Horde's rule changes through the effect system

Result: go with Forge.

## M1: Solo vertical slice (in progress)

- [x] `engine-forge` adapter: boot, human seat (`ForgeSeat`), view mapping with grouping (`ViewMapper`), table start (`ForgeTable`)
- [x] `host`: `SeatLink`, the in-process form of the protocol (snapshot, prompt, answer)
- [x] `client-gdx`: quadrant board, small text tiles, hover card, hand, collapsible prompt panel, stack, log
- [x] Play 1v1 and four-player Commander against AI to completion in the window
- [x] Plain-text decklists accepted as well as Forge `.dck` files
- [ ] Run and confirm on the owner's Windows PC (so far only checked on Linux under a virtual display)
- [x] Combat arrows: attackers to the player or permanent they attack, blockers to what they block
- [x] Real prompts for ordering, scry-style top or bottom choices, and dividing combat damage among blockers
- [ ] Still answered automatically: sideboarding, dividing non-combat amounts, free number and text entry
- [x] Graveyards, exile, command zone and a crowded battlefield open as a list from the info bar or the "+N" tile
- [x] Home screen, solo set-up (format, decks, opponents), quit to menu and play again
- [x] Decks folder; deck list with import from clipboard; basic deck editor with card search (pulled forward from M2)
- [x] Token limit and token reserve in the engine (`TokenGate`, one patched Forge line), shown on the table as an "in reserve" pill
- [x] Instants and sorceries are held on show for a second; whatever is on top of the stack is drawn as a card at the edge of the board
- [ ] Token limit for copy effects that do not go through token creation
- [x] AI decision timeout lowered from 5 s to 3 s
- [ ] AI on wide boards: measure on real hardware, decide on the caching patch
- [x] Private engine data folder (`data/forge`), separate from any normal Forge installation
- [x] AI pacing: a pause after each opponent action, adjustable in Settings
- [x] Settings screen (AI speed, interface size, side panel), saved in `data/settings.properties`
- [x] Visual pass: regular and bold fonts, rounded shapes, anti-aliasing, calmer palette
- [ ] Put the wire `Transport` between client and host (today they share a process and an interface)
- [ ] Self-contained packaged build (bundled Java) for Windows and Linux

## M2: Real decks, real formats

- [x] Card pictures from Scryfall on demand with a disk cache, a memory cap and text fallback; switch in Settings. Checked against a stand-in server; the real download has not been run yet
- [ ] Pictures for tokens (they stay as text tiles for now)
- [ ] Import straight from a deck-site link: Archidekt, MTGGoldfish (clipboard import works today)
- [ ] Format definitions as data; legality checks on the host
- [ ] Deck editor: search by type, colour and text; legality per format; card images
- [ ] Four-player Commander against AI
- [ ] Canadian and European Highlander data files
- [ ] Token grouping and token reserve end to end; stress scenario in CI
- [ ] Move self tests to JUnit; CI on GitHub Actions

## M3: Online

- [x] JSON codec for the protocol (`Wire`), length-prefixed frames over TCP
- [x] Hosted tables, first form: Host game opens a table on port 47100, friends use Join game and type the host's address. Works on one network, or across the internet with a forwarded port or a VPN
- [x] Mixed human and AI pods (any seat can be Open, AI or Closed)
- [x] `server`: relay with join codes, Dockerfile and Compose file for Unraid (the host no longer forwards a port; only the server does). Container files are written but have not been run yet
- [ ] WebSocket front for the relay so it can sit behind a reverse proxy
- [x] Encryption between players' computers (X25519 + AES-GCM), with a check number in the lobby
- [x] Dedicated ("server") tables: a headless table container registers with the relay, the first player to ask for one sets it up and starts it; one game per container run. Container files are written but have not been run under Docker yet
- [ ] Start table containers on demand; accounts or a server password
- [x] Reconnect: a dropped player's seat is held for two minutes and their app rejoins by itself; hosts get their code back after a relay restart
- [ ] If a player-hosted game's host drops, the game is lost (use a server table to avoid this)
- [ ] Prompt timeouts, AI takeover, spectators
- [ ] Check that both sides run the same app and rules data before the game starts

## M3.5: Special modes (each only if its M0 check passed)

- [ ] Horde: scripted horde seat, rules object, horde deck import, difficulty settings
- [ ] Horde: AI teammates for solo play; online co-op
- [x] Dandan: shared library and graveyard, holder-or-controller counts as owner, one shared deck from the first seat, built-in 80-card list (`decks/dandan.dck`); solo against the AI and online
- [ ] Dandan: the AI uses the engine's "Reckless" profile so that it attacks; it has no understanding of the shared library yet
- [ ] Dandan: face-up top card for cards both players know about, and the format's own mulligan rule

## M4: Polish

- [x] Blocking by clicking your creature then the attacker; hand reordering by drag and drop; card pictures fetched ahead of the game
- [x] Minimal animations: arriving cards fade in (new ones with a ring), leaving ones fade out as an outline, damaged creatures flash, life totals show the change, combat arrows grow, drawn cards fade into the hand. At most 24 at once; can be switched off in Settings
- [ ] Gamepad mapping and Steam Deck packaging (AppImage or Flatpak)
- [ ] macOS build, signing and notarization
- [ ] Auto-pass, stops, keyboard shortcuts, settings
- [ ] Accessibility: scalable text, colour-blind-safe indicators

## M5: Public release

- [ ] GPL-3.0 compliance: licence text, source offer, third-party notices
- [ ] Legal review of the distribution plan (ARCHITECTURE §10)
- [ ] Update channel and version-mismatch messaging
- [ ] Abuse controls on the lobby: rate limits on table creation and join attempts

## Later, unordered

- Counted token stacks inside the engine (research)
- "Repeat N times" loop shortcut
- NAT hole punching to bypass the relay
- Sealed and draft
- Replays
- Moxfield import with their approval
