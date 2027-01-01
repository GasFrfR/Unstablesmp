package com.unstablearena;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.projectiles.ProjectileSource;
import org.bukkit.util.Vector;
import org.bukkit.attribute.Attribute;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.lang.reflect.Method;
import java.util.concurrent.ThreadLocalRandom;

public final class UnstableArenaPlugin extends org.bukkit.plugin.java.JavaPlugin implements Listener, CommandExecutor {

    private static final String PREFIX = ChatColor.DARK_PURPLE + "[Unstable Arena] " + ChatColor.RESET;
    private static final int DEFAULT_ENEMIES = 3;
    private static final int DEFAULT_TEAMMATES = 2;

    private final Map<UUID, PlayerSettings> playerSettings = new HashMap<>();
    private final Map<UUID, BotData> botData = new HashMap<>();
    private final Map<UUID, BotData> botProjectiles = new HashMap<>();
    private final Map<UUID, PlayerSnapshot> pendingRestore = new HashMap<>();

    private World arenaWorld;
    private MatchSession activeSession;
    private boolean citizensEnabled;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);

        citizensEnabled = getConfig().getBoolean("bots.use-citizens-player-npcs", true)
                && getServer().getPluginManager().isPluginEnabled("Citizens");
        if (citizensEnabled) {
            getLogger().info("Citizens found: battles will use player-shaped NPCs and creator skins.");
        } else {
            getLogger().warning("Citizens is not installed/enabled. Using the equipped humanoid fallback. Install Citizens to show real player models and skins.");
        }

        Objects.requireNonNull(getCommand("spawn"), "spawn command missing from plugin.yml").setExecutor(this);
        Objects.requireNonNull(getCommand("fightstop"), "fightstop command missing from plugin.yml").setExecutor(this);

        loadOrCreateArena();
        getLogger().info("UnstableArena enabled. Use /spawn to set up a bot battle.");
    }

    @Override
    public void onDisable() {
        if (activeSession != null) {
            MatchSession session = activeSession;
            activeSession = null;
            if (session.brainTask != null) {
                session.brainTask.cancel();
            }
            removeBots(session);
            Player owner = Bukkit.getPlayer(session.owner);
            if (owner != null && owner.isOnline() && !owner.isDead()) {
                restorePlayer(owner, session.snapshot);
            }
        }
        for (UUID botId : new HashSet<>(botData.keySet())) {
            Entity entity = Bukkit.getEntity(botId);
            if (entity != null) {
                entity.remove();
            }
        }
        botData.clear();
        botProjectiles.clear();
    }

    private void loadOrCreateArena() {
        String worldName = getConfig().getString("arena-world", "unstable_arena");
        World existing = Bukkit.getWorld(worldName);
        if (existing == null) {
            WorldCreator creator = new WorldCreator(worldName);
            creator.environment(World.Environment.NORMAL);
            creator.type(WorldType.FLAT);
            creator.generateStructures(false);
            existing = Bukkit.createWorld(creator);
        }
        arenaWorld = existing;

        if (arenaWorld == null) {
            getLogger().severe("Could not load or create the arena world. Check the server console.");
            return;
        }

        arenaWorld.setDifficulty(Difficulty.NORMAL);
        arenaWorld.setTime(6000L);
        arenaWorld.setStorm(false);
        arenaWorld.setThundering(false);
        arenaWorld.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
        arenaWorld.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        arenaWorld.setGameRule(GameRule.DO_MOB_SPAWNING, false);
        arenaWorld.setGameRule(GameRule.PVP, true);
        arenaWorld.getWorldBorder().setCenter(0.0, 0.0);
        arenaWorld.getWorldBorder().setSize(112.0);

        if (!getConfig().getBoolean("arena-created", false)) {
            buildArena(arenaWorld);
            getConfig().set("arena-created", true);
            saveConfig();
            getLogger().info("Generated the Unstable SMP inspired arena buildings in world '" + worldName + "'.");
        }
        // Add the crystal pads once even when upgrading an existing arena from an earlier plugin build.
        if (!getConfig().getBoolean("crystal-pads-created", false)) {
            buildCrystalPads(arenaWorld);
            getConfig().set("crystal-pads-created", true);
            saveConfig();
        }

        arenaWorld.setSpawnLocation(0, 81, 25);
    }

    private void buildArena(World world) {
        final int floorY = 80;
        for (int x = -50; x <= 50; x++) {
            for (int z = -50; z <= 50; z++) {
                setBlock(world, x, floorY - 1, z, Material.DEEPSLATE_TILES);
                setBlock(world, x, floorY, z, Material.STONE_BRICKS);
            }
        }

        // Main roads and a central paved square.
        for (int x = -7; x <= 7; x++) {
            for (int z = -50; z <= 50; z++) {
                setBlock(world, x, floorY, z, (Math.abs(x) == 7) ? Material.POLISHED_ANDESITE : Material.GRAY_CONCRETE);
            }
        }
        for (int z = -7; z <= 7; z++) {
            for (int x = -50; x <= 50; x++) {
                setBlock(world, x, floorY, z, (Math.abs(z) == 7) ? Material.POLISHED_ANDESITE : Material.GRAY_CONCRETE);
            }
        }
        for (int z = -48; z <= 48; z += 8) {
            setBlock(world, 0, floorY, z, Material.YELLOW_CONCRETE);
        }
        for (int x = -48; x <= 48; x += 8) {
            setBlock(world, x, floorY, 0, Material.YELLOW_CONCRETE);
        }

        // Four compact city buildings around the combat streets.
        buildBuilding(world, -36, -36, 16, 15, 11, Material.STONE_BRICKS, Material.DEEPSLATE_TILES, Material.LIGHT_BLUE_STAINED_GLASS);
        buildBuilding(world, 20, -36, 16, 15, 15, Material.GRAY_CONCRETE, Material.BLACKSTONE, Material.BLUE_STAINED_GLASS);
        buildBuilding(world, -36, 20, 16, 16, 9, Material.BRICKS, Material.DARK_OAK_PLANKS, Material.GLASS_PANE);
        buildBuilding(world, 20, 20, 16, 16, 13, Material.TUFF_BRICKS, Material.POLISHED_BLACKSTONE_BRICKS, Material.LIGHT_GRAY_STAINED_GLASS);

        // A small watchtower and rooftop-style cover near the back street.
        buildTower(world, -5, -42, 10, 10, 18);
        buildCover(world, 15, -5, 9, 6);
        buildCover(world, -24, 0, 8, 6);

        // Perimeter lights and low walls to make the arena feel enclosed.
        for (int i = -48; i <= 48; i += 8) {
            buildLamp(world, i, -48, floorY + 1);
            buildLamp(world, i, 48, floorY + 1);
            buildLamp(world, -48, i, floorY + 1);
            buildLamp(world, 48, i, floorY + 1);
        }
        for (int i = -50; i <= 50; i++) {
            setBlock(world, i, floorY + 1, -50, Material.COBBLESTONE_WALL);
            setBlock(world, i, floorY + 1, 50, Material.COBBLESTONE_WALL);
            setBlock(world, -50, floorY + 1, i, Material.COBBLESTONE_WALL);
            setBlock(world, 50, floorY + 1, i, Material.COBBLESTONE_WALL);
        }

        // Clear the central fighting lane and set a safe spawn pad.
        for (int x = -5; x <= 5; x++) {
            for (int z = 16; z <= 34; z++) {
                setBlock(world, x, floorY + 1, z, Material.AIR);
                setBlock(world, x, floorY + 2, z, Material.AIR);
            }
        }
        for (int x = -3; x <= 3; x++) {
            for (int z = 22; z <= 28; z++) {
                setBlock(world, x, floorY, z, Material.POLISHED_DIORITE);
            }
        }

    }

    private void buildCrystalPads(World world) {
        final int floorY = 80;
        // Obsidian pads give crystal-style fighters and players usable crystal-PvP surfaces.
        int[][] crystalPads = {{-13, -13}, {13, -13}, {-13, 13}, {13, 13}, {0, -16}, {0, 20}};
        for (int[] pad : crystalPads) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    setBlock(world, pad[0] + dx, floorY, pad[1] + dz, Material.OBSIDIAN);
                    setBlock(world, pad[0] + dx, floorY + 1, pad[1] + dz, Material.AIR);
                    setBlock(world, pad[0] + dx, floorY + 2, pad[1] + dz, Material.AIR);
                }
            }
        }
    }

    private void buildBuilding(World world, int x, int z, int width, int depth, int height,
                               Material wall, Material roof, Material glass) {
        int baseY = 80;
        for (int dx = 0; dx < width; dx++) {
            for (int dz = 0; dz < depth; dz++) {
                setBlock(world, x + dx, baseY, z + dz, Material.SMOOTH_STONE);
                for (int dy = 1; dy <= height; dy++) {
                    boolean edge = dx == 0 || dx == width - 1 || dz == 0 || dz == depth - 1;
                    if (!edge) {
                        setBlock(world, x + dx, baseY + dy, z + dz, Material.AIR);
                        continue;
                    }
                    boolean doorway = dz == depth - 1 && dx >= width / 2 - 1 && dx <= width / 2 && dy <= 2;
                    boolean windowBand = dy >= 3 && dy <= 4 && ((dx > 1 && dx < width - 2 && (dz == 0 || dz == depth - 1))
                            || (dz > 1 && dz < depth - 2 && (dx == 0 || dx == width - 1)));
                    if (doorway) {
                        setBlock(world, x + dx, baseY + dy, z + dz, Material.AIR);
                    } else if (windowBand) {
                        setBlock(world, x + dx, baseY + dy, z + dz, glass);
                    } else {
                        setBlock(world, x + dx, baseY + dy, z + dz, wall);
                    }
                }
            }
        }
        for (int dx = -1; dx <= width; dx++) {
            for (int dz = -1; dz <= depth; dz++) {
                if (dx == -1 || dx == width || dz == -1 || dz == depth) {
                    setBlock(world, x + dx, baseY + height + 1, z + dz, roof);
                }
            }
        }
        for (int dx = 0; dx < width; dx++) {
            for (int dz = 0; dz < depth; dz++) {
                setBlock(world, x + dx, baseY + height + 1, z + dz, roof);
            }
        }
        // A basic staircase/ladder route makes the upper roof reachable from outside.
        for (int step = 0; step < Math.min(height - 2, 6); step++) {
            setBlock(world, x + width - 1, baseY + 1 + step, z + depth + step, Material.OAK_PLANKS);
        }
    }

    private void buildTower(World world, int x, int z, int width, int depth, int height) {
        int baseY = 80;
        for (int y = 1; y <= height; y++) {
            for (int dx = 0; dx < width; dx++) {
                for (int dz = 0; dz < depth; dz++) {
                    boolean edge = dx == 0 || dx == width - 1 || dz == 0 || dz == depth - 1;
                    if (edge) {
                        boolean window = y >= 4 && y <= height - 2 && (dx == 0 || dx == width - 1) && y % 4 != 0;
                        setBlock(world, x + dx, baseY + y, z + dz, window ? Material.IRON_BARS : Material.DEEPSLATE_BRICKS);
                    } else if (y % 5 == 0) {
                        setBlock(world, x + dx, baseY + y, z + dz, Material.DARK_OAK_PLANKS);
                    } else {
                        setBlock(world, x + dx, baseY + y, z + dz, Material.AIR);
                    }
                }
            }
        }
        for (int dx = -1; dx <= width; dx++) {
            for (int dz = -1; dz <= depth; dz++) {
                setBlock(world, x + dx, baseY + height + 1, z + dz, Material.POLISHED_BLACKSTONE_BRICKS);
            }
        }
    }

    private void buildCover(World world, int x, int z, int width, int depth) {
        int y = 80;
        for (int dx = 0; dx < width; dx++) {
            for (int dz = 0; dz < depth; dz++) {
                setBlock(world, x + dx, y + 1, z + dz, Material.COBBLED_DEEPSLATE);
                if (dx == 0 || dx == width - 1 || dz == 0 || dz == depth - 1) {
                    setBlock(world, x + dx, y + 2, z + dz, Material.COBBLESTONE_WALL);
                }
            }
        }
    }

    private void buildLamp(World world, int x, int z, int y) {
        setBlock(world, x, y, z, Material.IRON_BARS);
        setBlock(world, x, y + 1, z, Material.IRON_BARS);
        setBlock(world, x, y + 2, z, Material.SEA_LANTERN);
    }

    private void setBlock(World world, int x, int y, int z, Material material) {
        world.getBlockAt(x, y, z).setType(material, false);
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                              @NotNull String label, @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("This command can only be used by a player.");
            return true;
        }

        if (command.getName().equalsIgnoreCase("spawn")) {
            if (activeSession != null && activeSession.owner.equals(player.getUniqueId())) {
                player.sendMessage(PREFIX + ChatColor.RED + "Finish or stop your current battle first with /fightstop.");
                return true;
            }
            if (arenaWorld == null) {
                player.sendMessage(PREFIX + ChatColor.RED + "The arena world did not load. Check the server console.");
                return true;
            }
            openMainMenu(player);
            return true;
        }

        if (command.getName().equalsIgnoreCase("fightstop")) {
            if (activeSession == null || !activeSession.owner.equals(player.getUniqueId())) {
                player.sendMessage(PREFIX + ChatColor.RED + "You do not have an active battle.");
                return true;
            }
            endMatch(false, false, "Battle stopped. Your inventory and location have been restored.");
            return true;
        }
        return false;
    }

    private PlayerSettings settingsFor(Player player) {
        return playerSettings.computeIfAbsent(player.getUniqueId(), ignored -> new PlayerSettings());
    }

    private void openMainMenu(Player player) {
        PlayerSettings settings = settingsFor(player);
        MenuHolder holder = new MenuHolder(player.getUniqueId(), MenuType.MAIN);
        Inventory inv = Bukkit.createInventory(holder, 27, ChatColor.DARK_PURPLE + "Unstable Arena");
        holder.inventory = inv;
        fillMenu(inv);

        inv.setItem(10, menuItem(Material.IRON_SWORD, ChatColor.RED + "Enemy PvPers: " + settings.enemies,
                ChatColor.GRAY + "Left-click: add 1", ChatColor.GRAY + "Right-click: remove 1",
                ChatColor.DARK_GRAY + "Choose how many opponents you fight."));
        inv.setItem(12, menuItem(Material.SHIELD, ChatColor.GREEN + "Team PvPers: " + settings.teammates,
                ChatColor.GRAY + "Left-click: add 1", ChatColor.GRAY + "Right-click: remove 1",
                ChatColor.DARK_GRAY + "Choose how many bots help you."));
        inv.setItem(14, menuItem(settings.kit.icon, ChatColor.AQUA + "Your kit: " + settings.kit.displayName,
                ChatColor.GRAY + "Click to choose a creator-inspired kit."));
        inv.setItem(22, menuItem(Material.LIME_CONCRETE, ChatColor.GREEN + "START BATTLE",
                ChatColor.GRAY + "Teleport to the city arena and fight."));
        inv.setItem(26, menuItem(Material.BOOK, ChatColor.YELLOW + "How it works",
                ChatColor.GRAY + "Set enemies and teammates, then start.",
                ChatColor.GRAY + "Win by defeating every enemy bot.",
                ChatColor.GRAY + "Use /fightstop to leave the battle."));

        player.openInventory(inv);
    }

    private void openKitMenu(Player player) {
        MenuHolder holder = new MenuHolder(player.getUniqueId(), MenuType.KITS);
        Inventory inv = Bukkit.createInventory(holder, 27, ChatColor.DARK_PURPLE + "Choose Your Creator Kit");
        holder.inventory = inv;
        fillMenu(inv);

        inv.setItem(10, kitItem(Kit.WEMMBU, Material.NETHERITE_SWORD,
                "Close-range sword fighter", "Strong armour and ender pearls."));
        inv.setItem(12, kitItem(Kit.PARROT, Material.CROSSBOW,
                "Ranged tactician", "Crossbow, shield, arrows and mobility."));
        inv.setItem(14, kitItem(Kit.SPOKE, Material.NETHERITE_AXE,
                "Flexible strategist", "Axe, bow, shield and utility."));
        inv.setItem(16, kitItem(Kit.FLAMEFRAGS, Material.TOTEM_OF_UNDYING,
                "Heavy hitter", "Powerful melee gear and extra survival items."));
        inv.setItem(22, menuItem(Material.ARROW, ChatColor.YELLOW + "Back", ChatColor.GRAY + "Return to battle setup."));
        player.openInventory(inv);
    }

    private ItemStack kitItem(Kit kit, Material icon, String line1, String line2) {
        return menuItem(icon, ChatColor.AQUA + kit.displayName,
                ChatColor.GRAY + line1, ChatColor.GRAY + line2,
                ChatColor.DARK_GRAY + "Fan-made kit inspired by the creator.");
    }

    private void fillMenu(Inventory inventory) {
        ItemStack pane = menuItem(Material.PURPLE_STAINED_GLASS_PANE, " ");
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, pane);
        }
    }

    private ItemStack menuItem(Material material, String name, String... lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            if (lore.length > 0) {
                meta.setLore(Arrays.asList(lore));
            }
            item.setItemMeta(meta);
        }
        return item;
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof MenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        if (!holder.owner.equals(player.getUniqueId())) {
            return;
        }

        int slot = event.getRawSlot();
        if (holder.type == MenuType.MAIN) {
            PlayerSettings settings = settingsFor(player);
            if (slot == 10) {
                if (event.getClick() == ClickType.LEFT) {
                    settings.enemies = Math.min(getConfig().getInt("max-enemies", 10), settings.enemies + 1);
                } else if (event.getClick() == ClickType.RIGHT) {
                    settings.enemies = Math.max(1, settings.enemies - 1);
                }
                openMainMenu(player);
            } else if (slot == 12) {
                if (event.getClick() == ClickType.LEFT) {
                    settings.teammates = Math.min(getConfig().getInt("max-teammates", 5), settings.teammates + 1);
                } else if (event.getClick() == ClickType.RIGHT) {
                    settings.teammates = Math.max(0, settings.teammates - 1);
                }
                openMainMenu(player);
            } else if (slot == 14) {
                openKitMenu(player);
            } else if (slot == 22) {
                player.closeInventory();
                startMatch(player, settings);
            }
        } else if (holder.type == MenuType.KITS) {
            PlayerSettings settings = settingsFor(player);
            Kit selected = switch (slot) {
                case 10 -> Kit.WEMMBU;
                case 12 -> Kit.PARROT;
                case 14 -> Kit.SPOKE;
                case 16 -> Kit.FLAMEFRAGS;
                default -> null;
            };
            if (selected != null) {
                settings.kit = selected;
                player.sendMessage(PREFIX + ChatColor.GREEN + "Selected " + selected.displayName + " kit.");
                openMainMenu(player);
            } else if (slot == 22) {
                openMainMenu(player);
            }
        }
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof MenuHolder) {
            event.setCancelled(true);
        }
    }

    private void startMatch(Player player, PlayerSettings settings) {
        if (activeSession != null) {
            player.sendMessage(PREFIX + ChatColor.RED + "The arena is already being used by another player. Try again when that battle ends.");
            return;
        }
        if (arenaWorld == null) {
            player.sendMessage(PREFIX + ChatColor.RED + "The arena world is unavailable.");
            return;
        }

        PlayerSnapshot snapshot = new PlayerSnapshot(player);
        MatchSession session = new MatchSession(player.getUniqueId(), snapshot, settings.enemies, settings.teammates, settings.kit);
        activeSession = session;

        player.teleport(new Location(arenaWorld, 0.5, 81.0, 25.5));
        player.setGameMode(GameMode.SURVIVAL);
        player.setHealth(Objects.requireNonNull(player.getAttribute(Attribute.MAX_HEALTH)).getValue());
        player.setFoodLevel(20);
        player.setSaturation(20.0f);
        player.setFireTicks(0);
        player.getInventory().clear();
        player.getInventory().setArmorContents(new ItemStack[4]);
        equipPlayerKit(player, settings.kit);

        for (int i = 0; i < settings.teammates; i++) {
            double angle = (Math.PI * 2.0 * i) / Math.max(1, settings.teammates);
            double x = Math.cos(angle) * 4.0;
            double z = 25.0 + Math.sin(angle) * 4.0;
            spawnBot(session, Team.ALLY, new Location(arenaWorld, x + 0.5, 81.0, z + 0.5), i);
        }

        for (int i = 0; i < settings.enemies; i++) {
            double angle = (Math.PI * 2.0 * i) / settings.enemies;
            double x = Math.cos(angle) * 8.0;
            double z = -23.0 + Math.sin(angle) * 7.0;
            spawnBot(session, Team.ENEMY, new Location(arenaWorld, x + 0.5, 81.0, z + 0.5), i);
        }

        session.brainTask = Bukkit.getScheduler().runTaskTimer(this, () -> tickBotBrain(session), 2L, 2L);
        player.sendMessage(PREFIX + ChatColor.GOLD + "Battle started! " + ChatColor.RED + settings.enemies + " enemies" + ChatColor.GOLD
                + " vs you and " + ChatColor.GREEN + settings.teammates + " teammates.");
        player.sendMessage(PREFIX + ChatColor.GRAY + "Your squad will focus enemies attacking you. Bots now strafe, dodge, heal and use ranged attacks.");
        player.sendMessage(PREFIX + ChatColor.GRAY + (citizensEnabled
                ? "Player-model NPCs and creator skins are enabled."
                : "For real player skins, install the Citizens plugin. The fallback bots are active for now."));
        player.playSound(player.getLocation(), "entity.player.levelup", 0.8f, 1.2f);
    }

    private void equipPlayerKit(Player player, Kit kit) {
        PlayerInventory inventory = player.getInventory();
        switch (kit) {
            case WEMMBU -> {
                inventory.setHelmet(named(Material.NETHERITE_HELMET, "Wemmbu Helmet"));
                inventory.setChestplate(named(Material.NETHERITE_CHESTPLATE, "Wemmbu Chestplate"));
                inventory.setLeggings(named(Material.NETHERITE_LEGGINGS, "Wemmbu Leggings"));
                inventory.setBoots(named(Material.NETHERITE_BOOTS, "Wemmbu Boots"));
                inventory.addItem(named(Material.NETHERITE_SWORD, "Wemmbu's Blade"), new ItemStack(Material.GOLDEN_APPLE, 8),
                        new ItemStack(Material.ENDER_PEARL, 4), new ItemStack(Material.TOTEM_OF_UNDYING, 1),
                        new ItemStack(Material.OBSIDIAN, 32), new ItemStack(Material.END_CRYSTAL, 16));
            }
            case PARROT -> {
                inventory.setHelmet(named(Material.DIAMOND_HELMET, "Parrot Helmet"));
                inventory.setChestplate(named(Material.DIAMOND_CHESTPLATE, "Parrot Chestplate"));
                inventory.setLeggings(named(Material.DIAMOND_LEGGINGS, "Parrot Leggings"));
                inventory.setBoots(named(Material.DIAMOND_BOOTS, "Parrot Boots"));
                inventory.addItem(named(Material.DIAMOND_SWORD, "Parrot's Sword"), named(Material.CROSSBOW, "Parrot's Crossbow"),
                        new ItemStack(Material.SHIELD), new ItemStack(Material.ARROW, 32), new ItemStack(Material.GOLDEN_APPLE, 5),
                        new ItemStack(Material.ENDER_PEARL, 4), new ItemStack(Material.OBSIDIAN, 24),
                        new ItemStack(Material.END_CRYSTAL, 12));
            }
            case SPOKE -> {
                inventory.setHelmet(named(Material.NETHERITE_HELMET, "Spoke Helmet"));
                inventory.setChestplate(named(Material.NETHERITE_CHESTPLATE, "Spoke Chestplate"));
                inventory.setLeggings(named(Material.DIAMOND_LEGGINGS, "Spoke Leggings"));
                inventory.setBoots(named(Material.DIAMOND_BOOTS, "Spoke Boots"));
                inventory.addItem(named(Material.NETHERITE_AXE, "Spoke's Axe"), named(Material.BOW, "Spoke's Bow"),
                        new ItemStack(Material.SHIELD), new ItemStack(Material.ARROW, 32), new ItemStack(Material.GOLDEN_APPLE, 6),
                        new ItemStack(Material.ENDER_PEARL, 4), new ItemStack(Material.OBSIDIAN, 32),
                        new ItemStack(Material.END_CRYSTAL, 16));
            }
            case FLAMEFRAGS -> {
                inventory.setHelmet(named(Material.NETHERITE_HELMET, "FlameFrags Helmet"));
                inventory.setChestplate(named(Material.NETHERITE_CHESTPLATE, "FlameFrags Chestplate"));
                inventory.setLeggings(named(Material.NETHERITE_LEGGINGS, "FlameFrags Leggings"));
                inventory.setBoots(named(Material.NETHERITE_BOOTS, "FlameFrags Boots"));
                inventory.addItem(named(Material.NETHERITE_SWORD, "FlameFrags Sword"), named(Material.NETHERITE_AXE, "FlameFrags Axe"),
                        new ItemStack(Material.GOLDEN_APPLE, 8), new ItemStack(Material.ENDER_PEARL, 4),
                        new ItemStack(Material.TOTEM_OF_UNDYING, 2), new ItemStack(Material.OBSIDIAN, 32),
                        new ItemStack(Material.END_CRYSTAL, 16));
            }
        }
        inventory.setItemInOffHand(new ItemStack(Material.SHIELD));
    }

    private ItemStack named(Material material, String name) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(ChatColor.GOLD + name);
            item.setItemMeta(meta);
        }
        return item;
    }

    private ItemStack enchanted(Material material, String name, Enchantment enchantment, int level) {
        ItemStack item = named(material, name);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.addEnchant(enchantment, level, true);
            item.setItemMeta(meta);
        }
        return item;
    }

    private void spawnBot(MatchSession session, Team team, Location location, int index) {
        BotStyle style = BotStyle.values()[Math.floorMod(index + (team == Team.ENEMY ? 4 : 0), BotStyle.values().length)];
        String creator = creatorFor(index);
        String skinName = getConfig().getString("skins." + creator.toLowerCase(), creator);
        String rawName = team == Team.ALLY
                ? "Ally" + creator + (index + 1)
                : creator + "Bot" + (index + 1);
        String visibleName = team == Team.ALLY
                ? ChatColor.GREEN + creator + " Ally"
                : ChatColor.RED + creator + " PvPer";

        Object citizensNpc = null;
        Entity botEntity = null;
        if (citizensEnabled) {
            CitizensBot created = createCitizensBot(rawName, skinName, location);
            if (created != null) {
                citizensNpc = created.npc;
                botEntity = created.entity;
            }
        }

        if (botEntity == null) {
            Zombie fallback = arenaWorld.spawn(location, Zombie.class);
            fallback.setAdult();
            fallback.setShouldBurnInDay(false);
            fallback.setCanPickupItems(false);
            fallback.setRemoveWhenFarAway(false);
            fallback.setPersistent(true);
            fallback.setSilent(false);
            fallback.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, Integer.MAX_VALUE, 0, false, false));
            botEntity = fallback;
            equipFallbackHead(fallback, skinName);
        }

        botEntity.setCustomName(visibleName);
        botEntity.setCustomNameVisible(true);
        botEntity.setInvulnerable(false);
        if (botEntity instanceof LivingEntity living) {
            equipBot(living, team == Team.ALLY, index, style, skinName);
            var maxHealth = living.getAttribute(Attribute.MAX_HEALTH);
            if (maxHealth != null) {
                maxHealth.setBaseValue(team == Team.ALLY ? 28.0 : 34.0);
                living.setHealth(maxHealth.getValue());
            }
        }

        UUID id = botEntity.getUniqueId();
        BotData data = new BotData(session.owner, team, style, citizensNpc, botEntity);
        botData.put(id, data);
        if (team == Team.ALLY) {
            session.allies.add(id);
        } else {
            session.enemies.add(id);
        }
    }

    private String creatorFor(int index) {
        String[] creators = {"Wemmbu", "Parrot", "Spoke", "FlameFrags"};
        return creators[Math.floorMod(index, creators.length)];
    }

    private CitizensBot createCitizensBot(String name, String skinName, Location location) {
        try {
            Class<?> apiClass = Class.forName("net.citizensnpcs.api.CitizensAPI");
            Object registry = apiClass.getMethod("getNPCRegistry").invoke(null);
            Class<?> registryClass = Class.forName("net.citizensnpcs.api.npc.NPCRegistry");
            Object npc = registryClass.getMethod("createNPC", EntityType.class, String.class)
                    .invoke(registry, EntityType.PLAYER, name.length() > 16 ? name.substring(0, 16) : name);
            Class<?> npcClass = Class.forName("net.citizensnpcs.api.npc.NPC");

            try {
                npcClass.getMethod("setProtected", boolean.class).invoke(npc, false);
            } catch (ReflectiveOperationException ignored) {
                // Older Citizens builds may expose protection differently.
            }

            // Apply the skin before spawning. Citizens then fetches the named Minecraft skin.
            try {
                Class<?> skinTraitClass = Class.forName("net.citizensnpcs.trait.SkinTrait");
                Object skinTrait = npcClass.getMethod("getOrAddTrait", Class.class).invoke(npc, skinTraitClass);
                skinTraitClass.getMethod("setSkinName", String.class).invoke(skinTrait, skinName);
            } catch (ReflectiveOperationException skinError) {
                getLogger().warning("Could not apply Citizens skin '" + skinName + "': " + skinError.getMessage());
            }

            npcClass.getMethod("spawn", Location.class).invoke(npc, location);
            Entity entity = (Entity) npcClass.getMethod("getEntity").invoke(npc);
            if (entity == null) {
                npcClass.getMethod("destroy").invoke(npc);
                return null;
            }
            configureNavigator(npc);
            return new CitizensBot(npc, entity);
        } catch (ReflectiveOperationException | LinkageError error) {
            getLogger().warning("Citizens NPC creation failed; using fallback for this bot: " + error.getMessage());
            return null;
        }
    }

    private void configureNavigator(Object npc) {
        try {
            Class<?> npcClass = Class.forName("net.citizensnpcs.api.npc.NPC");
            Object navigator = npcClass.getMethod("getNavigator").invoke(npc);
            Class<?> navigatorClass = Class.forName("net.citizensnpcs.api.ai.Navigator");
            Object parameters = navigatorClass.getMethod("getDefaultParameters").invoke(navigator);
            Class<?> parameterClass = Class.forName("net.citizensnpcs.api.ai.NavigatorParameters");
            Method speed = parameterClass.getMethod("speedModifier", float.class);
            speed.invoke(parameters, (float) getConfig().getDouble("bots.npc-speed", 1.18));
        } catch (ReflectiveOperationException ignored) {
            // Default Citizens navigation is still usable if tuning is unavailable.
        }
    }

    private ItemStack createPlayerHead(String skinName) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        if (head.getItemMeta() instanceof SkullMeta skullMeta) {
            skullMeta.setOwningPlayer(Bukkit.getOfflinePlayer(skinName));
            head.setItemMeta(skullMeta);
        }
        return head;
    }

    /** Applies a creator/player head to the equipped-mob fallback when Citizens is unavailable. */
    private void equipFallbackHead(Zombie zombie, String skinName) {
        if (zombie == null || skinName == null || skinName.isBlank()) {
            return;
        }
        zombie.getEquipment().setHelmet(createPlayerHead(skinName));
        zombie.getEquipment().setHelmetDropChance(0.0f);
    }

    private void equipBot(LivingEntity bot, boolean ally, int index, BotStyle style, String skinName) {
        Material helmet = ally ? Material.DIAMOND_HELMET : Material.NETHERITE_HELMET;
        Material chest = ally ? Material.DIAMOND_CHESTPLATE : Material.NETHERITE_CHESTPLATE;
        Material legs = ally ? Material.DIAMOND_LEGGINGS : Material.NETHERITE_LEGGINGS;
        Material boots = ally ? Material.DIAMOND_BOOTS : Material.NETHERITE_BOOTS;

        ItemStack helmetItem = enchanted(helmet, "PvPer Helmet", Enchantment.PROTECTION, ally ? 2 : 3);
        ItemStack chestItem = enchanted(chest, "PvPer Chestplate", Enchantment.PROTECTION, ally ? 2 : 3);
        ItemStack legsItem = enchanted(legs, "PvPer Leggings", Enchantment.PROTECTION, ally ? 2 : 3);
        ItemStack bootsItem = enchanted(boots, "PvPer Boots", Enchantment.PROTECTION, ally ? 2 : 3);

        Material weapon = switch (style) {
            case SWORD -> Material.NETHERITE_SWORD;
            case RANGED -> Material.CROSSBOW;
            case AXE -> Material.NETHERITE_AXE;
            case TANK, CRYSTAL -> Material.NETHERITE_SWORD;
        };
        ItemStack weaponItem = new ItemStack(weapon);
        ItemMeta weaponMeta = weaponItem.getItemMeta();
        if (weaponMeta != null) {
            if (style == BotStyle.RANGED) {
                weaponMeta.addEnchant(Enchantment.QUICK_CHARGE, 2, true);
                weaponMeta.addEnchant(Enchantment.PIERCING, 2, true);
            } else if (style == BotStyle.AXE) {
                weaponMeta.addEnchant(Enchantment.SHARPNESS, 4, true);
            } else {
                weaponMeta.addEnchant(Enchantment.SHARPNESS, 4, true);
            }
            weaponItem.setItemMeta(weaponMeta);
        }

        ItemStack offhand = new ItemStack(style == BotStyle.TANK || style == BotStyle.CRYSTAL ? Material.TOTEM_OF_UNDYING : Material.SHIELD);
        if (bot instanceof Player playerBot) {
            PlayerInventory inventory = playerBot.getInventory();
            inventory.clear();
            inventory.setHelmet(helmetItem);
            inventory.setChestplate(chestItem);
            inventory.setLeggings(legsItem);
            inventory.setBoots(bootsItem);
            inventory.setItemInMainHand(weaponItem);
            inventory.setItemInOffHand(offhand);
            inventory.addItem(new ItemStack(Material.GOLDEN_APPLE, 4), new ItemStack(Material.ENDER_PEARL, 2),
                    new ItemStack(Material.TOTEM_OF_UNDYING, 1));
            if (style == BotStyle.CRYSTAL) {
                inventory.addItem(new ItemStack(Material.OBSIDIAN, 24), new ItemStack(Material.END_CRYSTAL, 12));
            }
            if (style == BotStyle.RANGED) {
                inventory.addItem(new ItemStack(Material.ARROW, 48));
            }
        } else if (bot instanceof Zombie zombie) {
            var equipment = zombie.getEquipment();
            ItemStack playerHead = createPlayerHead(skinName);
            ItemMeta headMeta = playerHead.getItemMeta();
            if (headMeta != null) {
                headMeta.addEnchant(Enchantment.PROTECTION, ally ? 2 : 3, true);
                playerHead.setItemMeta(headMeta);
            }
            equipment.setHelmet(playerHead);
            equipment.setChestplate(chestItem);
            equipment.setLeggings(legsItem);
            equipment.setBoots(bootsItem);
            equipment.setItemInMainHand(weaponItem);
            equipment.setItemInOffHand(offhand);
            equipment.setHelmetDropChance(0.0f);
            equipment.setChestplateDropChance(0.0f);
            equipment.setLeggingsDropChance(0.0f);
            equipment.setBootsDropChance(0.0f);
            equipment.setItemInMainHandDropChance(0.0f);
            equipment.setItemInOffHandDropChance(0.0f);
        }
    }

    private void tickBotBrain(MatchSession session) {
        if (activeSession != session) {
            if (session.brainTask != null) {
                session.brainTask.cancel();
            }
            return;
        }
        Player owner = Bukkit.getPlayer(session.owner);
        if (owner == null || !owner.isOnline() || owner.isDead()) {
            return;
        }

        for (UUID botId : new ArrayList<>(session.allies)) {
            updateBotTarget(botId, session, Team.ALLY);
        }
        for (UUID botId : new ArrayList<>(session.enemies)) {
            updateBotTarget(botId, session, Team.ENEMY);
        }
    }

    private void updateBotTarget(UUID botId, MatchSession session, Team team) {
        BotData data = botData.get(botId);
        if (data == null) {
            return;
        }
        Entity entity = data.entity != null ? data.entity : Bukkit.getEntity(botId);
        if (!(entity instanceof LivingEntity bot) || bot.isDead()) {
            return;
        }

        LivingEntity bestTarget = null;
        double bestDistance = Double.MAX_VALUE;

        if (team == Team.ENEMY) {
            Player owner = Bukkit.getPlayer(session.owner);
            if (owner != null && owner.isOnline() && !owner.isDead()) {
                bestTarget = owner;
                bestDistance = bot.getLocation().distanceSquared(owner.getLocation());
            }
            for (UUID allyId : session.allies) {
                Entity possible = Bukkit.getEntity(allyId);
                if (possible instanceof LivingEntity living && !living.isDead() && living.getWorld().equals(bot.getWorld())) {
                    double distance = bot.getLocation().distanceSquared(living.getLocation());
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        bestTarget = living;
                    }
                }
            }
        } else {
            // Squadmates prioritise an enemy that recently attacked the player or an ally.
            if (session.focusTarget != null && System.currentTimeMillis() < session.focusUntil) {
                Entity focused = Bukkit.getEntity(session.focusTarget);
                if (focused instanceof LivingEntity living && !living.isDead()) {
                    bestTarget = living;
                    bestDistance = bot.getLocation().distanceSquared(living.getLocation());
                }
            }
            if (bestTarget == null) {
                for (UUID enemyId : session.enemies) {
                    Entity possible = Bukkit.getEntity(enemyId);
                    if (possible instanceof LivingEntity living && !living.isDead() && living.getWorld().equals(bot.getWorld())) {
                        double distance = bot.getLocation().distanceSquared(living.getLocation());
                        if (distance < bestDistance) {
                            bestDistance = distance;
                            bestTarget = living;
                        }
                    }
                }
            }
        }

        data.targetId = bestTarget == null ? null : bestTarget.getUniqueId();
        if (bot instanceof Mob mob) {
            // Ranged fallback bots hold their ground at bow range instead of walking into melee.
            if (data.style == BotStyle.RANGED && bestTarget != null && bestDistance <= 13.0 * 13.0) {
                mob.setTarget(null);
            } else {
                mob.setTarget(bestTarget);
            }
        } else if (data.citizensNpc != null) {
            navigateCitizensNpc(data, bestTarget, bestDistance);
        }

        if (bestTarget != null) {
            runCombatMoves(data, bot, bestTarget, bestDistance);
        }
    }

    private void navigateCitizensNpc(BotData data, LivingEntity target, double distanceSquared) {
        if (target == null || data.citizensNpc == null) {
            return;
        }
        try {
            Class<?> npcClass = Class.forName("net.citizensnpcs.api.npc.NPC");
            Object navigator = npcClass.getMethod("getNavigator").invoke(data.citizensNpc);
            Class<?> navigatorClass = Class.forName("net.citizensnpcs.api.ai.Navigator");
            if (data.style == BotStyle.RANGED && distanceSquared < 8.0 * 8.0) {
                navigatorClass.getMethod("cancelNavigation").invoke(navigator);
                return;
            }
            boolean navigating = false;
            try {
                navigating = (boolean) navigatorClass.getMethod("isNavigating").invoke(navigator);
            } catch (ReflectiveOperationException ignored) {
                // Older API: rely on target changes to avoid resetting navigation every brain tick.
            }
            if (!Objects.equals(data.navigatorTarget, target.getUniqueId()) || !navigating) {
                navigatorClass.getMethod("setTarget", Entity.class, boolean.class).invoke(navigator, target, false);
                data.navigatorTarget = target.getUniqueId();
            }
        } catch (ReflectiveOperationException error) {
            if (!data.navigationWarningLogged) {
                getLogger().warning("Citizens navigator could not move a bot: " + error.getMessage());
                data.navigationWarningLogged = true;
            }
        }
    }

    private void runCombatMoves(BotData data, LivingEntity bot, LivingEntity target, double distanceSquared) {
        long now = System.currentTimeMillis();
        double distance = Math.sqrt(distanceSquared);

        // Bot self-preservation: recover a little health and gain short regeneration at low health.
        double maxHealth = bot.getAttribute(Attribute.MAX_HEALTH) == null
                ? 20.0 : bot.getAttribute(Attribute.MAX_HEALTH).getValue();
        if (bot.getHealth() <= maxHealth * 0.45 && now - data.lastHealAt > 9000L) {
            data.lastHealAt = now;
            bot.setHealth(Math.min(maxHealth, bot.getHealth() + 4.0));
            bot.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 80, 1, false, false));
        }

        if (data.style == BotStyle.RANGED && distance >= 5.0 && distance <= 22.0
                && now - data.lastShotAt >= 1350L && bot.hasLineOfSight(target)) {
            fireBotArrow(data, bot, target);
            data.lastShotAt = now;
        }
        if (data.style == BotStyle.CRYSTAL && distance >= 3.0 && distance <= 10.0
                && now - data.lastCrystalAt >= 3200L) {
            attemptCrystalAttack(data, bot, target);
        }

        // Player NPCs do not get vanilla mob melee AI, so give them real attack cooldowns and hit damage.
        if (data.citizensNpc != null && distance <= 3.25 && now - data.lastAttackAt >= 720L) {
            double damage = switch (data.style) {
                case SWORD -> 6.0;
                case RANGED -> 4.0;
                case AXE -> 7.0;
                case TANK -> 6.5;
                case CRYSTAL -> 7.5;
            };
            if (bot.getFallDistance() > 0.0f && !bot.isOnGround()) {
                damage += 1.25;
            }
            target.damage(damage, bot);
            data.lastAttackAt = now;
        }

        // Lateral footwork makes the NPCs harder to hit than a straight-line zombie.
        if (distance <= 8.0 && distance > 2.0 && now - data.lastStrafeAt >= 480L) {
            data.lastStrafeAt = now;
            Vector toward = target.getLocation().toVector().subtract(bot.getLocation().toVector()).setY(0);
            if (toward.lengthSquared() > 0.001) {
                toward.normalize();
                Vector side = new Vector(-toward.getZ(), 0, toward.getX()).multiply(data.strafeDirection * 0.34);
                data.strafeDirection *= -1;
                Vector velocity = bot.getVelocity().multiply(0.45).add(side);
                if (bot.isOnGround()) {
                    velocity.setY(0.12);
                }
                bot.setVelocity(velocity);
            }
        }

        // Occasionally dodge away from close attackers. The cooldown keeps movement readable.
        if (distance <= 4.5 && now - data.lastDodgeAt >= 1650L
                && ThreadLocalRandom.current().nextDouble() < 0.35) {
            data.lastDodgeAt = now;
            Vector away = bot.getLocation().toVector().subtract(target.getLocation().toVector()).setY(0);
            if (away.lengthSquared() > 0.001) {
                away.normalize().multiply(0.62).setY(0.24);
                bot.setVelocity(bot.getVelocity().multiply(0.25).add(away));
            }
        }
    }

    private void attemptCrystalAttack(BotData data, LivingEntity bot, LivingEntity target) {
        // Throttle even when there is no suitable pad nearby, to avoid scanning blocks every brain tick.
        data.lastCrystalAt = System.currentTimeMillis();
        Block base = findNearbyCrystalBase(bot, target);
        if (base == null) {
            return;
        }
        Location crystalLocation = base.getLocation().add(0.5, 1.0, 0.5);
        try {
            EnderCrystal crystal = (EnderCrystal) bot.getWorld().spawnEntity(crystalLocation, EntityType.END_CRYSTAL);
            crystal.setInvulnerable(true);
            crystal.setShowingBottom(false);
            data.lastCrystalAt = System.currentTimeMillis();
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (crystal.isValid()) {
                    crystal.remove();
                }
                if (bot.isValid() && !bot.isDead() && target.isValid() && !target.isDead()
                        && target.getWorld().equals(crystalLocation.getWorld())
                        && target.getLocation().distanceSquared(crystalLocation) <= 6.0 * 6.0) {
                    target.damage(9.0, bot);
                }
                crystalLocation.getWorld().spawnParticle(Particle.EXPLOSION, crystalLocation, 1);
                crystalLocation.getWorld().playSound(crystalLocation, Sound.ENTITY_GENERIC_EXPLODE, 0.85f, 1.35f);
            }, 6L);
        } catch (IllegalArgumentException error) {
            // If a valid crystal hitbox cannot fit here, the PvPer keeps fighting normally.
        }
    }

    private Block findNearbyCrystalBase(LivingEntity bot, LivingEntity target) {
        if (!bot.getWorld().equals(target.getWorld())) {
            return null;
        }
        Location targetLocation = target.getLocation();
        int centerX = targetLocation.getBlockX();
        int centerY = targetLocation.getBlockY() - 1;
        int centerZ = targetLocation.getBlockZ();
        Block best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int x = centerX - 9; x <= centerX + 9; x++) {
            for (int z = centerZ - 9; z <= centerZ + 9; z++) {
                for (int y = centerY - 1; y <= centerY + 2; y++) {
                    Block candidate = target.getWorld().getBlockAt(x, y, z);
                    if (candidate.getType() != Material.OBSIDIAN) {
                        continue;
                    }
                    if (!candidate.getRelative(0, 1, 0).isPassable()
                            || !candidate.getRelative(0, 2, 0).isPassable()) {
                        continue;
                    }
                    Location center = candidate.getLocation().add(0.5, 1.0, 0.5);
                    double targetDistance = center.distanceSquared(targetLocation);
                    double botDistance = center.distanceSquared(bot.getLocation());
                    if (targetDistance > 8.0 * 8.0 || botDistance > 12.0 * 12.0) {
                        continue;
                    }
                    if (targetDistance < bestDistance) {
                        bestDistance = targetDistance;
                        best = candidate;
                    }
                }
            }
        }
        return best;
    }

    private void fireBotArrow(BotData data, LivingEntity bot, LivingEntity target) {
        Location start = bot.getEyeLocation().clone();
        Vector direction = target.getEyeLocation().toVector().subtract(start.toVector());
        if (direction.lengthSquared() < 0.001) {
            return;
        }
        Arrow arrow = bot.getWorld().spawnArrow(start, direction.normalize(), 2.65f, 1.2f);
        if (bot instanceof ProjectileSource shooter) {
            arrow.setShooter(shooter);
        } else {
            // Some fallback humanoid mobs cannot own projectiles; keep an internal source tag
            // so friendly-fire and squad-assist logic still know which bot fired the arrow.
            botProjectiles.put(arrow.getUniqueId(), data);
        }
        arrow.setDamage(data.style == BotStyle.RANGED ? 3.5 : 2.5);
        arrow.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
    }

    private BotData botDataFromDamager(Entity damager) {
        BotData direct = botData.get(damager.getUniqueId());
        if (direct == null) {
            direct = botProjectiles.get(damager.getUniqueId());
        }
        if (direct != null) {
            return direct;
        }
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) {
            return botData.get(shooter.getUniqueId());
        }
        return null;
    }

    @EventHandler
    public void onBotTarget(EntityTargetLivingEntityEvent event) {
        BotData source = botData.get(event.getEntity().getUniqueId());
        if (source == null || event.getTarget() == null) {
            return;
        }
        BotData target = botData.get(event.getTarget().getUniqueId());
        if (target != null && target.owner.equals(source.owner) && target.team == source.team) {
            event.setCancelled(true);
            return;
        }
        if (event.getTarget() instanceof Player targetPlayer && source.team == Team.ALLY && targetPlayer.getUniqueId().equals(source.owner)) {
            event.setCancelled(true);
        }
        if (event.getTarget() instanceof Player targetPlayer && !targetPlayer.getUniqueId().equals(source.owner)
                && target == null) {
            // Do not let fallback mobs attack unrelated server players outside this private fight.
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onBotDamage(EntityDamageByEntityEvent event) {
        BotData attacker = botDataFromDamager(event.getDamager());
        BotData victim = botData.get(event.getEntity().getUniqueId());

        if (attacker != null && victim != null && attacker.owner.equals(victim.owner) && attacker.team == victim.team) {
            event.setCancelled(true);
            return;
        }

        if (attacker != null && event.getEntity() instanceof Player player
                && player.getUniqueId().equals(attacker.owner) && attacker.team == Team.ALLY) {
            event.setCancelled(true);
            return;
        }
        Entity trueDamager = event.getDamager();
        if (trueDamager instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) {
            trueDamager = shooter;
        }
        if (victim != null && victim.team == Team.ALLY && trueDamager instanceof Player player
                && player.getUniqueId().equals(victim.owner)) {
            event.setCancelled(true);
            return;
        }

        if (victim != null && victim.style != BotStyle.TANK && victim.style != BotStyle.CRYSTAL
                && System.currentTimeMillis() - victim.lastBlockAt > 1500L
                && ThreadLocalRandom.current().nextDouble() < 0.28) {
            Entity shieldUser = victim.entity;
            Location shieldLocation = shieldUser.getLocation();
            Vector facing = shieldLocation.getDirection().setY(0);
            Vector towardHit = trueDamager.getLocation().toVector().subtract(shieldLocation.toVector()).setY(0);
            boolean hitFromFront = facing.lengthSquared() > 0.001 && towardHit.lengthSquared() > 0.001
                    && facing.normalize().dot(towardHit.normalize()) > 0.15;
            if (hitFromFront) {
                victim.lastBlockAt = System.currentTimeMillis();
                event.setDamage(event.getDamage() * 0.35);
                event.getEntity().getWorld().playSound(event.getEntity().getLocation(), Sound.ITEM_SHIELD_BLOCK, 0.7f, 1.15f);
            }
        }

        // Send the player's squad after enemies that are actively attacking them or an ally.
        MatchSession session = activeSession;
        if (session != null && attacker != null && attacker.team == Team.ENEMY
                && ((event.getEntity() instanceof Player player && player.getUniqueId().equals(session.owner))
                || (victim != null && victim.team == Team.ALLY))) {
            session.focusTarget = attacker.entity.getUniqueId();
            session.focusUntil = System.currentTimeMillis() + 5500L;
        }
    }

    @EventHandler
    public void onBotProjectileHit(ProjectileHitEvent event) {
        if (botProjectiles.containsKey(event.getEntity().getUniqueId())) {
            Bukkit.getScheduler().runTask(this, () -> botProjectiles.remove(event.getEntity().getUniqueId()));
        }
    }

    @EventHandler
    public void onBotDeath(EntityDeathEvent event) {
        BotData data = botData.remove(event.getEntity().getUniqueId());
        if (data == null) {
            return;
        }
        if (data.citizensNpc != null) {
            Bukkit.getScheduler().runTask(this, () -> destroyCitizensNpc(data.citizensNpc));
        }
        event.getDrops().clear();
        event.setDroppedExp(0);
        MatchSession session = activeSession;
        if (session == null || !session.owner.equals(data.owner)) {
            return;
        }
        if (data.team == Team.ALLY) {
            session.allies.remove(event.getEntity().getUniqueId());
        } else {
            session.enemies.remove(event.getEntity().getUniqueId());
            Player owner = Bukkit.getPlayer(session.owner);
            if (owner != null && owner.isOnline()) {
                owner.sendMessage(PREFIX + ChatColor.YELLOW + "Enemy defeated! " + ChatColor.RED + session.enemies.size()
                        + ChatColor.YELLOW + " remaining.");
            }
            if (session.enemies.isEmpty()) {
                endMatch(true, false, "VICTORY! You defeated every enemy bot.");
            }
        }
    }

    @EventHandler
    public void onOwnerDeath(PlayerDeathEvent event) {
        if (activeSession == null || !activeSession.owner.equals(event.getEntity().getUniqueId())) {
            return;
        }
        event.setKeepInventory(true);
        event.getDrops().clear();
        event.setDroppedExp(0);
        endMatch(false, true, "You were defeated. Your normal inventory will be restored when you respawn.");
    }

    @EventHandler
    public void onOwnerRespawn(PlayerRespawnEvent event) {
        PlayerSnapshot snapshot = pendingRestore.remove(event.getPlayer().getUniqueId());
        if (snapshot == null) {
            return;
        }
        event.setRespawnLocation(snapshot.location);
        Bukkit.getScheduler().runTask(this, () -> {
            Player player = event.getPlayer();
            if (player.isOnline()) {
                restorePlayer(player, snapshot);
            }
        });
    }

    @EventHandler
    public void onOwnerQuit(PlayerQuitEvent event) {
        if (activeSession != null && activeSession.owner.equals(event.getPlayer().getUniqueId())) {
            endMatch(false, false, "Battle ended because you left the server.");
        }
    }

    private void endMatch(boolean won, boolean waitForRespawn, String message) {
        MatchSession session = activeSession;
        if (session == null) {
            return;
        }
        activeSession = null;
        if (session.brainTask != null) {
            session.brainTask.cancel();
        }
        removeBots(session);

        Player owner = Bukkit.getPlayer(session.owner);
        if (waitForRespawn) {
            pendingRestore.put(session.owner, session.snapshot);
        } else if (owner != null && owner.isOnline() && !owner.isDead()) {
            restorePlayer(owner, session.snapshot);
        }
        if (owner != null && owner.isOnline()) {
            owner.sendMessage(PREFIX + (won ? ChatColor.GREEN : ChatColor.YELLOW) + message);
        }
    }

    private void removeBots(MatchSession session) {
        Set<UUID> all = new HashSet<>();
        all.addAll(session.enemies);
        all.addAll(session.allies);
        for (UUID id : all) {
            BotData data = botData.remove(id);
            if (data != null && data.citizensNpc != null) {
                destroyCitizensNpc(data.citizensNpc);
                continue;
            }
            Entity entity = data != null && data.entity != null ? data.entity : Bukkit.getEntity(id);
            if (entity != null) {
                entity.remove();
            }
        }
        session.enemies.clear();
        session.allies.clear();
        botProjectiles.entrySet().removeIf(entry -> entry.getValue().owner.equals(session.owner));
    }

    private void destroyCitizensNpc(Object npc) {
        try {
            Class<?> npcClass = Class.forName("net.citizensnpcs.api.npc.NPC");
            npcClass.getMethod("destroy").invoke(npc);
        } catch (ReflectiveOperationException error) {
            getLogger().warning("Could not remove a Citizens battle NPC cleanly: " + error.getMessage());
        }
    }

    private void restorePlayer(Player player, PlayerSnapshot snapshot) {
        if (player.isDead()) {
            pendingRestore.put(player.getUniqueId(), snapshot);
            return;
        }
        player.teleport(snapshot.location);
        player.setGameMode(snapshot.gameMode);
        PlayerInventory inventory = player.getInventory();
        inventory.clear();
        inventory.setContents(cloneItems(snapshot.contents));
        inventory.setArmorContents(cloneItems(snapshot.armor));
        inventory.setExtraContents(cloneItems(snapshot.extra));
        player.setTotalExperience(snapshot.totalExperience);
        player.setLevel(snapshot.level);
        player.setExp(snapshot.exp);
        player.setFoodLevel(snapshot.foodLevel);
        player.setSaturation(snapshot.saturation);
        double maxHealth = Objects.requireNonNull(player.getAttribute(Attribute.MAX_HEALTH)).getValue();
        player.setHealth(Math.max(1.0, Math.min(snapshot.health, maxHealth)));
        player.setFireTicks(0);
    }

    private ItemStack[] cloneItems(ItemStack[] original) {
        ItemStack[] copy = new ItemStack[original.length];
        for (int i = 0; i < original.length; i++) {
            copy[i] = original[i] == null ? null : original[i].clone();
        }
        return copy;
    }

    private enum MenuType { MAIN, KITS }
    private enum Team { ALLY, ENEMY }

    private enum Kit {
        WEMMBU("Wemmbu", Material.NETHERITE_SWORD),
        PARROT("Parrot", Material.CROSSBOW),
        SPOKE("Spoke", Material.NETHERITE_AXE),
        FLAMEFRAGS("FlameFrags", Material.TOTEM_OF_UNDYING);

        private final String displayName;
        private final Material icon;

        Kit(String displayName, Material icon) {
            this.displayName = displayName;
            this.icon = icon;
        }
    }

    private static final class MenuHolder implements InventoryHolder {
        private final UUID owner;
        private final MenuType type;
        private Inventory inventory;

        private MenuHolder(UUID owner, MenuType type) {
            this.owner = owner;
            this.type = type;
        }

        @Override
        public @NotNull Inventory getInventory() {
            return Objects.requireNonNull(inventory, "Menu inventory has not been assigned yet");
        }
    }

    private static final class PlayerSettings {
        private int enemies = DEFAULT_ENEMIES;
        private int teammates = DEFAULT_TEAMMATES;
        private Kit kit = Kit.WEMMBU;
    }

    private enum BotStyle { SWORD, RANGED, AXE, TANK, CRYSTAL }

    private static final class CitizensBot {
        private final Object npc;
        private final Entity entity;

        private CitizensBot(Object npc, Entity entity) {
            this.npc = npc;
            this.entity = entity;
        }
    }

    private static final class BotData {
        private final UUID owner;
        private final Team team;
        private final BotStyle style;
        private final Object citizensNpc;
        private final Entity entity;
        private UUID targetId;
        private UUID navigatorTarget;
        private long lastAttackAt;
        private long lastShotAt;
        private long lastStrafeAt;
        private long lastDodgeAt;
        private long lastHealAt;
        private long lastCrystalAt;
        private long lastBlockAt;
        private int strafeDirection = 1;
        private boolean navigationWarningLogged;

        private BotData(UUID owner, Team team, BotStyle style, Object citizensNpc, Entity entity) {
            this.owner = owner;
            this.team = team;
            this.style = style;
            this.citizensNpc = citizensNpc;
            this.entity = entity;
        }
    }

    private static final class MatchSession {
        private final UUID owner;
        private final PlayerSnapshot snapshot;
        private final int enemiesRequested;
        private final int teammatesRequested;
        private final Kit kit;
        private final Set<UUID> enemies = new HashSet<>();
        private final Set<UUID> allies = new HashSet<>();
        private BukkitTask brainTask;
        private UUID focusTarget;
        private long focusUntil;

        private MatchSession(UUID owner, PlayerSnapshot snapshot, int enemies, int teammates, Kit kit) {
            this.owner = owner;
            this.snapshot = snapshot;
            this.enemiesRequested = enemies;
            this.teammatesRequested = teammates;
            this.kit = kit;
        }
    }

    private static final class PlayerSnapshot {
        private final Location location;
        private final ItemStack[] contents;
        private final ItemStack[] armor;
        private final ItemStack[] extra;
        private final GameMode gameMode;
        private final double health;
        private final int foodLevel;
        private final float saturation;
        private final int totalExperience;
        private final int level;
        private final float exp;

        private PlayerSnapshot(Player player) {
            this.location = player.getLocation().clone();
            this.contents = cloneArray(player.getInventory().getContents());
            this.armor = cloneArray(player.getInventory().getArmorContents());
            this.extra = cloneArray(player.getInventory().getExtraContents());
            this.gameMode = player.getGameMode();
            this.health = player.getHealth();
            this.foodLevel = player.getFoodLevel();
            this.saturation = player.getSaturation();
            this.totalExperience = player.getTotalExperience();
            this.level = player.getLevel();
            this.exp = player.getExp();
        }

        private static ItemStack[] cloneArray(ItemStack[] original) {
            ItemStack[] copy = new ItemStack[original.length];
            for (int i = 0; i < original.length; i++) {
                copy[i] = original[i] == null ? null : original[i].clone();
            }
            return copy;
        }
    }
}
