package git.prayoadmii.lightmc;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.CommandSender;
import net.minestom.server.command.builder.Command;
import net.minestom.server.command.builder.arguments.ArgumentType;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.InstanceContainer;

import java.util.Locale;

final class ServerCommands {
    private ServerCommands() {
    }

    static void register(InstanceContainer instance, Pos spawn, boolean spawnEnabled) {
        Command spawnCommand = new Command("spawn");
        spawnCommand.setDefaultExecutor((sender, context) -> {
            if (!spawnEnabled) {
                sender.sendMessage(Component.text("The configured spawn is disabled."));
            } else if (sender instanceof Player player) {
                player.teleport(spawn);
            } else {
                sender.sendMessage(Component.text("Only players can use /spawn."));
            }
        });
        MinecraftServer.getCommandManager().register(spawnCommand);

        Command gameModeCommand = new Command("gamemode", "gm");
        var mode = ArgumentType.Word("mode").from("survival", "creative", "adventure", "spectator");
        gameModeCommand.setDefaultExecutor((sender, context) ->
                sender.sendMessage(Component.text("Usage: /gamemode <survival|creative|adventure|spectator>")));
        gameModeCommand.addSyntax((sender, context) -> {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Only players can use /gamemode."));
                return;
            }
            GameMode gameMode = GameMode.valueOf(context.get(mode).toUpperCase(Locale.ROOT));
            player.setGameMode(gameMode);
            player.sendMessage(Component.text("Your game mode is now " + gameMode.name().toLowerCase(Locale.ROOT) + "."));
        }, mode);
        MinecraftServer.getCommandManager().register(gameModeCommand);
    }
}
