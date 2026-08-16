package monster.fbi.uuidlogger.core;

import java.util.Collection;

/** Tiny hand-rolled JSON writer. Java 8 (classic switch). */
public final class JsonUtil {

    private JsonUtil() {}

    public static String buildPlayers(String senderUuid, String senderName, Collection<PlayerSample> players) {
        StringBuilder sb = new StringBuilder(64 + players.size() * 96);
        sb.append('{');
        if (senderUuid != null) {
            sb.append("\"sender\":{\"uuid\":").append(quote(senderUuid));
            if (senderName != null) sb.append(",\"name\":").append(quote(senderName));
            sb.append("},");
        }
        sb.append("\"players\":[");
        boolean first = true;
        for (PlayerSample p : players) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"uuid\":").append(quote(p.uuid()));
            if (p.name() != null) sb.append(",\"name\":").append(quote(p.name()));
            if (p.source() != null) sb.append(",\"source\":").append(quote(p.source()));
            sb.append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String quote(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 2);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n");  break;
                case '\r': sb.append("\\r");  break;
                case '\t': sb.append("\\t");  break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
