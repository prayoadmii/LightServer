package git.prayoadmii.lightmc;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.minestom.server.Auth;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.event.player.AsyncPlayerPreLoginEvent;
import net.minestom.server.event.player.PlayerBlockBreakEvent;
import net.minestom.server.event.player.PlayerBlockPlaceEvent;
import net.minestom.server.event.player.PlayerChatEvent;
import net.minestom.server.event.player.PlayerChunkLoadEvent;
import net.minestom.server.event.player.PlayerChunkUnloadEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.event.server.ServerListPingEvent;
import net.minestom.server.instance.ChunkLoader;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.LightingChunk;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.generator.GenerationUnit;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.ping.Status;
import net.minestom.server.registry.RegistryKey;
import net.minestom.server.world.biome.Biome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

public final class LightServer {
    private static final int WORLD_FLOOR = 0;
    private static final int BASE_HEIGHT = 64;
    private static final int STONE_DEPTH = 10;
    private static final double VOID_Y = -16;
    private static final Logger LOGGER = LoggerFactory.getLogger(LightServer.class);

    private LightServer() {
    }

    public static void main(String[] args) throws IOException {
        LOGGER.info("Starting LightServer...");

        ServerConfig config = ServerConfig.load(Path.of("config.yml"));
        byte[] serverIcon = loadServerIcon(Path.of("server-icon.png"));
        System.setProperty("minestom.proxy-protocol", Boolean.toString(config.proxyProtocolEnabled()));
        System.setProperty("minestom.proxy-protocol.required", Boolean.toString(config.proxyProtocolEnabled()));
        if (config.proxyProtocolEnabled()) {
            LOGGER.warn("HAProxy protocol is enabled. Restrict this listener to trusted proxies with a firewall.");
        }

        MinecraftServer server = MinecraftServer.init(new Auth.Offline());
        InstanceContainer instance = MinecraftServer.getInstanceManager().createInstanceContainer();
        instance.setChunkSupplier(LightingChunk::new);
        instance.setChunkLoader(ChunkLoader.noop());

        long terrainSeed = mix(config.worldSeed() ^ 0x4C69676874536572L);
        long biomeSeed = mix(config.worldSeed() ^ 0x42696F6D654C616EL);
        int schematicBaseY = config.schematicPasteOnTerrain()
                ? terrainHeight(config.schematicPasteX(), config.schematicPasteZ(), terrainSeed) + 1
                : config.schematicPasteY();
        SpongeSchematic schematic = config.schematicEnabled()
                ? SpongeSchematic.load(config.schematicPath(), config.schematicPasteX(), schematicBaseY,
                        config.schematicPasteZ())
                : null;
        Pos spawn = getSpawn(config, schematic, terrainSeed);
        EditedBlockStore editedBlocks = new EditedBlockStore(instance, Path.of("world"));
        TransientChunkTracker chunkTracker = new TransientChunkTracker(instance, editedBlocks);
        instance.setGenerator(unit -> generateTerrain(unit, terrainSeed, biomeSeed, schematic, editedBlocks));
        ServerCommands.register(instance, spawn, config.spawnEnabled());

        MinecraftServer.getGlobalEventHandler().addListener(AsyncPlayerPreLoginEvent.class, event -> {
            GameProfile profile = event.getGameProfile();
            event.setGameProfile(new GameProfile(UUID.randomUUID(), profile.name(), profile.properties()));
        });
        MinecraftServer.getGlobalEventHandler().addListener(AsyncPlayerConfigurationEvent.class, event -> {
            if (event.isFirstConfig()
                    && MinecraftServer.getConnectionManager().getOnlinePlayerCount()
                            + MinecraftServer.getConnectionManager().getConfigPlayers().size() > config.maxPlayers()) {
                event.getPlayer().kick("Server is full. The maximum player count is " + config.maxPlayers() + ".");
                return;
            }
            event.setSpawningInstance(instance);
            event.getPlayer().setRespawnPoint(spawn);
        });
        MinecraftServer.getGlobalEventHandler().addListener(ServerListPingEvent.class, event -> {
            var status = Status.builder(event.getStatus())
                    .description(LegacyComponentSerializer.legacySection().deserialize(config.motd()))
                    .playerInfo(MinecraftServer.getConnectionManager().getOnlinePlayerCount(), config.maxPlayers());
            if (serverIcon != null) {
                status.favicon(serverIcon);
            }
            event.setStatus(status.build());
        });
        MinecraftServer.getGlobalEventHandler().addListener(PlayerSpawnEvent.class, event -> {
            if (event.isFirstSpawn()) {
                event.getPlayer().setGameMode(GameMode.CREATIVE);
                announceJoin(event.getPlayer());
            }
        });
        MinecraftServer.getGlobalEventHandler().addListener(PlayerDisconnectEvent.class, event -> {
            LOGGER.info("{} left the game", event.getPlayer().getUsername());
            Component message = Component.translatable(
                    "multiplayer.player.left", Component.text(event.getPlayer().getUsername()));
            MinecraftServer.getConnectionManager().getOnlinePlayers().stream()
                    .filter(player -> player != event.getPlayer())
                    .forEach(player -> player.sendMessage(message));
        });
        MinecraftServer.getGlobalEventHandler().addListener(PlayerChatEvent.class, event ->
                LOGGER.info("<{}> {}", event.getPlayer().getUsername(), event.getRawMessage()));
        MinecraftServer.getGlobalEventHandler().addListener(PlayerChunkLoadEvent.class, chunkTracker::onChunkLoad);
        MinecraftServer.getGlobalEventHandler().addListener(PlayerChunkUnloadEvent.class, chunkTracker::onChunkUnload);
        MinecraftServer.getGlobalEventHandler().addListener(PlayerDisconnectEvent.class, chunkTracker::onPlayerDisconnect);
        MinecraftServer.getGlobalEventHandler().addListener(PlayerBlockBreakEvent.class, event -> {
            if (event.isCancelled()) {
                return;
            }
            BlockVec position = event.getBlockPosition();
            if (schematic != null && schematic.protectsBlock(position.blockX(), position.blockZ())) {
                event.setCancelled(true);
                return;
            }
            editedBlocks.markChanged(event);
        });
        MinecraftServer.getGlobalEventHandler().addListener(PlayerBlockPlaceEvent.class, event -> {
            if (event.isCancelled()) {
                return;
            }
            BlockVec position = event.getBlockPosition();
            if (schematic != null && schematic.protectsBlock(position.blockX(), position.blockZ())) {
                event.setCancelled(true);
                return;
            }
            editedBlocks.markChanged(event);
        });
        MinecraftServer.getGlobalEventHandler().addListener(PlayerMoveEvent.class, event -> {
            if (event.getNewPosition().y() < VOID_Y) {
                event.setNewPosition(spawn);
            }
        });

        LOGGER.info("Starting world with seed {}", config.worldSeed());
        server.start("0.0.0.0", config.port());
    }

