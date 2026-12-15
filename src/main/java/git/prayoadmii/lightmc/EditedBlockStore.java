package git.prayoadmii.lightmc;

import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.event.trait.BlockEvent;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.generator.GenerationUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

final class EditedBlockStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(EditedBlockStore.class);

    private final InstanceContainer instance;
    private final Path directory;
    private final Map<Long, Set<BlockVec>> dirtyBlocks = new HashMap<>();
    private final Set<Long> scheduledSaves = new HashSet<>();

    EditedBlockStore(InstanceContainer instance, Path worldDirectory) {
        this.instance = instance;
        this.directory = worldDirectory.resolve("modified-chunks");
    }

    void markChanged(BlockEvent event) {
        if (event.getInstance() != instance) {
            return;
        }
        BlockVec position = event.getBlockPosition();
        int chunkX = Math.floorDiv(position.blockX(), 16);
        int chunkZ = Math.floorDiv(position.blockZ(), 16);
        long key = chunkKey(chunkX, chunkZ);
        synchronized (this) {
            dirtyBlocks.computeIfAbsent(key, ignored -> new HashSet<>()).add(position);
            if (scheduledSaves.add(key)) {
                instance.scheduleNextTick(ignored -> saveScheduledChunk(chunkX, chunkZ));
            }
        }
    }

    synchronized boolean saveBeforeUnload(Chunk chunk) {
        return saveDirtyBlocks(chunk.getChunkX(), chunk.getChunkZ(), chunk);
    }

    void apply(GenerationUnit unit) {
        int minChunkX = Math.floorDiv(unit.absoluteStart().blockX(), 16);
        int maxChunkX = Math.floorDiv(unit.absoluteEnd().blockX() - 1, 16);
        int minChunkZ = Math.floorDiv(unit.absoluteStart().blockZ(), 16);
        int maxChunkZ = Math.floorDiv(unit.absoluteEnd().blockZ() - 1, 16);

        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                applyChunk(unit, chunkX, chunkZ);
            }
        }
    }

    private void applyChunk(GenerationUnit unit, int chunkX, int chunkZ) {
        Path path = filePath(chunkX, chunkZ);
        if (Files.notExists(path)) {
            return;
        }
        try {
            CompoundBinaryTag chunkData = read(path);
            if (chunkData.getInt("ChunkX", Integer.MIN_VALUE) != chunkX
                    || chunkData.getInt("ChunkZ", Integer.MIN_VALUE) != chunkZ) {
                throw new IOException("Edited chunk coordinates do not match file name: " + path);
            }
            CompoundBinaryTag edits = chunkData.getCompound("Edits", null);
            if (edits == null) {
                throw new IOException("Edited chunk file is missing its Edits compound: " + path);
            }

            for (Map.Entry<String, ? extends net.kyori.adventure.nbt.BinaryTag> entry : edits) {
                if (!(entry.getValue() instanceof CompoundBinaryTag edit)) {
                    throw new IOException("Invalid edit entry in " + path + ": " + entry.getKey());
                }
                int localX = edit.getInt("x", -1);
                int y = edit.getInt("y", Integer.MIN_VALUE);
                int localZ = edit.getInt("z", -1);
                if (localX < 0 || localX >= 16 || localZ < 0 || localZ >= 16) {
                    throw new IOException("Invalid local block coordinates in " + path + ": " + entry.getKey());
                }
                int x = Math.addExact(Math.multiplyExact(chunkX, 16), localX);
                int z = Math.addExact(Math.multiplyExact(chunkZ, 16), localZ);
                if (x < unit.absoluteStart().blockX() || x >= unit.absoluteEnd().blockX()
                        || y < unit.absoluteStart().blockY() || y >= unit.absoluteEnd().blockY()
                        || z < unit.absoluteStart().blockZ() || z >= unit.absoluteEnd().blockZ()) {
                    continue;
                }
                String state = edit.getString("state");
                Block block = Block.fromState(state);
                if (block == null) {
                    throw new IOException("Saved block state is not supported by this server: " + state);
                }
                CompoundBinaryTag nbt = edit.getCompound("nbt", null);
                if (nbt != null) {
                    block = block.withNbt(nbt);
                }
                unit.modifier().setBlock(x, y, z, block);
            }
        } catch (IOException | ArithmeticException exception) {
            throw new UncheckedIOException(new IOException("Could not load edited chunk from " + path, exception));
        }
    }

    private synchronized void saveScheduledChunk(int chunkX, int chunkZ) {
        long key = chunkKey(chunkX, chunkZ);
        scheduledSaves.remove(key);
        Chunk chunk = instance.getChunk(chunkX, chunkZ);
        if (chunk != null) {
            saveDirtyBlocks(chunkX, chunkZ, chunk);
        }
    }

    private boolean saveDirtyBlocks(int chunkX, int chunkZ, Chunk chunk) {
        long key = chunkKey(chunkX, chunkZ);
        Set<BlockVec> changes = dirtyBlocks.get(key);
        if (changes == null || changes.isEmpty()) {
            return true;
        }

        Path path = filePath(chunkX, chunkZ);
        try {
            Map<String, CompoundBinaryTag> edits = readEdits(path, chunkX, chunkZ);
            for (BlockVec position : changes) {
                Block block = chunk.getBlock(position, Block.Getter.Condition.NONE);
                int localX = Math.floorMod(position.blockX(), 16);
                int localZ = Math.floorMod(position.blockZ(), 16);
                String keyForEdit = editKey(localX, position.blockY(), localZ);
                CompoundBinaryTag.Builder edit = CompoundBinaryTag.builder()
                        .putInt("x", localX)
                        .putInt("y", position.blockY())
                        .putInt("z", localZ)
                        .putString("state", block.state());
                if (block.nbt() != null) {
                    edit.put("nbt", block.nbt());
                }
                edits.put(keyForEdit, edit.build());
            }

            writeEdits(path, chunkX, chunkZ, edits);
            dirtyBlocks.remove(key);
            LOGGER.info("Saved {} edited blocks for chunk {}, {}", changes.size(), chunkX, chunkZ);
            return true;
        } catch (IOException exception) {
            LOGGER.error("Could not save edited chunk {}, {}; keeping it loaded to avoid data loss",
                    chunkX, chunkZ, exception);
            return false;
        }
    }

    private Map<String, CompoundBinaryTag> readEdits(Path path, int chunkX, int chunkZ) throws IOException {
        Map<String, CompoundBinaryTag> edits = new HashMap<>();
        if (Files.notExists(path)) {
            return edits;
        }
        CompoundBinaryTag chunkData = read(path);
        if (chunkData.getInt("ChunkX", Integer.MIN_VALUE) != chunkX
                || chunkData.getInt("ChunkZ", Integer.MIN_VALUE) != chunkZ) {
            throw new IOException("Edited chunk coordinates do not match file name: " + path);
        }
        CompoundBinaryTag savedEdits = chunkData.getCompound("Edits", null);
        if (savedEdits == null) {
            throw new IOException("Edited chunk file is missing its Edits compound: " + path);
        }
        for (Map.Entry<String, ? extends net.kyori.adventure.nbt.BinaryTag> entry : savedEdits) {
            if (!(entry.getValue() instanceof CompoundBinaryTag edit)) {
                throw new IOException("Invalid edit entry in " + path + ": " + entry.getKey());
            }
            edits.put(entry.getKey(), edit);
        }
        return edits;
    }

    private static CompoundBinaryTag read(Path path) throws IOException {
        return BinaryTagIO.reader(32L * 1024 * 1024).read(path, BinaryTagIO.Compression.GZIP);
    }

    private void writeEdits(Path path, int chunkX, int chunkZ, Map<String, CompoundBinaryTag> edits)
            throws IOException {
        Files.createDirectories(directory);
        CompoundBinaryTag.Builder editData = CompoundBinaryTag.builder();
        edits.forEach(editData::put);
        CompoundBinaryTag chunkData = CompoundBinaryTag.builder()
                .putInt("ChunkX", chunkX)
                .putInt("ChunkZ", chunkZ)
                .put("Edits", editData.build())
                .build();

        Path temporaryPath = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            BinaryTagIO.writer().write(chunkData, temporaryPath, BinaryTagIO.Compression.GZIP);
            try {
                Files.move(temporaryPath, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporaryPath, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException exception) {
            Files.deleteIfExists(temporaryPath);
            throw exception;
        }
    }

    private Path filePath(int chunkX, int chunkZ) {
        return directory.resolve(chunkX + "_" + chunkZ + ".nbt");
    }

    private static String editKey(int x, int y, int z) {
        return x + "," + y + "," + z;
    }

    private static long chunkKey(int chunkX, int chunkZ) {
        return (long) chunkX << 32 | chunkZ & 0xFFFFFFFFL;
    }
}
