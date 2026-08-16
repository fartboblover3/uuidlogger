package monster.fbi.uuidlogger.core;

/**
 * A single observation. {@code uuid} is always present; {@code name} may be null
 * when the client has a player's UUID but no resolvable name (e.g. a nearby
 * player the server stripped from the tab list). {@code source} is the channel
 * we saw them on: tablist | entity | team.
 */
public record PlayerSample(String uuid, String name, String source) {}
