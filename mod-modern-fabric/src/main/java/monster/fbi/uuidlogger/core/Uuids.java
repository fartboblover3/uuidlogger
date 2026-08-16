package monster.fbi.uuidlogger.core;

import java.nio.charset.Charset;
import java.util.UUID;

/**
 * Filters out cracked/offline-server UUIDs. Premium (online-mode) accounts get
 * RFC-4122 version-4 (random) UUIDs; offline-mode servers derive a version-3
 * UUID from md5("OfflinePlayer:"+name). So we accept only v4, and when a name is
 * known we also reject a uuid equal to that name's offline uuid.
 */
public final class Uuids {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private Uuids() {}

    public static boolean isPremium(UUID id, String name) {
        if (id == null || id.version() != 4) return false;
        if (name != null && !name.isEmpty()) {
            UUID offline = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(UTF8));
            if (offline.equals(id)) return false;
        }
        return true;
    }
}
