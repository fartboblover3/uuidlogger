package monster.fbi.uuidlogger.core;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Durable, batched sender. Only UUIDs are sent; each batch is tagged with the
 * local player (the "sender"). Two dedupe layers keep it cheap and correct:
 *   - a pending map holds not-yet-sent uuids (persisted, retried until ACKed);
 *   - a persistent "sent" set means a uuid confirmed by the server is never
 *     sent again, even across restarts.
 * The sent set is capped and stored as an append log, so memory and disk stay
 * small regardless of how long the mod runs.
 */
public final class Sender {

    private static final Pattern NAME_RE = Pattern.compile("^[A-Za-z0-9_]{1,16}$");
    private static final int MAX_PENDING = 200_000;
    private static final int MAX_SENT = 100_000; // ~6 MB in memory; oldest evicted

    private final Config config;
    private final Path queueFile;   // pending
    private final Path sentFile;    // append log of confirmed-sent uuids
    private final HttpClient http;
    private final ScheduledExecutorService scheduler;

    private final LinkedHashMap<String, PlayerSample> players = new LinkedHashMap<>(); // guarded by 'players'
    private final LinkedHashSet<String> sent = new LinkedHashSet<>();                  // guarded by 'sent'

    private volatile String senderUuid;
    private volatile String senderName;

