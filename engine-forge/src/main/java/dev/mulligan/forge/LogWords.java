package dev.mulligan.forge;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the rules engine's log and prompt lines into plain sentences.
 *
 * <p>The engine builds its lines from templates meant for a name in the third person
 * ("{0} has kept…") and tags every card with an internal number. With a player called
 * "You" that gives "You has kept", "You creates", "Forest (53)". This class fixes the
 * grammar, drops the numbers and bookkeeping lines, and rewords the terse ones.
 */
final class LogWords {
    private LogWords() {}

    private static final Pattern ID = Pattern.compile("\\s\\((\\d+)\\)");
    private static final Pattern LIFE = Pattern.compile("^Life: (.+) (-?\\d+) > (-?\\d+)$");
    private static final Pattern MOVED = Pattern.compile("^(.+) was put into (\\w+) from (\\w+)\\.$");
    private static final Pattern ENTERS_CREATURE = Pattern.compile("^(.+?) - Creature (-?\\d+|\\*) / (-?\\d+|\\*)$");
    private static final Pattern ENTERS = Pattern.compile("^(.+?) - (Artifact|Enchantment|Planeswalker|Battle|Land)( .*)?$");
    private static final Pattern FIZZLE = Pattern.compile("^(.+) ability fizzles\\.$");
    private static final Pattern RESERVE = Pattern.compile("^(\\d+) (.+) come in from (.+)'s reserve; (\\d+) left\\.$");
    /** "You" as the subject, followed by a verb in the third person: at the start, or after "- ", ": " or ". ". */
    private static final Pattern YOU_VERB = Pattern.compile("(^|- |: |\\. )You ([a-z']+)\\b");
    private static final Set<String> NOT_VERBS = Set.of("this", "always", "its", "as", "plus", "minus", "less", "unless", "across", "towards", "yours", "perhaps");

    /** A log line in plain words, or null if the line tells the players nothing. */
    static String log(String raw) {
        if (raw == null) return null;
        String s = raw.replaceAll("\\s+", " ").trim();
        if (s.isEmpty()) return null;
        if (s.contains("has restored control over themself")) return null;      // bookkeeping after every turn; not an event
        s = ID.matcher(s).replaceAll("");
        s = s.replaceAll("\\s*\\[Zone Changer: [^\\]]*\\]", "").trim();     // an engine note, not part of the card's text

        Matcher m = LIFE.matcher(s);
        if (m.matches()) {
            int from = Integer.parseInt(m.group(2)), to = Integer.parseInt(m.group(3));
            String who = m.group(1).equals("You") ? "You" : m.group(1);
            String verb = to < from ? (who.equals("You") ? "lose " : "loses ") : (who.equals("You") ? "gain " : "gains ");
            return who + " " + verb + Math.abs(to - from) + " life (" + from + " to " + to + ").";
        }
        m = RESERVE.matcher(s);
        if (m.matches()) {
            boolean one = m.group(1).equals("1");
            String whose = m.group(3).equals("You") ? "your" : m.group(3) + "'s";
            return m.group(1) + " more " + m.group(2) + (one ? " comes" : " come") + " in from " + whose + " reserve (" + String.format(Locale.US, "%,d", Long.parseLong(m.group(4))) + " still waiting).";
        }
        m = MOVED.matcher(s);
        if (m.matches()) return m.group(1) + " went from " + zone(m.group(3)) + " to " + zone(m.group(2)) + ".";
        m = ENTERS_CREATURE.matcher(s);
        if (m.matches()) return m.group(1) + " enters the battlefield (" + m.group(2) + "/" + m.group(3) + " creature).";
        m = ENTERS.matcher(s);
        if (m.matches()) return m.group(1) + " enters the battlefield.";
        m = FIZZLE.matcher(s);
        if (m.matches()) return m.group(1) + ": the ability does nothing, because its target is no longer there.";

        if (!s.startsWith("Turn ")) s = s.replaceFirst("^([^:]{2,60}?) - ", "$1: ");   // "Giant Growth - Elves gets +3/+3" reads better with a colon
        s = s.replace("card(s)", "cards").replace("You's", "your").replace("You, you are", "You are");
        s = youGrammar(s);
        s = s.replaceFirst("^your ", "Your ");
        return s;
    }

