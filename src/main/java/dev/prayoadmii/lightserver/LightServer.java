package dev.prayoadmii.lightserver;

import net.minestom.server.Auth;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;

public final class LightServer {
    private static final Pos SPAWN = new Pos(16.5, 1, 16.5);

    private LightServer() {
    }

    public static void main(String[] args) {
        MinecraftServer server = MinecraftServer.init(new Auth.Offline());
        InstanceContainer instance = MinecraftServer.getInstanceManager().createInstanceContainer();

        instance.setGenerator(unit -> {
            BlockVec start = unit.absoluteStart();
            BlockVec end = unit.absoluteEnd();
            if (start.blockY() <= 0 && end.blockY() > 0) {
                int minX = Math.max(0, start.blockX());
                int maxX = Math.min(32, end.blockX());
                int minZ = Math.max(0, start.blockZ());
                int maxZ = Math.min(32, end.blockZ());

                for (int x = minX; x < maxX; x++) {
                    for (int z = minZ; z < maxZ; z++) {
                        unit.modifier().setBlock(x, 0, z, Block.STONE);
                    }
                }
            }
        });

        MinecraftServer.getGlobalEventHandler().addListener(AsyncPlayerConfigurationEvent.class, event -> {
            event.setSpawningInstance(instance);
            event.getPlayer().setRespawnPoint(SPAWN);
        });
        MinecraftServer.getGlobalEventHandler().addListener(PlayerSpawnEvent.class, event ->
                event.getPlayer().setGameMode(GameMode.ADVENTURE));

        server.start("127.0.0.1", 25565);
        System.out.println("LightServer is listening on 127.0.0.1:25565");
    }
}
