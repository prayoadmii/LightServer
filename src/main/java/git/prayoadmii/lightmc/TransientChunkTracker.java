package git.prayoadmii.lightmc;

import net.minestom.server.entity.Player;
import net.minestom.server.event.player.PlayerChunkLoadEvent;
import net.minestom.server.event.player.PlayerChunkUnloadEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.InstanceContainer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class TransientChunkTracker {
    private final InstanceContainer instance;
    private final EditedBlockStore editedBlocks;
    private final Map<Long, Set<UUID>> chunkViewers = new HashMap<>();

    TransientChunkTracker(InstanceContainer instance, EditedBlockStore editedBlocks) {
        this.instance = instance;
        this.editedBlocks = editedBlocks;
    }

    synchronized void onChunkLoad(PlayerChunkLoadEvent event) {
        Player player = event.getPlayer();
        if (player.getInstance() != instance) {
            return;
        }
        long key = chunkKey(event.getChunkX(), event.getChunkZ());
        chunkViewers.computeIfAbsent(key, ignored -> new HashSet<>()).add(player.getUuid());
    }

    synchronized void onChunkUnload(PlayerChunkUnloadEvent event) {
        long key = chunkKey(event.getChunkX(), event.getChunkZ());
        Set<UUID> viewers = chunkViewers.get(key);
        if (viewers == null || !viewers.remove(event.getPlayer().getUuid()) || !viewers.isEmpty()) {
            return;
        }

        chunkViewers.remove(key);
        unloadIfUnviewed(key);
    }

    synchronized void onPlayerDisconnect(PlayerDisconnectEvent event) {
        UUID playerId = event.getPlayer().getUuid();
        List<Long> chunksWithoutViewers = new ArrayList<>();
        for (Map.Entry<Long, Set<UUID>> entry : chunkViewers.entrySet()) {
            Set<UUID> viewers = entry.getValue();
            if (viewers.remove(playerId) && viewers.isEmpty()) {
                chunksWithoutViewers.add(entry.getKey());
            }
        }
        for (long key : chunksWithoutViewers) {
            chunkViewers.remove(key);
            unloadIfUnviewed(key);
        }
    }

    private void unloadIfUnviewed(long key) {
        int chunkX = (int) (key >> 32);
        int chunkZ = (int) key;
        Chunk chunk = instance.getChunk(chunkX, chunkZ);
        if (chunk != null && editedBlocks.saveBeforeUnload(chunk)) {
            instance.unloadChunk(chunk);
        }
    }

    private static long chunkKey(int chunkX, int chunkZ) {
        return (long) chunkX << 32 | chunkZ & 0xFFFFFFFFL;
    }
}