    public Sender(Config config, Path queueFile, Path sentFile) {
        this.config = config;
        this.queueFile = queueFile;
        this.sentFile = sentFile;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "uuidlogger-sender");
            t.setDaemon(true);
            return t;
        });
        loadPending();
        loadSent();
        int period = Math.max(1, config.flushSeconds);
        scheduler.scheduleWithFixedDelay(this::flushQuietly, period, period, TimeUnit.SECONDS);
        Runtime.getRuntime().addShutdownHook(new Thread(this::persistPending, "uuidlogger-persist"));
        System.out.println("[uuidlogger] started. endpoint=" + config.playersUrl()
                + " configured=" + config.isConfigured() + " pending=" + players.size());
    }

    /** Who is running the mod — attached to every batch. */
    public void setSender(String uuid, String name) {
        this.senderUuid = uuid;
        this.senderName = name;
    }

    public void enqueuePlayers(Collection<PlayerSample> samples) {
        if (!config.isConfigured() || samples.isEmpty()) return;
        synchronized (players) {
            for (PlayerSample s : samples) {
                if (s.uuid() == null) continue;
                synchronized (sent) { if (sent.contains(s.uuid())) continue; } // already delivered
                PlayerSample cur = players.get(s.uuid());
                if (cur == null) {
                    if (players.size() < MAX_PENDING) players.put(s.uuid(), s);
                } else if (cur.name() == null && s.name() != null) {
                    players.put(s.uuid(), s);
                }
            }
        }
    }

    private void flushQuietly() {
        try {
            if (flushPlayers()) persistPending();
        } catch (Throwable t) {
            System.err.println("[uuidlogger] flush error: " + t.getMessage());
        }
    }

    private boolean flushPlayers() {
        if (!config.isConfigured()) return false;
        List<PlayerSample> snapshot;
        synchronized (players) {
            if (players.isEmpty()) return false;
            snapshot = new ArrayList<>(Math.min(config.batchSize, players.size()));
            for (PlayerSample s : players.values()) {
                snapshot.add(s);
                if (snapshot.size() >= config.batchSize) break;
            }
        }
        List<PlayerSample> payload = snapshot.stream().map(Sender::sanitize).toList();
        if (!post(config.playersUrl(), JsonUtil.buildPlayers(senderUuid, senderName, payload))) return false;
        System.out.println("[uuidlogger] sent " + payload.size() + " uuid(s) to " + config.playersUrl());
        synchronized (players) {
            for (PlayerSample o : snapshot) {
                if (players.get(o.uuid()) == o) players.remove(o.uuid());
            }
        }
        markSent(snapshot);
        return true;
    }

    private static PlayerSample sanitize(PlayerSample s) {
        String n = (s.name() != null && NAME_RE.matcher(s.name()).matches()) ? s.name() : null;
        return new PlayerSample(s.uuid(), n, s.source());
    }

    private boolean post(String url, String body) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .header("X-Api-Key", config.apiKey)
                    .header("User-Agent", config.userAgent)
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) return true;
            System.err.println("[uuidlogger] " + url + " -> HTTP " + resp.statusCode() + " body=" + resp.body());
            return false;
        } catch (Exception e) {
            System.err.println("[uuidlogger] POST " + url + " failed: " + e);
            return false; // endpoint down: keep the batch
        }
    }

    // ---- sent set: in-memory (capped) + append log --------------------------
    private void markSent(List<PlayerSample> batch) {
        List<String> added = new ArrayList<>();
        synchronized (sent) {
            for (PlayerSample s : batch) {
                if (sent.add(s.uuid())) {
                    added.add(s.uuid());
                    while (sent.size() > MAX_SENT) {   // evict oldest
                        Iterator<String> it = sent.iterator();
                        it.next(); it.remove();
                    }
                }
            }
        }
        if (!added.isEmpty()) appendSent(added);
    }

    private void appendSent(List<String> uuids) {
        try {
            if (sentFile.getParent() != null) Files.createDirectories(sentFile.getParent());
            StringBuilder sb = new StringBuilder(uuids.size() * 37);
            for (String u : uuids) sb.append(u).append('\n');
            Files.writeString(sentFile, sb.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception e) {
            System.err.println("[uuidlogger] sent-log append failed: " + e.getMessage());
        }
    }

    private void loadSent() {
        try {
            if (!Files.exists(sentFile)) return;
            List<String> lines = Files.readAllLines(sentFile, StandardCharsets.UTF_8);
            int from = Math.max(0, lines.size() - MAX_SENT); // keep most recent
            synchronized (sent) {
                for (int i = from; i < lines.size(); i++) {
                    String u = lines.get(i).trim();
                    if (!u.isEmpty()) sent.add(u);
                }
            }
            if (lines.size() > MAX_SENT * 2) compactSent(); // trim bloated log
            System.out.println("[uuidlogger] restored " + sent.size() + " already-sent uuids");
        } catch (Exception e) {
            System.err.println("[uuidlogger] sent-log load failed: " + e.getMessage());
        }
    }

    private void compactSent() {
        try {
            Path tmp = sentFile.resolveSibling(sentFile.getFileName() + ".tmp");
            StringBuilder sb = new StringBuilder();
            synchronized (sent) { for (String u : sent) sb.append(u).append('\n'); }
            Files.writeString(tmp, sb.toString(), StandardCharsets.UTF_8);
            Files.move(tmp, sentFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            System.err.println("[uuidlogger] sent-log compact failed: " + e.getMessage());
        }
    }

    // ---- pending persistence: TSV ------------------------------------------
    private void persistPending() {
        StringBuilder sb = new StringBuilder();
        synchronized (players) {
            for (PlayerSample s : players.values()) {
                sb.append(s.uuid()).append('\t')
                  .append(s.name() == null ? "" : s.name()).append('\t')
                  .append(s.source() == null ? "" : s.source()).append('\n');
            }
        }
        try {
            Path tmp = queueFile.resolveSibling(queueFile.getFileName() + ".tmp");
            if (queueFile.getParent() != null) Files.createDirectories(queueFile.getParent());
            Files.writeString(tmp, sb.toString(), StandardCharsets.UTF_8);
            Files.move(tmp, queueFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            System.err.println("[uuidlogger] persist failed: " + e.getMessage());
        }
    }

    private void loadPending() {
        try {
            if (!Files.exists(queueFile)) return;
            for (String line : Files.readAllLines(queueFile, StandardCharsets.UTF_8)) {
                if (line.isEmpty()) continue;
                String[] f = line.split("\t", -1);
                if (f.length >= 3) {
                    String name = f[1].isEmpty() ? null : f[1];
                    String src = f[2].isEmpty() ? null : f[2];
                    players.put(f[0], new PlayerSample(f[0], name, src));
                }
            }
        } catch (Exception e) {
            System.err.println("[uuidlogger] queue load failed: " + e.getMessage());
        }
    }

    public void shutdown() {
        flushQuietly();
        persistPending();
        scheduler.shutdown();
    }
}
