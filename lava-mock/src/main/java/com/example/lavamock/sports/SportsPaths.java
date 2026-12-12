/* SIMULATED / MOCK DATA is separate from these public sports snapshots. */
package com.example.lavamock.sports;

import java.nio.file.*;

/** Shared by the shaded LAVA importer and Spring, from either module or repo root. */
public final class SportsPaths {
    public static Path module() {
        if (Files.isDirectory(Path.of("lava-mock"))) return Path.of("lava-mock");
        if (Files.isDirectory(Path.of("../lava-mock"))) return Path.of("../lava-mock");
        return Path.of(".");
    }

    public static Path database(String override) {
        return override == null || override.isBlank() ? module().resolve("sports.db") : Path.of(override);
    }
}
