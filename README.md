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
- **Formats:** Commander, Constructed (60 cards), Dandan (two players, one shared deck) and Horde
  (one to three players together against a deck that plays itself; five Horde decks included).
- **Decks:** build them in the app, import from the clipboard, or drop text files in the
  `decks` folder. The preconstructed decks that come with the rules engine are offered too.
- **Card pictures** fetched as needed and kept on disk, with a text fallback.
- **Table comforts:** stops per player and per step, pass ahead, undo (a table setting),
  floating mana you can take back, reasons when a block is not allowed, a log of every game.

## Get it and play

Download the file for your computer from the
[latest release](https://github.com/romealone/mulligan-client/releases/tag/latest), unpack it
anywhere, and start Mulligan. Java is inside the download; nothing has to be installed.

| Computer | File | Start |
|----------|------|-------|
| Windows | `Mulligan-windows.zip` | `Mulligan\Mulligan.exe` |
| macOS (Apple silicon) | `Mulligan-mac-arm64.zip` | `Mulligan.app` |
| Linux, Steam Deck | `Mulligan-linux.tar.gz` | `Mulligan/bin/Mulligan` (run `Mulligan/add-to-menu.sh` once to put it in the applications menu) |

**The first start** tells you what is still missing and asks before fetching it: the Forge
rules engine (about 310 MB to download, once). It is downloaded from Forge's own release
page, checked, and set up by itself. After that everything except online play and new card
pictures works with no internet connection.

The downloads are not signed, so the first start needs an extra step:

- **Windows:** "More info", then "Run anyway".
- **macOS:** the first try says *"Mulligan" Not Opened*. Click **Done**, open **System
  Settings → Privacy & Security**, scroll down to *"Mulligan" was blocked*, and click
  **Open Anyway**. Needed once. (Or in Terminal: `xattr -dr com.apple.quarantine` followed
  by a space and the app dragged into the window.)

Your decks, settings, logs and the rules engine live in the `Mulligan` folder in your home
folder. **To update,** open Settings and press **Check for updates**: the app fetches the newest
build and starts again (this works once the project is public on GitHub). Or download the
new file and replace the old one; the `Mulligan` folder is kept either way.

**From the source instead** (needs Java 17 or newer): run `setup` once, then `build-app`,
then `play`. Decks and data are then in the project folder.

## Decks

Every deck is one text file in the `decks` folder (`Mulligan/decks` in your home folder). Plain lists as exported by Archidekt, Moxfield,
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

Everything for hosting (the relay, server tables, Docker files, set-up for Unraid) is in its
own project, [mulligan-server](https://github.com/romealone/mulligan-server). Players never
need it: the app plays solo by itself and connects to a server only if you give it one.

## What GitHub builds

Every push to `main` runs the checks, then builds the three downloads above and
`mulligan-app.jar`, and puts them on the **latest** release (see `.github/workflows/build.yml`).

## If something goes wrong

Every game writes its own log file to `Mulligan/data/logs/games/` in your home folder, and
each run of the app writes `data/logs/last-run.log` there. Those two files say what happened, including why a window froze.

## For developers

| Path | What it is |
|------|------------|
| `protocol/` | Messages and the table view shared by the app and the game host |
| `deckio/` | Reading deck lists |
| `engine-api/` | The seam to a rules engine: object limits, grouping of identical permanents |
| `host/` | Hosting a game: seats, the network, encryption, the relay client |
| `engine-forge/` | The adapter to Forge, a few patched Forge classes (`PATCHES.md`), and the engine checks |
| `client-core/`, `client-gdx/` | The window: menus, deck editor, the table |
| `app/` | The entry point that puts window and engine together, and the first-start set-up (`Launcher`) |
| `server/` | The relay's code (the app's tests use it); hosting files are in mulligan-server |
| `package.sh` | Makes the download for the computer it runs on |
| `tools/sync-server.sh` | Copies the shared code into a mulligan-server checkout |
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
