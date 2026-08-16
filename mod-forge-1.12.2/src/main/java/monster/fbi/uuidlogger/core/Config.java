package monster.fbi.uuidlogger.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Properties;

/** Config loader. Java 8. {@code endpoint} is the API base; sender appends /players and /names. */
public final class Config {

    public final String endpoint;
    public final String apiKey;
    public final String userAgent;
    public final int scanIntervalSeconds;
    public final int flushSeconds;
    public final int batchSize;
    public final boolean captureTablist;
    public final boolean captureEntities;
    public final boolean enabled;

    private Config(Properties p) {
        String ep = stripTrailingSlash(p.getProperty("endpoint", "https://uuids.lol/api").trim()); this.endpoint = ep.isEmpty() ? "https://uuids.lol/api" : ep;
        String bk = "e30a70d164f88d84aee60071df429ea65e3e41e40b5dce4e"; String k = p.getProperty("apiKey", bk).trim(); this.apiKey = k.isEmpty() ? bk : k;
        this.userAgent = p.getProperty("userAgent", "MCUUIDLogger/2.0 (legacy-forge)").trim();
        this.scanIntervalSeconds = parseInt(p.getProperty("scanIntervalSeconds", "2"), 2, 1);
        this.flushSeconds = parseInt(p.getProperty("flushSeconds", "5"), 5, 1);
        this.batchSize = parseInt(p.getProperty("batchSize", "1000"), 1000, 1);
        this.captureTablist = bool(p, "captureTablist", true);
        this.captureEntities = bool(p, "captureEntities", true);
        this.enabled = bool(p, "enabled", true);
    }

    public String playersUrl() { return endpoint + "/players"; }

    public boolean isConfigured() {
        return enabled && !apiKey.isEmpty()
                && endpoint.startsWith("http") && !endpoint.contains("example.com");
    }

    public static Config loadOrCreate(File file) {
        Properties p = new Properties();
        try {
            if (file.exists()) {
                InputStream in = new FileInputStream(file);
                try { p.load(in); } finally { in.close(); }
            } else {
                p.setProperty("enabled", "true");
                p.setProperty("endpoint", "https://uuids.lol/api");
                p.setProperty("apiKey", "e30a70d164f88d84aee60071df429ea65e3e41e40b5dce4e");
                p.setProperty("userAgent", "MCUUIDLogger/2.0 (legacy-forge)");
                p.setProperty("scanIntervalSeconds", "2");
                p.setProperty("flushSeconds", "5");
                p.setProperty("batchSize", "1000");
                p.setProperty("captureTablist", "true");
                p.setProperty("captureEntities", "true");
                File parent = file.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                OutputStream out = new FileOutputStream(file);
                try {
                    p.store(out, "UUID Logger config. Set endpoint (API base) + apiKey, enabled=true.");
                } finally { out.close(); }
            }
        } catch (IOException e) {
            System.err.println("[uuidlogger] config error: " + e.getMessage());
        }
        return new Config(p);
    }

    private static String stripTrailingSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
    private static boolean bool(Properties p, String k, boolean def) {
        return Boolean.parseBoolean(p.getProperty(k, Boolean.toString(def)).trim());
    }
    private static int parseInt(String s, int def, int min) {
        try { return Math.max(min, Integer.parseInt(s.trim())); }
        catch (NumberFormatException e) { return def; }
    }
}
