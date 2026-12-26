# Making the AI opponents better

The AI comes from the Forge rules engine: about 155 hand-written rule files, a look-ahead
layer, and profiles of about 350 numeric settings each. It is not a trained model, so
"training" here means measuring, tuning and extending it, with every change proven by
games before it is kept.

## The rule for every change

1. Say what should get better and how it will show in the numbers.
2. Play enough lab games before and after. Roughly: 400 games tell a 10-point difference
   in win rate from chance; 2,500 are needed for 4 points; 10,000 for 2 points.
3. Keep the change only if the target number improves and nothing else gets worse:
   win rate against the old version, games that get stuck, seconds per game.
4. Write the result in the table at the end of this file.

## Phase 0: measure (built)

`AiLab` plays AI against AI with no window and records, for every game, the winner, length
and time, and for every card each AI held: whether it was played, and whether it was "held
back" (never played although the AI had the lands for it on two or more of its turns).

    ./lab.sh play results 8 format=Commander decks=decks/a.dck,decks/b.dck,... games=500
    ./lab.sh report results
    (on the server: server/docker-compose.lab.yml)

## Phase 1: baseline (started)

Run the lab at scale on the server over the built-in decks and the owner's own decks, for
each format, and keep the reports. First small runs (Constructed, a few hundred games):

- Blue Skies wins about a quarter of its games, Red Aggro about a third or less; White
  Soldiers and Black Midrange win most. Part of that is the decks, part is how the AI plays them.
- Lava Spike is held back in about 4 games in 10: the AI does not aim burn at the player.
- Counterspell and Essence Scatter are held back in about 1 game in 4.
- Sign in Blood is held back in about 1 game in 5.
- Profiles (359 games, too few to be sure): Hardest and Reckless won about 57%, the
  others 44 to 48%.

## Phase 2: quick, safe gains

- [x] AI strength setting in the app (the engine's own profiles).
- [ ] Mark cards in the deck list that the engine says the AI cannot use (2,473 of 34,465
      cards are flagged so, another 2,133 "only by chance").
- [ ] Give AI opponents decks without such cards by default.

## Phase 3: tune the settings by self-play

Search the profile settings with the lab: change a few, play a batch against the current
best, keep the winner, repeat. One profile per format, since two-player and four-player
games reward different habits. Needs the server; days of machine time, little human time.

## Phase 4: fix what the reports point at

For each mechanic or card type the reports show as badly played (most "held back" first,
the owner's decks first): read how the engine decides, write the missing rule, and prove
it in the lab. These are patches to engine files and are listed in `engine-forge/PATCHES.md`.

## Phase 5: keep it honest

- Rerun the baseline after every engine update.
- Offer fixes to the Forge project where they are general.

## Results

| Date | Change | Games | Result | Kept |
|------|--------|-------|--------|------|
| 2026-12-16 | Lab built; first baseline (see Phase 1) | 610 | numbers above | n/a |