    /** A prompt in plain words. Never null. */
    static String prompt(String raw) {
        if (raw == null) return "";
        String s = ID.matcher(raw.replaceAll("\\s+", " ").trim()).replaceAll("");
        s = s.replace("You, you ", "You ").replace("going 1st", "going first").replace("going 2nd", "going second")
                .replace("going 3rd", "going third").replace("going 4th", "going fourth").replace("You's", "your");
        return youGrammar(question(s));
    }

    private static final Pattern PAY = Pattern.compile("^(.+?) - .*Pay Mana Cost: (.+)$");
    private static final Pattern TARGET = Pattern.compile("^(.+?) - .*\\bSelect (target .+?)\\.?$");
    private static final Pattern REPLACE = Pattern.compile("^Apply replacement effect of (.+?)\\? ?(.*)$");
    private static final Pattern AI_WEAK = Pattern.compile("^AI can't play these cards well from (.+?)'s Deck$");

    /** The engine's stock questions, said the way a player across the table would say them. */
    static String question(String s) {
        Matcher m = PAY.matcher(s);
        if (m.matches()) return "Pay " + m.group(2).trim() + " for " + m.group(1).trim() + ". Tap what you want to pay with, or let the game pay.";
        m = TARGET.matcher(s);
        if (m.matches()) return m.group(1).trim() + ": choose " + m.group(2).trim() + ".";
        m = REPLACE.matcher(s);
        if (m.matches()) {
            if (m.group(1).equals("Commander Effect")) return "Your commander is leaving the battlefield. Put it back in the command zone instead?";
            return "Use " + m.group(1) + "?" + (m.group(2).isBlank() ? "" : " " + m.group(2));
        }
        m = AI_WEAK.matcher(s);
        if (m.matches()) return "Heads up: the AI does not play these cards from " + m.group(1) + "'s deck well.";
        if (s.equals("Choose optional costs")) return "Optional costs: pick any you want to pay.";
        return s;
    }

    /** "You has kept" to "You have kept", "You creates" to "You create". */
    static String youGrammar(String s) {
        Matcher m = YOU_VERB.matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String verb = m.group(2), fixed = plural(verb);
            m.appendReplacement(out, Matcher.quoteReplacement(m.group(1) + "You " + fixed));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** The verb form that goes with "you": has to have, is to are, creates to create. Words that are not such verbs come back unchanged. */
    static String plural(String verb) {
        switch (verb) {
            case "has": return "have";
            case "is": return "are";
            case "was": return "were";
            case "doesn't": return "don't";
            case "isn't": return "aren't";
            case "hasn't": return "haven't";
            case "wasn't": return "weren't";
            default: break;
        }
        if (NOT_VERBS.contains(verb) || verb.contains("'") || verb.length() < 4 || !verb.endsWith("s") || verb.endsWith("ss")) return verb;
        if (verb.endsWith("ies")) return verb.substring(0, verb.length() - 3) + "y";
        if (verb.endsWith("sses") || verb.endsWith("ches") || verb.endsWith("shes") || verb.endsWith("xes") || verb.endsWith("zzes") || verb.endsWith("oes"))
            return verb.substring(0, verb.length() - 2);
        return verb.substring(0, verb.length() - 1);
    }

    private static String zone(String z) {
        switch (z) {
            case "Battlefield": return "the battlefield";
            case "Graveyard": return "the graveyard";
            case "Hand": return "a hand";
            case "Library": return "a library";
            case "Exile": return "exile";
            case "Stack": return "the stack";
            case "Command": return "the command zone";
            default: return z.toLowerCase(Locale.ROOT);
        }
    }
}
