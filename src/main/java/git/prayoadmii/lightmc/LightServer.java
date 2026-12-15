package git.prayoadmii.lightmc;

import net.minestom.server.Auth;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.event.server.ServerListPingEvent;
import net.minestom.server.instance.ChunkLoader;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.LightingChunk;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.generator.GenerationUnit;
import net.minestom.server.ping.Status;
import net.minestom.server.registry.RegistryKey;
import net.minestom.server.world.biome.Biome;

import java.util.concurrent.ThreadLocalRandom;

public final class LightServer {
    private static final int WORLD_FLOOR = 0;
    private static final int BASE_HEIGHT = 64;
    private static final int MAX_PLAYERS = 25;
    private static final double VOID_Y = -16;
    private static final long WORLD_SEED = ThreadLocalRandom.current().nextLong();
    private static final long TERRAIN_SEED = mix(WORLD_SEED ^ 0x4C69676874536572L);
    private static final long BIOME_SEED = mix(WORLD_SEED ^ 0x42696F6D654C616EL);
    private static final Pos SPAWN = new Pos(16.5, terrainHeight(16, 16) + 1, 16.5);

    private LightServer() {
    }

    public static void main(String[] args) {
        MinecraftServer server = MinecraftServer.init(new Auth.Offline());
        InstanceContainer instance = MinecraftServer.getInstanceManager().createInstanceContainer();
        instance.setChunkSupplier(LightingChunk::new);
        instance.setChunkLoader(ChunkLoader.noop());

        instance.setGenerator(LightServer::generateTerrain);

        MinecraftServer.getGlobalEventHandler().addListener(AsyncPlayerConfigurationEvent.class, event -> {
            if (event.isFirstConfig()
                    && MinecraftServer.getConnectionManager().getOnlinePlayerCount()
                            + MinecraftServer.getConnectionManager().getConfigPlayers().size() > MAX_PLAYERS) {
                event.getPlayer().kick("Server is full. The maximum player count is " + MAX_PLAYERS + ".");
                return;
            }
            event.setSpawningInstance(instance);
            event.getPlayer().setRespawnPoint(SPAWN);
        });
        MinecraftServer.getGlobalEventHandler().addListener(ServerListPingEvent.class, event ->
                event.setStatus(Status.builder(event.getStatus())
                        .playerInfo(MinecraftServer.getConnectionManager().getOnlinePlayerCount(), MAX_PLAYERS)
                        .build()));
        MinecraftServer.getGlobalEventHandler().addListener(PlayerSpawnEvent.class, event ->
                event.getPlayer().setGameMode(GameMode.CREATIVE));
        MinecraftServer.getGlobalEventHandler().addListener(PlayerMoveEvent.class, event -> {
            if (event.getNewPosition().y() < VOID_Y) {
                event.setNewPosition(SPAWN);
            }
        });

        server.start("0.0.0.0", 6020);
    }

    private static void generateTerrain(GenerationUnit unit) {
        BlockVec start = unit.absoluteStart();
        BlockVec end = unit.absoluteEnd();
        int firstY = Math.max(WORLD_FLOOR, start.blockY());
        int centerX = start.blockX() + (end.blockX() - start.blockX() - 1) / 2;
        int centerZ = start.blockZ() + (end.blockZ() - start.blockZ() - 1) / 2;
        RegistryKey<Biome> biome = biomeAt(centerX, centerZ);
        Block surface = biome == Biome.DESERT ? Block.SAND : Block.GRASS_BLOCK;
        Block soil = biome == Biome.DESERT ? Block.SAND : Block.DIRT;
        int soilDepth = biome == Biome.DESERT ? 4 : 3;
        unit.modifier().fillBiome(biome);

        int width = end.blockX() - start.blockX();
        int depth = end.blockZ() - start.blockZ();
        int[] heights = new int[width * depth];
        int minimumStoneHeight = Integer.MAX_VALUE;
        int index = 0;
        for (int x = start.blockX(); x < end.blockX(); x++) {
            for (int z = start.blockZ(); z < end.blockZ(); z++) {
                int height = terrainHeight(x, z);
                heights[index++] = height;
                minimumStoneHeight = Math.min(minimumStoneHeight, height - soilDepth);
            }
        }

        int endY = end.blockY();
        unit.modifier().fillHeight(firstY, Math.min(minimumStoneHeight, endY), Block.STONE);

        index = 0;
        for (int x = start.blockX(); x < end.blockX(); x++) {
            for (int z = start.blockZ(); z < end.blockZ(); z++) {
                int height = heights[index++];
                int stoneStart = Math.max(firstY, minimumStoneHeight);
                int stoneEnd = Math.min(endY, height - soilDepth);
                for (int y = stoneStart; y < stoneEnd; y++) {
                    unit.modifier().setBlock(x, y, z, Block.STONE);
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
    }

    private static int terrainHeight(int x, int z) {
        double broad = valueNoise(x, z, 0.006, TERRAIN_SEED) * 15;
        double detail = valueNoise(x, z, 0.028, TERRAIN_SEED + 1) * 4;
        return BASE_HEIGHT + (int) Math.round(broad + detail);
    }

    private static RegistryKey<Biome> biomeAt(int x, int z) {
        double climate = valueNoise(x, z, 0.012, BIOME_SEED);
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
