package dev.winterdynamic;

import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.type.Snow;
import org.bukkit.entity.Player;

import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Снег: случайные колонки вокруг игроков, снег у заборов и стен, заносы в бурю, оттепель.
 * Трубы удалены.
 */
public final class SnowManager implements org.bukkit.event.Listener {
    private final WinterDynamic plugin;
    private final boolean all, snowEnabled, tracks, ice;
    private final Set<Long> visited = new java.util.HashSet<>();
    private final SnowPace pace = new SnowPace();
    private long step;

    // Conservative allowlist keeps roofs, redstone, plants and cultivated soil out of the scatter pass.
    private static final Set<Material> GROUND = EnumSet.of(
            Material.GRASS_BLOCK, Material.DIRT, Material.COARSE_DIRT, Material.PODZOL,
            Material.STONE, Material.GRAVEL, Material.SAND, Material.MOSS_BLOCK,
            Material.ANDESITE, Material.DIORITE, Material.GRANITE, Material.CLAY);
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
        all = "all_biomes".equals(cfg.getString("winter-area"));
        snowEnabled = cfg.getBoolean("features.snow-accumulation", true);
        tracks = cfg.getBoolean("features.footprints", true);
        ice = cfg.getBoolean("features.freezing-water", true);
        this.snowyBiomes = Set.copyOf(cfg.getStringList("snow.snowy-biomes"));
        this.normalRadius = cfg.getInt("snow.normal.radius", 24);
        this.normalColumns = cfg.getInt("snow.normal.columns", 14);
        this.bigRadius = cfg.getInt("snow.big.radius", 28);
        this.bigColumns = cfg.getInt("snow.big.columns", 36);
        this.thawRadius = cfg.getInt("snow.thaw.radius", 24);
        this.thawColumns = cfg.getInt("snow.thaw.columns", 14);
    }

    boolean winter(Location l) {
        return all || snowyBiomes.contains(l.getBlock().getBiome().getKey().getKey());
    }

    public void step() {
        step++;
        visited.clear();
        if (step % 120 == 0) pace.prune(step);
        World w = weather.getWorld();
        boolean storm = weather.getMode() == WeatherManager.Mode.BLIZZARD;
        boolean falling = storm || weather.getMode() == WeatherManager.Mode.SNOW;
        boolean thaw = weather.air() > 0;
        boolean heavy = storm || weather.getActive() == WeatherManager.Event.SNOWFALL
                || (falling && weather.climate.humidity > 92);
        int radius = thaw ? thawRadius : heavy ? bigRadius : normalRadius;
        int count = thaw ? thawColumns : heavy ? bigColumns : normalColumns;
        var rng = ThreadLocalRandom.current();
        for (Player p : w.getPlayers()) {
            if (p.getGameMode() == org.bukkit.GameMode.SPECTATOR) continue;
            Location c = p.getLocation();
            for (int i = 0; i < count; i++) {
                int x = c.getBlockX() + rng.nextInt(-radius, radius+1);
                int z = c.getBlockZ() + rng.nextInt(-radius, radius+1);
                if (!w.isChunkLoaded(x >> 4, z >> 4) || !visited.add(key(x,z))) continue;
                int y = w.getHighestBlockYAt(x,z,HeightMap.WORLD_SURFACE);
                if (y < w.getMinHeight() || y >= w.getMaxHeight()-1) continue;
                Block top = w.getBlockAt(x,y,z);
                if (!winter(top.getLocation())) continue;
                if (top.getType() == Material.WATER) {
                    if (ice && weather.air() < -16 && rng.nextInt(8) == 0) freeze(top);
                    continue;
                }
                boolean layer = top.getType() == Material.SNOW;
                if (!layer) syncGrass(top);
                if (!pace.ready(key(x,z),step)) continue;
                Block b = layer ? top : top.getRelative(0,1,0);
                if (thaw || b.getLightFromBlocks() >= 11) {
                    if (layer) change(b,false);
                    continue;
                }
                if (!snowEnabled || !falling) continue;
                if (!layer && (!b.isEmpty() || !GROUND.contains(top.getType()))) continue;
                if (!layer && !Material.SNOW.createBlockData().isSupported(b)) continue;
                int upX = x - weather.climate.dx(), upZ = z - weather.climate.dz();
                boolean drift = weather.climate.wind >= 6 && w.isChunkLoaded(upX >> 4,upZ >> 4)
                        && !w.getBlockAt(upX,b.getY(),upZ).isPassable();
                if (drift || rng.nextDouble() < (storm ? .8 : .45)) change(b,true);
            }
        }
    }

    private static long key(int x,int z) { return ((long)x << 32) ^ (z & 0xffffffffL); }

    // Only open, deep source water at sea level. Frosted ice melts by itself.
    private void freeze(Block b) {
        if (b.getY() != b.getWorld().getSeaLevel()-1 || b.getLightFromBlocks() > 8) return;
        for (int x=-2; x<=2; x++) for (int z=-2; z<=2; z++) {
            if (!b.getWorld().isChunkLoaded((b.getX()+x)>>4,(b.getZ()+z)>>4)) return;
            Block n = b.getRelative(x,0,z);
            if (n.getType()!=Material.WATER || !(n.getBlockData() instanceof org.bukkit.block.data.Levelled l)
                    || l.getLevel()!=0 || n.getRelative(0,-1,0).getType()!=Material.WATER) return;
        }
        Block bed = b.getRelative(0,-2,0);
        for (int drop=0;drop<20 && bed.getType()==Material.WATER;drop++) bed=bed.getRelative(0,-1,0);
        if (!GROUND.contains(bed.getType())) return;
        var state = b.getState();
        state.setType(Material.FROSTED_ICE);
        if (new org.bukkit.event.block.BlockFormEvent(b,state).callEvent()) state.update(true);
    }

    @org.bukkit.event.EventHandler(ignoreCancelled=true,priority=org.bukkit.event.EventPriority.MONITOR)
    public void walk(org.bukkit.event.player.PlayerMoveEvent event) {
        Player p = event.getPlayer();
        if (!tracks || !event.hasChangedBlock() || p.isFlying() || p.isGliding()
                || p.isInsideVehicle() || p.getGameMode() == org.bukkit.GameMode.SPECTATOR
                || event.getTo().getWorld() != weather.getWorld()) return;
        Location to = event.getTo();
        if (to.getBlockX() == event.getFrom().getBlockX() && to.getBlockZ() == event.getFrom().getBlockZ()) return;
        Block b = to.getBlock();
        if (b.getType() != Material.SNOW) b = b.getRelative(0,-1,0);
        if (!(b.getBlockData() instanceof Snow s) || !winter(to)) return;
        double surface = b.getY() + (s.getLayers()-1)/8.0;
        if (Math.abs(to.getY()-surface) > .14) return;
        long pos = key(b.getX(),b.getZ());
        if (pace.walk(pos,step)) change(b,false);
    }

    private org.bukkit.NamespacedKey decoration(Block b) {
        return new org.bukkit.NamespacedKey(plugin,"decor_"+(b.getX()&15)+"_"+b.getY()+"_"+(b.getZ()&15));
    }

    private void change(Block b, boolean add) {
        int layers = b.getBlockData() instanceof Snow s ? s.getLayers() : 0;
        if (add && (layers >= weather.getMaxLayers() || (layers == 0 && !b.isEmpty()))) return;
        if (!add && layers == 0) return;
        var data = b.getChunk().getPersistentDataContainer();
        if (layers > 0 && data.has(decoration(b))) return;
        int next = layers + (add ? 1 : -1);
        var state = b.getState();
        if (next == 0) state.setType(Material.AIR);
        else {
            Snow snow = (Snow) Material.SNOW.createBlockData();
            snow.setLayers(next);
            state.setBlockData(snow);
        }
        org.bukkit.event.block.BlockEvent event = add
                ? new org.bukkit.event.block.BlockFormEvent(b,state)
                : new org.bukkit.event.block.BlockFadeEvent(b,state);
        var original = b.getBlockData();
        if (!event.callEvent() || !b.getBlockData().equals(original) || !state.update(true, false)) return;
        if (layers == 0) data.remove(decoration(b));
        pace.changed(key(b.getX(),b.getZ()),step,add,weather.getMode()==WeatherManager.Mode.BLIZZARD);
        if (layers == 0 || next == 0) syncGrass(b.getRelative(0,-1,0));
    }

    private static void syncGrass(Block ground) {
        if (ground.getBlockData() instanceof org.bukkit.block.data.Snowable grass) {
            Material above = ground.getRelative(0,1,0).getType();
            boolean covered = above == Material.SNOW || above == Material.SNOW_BLOCK || above == Material.POWDER_SNOW;
            if (grass.isSnowy() != covered) {
                grass.setSnowy(covered);
                ground.setBlockData(grass,false);
            }
        }
    }

    @org.bukkit.event.EventHandler(ignoreCancelled=true,priority=org.bukkit.event.EventPriority.MONITOR)
    public void place(org.bukkit.event.block.BlockPlaceEvent e) {
        Block b = e.getBlockPlaced();
        if (b.getWorld() == weather.getWorld() && b.getType() == Material.SNOW)
            b.getChunk().getPersistentDataContainer().set(decoration(b),org.bukkit.persistence.PersistentDataType.BYTE,(byte)1);
    }

    @org.bukkit.event.EventHandler(ignoreCancelled=true,priority=org.bukkit.event.EventPriority.MONITOR)
    public void breakBlock(org.bukkit.event.block.BlockBreakEvent e) {
        Block b = e.getBlock();
        if (b.getWorld() == weather.getWorld() && b.getType() == Material.SNOW)
            b.getChunk().getPersistentDataContainer().remove(decoration(b));
    }
}
