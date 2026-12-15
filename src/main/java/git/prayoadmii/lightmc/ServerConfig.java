package git.prayoadmii.lightmc;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

record ServerConfig(
        int port,
        int maxPlayers,
        long worldSeed,
        boolean spawnEnabled,
        double spawnX,
        double spawnZ,
        double spawnYOffset,
        float spawnYaw,
        float spawnPitch,
        boolean schematicEnabled,
        Path schematicPath,
        int schematicPasteX,
        boolean schematicPasteOnTerrain,
        int schematicPasteY,
        int schematicPasteZ,
        String motd,
        boolean proxyProtocolEnabled
) {
    private static final Logger LOGGER = LoggerFactory.getLogger(ServerConfig.class);
    private static final int CURRENT_VERSION = 2;
    private static final Set<String> CONFIG_KEYS = Set.of(
            "server-port",
            "max-players",
            "world-seed",
            "spawn-enabled",
            "spawn-x",
            "spawn-z",
            "spawn-y-offset",
            "spawn-yaw",
            "spawn-pitch",
            "spawn-schematic-enabled",
            "spawn-schematic",
            "spawn-schematic-paste-x",
            "spawn-schematic-paste-y",
            "spawn-schematic-paste-z",
            "motd",
            "haproxy-protocol-enabled",
            "config-ver"
    );

    static ServerConfig load(Path path) throws IOException {
        boolean created = false;
        if (Files.notExists(path)) {
            Files.createDirectories(path.toAbsolutePath().getParent());
            try (InputStream template = ServerConfig.class.getResourceAsStream("/config.yml")) {
                if (template == null) {
                    throw new IOException("Bundled config.yml resource is missing");
                }
                Files.copy(template, path);
            }
            created = true;
            LOGGER.info("Created default configuration at {}", path.toAbsolutePath());
        }

        Map<String, String> values = readValues(path);
        int version = parseInt(values.getOrDefault("config-ver", "0"), "config-ver");
        if (version > CURRENT_VERSION) {
            throw new IllegalStateException("Configuration version " + version
                    + " is newer than the supported version " + CURRENT_VERSION);
        }
        String configuredSeed = values.get("world-seed");
        boolean generatedSeed = configuredSeed == null || configuredSeed.isBlank();
        if (generatedSeed) {
            values.put("world-seed", Long.toString(ThreadLocalRandom.current().nextLong()));
        }
        long worldSeed = parseLong(values.get("world-seed"), "world-seed");
        boolean incomplete = false;
        for (String key : CONFIG_KEYS) {
            if (!key.equals("config-ver") && !values.containsKey(key)) {
                incomplete = true;
                break;
            }
        }
        if (version < CURRENT_VERSION || incomplete || generatedSeed) {
            Map<String, String> defaults = defaults(worldSeed);
            int previousVersion = version;
            Path backup = path.resolveSibling(path.getFileName() + ".v" + previousVersion + ".bak");
            if (!created) {
                Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
            }
            while (version < CURRENT_VERSION) {
                values = migrate(version, values, defaults);
                version++;
            }
            defaults.forEach(values::putIfAbsent);
            values.put("config-ver", Integer.toString(version));
            Files.writeString(path, render(values, version), StandardCharsets.UTF_8);
            if (!created) {
                LOGGER.info("Migrated configuration to version {}; previous file backed up to {}",
                        version, backup.toAbsolutePath());
            }
        }
        return fromValues(values);
    }

    private static Map<String, String> migrate(
            int fromVersion, Map<String, String> values, Map<String, String> defaults
    ) {
        Map<String, String> migrated = new LinkedHashMap<>(values);
        switch (fromVersion) {
            case 0 -> defaults.forEach(migrated::putIfAbsent);
            case 1 -> {
                for (String key : List.of(
                        "spawn-schematic-paste-x",
                        "spawn-schematic-paste-y",
                        "spawn-schematic-paste-z",
                        "motd"
                )) {
                    migrated.putIfAbsent(key, defaults.get(key));
                }
            }
            default -> throw new IllegalStateException(
                    "No configuration migration is defined from version " + fromVersion);
        }
        return migrated;
    }

    private static ServerConfig fromValues(Map<String, String> values) {
        Map<String, String> defaults = defaults(0);
        int port = parseInt(value(values, defaults, "server-port"), "server-port");
        int maxPlayers = parseInt(value(values, defaults, "max-players"), "max-players");
        long worldSeed = parseLong(value(values, defaults, "world-seed"), "world-seed");
        double spawnX = parseDouble(value(values, defaults, "spawn-x"), "spawn-x");
        double spawnZ = parseDouble(value(values, defaults, "spawn-z"), "spawn-z");
        double spawnYOffset = parseDouble(value(values, defaults, "spawn-y-offset"), "spawn-y-offset");
        float spawnYaw = parseFloat(value(values, defaults, "spawn-yaw"), "spawn-yaw");
        float spawnPitch = parseFloat(value(values, defaults, "spawn-pitch"), "spawn-pitch");
        boolean spawnEnabled = parseBoolean(value(values, defaults, "spawn-enabled"), "spawn-enabled");
        boolean schematicEnabled = parseBoolean(
                value(values, defaults, "spawn-schematic-enabled"), "spawn-schematic-enabled");
        int schematicPasteX = parseInt(value(values, defaults, "spawn-schematic-paste-x"),
                "spawn-schematic-paste-x");
        String schematicPasteYValue = value(values, defaults, "spawn-schematic-paste-y");
        boolean schematicPasteOnTerrain = schematicPasteYValue.equalsIgnoreCase("terrain");
        int schematicPasteY = schematicPasteOnTerrain ? 0 : parseInt(schematicPasteYValue,
                "spawn-schematic-paste-y");
        int schematicPasteZ = parseInt(value(values, defaults, "spawn-schematic-paste-z"),
                "spawn-schematic-paste-z");
        String motd = value(values, defaults, "motd");
        boolean proxyProtocolEnabled = parseBoolean(
                value(values, defaults, "haproxy-protocol-enabled"), "haproxy-protocol-enabled");
        Path schematicPath = Path.of(value(values, defaults, "spawn-schematic"));

        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("server-port must be between 1 and 65535");
        }
        if (maxPlayers < 1 || maxPlayers > 1000) {
            throw new IllegalArgumentException("max-players must be between 1 and 1000");
        }
        if (spawnPitch < -90 || spawnPitch > 90) {
            throw new IllegalArgumentException("spawn-pitch must be between -90 and 90");
        }
        if (schematicEnabled && schematicPath.toString().isBlank()) {
            throw new IllegalArgumentException("spawn-schematic must not be empty when schematic loading is enabled");
        }

        return new ServerConfig(port, maxPlayers, worldSeed, spawnEnabled, spawnX, spawnZ, spawnYOffset,
                spawnYaw, spawnPitch, schematicEnabled, schematicPath, schematicPasteX, schematicPasteOnTerrain,
                schematicPasteY, schematicPasteZ, motd, proxyProtocolEnabled);
    }

    private static Map<String, String> readValues(Path path) throws IOException {
        Map<String, String> values = new LinkedHashMap<>();
        List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        for (int index = 0; index < lines.size(); index++) {
            String line = stripComment(lines.get(index)).trim();
            if (line.isEmpty()) {
                continue;
            }
            int separator = line.indexOf(':');
            if (separator <= 0) {
                throw new IOException("Invalid configuration entry at " + path + ":" + (index + 1));
            }
            String key = line.substring(0, separator).trim();
            String value = unquote(line.substring(separator + 1).trim(), path, index + 1);
            if (key.isEmpty() || values.putIfAbsent(key, value) != null) {
                throw new IOException("Invalid or duplicate configuration key at " + path + ":" + (index + 1));
            }
        }
        return values;
    }

    private static String stripComment(String line) {
        boolean singleQuoted = false;
        boolean doubleQuoted = false;
        boolean escaped = false;
        for (int index = 0; index < line.length(); index++) {
            char character = line.charAt(index);
            if (escaped) {
                escaped = false;
            } else if (character == '\\' && doubleQuoted) {
                escaped = true;
            } else if (character == '\'' && !doubleQuoted) {
                singleQuoted = !singleQuoted;
            } else if (character == '"' && !singleQuoted) {
                doubleQuoted = !doubleQuoted;
            } else if (character == '#' && !singleQuoted && !doubleQuoted
                    && (index == 0 || Character.isWhitespace(line.charAt(index - 1)))) {
                return line.substring(0, index);
            }
        }
        return line;
    }

    private static String unquote(String value, Path path, int lineNumber) throws IOException {
        if (value.isEmpty()) {
            return value;
        }
        char quote = value.charAt(0);
        if ((quote != '"' && quote != '\'') || value.charAt(value.length() - 1) != quote) {
            if (quote == '"' || quote == '\'') {
                throw new IOException("Unterminated quoted value at " + path + ":" + lineNumber);
            }
            return value;
        }
        String content = value.substring(1, value.length() - 1);
        if (quote == '\'') {
            return content.replace("''", "'");
        }
        StringBuilder unescaped = new StringBuilder(content.length());
        for (int index = 0; index < content.length(); index++) {
            char character = content.charAt(index);
            if (character != '\\' || index + 1 == content.length()) {
                unescaped.append(character);
                continue;
            }
            char escaped = content.charAt(++index);
            switch (escaped) {
                case 'n' -> unescaped.append('\n');
                case 'r' -> unescaped.append('\r');
                case 't' -> unescaped.append('\t');
                case '\\' -> unescaped.append('\\');
                case '"' -> unescaped.append('"');
                default -> unescaped.append('\\').append(escaped);
            }
        }
        return unescaped.toString();
    }

    private static Map<String, String> defaults(long worldSeed) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("server-port", "6020");
        values.put("max-players", "25");
        values.put("world-seed", Long.toString(worldSeed));
        values.put("spawn-enabled", "true");
        values.put("spawn-x", "0.5");
        values.put("spawn-z", "0.5");
        values.put("spawn-y-offset", "1.0");
        values.put("spawn-yaw", "0.0");
        values.put("spawn-pitch", "0.0");
        values.put("spawn-schematic-enabled", "false");
        values.put("spawn-schematic", "spawn.schem");
        values.put("spawn-schematic-paste-x", "0");
        values.put("spawn-schematic-paste-y", "terrain");
        values.put("spawn-schematic-paste-z", "0");
        values.put("motd", "§aLightServer §7| §fA new world awaits!");
        values.put("haproxy-protocol-enabled", "false");
        return values;
    }

    private static String render(Map<String, String> values, int version) {
        Map<String, String> defaults = defaults(0);
        StringBuilder config = new StringBuilder("""
                # Network settings
                # Changing the port requires restarting the server.
                """);
        append(config, values, defaults, "server-port", "Port the Minecraft server listens on.");
        append(config, values, defaults, "max-players", "Maximum players allowed to join.");
        config.append("""

                # Server list
                # Uses classic Mojang section-sign formatting codes, not MiniMessage.
                # Use \n inside the quoted value to start a second line.
                """);
        config.append("motd: ")
                .append(yamlQuote(values.getOrDefault("motd", defaults.get("motd"))))
                .append('\n');
        config.append("""

                # World generation
                # Leave the seed empty to generate a random seed once on first start.
                # Keep this seed unchanged to keep the generated terrain the same after restarts.
                """);
        append(config, values, defaults, "world-seed", "Seed used for terrain and biome generation.");
        config.append("""

                # Spawn location
                # X and Z are world coordinates; Y offset is above the generated terrain,
                # or above the schematic at the configured spawn column when one is loaded.
                """);
        append(config, values, defaults, "spawn-enabled", "Enable the configured spawn point and /spawn.");
        append(config, values, defaults, "spawn-x", "Spawn X coordinate.");
        append(config, values, defaults, "spawn-z", "Spawn Z coordinate.");
        append(config, values, defaults, "spawn-y-offset", "Vertical offset above terrain or schematic.");
        append(config, values, defaults, "spawn-yaw", "Spawn rotation yaw.");
        append(config, values, defaults, "spawn-pitch", "Spawn rotation pitch.");
        config.append("""

                # Sponge Schematic v3
                # Place the configured file in the server working directory.
                """);
        append(config, values, defaults, "spawn-schematic-enabled", "Load and paste the spawn schematic.");
        config.append("spawn-schematic: ")
                .append(yamlQuote(values.getOrDefault("spawn-schematic", defaults.get("spawn-schematic"))))
                .append('\n');
        append(config, values, defaults, "spawn-schematic-paste-x",
                "Schematic paste X coordinate.");
        config.append("# Schematic paste Y coordinate, or 'terrain' to place it just above terrain.\n")
                .append("spawn-schematic-paste-y: ")
                .append(values.getOrDefault("spawn-schematic-paste-y", defaults.get("spawn-schematic-paste-y")))
                .append('\n');
        append(config, values, defaults, "spawn-schematic-paste-z",
                "Schematic paste Z coordinate.");
        config.append("""

                # HAProxy PROXY protocol v1/v2
                # Only enable this behind a trusted proxy and restrict the server port with a firewall.
                # Minestom requires the header but does not restrict which source IP may send one.
                """);
        append(config, values, defaults, "haproxy-protocol-enabled", "Require a PROXY protocol header on connections.");

        Set<String> unknown = new LinkedHashSet<>(values.keySet());
        unknown.removeAll(CONFIG_KEYS);
        if (!unknown.isEmpty()) {
            config.append("\n# Unrecognized settings retained during migration.\n");
            for (String key : unknown) {
                if (key.matches("[A-Za-z0-9._-]+")) {
                    config.append(key).append(": ").append(yamlQuote(values.get(key))).append('\n');
                }
            }
        }

        config.append("\n# Keep this version marker at the bottom of the file.\nconfig-ver: ")
                .append(version)
                .append('\n');
        return config.toString();
    }

    private static void append(StringBuilder config, Map<String, String> values, Map<String, String> defaults,
                               String key, String comment) {
        config.append("# ").append(comment).append('\n')
                .append(key).append(": ")
                .append(values.getOrDefault(key, defaults.get(key)))
                .append("\n");
    }

    private static String yamlQuote(String value) {
        StringBuilder quoted = new StringBuilder(value.length() + 2).append('"');
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '\\' -> quoted.append("\\\\");
                case '"' -> quoted.append("\\\"");
                case '\n' -> quoted.append("\\n");
                case '\r' -> quoted.append("\\r");
                case '\t' -> quoted.append("\\t");
                default -> quoted.append(character);
            }
        }
        return quoted.append('"').toString();
    }

    private static String value(Map<String, String> values, Map<String, String> defaults, String key) {
        return values.getOrDefault(key, defaults.get(key));
    }

    private static int parseInt(String value, String key) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Invalid integer for " + key + ": " + value, exception);
        }
    }

    private static long parseLong(String value, String key) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Invalid integer for " + key + ": " + value, exception);
        }
    }

    private static double parseDouble(String value, String key) {
        try {
            double parsed = Double.parseDouble(value);
            if (!Double.isFinite(parsed)) {
                throw new NumberFormatException("not finite");
            }
            return parsed;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Invalid number for " + key + ": " + value, exception);
        }
    }

    private static float parseFloat(String value, String key) {
        try {
            float parsed = Float.parseFloat(value);
            if (!Float.isFinite(parsed)) {
                throw new NumberFormatException("not finite");
            }
            return parsed;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Invalid number for " + key + ": " + value, exception);
        }
    }

    private static boolean parseBoolean(String value, String key) {
        if (value.equalsIgnoreCase("true")) {
            return true;
        }
        if (value.equalsIgnoreCase("false")) {
            return false;
        }
        throw new IllegalArgumentException("Invalid boolean for " + key + ": " + value);
    }
}
