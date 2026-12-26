package dev.winterdynamic;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.*;
import org.bukkit.entity.memory.MemoryKey;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

final class WinterLife implements Listener {
    static final BlockFace[] SIDES={BlockFace.NORTH,BlockFace.SOUTH,BlockFace.WEST,BlockFace.EAST};
    private final WeatherManager weather;
    private final SnowManager snow;
    private final ColdManager cold;
    private final boolean wildlife,crops;
    private final Map<Long,Boolean> greenhouses=new HashMap<>();
    private int age;

    WinterLife(WinterDynamic plugin) {
        weather=plugin.getWeather();
        snow=plugin.getSnow();
        cold=plugin.getCold();
        wildlife=plugin.getConfig().getBoolean("features.winter-wildlife",true);
        crops=plugin.getConfig().getBoolean("features.winter-crops",true);
    }

    static boolean loaded(Block b,int dx,int dz) {
        return b.getWorld().isChunkLoaded((b.getX()+dx)>>4,(b.getZ()+dz)>>4);
    }

    // Only search through open space. Small bounded radius avoids loading adjacent chunks.
    static boolean nearFire(Block b,int range) {
        if (b.getLightFromBlocks()<6) return false;
        var seen=new HashSet<Long>();
        var queue=new ArrayDeque<Block>();
        queue.add(b);
        seen.add(b.getBlockKey());
        for(int i=0;i<range;i++) {
            for(int j=queue.size();j>0;j--) {
                Block a=queue.remove();
                for(var face:ALL) {
                    int y=a.getY()+face.getModY();
                    if (y<a.getWorld().getMinHeight() || y>=a.getWorld().getMaxHeight()
                            || !loaded(a,face.getModX(),face.getModZ())) continue;
                    Block n=a.getRelative(face);
                    if (!seen.add(n.getBlockKey())) continue;
                    if (ColdManager.isFire(n)) return true;
                    if (n.isPassable() && n.getLightFromBlocks()>=a.getLightFromBlocks()) queue.add(n);
                }
            }
        }
        return false;
    }

    private static final BlockFace[] ALL={BlockFace.NORTH,BlockFace.SOUTH,BlockFace.WEST,BlockFace.EAST,BlockFace.UP,BlockFace.DOWN};

    static double growth(double air,boolean heated) {
        if (heated || air>=0) return 1;
        if (air<=-18) return 0;
        return air<=-10?.25:.55;
    }

    @EventHandler(ignoreCancelled=true)
    public void grow(BlockGrowEvent event) {
        Block b=event.getBlock();
        if (!crops || b.getWorld()!=weather.getWorld() || weather.air()>=0) return;
        Material m=b.getType(),next=event.getNewState().getType();
        if (!Tag.CROPS.isTagged(m) && !Tag.CROPS.isTagged(next)
                && next!=Material.MELON && next!=Material.PUMPKIN
                && next!=Material.SUGAR_CANE && next!=Material.SWEET_BERRY_BUSH) return;
        if (!snow.winter(b.getLocation())) return;
        boolean warm=greenhouses.computeIfAbsent(b.getBlockKey(),ignored->cold.greenhouse(b));
        if (ThreadLocalRandom.current().nextDouble()>=growth(weather.air(),warm)) event.setCancelled(true);
    }

    private boolean roof(Location loc) {
        return loc.getWorld().getHighestBlockYAt(loc,HeightMap.MOTION_BLOCKING_NO_LEAVES)>loc.getBlockY()+1;
    }

    @EventHandler(ignoreCancelled=true)
    public void stay(com.destroystokyo.paper.event.entity.EntityPathfindEvent e) {
        if (!wildlife || !(e.getEntity() instanceof Villager v) || v.getWorld()!=weather.getWorld()
                || weather.air()>-8 || e.getTargetEntity()!=null || v.getNoDamageTicks()>0
                || v.isSleeping() || v.isInsideVehicle() || v.isTrading()) return;
        Location home=v.getMemory(MemoryKey.HOME),dest=e.getLoc();
        if (home==null || home.getWorld()!=v.getWorld() || dest.getWorld()!=v.getWorld()
                || !v.getWorld().isChunkLoaded(dest.getBlockX()>>4,dest.getBlockZ()>>4)) return;
        if (v.getLocation().distanceSquared(home)>36 || dest.distanceSquared(home)<36
                || !snow.winter(v.getLocation()) || !roof(v.getLocation()) || roof(dest)) return;
        long time=v.getWorld().getTime();
        if ((time<1500 || time>10500 || weather.air()<=-18) && v.getNearbyEntities(8,4,8).stream().noneMatch(Monster.class::isInstance))
            e.setCancelled(true);
    }

