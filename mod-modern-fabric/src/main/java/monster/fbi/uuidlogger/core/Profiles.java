package monster.fbi.uuidlogger.core;

import com.mojang.authlib.GameProfile;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Version-tolerant access to GameProfile's UUID and name. Older Minecraft used
 * {@code getId()}/{@code getName()}; newer versions made GameProfile a record
 * with {@code id()}/{@code name()}. Resolving via reflection lets one build run
 * across both, so the mod isn't tied to a single game version.
 */
public final class Profiles {

    private static final Method ID = resolve("id", "getId");
    private static final Method NAME = resolve("name", "getName");

    private Profiles() {}

    public static UUID id(GameProfile p) {
        if (p == null || ID == null) return null;
        try { return (UUID) ID.invoke(p); } catch (Throwable t) { return null; }
    }

    public static String name(GameProfile p) {
        if (p == null || NAME == null) return null;
        try { return (String) NAME.invoke(p); } catch (Throwable t) { return null; }
    }

    private static Method resolve(String... names) {
        for (String n : names) {
            try { return GameProfile.class.getMethod(n); } catch (NoSuchMethodException ignored) {}
        }
        return null;
    }
}
