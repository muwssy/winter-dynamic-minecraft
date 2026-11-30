package dev.winterdynamic;

import org.bukkit.GameMode;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Lightable;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;

/**
 * Холод во время снежной бури.
 * - На улице греет только огонь рядом (радиус 5).
 * - Под навесом (крыша, но меньше 3 стен) греет любой источник тепла или света рядом (радиус 5).
 * - В помещении (крыша и минимум 3 стены) греет источник внутри того же дома,
 *   до заданного расстояния по воздуху (по умолчанию 12). Через стены и наружу тепло не идёт.
 * - Кожаная броня: каждая часть даёт одно очко. Больше очков — реже урон и меньше его.
 */
public final class ColdManager {

    /** Интервал урона в секундах по числу очков 0..4 (1, 2, 3, 5, 10). */
    private static final int[] INTERVAL = {1, 2, 3, 5, 10};

    private static final Set<Material> FIRE_ALWAYS = EnumSet.of(Material.FIRE, Material.SOUL_FIRE, Material.LAVA);
    private static final Set<Material> FIRE_IF_LIT = EnumSet.of(
            Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.FURNACE, Material.BLAST_FURNACE, Material.SMOKER);
    private static final Set<Material> LIGHT_ALWAYS = EnumSet.of(
            Material.TORCH, Material.WALL_TORCH, Material.SOUL_TORCH, Material.SOUL_WALL_TORCH,
            Material.REDSTONE_TORCH, Material.REDSTONE_WALL_TORCH, Material.LANTERN, Material.SOUL_LANTERN,
            Material.GLOWSTONE, Material.SEA_LANTERN, Material.SHROOMLIGHT);
    private static final Set<Material> LIGHT_IF_LIT = EnumSet.of(Material.REDSTONE_LAMP);

