package dev.rage;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.DyeColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRiptideEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/**
 * RagePlugin: меню /rage со 100 читами. Открывается ТОЛЬКО у операторов (OP).
 * Проверка OP делается при открытии, при каждом клике и каждые 5 тиков (при снятии OP всё отключается).
 */
public final class RagePlugin extends JavaPlugin implements Listener, CommandExecutor {

    // ------------------------------------------------------------------ модель

    record Feature(String id, String name, Material icon, String desc, boolean toggle,
                   Consumer<Player> on, Consumer<Player> off, Consumer<Player> tick, boolean close) {}

    static final class Menu implements InventoryHolder {
        final int page;
        Inventory inv;
        Menu(int page) { this.page = page; }
        @Override public Inventory getInventory() { return inv; }
    }

    private static final int PER_PAGE = 45;

    private final List<Feature> features = new ArrayList<>();
    private final Map<String, Feature> byId = new HashMap<>();
    private final Map<UUID, Set<String>> active = new HashMap<>();
    private final Set<UUID> vanished = new HashSet<>();
    private NamespacedKey idKey;
    private NamespacedKey megaKey;
    private boolean inThorns = false;
    private boolean inVein = false;
    private final Map<UUID, Set<Location>> fakeBlocks = new HashMap<>();
    private final Map<UUID, Location> safeLoc = new HashMap<>();
    private final Map<UUID, Location> freecamLoc = new HashMap<>();
    private final Map<UUID, GameMode> freecamMode = new HashMap<>();
    private final Map<UUID, Set<UUID>> espGlowed = new HashMap<>();
    private int tickCount = 0;

    // ------------------------------------------------------------------ жизненный цикл

