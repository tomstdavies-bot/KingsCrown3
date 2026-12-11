package me.kingscrown;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import org.bukkit.ChatColor;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class KingsCrownPlugin extends JavaPlugin implements Listener {

    private NamespacedKey crownKey;
    private NamespacedKey recipeKey;

    private int strengthAmp;
    private int speedAmp;
    private int fireResAmp;
    private double bonusHearts;
    private boolean glowEnabled;
    private boolean lockOnHead;
    private boolean keepOnDeath;
    private boolean transferToKiller;
    private boolean blockEnderChest;

    // Crowns taken out of death drops, waiting to be given back on respawn
    private final Map<UUID, ItemStack> pendingCrowns = new HashMap<>();

    // Players currently wearing the crown -> name of the team they were on before ("" = none)
    private final Map<UUID, String> wearing = new HashMap<>();
    private Team glowTeam;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        crownKey = new NamespacedKey(this, "kings_crown");
        recipeKey = new NamespacedKey(this, "kings_crown_recipe");

        loadSettings();
        registerRecipe();

        Bukkit.getPluginManager().registerEvents(this, this);

        // Re-apply effects every second while the crown is worn.
        // Effects last 3 seconds and are refreshed, so they vanish quickly after the crown is removed.
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (isCrown(player.getInventory().getHelmet())) {
                    markWorn(player);
                    applyEffects(player);
                } else if (wearing.containsKey(player.getUniqueId())) {
                    unmarkWorn(player);
                }
            }
        }, 20L, 20L);

        getLogger().info("King's Crown enabled.");
    }

    @Override
    public void onDisable() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            unmarkWorn(player);
        }
        Bukkit.removeRecipe(recipeKey);
    }

    private void loadSettings() {
        strengthAmp = getConfig().getInt("effects.strength", 0);
        speedAmp = getConfig().getInt("effects.speed", 1);
        fireResAmp = getConfig().getInt("effects.fire-resistance", 0);
        bonusHearts = getConfig().getDouble("bonus-hearts", 5.0);
        glowEnabled = getConfig().getBoolean("yellow-glow", true);
        lockOnHead = getConfig().getBoolean("lock-on-head", true);
        keepOnDeath = getConfig().getBoolean("keep-on-death", true);
        transferToKiller = getConfig().getBoolean("transfer-to-killer", true);
        blockEnderChest = getConfig().getBoolean("block-ender-chests", true);
    }

    // ---------- No ender chests ----------

    @EventHandler(ignoreCancelled = true)
    public void onEnderChestClick(InventoryClickEvent event) {
        if (!blockEnderChest) return;
        if (event.getView().getTopInventory().getType() != InventoryType.ENDER_CHEST) return;
        if (!(event.getWhoClicked() instanceof Player player)) return;

        boolean clickedTop = event.getClickedInventory() != null
                && event.getClickedInventory().getType() == InventoryType.ENDER_CHEST;
        boolean blocked = false;

        // Placing the crown from the cursor into the ender chest
        if (clickedTop && isCrown(event.getCursor())) blocked = true;

        // Shift-clicking the crown from the player inventory into the ender chest
        if (!clickedTop && event.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY
                && isCrown(event.getCurrentItem())) blocked = true;

        // Number key / offhand swap pulling the crown into an ender chest slot
        if (clickedTop && (event.getAction() == InventoryAction.HOTBAR_SWAP
                || event.getAction() == InventoryAction.HOTBAR_MOVE_AND_READD)) {
            int button = event.getHotbarButton();
            ItemStack swapped = button >= 0 ? player.getInventory().getItem(button)
                    : player.getInventory().getItemInOffHand();
            if (isCrown(swapped)) blocked = true;
        }

        if (blocked) {
            event.setCancelled(true);
            player.sendMessage(Component.text("The King's Crown can't be stored in an ender chest.")
                    .color(net.kyori.adventure.text.format.NamedTextColor.RED));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onEnderChestDrag(InventoryDragEvent event) {
        if (!blockEnderChest) return;
        if (event.getView().getTopInventory().getType() != InventoryType.ENDER_CHEST) return;
        if (!isCrown(event.getOldCursor())) return;

        int topSize = event.getView().getTopInventory().getSize();
        for (int rawSlot : event.getRawSlots()) {
            if (rawSlot < topSize) {
                event.setCancelled(true);
                return;
            }
        }
    }

    // ---------- Locked on head ----------

    @EventHandler(ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!lockOnHead) return;
        if (!(event.getWhoClicked() instanceof Player player)) return;

        PlayerInventory inv = player.getInventory();
        if (!isCrown(inv.getHelmet())) return;

        // Clicking the helmet slot itself (pick up, swap, shift-click, number key, drop key, ...)
        if (event.getClickedInventory() == inv && event.getSlot() == 39) {
            event.setCancelled(true);
            return;
        }

        // Double-click "collect to cursor" must not pull the worn crown out of the slot.
        if (event.getAction() == InventoryAction.COLLECT_TO_CURSOR && isCrown(event.getCursor())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        Player killer = player.getKiller();

        // A player killed the wearer: the crown goes straight to the killer.
        if (transferToKiller && killer != null && !killer.equals(player)) {
            ItemStack crown = null;
            if (event.getKeepInventory()) {
                ItemStack helmet = player.getInventory().getHelmet();
                if (isCrown(helmet)) {
                    crown = helmet;
                    player.getInventory().setHelmet(null);
                }
            } else {
                var drops = event.getDrops().iterator();
                while (drops.hasNext()) {
                    ItemStack drop = drops.next();
                    if (isCrown(drop)) {
                        crown = drop;
                        drops.remove();
                        break;
                    }
                }
            }
            if (crown != null) {
                giveToKiller(killer, crown);
                return;
            }
        }

        if (!lockOnHead || !keepOnDeath) return;
        // With keepInventory the crown never leaves the head, so there is nothing to do.
        if (event.getKeepInventory()) return;

        ItemStack kept = null;
        var it = event.getDrops().iterator();
        while (it.hasNext()) {
            ItemStack drop = it.next();
            if (isCrown(drop)) {
                kept = drop;
                it.remove();
                break;
            }
        }
        if (kept != null) {
            pendingCrowns.put(player.getUniqueId(), kept);
        }
    }

    /**
     * Puts the crown on the killer's head. If they already wear a crown, it goes into their
     * inventory instead. A different helmet they were wearing is moved to their inventory.
     * Anything that doesn't fit is dropped on the ground at their feet.
     */
    private void giveToKiller(Player killer, ItemStack crown) {
        PlayerInventory inv = killer.getInventory();
        ItemStack helmet = inv.getHelmet();

        if (isCrown(helmet)) {
            // Already wearing a crown -> new one goes to the inventory (or the ground if full).
            addOrDrop(killer, crown);
        } else {
            if (helmet != null && helmet.getType() != Material.AIR) {
                // Move their current helmet out of the way first.
                inv.setHelmet(null);
                addOrDrop(killer, helmet);
            }
            inv.setHelmet(crown);
        }

        killer.sendMessage(Component.text("You took the King's Crown!")
                .color(net.kyori.adventure.text.format.NamedTextColor.GOLD));
    }

    private void addOrDrop(Player player, ItemStack item) {
        player.getInventory().addItem(item).values()
                .forEach(i -> player.getWorld().dropItemNaturally(player.getLocation(), i));
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        ItemStack crown = pendingCrowns.remove(player.getUniqueId());
        if (crown == null) return;

        Bukkit.getScheduler().runTask(this, () -> {
            PlayerInventory inv = player.getInventory();
            ItemStack helmet = inv.getHelmet();
            if (helmet == null || helmet.getType() == Material.AIR) {
                inv.setHelmet(crown);
            } else {
                inv.addItem(crown).values()
                        .forEach(i -> player.getWorld().dropItemNaturally(player.getLocation(), i));
            }
        });
    }

    // ---------- Yellow glow ----------

    private Team getGlowTeam() {
        if (glowTeam == null) {
            Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
            glowTeam = board.getTeam("kingscrown_glow");
            if (glowTeam == null) {
                glowTeam = board.registerNewTeam("kingscrown_glow");
            }
            glowTeam.setColor(ChatColor.YELLOW);
        }
        return glowTeam;
    }

    private void markWorn(Player player) {
        if (wearing.containsKey(player.getUniqueId())) return;

        String previous = "";
        if (glowEnabled) {
            Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
            Team current = board.getEntryTeam(player.getName());
            if (current != null) previous = current.getName();
            getGlowTeam().addEntry(player.getName());
        }
        wearing.put(player.getUniqueId(), previous);
    }

    private void unmarkWorn(Player player) {
        String previous = wearing.remove(player.getUniqueId());
        if (previous == null) return;

        player.removePotionEffect(PotionEffectType.GLOWING);

        Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
        Team current = board.getEntryTeam(player.getName());
        if (current != null && current.getName().equals("kingscrown_glow")) {
            current.removeEntry(player.getName());
            if (!previous.isEmpty()) {
                Team old = board.getTeam(previous);
                if (old != null) old.addEntry(player.getName());
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        unmarkWorn(event.getPlayer());
    }

    // ---------- Crown item ----------

    public ItemStack createCrown() {
        ItemStack item = new ItemStack(Material.GOLDEN_HELMET);
        ItemMeta meta = item.getItemMeta();

        String name = getConfig().getString("display-name", "&6&lKing's Crown");
        meta.displayName(LegacyComponentSerializer.legacyAmpersand().deserialize(name)
                .decoration(TextDecoration.ITALIC, false));

        List<Component> lore = new ArrayList<>();
        lore.add(Component.text("Worn by the one true king.")
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.empty());
        lore.add(LegacyComponentSerializer.legacyAmpersand().deserialize("&7While worn:")
                .decoration(TextDecoration.ITALIC, false));
        lore.add(LegacyComponentSerializer.legacyAmpersand().deserialize("&c+ Strength " + roman(strengthAmp + 1))
                .decoration(TextDecoration.ITALIC, false));
        lore.add(LegacyComponentSerializer.legacyAmpersand().deserialize("&b+ Speed " + roman(speedAmp + 1))
                .decoration(TextDecoration.ITALIC, false));
        lore.add(LegacyComponentSerializer.legacyAmpersand().deserialize("&6+ Fire Resistance " + roman(fireResAmp + 1))
                .decoration(TextDecoration.ITALIC, false));
        lore.add(LegacyComponentSerializer.legacyAmpersand().deserialize("&d+ " + trimNumber(bonusHearts) + " Hearts")
                .decoration(TextDecoration.ITALIC, false));
        lore.add(LegacyComponentSerializer.legacyAmpersand().deserialize("&9Unbreakable")
                .decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);

        // Bonus hearts: 1 heart = 2 max health. Applies only while the crown is in the head slot,
        // and stacks with Health Boost, other gear and other plugins' modifiers.
        if (bonusHearts > 0) {
            meta.addAttributeModifier(Attribute.MAX_HEALTH, new AttributeModifier(
                    new NamespacedKey(this, "crown_bonus_hearts"),
                    bonusHearts * 2.0,
                    AttributeModifier.Operation.ADD_NUMBER,
                    EquipmentSlotGroup.HEAD));
        }

        meta.setUnbreakable(true);
        meta.addItemFlags(ItemFlag.HIDE_UNBREAKABLE, ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);

        // Optional: make it look like the Strength SMP crown via a resource-pack item model.
        String model = getConfig().getString("item-model", "");
        if (model != null && !model.isBlank()) {
            NamespacedKey modelKey = NamespacedKey.fromString(model.trim());
            if (modelKey != null) {
                meta.setItemModel(modelKey);
            } else {
                getLogger().warning("Invalid item-model in config.yml: " + model);
            }
        }

        meta.getPersistentDataContainer().set(crownKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    public boolean isCrown(ItemStack item) {
        if (item == null || item.getType() == Material.AIR || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(crownKey, PersistentDataType.BYTE);
    }

    private void applyEffects(Player player) {
        // 60 ticks, refreshed every 20 -> permanent while worn. No particles, no icon spam.
        player.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, 60, strengthAmp, true, false, true));
        player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 60, speedAmp, true, false, true));
        player.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, 60, fireResAmp, true, false, true));
        if (glowEnabled) {
            player.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 60, 0, true, false, false));
        }
    }

    private String trimNumber(double d) {
        return d == Math.floor(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    private String roman(int n) {
        return switch (n) {
            case 1 -> "I";
            case 2 -> "II";
            case 3 -> "III";
            case 4 -> "IV";
            case 5 -> "V";
            default -> String.valueOf(n);
        };
    }

    // ---------- Recipe ----------

    private void registerRecipe() {
        Bukkit.removeRecipe(recipeKey);
        if (!getConfig().getBoolean("craft-enabled", true)) return;

        ShapedRecipe recipe = new ShapedRecipe(recipeKey, createCrown());
        recipe.shape("GNG", "GDG");
        recipe.setIngredient('G', Material.GOLD_BLOCK);
        recipe.setIngredient('N', Material.NETHER_STAR);
        recipe.setIngredient('D', Material.DIAMOND_BLOCK);
        Bukkit.addRecipe(recipe);
    }

    @EventHandler
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        Recipe recipe = event.getRecipe();
        if (!(recipe instanceof ShapedRecipe shaped)) return;
        if (!shaped.getKey().equals(recipeKey)) return;

        boolean allowed = event.getViewers().stream()
                .allMatch(v -> v.hasPermission("kingscrown.craft"));
        if (!allowed) {
            event.getInventory().setResult(null);
        }
    }

    // ---------- Command ----------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("kingscrown.give")) {
                sender.sendMessage(Component.text("You don't have permission.").color(net.kyori.adventure.text.format.NamedTextColor.RED));
                return true;
            }
            reloadConfig();
            loadSettings();
            registerRecipe();
            sender.sendMessage(Component.text("King's Crown config reloaded.").color(net.kyori.adventure.text.format.NamedTextColor.GREEN));
            return true;
        }

        if (args.length >= 1 && (args[0].equalsIgnoreCase("remove") || args[0].equalsIgnoreCase("unequip"))) {
            if (!sender.hasPermission("kingscrown.give")) {
                sender.sendMessage(Component.text("You don't have permission.").color(net.kyori.adventure.text.format.NamedTextColor.RED));
                return true;
            }

            Player target;
            if (args.length >= 2) {
                target = Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    sender.sendMessage(Component.text("Player not found.").color(net.kyori.adventure.text.format.NamedTextColor.RED));
                    return true;
                }
            } else if (sender instanceof Player p) {
                target = p;
            } else {
                sender.sendMessage("Usage: /kingscrown remove <player>");
                return true;
            }

            ItemStack helmet = target.getInventory().getHelmet();
            if (!isCrown(helmet)) {
                sender.sendMessage(Component.text(target.getName() + " isn't wearing the crown.")
                        .color(net.kyori.adventure.text.format.NamedTextColor.RED));
                return true;
            }

            target.getInventory().setHelmet(null);
            unmarkWorn(target);
            target.getInventory().addItem(helmet).values()
                    .forEach(i -> target.getWorld().dropItemNaturally(target.getLocation(), i));
            sender.sendMessage(Component.text("Took the King's Crown off " + target.getName() + ".")
                    .color(net.kyori.adventure.text.format.NamedTextColor.GOLD));
            return true;
        }

        if (args.length >= 1 && args[0].equalsIgnoreCase("give")) {
            if (!sender.hasPermission("kingscrown.give")) {
                sender.sendMessage(Component.text("You don't have permission.").color(net.kyori.adventure.text.format.NamedTextColor.RED));
                return true;
            }

            Player target;
            if (args.length >= 2) {
                target = Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    sender.sendMessage(Component.text("Player not found.").color(net.kyori.adventure.text.format.NamedTextColor.RED));
                    return true;
                }
            } else if (sender instanceof Player p) {
                target = p;
            } else {
                sender.sendMessage("Usage: /kingscrown give <player>");
                return true;
            }

            var leftover = target.getInventory().addItem(createCrown());
            leftover.values().forEach(i -> target.getWorld().dropItemNaturally(target.getLocation(), i));
            sender.sendMessage(Component.text("Gave the King's Crown to " + target.getName() + ".")
                    .color(net.kyori.adventure.text.format.NamedTextColor.GOLD));
            return true;
        }

        sender.sendMessage("Usage: /kingscrown give [player] | /kingscrown unequip [player] | /kingscrown reload");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return List.of("give", "remove", "unequip", "reload");
        if (args.length == 2 && (args[0].equalsIgnoreCase("give") || args[0].equalsIgnoreCase("remove")
                || args[0].equalsIgnoreCase("unequip"))) {
            return Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
        }
        return List.of();
    }
}
