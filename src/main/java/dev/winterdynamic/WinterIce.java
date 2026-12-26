package dev.winterdynamic;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.data.Levelled;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.persistence.PersistentDataType;

/** Only source water converted by this plugin has a strength record. */
final class WinterIce implements Listener {
    private final WinterDynamic plugin;
    private final WeatherManager weather;
    private final SnowManager snow;
    private final boolean enabled;
    private final Map<Long,Long> cooldown=new HashMap<>();
    private Block forming;

    WinterIce(WinterDynamic plugin,WeatherManager weather,SnowManager snow) {
        this.plugin=plugin;
        this.weather=weather;
        this.snow=snow;
        enabled=plugin.getConfig().getBoolean("features.freezing-water",true);
    }

    private NamespacedKey mark(Block b) {
        return new NamespacedKey(plugin,"ice_"+(b.getX()&15)+"_"+b.getY()+"_"+(b.getZ()&15));
    }

    private int strength(Block b) {
        if (b.getType()!=Material.ICE) return 0;
        return b.getChunk().getPersistentDataContainer().getOrDefault(mark(b),PersistentDataType.BYTE,(byte)0);
    }

    private void set(Block b,int value) {
        var data=b.getChunk().getPersistentDataContainer();
        if (value==0) data.remove(mark(b));
        else data.set(mark(b),PersistentDataType.BYTE,(byte)value);
    }

    private boolean water(Block b) {
        return b.getType()==Material.WATER && b.getBlockData() instanceof Levelled level && level.getLevel()==0;
    }

    // 0 = unsupported, 1 = farm, 2 = shore, 3 = next to an existing ice sheet.
    private int edge(Block b) {
        boolean shore=false, sheet=false, farm=false;
        for (var face:WinterLife.SIDES) {
            if (!WinterLife.loaded(b,face.getModX(),face.getModZ())) return 0;
            Block n=b.getRelative(face);
            farm |= n.getType()==Material.FARMLAND;
            shore |= SnowManager.GROUND.contains(n.getType()) || n.getType()==Material.SNOW_BLOCK;
            sheet |= n.getType()==Material.ICE || n.getType()==Material.PACKED_ICE;
        }
        if (farm) return 1;
        if (!shore && !sheet) return 0;
        Block bottom=b.getRelative(0,-1,0);
        for (int i=0;i<32 && bottom.getType()==Material.WATER && bottom.getY()>b.getWorld().getMinHeight();i++)
            bottom=bottom.getRelative(0,-1,0);
        if (!SnowManager.GROUND.contains(bottom.getType())) return 0;
        return shore?2:3;
    }

    void prune(long step) { cooldown.values().removeIf(t->t<=step); }

    void visit(Block b,long step) {
        if (!enabled || b.getY()<=b.getWorld().getMinHeight() || b.getY()>=b.getWorld().getMaxHeight()-1) return;
        long pos=b.getBlockKey();
        if (cooldown.getOrDefault(pos,0L)>step) return;
        double air=weather.air();
        if (water(b)) {
            if (air>-5 || !b.getRelative(0,1,0).isEmpty()) return;
            int edge=edge(b);
            if (edge==0 || (edge==1 && air>-10) || (edge==3 && air>-8)) return;
            if (ThreadLocalRandom.current().nextDouble()>(edge==3?.32:.85)) return;
            if (WinterLife.nearFire(b,5) || b.getLightFromBlocks()>=11) return;
            if (freeze(b)) cooldown.put(pos,step+240);
            return;
        }
        int value=strength(b);
        if (value==0) return;
        if (air>0 || (b.getLightFromBlocks()>6 && WinterLife.nearFire(b,5))) {
            if (value==1) {
                if (melt(b)) cooldown.put(pos,step+240);
            } else {
                set(b,value-1);
                cracks(b,value-1);
                cooldown.put(pos,step+120);
            }
        } else if (air<=-14 && value<3) {
            set(b,value+1);
            cracks(b,value+1);
            cooldown.put(pos,step+240);
        }
    }

