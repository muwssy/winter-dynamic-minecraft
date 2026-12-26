package dev.winterdynamic;

import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.type.Snow;
import org.bukkit.entity.Player;
import org.bukkit.Tag;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Снег: случайные колонки вокруг игроков, снег у заборов и стен, заносы в бурю, оттепель.
 * Трубы удалены.
 */
public final class SnowManager {

    private static final Set<Material> NO_SNOW_BASE = EnumSet.of(
            Material.ICE, Material.PACKED_ICE, Material.BLUE_ICE, Material.FROSTED_ICE,
            Material.BARRIER, Material.POWDER_SNOW, Material.CACTUS, Material.MAGMA_BLOCK,
            Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.CAULDRON, Material.HOPPER,
            Material.CHEST, Material.ENDER_CHEST, Material.TRAPPED_CHEST, Material.END_ROD,
            Material.LIGHTNING_ROD, Material.LANTERN, Material.SOUL_LANTERN, Material.BELL,
            Material.SCAFFOLDING, Material.LADDER, Material.VINE, Material.COMPOSTER,
            Material.LECTERN, Material.ENCHANTING_TABLE, Material.BREWING_STAND,
            Material.FARMLAND, Material.DIRT_PATH, Material.GLASS_PANE, Material.IRON_BARS,
            Material.IRON_CHAIN, Material.FLOWER_POT, Material.CONDUIT, Material.GRINDSTONE,
            Material.STONECUTTER, Material.CAKE, Material.DAYLIGHT_DETECTOR, Material.COMPARATOR,
            Material.REPEATER, Material.REDSTONE_WIRE, Material.LEVER, Material.WATER, Material.LAVA
    );

    private static final List<Tag<Material>> NO_SNOW_BASE_TAGS = List.of(
            Tag.FENCES, Tag.FENCE_GATES, Tag.WALLS, Tag.STAIRS, Tag.SLABS, Tag.TRAPDOORS,
            Tag.DOORS, Tag.RAILS, Tag.BUTTONS, Tag.PRESSURE_PLATES, Tag.SIGNS, Tag.BEDS,
            Tag.CANDLES, Tag.WOOL_CARPETS, Tag.FLOWERS, Tag.SAPLINGS
    );

    private final WinterDynamic plugin;
    private final WeatherManager weather;
    private final Set<String> snowyBiomes;

    private final int normalRadius;
    private final int normalColumns;
    private final int bigRadius;
    private final int bigColumns;
    private final int thawRadius;
    private final int thawColumns;

    SnowManager(WinterDynamic plugin, WeatherManager weather) {
        this.plugin = plugin;
        this.weather = weather;
        var cfg = plugin.getConfig();
        this.snowyBiomes = Set.copyOf(cfg.getStringList("snow.snowy-biomes"));
        this.normalRadius = cfg.getInt("snow.normal.radius", 24);
        this.normalColumns = cfg.getInt("snow.normal.columns", 14);
        this.bigRadius = cfg.getInt("snow.big.radius", 28);
        this.bigColumns = cfg.getInt("snow.big.columns", 36);
        this.thawRadius = cfg.getInt("snow.thaw.radius", 24);
        this.thawColumns = cfg.getInt("snow.thaw.columns", 14);
    }

    /** Вызывается каждые 5 тиков. */
    public void step() {
        WeatherManager.Mode mode = weather.getMode();
        WeatherManager.Event event = weather.getActive();
        World world = weather.getWorld();

        for (Player p : world.getPlayers()) {
            Location c = p.getLocation();
            if (event == WeatherManager.Event.THAW) {
                scatter(world, c, thawRadius, thawColumns, Action.THAW, false);
            } else if (mode == WeatherManager.Mode.SNOW && event != WeatherManager.Event.SNOWFALL) {
                scatter(world, c, normalRadius, normalColumns, Action.SNOW, false);
            } else if ((mode == WeatherManager.Mode.SNOW && event == WeatherManager.Event.SNOWFALL)) {
                scatter(world, c, bigRadius, bigColumns, Action.SNOW, false);
            } else if (mode == WeatherManager.Mode.BLIZZARD) {
                scatter(world, c, bigRadius, bigColumns, Action.SNOW, true);
            }
        }
    }

    private enum Action { SNOW, THAW }

    private void scatter(World world, Location c, int radius, int columns, Action action, boolean blizzard) {
        var rnd = ThreadLocalRandom.current();
        int cx = c.getBlockX();
        int cz = c.getBlockZ();
        for (int i = 0; i < columns; i++) {
            int x = cx + rnd.nextInt(-radius, radius + 1);
            int z = cz + rnd.nextInt(-radius, radius + 1);
            // работаем только с уже загруженными чанками
            if (!world.isChunkLoaded(x >> 4, z >> 4)) continue;

            if (action == Action.THAW) {
                thawColumn(world, x, z);
            } else {
                placeColumn(world, x, z, blizzard);
            }
        }
    }