    void tick() {
        if (++age%5!=0) return;
        greenhouses.clear();
        if (!wildlife || weather.air()>-5) return;
        Set<UUID> seen=new HashSet<>();
        int searches=0;
        for (Player p:weather.getWorld().getPlayers()) {
            if (p.getGameMode()==GameMode.SPECTATOR) continue;
            for (Entity entity:p.getNearbyEntities(30,14,30)) {
                if (!(entity instanceof Mob mob) || !seen.add(mob.getUniqueId()) || !mob.hasAI()
                        || mob.isDead() || mob.isInsideVehicle() || mob.isLeashed() || !mob.getPassengers().isEmpty()
                        || mob.getTarget()!=null || mob.getNoDamageTicks()>0 || !snow.winter(mob.getLocation())) continue;
                if (mob instanceof Villager v) {
                    long t=v.getWorld().getTime();
                    if (weather.air()>-8 || (t>1500 && t<10500 && weather.air()>-18)
                            || v.isSleeping() || v.isTrading() || roof(v.getLocation())) continue;
                    Location home=v.getMemory(MemoryKey.HOME);
                    if (home!=null && home.getWorld()==v.getWorld() && home.distanceSquared(v.getLocation())<900
                            && v.getWorld().isChunkLoaded(home.getBlockX()>>4,home.getBlockZ()>>4)
                            && v.getNearbyEntities(8,4,8).stream().noneMatch(Monster.class::isInstance))
                        v.getPathfinder().moveTo(home,.85);
                    continue;
                }
                if (!(mob instanceof Cow || mob instanceof Pig || mob instanceof Chicken || mob instanceof Sheep
                        || mob instanceof Rabbit)) continue;
                if (mob instanceof Animals animal && animal.getLoveModeTicks()>0) continue;
                if (nearFire(mob.getLocation().getBlock(),4)) continue;
                if (weather.air()<=-18 && !roof(mob.getLocation()) && !mob.hasPotionEffect(PotionEffectType.SLOWNESS))
                    mob.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS,120,0,true,false,false));
                if (searches>=6 || mob.getPathfinder().hasPath()) continue;
                searches++;
                seek(mob);
            }
        }
    }

    private void seek(Mob mob) {
        Block origin=mob.getLocation().getBlock();
        for (int r=1;r<=6;r++) for (int x=-r;x<=r;x++) for (int z=-r;z<=r;z++) {
            if (Math.max(Math.abs(x),Math.abs(z))!=r || !loaded(origin,x,z)) continue;
            for (int y=-1;y<=1;y++) {
                Block fire=origin.getRelative(x,y,z);
                if (!ColdManager.isFire(fire) || !(fire.getBlockData() instanceof org.bukkit.block.data.Lightable)) continue;
                Location best=null;
                double bestDistance=Double.MAX_VALUE;
                for (BlockFace face:SIDES) {
                    if (!loaded(fire,face.getModX()*2,face.getModZ()*2)) continue;
                    Block gap=fire.getRelative(face);
                    if (!gap.isPassable() || gap.isLiquid()) continue;
                    Block goal=fire.getRelative(face,2).getRelative(0,-y,0);
                    if (!goal.isEmpty() || !goal.getRelative(BlockFace.UP).isEmpty()
                            || !goal.getRelative(BlockFace.DOWN).getType().isSolid()
                            || ColdManager.isFire(goal.getRelative(BlockFace.DOWN)) || goal.getRelative(BlockFace.DOWN).getType()==Material.MAGMA_BLOCK) continue;
                    Location target=goal.getLocation().add(.5,0,.5);
                    double distance=mob.getLocation().distanceSquared(target);
                    if (distance<bestDistance) { bestDistance=distance; best=target; }
                }
                if (best!=null && (bestDistance<=2 || mob.getPathfinder().moveTo(best,.75))) return;
            }
        }
    }
}
