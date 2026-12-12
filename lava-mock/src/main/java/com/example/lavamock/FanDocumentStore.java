/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Mock LAVA MCP server for the Bilt x LAVA hackathon prototype.
 */
package com.example.lavamock;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * NoSQL side: one JSON document per LAVA fan, keyed by lava_fan_id, stored in a single file.
 *
 * <p>Documents are plain {@code Map}/{@code List} trees so their shape can differ per fan. Top-level
 * keys starting with "_" are file metadata, not fans. The file is re-read on every call (so manual
 * edits show up), and writes go through a temp file plus an atomic move.
 *
 * <p>The tracked seed file is never written. If the working file is missing, it is created as a
 * copy of the seed (same idea as building the SQLite DB from the .sql file).
 */
public class FanDocumentStore {

    private static final TypeReference<LinkedHashMap<String, Object>> DOC_MAP = new TypeReference<>() {};

    private final Path file;
    private final JsonMapper mapper;

    public FanDocumentStore(Path file, Path seed, JsonMapper mapper) {
        this.file = file;
        this.mapper = mapper;
        if (!Files.isRegularFile(file)) {
            if (seed == null || !Files.isRegularFile(seed)) {
                throw new IllegalStateException("Fan document file not found: " + file + " (seed: " + seed + ")");
            }
            try {
                Path parent = file.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.copy(seed, file);
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot create " + file + " from seed " + seed, e);
            }
        }
    }

    public synchronized Optional<Map<String, Object>> find(String lavaFanId) {
        if (lavaFanId == null || lavaFanId.startsWith("_")) {
            return Optional.empty();
        }
        return Optional.ofNullable(asMap(readAll().get(lavaFanId)));
    }

    /** All fan documents (metadata keys skipped). */
    public synchronized List<Map<String, Object>> findAll() {
        List<Map<String, Object>> docs = new ArrayList<>();
        readAll().forEach((key, value) -> {
            Map<String, Object> doc = asMap(value);
            if (!key.startsWith("_") && doc != null) {
                docs.add(doc);
            }
        });
        return docs;
    }

    /**
     * Reads the file, applies {@code change} to one fan document, and writes the file back.
     *
     * @return the updated document, or empty if the fan does not exist
     */
    public synchronized Optional<Map<String, Object>> update(String lavaFanId, Consumer<Map<String, Object>> change) {
        LinkedHashMap<String, Object> all = readAll();
        Map<String, Object> doc = lavaFanId == null || lavaFanId.startsWith("_") ? null : asMap(all.get(lavaFanId));
        if (doc == null) {
            return Optional.empty();
        }
        change.accept(doc);
        writeAll(all);
        return Optional.of(doc);
    }

    private LinkedHashMap<String, Object> readAll() {
        try {
            return mapper.readValue(Files.readString(file), DOC_MAP);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
    }

    private void writeAll(Map<String, Object> all) {
        try {
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(all) + "\n");
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicNotSupported) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
    }

    @SuppressWarnings("unchecked")
    static List<Object> asList(Object value) {
        return value instanceof List<?> l ? (List<Object>) l : null;
    }
}