    // ---------- укладка снега ----------

    private void placeColumn(World w, int x, int z, boolean blizzard) {
        int y = surface(w, x, z) + 1;
        if (!validHeight(w, y - 1)) return;
        Material below = w.getBlockAt(x, y - 1, z).getType();

        // у забора или стены снег ложится вокруг, толще, чем в поле
        if (Tag.FENCES.isTagged(below) || Tag.WALLS.isTagged(below)) {
            int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (int[] d : dirs) {
                placeCore(w, x + d[0], z + d[1]);
                placeCore(w, x + d[0], z + d[1]);
            }
            return;
        }

        placeCore(w, x, z);

        // в метель у стен и препятствий копится больше снега
        if (blizzard && (obstructed(w, x + 1, y, z) || obstructed(w, x - 1, y, z)
                || obstructed(w, x, y, z + 1) || obstructed(w, x, y, z - 1))) {
            placeCore(w, x, z);
            placeCore(w, x, z);
        }
    }

    private void placeCore(World w, int x, int z) {
        // Соседняя колонка у границы чанка может лежать в незагруженном чанке.
        if (!w.isChunkLoaded(x >> 4, z >> 4)) return;
        int y = surface(w, x, z) + 1;

        // Полный слой снега попадает в heightmap: наращиваем этот слой,
        // а не создаём второй блок над ним.
        if (validHeight(w, y - 1) && w.getBlockAt(x, y - 1, z).getType() == Material.SNOW) {
            y--;
        }
        if (!validHeight(w, y) || !validHeight(w, y - 1) || !isSnowyBiome(w, x, y, z)) return;

        Block b = w.getBlockAt(x, y, z);
        if (b.getType() == Material.SNOW) {
            Snow s = (Snow) b.getBlockData();
            if (s.getLayers() < Math.min(weather.getMaxLayers(), s.getMaximumLayers())) {
                s.setLayers(s.getLayers() + 1);
                b.setBlockData(s);
            }
            return;
        }
        // Проходимые блоки (цветы, трава, красная пыль и т.д.) не являются воздухом.
        // Никогда не заменяем их снегом.
        if (!b.isEmpty()) return;
        Material base = w.getBlockAt(x, y - 1, z).getType();
        if (isNoSnowBase(base)) return;
        Snow s = (Snow) Material.SNOW.createBlockData();
        s.setLayers(1);
        if (b.canPlace(s)) b.setBlockData(s);
    }

    // ---------- оттепель ----------

    /** Убирает один верхний слой снега в колонке. */
    private void thawColumn(World w, int x, int z) {
        int y = surface(w, x, z) + 1;
        // полный слой снега сам блокирует движение, поэтому он попадает в heightmap
        if ((!validHeight(w, y) || w.getBlockAt(x, y, z).getType() != Material.SNOW)
                && validHeight(w, y - 1) && w.getBlockAt(x, y - 1, z).getType() == Material.SNOW) {
            y--;
        }
        if (!validHeight(w, y)) return;
        while (validHeight(w, y + 1) && w.getBlockAt(x, y + 1, z).getType() == Material.SNOW) {
            y++;
        }
        Block b = w.getBlockAt(x, y, z);
        if (b.getType() != Material.SNOW) return;

        Snow s = (Snow) b.getBlockData();
        if (s.getLayers() <= 1) {
            b.setType(Material.AIR);
        } else {
            s.setLayers(s.getLayers() - 1);
            b.setBlockData(s);
        }
    }

    // ---------- помощники ----------

    private static int surface(World w, int x, int z) {
        return w.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING);
    }

    private static boolean validHeight(World w, int y) {
        return y >= w.getMinHeight() && y < w.getMaxHeight();
    }

    private static boolean obstructed(World w, int x, int y, int z) {
        if (!validHeight(w, y) || !w.isChunkLoaded(x >> 4, z >> 4)) return false;
        Block b = w.getBlockAt(x, y, z);
        return !b.isEmpty() && !b.isPassable();
    }

    private boolean isSnowyBiome(World w, int x, int y, int z) {
        // Biome#getKey возвращает ключ вида minecraft:snowy_plains
        String key = w.getBiome(x, y, z).getKey().getKey();
        return snowyBiomes.contains(key);
    }

    private static boolean isNoSnowBase(Material m) {
        if (NO_SNOW_BASE.contains(m)) return true;
        for (Tag<Material> t : NO_SNOW_BASE_TAGS) {
            if (t.isTagged(m)) return true;
        }
        return false;
    }
}
