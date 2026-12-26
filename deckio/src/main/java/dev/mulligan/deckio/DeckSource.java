package dev.mulligan.deckio;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Recognizes deck-site URLs and says how a deck can be fetched from them.
 *
 * <p>URL import is best effort: none of these sites offers a stable, documented public API,
 * and endpoints change. Pasted text ({@link DecklistParser}) is the path that always works,
 * and the UI must offer it whenever a fetch fails.
 */
public record DeckSource(Site site, String deckId, Method method, String fetchUrl) {

    public enum Site { ARCHIDEKT, MTGGOLDFISH, MOXFIELD }

    public enum Method {
        /** Fetch JSON from the site and map it to a {@link Deck}. */
        JSON_API,
        /** Fetch a plain-text decklist and feed it to {@link DecklistParser}. */
        TEXT_DOWNLOAD,
        /** The site does not allow third-party fetching; ask the user to paste a text export. */
        PASTE_ONLY
    }

    private static final Pattern ARCHIDEKT =
            Pattern.compile("archidekt\\.com/(?:api/)?decks/(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern GOLDFISH =
            Pattern.compile("mtggoldfish\\.com/deck/(?:download/|arena_download/)?(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern MOXFIELD =
            Pattern.compile("moxfield\\.com/decks/([A-Za-z0-9_-]+)", Pattern.CASE_INSENSITIVE);

    public static Optional<DeckSource> recognize(String input) {
        String s = input.strip();
        Matcher m = ARCHIDEKT.matcher(s);
        if (m.find()) {
            // Unofficial, undocumented endpoint; public decks only. Verify before each release.
            return Optional.of(new DeckSource(Site.ARCHIDEKT, m.group(1), Method.JSON_API,
                    "https://archidekt.com/api/decks/" + m.group(1) + "/"));
        }
        m = GOLDFISH.matcher(s);
        if (m.find()) {
            // TODO(M2): confirm this text-download endpoint against the live site.
            return Optional.of(new DeckSource(Site.MTGGOLDFISH, m.group(1), Method.TEXT_DOWNLOAD,
                    "https://www.mtggoldfish.com/deck/download/" + m.group(1)));
        }
        m = MOXFIELD.matcher(s);
        if (m.find()) {
            return Optional.of(new DeckSource(Site.MOXFIELD, m.group(1), Method.PASTE_ONLY, null));
        }
        return Optional.empty();
    }
}
