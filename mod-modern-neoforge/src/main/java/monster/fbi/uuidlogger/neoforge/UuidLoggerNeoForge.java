package monster.fbi.uuidlogger.neoforge;

import com.mojang.authlib.GameProfile;
import monster.fbi.uuidlogger.core.Config;
import monster.fbi.uuidlogger.core.PlayerSample;
import monster.fbi.uuidlogger.core.Sender;
import monster.fbi.uuidlogger.core.Uuids;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.AbstractClientPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Mod(value = "uuidlogger", dist = Dist.CLIENT)
public class UuidLoggerNeoForge {

    private static final Pattern NAME_RE = Pattern.compile("^[A-Za-z0-9_]{1,16}$");
    private static final int DWELL = 2;

    private final Config config;
    private final Sender sender;
    private final Map<String, Integer> dwell = new HashMap<>();
    private final Set<String> enqueued = new HashSet<>();
    private int tickCounter = 0;

    public UuidLoggerNeoForge() {
        var dir = FMLPaths.CONFIGDIR.get();
        this.config = Config.loadOrCreate(dir.resolve("uuidlogger.properties"));
        this.sender = new Sender(config, dir.resolve("uuidlogger-queue.tsv"), dir.resolve("uuidlogger-sent.tsv"));
        if (!config.isConfigured()) {
            System.out.println("[uuidlogger] not configured (set endpoint + apiKey in "
                    + "config/uuidlogger.properties, enabled=true). Idling.");
        }
        NeoForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post event) {
        if (!config.isConfigured()) return;
        if (++tickCounter < config.scanIntervalSeconds * 20) return;
        tickCounter = 0;

        Minecraft mc = Minecraft.getInstance();
        ClientPacketListener conn = mc.getConnection();
        if (conn == null) return;

        if (mc.player != null) {
            GameProfile me = mc.player.getGameProfile();
            if (me != null && me.getId() != null) {
                sender.setSender(me.getId().toString(),
                        NAME_RE.matcher(me.getName() == null ? "" : me.getName()).matches() ? me.getName() : null);
            }
        }

        List<PlayerSample> fresh = new ArrayList<>();
        Set<String> present = new HashSet<>();

        for (PlayerInfo info : conn.getOnlinePlayers()) {
            GameProfile pr = info.getProfile();
            if (pr == null || pr.getId() == null) continue;
            UUID id = pr.getId();
            String name = (pr.getName() != null && NAME_RE.matcher(pr.getName()).matches()) ? pr.getName() : null;
            if (!Uuids.isPremium(id, name)) continue;
            String uuid = id.toString();
            present.add(uuid);
            if (enqueued.contains(uuid)) continue;
            int seen = dwell.merge(uuid, 1, Integer::sum);
            if (seen >= DWELL) {
                fresh.add(new PlayerSample(uuid, name, "tablist"));
                enqueued.add(uuid);
            }
        }
        dwell.keySet().removeIf(u -> !present.contains(u) && !enqueued.contains(u));

        if (!fresh.isEmpty()) sender.enqueuePlayers(fresh);

        // nearby player entities — catches players hidden from the tab list
        if (mc.level != null) {
            for (AbstractClientPlayer p : mc.level.players()) {
                captureProfile(p.getGameProfile(), "entity");
            }
        }
    }

    private void captureProfile(GameProfile pr, String source) {
        if (pr == null || pr.getId() == null) return;
        String name = (pr.getName() != null && NAME_RE.matcher(pr.getName()).matches()) ? pr.getName() : null;
        if (!Uuids.isPremium(pr.getId(), name)) return;
        String uuid = pr.getId().toString();
        if (enqueued.add(uuid)) sender.enqueuePlayers(List.of(new PlayerSample(uuid, name, source)));
    }

    @SubscribeEvent
    public void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        dwell.clear();
        enqueued.clear();
    }
}
