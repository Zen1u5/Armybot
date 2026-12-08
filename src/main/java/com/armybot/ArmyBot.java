package com.armybot;

import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.NPC;
import net.citizensnpcs.trait.SkinTrait;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public final class ArmyBot extends JavaPlugin {
    private final Map<UUID, Army> armies = new HashMap<>();
    private final Map<UUID, BukkitTask> tasks = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (Bukkit.getPluginManager().getPlugin("Citizens") == null) {
            getLogger().severe("Citizens is required. Disabling ArmyBot.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        getLogger().info("ArmyBot enabled. Citizens NPC support is ready.");
    }

    @Override
    public void onDisable() {
        for (BukkitTask task : tasks.values()) task.cancel();
        for (Army army : armies.values()) {
            for (NPC npc : army.npcs) {
                if (npc.isSpawned()) npc.despawn();
                CitizensAPI.getNPCRegistry().deregister(npc);
            }
        }
        tasks.clear();
        armies.clear();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Only players can use ArmyBot commands.");
            return true;
        }
        if (!player.hasPermission("armybot.admin")) {
            player.sendMessage(ChatColor.RED + "You don't have permission.");
            return true;
        }
        if (args.length == 0) {
            help(player);
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "create" -> {
                if (args.length < 2) { player.sendMessage(ChatColor.YELLOW + "Usage: /armybot create <name>"); return true; }
                String name = args[1].toLowerCase(Locale.ROOT);
                Army army = new Army(name, player.getUniqueId(), player.getInventory().getContents(),
                        player.getInventory().getArmorContents(), player.getInventory().getItemInOffHand());
                Army old = armies.put(player.getUniqueId(), army);
                if (old != null) removeArmy(old);
                player.sendMessage(ChatColor.GREEN + "Saved army '" + name + "' with your current loadout.");
            }
            case "spawn" -> {
                if (args.length < 3) { player.sendMessage(ChatColor.YELLOW + "Usage: /armybot spawn <name> <amount>"); return true; }
                Army army = getArmy(player, args[1]);
                if (army == null) return true;
                int amount;
                try { amount = Integer.parseInt(args[2]); } catch (NumberFormatException ex) {
                    player.sendMessage(ChatColor.RED + "Amount must be a number."); return true;
                }
                int max = getConfig().getInt("max-army-size", 100);
                if (amount < 1 || amount > max) {
                    player.sendMessage(ChatColor.RED + "Choose an amount from 1 to " + max + ". Change max-army-size in config.yml if needed.");
                    return true;
                }
                spawnArmy(player, army, amount);
            }
            case "formation" -> {
                Army army = getArmy(player, null);
                if (army == null) return true;
                if (args.length < 2) { player.sendMessage(ChatColor.YELLOW + "Use: /armybot formation line|squad|square"); return true; }
                String f = args[1].toLowerCase(Locale.ROOT);
                if (!Set.of("line", "squad", "square").contains(f)) {
                    player.sendMessage(ChatColor.RED + "Formation must be line, squad or square."); return true;
                }
                army.formation = f;
                arrange(player, army);
                player.sendMessage(ChatColor.GREEN + "Formation set to " + f + ".");
            }
            case "follow" -> {
                Army army = getArmy(player, null);
                if (army == null) return true;
                stopTask(player.getUniqueId());
                army.mode = Mode.FOLLOW;
                startFormationTask(player, army);
                player.sendMessage(ChatColor.GREEN + "Your army is following you.");
            }
            case "attack" -> {
                if (args.length < 2) { player.sendMessage(ChatColor.YELLOW + "Usage: /armybot attack <player>"); return true; }
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target == null) { player.sendMessage(ChatColor.RED + "That player isn't online."); return true; }
                Army army = getArmy(player, null);
                if (army == null) return true;
                stopTask(player.getUniqueId());
                army.mode = Mode.ATTACK;
                army.target = target.getUniqueId();
                startCombatTask(player, army);
                player.sendMessage(ChatColor.GREEN + "Army attack mode enabled against " + target.getName() + ".");
            }
            case "protect" -> {
                if (args.length < 2) { player.sendMessage(ChatColor.YELLOW + "Usage: /armybot protect <player>"); return true; }
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target == null) { player.sendMessage(ChatColor.RED + "That player isn't online."); return true; }
                Army army = getArmy(player, null);
                if (army == null) return true;
                stopTask(player.getUniqueId());
                army.mode = Mode.PROTECT;
                army.target = target.getUniqueId();
                startProtectTask(player, army);
                player.sendMessage(ChatColor.GREEN + "Your army is guarding " + target.getName() + ".");
            }
            case "stop" -> {
                Army army = getArmy(player, null);
                if (army == null) return true;
                stopTask(player.getUniqueId());
                army.mode = Mode.IDLE;
                army.target = null;
                player.sendMessage(ChatColor.GREEN + "Army orders stopped.");
            }
            case "dismiss" -> {
                Army army = armies.remove(player.getUniqueId());
                if (army == null) { player.sendMessage(ChatColor.RED + "You don't have an active army."); return true; }
                stopTask(player.getUniqueId());
                removeArmy(army);
                player.sendMessage(ChatColor.GREEN + "Army dismissed.");
            }
            default -> help(player);
        }
        return true;
    }

    private void help(Player p) {
        p.sendMessage(ChatColor.GOLD + "ArmyBot commands:");
        p.sendMessage(ChatColor.YELLOW + "/armybot create <name> " + ChatColor.GRAY + "- save your loadout");
        p.sendMessage(ChatColor.YELLOW + "/armybot spawn <name> <amount> " + ChatColor.GRAY + "- spawn NPC soldiers");
        p.sendMessage(ChatColor.YELLOW + "/armybot formation <line|squad|square>");
        p.sendMessage(ChatColor.YELLOW + "/armybot follow");
        p.sendMessage(ChatColor.YELLOW + "/armybot attack <player>");
        p.sendMessage(ChatColor.YELLOW + "/armybot protect <player>");
        p.sendMessage(ChatColor.YELLOW + "/armybot stop");
        p.sendMessage(ChatColor.YELLOW + "/armybot dismiss");
    }

    private Army getArmy(Player p, String name) {
        Army army = armies.get(p.getUniqueId());
        if (army == null || (name != null && !army.name.equalsIgnoreCase(name))) {
            p.sendMessage(ChatColor.RED + (name == null ? "Create and spawn an army first." : "No active army named '" + name + "'."));
            return null;
        }
        return army;
    }

    private void spawnArmy(Player owner, Army army, int amount) {
        if (!army.npcs.isEmpty()) {
            owner.sendMessage(ChatColor.RED + "Dismiss your current army before spawning another.");
            return;
        }
        String skinName = getConfig().getString("null-skin-player", "CHANGE_ME");
        for (int i = 0; i < amount; i++) {
            String npcName = randomName();
            NPC npc = CitizensAPI.getNPCRegistry().createNPC(EntityType.PLAYER, npcName);
            if (skinName != null && !skinName.equalsIgnoreCase("CHANGE_ME") && !skinName.isBlank()) {
                npc.getOrAddTrait(SkinTrait.class).setSkinName(skinName);
            }
            Location spawn = owner.getLocation().clone().add((i % 5) - 2, 0, (i / 5) - 2);
            if (npc.spawn(spawn)) {
                if (npc.getEntity() instanceof Player npcPlayer) {
                    npcPlayer.getInventory().setContents(cloneItems(army.contents));
                    npcPlayer.getInventory().setArmorContents(cloneItems(army.armor));
                    npcPlayer.getInventory().setItemInOffHand(army.offhand == null ? null : army.offhand.clone());
                    npcPlayer.setCanPickupItems(false);
                    npcPlayer.setSilent(true);
                }
                army.npcs.add(npc);
            } else {
                CitizensAPI.getNPCRegistry().deregister(npc);
            }
        }
        owner.sendMessage(ChatColor.GREEN + "Spawned " + army.npcs.size() + " soldiers. Use /armybot follow.");
    }

    private void startFormationTask(Player owner, Army army) {
        BukkitTask task = Bukkit.getScheduler().runTaskTimer(this, () -> {
            Player commander = Bukkit.getPlayer(owner.getUniqueId());
            if (commander == null || !commander.isOnline()) { stopTask(owner.getUniqueId()); return; }
            arrange(commander, army);
        }, 1L, 10L);
        tasks.put(owner.getUniqueId(), task);
    }

    private void arrange(Player center, Army army) {
        List<NPC> npcs = army.npcs.stream().filter(NPC::isSpawned).toList();
        if (npcs.isEmpty()) return;
        Location base = center.getLocation();
        Vector forward = base.getDirection().setY(0).normalize();
        if (forward.lengthSquared() < 0.001) forward = new Vector(0, 0, 1);
        Vector right = new Vector(-forward.getZ(), 0, forward.getX());
        double spacing = getConfig().getDouble("formation-spacing", 1.8);
        for (int i = 0; i < npcs.size(); i++) {
            int row, col;
            switch (army.formation) {
                case "line" -> { row = 0; col = i - npcs.size() / 2; }
                case "squad" -> { row = i / 4; col = (i % 4) - 1; }
                default -> { int width = (int) Math.ceil(Math.sqrt(npcs.size())); row = i / width; col = (i % width) - width / 2; }
            }
            Location desired = base.clone().subtract(forward.clone().multiply((row + 2) * spacing))
                    .add(right.clone().multiply(col * spacing));
            desired.setY(base.getY());
            NPC npc = npcs.get(i);
            if (npc.getEntity() != null && npc.getEntity().getWorld().equals(base.getWorld())) {
                if (npc.getEntity().getLocation().distanceSquared(desired) > 16) npc.teleport(desired, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN);
            } else npc.teleport(desired, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN);
        }
    }

    private void startProtectTask(Player owner, Army army) {
        BukkitTask task = Bukkit.getScheduler().runTaskTimer(this, () -> {
            Player protectedPlayer = army.target == null ? null : Bukkit.getPlayer(army.target);
            if (protectedPlayer == null || !protectedPlayer.isOnline()) { stopTask(owner.getUniqueId()); return; }
            List<NPC> npcs = army.npcs.stream().filter(NPC::isSpawned).toList();
            int count = npcs.size();
            if (count == 0) return;
            Location center = protectedPlayer.getLocation();
            double radius = Math.max(2.5, Math.sqrt(count) * 0.85);
            for (int i = 0; i < count; i++) {
                double angle = (2 * Math.PI * i) / count;
                Location point = center.clone().add(Math.cos(angle) * radius, 0, Math.sin(angle) * radius);
                if (npcs.get(i).getEntity() != null && npcs.get(i).getEntity().getLocation().distanceSquared(point) > 4) {
                    npcs.get(i).teleport(point, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN);
                }
            }
            defendNearby(protectedPlayer, npcs);
        }, 1L, 5L);
        tasks.put(owner.getUniqueId(), task);
    }

    private void startCombatTask(Player owner, Army army) {
        BukkitTask task = Bukkit.getScheduler().runTaskTimer(this, () -> {
            Player target = army.target == null ? null : Bukkit.getPlayer(army.target);
            if (target == null || !target.isOnline()) { stopTask(owner.getUniqueId()); return; }
            for (NPC npc : army.npcs) {
                if (!npc.isSpawned() || npc.getEntity() == null) continue;
                if (npc.getEntity().getWorld().equals(target.getWorld())) {
                    double distance = npc.getEntity().getLocation().distanceSquared(target.getLocation());
                    if (distance > 4) npc.getNavigator().setTarget(target, true);
                    else if (npc.getEntity() instanceof org.bukkit.entity.LivingEntity living) living.swingMainHand();
                }
            }
        }, 1L, 5L);
        tasks.put(owner.getUniqueId(), task);
    }

    private void defendNearby(Player protectedPlayer, List<NPC> npcs) {
        for (Player nearby : protectedPlayer.getWorld().getPlayers()) {
            if (nearby.equals(protectedPlayer) || nearby.getUniqueId().equals(protectedPlayer.getUniqueId())) continue;
            if (nearby.getLocation().distanceSquared(protectedPlayer.getLocation()) > 36) continue;
            // Guard positioning is automatic; only players who actually damage the protected player
            // are treated as hostile by the damage listener added in a later version.
        }
    }

    private void stopTask(UUID owner) {
        BukkitTask task = tasks.remove(owner);
        if (task != null) task.cancel();
    }

    private void removeArmy(Army army) {
        for (NPC npc : army.npcs) {
            if (npc.isSpawned()) npc.despawn();
            CitizensAPI.getNPCRegistry().deregister(npc);
        }
        army.npcs.clear();
    }

    private ItemStack[] cloneItems(ItemStack[] items) {
        if (items == null) return new ItemStack[0];
        ItemStack[] copy = new ItemStack[items.length];
        for (int i = 0; i < items.length; i++) copy[i] = items[i] == null ? null : items[i].clone();
        return copy;
    }

    private String randomName() {
        String chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_";
        ThreadLocalRandom r = ThreadLocalRandom.current();
        int length = r.nextInt(5, 11);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < length; i++) out.append(chars.charAt(r.nextInt(chars.length())));
        return out.toString();
    }

    private enum Mode { IDLE, FOLLOW, ATTACK, PROTECT }

    private static final class Army {
        final String name;
        final UUID owner;
        final ItemStack[] contents;
        final ItemStack[] armor;
        final ItemStack offhand;
        final List<NPC> npcs = new ArrayList<>();
        String formation = "squad";
        Mode mode = Mode.IDLE;
        UUID target;

        Army(String name, UUID owner, ItemStack[] contents, ItemStack[] armor, ItemStack offhand) {
            this.name = name;
            this.owner = owner;
            this.contents = contents.clone();
            this.armor = armor.clone();
            this.offhand = offhand == null ? null : offhand.clone();
        }
    }
}