    private static byte[] loadServerIcon(Path path) throws IOException {
        if (Files.notExists(path)) {
            return null;
        }

        byte[] pngBytes = Files.readAllBytes(path);
        byte[] signature = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        for (int index = 0; index < signature.length; index++) {
            if (pngBytes.length <= index || pngBytes[index] != signature[index]) {
                throw new IOException(path + " is not a valid PNG file");
            }
        }
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(pngBytes));
        if (image == null || image.getWidth() != 64 || image.getHeight() != 64) {
            throw new IOException(path + " must be a valid 64x64 PNG image");
        }
        LOGGER.info("Loaded server icon from {}", path.toAbsolutePath());
        return pngBytes;
    }

    private static void announceJoin(net.minestom.server.entity.Player player) {
        LOGGER.info("{} joined the game", player.getUsername());
        Component message = Component.translatable(
                "multiplayer.player.joined", Component.text(player.getUsername()));
        MinecraftServer.getConnectionManager().getOnlinePlayers().forEach(viewer -> viewer.sendMessage(message));
    }

    private static Pos getSpawn(ServerConfig config, SpongeSchematic schematic, long terrainSeed) {
        if (!config.spawnEnabled()) {
            return new Pos(16.5, terrainHeight(16, 16, terrainSeed) + 1, 16.5);
        }
        int blockX = (int) Math.floor(config.spawnX());
        int blockZ = (int) Math.floor(config.spawnZ());
        Integer schematicTop = schematic == null ? null : schematic.highestBlockAt(blockX, blockZ);
        double baseY = schematicTop == null
                ? terrainHeight(blockX, blockZ, terrainSeed)
                : schematicTop;
        return new Pos(config.spawnX(), baseY + config.spawnYOffset(), config.spawnZ(),
                config.spawnYaw(), config.spawnPitch());
    }

    private static void generateTerrain(
            GenerationUnit unit, long terrainSeed, long biomeSeed,
            SpongeSchematic schematic, EditedBlockStore editedBlocks
    ) {
        BlockVec start = unit.absoluteStart();
        BlockVec end = unit.absoluteEnd();
        int firstY = Math.max(WORLD_FLOOR, start.blockY());
        int centerX = start.blockX() + (end.blockX() - start.blockX() - 1) / 2;
        int centerZ = start.blockZ() + (end.blockZ() - start.blockZ() - 1) / 2;
        RegistryKey<Biome> biome = biomeAt(centerX, centerZ, biomeSeed);
        Block surface = biome == Biome.DESERT ? Block.SAND : Block.GRASS_BLOCK;
        Block soil = biome == Biome.DESERT ? Block.SAND : Block.DIRT;
        int soilDepth = biome == Biome.DESERT ? 4 : 3;
        unit.modifier().fillBiome(biome);

        int width = end.blockX() - start.blockX();
        int depth = end.blockZ() - start.blockZ();
        int[] heights = new int[width * depth];
        int sharedStoneStart = Integer.MIN_VALUE;
        int sharedStoneEnd = Integer.MAX_VALUE;
        int index = 0;
        for (int x = start.blockX(); x < end.blockX(); x++) {
            for (int z = start.blockZ(); z < end.blockZ(); z++) {
                int height = terrainHeight(x, z, terrainSeed);
                heights[index++] = height;
                sharedStoneStart = Math.max(sharedStoneStart, height - soilDepth - STONE_DEPTH);
                sharedStoneEnd = Math.min(sharedStoneEnd, height - soilDepth);
            }
        }

        int endY = end.blockY();
        int bulkStoneStart = Math.max(firstY, sharedStoneStart);
        int bulkStoneEnd = Math.min(endY, sharedStoneEnd);
        if (bulkStoneStart < bulkStoneEnd) {
            unit.modifier().fillHeight(bulkStoneStart, bulkStoneEnd, Block.STONE);
        }

        index = 0;
        for (int x = start.blockX(); x < end.blockX(); x++) {
            for (int z = start.blockZ(); z < end.blockZ(); z++) {
                int height = heights[index++];
                int stoneStart = Math.max(firstY, height - soilDepth - STONE_DEPTH);
                int stoneEnd = Math.min(endY, height - soilDepth);
                for (int y = stoneStart; y < stoneEnd; y++) {
                    if (y < bulkStoneStart || y >= bulkStoneEnd) {
                        unit.modifier().setBlock(x, y, z, Block.STONE);
                    }
                }

                int soilStart = Math.max(firstY, height - soilDepth);
                int soilEnd = Math.min(endY, height);
                for (int y = soilStart; y < soilEnd; y++) {
                    unit.modifier().setBlock(x, y, z, soil);
                }

                if (height >= firstY && height < endY) {
                    unit.modifier().setBlock(x, height, z, surface);
                }
            }
        }
        if (schematic != null) {
            schematic.apply(unit);
        }
        editedBlocks.apply(unit);
    }

    private static int terrainHeight(int x, int z, long terrainSeed) {
        double broad = valueNoise(x, z, 0.006, terrainSeed) * 15;
        double detail = valueNoise(x, z, 0.028, terrainSeed + 1) * 4;
        return BASE_HEIGHT + (int) Math.round(broad + detail);
    }

    private static RegistryKey<Biome> biomeAt(int x, int z, long biomeSeed) {
        double climate = valueNoise(x, z, 0.012, biomeSeed);
        if (climate < -0.4) {
            return Biome.DESERT;
        }
        if (climate > 0.18) {
            return Biome.FOREST;
        }
        return Biome.PLAINS;
    }

    private static double valueNoise(int x, int z, double scale, long seed) {
        double scaledX = x * scale;
        double scaledZ = z * scale;
        int gridX = (int) Math.floor(scaledX);
        int gridZ = (int) Math.floor(scaledZ);
        double blendX = smooth(scaledX - gridX);
        double blendZ = smooth(scaledZ - gridZ);

        double north = interpolate(lattice(gridX, gridZ, seed), lattice(gridX + 1, gridZ, seed), blendX);
        double south = interpolate(lattice(gridX, gridZ + 1, seed), lattice(gridX + 1, gridZ + 1, seed), blendX);
        return interpolate(north, south, blendZ);
    }

    private static double lattice(int x, int z, long seed) {
        long hash = mix(seed ^ (long) x * 0x9E3779B97F4A7C15L ^ (long) z * 0xC2B2AE3D27D4EB4FL);
        return ((hash >>> 11) * 0x1.0p-53) * 2 - 1;
    }

    private static long mix(long value) {
        value = (value ^ value >>> 30) * 0xBF58476D1CE4E5B9L;
        value = (value ^ value >>> 27) * 0x94D049BB133111EBL;
        return value ^ value >>> 31;
    }

    private static double smooth(double value) {
        return value * value * (3 - 2 * value);
    }

    private static double interpolate(double from, double to, double amount) {
        return from + (to - from) * amount;
    }
}
