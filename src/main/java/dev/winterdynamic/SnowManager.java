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
 * Снег, ветровой перенос, осыпание и оттепель в загруженных колонках.
 */
public final class SnowManager implements org.bukkit.event.Listener {
    private final WinterDynamic plugin;
    private final boolean all, snowEnabled, tracks;
    final WinterIce ice;
    private final Set<Long> visited = new java.util.HashSet<>();
    private final SnowPace pace = new SnowPace();
    private long step;

    // Natural surfaces used for snowfall and shoreline detection.
    static final Set<Material> GROUND = EnumSet.of(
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
        ice = new WinterIce(plugin,weather,this);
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

    long time() { return step; }

    public void step() {
        step++;
        visited.clear();
        if (step % 120 == 0) { pace.prune(step); ice.prune(step); }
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
                if (top.getType()==Material.WATER || top.getType()==Material.ICE) {
                    ice.visit(top,step);
                    continue;
                }
                boolean layer = top.getType() == Material.SNOW;
                if (!layer) syncGrass(top);
                Block b = layer ? top : top.getRelative(0,1,0);
                if (layer && b.getRelative(0,-1,0).getType()==Material.ICE)
                    ice.visit(b.getRelative(0,-1,0),step);
                if (!pace.ready(key(x,z),step)) continue;
                boolean heated = b.getLightFromBlocks()>=8 && WinterLife.nearFire(b,4);
                if (heated) {
                    if (layer && change(b,false)) pace.warmed(key(x,z),step);
                    continue;
                }
                if (thaw || b.getLightFromBlocks() >= 11) {
                    if (layer) change(b,false);
                    continue;
                }
                if (!snowEnabled) continue;
                double wind = storm && weather.climate.windy ? Math.max(15,weather.climate.wind) : weather.climate.wind;
                if (layer && shed(b,wind,rng)) continue;
                if (!falling || rng.nextDouble() >= pace.recovery(key(x,z),step)) continue;
                if (!layer && (!b.isEmpty() || !base(top))) continue;
                if (!layer && !Material.SNOW.createBlockData().isSupported(b)) continue;
                int lee = shelter(b,weather.climate.dx(),weather.climate.dz());
                double chance = storm ? .58 : .32;
                if (wind>=6 && lee>0) chance += .58/lee;
                else if (wind>=10 && exposed(b)) chance *= .35;
                if (rng.nextDouble()<chance) change(b,true);
            }
        }
    }

    private static long key(int x,int z) { return ((long)x << 32) ^ (z & 0xffffffffL); }

    private static boolean base(Block b) {
        Material m=b.getType();
        return GROUND.contains(m) || org.bukkit.Tag.LEAVES.isTagged(m) || roof(m);
    }

    private static boolean roof(Material m) {
        return org.bukkit.Tag.PLANKS.isTagged(m) || org.bukkit.Tag.STAIRS.isTagged(m)
                || org.bukkit.Tag.SLABS.isTagged(m) || m==Material.BRICKS || m==Material.STONE_BRICKS
                || m==Material.COBBLESTONE || m==Material.DEEPSLATE_TILES;
    }

    // Only the first three columns downwind of an obstacle collect a drift.
    private int shelter(Block b,int dx,int dz) {
        World w=b.getWorld();
        for (int i=1;i<=3;i++) {
            int x=b.getX()-dx*i, z=b.getZ()-dz*i;
            if (!w.isChunkLoaded(x>>4,z>>4)) break;
            Block obstacle=w.getBlockAt(x,b.getY(),z);
            if (obstacle.getType()!=Material.SNOW && !obstacle.isPassable()) return i;
        }
        return 0;
    }

    private boolean exposed(Block b) {
        World w=b.getWorld();
        int lower=0;
        for (var face : WinterLife.SIDES) {
            int x=b.getX()+face.getModX()*4,z=b.getZ()+face.getModZ()*4;
            if (!w.isChunkLoaded(x>>4,z>>4)) return false;
            if (w.getHighestBlockYAt(x,z,HeightMap.WORLD_SURFACE)<b.getY()-1) lower++;
        }
        return lower>=2 || b.getY()>w.getSeaLevel()+30;
    }

    private boolean shed(Block b,double wind,ThreadLocalRandom rng) {
        Material support=b.getRelative(0,-1,0).getType();
        boolean tree=org.bukkit.Tag.LEAVES.isTagged(support);
        boolean slide=roof(support);
        if (!tree && !slide && wind<10) return false;
        if (rng.nextDouble()>(tree ? .32 : slide ? .18 : .35)) return false;
        if (b.getChunk().getPersistentDataContainer().has(decoration(b))) return false;
        int dx=weather.climate.dx(), dz=weather.climate.dz();
        if (!tree && !slide && (!exposed(b) || shelter(b,dx,dz)>0)) return false;
        int start=rng.nextInt(4);
        boolean ridge=!tree && !slide;
        for (int i=0;i<4;i++) {
            if (ridge && i>0) break;
            var face=WinterLife.SIDES[(i+start)%4];
            int x=b.getX()+(i==0 && wind>=6 ? dx : face.getModX());
            int z=b.getZ()+(i==0 && wind>=6 ? dz : face.getModZ());
            World w=b.getWorld();
            if (!w.isChunkLoaded(x>>4,z>>4) || !pace.ready(key(x,z),step)) continue;
            int y=w.getHighestBlockYAt(x,z,HeightMap.WORLD_SURFACE);
            if (y<w.getMinHeight() || y>=b.getY() || b.getY()-y>24) continue;
            Block ground=w.getBlockAt(x,y,z);
            Block dest=ground.getType()==Material.SNOW ? ground : ground.getRelative(0,1,0);
            if (dest.getY()>=b.getY() || !winter(dest.getLocation()) || dest.getLightFromBlocks()>=11
                    || !base(dest.getRelative(0,-1,0)) || !Material.SNOW.createBlockData().isSupported(dest)) continue;
            if (rng.nextDouble()>=pace.recovery(key(x,z),step)) continue;
            if (!transfer(b,dest)) continue;
            w.spawnParticle(org.bukkit.Particle.SNOWFLAKE,b.getLocation().add(.5,.2,.5),12,.32,.14,.32,.04);
            return true;
        }
        if (ridge && wind>=14 && rng.nextDouble()<.45 && change(b,false)) {
            b.getWorld().spawnParticle(org.bukkit.Particle.SNOWFLAKE,b.getLocation().add(.5,.2,.5),8,.25,.1,.25,.02);
            return true;
        }
        return false;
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
        if (pace.walk(pos,step) && change(b,false)) pace.trampled(pos,step);
    }

    private org.bukkit.NamespacedKey decoration(Block b) {
        return new org.bukkit.NamespacedKey(plugin,"decor_"+(b.getX()&15)+"_"+b.getY()+"_"+(b.getZ()&15));
    }

    private record Edit(Block b,org.bukkit.block.BlockState state,org.bukkit.block.data.BlockData before,boolean add) {
        boolean valid() { return b.getBlockData().equals(before); }
    }

    private Edit prepare(Block b,boolean add) {
        var original=b.getBlockData();
        int layers=original instanceof Snow snow ? snow.getLayers() : 0;
        if (add && (layers>=weather.getMaxLayers() || (layers==0 && !b.isEmpty()))) return null;
        if (!add && layers==0) return null;
        if (layers>0 && b.getChunk().getPersistentDataContainer().has(decoration(b))) return null;
        int next=layers+(add?1:-1);
        var state=b.getState();
        if (next==0) state.setType(Material.AIR);
        else {
            Snow snow=(Snow)Material.SNOW.createBlockData();
            snow.setLayers(next);
            state.setBlockData(snow);
        }
        var expected=state.getBlockData().clone();
        org.bukkit.event.block.BlockEvent event=add
                ? new org.bukkit.event.block.BlockFormEvent(b,state)
                : new org.bukkit.event.block.BlockFadeEvent(b,state);
        return event.callEvent() && state.getBlockData().equals(expected) ? new Edit(b,state,original,add) : null;
    }

    private void finish(Edit edit) {
        Block b=edit.b;
        if (edit.before.getMaterial().isAir()) b.getChunk().getPersistentDataContainer().remove(decoration(b));
        pace.changed(key(b.getX(),b.getZ()),step,edit.add,weather.getMode()==WeatherManager.Mode.BLIZZARD);
        syncGrass(b.getRelative(0,-1,0));
    }

    private boolean change(Block b, boolean add) {
        Edit edit=prepare(b,add);
        if (edit==null || !edit.valid() || !edit.state.update(true,false)) return false;
        finish(edit);
        return true;
    }

    private boolean transfer(Block source,Block target) {
        Edit from=prepare(source,false);
        if (from==null) return false;
        Edit to=prepare(target,true);
        if (to==null || !from.valid() || !to.valid() || !from.state.update(true,false)) return false;
        if (!to.state.update(true,false)) {
            source.setBlockData(from.before,false);
            return false;
        }
        finish(from);
        finish(to);
        return true;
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