    @Override
    public void onEnable() {
        idKey = new NamespacedKey(this, "feature");
        megaKey = new NamespacedKey(this, "megamace");
        registerFeatures();
        registerMeteorFeatures();
        if (getCommand("rage") != null) getCommand("rage").setExecutor(this);
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, this::tickAll, 5L, 5L);
        getLogger().info("Загружено функций: " + features.size());
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) disableAll(p);
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] args) {
        if (!(s instanceof Player p)) {
            s.sendMessage("Команда только для игроков.");
            return true;
        }
        if (!p.isOp()) {
            p.sendMessage(t("Нет доступа: нужны права оператора (OP).", NamedTextColor.RED));
            return true;
        }
        open(p, 0);
        return true;
    }

    // ------------------------------------------------------------------ меню

    private static Component t(String s, NamedTextColor col) {
        return Component.text(s, col).decoration(TextDecoration.ITALIC, false);
    }

    private ItemStack named(Material m, String name, NamedTextColor col) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(t(name, col));
        it.setItemMeta(meta);
        return it;
    }

    private void open(Player p, int page) {
        int pages = (features.size() + PER_PAGE - 1) / PER_PAGE;
        page = Math.max(0, Math.min(page, pages - 1));
        Menu m = new Menu(page);
        Inventory inv = Bukkit.createInventory(m, 54,
                Component.text("RAGE MENU  " + (page + 1) + "/" + pages, NamedTextColor.DARK_RED, TextDecoration.BOLD));
        m.inv = inv;

        for (int i = 0; i < PER_PAGE; i++) {
            int idx = page * PER_PAGE + i;
            if (idx >= features.size()) break;
            inv.setItem(i, icon(p, features.get(idx)));
        }
        ItemStack filler = named(Material.GRAY_STAINED_GLASS_PANE, " ", NamedTextColor.GRAY);
        for (int s = 45; s < 54; s++) inv.setItem(s, filler);
        if (page > 0) inv.setItem(45, named(Material.ARROW, "← Назад", NamedTextColor.YELLOW));
        inv.setItem(47, named(Material.REDSTONE_BLOCK, "Выключить все читы", NamedTextColor.RED));
        inv.setItem(49, named(Material.BARRIER, "Закрыть", NamedTextColor.RED));
        if (page < pages - 1) inv.setItem(53, named(Material.ARROW, "Вперёд →", NamedTextColor.YELLOW));
        p.openInventory(inv);
    }

    private ItemStack icon(Player p, Feature f) {
        boolean on = f.toggle() && isOn(p, f.id());
        ItemStack it = new ItemStack(f.icon());
        ItemMeta meta = it.getItemMeta();
        meta.displayName(Component.text(f.name(), on ? NamedTextColor.GREEN : NamedTextColor.RED, TextDecoration.BOLD)
                .decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        lore.add(t(f.desc(), NamedTextColor.GRAY));
        lore.add(Component.empty());
        if (f.toggle()) {
            lore.add(on ? t("● ВКЛЮЧЕНО", NamedTextColor.GREEN) : t("○ выключено", NamedTextColor.DARK_GRAY));
        } else {
            lore.add(t("▶ Нажми, чтобы применить", NamedTextColor.YELLOW));
        }
        meta.lore(lore);
        meta.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, f.id());
        if (on) meta.setEnchantmentGlintOverride(true);
        it.setItemMeta(meta);
        return it;
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Menu m)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (!p.isOp()) { p.closeInventory(); return; }
        if (e.getClickedInventory() != e.getInventory()) return;

        int slot = e.getRawSlot();
        if (slot == 45 && m.page > 0) { open(p, m.page - 1); return; }
        if (slot == 53) { open(p, m.page + 1); return; }
        if (slot == 49) { p.closeInventory(); return; }
        if (slot == 47) { disableAll(p); open(p, m.page); return; }

        ItemStack it = e.getCurrentItem();
        if (it == null || !it.hasItemMeta()) return;
        String id = it.getItemMeta().getPersistentDataContainer().get(idKey, PersistentDataType.STRING);
        if (id == null) return;
        Feature f = byId.get(id);
        if (f == null) return;

        try {
            if (f.toggle()) {
                flip(p, f);
                e.getInventory().setItem(slot, icon(p, f));
                p.sendActionBar(Component.text(f.name() + (isOn(p, f.id()) ? " — ВКЛ" : " — ВЫКЛ"),
                        isOn(p, f.id()) ? NamedTextColor.GREEN : NamedTextColor.RED));
            } else {
                if (f.close()) p.closeInventory();
                f.on().accept(p);
                p.sendActionBar(Component.text(f.name() + " ✔", NamedTextColor.GOLD));
            }
        } catch (Exception ex) {
            p.sendMessage(t("Ошибка: " + ex.getMessage(), NamedTextColor.RED));
            getLogger().warning("Feature " + id + " failed: " + ex);
        }
    }

    // ------------------------------------------------------------------ состояние / тики

    private boolean isOn(Player p, String id) {
        Set<String> s = active.get(p.getUniqueId());
        return s != null && s.contains(id);
    }

    private void flip(Player p, Feature f) {
        Set<String> set = active.computeIfAbsent(p.getUniqueId(), k -> new HashSet<>());
        if (set.remove(f.id())) {
            if (f.off() != null) f.off().accept(p);
        } else {
            set.add(f.id());
            if (f.on() != null) f.on().accept(p);
        }
    }

    private void disableAll(Player p) {
        Set<String> set = active.remove(p.getUniqueId());
        if (set == null) return;
        for (String id : set) {
            Feature f = byId.get(id);
            if (f != null && f.off() != null) {
                try { f.off().accept(p); } catch (Exception ignored) { }
            }
        }
    }

    private void tickAll() {
        tickCount += 5;
        for (Player p : Bukkit.getOnlinePlayers()) {
            Set<String> set = active.get(p.getUniqueId());
            if (set == null || set.isEmpty()) continue;
            if (!p.isOp()) { disableAll(p); continue; } // сняли OP — читы выключаются
            for (String id : new ArrayList<>(set)) {
                Feature f = byId.get(id);
                if (f != null && f.tick() != null) {
                    try { f.tick().accept(p); } catch (Exception ignored) { }
                }
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        disableAll(e.getPlayer());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        for (UUID id : vanished) {
            Player v = Bukkit.getPlayer(id);
            if (v != null) e.getPlayer().hidePlayer(this, v);
        }
    }

    // ------------------------------------------------------------------ события читов

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        if (isOn(p, "god")) { e.setCancelled(true); return; }
        if (e.getCause() == EntityDamageEvent.DamageCause.FALL && isOn(p, "nofall")) e.setCancelled(true);
    }

    @EventHandler
    public void onFood(FoodLevelChangeEvent e) {
        if (e.getEntity() instanceof Player p && isOn(p, "nohunger")) {
            e.setCancelled(true);
            p.setFoodLevel(20);
            p.setSaturation(20f);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        // шипы: бьют обидчика в ответ
        if (!inThorns && e.getEntity() instanceof Player victimPlayer && isOn(victimPlayer, "thorns")
                && e.getDamager() instanceof LivingEntity attacker && attacker != victimPlayer) {
            inThorns = true;
            try {
                attacker.damage(Math.max(6.0, e.getDamage() * 2), victimPlayer);
            } finally {
                inThorns = false;
            }
        }

        Player atk = null;
        if (e.getDamager() instanceof Player direct) atk = direct;
        else if (e.getDamager() instanceof Projectile proj && proj.getShooter() instanceof Player shooter) atk = shooter;
        if (atk == null || !atk.isOp() || !(e.getEntity() instanceof LivingEntity v)) return;

        // Мега-булава: убивает с 1 удара + золото-белые эффекты
        if (e.getDamager() == atk && isMegaMace(atk.getInventory().getItemInMainHand())) {
            e.setDamage(100000);
            megaFx(v.getLocation().add(0, v.getHeight() / 2, 0));
        }
        if (e.getDamager() == atk && isOn(atk, "crits") && atk.getFallDistance() <= 0f) {
            e.setDamage(e.getDamage() * 1.5);
            v.getWorld().spawnParticle(Particle.CRIT, v.getLocation().add(0, 1, 0), 15, 0.3, 0.4, 0.3, 0.2);
        }
        if (isOn(atk, "onehit")) e.setDamage(100000);
        if (isOn(atk, "lightninghit")) v.getWorld().strikeLightning(v.getLocation());
        if (isOn(atk, "firehit")) v.setFireTicks(200);
        if (isOn(atk, "freezehit")) v.setFreezeTicks(400);
        if (isOn(atk, "poisonhit")) v.addPotionEffect(new PotionEffect(PotionEffectType.POISON, 200, 2));
        if (isOn(atk, "witherhit")) v.addPotionEffect(new PotionEffect(PotionEffectType.WITHER, 200, 2));
        if (isOn(atk, "launchhit")) v.setVelocity(new Vector(0, 2, 0));
        if (isOn(atk, "vampire")) {
            AttributeInstance max = atk.getAttribute(Attribute.MAX_HEALTH);
            if (max != null) atk.setHealth(Math.min(max.getValue(), atk.getHealth() + 4));
        }
        if (isOn(atk, "explosivehit")) v.getWorld().createExplosion(v.getLocation(), 2.5f, false, false, atk);
        if (isOn(atk, "knockbackhit")) {
            Vector dir = atk.getLocation().getDirection();
            dir.setY(0);
            if (dir.lengthSquared() > 0.0001) {
                dir.normalize().multiply(3).setY(0.6);
                v.setVelocity(dir);
            }
        }
    }

    @EventHandler
    public void onBlockDamage(BlockDamageEvent e) {
        Player p = e.getPlayer();
        if (isOn(p, "autotool")) {
            PlayerInventory inv = p.getInventory();
            Block b = e.getBlock();
            int best = inv.getHeldItemSlot();
            float bestSpeed = b.getDestroySpeed(inv.getItemInMainHand());
            for (int i = 0; i < 9; i++) {
                ItemStack it = inv.getItem(i);
                float sp = b.getDestroySpeed(it == null ? new ItemStack(Material.AIR) : it);
                if (sp > bestSpeed) { bestSpeed = sp; best = i; }
            }
            inv.setHeldItemSlot(best);
        }
        if (isOn(p, "instamine")) e.setInstaBreak(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (!isOn(p, "autopickup") || p.getGameMode() == GameMode.CREATIVE) return;
        e.setDropItems(false);
        boolean dbl = isOn(p, "doubledrops");
        for (ItemStack d : e.getBlock().getDrops(p.getInventory().getItemInMainHand(), p)) {
            give(p, d);
            if (dbl) give(p, d.clone());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrop(BlockDropItemEvent e) {
        if (!isOn(e.getPlayer(), "doubledrops")) return;
        for (Item item : e.getItems()) {
            ItemStack s = item.getItemStack();
            s.setAmount(Math.min(s.getMaxStackSize(), s.getAmount() * 2));
            item.setItemStack(s);
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        if (!p.isOp()) return;
        Material m = p.getInventory().getItemInMainHand().getType();
        Location eye = p.getEyeLocation();
        World w = p.getWorld();
        ThreadLocalRandom r = ThreadLocalRandom.current();

        if (m == Material.BLAZE_ROD && isOn(p, "fireballwand")) {
            e.setCancelled(true);
            LargeFireball f = p.launchProjectile(LargeFireball.class);
            f.setDirection(eye.getDirection());
            f.setYield(3f);
            f.setIsIncendiary(false);
        } else if (m == Material.STICK && isOn(p, "lightningwand")) {
            e.setCancelled(true);
            w.strikeLightning(lookTarget(p, 120));
        } else if (m == Material.GUNPOWDER && isOn(p, "tntcannon")) {
            e.setCancelled(true);
            Vector dir = eye.getDirection();
            w.spawn(eye.clone().add(dir), TNTPrimed.class, tnt -> {
                tnt.setFuseTicks(40);
                tnt.setVelocity(dir.clone().multiply(2));
            });
        } else if (m == Material.FEATHER && isOn(p, "arrowrain")) {
            e.setCancelled(true);
            Location t = lookTarget(p, 100);
            for (int i = 0; i < 25; i++) {
                Location at = t.clone().add(r.nextDouble(-4, 4), 25, r.nextDouble(-4, 4));
                w.spawn(at, Arrow.class, a -> {
                    a.setVelocity(new Vector(0, -3, 0));
                    a.setShooter(p);
                    a.setCritical(true);
                    a.setPickupStatus(AbstractArrow.PickupStatus.CREATIVE_ONLY);
                });
            }
        } else if (m == Material.NETHER_STAR && isOn(p, "witherskull")) {
            e.setCancelled(true);
            WitherSkull s = p.launchProjectile(WitherSkull.class);
            s.setDirection(eye.getDirection());
            s.setCharged(true);
        } else if (m == Material.FIRE_CHARGE && isOn(p, "meteorwand")) {
            e.setCancelled(true);
            Location t = lookTarget(p, 100);
            for (int i = 0; i < 6; i++) {
                Location at = t.clone().add(r.nextDouble(-8, 8), 40, r.nextDouble(-8, 8));
                w.spawn(at, LargeFireball.class, f -> {
                    f.setDirection(new Vector(0, -1, 0));
                    f.setYield(3f);
                    f.setShooter(p);
                });
            }
        } else if (m == Material.COMPASS && isOn(p, "clicktp")) {
            e.setCancelled(true);
            tpLook(p, 100);
        }
    }

    // ------------------------------------------------------------------ события функций из Meteor

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        Set<String> set = active.get(p.getUniqueId());
        if (set == null || set.isEmpty() || !p.isOp()) return;
        Location from = e.getFrom();
        Location to = e.getTo();
        if (to == null) return;
        boolean movedXZ = from.getX() != to.getX() || from.getZ() != to.getZ();

        if (set.contains("longjump") && movedXZ) {
            double dy = to.getY() - from.getY();
            if (dy > 0.41 && dy < 0.43) {
                Vector d = p.getLocation().getDirection();
                d.setY(0);
                if (d.lengthSqu
