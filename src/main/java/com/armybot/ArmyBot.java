
package com.armybot;

import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.NPC;
import net.citizensnpcs.trait.SkinTrait;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public final class ArmyBot extends JavaPlugin implements Listener, TabCompleter {

    private final Map<UUID, Army> armies = new HashMap<>();
    private final Map<UUID, BukkitTask> tasks = new HashMap<>();
    private final Map<UUID, Long> nextAttack = new HashMap<>();
    private final Map<UUID, Long> shieldCooldown = new HashMap<>();

    private long ticks = 0;
    private final Map<UUID, Long> lastDamageAt = new HashMap<>();
    private BukkitTask regenerationTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        if (Bukkit.getPluginManager().getPlugin("Citizens") == null) {
            getLogger().severe("Citizens is required!");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        Bukkit.getPluginManager().registerEvents(this, this);

        regenerationTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            long now = System.currentTimeMillis();
            for (Army army : armies.values()) {
                for (NPC npc : army.npcs) {
                    if (!npc.isSpawned() || !(npc.getEntity() instanceof Player soldier)) continue;
                    if (army.gameMode != GameMode.SURVIVAL && army.gameMode != GameMode.ADVENTURE) continue;
                    if (now - lastDamageAt.getOrDefault(soldier.getUniqueId(), 0L) < 5000L) continue;
                    if (soldier.getHealth() < 20.0) soldier.setHealth(Math.min(20.0, soldier.getHealth() + 1.0));
                }
            }
        }, 80L, 80L);

        Objects.requireNonNull(getCommand("armybot")).setTabCompleter(this);

        getLogger().info("ArmyBot enabled!");
    }

    @Override
    public void onDisable() {
        for (BukkitTask task : tasks.values()) {
            task.cancel();
        }
        if (regenerationTask != null) regenerationTask.cancel();

        for (Army army : armies.values()) {
            removeArmy(army);
        }

        tasks.clear();
        armies.clear();
    }

    @Override
    public boolean onCommand(
            CommandSender sender,
            Command command,
            String label,
            String[] args
    ) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Players only.");
            return true;
        }

        if (!player.hasPermission("armybot.admin")) {
            player.sendMessage(ChatColor.RED + "No permission.");
            return true;
        }

        if (args.length == 0) {
            help(player);
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {

            case "create" -> {
                if (args.length < 2) {
                    player.sendMessage(ChatColor.YELLOW +
                            "/armybot create <name>");
                    return true;
                }

                String name = args[1];

                Army old = armies.remove(player.getUniqueId());

                if (old != null) {
                    stopTask(player.getUniqueId());
                    removeArmy(old);
                }

                Army army = new Army(
                        name,
                        player.getUniqueId(),
                        player.getInventory().getContents(),
                        player.getInventory().getArmorContents(),
                        player.getInventory().getItemInOffHand()
                );

                armies.put(player.getUniqueId(), army);

                player.sendMessage(ChatColor.GREEN +
                        "Created army: " + name);
            }

            case "spawn" -> {
                if (args.length < 3) {
                    player.sendMessage(ChatColor.YELLOW +
                            "/armybot spawn <name> <amount>");
                    return true;
                }

                Army army = getArmy(player, args[1]);
                if (army == null) return true;

                int amount;

                try {
                    amount = Integer.parseInt(args[2]);
                } catch (NumberFormatException e) {
                    player.sendMessage(ChatColor.RED +
                            "Invalid amount.");
                    return true;
                }

                int max = getConfig().getInt("max-army-size", 100);

                if (amount < 1 || amount > max) {
                    player.sendMessage(ChatColor.RED +
                            "Maximum army size: " + max);
                    return true;
                }

                spawnArmy(player, army, amount);
            }

            case "formation" -> {
                Army army = getArmy(player, null);
                if (army == null) return true;

                if (args.length < 2) {
                    player.sendMessage(ChatColor.YELLOW +
                            "/armybot formation <line|squad|square>");
                    return true;
                }

                String formation = args[1].toLowerCase(Locale.ROOT);

                if (!Set.of("line", "squad", "square").contains(formation)) {
                    player.sendMessage(ChatColor.RED +
                            "Invalid formation.");
                    return true;
                }

                army.formation = formation;
                if (spawned(army).isEmpty()) {
                    player.sendMessage(ChatColor.YELLOW +
                            "Formation set to " + formation + ". Spawn your soldiers, then use /armybot follow.");
                } else {
                    stopTask(player.getUniqueId());
                    army.mode = Mode.FOLLOW;
                    army.target = player.getUniqueId();
                    startTask(player, army);
                    player.sendMessage(ChatColor.GREEN +
                            "Formation changed to " + formation + " and applied immediately.");
                }
            }

            case "follow" -> {
                Army army = getArmy(player, null);
                if (army == null) return true;

                stopTask(player.getUniqueId());

                army.mode = Mode.FOLLOW;
                army.target = player.getUniqueId();

                startTask(player, army);

                player.sendMessage(ChatColor.GREEN +
                        "Your army is following you.");
            }

            case "attack" -> {
                if (args.length < 2) {
                    player.sendMessage(ChatColor.YELLOW +
                            "/armybot attack <player>");
                    return true;
                }

                Player target = Bukkit.getPlayerExact(args[1]);

                if (target == null) {
                    player.sendMessage(ChatColor.RED +
                            "Player not found.");
                    return true;
                }

                Army army = getArmy(player, null);
                if (army == null) return true;

                stopTask(player.getUniqueId());

                army.mode = Mode.ATTACK;
                army.target = target.getUniqueId();

                startTask(player, army);

                player.sendMessage(ChatColor.GREEN +
                        "Your army is attacking " + target.getName());
            }

            case "protect" -> {
                if (args.length < 2) {
                    player.sendMessage(ChatColor.YELLOW +
                            "/armybot protect <player>");
                    return true;
                }

                Player target = Bukkit.getPlayerExact(args[1]);

                if (target == null) {
                    player.sendMessage(ChatColor.RED +
                            "Player not found.");
                    return true;
                }

                Army army = getArmy(player, null);
                if (army == null) return true;

                stopTask(player.getUniqueId());

                army.mode = Mode.PROTECT;
                army.target = target.getUniqueId();
                army.threat = null;

                startTask(player, army);

                player.sendMessage(ChatColor.GREEN +
                        "Your army is protecting " + target.getName());
            }

            case "guard" -> {
                Army army = getArmy(player, null);
                if (army == null) return true;

                double radius = 6.0;

                if (args.length >= 2) {
                    try {
                        radius = Double.parseDouble(args[1]);
                    } catch (NumberFormatException e) {
                        player.sendMessage(ChatColor.RED +
                                "Invalid radius.");
                        return true;
                    }
                }

                army.guardRadius = Math.max(4.0, Math.min(radius, 30.0));
                army.mode = Mode.GUARD;
                army.target = player.getUniqueId();

                stopTask(player.getUniqueId());
                startTask(player, army);

                player.sendMessage(ChatColor.GREEN +
                        "Guard patrol activated. Radius: " +
                        army.guardRadius);
            }

            case "gamemode" -> {
                if (args.length < 3) {
                    player.sendMessage(ChatColor.YELLOW +
                            "/armybot gamemode <army> <survival|creative|adventure|spectator>");
                    return true;
                }

                Army army = getArmy(player, args[1]);
                if (army == null) return true;

                GameMode mode;

                try {
                    mode = GameMode.valueOf(
                            args[2].toUpperCase(Locale.ROOT)
                    );
                } catch (IllegalArgumentException e) {
                    player.sendMessage(ChatColor.RED +
                            "Invalid gamemode.");
                    return true;
                }

                army.gameMode = mode;
                int changed = 0;

                for (NPC npc : army.npcs) {
                    if (npc.isSpawned() && npc.getEntity() instanceof Player soldier) {
                        applyGameMode(soldier, mode);
                        changed++;
                    }
                }

                player.sendMessage(ChatColor.GREEN +
                        "Changed " + changed + " soldiers to " +
                        mode.name().toLowerCase(Locale.ROOT));
            }

            case "stop" -> {
                Army army = getArmy(player, null);
                if (army == null) return true;

                stopTask(player.getUniqueId());

                army.mode = Mode.IDLE;
                army.target = null;
                army.threat = null;

                for (NPC npc : army.npcs) {
                    if (npc.isSpawned()) {
                        npc.getNavigator().cancelNavigation();
                    }
                }

                player.sendMessage(ChatColor.GREEN +
                        "Army orders stopped.");
            }

            case "dismiss" -> {
                Army army = armies.remove(player.getUniqueId());

                if (army == null) {
                    player.sendMessage(ChatColor.RED +
                            "No active army.");
                    return true;
                }

                stopTask(player.getUniqueId());
                removeArmy(army);

                player.sendMessage(ChatColor.GREEN +
                        "Army dismissed.");
            }

            default -> help(player);
        }

        return true;
    }

    private void spawnArmy(Player owner, Army army, int amount) {

        if (!army.npcs.isEmpty()) {
            owner.sendMessage(ChatColor.RED +
                    "Dismiss your current army first.");
            return;
        }

        String skin = getConfig().getString(
                "null-skin-player", "CHANGE_ME"
        );

        for (int i = 0; i < amount; i++) {

            NPC npc = CitizensAPI.getNPCRegistry().createNPC(
                    EntityType.PLAYER,
                    randomName()
            );

            if (skin != null &&
                    !skin.isBlank() &&
                    !skin.equalsIgnoreCase("CHANGE_ME")) {
                SkinTrait skinTrait = npc.getOrAddTrait(SkinTrait.class);
                skinTrait.setFetchDefaultSkin(true);
                skinTrait.setShouldUpdateSkins(true);
                skinTrait.setSkinName(skin, true);
            }
            npc.data().setPersistent(NPC.Metadata.REMOVE_FROM_TABLIST, false);

            Location spawn = owner.getLocation().clone().add(
                    ((i % 5) - 2) * 2.5,
                    0,
                    ((i / 5) - 2) * 2.5
            );

            if (npc.spawn(spawn)) {

                if (npc.getEntity() instanceof Player soldier) {

                    soldier.getInventory().setContents(
                            cloneItems(army.contents)
                    );

                    soldier.getInventory().setArmorContents(
                            cloneItems(army.armor)
                    );

                    soldier.getInventory().setItemInOffHand(
                            army.offhand == null ? null : army.offhand.clone()
                    );

                    soldier.setCanPickupItems(true);
                    soldier.setSilent(false);
                    applyGameMode(soldier, army.gameMode);
                    ensureShield(soldier);
                }

                army.npcs.add(npc);

            } else {
                CitizensAPI.getNPCRegistry().deregister(npc);
            }
        }

        owner.sendMessage(ChatColor.GREEN +
                "Spawned " + army.npcs.size() +
                " soldiers. Use /armybot follow.");
    }

    private void applyGameMode(Player soldier, GameMode mode) {
        soldier.setGameMode(mode);
        boolean observer = mode == GameMode.SPECTATOR;
        boolean protectedMode = mode == GameMode.CREATIVE || observer;
        soldier.setInvulnerable(protectedMode);
        soldier.setCollidable(!observer);
        if (observer) {
            soldier.setSprinting(false);
            soldier.setGliding(false);
        }
    }

    private void ensureShield(Player soldier) {

        if (soldier.getInventory().getItemInOffHand().getType()
                == Material.SHIELD) {
            return;
        }

        for (int i = 0; i < soldier.getInventory().getSize(); i++) {

            ItemStack item = soldier.getInventory().getItem(i);

            if (item != null && item.getType() == Material.SHIELD) {

                ItemStack old = soldier.getInventory().getItemInOffHand();

                soldier.getInventory().setItemInOffHand(item);
                soldier.getInventory().setItem(i, old);

                return;
            }
        }
    }

    private void startTask(Player owner, Army army) {

        BukkitTask task = Bukkit.getScheduler().runTaskTimer(
                this,
                () -> {

                    if (!owner.isOnline()) {
                        stopTask(owner.getUniqueId());
                        return;
                    }

                    ticks += 5;

                    switch (army.mode) {

                        case FOLLOW -> followArmy(owner, army);

                        case ATTACK -> {
                            Player target = getTarget(army);
                            if (target == null) {
                                stopTask(owner.getUniqueId());
                                return;
                            }

                            for (NPC npc : army.npcs) {
                                fight(npc, target);
                            }
                        }

                        case PROTECT -> protectArmy(army);

                        case GUARD -> guardArmy(owner, army);
                    }

                },
                1L,
                5L
        );

        tasks.put(owner.getUniqueId(), task);
    }

    // FOLLOW: soldiers navigate behind their commander.
    private void followArmy(Player commander, Army army) {

        List<NPC> npcs = spawned(army);

        Vector forward = commander.getLocation()
                .getDirection().setY(0).normalize();

        if (forward.lengthSquared() < 0.001) {
            forward = new Vector(0, 0, 1);
        }

        Vector right = new Vector(-forward.getZ(), 0, forward.getX());

        // 1.1 blocks between NPC centres leaves roughly half a block of visible gap.
        // Combat uses the ATTACK task and deliberately skips formation separation.
        double spacing = 1.1;
        int columns = switch (army.formation) {
            case "line" -> Math.max(1, npcs.size());
            case "square" -> Math.max(1, (int) Math.ceil(Math.sqrt(npcs.size())));
            default -> Math.min(4, Math.max(1, npcs.size())); // squad
        };

        for (int i = 0; i < npcs.size(); i++) {
            int row;
            double col;
            if ("line".equals(army.formation)) {
                row = 0;
                col = i - (npcs.size() - 1) / 2.0;
            } else {
                row = i / columns;
                col = (i % columns) - (columns - 1) / 2.0;
            }

            Location desired = commander.getLocation().clone()
                    .subtract(forward.clone().multiply((row + 2) * spacing))
                    .add(right.clone().multiply(col * spacing));

            navigate(npcs.get(i), separatedDestination(npcs.get(i), desired, npcs), 1.6);
        }
    }

    // GUARD: soldiers patrol around the commander.
    private void guardArmy(Player commander, Army army) {

        List<NPC> npcs = spawned(army);

        if (npcs.isEmpty()) return;

        for (int i = 0; i < npcs.size(); i++) {

            double angle = (2 * Math.PI * i / npcs.size())
                    + (ticks * 0.002);
            double ringRadius = Math.max(army.guardRadius,
                    npcs.size() * 2.6 / (2 * Math.PI));

            Location point = commander.getLocation().clone().add(
                    Math.cos(angle) * ringRadius,
                    0,
                    Math.sin(angle) * ringRadius
            );

            navigate(npcs.get(i), separatedDestination(npcs.get(i), point, npcs), 1.4);
        }
    }

    // PROTECT: maintain a defensive ring and attack attackers.
    private void protectArmy(Army army) {

        Player protectedPlayer = getTarget(army);

        if (protectedPlayer == null) return;

        List<NPC> npcs = spawned(army);

        if (npcs.isEmpty()) return;

        Player threat = null;

        if (army.threat != null &&
                System.currentTimeMillis() < army.threatUntil) {
            threat = Bukkit.getPlayer(army.threat);
        }

        double radius = Math.max(6.0,
                npcs.size() * 2.6 / (2 * Math.PI));

        for (int i = 0; i < npcs.size(); i++) {

            NPC npc = npcs.get(i);

            if (threat != null &&
                    threat.isOnline() &&
                    threat.getWorld().equals(protectedPlayer.getWorld()) &&
                    threat.getLocation().distanceSquared(
                            protectedPlayer.getLocation()
                    ) <= 400) {

                fight(npc, threat);
                continue;
            }

            double angle = (2 * Math.PI * i / npcs.size());

            Location point = protectedPlayer.getLocation().clone().add(
                    Math.cos(angle) * radius,
                    0,
                    Math.sin(angle) * radius
            );

            navigate(npc, separatedDestination(npc, point, npcs), 1.4);
        }
    }

    // Move destinations away from nearby soldiers to prevent one-block clumping.
    private Location separatedDestination(NPC self, Location desired, List<NPC> group) {
        double minDistance = 1.1; // NPC width is about 0.6 blocks: leaves ~0.5 blocks between them.
        double minDistanceSquared = minDistance * minDistance;
        Location result = desired.clone();

        for (int pass = 0; pass < 3; pass++) {
            for (NPC other : group) {
                if (other == self || !other.isSpawned() || other.getEntity() == null) continue;
                Location otherLocation = other.getEntity().getLocation();
                if (!otherLocation.getWorld().equals(result.getWorld())) continue;
                double dx = result.getX() - otherLocation.getX();
                double dz = result.getZ() - otherLocation.getZ();
                double distanceSquared = dx * dx + dz * dz;
                if (distanceSquared >= minDistanceSquared) continue;
                if (distanceSquared < 0.0001) {
                    double angle = (self.getUniqueId().hashCode() & 0xffff) * 0.0000959;
                    dx = Math.cos(angle);
                    dz = Math.sin(angle);
                    distanceSquared = 1.0;
                }
                double distance = Math.sqrt(distanceSquared);
                double push = (minDistance - distance) + 0.35;
                result.add(dx / distance * push, 0, dz / distance * push);
            }
        }
        return result;
    }

    // Navigate instead of constantly teleporting.
    private void navigate(NPC npc, Location destination, double speed) {

        if (!npc.isSpawned() || npc.getEntity() == null) return;

        Location current = npc.getEntity().getLocation();

        if (!current.getWorld().equals(destination.getWorld())) {
            return;
        }

        double distance = current.distanceSquared(destination);
        if (npc.getEntity() instanceof Player soldier) {
            soldier.setSprinting(distance > 4.0);
        }

        if (distance < 2.0) {
            if (npc.getNavigator().isNavigating()) {
                npc.getNavigator().cancelNavigation();
            }
            return;
        }

        if (!npc.getNavigator().isNavigating() || distance > 9.0) {

            npc.getNavigator()
                    .getLocalParameters()
                    .speedModifier((float) Math.max(speed, 1.6));

            npc.getNavigator().setTarget(destination);
        }
    }

    // Combat: chase, select weapons and attack.
    private void fight(NPC npc, Player target) {

        if (!npc.isSpawned() ||
                npc.getEntity() == null ||
                !target.isOnline()) return;

        if (!(npc.getEntity() instanceof Player soldier)) return;

        if (!soldier.getWorld().equals(target.getWorld())) return;

        double distance = soldier.getLocation()
                .distanceSquared(target.getLocation());

        if (distance > 9.0) {
            soldier.setSprinting(true);
            npc.getNavigator()
                    .getLocalParameters()
                    .speedModifier(1.5f);

            if (!npc.getNavigator().isNavigating() || distance > 16.0) {
                npc.getNavigator().setTarget(target, true);
            }

            return;
        }

        npc.getNavigator().cancelNavigation();
        soldier.setSprinting(false);

        selectWeapon(soldier, target);

        long now = System.currentTimeMillis();

        if (now < nextAttack.getOrDefault(
                soldier.getUniqueId(), 0L
        )) return;

        if (distance <= 9.0) {

            soldier.swingMainHand();

            ItemStack weapon = soldier.getInventory().getItemInMainHand();

            double damage = 4.0;

            if (weapon.getType().name().contains("SWORD")) {
                damage = 6.0;
            } else if (weapon.getType().name().contains("AXE")) {
                damage = 7.0;
            }

            target.damage(damage, soldier);

            nextAttack.put(
                    soldier.getUniqueId(),
                    now + 900
            );
        }
    }

    private void selectWeapon(Player soldier, Player target) {

        boolean targetHasShield =
                target.isBlocking() ||
                target.getInventory().getItemInOffHand()
                        .getType() == Material.SHIELD;

        int bestSlot = -1;
        int axeSlot = -1;
        int swordSlot = -1;

        for (int i = 0; i < 9; i++) {
            ItemStack item = soldier.getInventory().getItem(i);
            if (item == null || item.getType().isAir()) continue;
            String type = item.getType().name();
            if (type.endsWith("_AXE")) axeSlot = i;
            if (type.endsWith("_SWORD")) swordSlot = i;
        }
        bestSlot = targetHasShield && axeSlot >= 0 ? axeSlot
                : swordSlot >= 0 ? swordSlot : axeSlot;

        if (bestSlot >= 0) {
            soldier.getInventory().setHeldItemSlot(bestSlot);
        }

        ensureShield(soldier);
    }

    // Defend soldiers with shields.
    @EventHandler
    public void onSoldierDamaged(EntityDamageByEntityEvent event) {

        if (!(event.getEntity() instanceof Player soldier)) return;

        boolean isSoldier = false;

        for (Army army : armies.values()) {
            for (NPC npc : army.npcs) {
                if (npc.isSpawned() &&
                        npc.getEntity() != null &&
                        npc.getEntity().getUniqueId()
                                .equals(soldier.getUniqueId())) {
                    isSoldier = true;
                    break;
                }
            }
            if (isSoldier) break;
        }

        if (!isSoldier) return;

        Army owningArmy = null;
        for (Army candidate : armies.values()) {
            if (candidate.npcs.stream().anyMatch(n -> n.isSpawned() && n.getEntity() != null
                    && n.getEntity().getUniqueId().equals(soldier.getUniqueId()))) {
                owningArmy = candidate;
                break;
            }
        }
        if (owningArmy != null && (owningArmy.gameMode == GameMode.CREATIVE
                || owningArmy.gameMode == GameMode.SPECTATOR)) {
            event.setCancelled(true);
            return;
        }
        lastDamageAt.put(soldier.getUniqueId(), System.currentTimeMillis());

        Entity attacker = event.getDamager();

        if (attacker instanceof Projectile projectile &&
                projectile.getShooter() instanceof Entity shooter) {
            attacker = shooter;
        }

        if (attacker instanceof Player attackingPlayer) {

            Vector direction = attackingPlayer.getLocation().toVector()
                    .subtract(soldier.getLocation().toVector())
                    .setY(0).normalize();

            Vector facing = soldier.getLocation()
                    .getDirection().setY(0).normalize();

            boolean inFront = facing.dot(direction) > 0.2;

            if (soldier.getInventory().getItemInOffHand()
                    .getType() == Material.SHIELD &&
                    inFront) {

                long now = System.currentTimeMillis();

                if (now >= shieldCooldown.getOrDefault(
                        soldier.getUniqueId(), 0L
                )) {

                    event.setDamage(event.getDamage() * 0.35);

                    shieldCooldown.put(
                            soldier.getUniqueId(),
                            now + 800
                    );
                }
            }
        }
    }

    // When somebody damages the protected player, the army responds.
    @EventHandler
    public void onProtectedPlayerDamaged(EntityDamageByEntityEvent event) {

        if (!(event.getEntity() instanceof Player victim)) return;

        Entity attacker = event.getDamager();

        if (attacker instanceof Projectile projectile &&
                projectile.getShooter() instanceof Entity shooter) {
            attacker = shooter;
        }

        if (!(attacker instanceof Player attackingPlayer)) return;

        for (Army army : armies.values()) {

            if (army.mode != Mode.PROTECT ||
                    army.target == null ||
                    !army.target.equals(victim.getUniqueId())) {
                continue;
            }

            army.threat = attackingPlayer.getUniqueId();
            army.threatUntil = System.currentTimeMillis() + 10000;
        }
    }

    private Player getTarget(Army army) {

        if (army.target == null) return null;

        Player target = Bukkit.getPlayer(army.target);

        return target != null && target.isOnline() ? target : null;
    }

    private List<NPC> spawned(Army army) {

        return army.npcs.stream()
                .filter(NPC::isSpawned)
                .toList();
    }

    private Army getArmy(Player player, String name) {

        Army army = armies.get(player.getUniqueId());

        if (army == null ||
                (name != null &&
                        !army.name.equalsIgnoreCase(name))) {

            player.sendMessage(ChatColor.RED +
                    (name == null
                            ? "Create an army first."
                            : "Army not found: " + name));

            return null;
        }

        return army;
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

        for (int i = 0; i < items.length; i++) {
            copy[i] = items[i] == null ? null : items[i].clone();
        }

        return copy;
    }

    private String randomName() {

        String chars =
                "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_";

        ThreadLocalRandom random = ThreadLocalRandom.current();

        int length = random.nextInt(5, 11);

        StringBuilder result = new StringBuilder();

        for (int i = 0; i < length; i++) {
            result.append(chars.charAt(random.nextInt(chars.length())));
        }

        return result.toString();
    }

    private void help(Player player) {

        player.sendMessage(ChatColor.GOLD + "ArmyBot commands:");

        player.sendMessage(ChatColor.YELLOW +
                "/armybot create <name>");

        player.sendMessage(ChatColor.YELLOW +
                "/armybot spawn <name> <amount>");

        player.sendMessage(ChatColor.YELLOW +
                "/armybot gamemode <army> <mode>");

        player.sendMessage(ChatColor.YELLOW +
                "/armybot formation <line|squad|square>");

        player.sendMessage(ChatColor.YELLOW +
                "/armybot follow");

        player.sendMessage(ChatColor.YELLOW +
                "/armybot guard [radius]");

        player.sendMessage(ChatColor.YELLOW +
                "/armybot protect <player>");

        player.sendMessage(ChatColor.YELLOW +
                "/armybot attack <player>");

        player.sendMessage(ChatColor.YELLOW +
                "/armybot stop");

        player.sendMessage(ChatColor.YELLOW +
                "/armybot dismiss");
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender,
            Command command,
            String alias,
            String[] args
    ) {

        if (!(sender instanceof Player player)) {
            return Collections.emptyList();
        }

        Army army = armies.get(player.getUniqueId());

        if (args.length == 1) {
            return filter(List.of(
                    "create", "spawn", "formation",
                    "follow", "attack", "protect",
                    "guard", "gamemode", "stop", "dismiss"
            ), args[0]);
        }

        if (args.length == 2) {

            return switch (args[0].toLowerCase(Locale.ROOT)) {

                case "create" -> List.of("blackarmy", "guards", "soldiers");

                case "spawn" -> army == null
                        ? Collections.emptyList()
                        : filter(List.of(army.name), args[1]);

                case "gamemode" -> army == null
                        ? Collections.emptyList()
                        : filter(List.of(army.name), args[1]);

                case "formation" -> filter(
                        List.of("line", "squad", "square"), args[1]
                );

                case "attack", "protect" -> filter(
                        Bukkit.getOnlinePlayers().stream()
                                .map(Player::getName).toList(),
                        args[1]
                );

                case "guard" -> filter(
                        List.of("5", "8", "12", "20"), args[1]
                );

                default -> Collections.emptyList();
            };
        }

        if (args.length == 3 &&
                args[0].equalsIgnoreCase("spawn")) {
            return filter(
                    List.of("5", "10", "20", "50", "100"),
                    args[2]
            );
        }

        if (args.length == 3 &&
                args[0].equalsIgnoreCase("gamemode")) {
            return filter(
                    List.of("survival", "creative",
                            "adventure", "spectator"),
                    args[2]
            );
        }

        return Collections.emptyList();
    }

    private List<String> filter(List<String> options, String input) {

        return options.stream()
                .filter(option -> option.toLowerCase(Locale.ROOT)
                        .startsWith(input.toLowerCase(Locale.ROOT)))
                .toList();
    }

    private enum Mode {
        IDLE, FOLLOW, ATTACK, PROTECT, GUARD
    }

    private static final class Army {

        final String name;
        final UUID owner;

        final ItemStack[] contents;
        final ItemStack[] armor;
        final ItemStack offhand;

        final List<NPC> npcs = new ArrayList<>();

        String formation = "squad";

        Mode mode = Mode.IDLE;
        GameMode gameMode = GameMode.SURVIVAL;

        UUID target;
        UUID threat;

        long threatUntil;

        double guardRadius = 6.0;

        Army(
                String name,
                UUID owner,
                ItemStack[] contents,
                ItemStack[] armor,
                ItemStack offhand
        ) {
            this.name = name;
            this.owner = owner;

            this.contents = contents.clone();
            this.armor = armor.clone();

            this.offhand = offhand == null
                    ? null
                    : offhand.clone();
        }
    }
}
