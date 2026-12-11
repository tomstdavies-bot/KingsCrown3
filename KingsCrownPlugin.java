package me.kingscrown;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class KingsCrownPlugin extends JavaPlugin implements Listener {

    private NamespacedKey crownKey;
    private final Set<UUID> wearing = new HashSet<>();
    // Dropped crown item -> its golden beam
    private final Map<UUID, BlockDisplay> beams = new HashMap<>();

    @Override
    public void onEnable() {
        crownKey = new NamespacedKey(this, "kings_crown");
        Bukkit.getPluginManager().registerEvents(this, this);

        for (World world : Bukkit.getWorlds()) {
            for (Item item : world.getEntitiesByClass(Item.class)) {
                if (isCrown(item.getItemStack())) track(item);
            }
        }

        Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (Player player : Bukkit.getOnlinePlayers()) refresh(player);
            updateBeams();
        }, 10L, 10L);
    }

    @Override
    public void onDisable() {
        for (Player player : Bukkit.getOnlinePlayers()) unmark(player);
        beams.values().forEach(Entity::remove);
        beams.clear();
    }

    // ---------- The crown ----------

    private ItemStack createCrown() {
        ItemStack item = new ItemStack(Material.GOLDEN_HELMET);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text("King's Crown", NamedTextColor.GOLD)
                .decorate(TextDecoration.BOLD)
                .decoration(TextDecoration.ITALIC, false));
        meta.setUnbreakable(true);
        // Curse of Binding stops it being taken off or swapped in survival
        meta.addEnchant(Enchantment.BINDING_CURSE, 1, true);
        meta.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_UNBREAKABLE);

        addModifier(meta, Attribute.ARMOR, "crown_armor", 2.0);
        addModifier(meta, Attribute.MAX_HEALTH, "crown_health", 10.0);            // 15 hearts total
        addModifier(meta, Attribute.KNOCKBACK_RESISTANCE, "crown_knockback", 0.2); // 20% less

        meta.getPersistentDataContainer().set(crownKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private void addModifier(ItemMeta meta, Attribute attribute, String name, double amount) {
        meta.addAttributeModifier(attribute, new AttributeModifier(new NamespacedKey(this, name),
                amount, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.HEAD));
    }

    private boolean isCrown(ItemStack item) {
        return item != null && item.getType() != Material.AIR && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(crownKey, PersistentDataType.BYTE);
    }

    private boolean isEmpty(ItemStack item) {
        return item == null || item.getType() == Material.AIR;
    }

    // Head if no helmet, otherwise inventory, otherwise the ground with a beam
    private void giveCrown(Player player, ItemStack crown) {
        if (isEmpty(player.getInventory().getHelmet())) {
            player.getInventory().setHelmet(crown);
        } else {
            stash(player, crown);
        }
        refresh(player);
    }

    private void stash(Player player, ItemStack crown) {
        player.getInventory().addItem(crown).values().forEach(left ->
                track(player.getWorld().dropItem(player.getLocation(), left)));
    }

    // ---------- Effects, glow, tab name ----------

    private void refresh(Player player) {
        if (!isCrown(player.getInventory().getHelmet())) {
            unmark(player);
            return;
        }
        wearing.add(player.getUniqueId());
        effect(player, PotionEffectType.STRENGTH, 0);
        effect(player, PotionEffectType.SPEED, 1);
        effect(player, PotionEffectType.FIRE_RESISTANCE, 0);
        effect(player, PotionEffectType.GLOWING, 0);
        team().addEntry(player.getName());
        player.playerListName(Component.text(player.getName(), NamedTextColor.GOLD));
    }

    private void effect(Player player, PotionEffectType type, int level) {
        player.addPotionEffect(new PotionEffect(type, 60, level, true, false, true));
    }

    private void unmark(Player player) {
        if (!wearing.remove(player.getUniqueId())) return;
        team().removeEntry(player.getName());
        player.playerListName(null);
    }

    private Team team() {
        var board = Bukkit.getScoreboardManager().getMainScoreboard();
        Team team = board.getTeam("kingscrown_gold");
        if (team == null) team = board.registerNewTeam("kingscrown_gold");
        team.color(NamedTextColor.GOLD);
        return team;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        unmark(event.getPlayer());
    }

    // ---------- Death ----------

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        Player killer = player.getKiller();
        boolean transfer = killer != null && !killer.equals(player);
        ItemStack crown = null;

        if (event.getKeepInventory()) {
            PlayerInventory inv = player.getInventory();
            for (int slot = 0; slot < inv.getSize(); slot++) {
                ItemStack item = inv.getItem(slot);
                if (!isCrown(item)) continue;
                crown = item.clone();
                if (transfer) inv.setItem(slot, null);
                break;
            }
        } else {
            for (ItemStack drop : event.getDrops()) {
                if (isCrown(drop)) {
                    crown = drop;
                    break;
                }
            }
        }
        if (crown == null) return;

        Bukkit.broadcast(Component.text("The King Has Fallen...", NamedTextColor.GOLD)
                .decorate(TextDecoration.BOLD));

        if (!event.getKeepInventory()) {
            event.getDrops().remove(crown);
            // No player killer: the owner keeps it, because it can't be dropped
            if (!transfer) event.getItemsToKeep().add(crown);
        }
        if (transfer) giveCrown(killer, crown);
    }

    // ---------- Can't drop, take off or store ----------

    @EventHandler(ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (isCrown(event.getItemDrop().getItemStack())) event.setCancelled(true);
    }

    private boolean isStorage(InventoryType type) {
        return type == InventoryType.ENDER_CHEST || type == InventoryType.SHULKER_BOX;
    }

    @EventHandler(ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        PlayerInventory inv = player.getInventory();
        ItemStack current = event.getCurrentItem();
        ItemStack cursor = event.getCursor();
        int button = event.getHotbarButton();
        ItemStack swapped = null;
        if (button >= 0) swapped = inv.getItem(button);
        else if (event.getClick().name().equals("SWAP_OFFHAND")) swapped = inv.getItemInOffHand();

        boolean block = event.getClickedInventory() == inv && event.getSlot() == 39 && isCrown(current);

        if (isStorage(event.getView().getTopInventory().getType())) {
            boolean top = event.getRawSlot() >= 0
                    && event.getRawSlot() < event.getView().getTopInventory().getSize();
            if (top && (isCrown(cursor) || isCrown(swapped))) block = true;
            if (!top && event.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY && isCrown(current)) block = true;
        }

        // Bundles would let it be smuggled into an ender chest
        if (isBundle(current) && (isCrown(cursor) || isCrown(swapped))) block = true;
        if (isBundle(cursor) && isCrown(current)) block = true;

        if (block) event.setCancelled(true);
    }

    private boolean isBundle(ItemStack item) {
        return item != null && item.getType().name().endsWith("BUNDLE");
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (!isCrown(event.getOldCursor())) return;
        if (!isStorage(event.getView().getTopInventory().getType())) return;
        int size = event.getView().getTopInventory().getSize();
        if (event.getRawSlots().stream().anyMatch(slot -> slot < size)) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onArmorStand(PlayerArmorStandManipulateEvent event) {
        if (isCrown(event.getPlayerItem())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onItemFrame(PlayerInteractEntityEvent event) {
        if (event.getRightClicked() instanceof ItemFrame
                && isCrown(event.getPlayer().getInventory().getItem(event.getHand()))) {
            event.setCancelled(true);
        }
    }

    // ---------- Crown on the ground ----------

    @EventHandler(ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!isCrown(event.getItem().getItemStack())) return;
        if (!(event.getEntity() instanceof Player player)) {
            event.setCancelled(true);
            return;
        }
        // Equip it straight away if they have no helmet
        Bukkit.getScheduler().runTask(this, () -> {
            if (!isEmpty(player.getInventory().getHelmet())) return;
            PlayerInventory inv = player.getInventory();
            for (int slot = 0; slot < 36; slot++) {
                ItemStack item = inv.getItem(slot);
                if (!isCrown(item)) continue;
                inv.setItem(slot, null);
                inv.setHelmet(item);
                refresh(player);
                return;
            }
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void onHopper(InventoryPickupItemEvent event) {
        if (isCrown(event.getItem().getItemStack())) event.setCancelled(true);
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) {
            if (entity instanceof Item item && isCrown(item.getItemStack())) track(item);
        }
    }

    private void track(Item item) {
        item.setUnlimitedLifetime(true);
        item.setInvulnerable(true);
        item.setGlowing(true);
        if (beams.containsKey(item.getUniqueId())) return;

        BlockDisplay beam = item.getWorld().spawn(beamLocation(item), BlockDisplay.class, display -> {
            display.setBlock(Material.YELLOW_STAINED_GLASS.createBlockData());
            display.setTransformation(new Transformation(new Vector3f(-0.15f, 0f, -0.15f),
                    new Quaternionf(), new Vector3f(0.3f, 200f, 0.3f), new Quaternionf()));
            display.setBrightness(new Display.Brightness(15, 15));
            display.setViewRange(10f);
            display.setPersistent(false);
        });
        beams.put(item.getUniqueId(), beam);
    }

    private Location beamLocation(Item item) {
        Location location = item.getLocation();
        location.setYaw(0);
        location.setPitch(0);
        return location;
    }

    private void updateBeams() {
        var iterator = beams.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            Entity entity = Bukkit.getEntity(entry.getKey());
            if (entity instanceof Item item && item.isValid()) {
                entry.getValue().teleport(beamLocation(item));
            } else {
                entry.getValue().remove();
                iterator.remove();
            }
        }
    }

    // ---------- Command ----------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("kingscrown.admin")) {
            sender.sendMessage(Component.text("You don't have permission.", NamedTextColor.RED));
            return true;
        }
        if (args.length != 2 || !(args[0].equalsIgnoreCase("give") || args[0].equalsIgnoreCase("unequip"))) {
            sender.sendMessage("Usage: /kingscrown <give|unequip> <player>");
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage(Component.text("Player not found.", NamedTextColor.RED));
            return true;
        }

        if (args[0].equalsIgnoreCase("give")) {
            giveCrown(target, createCrown());
            sender.sendMessage(Component.text("Gave the King's Crown to " + target.getName() + ".", NamedTextColor.GOLD));
            return true;
        }

        ItemStack helmet = target.getInventory().getHelmet();
        if (!isCrown(helmet)) {
            sender.sendMessage(Component.text(target.getName() + " isn't wearing the crown.", NamedTextColor.RED));
            return true;
        }
        target.getInventory().setHelmet(null);
        unmark(target);
        stash(target, helmet);
        sender.sendMessage(Component.text("Unequipped the crown from " + target.getName() + ".", NamedTextColor.GOLD));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return List.of("give", "unequip");
        if (args.length == 2) return Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
        return List.of();
    }
}
