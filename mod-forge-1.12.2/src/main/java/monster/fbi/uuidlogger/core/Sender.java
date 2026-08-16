package monster.fbi.uuidlogger.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Durable, batched sender for 1.8.9 (Java 8, HttpURLConnection). Tags each batch
 * with the local player, dedupes with a persistent "already-sent" set (capped +
 * append log), and retries unsent uuids across restarts.
 */
public final class Sender {

    private static final Pattern NAME_RE = Pattern.compile("^[A-Za-z0-9_]{1,16}$");
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int MAX_PENDING = 200000;
    private static final int MAX_SENT = 100000;

    private final Config config;
    private final File queueFile;
    private final File sentFile;
    private final ScheduledExecutorService scheduler;

    private final LinkedHashMap<String, PlayerSample> players = new LinkedHashMap<String, PlayerSample>();
    private final LinkedHashSet<String> sent = new LinkedHashSet<String>();

    private volatile String senderUuid;
    private volatile String senderName;

    public Sender(Config config, File queueFile, File sentFile) {
        this.config = config;
        this.queueFile = queueFile;
        this.sentFile = sentFile;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "uuidlogger-sender");
                t.setDaemon(true);
                return t;
            }
        });
        loadPending();
        loadSent();
        int period = Math.max(1, config.flushSeconds);
        scheduler.scheduleWithFixedDelay(new Runnable() {
            public void run() { flushQuietly(); }
        }, period, period, TimeUnit.SECONDS);
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            public void run() { persistPending(); }
        }, "uuidlogger-persist"));
    }

    public void setSender(String uuid, String name) {
        this.senderUuid = uuid;
        this.senderName = name;
    }

    public void enqueuePlayers(Collection<PlayerSample> samples) {
        if (!config.isConfigured() || samples.isEmpty()) return;
        synchronized (players) {
            for (PlayerSample s : samples) {
                if (s.uuid() == null) continue;
                synchronized (sent) { if (sent.contains(s.uuid())) continue; }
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
            snapshot = new ArrayList<PlayerSample>(Math.min(config.batchSize, players.size()));
            for (PlayerSample s : players.values()) {
                snapshot.add(s);
                if (snapshot.size() >= config.batchSize) break;
            }
        }
        List<PlayerSample> payload = new ArrayList<PlayerSample>(snapshot.size());
        for (PlayerSample s : snapshot) payload.add(sanitize(s));
        if (!post(config.playersUrl(), JsonUtil.buildPlayers(senderUuid, senderName, payload))) return false;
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
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(20000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("X-Api-Key", config.apiKey);
            conn.setRequestProperty("User-Agent", config.userAgent);
            OutputStream os = conn.getOutputStream();
            try { os.write(body.getBytes(UTF8)); } finally { os.close(); }
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) return true;
            System.err.println("[uuidlogger] " + url + " -> " + code);
            return false;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ---- sent set -----------------------------------------------------------
    private void markSent(List<PlayerSample> batch) {
        List<String> added = new ArrayList<String>();
        synchronized (sent) {
            for (PlayerSample s : batch) {
                if (sent.add(s.uuid())) {
                    added.add(s.uuid());
                    while (sent.size() > MAX_SENT) {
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
            if (sentFile.getParentFile() != null) sentFile.getParentFile().mkdirs();
            StringBuilder sb = new StringBuilder(uuids.size() * 37);
            for (String u : uuids) sb.append(u).append('\n');
            Files.write(sentFile.toPath(), sb.toString().getBytes(UTF8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception e) {
            System.err.println("[uuidlogger] sent-log append failed: " + e.getMessage());
        }
    }

    private void loadSent() {
        if (!sentFile.exists()) return;
        BufferedReader r = null;
        try {
            List<String> lines = new ArrayList<String>();
            r = new BufferedReader(new InputStreamReader(new FileInputStream(sentFile), UTF8));
            String line;
            while ((line = r.readLine()) != null) if (!line.trim().isEmpty()) lines.add(line.trim());
            int from = Math.max(0, lines.size() - MAX_SENT);
            synchronized (sent) {
                for (int i = from; i < lines.size(); i++) sent.add(lines.get(i));
            }
            boolean bloated = lines.size() > MAX_SENT * 2;
            r.close(); r = null;
            if (bloated) compactSent();
            System.out.println("[uuidlogger] restored " + sent.size() + " already-sent uuids");
        } catch (Exception e) {
            System.err.println("[uuidlogger] sent-log load failed: " + e.getMessage());
        } finally {
            if (r != null) try { r.close(); } catch (Exception ignored) {}
        }
    }

    private void compactSent() {
        try {
            File tmp = new File(sentFile.getParentFile(), sentFile.getName() + ".tmp");
            StringBuilder sb = new StringBuilder();
            synchronized (sent) { for (String u : sent) sb.append(u).append('\n'); }
            Files.write(tmp.toPath(), sb.toString().getBytes(UTF8));
            Files.move(tmp.toPath(), sentFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            System.err.println("[uuidlogger] sent-log compact failed: " + e.getMessage());
        }
    }

    // ---- pending persistence ------------------------------------------------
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
            File tmp = new File(queueFile.getParentFile(), queueFile.getName() + ".tmp");
            if (queueFile.getParentFile() != null) queueFile.getParentFile().mkdirs();
            Files.write(tmp.toPath(), sb.toString().getBytes(UTF8));
            Files.move(tmp.toPath(), queueFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            System.err.println("[uuidlogger] persist failed: " + e.getMessage());
        }
    }

    private void loadPending() {
        if (!queueFile.exists()) return;
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(queueFile), UTF8));
            String line;
            while ((line = r.readLine()) != null) {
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
        } finally {
            if (r != null) try { r.close(); } catch (Exception ignored) {}
        }
    }

    public void shutdown() {
        flushQuietly();
        persistPending();
        scheduler.shutdown();
    }
}
