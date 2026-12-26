package dev.mulligan.forge;

import java.nio.file.Path;

/** Checks that the printed power/toughness (not the live one) is what the table is told. {@code PrintedStatsCheck <forgeDir> <dataDir>} */
public final class PrintedStatsCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        String[][] want = {{"Lord of Extinction", "*/*"}, {"Tarmogoyf", "*/1+*"}, {"Grizzly Bears", "2/2"},
                {"Serra Angel", "4/4"}, {"Nighthowler", "0/0"}, {"Not A Real Card", "9/9"}};
        boolean ok = true;
        for (String[] w : want) {
            String got = ViewMapper.printedStats(w[0], "9/9");
            boolean pass = got.equals(w[1]);
            ok &= pass;
            System.out.println((pass ? "ok   " : "FAIL ") + w[0] + " -> " + got + (pass ? "" : " (wanted " + w[1] + ")"));
        }
        System.exit(ok ? 0 : 1);
    }
}
