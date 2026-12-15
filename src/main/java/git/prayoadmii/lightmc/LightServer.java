package git.prayoadmii.lightmc;

import net.minestom.server.Auth;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.LightingChunk;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.generator.GenerationUnit;
import net.minestom.server.registry.RegistryKey;
import net.minestom.server.world.biome.Biome;

public final class LightServer {
    private static final int WORLD_FLOOR = 0;
    private static final int BASE_HEIGHT = 64;
    private static final Pos SPAWN = new Pos(16.5, terrainHeight(16, 16) + 1, 16.5);
    private static final double VOID_Y = -16;
    private static final long TERRAIN_SEED = 0x4C69676874536572L;
    private static final long BIOME_SEED = 0x42696F6D654C616EL;
    private static final long TREE_SEED = 0x547265654C616E64L;

    private LightServer() {
    }

    public static void main(String[] args) {
        MinecraftServer server = MinecraftServer.init(new Auth.Offline());
        InstanceContainer instance = MinecraftServer.getInstanceManager().createInstanceContainer();
        instance.setChunkSupplier(LightingChunk::new);

        instance.setGenerator(LightServer::generateTerrain);

        MinecraftServer.getGlobalEventHandler().addListener(AsyncPlayerConfigurationEvent.class, event -> {
            event.setSpawningInstance(instance);
            event.getPlayer().setRespawnPoint(SPAWN);
        });
        MinecraftServer.getGlobalEventHandler().addListener(PlayerSpawnEvent.class, event ->
                event.getPlayer().setGameMode(GameMode.CREATIVE));
        MinecraftServer.getGlobalEventHandler().addListener(PlayerMoveEvent.class, event -> {
            if (event.getNewPosition().y() < VOID_Y) {
                event.setNewPosition(SPAWN);
            }
        });

        server.start("0.0.0.0", 25566);
    }

    private static void generateTerrain(GenerationUnit unit) {
        BlockVec start = unit.absoluteStart();
        BlockVec end = unit.absoluteEnd();
        int firstY = Math.max(WORLD_FLOOR, start.blockY());
        int centerX = start.blockX() + (end.blockX() - start.blockX() - 1) / 2;
        int centerZ = start.blockZ() + (end.blockZ() - start.blockZ() - 1) / 2;
        RegistryKey<Biome> biome = biomeAt(centerX, centerZ);
        Block surface = biome == Biome.DESERT ? Block.SAND : Block.GRASS_BLOCK;
        int soilDepth = biome == Biome.DESERT ? 4 : 3;
        unit.modifier().fillBiome(biome);

        for (int x = start.blockX(); x < end.blockX(); x++) {
            for (int z = start.blockZ(); z < end.blockZ(); z++) {
                int height = terrainHeight(x, z);

                for (int y = firstY; y <= height && y < end.blockY(); y++) {
                    Block block = y == height
                            ? surface
                            : y >= height - soilDepth
                                    ? biome == Biome.DESERT ? Block.SAND : Block.DIRT
                                    : Block.STONE;
                    unit.modifier().setBlock(x, y, z, block);
                }

                if (biome == Biome.FOREST && treeValue(x, z) < 0.018) {
                    placeTree(unit, x, height, z, treeHeight(x, z));
                }
            }
        }
    }

    private static void placeTree(GenerationUnit unit, int x, int groundY, int z, int trunkHeight) {
        unit.fork(setter -> {
            for (int y = 1; y <= trunkHeight; y++) {
                setter.setBlock(x, groundY + y, z, Block.OAK_LOG);
            }

            for (int y = trunkHeight - 2; y <= trunkHeight + 1; y++) {
                int radius = y == trunkHeight + 1 ? 1 : 2;
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        if (dx == 0 && dz == 0 && y <= trunkHeight) {
                            continue;
                        }
                        if (Math.abs(dx) == radius && Math.abs(dz) == radius && radius == 2) {
                            continue;
                        }
                        setter.setBlock(x + dx, groundY + y, z + dz, Block.OAK_LEAVES);
                    }
                }
            }
        });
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

    private static int treeHeight(int x, int z) {
        return 4 + (int) (treeValue(x, z, TREE_SEED + 1) * 3);
    }

    private static double treeValue(int x, int z) {
        return treeValue(x, z, TREE_SEED);
    }

    private static double treeValue(int x, int z, long seed) {
        long hash = mix(seed ^ (long) x * 0x9E3779B97F4A7C15L ^ (long) z * 0xC2B2AE3D27D4EB4FL);
        return (hash >>> 11) * 0x1.0p-53;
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
