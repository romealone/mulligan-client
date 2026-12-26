package dev.mulligan.forge;

/** Checks the plain-words rewriting of log lines. Needs no engine. */
public final class LogWordsCheck {
    private static int n;
    private static void same(String raw, String want) {
        String got = LogWords.log(raw);
        if (!java.util.Objects.equals(got, want)) { System.out.println("FAILED: " + raw + "\n   got: " + got + "\n  want: " + want); System.exit(1); }
        n++;
    }
    public static void main(String[] a) {
        same("You has restored control over themself", null);
        same("AI 1 has restored control over themself", null);
        same("You has kept a hand of 7 cards", "You have kept a hand of 7 cards");
        same("AI 1 (Green Stompy) has kept a hand of 7 cards", "AI 1 (Green Stompy) has kept a hand of 7 cards");
        same("You has mulliganed down to 6 cards.", "You have mulliganed down to 6 cards.");
        same("You played Forest (53)", "You played Forest");
        same("Turn 5 (You)", "Turn 5 (You)");
        same("Llanowar Elves (19) - Creature 1 / 1", "Llanowar Elves enters the battlefield (1/1 creature).");
        same("Glorious Anthem (12) - Enchantment", "Glorious Anthem enters the battlefield.");
        same("Rancor (33) - Attach to Llanowar Elves (19)", "Rancor: Attach to Llanowar Elves");
        same("Giant Growth (16) - Saproling Token (126) gets +3/+3 until end of turn.", "Giant Growth: Saproling Token gets +3/+3 until end of turn.");
        same("Saproling Migration (57) - You creates two 1/1 green Saproling creature tokens.", "Saproling Migration: You create two 1/1 green Saproling creature tokens.");
        same("You discards Forest (70).", "You discard Forest.");
        same("You searches their library.", "You search their library.");
        same("You copies it.", "You copy it.");
        same("You passes.", "You pass.");
        same("You cast Grizzly Bears", "You cast Grizzly Bears");
        same("You didn't block Saproling Token (126). You didn't block Saproling Token (127).", "You didn't block Saproling Token. You didn't block Saproling Token.");
        same("AI 1 assigned Goblin Piker (127) to attack You.", "AI 1 assigned Goblin Piker to attack You.");
        same("Life: You 20 > 16", "You lose 4 life (20 to 16).");
        same("Life: AI 2 (EDH green) 39 > 35", "AI 2 (EDH green) loses 4 life (39 to 35).");
        same("Life: Ann 18 > 21", "Ann gains 3 life (18 to 21).");
        same("Raging Goblin (118) was put into Graveyard from Battlefield.", "Raging Goblin went from the battlefield to the graveyard.");
        same("2 Saproling Token come in from You's reserve; 999999851 left.", "2 more Saproling Token come in from your reserve (999,999,851 still waiting).");
        same("1 Saproling Token come in from Ann's reserve; 12 left.", "1 more Saproling Token comes in from Ann's reserve (12 still waiting).");
        same("Shock (4) ability fizzles.", "Shock: the ability does nothing, because its target is no longer there.");
        same("When Rancor is put into a graveyard from the battlefield, return Rancor to its owner's hand. [Zone Changer: Rancor (33)]",
                "When Rancor is put into a graveyard from the battlefield, return Rancor to its owner's hand.");
        same("You surveiled 2 card(s) to the graveyard", "You surveiled 2 cards to the graveyard");
        String[][] questions = {
                {"Grizzly Bears - Creature 2 / 2 Pay Mana Cost: {1}{G}", "Pay {1}{G} for Grizzly Bears. Tap what you want to pay with, or let the game pay."},
                {"Giant Growth - Target creature gets +3/+3 until end of turn. Select target creature", "Giant Growth: choose target creature."},
                {"Apply replacement effect of Commander Effect? If a commander would be put into its owner's hand or library from anywhere, its owner may put it into the command zone instead.", "Your commander is leaving the battlefield. Put it back in the command zone instead?"},
                {"AI can't play these cards well from AI 2 (EDH black)'s Deck", "Heads up: the AI does not play these cards from AI 2 (EDH black)'s deck well."},
                {"Choose optional costs", "Optional costs: pick any you want to pay."}};
        for (String[] q : questions) if (!LogWords.prompt(q[0]).equals(q[1])) { System.out.println("FAILED prompt: " + LogWords.prompt(q[0])); System.exit(1); }
        dev.mulligan.forge.TableWords.Move mv = dev.mulligan.forge.TableWords.priority("MAIN1", true, "You", null, false, null);
        if (!mv.pass().equals("Go to combat")) { System.out.println("FAILED words: " + mv); System.exit(1); }
        mv = dev.mulligan.forge.TableWords.priority("END_OF_TURN", false, "Alex", null, false, null);
        if (!mv.text().equals("Alex's end step. Last chance to do something before the next turn.") || !mv.pass().equals("Pass")) { System.out.println("FAILED words: " + mv); System.exit(1); }
        mv = dev.mulligan.forge.TableWords.priority("MAIN1", false, "Alex", "Lightning Bolt", false, "Alex");
        if (!mv.text().equals("Alex's Lightning Bolt is about to resolve. Respond to it, or let it happen.") || !mv.pass().equals("No response")) { System.out.println("FAILED words: " + mv); System.exit(1); }
        if (!dev.mulligan.forge.TableWords.attackers(0, false).pass().equals("No attacks") || !dev.mulligan.forge.TableWords.blockers(2).pass().equals("Block with 2 creatures")) { System.out.println("FAILED words: combat"); System.exit(1); }
        if (!LogWords.prompt("AI 1 (Green Stompy) is going first. You, you are going 2nd. Do you want to keep your hand?").equals("AI 1 (Green Stompy) is going first. You are going second. Do you want to keep your hand?")) { System.out.println("FAILED prompt: " + LogWords.prompt("AI 1 (Green Stompy) is going first. You, you are going 2nd. Do you want to keep your hand?")); System.exit(1); }
        System.out.println("log words: " + (n + 1) + " checks passed");
    }
}
