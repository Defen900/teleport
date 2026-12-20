package ru.example.teleportcrystal;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.EntityEffect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Кристалл телепортации (Folia).
 *  Shift + ПКМ  - поставить чекпоинт в текущей точке
 *  ПКМ          - вернуться на чекпоинт
 * Чекпоинт хранится в самом кристалле (PersistentDataContainer).
 */
public final class TeleportCrystal extends JavaPlugin implements Listener, CommandExecutor {

    private NamespacedKey crystalKey;
    private NamespacedKey pointKey;
    private final Map<UUID, Long> cooldowns = new ConcurrentHashMap<>();

    private long cooldownMs;
    private boolean consumeOnUse;
    private boolean totemAnimation;
    private boolean customModel;
    private Sound departSound;
    private Sound arriveSound;
    private NamespacedKey tempTotemKey;
    private boolean keepRecipe;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        cooldownMs = getConfig().getLong("cooldown-seconds", 10) * 1000L;
        consumeOnUse = getConfig().getBoolean("consume-on-use", true);
        totemAnimation = getConfig().getBoolean("totem-animation", true);
        customModel = getConfig().getBoolean("custom-model", true);
        keepRecipe = getConfig().getBoolean("enable-recipe", true);

        crystalKey = new NamespacedKey(this, "teleport_crystal");
        tempTotemKey = new NamespacedKey(this, "temp_totem");
        departSound = parseSound(getConfig().getString("sound-depart", "block.amethyst_block.resonate"), Sound.BLOCK_AMETHYST_BLOCK_RESONATE);
        arriveSound = parseSound(getConfig().getString("sound-arrive", "block.beacon.activate"), Sound.BLOCK_BEACON_ACTIVATE);
        pointKey = new NamespacedKey(this, "checkpoint");

        getServer().getPluginManager().registerEvents(this, this);
        var cmd = getCommand("tcgive");
        if (cmd != null) cmd.setExecutor(this);