    private static final int[][] HORIZONTAL = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] NEIGHBORS = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    private final WeatherManager weather;
    private final boolean enabled;
    private final boolean onlyBlizzard;
    private final int outdoorRadius;
    private final int roomRadius;
    private final int roomRay;
    private final boolean slowness;

    private int cycle; // общий счётчик секунд холода

    ColdManager(WinterDynamic plugin, WeatherManager weather) {
        this.weather = weather;
        var cfg = plugin.getConfig();
        this.enabled = cfg.getBoolean("cold.enabled", true);
        this.onlyBlizzard = cfg.getBoolean("cold.only-blizzard", true);
        this.outdoorRadius = cfg.getInt("cold.outdoor-radius", 5);
        this.roomRadius = cfg.getInt("cold.room-heat-radius", 12);
        this.roomRay = cfg.getInt("cold.room-wall-ray", 10);
        this.slowness = cfg.getBoolean("cold.slowness-with-few-pieces", true);
    }

    /** Вызывается раз в секунду. */
    public void tickSecond() {
        if (!enabled) return;
        if (onlyBlizzard && weather.getMode() != WeatherManager.Mode.BLIZZARD) return;

        cycle++;
        for (Player p : weather.getWorld().getPlayers()) {
            if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) continue;
            process(p);
        }
    }

    private void process(Player p) {
        World w = weather.getWorld();
        var loc = p.getLocation();
        int bx = loc.getBlockX();
        int by = loc.getBlockY();   // клетка, в которой стоят ноги
        int bz = loc.getBlockZ();

        boolean outside = surface(w, bx, bz) < by;
        int pieces = leatherPieces(p.getInventory());

        String place;
        boolean warm;
        if (outside) {
            place = "На улице";
            warm = anyNear(w, bx, by, bz, outdoorRadius, this::isFire);
        } else if (wallCount(w, bx, by + 1, bz) >= 3) {
            place = "В помещении";
            warm = indoorWarm(w, bx, by, bz, roomRadius);
        } else {
            place = "Под навесом";
            warm = anyNear(w, bx, by, bz, outdoorRadius, this::isHeat);
        }

        if (warm) {
            p.sendActionBar(Component.text("🔥 Тепло", NamedTextColor.GOLD));
            return;
        }

        if (slowness && pieces <= 1) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 8 * 20,
                    outside ? 1 : 0, true, false, false));
        }

        if (cycle % INTERVAL[pieces] == 0) {
            p.damage(Math.max(0.5, 2.0 - 0.5 * pieces));
        }

        String label = outside ? "❄ На улице холодно"
                : place.equals("В помещении") ? "В помещении холодно"
                : "Под навесом холодно";
        p.sendActionBar(Component.text(label + " " + meter(pieces), NamedTextColor.AQUA));
    }

    // ---------- источники тепла ----------

    private boolean isFire(Block b) {
        Material t = b.getType();
        if (FIRE_ALWAYS.contains(t)) return true;
        return FIRE_IF_LIT.contains(t) && isLit(b);
    }

    private boolean isHeat(Block b) {
        if (isFire(b)) return true;
        Material t = b.getType();
        if (LIGHT_ALWAYS.contains(t)) return true;
        if (LIGHT_IF_LIT.contains(t) && isLit(b)) return true;
        return Tag.CANDLES.isTagged(t) && isLit(b);
    }

    private static boolean isLit(Block b) {
        return b.getBlockData() instanceof Lightable l && l.isLit();
    }

    private boolean anyNear(World w, int cx, int cy, int cz, int r, java.util.function.Predicate<Block> test) {
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (test.test(w.getBlockAt(cx + dx, cy + dy, cz + dz))) return true;
                }
            }
        }
        return false;
    }

    /** Поиск тепла внутри дома: обход по воздуху под крышей, не дальше depth шагов. */
    private boolean indoorWarm(World w, int sx, int sy, int sz, int depth) {
        record Node(int x, int y, int z, int d) {}
        var seen = new HashSet<Long>();
        var queue = new ArrayDeque<Node>();
        queue.add(new Node(sx, sy, sz, 0));
        seen.add(key(sx, sy, sz));

        while (!queue.isEmpty()) {
            Node n = queue.poll();
            if (n.d() >= depth) continue;
            for (int[] o : NEIGHBORS) {
                int nx = n.x() + o[0], ny = n.y() + o[1], nz = n.z() + o[2];
                Block nb = w.getBlockAt(nx, ny, nz);
                if (isHeat(nb)) return true;
                if (!passable(nb)) continue;                 // стена или пол
                if (surface(w, nx, nz) <= ny) continue;      // над клеткой нет крыши: это улица
                if (!seen.add(key(nx, ny, nz))) continue;
                queue.add(new Node(nx, ny, nz, n.d() + 1));
            }
        }
        return false;
    }

    /** Сколько из четырёх сторон на уровне глаз упирается в стену в пределах roomRay. */
    private int wallCount(World w, int x, int y, int z) {
        int walls = 0;
        for (int[] d : HORIZONTAL) {
            for (int i = 1; i <= roomRay; i++) {
                if (obstructed(w, x + d[0] * i, y, z + d[1] * i)) {
                    walls++;
                    break;
                }
            }
        }
        return walls;
    }

    /** Защита от холода: одна полоска и число частей брони из 4. */
    static String meter(int pieces) {
        return "▰ " + pieces + "/4";
    }

    // ---------- броня ----------

    private static int leatherPieces(PlayerInventory inv) {
        int n = 0;
        if (isType(inv.getHelmet(), Material.LEATHER_HELMET)) n++;
        if (isType(inv.getChestplate(), Material.LEATHER_CHESTPLATE)) n++;
        if (isType(inv.getLeggings(), Material.LEATHER_LEGGINGS)) n++;
        if (isType(inv.getBoots(), Material.LEATHER_BOOTS)) n++;
        return n;
    }

    private static boolean isType(ItemStack item, Material m) {
        return item != null && item.getType() == m;
    }

    // ---------- помощники ----------

    private static int surface(World w, int x, int z) {
        return w.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING);
    }

    private static boolean passable(Block b) {
        return b.isEmpty() || b.isPassable();
    }

    private static boolean obstructed(World w, int x, int y, int z) {
        return !passable(w.getBlockAt(x, y, z));
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) z & 0x3FFFFFFL) << 12 | ((long) y & 0xFFFL);
    }
}
