package dev.mulligan.spike;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Where a human seat's answers come from. Every engine question is reduced to "pick
 * min..max of these labelled options" or "pick a number", which is exactly the shape of
 * {@code View.Prompt} in the protocol module.
 */
public interface Decider {
    List<Integer> choose(String title, List<String> options, int min, int max);
    long number(String title, long min, long max);
    void info(String text);

    /** Plays by itself with seeded random choices. Used to soak-test the seam unattended. */
    final class Auto implements Decider {
        private final Random rnd;
        private final boolean verbose;
        public long prompts;
        public Auto(long seed, boolean verbose) { this.rnd = new Random(seed); this.verbose = verbose; }

        @Override public synchronized List<Integer> choose(String title, List<String> options, int min, int max) {
            prompts++;
            if (options.contains("<Keep>")) return List.of(options.indexOf("<Keep>"));
            if (min == 1 && max == 1 && options.size() > 2 && options.get(0).startsWith("<") && rnd.nextInt(10) < 7) {
                int firstCard = options.get(1).startsWith("<") ? 2 : 1;       // prefer doing something over passing
                if (firstCard < options.size()) {
                    int pickIdx = firstCard + rnd.nextInt(options.size() - firstCard);
                    if (verbose) System.out.println("  ? " + oneLine(title) + " " + options + " -> " + pickIdx);
                    return List.of(pickIdx);
                }
            }
            int n = Math.max(min, Math.min(max, options.size()) > min ? min + rnd.nextInt(Math.min(max, options.size()) - min + 1) : min);
            n = Math.min(n, options.size());
            List<Integer> idx = new ArrayList<>();
            for (int i = 0; i < options.size(); i++) idx.add(i);
            java.util.Collections.shuffle(idx, rnd);
            List<Integer> out = new ArrayList<>(idx.subList(0, n));
            if (verbose) System.out.println("  ? " + oneLine(title) + " " + options + " -> " + out);
            return out;
        }
        @Override public synchronized long number(String title, long min, long max) {
            prompts++;
            return min + (max > min ? rnd.nextInt((int) Math.min(max - min + 1, 1000)) : 0);
        }
        @Override public void info(String text) { if (verbose) System.out.println("  i " + oneLine(text)); }
    }

    /** Asks on standard input. */
    final class Console implements Decider {
        private final BufferedReader in = new BufferedReader(new InputStreamReader(System.in));

        @Override public synchronized List<Integer> choose(String title, List<String> options, int min, int max) {
            while (true) {
                System.out.println();
                System.out.println(title);
                for (int i = 0; i < options.size(); i++) System.out.println("  [" + (i + 1) + "] " + options.get(i));
                System.out.print(min == 1 && max == 1 ? "> " : "pick " + min + " to " + max + ", space separated (empty for none) > ");
                System.out.flush();
                String line = read();
                List<Integer> out = new ArrayList<>();
                try {
                    for (String tok : line.trim().split("\\s+")) {
                        if (tok.isEmpty()) continue;
                        int v = Integer.parseInt(tok) - 1;
                        if (v < 0 || v >= options.size() || out.contains(v)) throw new NumberFormatException();
                        out.add(v);
                    }
                } catch (NumberFormatException e) { out = null; }
                if (out != null && out.size() >= min && out.size() <= max) return out;
                System.out.println("Not a valid choice.");
            }
        }
        @Override public synchronized long number(String title, long min, long max) {
            while (true) {
                System.out.print(title + " (" + min + " to " + max + ") > ");
                System.out.flush();
                try {
                    long v = Long.parseLong(read().trim());
                    if (v >= min && v <= max) return v;
                } catch (NumberFormatException e) { /* ask again */ }
            }
        }
        @Override public void info(String text) { System.out.println(text); }

        private String read() {
            try {
                String s = in.readLine();
                if (s == null) { System.out.println("\n(input closed, quitting)"); System.exit(0); }
                return s;
            } catch (IOException e) { throw new RuntimeException(e); }
        }
    }

    static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }
}