        if (keepRecipe) registerRecipe();
    }

    private Sound parseSound(String name, Sound fallback) {
        try {
            Sound snd = Registry.SOUNDS.get(NamespacedKey.minecraft(name.toLowerCase().replace("minecraft:", "")));
            if (snd != null) return snd;
        } catch (Exception ignored) { }
        getLogger().warning("Неизвестный звук '" + name + "', использую стандартный");
        return fallback;
    }

    // ---------------------------------------------------------------- рецепт

    private void registerRecipe() {
        NamespacedKey recipeKey = new NamespacedKey(this, "teleport_crystal_recipe");
        ShapedRecipe recipe = new ShapedRecipe(recipeKey, createCrystal());
        recipe.shape("ADA", "ENE", "ADA");
        recipe.setIngredient('A', Material.AMETHYST_SHARD);
        recipe.setIngredient('D', Material.DIAMOND);
        recipe.setIngredient('E', Material.ECHO_SHARD);
        recipe.setIngredient('N', Material.NETHER_STAR);
        Bukkit.removeRecipe(recipeKey);
        Bukkit.addRecipe(recipe);
    }

    // ---------------------------------------------------------------- предмет

    private ItemStack createCrystal() {
        ItemStack item = new ItemStack(Material.AMETHYST_CLUSTER);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text("Кристалл телепортации", NamedTextColor.LIGHT_PURPLE)
                .decoration(TextDecoration.ITALIC, false));
        meta.setMaxStackSize(1);
        if (customModel) {
            // иконка из ресурспака (assets/teleportcrystal/...)
            meta.setItemModel(new NamespacedKey("teleportcrystal", "teleport_crystal"));
        }
        meta.setEnchantmentGlintOverride(true);
        meta.getPersistentDataContainer().set(crystalKey, PersistentDataType.BYTE, (byte) 1);
        meta.lore(loreFor(null));
        item.setItemMeta(meta);
        return item;
    }

    private List<Component> loreFor(Location point) {
        Component hint1 = Component.text("Shift + ПКМ - поставить чекпоинт", NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false);
        Component hint2 = Component.text("ПКМ - вернуться на чекпоинт (одноразовый)", NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false);
        Component state;
        if (point == null || point.getWorld() == null) {
            state = Component.text("Чекпоинт не установлен", NamedTextColor.RED)
                    .decoration(TextDecoration.ITALIC, false);
        } else {
            state = Component.text("Чекпоинт: " + point.getWorld().getName() + " "
                            + point.getBlockX() + ", " + point.getBlockY() + ", " + point.getBlockZ(),
                    NamedTextColor.GREEN).decoration(TextDecoration.ITALIC, false);
        }
        return List.of(state, Component.empty(), hint1, hint2);
    }

    private boolean isCrystal(ItemStack item) {
        if (item == null || item.getType() == Material.AIR || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(crystalKey, PersistentDataType.BYTE);
    }

    // ---------------------------------------------------------------- чекпоинт

    private void savePoint(ItemStack item, Location loc) {
        ItemMeta meta = item.getItemMeta();
        String data = loc.getWorld().getUID() + ";" + loc.getX() + ";" + loc.getY() + ";" + loc.getZ()
                + ";" + loc.getYaw() + ";" + loc.getPitch();
        meta.getPersistentDataContainer().set(pointKey, PersistentDataType.STRING, data);
        meta.lore(loreFor(loc));
        item.setItemMeta(meta);
    }

    /** null - если чекпоинта нет или мир не найден. */
    private Location readPoint(ItemStack item) {
        PersistentDataContainer pdc = item.getItemMeta().getPersistentDataContainer();
        String data = pdc.get(pointKey, PersistentDataType.STRING);
        if (data == null) return null;
        try {
            String[] p = data.split(";");
            World world = Bukkit.getWorld(UUID.fromString(p[0]));
            if (world == null) return null;
            return new Location(world,
                    Double.parseDouble(p[1]), Double.parseDouble(p[2]), Double.parseDouble(p[3]),
                    Float.parseFloat(p[4]), Float.parseFloat(p[5]));
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- события

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) return;

        Player player = event.getPlayer();
        ItemStack item = player.getInventory().getItemInMainHand();
        if (!isCrystal(item)) return;

        // не даём поставить кристалл как блок
        event.setCancelled(true);

        if (!player.hasPermission("teleportcrystal.use")) {
            player.sendMessage(Component.text("У вас нет прав использовать кристалл.", NamedTextColor.RED));
            return;
        }

        if (player.isSneaking()) {
            Location loc = player.getLocation();
            savePoint(item, loc);
            player.getInventory().setItemInMainHand(item);
            player.sendMessage(Component.text("Чекпоинт установлен: ", NamedTextColor.GREEN)
                    .append(Component.text(loc.getBlockX() + ", " + loc.getBlockY() + ", " + loc.getBlockZ(),
                            NamedTextColor.WHITE)));
            player.playSound(loc, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1.2f);
            player.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, loc.clone().add(0, 1, 0), 15, 0.4, 0.6, 0.4, 0);
            return;
        }

        Location target = readPoint(item);
        if (target == null) {
            player.sendMessage(Component.text("Чекпоинт не установлен. Нажмите Shift + ПКМ.", NamedTextColor.RED));
            return;
        }

        long now = System.currentTimeMillis();
        Long last = cooldowns.get(player.getUniqueId());
        if (last != null && now - last < cooldownMs) {
            long left = (cooldownMs - (now - last) + 999) / 1000;
            player.sendMessage(Component.text("Кристалл перезаряжается: " + left + " сек.", NamedTextColor.YELLOW));
            return;
        }
        cooldowns.put(player.getUniqueId(), now);

        Location from = player.getLocation();
        from.getWorld().spawnParticle(Particle.PORTAL, from.clone().add(0, 1, 0), 40, 0.4, 0.8, 0.4, 0.2);
        from.getWorld().playSound(from, departSound, 1f, 1f);

        // Одноразовый: забираем кристалл сразу, при неудаче вернём
        final ItemStack spent = item.clone();
        if (consumeOnUse) {
            player.getInventory().setItemInMainHand(null);
        }

        // Folia: телепорт только асинхронно, после - работа в потоке региона игрока
        player.teleportAsync(target).thenAccept(success -> {
            player.getScheduler().run(this, task -> {
                if (!success) {
                    cooldowns.remove(player.getUniqueId());
                    if (consumeOnUse) {
                        player.getInventory().addItem(spent)
                                .values().forEach(i -> player.getWorld().dropItemNaturally(player.getLocation(), i));
                    }
                    player.sendMessage(Component.text("Не удалось телепортироваться.", NamedTextColor.RED));
                    return;
                }
                Location at = player.getLocation();
                at.getWorld().spawnParticle(Particle.PORTAL, at.clone().add(0, 1, 0), 40, 0.4, 0.8, 0.4, 0.2);
                at.getWorld().playSound(at, arriveSound, 1f, 1f);
                if (totemAnimation) playTotemAnimation(player);
                player.sendMessage(Component.text("Вы вернулись на чекпоинт.", NamedTextColor.LIGHT_PURPLE));
            }, null);
        });
    }

    /**
     * Клиент рисует в анимации тотем из руки игрока. Поэтому на пару тиков
     * кладём в пустую основную руку тотем с моделью кристалла и убираем его.
     */
    private void playTotemAnimation(Player player) {
        boolean swapped = false;
        if (customModel) {
            ItemStack totem = new ItemStack(Material.TOTEM_OF_UNDYING);
            ItemMeta meta = totem.getItemMeta();
            meta.setItemModel(new NamespacedKey("teleportcrystal", "teleport_crystal"));
            meta.getPersistentDataContainer().set(tempTotemKey, PersistentDataType.BYTE, (byte) 1);
            totem.setItemMeta(meta);
            var inv = player.getInventory();
            if (inv.getItemInMainHand().getType() == Material.AIR) {
                inv.setItemInMainHand(totem);
                swapped = true;
            } else if (inv.getItemInOffHand().getType() == Material.AIR) {
                inv.setItemInOffHand(totem);
                swapped = true;
            }
        }
        // даём клиенту время получить предмет в руке, потом запускаем анимацию
        player.getScheduler().runDelayed(this, t -> player.playEffect(EntityEffect.TOTEM_RESURRECT), null, swapped ? 4L : 1L);
        if (swapped) {
            player.getScheduler().runDelayed(this, t -> removeTempTotems(player), null, 20L);
        }
    }

    private void removeTempTotems(Player player) {
        var inv = player.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack it = inv.getItem(i);
            if (it != null && it.hasItemMeta()
                    && it.getItemMeta().getPersistentDataContainer().has(tempTotemKey, PersistentDataType.BYTE)) {
                inv.setItem(i, null);
            }
        }
        ItemStack off = inv.getItemInOffHand();
        if (off.hasItemMeta() && off.getItemMeta().getPersistentDataContainer().has(tempTotemKey, PersistentDataType.BYTE)) {
            inv.setItemInOffHand(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlace(BlockPlaceEvent event) {
        if (isCrystal(event.getItemInHand())) event.setCancelled(true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cooldowns.remove(event.getPlayer().getUniqueId());
        removeTempTotems(event.getPlayer());
    }

    @EventHandler(ignoreCancelled = true)
    public void onDropTemp(org.bukkit.event.player.PlayerDropItemEvent event) {
        ItemStack it = event.getItemDrop().getItemStack();
        if (it.hasItemMeta() && it.getItemMeta().getPersistentDataContainer().has(tempTotemKey, PersistentDataType.BYTE)) {
            event.getItemDrop().remove();
        }
    }

    // ---------------------------------------------------------------- команда

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Player target;
        if (args.length > 0) {
            target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                sender.sendMessage(Component.text("Игрок не найден.", NamedTextColor.RED));
                return true;
            }
        } else if (sender instanceof Player p) {
            target = p;
        } else {
            sender.sendMessage(Component.text("Использование: /tcgive <игрок>", NamedTextColor.RED));
            return true;
        }

        final Player finalTarget = target;
        // Folia: инвентарь меняем в потоке региона игрока
        finalTarget.getScheduler().run(this, task -> {
            var left = finalTarget.getInventory().addItem(createCrystal());
            left.values().forEach(i -> finalTarget.getWorld().dropItemNaturally(finalTarget.getLocation(), i));
        }, null);
        sender.sendMessage(Component.text("Кристалл телепортации выдан: " + target.getName(), NamedTextColor.GREEN));
        return true;
    }
}
