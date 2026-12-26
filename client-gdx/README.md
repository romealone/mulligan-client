# client-gdx

The game window: libGDX on the LWJGL3 backend. One class so far, `TableApp`.

It draws only from protocol views (`View.Game`, `View.Prompt`, `View.CardInfo`) handed over
by a `SeatLink`, and answers prompts through it. It imports nothing from the engine.

## Screens

`TableApp` is the window, the game table and a small drawing and input toolkit. `Menus`
holds everything else and uses that toolkit:

- **Home**: Play solo, Decks, Open decks folder, How to play, Quit; Host, Join, Horde and
  Dandan are shown greyed out until they exist
- **Play solo**: format, number of AI opponents, your deck, the opponents' deck or a random
  one each, a check of the deck's shape and of cards the engine does not know
- **Decks**: the contents of the decks folder; new, import from clipboard, edit, duplicate, delete
- **Deck editor**: name, quantities, section per card (Main, Commander, Sideboard, Maybe),
  card search over the engine's whole card list with hover to read
- **Settings**: AI speed, interface size, whether the side panel starts open
- **How to play**

The menus reach the machine through `LocalServices` (decks folder, card search, start a
game) and never touch the engine.

## What the table does today

- the board in quadrants: you bottom left, opponents clockwise; two players get top and
  bottom halves
- a bar across the middle of the table: whose turn it is, every step of the turn with the
  current one lit, and the last thing that happened; the active player's area is shaded
- tapped cards are turned sideways
- small text tiles tinted by colour, meant to be recognised rather than read; identical
  permanents are one tile with a count; tiles shrink as a zone fills and the overflow
  becomes one "+N more" tile
- point at any card to open it large next to the mouse, with full text
- side panel with the prompt, buttons, stack and log; **Hide** or the Tab key folds it into
  one row above your hand that still has the prompt and its buttons
- cards you may pick are outlined; click them, or use the buttons, or the keys
  (Space or Enter = first button, Esc = second, 1 to 9 = that button)
- multi-pick prompts with a Done button
- graveyard, exile, command zone and crowded battlefields open as a scrolling list
- opponents' actions are paced so a turn can be followed; the top of the stack is shown as a card, and instants and sorceries stay on show for a second
- combat arrows: red from each attacking stack to the player or permanent it attacks, blue from blockers to what they block
- card pictures (`CardImages`): fetched from Scryfall one at a time the first time a card is seen, cached under `data/cache/card-images`, with text tiles until a picture arrives and for tokens; live values a picture cannot show are small labels over the art, never over the name or the bottom line
- info bars with life and graveyard icons; graveyard, exile and command zone always listed
- tokens past the table limit appear as an "in reserve" pill
- window scaling; redraws only when the state or the mouse changes

## Not yet

Token pictures, animations, gamepad, search by anything other than name, import straight from a deck-site link.

## Rules for this module

- Never import engine classes. Talk to a host through `SeatLink` only.
- Apply state first, animate second. Ask `AnimationBudget` before animating anything.
- The number of tiles drawn is bounded by the screen, never by the board. One tile per `PermanentGroup`.
- Every card must be drawable as text with no image available.
- Design for 1280x800 first.

## Checking it without a screen

`MULLIGAN_AUTOPLAY=40 MULLIGAN_SHOT=/tmp/shot.png` makes the app play 40 random moves, save
a screenshot and quit. Under `xvfb-run` this works on a machine with no display.
