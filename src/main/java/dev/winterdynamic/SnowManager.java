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
    private final java.util.Map<Long,Long> roofAttempts=new java.util.HashMap<>();

    // Natural surfaces used for snowfall and shoreline detection.
    static final Set<Material> GROUND = EnumSet.of(
            Material.GRASS_BLOCK, Material.DIRT, Material.COARSE_DIRT, Material.PODZOL,
            Material.STONE, Material.GRAVEL, Material.SAND, Material.MOSS_BLOCK,
            Material.ANDESITE, Material.DIORITE, Material.GRANITE, Material.CLAY);
    private static final Set<Material> BURIABLE = EnumSet.of(
            Material.SHORT_GRASS, Material.TALL_GRASS, Material.FERN, Material.LARGE_FERN,
            Material.WHEAT, Material.CARROTS, Material.POTATOES, Material.BEETROOTS,
            Material.TORCHFLOWER_CROP, Material.PITCHER_CROP,
            Material.MELON_STEM, Material.PUMPKIN_STEM,
            Material.ATTACHED_MELON_STEM, Material.ATTACHED_PUMPKIN_STEM,
            Material.NETHER_WART, Material.SWEET_BERRY_BUSH);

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
        if (step % 120 == 0) { pace.prune(step); ice.prune(step); roofAttempts.values().removeIf(t->t<=step); }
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
                Block b = snowCell(top);
                if (layer && b.getRelative(0,-1,0).getType()==Material.ICE)
                    ice.visit(b.getRelative(0,-1,0),step);
                // Existing roof snow can slide independently of accumulation cooldown,
                // including old/vanilla snow and clear, cold weather.
                if (layer && snowEnabled && !thaw && b.getLightFromBlocks()<11
                        && (b.getLightFromBlocks()<8 || !WinterLife.nearFire(b,4))
                        && tryRoof(b)) continue;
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
                if (!layer && (!canCover(b.getType()) || !base(b.getRelative(0,-1,0)))) continue;
                if (!layer && !Material.SNOW.createBlockData().isSupported(b)) continue;
                int lee = shelter(b,weather.climate.dx(),weather.climate.dz());
                double chance = storm ? .58 : .32;
                if (wind>=6 && lee>0) chance += .58/lee;
                else if (wind>=10 && exposed(b)) chance *= .35;
                boolean onRoof=roof(b.getRelative(0,-1,0).getType());
                // Leave room on the lower rows for snow arriving from uphill.
                if (onRoof && uphill(b)) chance *= .35;
                if (rng.nextDouble()<chance && change(b,true) && onRoof) tryRoof(b);
            }
        }
    }

    private static long key(int x,int z) { return ((long)x << 32) ^ (z & 0xffffffffL); }

    private static boolean base(Block b) {
        Material m=b.getType();
        return snowGround(m) || org.bukkit.Tag.LEAVES.isTagged(m) || roof(m);
    }

    static boolean snowGround(Material m) {
        return GROUND.contains(m) || m==Material.FARMLAND || m==Material.SOUL_SAND;
    }

    static boolean canCover(Material m) {
        return m==Material.AIR || m==Material.CAVE_AIR || m==Material.VOID_AIR || BURIABLE.contains(m);
    }

    // WORLD_SURFACE includes grass/crops. Aim at their cell rather than at air above them.
    // For tall vegetation, replace the lower half and remove its matched upper half together.
    static Block snowCell(Block surface) {
        if (surface.getType()==Material.SNOW) return surface;
        if (!BURIABLE.contains(surface.getType())) return surface.getRelative(0,1,0);
        if (surface.getBlockData() instanceof org.bukkit.block.data.Bisected part
                && part.getHalf()==org.bukkit.block.data.Bisected.Half.TOP
                && surface.getY()>surface.getWorld().getMinHeight()) {
            Block lower=surface.getRelative(0,-1,0);
            if (lower.getType()==surface.getType() && lower.getBlockData() instanceof org.bukkit.block.data.Bisected b
                    && b.getHalf()==org.bukkit.block.data.Bisected.Half.BOTTOM) return lower;
        }
        return surface;
    }

    static boolean logRoof(Material m) {
        String name=m.name();
        return name.endsWith("_LOG") || name.endsWith("_WOOD") || name.equals("CRIMSON_STEM") || name.equals("WARPED_STEM")
                || name.equals("STRIPPED_CRIMSON_STEM") || name.equals("STRIPPED_WARPED_STEM")
                || name.endsWith("_HYPHAE");
    }

    private static boolean roof(Material m) {
        return logRoof(m) || org.bukkit.Tag.PLANKS.isTagged(m) || org.bukkit.Tag.STAIRS.isTagged(m)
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

    private boolean uphill(Block b) {
        for (var face : WinterLife.SIDES) {
            int x=b.getX()+face.getModX(), z=b.getZ()+face.getModZ();
            if (b.getWorld().isChunkLoaded(x>>4,z>>4) && roof(b.getRelative(face).getType())) return true;
        }
        return false;
    }

    private final Set<Roll> rolls=new java.util.HashSet<>();
    private final Set<Block> reserved=new java.util.HashSet<>();

    private record Landing(Block block, int layers, boolean ground) {}

    // A pile is a column of SNOW states, including full eight-layer states.
    // Never consume solid SNOW_BLOCK building material.
    private Block bottom(Block b) {
        while (b.getY()>b.getWorld().getMinHeight()+1 && b.getRelative(0,-1,0).getType()==Material.SNOW)
            b=b.getRelative(0,-1,0);
        return b;
    }

    // Highest actual surface in this column. Roof transit may be bare stairs/slabs
    // (snow does not need to be supported there); a ground landing must support snow.
    private Landing roofSurface(World w,int x,int z,boolean checkReserved) {
        if (!w.isChunkLoaded(x>>4,z>>4)) return null;
        int y=w.getHighestBlockYAt(x,z,HeightMap.WORLD_SURFACE);
        if (y<=w.getMinHeight() || y>=w.getMaxHeight()-1) return null;
        Block surface=w.getBlockAt(x,y,z);
        boolean snowy=surface.getType()==Material.SNOW;
        Block dest=snowy?bottom(surface):snowCell(surface);
        Material support=dest.getRelative(0,-1,0).getType();
        boolean ground=snowGround(support) || support==Material.SNOW_BLOCK
                || support==Material.PACKED_ICE || support==Material.BLUE_ICE;
        if ((!ground && !roof(support)) || !winter(dest.getLocation())
                || (checkReserved && reserved.contains(dest))
                || (!canCover(dest.getType()) && dest.getType()!=Material.SNOW)) return null;
        if (!ground && !dest.isEmpty() && dest.getType()!=Material.SNOW) return null;
        if (ground) {
            if (snowy) dest=surface;
            if (dest.getLightFromBlocks()>=11 || (checkReserved && reserved.contains(dest))
                    || (snowy && dest.getChunk().getPersistentDataContainer().has(decoration(dest)))
                    || !Material.SNOW.createBlockData().isSupported(dest)) return null;
        }
        int n=dest.getBlockData() instanceof Snow s?s.getLayers():0;
        return new Landing(dest,ground?n:0,ground);
    }

    private static RoofRoute.Cell routeCell(Landing l) {
        return new RoofRoute.Cell(l.block.getX(),l.block.getY(),l.block.getZ(),
                l.ground?RoofRoute.Kind.GROUND:RoofRoute.Kind.ROOF);
    }

    private java.util.List<Landing> path(Block start) {
        World w=start.getWorld();
        var samples=new java.util.HashMap<Long,Landing>();
        var origin=new RoofRoute.Cell(start.getX(),start.getY(),start.getZ(),RoofRoute.Kind.ROOF);
        var cells=RoofRoute.find(origin,(x,z)-> {
            long k=key(x,z);
            if(!samples.containsKey(k)) samples.put(k,roofSurface(w,x,z,true));
            Landing l=samples.get(k);
            return l==null?null:routeCell(l);
        });
        return cells.stream().map(c->samples.get(key(c.x(),c.z()))).toList();
    }

    private boolean tryRoof(Block snow) {
        Block b=bottom(snow);
        if (!(b.getBlockData() instanceof Snow layer) || !RoofRoute.ready(layer.getLayers(),weather.getMaxLayers())
                || !roof(b.getRelative(0,-1,0).getType())
                || reserved.contains(b) || rolls.size()>=12
                || b.getChunk().getPersistentDataContainer().has(decoration(b))) return false;
        long pos=key(b.getX(),b.getZ());
        if (roofAttempts.getOrDefault(pos,0L)>step) return false;
        // The configured snow limit is the only layer threshold; no random early slide.
        roofAttempts.put(pos,step+40);
        return slideRoof(b);
    }

    private boolean slideRoof(Block b) {
        var best=path(b);
        if (best.isEmpty()) return false;
        Roll roll=new Roll(b,best);
        if (!roll.take(b)) { roll.restore(); roll.unlock(); return false; }
        rolls.add(roll);
        for (Landing l:best) reserved.add(l.block);
        roll.runTaskTimer(plugin,1,1);
        return true;
    }

    private final class Roll extends org.bukkit.scheduler.BukkitRunnable {
        final Block origin;
        final java.util.List<Landing> route;
        final java.util.List<Edit> taken=new java.util.ArrayList<>();
        int dx,dz;
        Location first;
        int index,tick,amount,leftEdge,rightEdge;
        Roll(Block b,java.util.List<Landing> path) {
            origin=b; route=path;
            dx=path.getFirst().block.getX()-b.getX();
            dz=path.getFirst().block.getZ()-b.getZ();
            first=b.getLocation().add(.5,.2,.5);
        }

        boolean scoop(Block b) {
            if (!(b.getBlockData() instanceof Snow s)) return b.isEmpty();
            Edit from=prepare(b,false,s.getLayers(),8);
            if (from==null || !from.commit()) return false;
            finish(from);
            taken.add(from);
            reserved.add(b);
            amount+=s.getLayers();
            return true;
        }

        boolean column(Block b) {
            Block top=b;
            while (top.getY()+1<b.getWorld().getMaxHeight() && top.getRelative(0,1,0).getType()==Material.SNOW)
                top=top.getRelative(0,1,0);
            for (;top.getY()>=b.getY();top=top.getRelative(0,-1,0))
                if (!scoop(top)) return false;
            return true;
        }

        boolean take(Block center) {
            reserved.remove(center);
            if (!column(center)) return false;
            reserved.add(center);
            for (int sign:new int[]{-1,1}) {
                for (int i=1;i<=2;i++) {
                    int x=center.getX()+sign*i*dz,z=center.getZ()-sign*i*dx;
                    World w=center.getWorld();
                    if (!w.isChunkLoaded(x>>4,z>>4) || w.getHighestBlockYAt(x,z,HeightMap.WORLD_SURFACE)<center.getY()) break;
                    Block side=w.getBlockAt(x,center.getY(),z);
                    if (side.getType()!=Material.SNOW || !roof(side.getRelative(0,-1,0).getType())
                            || reserved.contains(side) || !winter(side.getLocation())) break;
                    if (!column(side)) return false;
                    leftEdge=Math.min(leftEdge,sign*i);
                    rightEdge=Math.max(rightEdge,sign*i);
                }
            }
            return true;
        }

        public void run() {
            Landing next=route.get(index);
            Landing actual=roofSurface(next.block.getWorld(),next.block.getX(),next.block.getZ(),false);
            if (actual==null || !actual.block.equals(next.block) || actual.ground!=next.ground) { abort(); return; }
            Location end=next.block.getLocation().add(.5,.15+next.layers/8.0,.5);
            double drop=first.getY()-end.getY();
            int duration=(index==0?7:4)+(int)Math.ceil(Math.sqrt(Math.max(0,drop)*26));
            double t=++tick/(double)duration;
            double f=Math.max(0,(t-.52)/.48);
            double x=drop>2 ? Math.min(1,t/.52) : t<.52 ? 1.48*t : .7696+.2304*f;
            Location p=first.clone().add(dx*x,.8*t*(1-t)-drop*f*f,dz*x);
            int density=Math.clamp(2+amount*2/(rightEdge-leftEdge+1),3,14);
            for (int lane=leftEdge;lane<=rightEdge;lane++) {
                Location flake=p.clone().add(lane*dz,0,-lane*dx);
                if (!flake.getWorld().isChunkLoaded(flake.getBlockX()>>4,flake.getBlockZ()>>4)) continue;
                Block space=flake.getBlock();
                if (space.isPassable() || space.getType()==Material.SNOW)
                    p.getWorld().spawnParticle(org.bukkit.Particle.SNOWFLAKE,flake,density,.22,.11,.22,.025);
            }
            if (tick<duration) return;
            if (++index==route.size()) { land(); return; }
            dx=route.get(index).block.getX()-next.block.getX();
            dz=route.get(index).block.getZ()-next.block.getZ();
            if (!take(next.block)) { abort(); return; }
            first=next.block.getLocation().add(.5,.15,.5);
            tick=0;
        }

        // Resolve each landing column independently, even on stepped terrain.
        private Block landingCell(World w,int x,int z,int groundY) {
            if (!w.isChunkLoaded(x>>4,z>>4)) return null;
            int y=w.getHighestBlockYAt(x,z,HeightMap.WORLD_SURFACE);
            if (y<=w.getMinHeight() || y>=w.getMaxHeight()-1) return null;
            Block surface=w.getBlockAt(x,y,z);
            Block b=surface.getType()==Material.SNOW ? bottom(surface) : snowCell(surface);
            Material m=b.getRelative(0,-1,0).getType();
            if (Math.abs(b.getY()-groundY)>2 || (!snowGround(m) && m!=Material.SNOW_BLOCK
                    && m!=Material.PACKED_ICE && m!=Material.BLUE_ICE)
                    || reserved.contains(b) || !winter(b.getLocation()) || b.getLightFromBlocks()>=11
                    || b.getChunk().getPersistentDataContainer().has(decoration(b))
                    || (!canCover(b.getType()) && b.getType()!=Material.SNOW)
                    || !Material.SNOW.createBlockData().isSupported(b)) return null;
            return b;
        }

        boolean pile() {
            Block center=route.getLast().block;
            World w=center.getWorld();
            int groundY=bottom(center).getY();
            var edits=new java.util.ArrayList<Edit>();
            int left=amount;
            // Fill the footprint first. Overflow spreads away from the eaves.
            Set<Integer> blocked=new java.util.HashSet<>();
            java.util.Map<Integer,Block> previous=new java.util.HashMap<>();
            for (int row=0;row<8 && left>0;row++) {
                var cells=new java.util.ArrayList<Block>();
                java.util.Map<Integer,Block> reached=new java.util.HashMap<>();
                int extra=Math.min(2,row);
                var lanes=new java.util.ArrayList<Integer>();
                for(int lane=leftEdge-extra;lane<=rightEdge+extra;lane++) lanes.add(lane);
                lanes.sort(java.util.Comparator.comparingInt(Math::abs));
                for (int lane:lanes) {
                    if (blocked.contains(lane)) continue;
                    Block b=landingCell(w,center.getX()+lane*dz+row*dx,
                            center.getZ()-lane*dx+row*dz,groundY);
                    if (b==null) { blocked.add(lane); continue; }
                    Block back=previous.get(lane);
                    Block inward=lane==0?null:reached.get(lane-Integer.signum(lane));
                    // Every new pile column must be reached through an adjacent cell,
                    // and never jumps upward or across a blocked wall.
                    boolean connected=row==0 && lane==0;
                    if(back!=null && b.getY()<=back.getY() && back.getY()-b.getY()<=2) connected=true;
                    if(inward!=null && b.getY()<=inward.getY() && inward.getY()-b.getY()<=2) connected=true;
                    if(!connected) { blocked.add(lane);continue; }
                    reached.put(lane,b);
                    cells.add(b);
                }
                previous=reached;
                int[] before=new int[cells.size()];
                for (int i=0;i<before.length;i++)
                    before[i]=cells.get(i).getBlockData() instanceof Snow s?s.getLayers():0;
                int[] after=before.clone();
                left=RoofRoute.fill(after,left);
                for (int i=0;i<after.length;i++) {
                    if (after[i]==before[i]) continue;
                    Edit e=prepare(cells.get(i),true,after[i]-before[i],8);
                    if (e==null) return false;
                    edits.add(e);
                }
            }
            if (left>0) return false;
            int done=0;
            for (Edit e:edits) {
                if (!e.commit()) {
                    while (done>0) {
                        Edit old=edits.get(--done);
                        old.rollback();
                    }
                    return false;
                }
                done++;
            }
            edits.forEach(SnowManager.this::finish);
            for (Edit e:edits) w.spawnParticle(org.bukkit.Particle.SNOWFLAKE,
                    e.b.getLocation().add(.5,((Snow)e.state.getBlockData()).getLayers()/8.0,.5),8,.28,.1,.28,.04);
            return true;
        }

        void release() {
            rolls.remove(this);
            cancel();
            unlock();
        }
        void unlock() {
            for (Edit e:taken) reserved.remove(e.b);
            for (Landing l:route) reserved.remove(l.block);
        }
        void abort() {
            release();
            restore();
        }
        void restore() {
            for (Edit e:taken.reversed()) {
                if (e.b.isEmpty() && e.before.isSupported(e.b)) e.b.setBlockData(e.before,false);
                else if (e.before instanceof Snow original)
                    e.b.getWorld().dropItemNaturally(e.b.getLocation().add(.5,.5,.5),
                            new org.bukkit.inventory.ItemStack(Material.SNOWBALL,original.getLayers()));
            }
        }
        void land() {
            release();
            if (!pile()) restore();
        }
    }

    void settle() { for (Roll r:Set.copyOf(rolls)) r.abort(); }

    @org.bukkit.event.EventHandler
    public void unload(org.bukkit.event.world.ChunkUnloadEvent event) {
        if (rolls.isEmpty() || event.getWorld()!=weather.getWorld()) return;
        var c=event.getChunk();
        for (Roll r:Set.copyOf(rolls)) {
            if (r.taken.stream().anyMatch(e->c.equals(e.b.getChunk())) ||
                    r.route.stream().anyMatch(a->c.equals(a.block.getChunk()))) r.abort();
        }
    }

    private boolean shed(Block b,double wind,ThreadLocalRandom rng) {
        Material support=b.getRelative(0,-1,0).getType();
        boolean tree=org.bukkit.Tag.LEAVES.isTagged(support);
        if (roof(support) || support==Material.SNOW) return false; // handled separately from wind/deposition pace
        if (!tree && wind<10) return false;
        if (rng.nextDouble()>(tree ? .32 : .35)) return false;
        if (b.getChunk().getPersistentDataContainer().has(decoration(b))) return false;
        int dx=weather.climate.dx(), dz=weather.climate.dz();
        if (!tree && (!exposed(b) || shelter(b,dx,dz)>0)) return false;
        int start=rng.nextInt(4);
        boolean ridge=!tree;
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
            Block dest=snowCell(ground);
            if (dest.getY()>=b.getY() || !winter(dest.getLocation()) || dest.getLightFromBlocks()>=11
                    || !base(dest.getRelative(0,-1,0)) || (!canCover(dest.getType()) && dest.getType()!=Material.SNOW)
                    || !Material.SNOW.createBlockData().isSupported(dest)) continue;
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

    private record Companion(Block b,org.bukkit.block.BlockState state,org.bukkit.block.data.BlockData before) {
        boolean valid() { return b.getBlockData().equals(before); }
    }

    private record Edit(Block b,org.bukkit.block.BlockState state,org.bukkit.block.data.BlockData before,boolean add,
                        Companion companion) {
        boolean valid() { return b.getBlockData().equals(before) && (companion==null || companion.valid()); }
        boolean commit() {
            if (!valid() || !state.update(true,false)) return false;
            if (companion!=null && (!companion.valid() || !companion.state.update(true,false))) {
                b.setBlockData(before,false);
                return false;
            }
            return true;
        }
        void rollback() {
            b.setBlockData(before,false);
            if (companion!=null) companion.b.setBlockData(companion.before,false);
        }
    }

    // Preflight both halves of a bisected crop/plant, respecting cancellation.
    private Companion upperHalf(Block b,org.bukkit.block.data.BlockData original) {
        if (!(original instanceof org.bukkit.block.data.Bisected half)
                || half.getHalf()!=org.bukkit.block.data.Bisected.Half.BOTTOM
                || b.getY()+1>=b.getWorld().getMaxHeight()) return null;
        Block upper=b.getRelative(0,1,0);
        var before=upper.getBlockData();
        if (upper.getType()!=b.getType() || !(before instanceof org.bukkit.block.data.Bisected part)
                || part.getHalf()!=org.bukkit.block.data.Bisected.Half.TOP) return null;
        var state=upper.getState();
        state.setType(Material.AIR);
        var event=new org.bukkit.event.block.BlockFadeEvent(upper,state);
        return new Companion(upper,event.callEvent() && state.getType()==Material.AIR ? state:null,before);
    }

    private Edit prepare(Block b,boolean add) {
        return prepare(b,add,1,weather.getMaxLayers());
    }

    private Edit prepare(Block b,boolean add,int amount,int cap) {
        if (reserved.contains(b)) return null;
        var original=b.getBlockData();
        int layers=original instanceof Snow snow ? snow.getLayers() : 0;
        if (add && (layers+amount>cap || (layers==0 && (!canCover(original.getMaterial())
                || !Material.SNOW.createBlockData().isSupported(b))))) return null;
        if (!add && layers<amount) return null;
        if (layers>0 && b.getChunk().getPersistentDataContainer().has(decoration(b))) return null;
        Companion companion=add && layers==0 && BURIABLE.contains(original.getMaterial()) ? upperHalf(b,original):null;
        if (companion!=null && companion.state==null) return null;
        int next=layers+(add?amount:-amount);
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
        return event.callEvent() && state.getBlockData().equals(expected) ? new Edit(b,state,original,add,companion) : null;
    }

    private void finish(Edit edit) {
        Block b=edit.b;
        if (!(edit.before instanceof Snow)) b.getChunk().getPersistentDataContainer().remove(decoration(b));
        pace.changed(key(b.getX(),b.getZ()),step,edit.add,weather.getMode()==WeatherManager.Mode.BLIZZARD);
        syncGrass(b.getRelative(0,-1,0));
    }

    private boolean change(Block b, boolean add) {
        Edit edit=prepare(b,add);
        if (edit==null || !edit.commit()) return false;
        finish(edit);
        return true;
    }

    private boolean transfer(Block source,Block target) {
        Edit from=prepare(source,false);
        if (from==null) return false;
        Edit to=prepare(target,true);
        if (to==null || !from.valid() || !to.valid() || !from.commit()) return false;
        if (!to.commit()) {
            from.rollback();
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

    // Vanilla snowfall and random ticks also mutate blocks outside prepare().
    // Protect vegetation only in this plugin's winter area, never outside the configured world.
    @org.bukkit.event.EventHandler(ignoreCancelled=true,priority=org.bukkit.event.EventPriority.HIGHEST)
    public void protectSnowForm(org.bukkit.event.block.BlockFormEvent e) {
        Block b=e.getBlock();
        if (b.getWorld()!=weather.getWorld() || !winter(b.getLocation())) return;
        if (protectFormation(b.getType(),e.getNewState().getType()))
            e.setCancelled(true);
    }

    static boolean protectFormation(Material old,Material next) {
        return next==Material.SNOW && old!=Material.SNOW && !canCover(old);
    }

    // Thick vanilla snow layers can darken their support enough for a grass block
    // to turn into dirt while covered. Preserve the surface, not its light level.
    @org.bukkit.event.EventHandler(ignoreCancelled=true,priority=org.bukkit.event.EventPriority.HIGHEST)
    public void protectGrassFade(org.bukkit.event.block.BlockFadeEvent e) {
        Block ground=e.getBlock();
        if (ground.getWorld()!=weather.getWorld() || !winter(ground.getLocation())
                || ground.getY()+1>=ground.getWorld().getMaxHeight()) return;
        if (protectFade(ground.getType(),e.getNewState().getType(),
                ground.getRelative(0,1,0).getType())) e.setCancelled(true);
    }

    static boolean protectFade(Material old,Material next,Material cover) {
        return (old==Material.GRASS_BLOCK || old==Material.MYCELIUM) && next==Material.DIRT
                && cover==Material.SNOW;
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

