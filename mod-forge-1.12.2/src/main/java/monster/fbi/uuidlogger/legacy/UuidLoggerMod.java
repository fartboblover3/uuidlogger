package monster.fbi.uuidlogger.legacy;

import com.mojang.authlib.GameProfile;
import monster.fbi.uuidlogger.core.Config;
import monster.fbi.uuidlogger.core.PlayerSample;
import monster.fbi.uuidlogger.core.Profiles;
import monster.fbi.uuidlogger.core.Sender;
import monster.fbi.uuidlogger.core.Uuids;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.network.NetworkPlayerInfo;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Mod(modid = UuidLoggerMod.MODID, name = "UUID Logger", version = "2.0.0", clientSideOnly = true)
public class UuidLoggerMod {

    public static final String MODID = "uuidlogger";
    private static final Pattern NAME_RE = Pattern.compile("^[A-Za-z0-9_]{1,16}$");
    private static final int DWELL = 2;

    private Config config;
    private Sender sender;
    private final Map<String, Integer> dwell = new HashMap<String, Integer>();
    private final Set<String> enqueued = new HashSet<String>();
    private int tickCounter = 0;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        File dir = event.getModConfigurationDirectory();
        this.config = Config.loadOrCreate(new File(dir, "uuidlogger.properties"));
        this.sender = new Sender(config, new File(dir, "uuidlogger-queue.tsv"), new File(dir, "uuidlogger-sent.tsv"));
        if (!config.isConfigured()) {
            System.out.println("[uuidlogger] not configured (set endpoint + apiKey in "
                    + "config/uuidlogger.properties, enabled=true). Idling.");
        }
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        MinecraftForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (config == null || !config.isConfigured()) return;

        Minecraft mc = Minecraft.getMinecraft();
        NetHandlerPlayClient handler = mc.getConnection();
        if (handler == null) {
            if (!dwell.isEmpty()) dwell.clear();
            if (!enqueued.isEmpty()) enqueued.clear();
            return;
        }

        if (++tickCounter < config.scanIntervalSeconds * 20) return;
        tickCounter = 0;

        if (mc.player != null) {
            GameProfile me = mc.player.getGameProfile();
            UUID myId = Profiles.id(me);
            if (myId != null) {
                String mn = Profiles.name(me);
                sender.setSender(myId.toString(), (mn != null && NAME_RE.matcher(mn).matches()) ? mn : null);
            }
        }

        List<PlayerSample> fresh = new ArrayList<PlayerSample>();
        Set<String> present = new HashSet<String>();

        // tab list
        for (NetworkPlayerInfo info : handler.getPlayerInfoMap()) {
            observe(fresh, present, info.getGameProfile(), "tablist", true);
        }
        // nearby player entities
        if (mc.world != null) {
            for (Object o : mc.world.playerEntities) {
                observe(fresh, present, ((EntityPlayer) o).getGameProfile(), "entity", false);
            }
        }
        dwell.keySet().removeIf(u -> !present.contains(u) && !enqueued.contains(u));

        if (!fresh.isEmpty()) sender.enqueuePlayers(fresh);
    }

    /** dwelled=true applies the 2-scan filter (tab list); false captures immediately (entities). */
    private void observe(List<PlayerSample> out, Set<String> present, GameProfile pr, String source, boolean dwelled) {
        UUID id = Profiles.id(pr);
        if (id == null) return;
        String raw = Profiles.name(pr);
        String name = (raw != null && NAME_RE.matcher(raw).matches()) ? raw : null;
        if (!Uuids.isPremium(id, name)) return;
        String uuid = id.toString();
        present.add(uuid);
        if (enqueued.contains(uuid)) return;
        if (dwelled) {
            Integer prev = dwell.get(uuid);
            int seen = (prev == null ? 0 : prev.intValue()) + 1;
            dwell.put(uuid, Integer.valueOf(seen));
            if (seen < DWELL) return;
        }
        out.add(new PlayerSample(uuid, name, source));
        enqueued.add(uuid);
    }
}
