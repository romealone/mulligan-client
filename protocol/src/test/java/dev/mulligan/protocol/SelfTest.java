package dev.mulligan.protocol;

import dev.mulligan.protocol.View.Choice;
import dev.mulligan.protocol.View.PermanentGroup;

import java.util.List;
import java.util.Map;

/** Dependency-free tests. Run with {@code gradle :protocol:check}. */
public final class SelfTest {
    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + what);
    }

    public static void main(String[] args) {
        PermanentGroup group = new PermanentGroup(7, 0, "token:Saproling:1/1", "Saproling \"Token\"\n", true, true, false, true, false,
                1, 1, 0, Map.of("+1/+1", 2), 1_000_000_000_000L, List.of(7L, 8L), 1, 0, 0);
        View.Player player = new View.Player(0, 20, 3, 50, Map.of(), Map.of("poison", 2L),
                List.of(new View.Card(5, "Lightning Bolt", "Lightning Bolt", false), new View.Card(6, null, "", true)),
                List.of(), List.of(), List.of(), List.of(group), 1, List.of(new View.Reserve(null, "Saproling", 999_999_850L)));
        View.Game game = new View.Game(0, 4, 1, -1, "MAIN1", List.of(player), List.of(new View.StackItem(9, 1, "Shock", "Shock deals 2", List.of(5L))));
        View.Prompt prompt = new View.Prompt(12, 0, View.PromptKind.PRIORITY, "Your move", List.of(new Choice("Pass", null, null, null),
                new Choice("Lightning Bolt", 5L, null, null), new Choice("Player: Ann", null, null, 1)), 1, 1, 0, 0, 0);
        HostMessage.Table table = new HostMessage.Table(33, game, prompt, List.of("a", "b \\ c"), false, null, List.of("Ann", "Bob"));

        String json = Wire.encode(table);
        HostMessage back = Wire.decode(json, HostMessage.class);
        check(back.equals(table), "a full table survives the wire unchanged");
        check(Wire.encode(back).equals(json), "encoding is stable");

        ClientMessage r = Wire.decode(Wire.encode(new ClientMessage.Respond(12, List.of(2, 0), 0)), ClientMessage.class);
        check(r instanceof ClientMessage.Respond x && x.chosen().equals(List.of(2, 0)) && x.promptId() == 12, "client answers survive");

        HostMessage lobby = new HostMessage.Lobby("Commander", List.of(new HostMessage.LobbySeat(0, "Ann", HostMessage.SeatKind.HOST, "Krenko", true),
                new HostMessage.LobbySeat(1, "", HostMessage.SeatKind.OPEN, null, false)), 1, "");
        check(Wire.decode(Wire.encode(lobby), HostMessage.class).equals(lobby), "lobby with enums and nulls");

        // Tolerance: unknown fields are skipped, missing ones take their zero value.
        ClientMessage j = Wire.decode("{\"@\":\"Join\",\"displayName\":\"Zed\",\"somethingNew\":[1,{\"x\":null}]}", ClientMessage.class);
        check(j instanceof ClientMessage.Join x && x.displayName().equals("Zed") && x.protocolVersion() == 0, "forward and backward tolerance");

        boolean refused = false;
        try { Wire.decode("{\"@\":\"Launch\"}", ClientMessage.class); } catch (IllegalArgumentException e) { refused = true; }
        check(refused, "unknown message kinds are refused");
        refused = false;
        try { Wire.decode("[".repeat(100), ClientMessage.class); } catch (IllegalArgumentException | StringIndexOutOfBoundsException e) { refused = true; }
        check(refused, "deep nesting is refused");
        refused = false;
        try { Wire.decode("{\"@\":\"Respond\",\"promptId\":\"x\"}", ClientMessage.class); } catch (RuntimeException e) { refused = true; }
        check(refused, "wrong field types are refused");

        System.out.println("protocol: " + checks + " checks passed");
    }
}
