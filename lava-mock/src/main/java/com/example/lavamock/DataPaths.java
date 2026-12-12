/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Mock LAVA MCP server for the Bilt x LAVA hackathon prototype.
 */
package com.example.lavamock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Where the mock data lives.
 *
 * <p>Seed files are tracked in git and never written: {@code bilt_identity.sql} and
 * {@code lava_fans.json}. Runtime files are generated from them on first start and gitignored:
 * {@code bilt_identity.db} and {@code lava_fans.local.json}. Delete the runtime files to reset.
 *
 * <p>Resolution order for the data directory: env {@code LAVA_DATA_DIR}, else {@code ./mock-data},
 * else {@code ../mock-data} (so the server works when started from the repo root or from
 * {@code lava-mock/}). {@code LAVA_DB_PATH} and {@code LAVA_JSON_PATH} override the runtime files.
 */
public record DataPaths(Path sqlScript, Path database, Path fanSeed, Path fanDocuments) {

    public static final String SQL_FILE = "bilt_identity.sql";
    public static final String DB_FILE = "bilt_identity.db";
    public static final String JSON_FILE = "lava_fans.json";
    public static final String JSON_LOCAL_FILE = "lava_fans.local.json";

    /** All files inside one directory. */
    public static DataPaths inDirectory(Path dir) {
        return new DataPaths(dir.resolve(SQL_FILE), dir.resolve(DB_FILE), dir.resolve(JSON_FILE),
                dir.resolve(JSON_LOCAL_FILE));
    }

    /** Resolve from environment variables and the working directory. */
    public static DataPaths resolve() {
        Path dir = findDataDir();
        DataPaths defaults = inDirectory(dir);
        Path db = envPath("LAVA_DB_PATH", defaults.database());
        Path json = envPath("LAVA_JSON_PATH", defaults.fanDocuments());
        return new DataPaths(defaults.sqlScript(), db, defaults.fanSeed(), json);
    }

    private static Path findDataDir() {
        String fromEnv = System.getenv("LAVA_DATA_DIR");
        if (fromEnv != null && !fromEnv.isBlank()) {
            return Paths.get(fromEnv).toAbsolutePath().normalize();
        }
        for (String candidate : new String[] {"mock-data", "../mock-data"}) {
            Path p = Paths.get(candidate).toAbsolutePath().normalize();
            if (Files.isRegularFile(p.resolve(SQL_FILE))) {
                return p;
            }
        }
        throw new IllegalStateException(
                "Could not find mock-data/" + SQL_FILE + " from " + Paths.get("").toAbsolutePath()
                        + ". Run from the repo root or lava-mock/, or set LAVA_DATA_DIR.");
    }

    private static Path envPath(String name, Path fallback) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? fallback : Paths.get(value).toAbsolutePath().normalize();
    }
}
