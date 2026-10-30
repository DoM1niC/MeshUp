import eu.threedns.meshup.mesh.protocol.*;
import eu.threedns.meshup.contact.ContactCard;
import eu.threedns.meshup.crypto.SafetyNumber;
import java.util.*;

/**
 * Zusätzliche Vektoren für den iOS-Core aus den kompilierten Klassen der Android-App (echtes kotlinx-serialization-cbor):
 * Inhalte, die relay/test/vectors/kotlin.json nicht enthält (Profil mit Nodes und Postfach, Node-Hinweis, Zustellweg, „zuletzt
 * online“, Info, Hello des iOS-Clients), dazu Sicherheitsnummern und Kontaktkarten. Aufruf: gen.sh (schreibt
 * MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-extra.json).
 */
public class Gen {
    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); }
    static byte[] fill(int n, int v) { byte[] b = new byte[n]; Arrays.fill(b, (byte) v); return b; }
    static String q(String s) { return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }
    static List<String> out = new ArrayList<>();
    static List<String> classes = new ArrayList<>();
    static String entry(String name, byte[] bytes) { return "    {\"name\": " + q(name) + ", \"hex\": " + q(hex(bytes)) + "}"; }
    static void add(String name, byte[] bytes) { out.add(entry(name, bytes)); }
    static void addClass(String name, byte[] bytes) { classes.add(entry(name, bytes)); }
    static Payload.Message msg(String id, long sentAt, String text, String replyTo, long expiresInMs) {
        return full(id, sentAt, text, replyTo, false, null, expiresInMs, null, null, false);
    }
    static Payload.Message full(String id, long sentAt, String text, String replyTo, boolean forwarded, LinkPreviewInfo link, long expiresInMs, PollInfo poll, String thread, boolean replyFallback) {
        return new Payload.Message(id, sentAt, null, text, null, 0, 0, replyTo, null, 0, null, null, forwarded, link, null, expiresInMs, poll, null, null, null, false, null, null, null, Collections.emptyList(), null, null, thread, replyFallback, null, Collections.emptyList());
    }
    public static void main(String[] a) {
        long t0 = 1791090200000L;
        MailboxHint hint = new MailboxHint("mesh-node1.3xd.eu:47480", fill(16, 1), fill(16, 2), fill(16, 3));
        add("profile-nodes-mailbox", Codec.INSTANCE.encodePayload(new Payload.Profile("Anna", "", null, null, 5L, true, null, false, List.of("mesh-node1.3xd.eu:47480"), null, List.of(hint))));
        add("profile-empty-lists", Codec.INSTANCE.encodePayload(new Payload.Profile("Bea", "Info", null, null, 1L, false, null, false, List.of(), null, List.of())));
        add("nodes-mailbox", Codec.INSTANCE.encodePayload(new Payload.Nodes(List.of("mesh-node1.3xd.eu:47480"), 1234L, List.of(hint))));
        add("nodes-plain", Codec.INSTANCE.encodePayload(new Payload.Nodes(List.of("a.example:47480"), 99L, null)));
        add("route-mailbox", Codec.INSTANCE.encodePayload(new Payload.Route(List.of(new RouteInfo(fill(16, 7), 5, 2, fill(32, 9))))));
        add("route-plain", Codec.INSTANCE.encodePayload(new Payload.Route(List.of(new RouteInfo(fill(16, 7), 3, 4, null)))));
        add("seen", Codec.INSTANCE.encodePayload(new Payload.LastSeen(t0)));
        add("msg-reply", Codec.INSTANCE.encodePayload(msg("0d6c1b2a-7f5e-4c3b-9a81-2f4e6d8c0b1a", t0, "Antwort", "m-1", 0)));
        add("msg-expiring", Codec.INSTANCE.encodePayload(msg("a1", t0 + 1, "Weg in einem Tag", null, 86400000L)));
        add("delete", Codec.INSTANCE.encodePayload(new Payload.Delete(List.of("m-1", "m-2"))));
        // Phase 1: Nachrichten
        add("msg-poll", Codec.INSTANCE.encodePayload(full("p1", t0 + 2, "Pizza oder Pasta?", null, false, null, 0, new PollInfo(List.of("Pizza", "Pasta"), false, t0 + 86400000L), null, false)));
        add("msg-poll-multi", Codec.INSTANCE.encodePayload(full("p2", t0 + 3, "Wann?", null, false, null, 0, new PollInfo(List.of("Mo", "Di", "Mi"), true, null), null, false)));
        add("msg-forwarded", Codec.INSTANCE.encodePayload(full("f1", t0 + 4, "Weitergeleitet", null, true, null, 0, null, null, false)));
        add("msg-link-noimage", Codec.INSTANCE.encodePayload(full("l1", t0 + 5, "Siehe https://3dns.eu", null, false, new LinkPreviewInfo("https://3dns.eu", "3DNS", null, null), 0, null, null, false)));
        add("msg-thread-ios", Codec.INSTANCE.encodePayload(full("t9", t0 + 6, "Im Thread", "root-1", false, null, 0, null, "root-1", true)));
        add("poll-close", Codec.INSTANCE.encodePayload(new Payload.PollClose("p1", null, t0 + 7, List.of(new PollVoteInfo(fill(32, 5), List.of(1), t0 + 6)))));
        add("vote-retract", Codec.INSTANCE.encodePayload(new Payload.Vote("p1", List.of(), null, t0 + 8)));
        add("pin", Codec.INSTANCE.encodePayload(new Payload.Pin("m-1", 86400000L, null, t0 + 9)));
        add("unpin", Codec.INSTANCE.encodePayload(new Payload.Pin("m-1", 0L, null, t0 + 10)));
        add("link", Codec.INSTANCE.encodePayload(new Payload.AddLinkPreview("m-1", new LinkPreviewInfo("https://3dns.eu", "3DNS", "Dienste", new byte[] {1, -2, 3}))));
        // Phase 2: Foto im Umschlag (Medienfeld als Zahlenliste) mit Maßen und Bildunterschrift.
        add("msg-image", Codec.INSTANCE.encodePayload(new Payload.Message("img1", t0 + 12, null, "Bildunterschrift", new byte[] {-1, -40, -1, -32, 0, 16, 74, 70, 73, 70}, 640, 480, null, null, 0, null, null, false, null, null, 0L, null, null, null, null, false, null, null, null, Collections.emptyList(), null, null, null, false, null, Collections.emptyList())));
        add("timer-off", Codec.INSTANCE.encodePayload(new Payload.ChatTimer(null, 0L, t0 + 11)));
        addClass("about", Codec.INSTANCE.getCbor().encodeToByteArray(AboutSignal.Companion.serializer(), new AboutSignal("Hier", false)));
        addClass("about-hidden", Codec.INSTANCE.getCbor().encodeToByteArray(AboutSignal.Companion.serializer(), new AboutSignal("", true)));
        addClass("hello-ios", Codec.INSTANCE.getCbor().encodeToByteArray(Hello.Companion.serializer(), new Hello("Dominic", "", null, null, false, 1, true, 0L, 0, null)));
        addClass("presence-hidden", Codec.INSTANCE.getCbor().encodeToByteArray(PresenceSignal.Companion.serializer(), new PresenceSignal(false, null)));
        StringBuilder s = new StringBuilder("{\n  \"comment\": \"Erzeugt aus den kompilierten Klassen der Android-App (kotlinx-serialization-cbor 1.11.0), siehe ios/README.md.\",\n  \"payloads\": [\n");
        s.append(String.join(",\n", out)).append("\n  ],\n");
        s.append("  \"classes\": [\n").append(String.join(",\n", classes)).append("\n  ],\n");
        String ka = "15323ce2f357d0e8de6876c218f39f0a661935fb3b04bcd72d27064087552c0f";
        String kb = "7a02f5a5e5b8c2d6d0d1d6f0bd0b8f6a76da52a4e0f8a41d4c6c50ae5dfcf20b";
        s.append("  \"safetyNumbers\": [\n");
        s.append("    {\"a\": " + q(ka) + ", \"b\": " + q(kb) + ", \"groups\": " + list(SafetyNumber.INSTANCE.of(ka, kb)) + "},\n");
        s.append("    {\"a\": " + q(kb) + ", \"b\": " + q(ka) + ", \"groups\": " + list(SafetyNumber.INSTANCE.of(kb, ka)) + "}\n  ],\n");
        s.append("  \"contactCards\": [\n");
        s.append("    {\"key\": " + q(ka) + ", \"name\": \"Jürgen Müller & Co\", \"nodes\": [\"mesh-node1.3xd.eu:47480\"], \"uri\": " + q(new ContactCard(ka, "Jürgen Müller & Co", List.of("mesh-node1.3xd.eu:47480")).toUri()) + "},\n");
        s.append("    {\"key\": " + q(kb) + ", \"name\": \"Anna\", \"nodes\": [], \"uri\": " + q(new ContactCard(kb, "Anna", List.of()).toUri()) + "},\n");
        s.append("    {\"key\": " + q(kb) + ", \"name\": \"Zoë ☀ 1+1=2?\", \"nodes\": [\"node.example:47480\", \"[2001:db8::1]:47480\"], \"uri\": " + q(new ContactCard(kb, "Zoë ☀ 1+1=2?", List.of("node.example:47480", "[2001:db8::1]:47480")).toUri()) + "}\n  ]\n}\n");
        System.out.print(s);
    }
    static String list(List<String> l) { List<String> o = new ArrayList<>(); for (String x : l) o.add(q(x)); return "[" + String.join(", ", o) + "]"; }
}
