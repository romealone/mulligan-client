# Mulligan

A plain, fast, free desktop client for playing a well-known trading card game with the
rules enforced: solo against computer opponents, or online with friends. Windows, macOS,
Linux and Steam Deck. Nothing fancy on purpose: few animations, quick to respond.

The rules and the computer opponents are [Forge](https://github.com/Card-Forge/forge)'s.
Mulligan is the window, the table, the networking and the server around it.

**Status: playable, still in development.** Expect rough edges.

## What it does

- **Solo** against one to three computer opponents, each with its own deck.
- **Online** with friends: host from your own computer, join by a six-character code through
  a small relay server you run yourself, or play on a server table so that nobody's home
  connection carries the game. Connections are encrypted between the players.
- **Formats:** Commander, Constructed (60 cards) and Dandan (two players, one shared deck).
- **Decks:** build them in the app, import from the clipboard, or drop text files in the
  `decks` folder. The preconstructed decks that come with the rules engine are offered too.
- **Card pictures** fetched as needed and kept on disk, with a text fallback.
- **Table comforts:** stops per player and per step, pass ahead, undo (a table setting),
  floating mana you can take back, reasons when a block is not allowed, a log of every game.

## Get it and play

Needs Java 17 or newer, and git.

1. `git clone https://github.com/romealone/mulligan.git` and go into the folder.
2. Run `setup.bat` (Windows) or `./setup.sh` once. It downloads the Forge release (about
   300 MB) and unpacks it into `third_party/`.
3. Run `update.bat` or `./update.sh`. This gets the app itself: built on your computer if a
   JDK is installed, otherwise downloaded from this repository's "latest" release (that needs
   the GitHub command line tool `gh`, signed in, while the repository is private).
4. Run `play.bat` or `./play.sh`.

**To update later,** run `update.bat` or `./update.sh` again.

## Decks

Every deck is one text file in `decks/`. Plain lists as exported by Archidekt, Moxfield,
MTGGoldfish or Arena work, and so do Forge `.dck` files. A deck with a Commander section is
offered for Commander; the others for Constructed. Your decks stay on your computer: the
folder is not part of the repository, apart from the Dandan starter list.

On every deck list in the app, the **Your Decks** and **Precons** tabs switch between your
own files and the preconstructed decks, and the search box filters by name.

## Playing with friends

1. Everyone needs the same version of the app.
2. One person chooses **Host game**, picks the format, the seats and a deck, and opens the table.
3. The others choose **Join game** and type the address or code they were given.
4. The host starts the game.

Without a server this is a direct connection on port 47100: fine on one home network; over
the internet the host has to forward that port or everyone shares a VPN.

With **your own server**, friends join by code from anywhere and only the server needs a
port (47101). The server can also hold **server tables**, where the game runs on the server
instead of on a player's computer. If a player's connection drops, the app reconnects by
itself and the seat is held for two minutes.

## Your own server

The server is one container holding the relay and as many tables as you want games at
once (or two containers, with the relay kept apart). GitHub builds the image on every push
to `main`, and the server replaces it with the newest build by itself once a day. Set-up for Unraid or any machine with
Docker is in [server/README.md](server/README.md).

## What GitHub builds

Every push to `main` runs the checks and publishes (see `.github/workflows/build.yml`):

- `mulligan-app.jar` on the **latest** release, which is what `update` downloads;
- the server image `ghcr.io/romealone/mulligan-server` (relay and server tables).

## If something goes wrong

Every game writes its own log file to `data/logs/games/`, and each run of the app writes
`data/logs/last-run.log`. Those two files say what happened, including why a window froze.

## For developers

| Path | What it is |
|------|------------|
| `protocol/` | Messages and the table view shared by the app and the game host |
| `deckio/` | Reading deck lists |
| `engine-api/` | The seam to a rules engine: object limits, grouping of identical permanents |
| `host/` | Hosting a game: seats, the network, encryption, the relay client |
| `engine-forge/` | The adapter to Forge, a few patched Forge classes (`PATCHES.md`), and the engine checks |
| `client-core/`, `client-gdx/` | The window: menus, deck editor, the table |
| `app/` | The entry point that puts window and engine together |
| `server/` | The relay, and the container files |
| `docs/` | Architecture, roadmap, and every decision with its reason (`DECISIONS.md`) |

`gradle check` (JDK 21, Gradle 8) builds the modules and runs their self-tests. The modules
that need Forge are included once `setup` has been run. `build-app.bat` / `./build-app.sh`
builds `mulligan-app.jar`, the file `play` runs. The checks that play on the real engine
live in `engine-forge/src/check`; the GitHub build runs a set of them.

## Licence

GPL-3.0-or-later, because the project links the Forge rules engine and includes patched
copies of a few of its files. See `LICENSE` and `NOTICE.md`.

## Disclaimer

Mulligan is unofficial Fan Content permitted under the Fan Content Policy. Not
approved/endorsed by Wizards. Portions of the materials used are property of Wizards of
the Coast. ©Wizards of the Coast LLC.