    private boolean freeze(Block b) {
        if (!water(b)) return false;
        var state=b.getState();
        state.setType(Material.ICE);
        forming=b;
        try {
            if (!new BlockFormEvent(b,state).callEvent() || !water(b)
                    || state.getType()!=Material.ICE || !state.update(true,false)) return false;
        } finally { forming=null; }
        set(b,1);
        return true;
    }

    private boolean melt(Block b) {
        if (strength(b)==0 || !b.getRelative(0,1,0).isEmpty()) return false;
        var state=b.getState();
        state.setType(Material.WATER);
        if (!new BlockFadeEvent(b,state).callEvent() || b.getType()!=Material.ICE
                || state.getType()!=Material.WATER || !state.update(true,false)) return false;
        set(b,0);
        cracks(b,0);
        return true;
    }

    private void cracks(Block b,int value) {
        for (Player p:b.getWorld().getPlayers()) {
            if (p.getLocation().distanceSquared(b.getLocation())<=32*32)
                p.sendBlockDamage(b.getLocation(),value==1?.8f:value==2?.4f:0f,
                        Long.hashCode(b.getBlockKey()) | Integer.MIN_VALUE);
        }
    }

    @EventHandler(ignoreCancelled=true)
    public void cross(PlayerMoveEvent e) {
        Player p=e.getPlayer();
        if (!enabled || !e.hasChangedBlock() || p.getWorld()!=weather.getWorld()
                || e.getTo().getWorld()!=weather.getWorld() || p.isFlying() || p.isInsideVehicle()
                || p.isGliding() || (p.getGameMode()!=GameMode.SURVIVAL && p.getGameMode()!=GameMode.ADVENTURE)) return;
        Block b=e.getTo().getBlock().getRelative(0,-1,0);
        if (strength(b)!=1 || Math.abs(e.getTo().getY()-b.getY()-1)>.1) return;
        cracks(b,1);
        double chance=p.isSneaking()?.02:p.isSprinting()?.36:.13;
        if (ThreadLocalRandom.current().nextDouble()<chance && melt(b)) {
            b.getWorld().playSound(b.getLocation(),Sound.BLOCK_GLASS_BREAK,.8f,.8f);
            cooldown.put(b.getBlockKey(),snow.time()+360);
        }
    }

    @EventHandler(ignoreCancelled=true)
    public void form(BlockFormEvent e) {
        Block b=e.getBlock();
        if (enabled && !b.equals(forming) && b.getWorld()==weather.getWorld() && e.getNewState().getType()==Material.ICE
                && water(b) && snow.winter(b.getLocation())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled=true,priority=EventPriority.MONITOR)
    public void placed(BlockPlaceEvent e) {
        Block b=e.getBlockPlaced();
        if (b.getWorld()==weather.getWorld() && b.getType()==Material.ICE) set(b,0);
    }

    @EventHandler(ignoreCancelled=true,priority=EventPriority.MONITOR)
    public void broken(BlockBreakEvent e) {
        Block b=e.getBlock();
        if (b.getWorld()==weather.getWorld() && strength(b)>0) set(b,0);
    }

    @EventHandler(ignoreCancelled=true,priority=EventPriority.MONITOR)
    public void fade(BlockFadeEvent e) {
        Block b=e.getBlock();
        if (b.getWorld()==weather.getWorld() && strength(b)>0)
            Bukkit.getScheduler().runTask(plugin,()->{
                if (loaded(b) && b.getType()!=Material.ICE) set(b,0);
            });
    }

    private boolean loaded(Block b) {
        return b.getWorld().isChunkLoaded(b.getX()>>4,b.getZ()>>4);
    }

    @EventHandler(ignoreCancelled=true)
    public void dry(MoistureChangeEvent e) {
        Block b=e.getBlock();
        if (!enabled || b.getWorld()!=weather.getWorld() || b.getType()!=Material.FARMLAND) return;
        if (!(e.getNewState().getBlockData() instanceof org.bukkit.block.data.type.Farmland soil)
                || soil.getMoisture()>0) return;
        for(int x=-4;x<=4;x++) for(int z=-4;z<=4;z++) {
            if (WinterLife.loaded(b,x,z) && strength(b.getRelative(x,0,z))>0) {
                e.setCancelled(true);
                return;
            }
        }
    }
}
