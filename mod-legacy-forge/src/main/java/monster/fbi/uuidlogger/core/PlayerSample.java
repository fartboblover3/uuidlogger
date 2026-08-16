package monster.fbi.uuidlogger.core;

/** A single observation (Java 8, no records). uuid always present; name may be null. */
public final class PlayerSample {
    private final String uuid;
    private final String name;
    private final String source;

    public PlayerSample(String uuid, String name, String source) {
        this.uuid = uuid;
        this.name = name;
        this.source = source;
    }

    public String uuid() { return uuid; }
    public String name() { return name; }
    public String source() { return source; }
}
