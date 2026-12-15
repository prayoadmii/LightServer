package git.prayoadmii.lightmc;

import net.kyori.adventure.nbt.BinaryTag;
import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.IntBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.generator.GenerationUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class SpongeSchematic {
    private static final Logger LOGGER = LoggerFactory.getLogger(SpongeSchematic.class);
    private static final long MAX_BLOCKS = 1_000_000;

    private final int originX;
    private final int originY;
    private final int originZ;
    private final int width;
    private final int length;
    private final int minChunkX;
    private final int maxChunkX;
    private final int minChunkZ;
    private final int maxChunkZ;
    private final int[] highestBlockByColumn;
    private final Map<Long, List<SchematicBlock>> blocksByChunk;

    private SpongeSchematic(int originX, int originY, int originZ, int width, int length,
                            int[] highestBlockByColumn, Map<Long, List<SchematicBlock>> blocksByChunk) {
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.width = width;
        this.length = length;
        this.minChunkX = Math.floorDiv(originX, 16);
        this.maxChunkX = Math.floorDiv(originX + (width - 1), 16);
        this.minChunkZ = Math.floorDiv(originZ, 16);
        this.maxChunkZ = Math.floorDiv(originZ + (length - 1), 16);
        this.highestBlockByColumn = highestBlockByColumn;
        this.blocksByChunk = blocksByChunk;
    }

    static SpongeSchematic load(Path path, int anchorX, int anchorY, int anchorZ) throws IOException {
        CompoundBinaryTag root = BinaryTagIO.reader(64L * 1024 * 1024)
                .read(path, BinaryTagIO.Compression.GZIP);
        CompoundBinaryTag schematic = root.getCompound("Schematic", null);
        if (schematic == null || schematic.getInt("Version", -1) != 3) {
            throw new IOException("Expected a Sponge Schematic v3 file: " + path);
        }

        int width = Short.toUnsignedInt(schematic.getShort("Width"));
        int height = Short.toUnsignedInt(schematic.getShort("Height"));
        int length = Short.toUnsignedInt(schematic.getShort("Length"));
        long volume = (long) width * height * length;
        if (width == 0 || height == 0 || length == 0 || volume > MAX_BLOCKS) {
            throw new IOException("Schematic dimensions are invalid or exceed " + MAX_BLOCKS + " blocks: " + path);
        }

        int[] offset = schematic.getIntArray("Offset", new int[]{0, 0, 0});
        if (offset.length != 3) {
            throw new IOException("Schematic Offset must contain three integers: " + path);
        }
        int originX;
        int originY;
        int originZ;
        try {
            originX = Math.addExact(anchorX, offset[0]);
            originY = Math.addExact(anchorY, offset[1]);
            originZ = Math.addExact(anchorZ, offset[2]);
        } catch (ArithmeticException exception) {
            throw new IOException("Schematic origin is outside the supported coordinate range: " + path, exception);
        }

        CompoundBinaryTag blockContainer = schematic.getCompound("Blocks", null);
        if (blockContainer == null) {
            throw new IOException("Schematic is missing its Blocks compound: " + path);
        }
        Block[] palette = parsePalette(blockContainer.getCompound("Palette", null), path);
        byte[] encodedBlockData = blockContainer.getByteArray("Data", null);
        if (encodedBlockData == null) {
            throw new IOException("Schematic is missing its block Data: " + path);
        }
        Map<Integer, CompoundBinaryTag> blockEntityData = parseBlockEntities(
                blockContainer.getList("BlockEntities"), width, height, length, originX, originY, originZ, path);

        int[] highestBlockByColumn = new int[width * length];
        Arrays.fill(highestBlockByColumn, -1);
        Map<Long, List<SchematicBlock>> mutableBlocksByChunk = new HashMap<>();
        int[] cursor = {0};
        for (int index = 0; index < volume; index++) {
            int paletteIndex = readVarInt(encodedBlockData, cursor, path);
            if (paletteIndex < 0 || paletteIndex >= palette.length || palette[paletteIndex] == null) {
                throw new IOException("Schematic block references missing palette index " + paletteIndex + ": " + path);
            }

            int x = index % width;
            int z = index / width % length;
            int y = index / (width * length);
            int worldX;
            int worldY;
            int worldZ;
            try {
                worldX = Math.addExact(originX, x);
                worldY = Math.addExact(originY, y);
                worldZ = Math.addExact(originZ, z);
            } catch (ArithmeticException exception) {
                throw new IOException("Schematic block is outside the supported coordinate range: " + path, exception);
            }

            Block block = palette[paletteIndex];
            CompoundBinaryTag blockEntityNbt = blockEntityData.get(index);
            if (blockEntityNbt != null) {
                block = block.withNbt(blockEntityNbt);
            }
            if (!block.air()) {
                int columnIndex = x * length + z;
                highestBlockByColumn[columnIndex] = Math.max(highestBlockByColumn[columnIndex], y);
            }

            long chunkKey = chunkKey(Math.floorDiv(worldX, 16), Math.floorDiv(worldZ, 16));
            mutableBlocksByChunk.computeIfAbsent(chunkKey, ignored -> new ArrayList<>())
                    .add(new SchematicBlock(worldX, worldY, worldZ, block));
        }
        if (cursor[0] != encodedBlockData.length) {
            throw new IOException("Schematic block Data contains trailing bytes: " + path);
        }

        if (!schematic.getList("Entities").isEmpty()) {
            LOGGER.warn("Schematic entities are not pasted; blocks and block entities will be loaded from {}", path);
        }
        Map<Long, List<SchematicBlock>> blocksByChunk = new HashMap<>(mutableBlocksByChunk.size());
        mutableBlocksByChunk.forEach((key, blocks) -> blocksByChunk.put(key, List.copyOf(blocks)));
        return new SpongeSchematic(originX, originY, originZ, width, length,
                highestBlockByColumn, Map.copyOf(blocksByChunk));
    }

    void apply(GenerationUnit unit) {
        BlockVec start = unit.absoluteStart();
        BlockVec end = unit.absoluteEnd();
        int minChunkX = Math.floorDiv(start.blockX(), 16);
        int maxChunkX = Math.floorDiv(end.blockX() - 1, 16);
        int minChunkZ = Math.floorDiv(start.blockZ(), 16);
        int maxChunkZ = Math.floorDiv(end.blockZ() - 1, 16);
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                List<SchematicBlock> blocks = blocksByChunk.get(chunkKey(chunkX, chunkZ));
                if (blocks == null) {
                    continue;
                }
                for (SchematicBlock block : blocks) {
                    if (block.x() >= start.blockX() && block.x() < end.blockX()
                            && block.y() >= start.blockY() && block.y() < end.blockY()
                            && block.z() >= start.blockZ() && block.z() < end.blockZ()) {
                        unit.modifier().setBlock(block.x(), block.y(), block.z(), block.block());
                    }
                }
            }
        }
    }

    Integer highestBlockAt(int worldX, int worldZ) {
        int localX = worldX - originX;
        int localZ = worldZ - originZ;
        if (localX < 0 || localX >= width || localZ < 0 || localZ >= length) {
            return null;
        }
        int height = highestBlockByColumn[localX * length + localZ];
        return height < 0 ? null : originY + height;
    }

    boolean protectsBlock(int worldX, int worldZ) {
        int chunkX = Math.floorDiv(worldX, 16);
        int chunkZ = Math.floorDiv(worldZ, 16);
        return chunkX >= minChunkX && chunkX <= maxChunkX
                && chunkZ >= minChunkZ && chunkZ <= maxChunkZ;
    }

    private static Block[] parsePalette(CompoundBinaryTag paletteTag, Path path) throws IOException {
        if (paletteTag == null || paletteTag.isEmpty()) {
            throw new IOException("Schematic block palette is missing or empty: " + path);
        }
        Map<Integer, Block> blocksById = new HashMap<>();
        int maxId = -1;
        for (String state : paletteTag.keySet()) {
            BinaryTag idTag = paletteTag.get(state);
            if (!(idTag instanceof IntBinaryTag intTag) || intTag.value() < 0 || intTag.value() >= MAX_BLOCKS) {
                throw new IOException("Invalid palette id for block state " + state + ": " + path);
            }
            Block block = Block.fromState(state);
            if (block == null) {
                throw new IOException("Block state is not supported by this server: " + state);
            }
            if (blocksById.putIfAbsent(intTag.value(), block) != null) {
                throw new IOException("Duplicate schematic palette id " + intTag.value() + ": " + path);
            }
            maxId = Math.max(maxId, intTag.value());
        }
        Block[] palette = new Block[maxId + 1];
        blocksById.forEach((id, block) -> palette[id] = block);
        return palette;
    }

    private static Map<Integer, CompoundBinaryTag> parseBlockEntities(
            ListBinaryTag blockEntities, int width, int height, int length,
            int originX, int originY, int originZ, Path path
    ) throws IOException {
        Map<Integer, CompoundBinaryTag> result = new HashMap<>();
        for (BinaryTag tag : blockEntities) {
            if (!(tag instanceof CompoundBinaryTag blockEntity)) {
                throw new IOException("Schematic BlockEntities contains a non-compound entry: " + path);
            }
            int[] position = blockEntity.getIntArray("Pos", null);
            if (position == null || position.length != 3
                    || position[0] < 0 || position[0] >= width
                    || position[1] < 0 || position[1] >= height
                    || position[2] < 0 || position[2] >= length) {
                throw new IOException("Schematic block entity has an invalid Pos: " + path);
            }
            String id = blockEntity.getString("Id");
            if (id.isBlank()) {
                throw new IOException("Schematic block entity is missing Id: " + path);
            }
            CompoundBinaryTag nbt = blockEntity.getCompound("Data", CompoundBinaryTag.empty())
                    .putString("id", id)
                    .putInt("x", originX + position[0])
                    .putInt("y", originY + position[1])
                    .putInt("z", originZ + position[2]);
            int index = position[0] + position[2] * width + position[1] * width * length;
            if (result.putIfAbsent(index, nbt) != null) {
                throw new IOException("Duplicate schematic block entity position: " + path);
            }
        }
        return result;
    }

    private static int readVarInt(byte[] bytes, int[] cursor, Path path) throws IOException {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            if (cursor[0] >= bytes.length) {
                throw new IOException("Schematic block Data ended unexpectedly: " + path);
            }
            int next = Byte.toUnsignedInt(bytes[cursor[0]++]);
            value |= (next & 0x7F) << shift;
            if ((next & 0x80) == 0) {
                if (value < 0) {
                    throw new IOException("Schematic contains an invalid block palette id: " + path);
                }
                return value;
            }
        }
        throw new IOException("Schematic contains an oversized block palette id: " + path);
    }

    private static long chunkKey(int chunkX, int chunkZ) {
        return (long) chunkX << 32 | chunkZ & 0xFFFFFFFFL;
    }

    private record SchematicBlock(int x, int y, int z, Block block) {
    }
}
