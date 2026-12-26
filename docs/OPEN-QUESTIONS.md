# Open questions

Answered questions move to [DECISIONS.md](DECISIONS.md).

## For the project owner

1. **Token reserve rules.** ARCHITECTURE §6 has a table of how the placeholder stack
   behaves. Two calls to confirm: a board wipe also empties the reserve, and reserved
   tokens do not count for "number of creatures you control". Note the real-token limit
   is now 250 per player, not 5,000 (M0-FINDINGS.md).
2. **Horde turn structure.** If the engine cannot do shared team turns, is "survivors take
   turns one after another, shared life, horde goes last" an acceptable version?
3. **Horde decks.** Import only, or should the app ship with a few horde lists (card names
   only) ready to play?
4. **Dandan list.** Which 80-card list should be the built-in default?
5. **Name.** "Mulligan" is a placeholder. Anything without Wizards trademarks works.
6. **How the server is exposed.** Port forward with a reverse proxy, or a tunnel service
   so your home IP stays hidden? Both work with WebSockets.
7. **Server CPU and upload speed.** RAM is plentiful; how many cores can this use, and
   what is the upload bandwidth?
8. **Identity.** Display names only, or accounts later (friends lists, saved decks in the
   cloud)? v1 assumes names only and decks stored locally.
9. **macOS.** Signing and notarizing needs an Apple Developer account (paid yearly).
   Without it users must bypass a security warning.
10. **Legal comfort.** Read ARCHITECTURE §10. Are you comfortable releasing publicly with
    that risk, or should the first public step be invite-only?

## Still to measure or run (left over from Milestone 0)

- Startup, memory and turn times on a Steam Deck and on the owner's PC
- AI turn times on wide boards with a lower decision timeout
- The token limit hook on the `CreateToken` replacement event, and the reserve refill
- Owner-is-caster for Dandan
- Horde's rule changes through the engine's effect system; Two-Headed Giant team turns
- Which card data the client needs locally for text rendering and deck search
