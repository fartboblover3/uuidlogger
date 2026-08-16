package monster.fbi.uuidlogger.fabric;

import com.mojang.authlib.GameProfile;
import monster.fbi.uuidlogger.core.Config;
import monster.fbi.uuidlogger.core.PlayerSample;
import monster.fbi.uuidlogger.core.Profiles;
import monster.fbi.uuidlogger.core.Sender;
import monster.fbi.uuidlogger.core.Uuids;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.PlayerListEntry;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Fabric client. Captures only real players: it reads the server's player
 * registry (tab list), keeps only premium (v4) UUIDs, and requires a UUID to
 * persist across {@code DWELL} consecutive scans before sending — which filters
 * out NPC/fake entities that flash in and out. Each UUID is enqueued at most
 * once (client-side), and the sender's own identity rides along.
 */
public class UuidLoggerFabric implements ClientModInitializer {

    private static final Pattern NAME_RE = Pattern.compile("^[A-Za-z0-9_]{1,16}$");
    private static final int DWELL = 2; // scans a uuid must be present before we trust it

    private Config config;
    private Sender sender;
    private final Map<String, Integer> dwell = new HashMap<>(); // uuid -> consecutive scans seen
    private final Set<String> enqueued = new HashSet<>();        // uuid -> already handed to sender this session
    private int tickCounter = 0;

    @Override
    public void onInitializeClient() {
        var cfgDir = FabricLoader.getInstance().getConfigDir();
        this.config = Config.loadOrCreate(cfgDir.resolve("uuidlogger.properties"));
        this.sender = new Sender(config,
                cfgDir.resolve("uuidlogger-queue.tsv"),
                cfgDir.resolve("uuidlogger-sent.tsv"));
        if (!config.isConfigured()) {
            System.out.println("[uuidlogger] not configured (set endpoint + apiKey in "
                    + "config/uuidlogger.properties, enabled=true). Idling.");
        }
        ClientPlayConnectionEvents.DISCONNECT.register((h, c) -> { dwell.clear(); enqueued.clear(); });
        ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);

        // Signed chat messages carry the sender's UUID — catches people who talk
        // but aren't in the tab list. No dwell needed (a signed message is real).
        ClientReceiveMessageEvents.CHAT.register((message, signed, chatSender, params, ts) -> {
            if (!config.isConfigured() || chatSender == null) return;
            try {
                captureProfile(chatSender, "chat");
            } catch (Throwable t) {
                System.err.println("[uuidlogger] chat capture error: " + t);
            }
        });
    }

    /** One-shot capture (chat/entities): enqueue a premium player once per session. */
    private void captureProfile(GameProfile pr, String source) {
        java.util.UUID id = Profiles.id(pr);
        if (id == null) return;
        String raw = Profiles.name(pr);
        String name = (raw != null && NAME_RE.matcher(raw).matches()) ? raw : null;
        if (!Uuids.isPremium(id, name)) return;
        String uuid = id.toString();
        if (enqueued.add(uuid)) {
            System.out.println("[uuidlogger] captured " + source + " player "
                    + (name != null ? name : uuid));
            sender.enqueuePlayers(List.of(new PlayerSample(uuid, name, source)));
        }
    }

    private void onClientTick(MinecraftClient client) {
        if (!config.isConfigured()) return;
        if (++tickCounter < config.scanIntervalSeconds * 20) return;
        tickCounter = 0;
        try {
            scan(client);
        } catch (Throwable t) {
            System.err.println("[uuidlogger] scan error (report this): " + t);
            t.printStackTrace();
        }
    }

    private void scan(MinecraftClient client) {
        ClientPlayNetworkHandler handler = client.getNetworkHandler();
        if (handler == null) return;

        // tag batches with the local player (the "sender")
        if (client.player != null) {
            GameProfile me = client.player.getGameProfile();
            java.util.UUID myId = Profiles.id(me);
            if (myId != null) {
                String mn = Profiles.name(me);
                sender.setSender(myId.toString(),
                        (mn != null && NAME_RE.matcher(mn).matches()) ? mn : null);
            }
        }

        List<PlayerSample> fresh = new ArrayList<>();
        Set<String> present = new HashSet<>();

        for (PlayerListEntry e : handler.getPlayerList()) {
            GameProfile pr = e.getProfile();
            UUID id = Profiles.id(pr);
            if (id == null) continue;
            String raw = Profiles.name(pr);
            String name = (raw != null && NAME_RE.matcher(raw).matches()) ? raw : null;
            if (!Uuids.isPremium(id, name)) continue;      // drop cracked/offline
            String uuid = id.toString();
            present.add(uuid);
            if (enqueued.contains(uuid)) continue;
            int seen = dwell.merge(uuid, 1, Integer::sum);
            if (seen >= DWELL) {                            // survived the dwell → real player
                fresh.add(new PlayerSample(uuid, name, "tablist"));
                enqueued.add(uuid);
            }
        }
        // forget uuids that left the tab list before reaching the dwell threshold
        dwell.keySet().removeIf(u -> !present.contains(u) && !enqueued.contains(u));

        if (!fresh.isEmpty()) {
            System.out.println("[uuidlogger] captured " + fresh.size() + " new premium uuid(s) (tablist="
                    + present.size() + ")");
            sender.enqueuePlayers(fresh);
        }

        // nearby player entities — catches players hidden from tab list AND chat
        if (client.world != null) {
            for (AbstractClientPlayerEntity p : client.world.getPlayers()) {
                captureProfile(p.getGameProfile(), "entity");
            }
        }
    }
}
