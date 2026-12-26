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

import java.util.Map;
import java.util.HashMap;
import java.util.UUID;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;

public final class ColdManager implements Listener {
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

    final Thermometer instrument;
    private SkillsHud hud;
    private final WeatherManager weather;
    private final SnowManager snow;
    private final NamespacedKey body, damp, meal, hideFlakes;
    private final boolean enabled, effects, heating, slowness;
    private final double difficulty;
    private final int radius, roomRay;
    private int clock;
    private record Sample(int x,int y,int z,int expires,Source source,boolean room,boolean roof) {}
    private record Source(long anchor, double heat) {}
    private final Map<UUID,Sample> samples = new HashMap<>();
    private final Map<Long,Double> rooms = new HashMap<>();

    ColdManager(WinterDynamic plugin, WeatherManager weather) {
        instrument = new Thermometer(plugin,this);
        if (plugin.getServer().getPluginManager().isPluginEnabled("AuraSkills")) {
            try {
                hud=new SkillsHud(plugin);
                plugin.getLogger().info("AuraSkills HUD enabled");
            } catch (LinkageError | RuntimeException e) {
                plugin.getLogger().warning("AuraSkills HUD unavailable: "+e);
            }
        }
        this.weather = weather;
        snow = plugin.getSnow();
        hideFlakes = new NamespacedKey(plugin,"hide_blizzard_particles");
        body = new NamespacedKey(plugin,"warmth");
        damp = new NamespacedKey(plugin,"wet");
        meal = new NamespacedKey(plugin,"meal");
        var cfg = plugin.getConfig();
        enabled = cfg.getBoolean("features.temperature",true) && cfg.getBoolean("cold.enabled",true);
        effects = cfg.getBoolean("features.atmospheric-effects",true);
        heating = cfg.getBoolean("features.indoor-heating",true);
        slowness = cfg.getBoolean("cold.slowness-with-few-pieces",true);
        radius = Math.clamp(cfg.getInt("cold.room-heat-radius",8),2,12);
        roomRay = Math.clamp(cfg.getInt("cold.room-wall-ray",10),2,16);
        difficulty = switch (cfg.getString("difficulty","normal")) {
            case "easy" -> .5;
            case "hard" -> 1.5;
            case "hardcore" -> 2;
            default -> 1;
        };
    }

    @EventHandler(ignoreCancelled=true,priority=EventPriority.MONITOR)
    public void eat(PlayerItemConsumeEvent e) {
        int seconds = switch (e.getItem().getType()) {
            case MUSHROOM_STEW -> 90;
            case RABBIT_STEW -> 180;
            default -> 0;
        };
        if (seconds > 0 && enabled && e.getPlayer().getWorld() == weather.getWorld())
            e.getPlayer().getPersistentDataContainer().set(meal,PersistentDataType.INTEGER,seconds);
    }

    @EventHandler
    public void respawn(PlayerRespawnEvent e) {
        var data = e.getPlayer().getPersistentDataContainer();
        data.remove(body);
        data.remove(damp);
        data.remove(meal);
    }

    @EventHandler
    public void quit(PlayerQuitEvent e) { samples.remove(e.getPlayer().getUniqueId()); }

    public void tickSecond() {
        clock++;
        heated.clear();
        if (clock % 60 == 0) samples.values().removeIf(s -> s.expires < clock);
        if (clock % 5 == 0) rooms.replaceAll((k,v) -> v * .90);
        if (clock % 60 == 0) rooms.values().removeIf(v -> v < .2);
        for (Player p : weather.getWorld().getPlayers()) {
            if (p.isDead() || p.getGameMode()==GameMode.SPECTATOR) continue;
            process(p);
        }
    }

    boolean flakes(Player p) {
        return !p.getPersistentDataContainer().has(hideFlakes,PersistentDataType.BYTE);
    }

    void flakes(Player p, boolean on) {
        var data = p.getPersistentDataContainer();
        if (on) data.remove(hideFlakes);
        else data.set(hideFlakes,PersistentDataType.BYTE,(byte)1);
    }

    private final Set<Long> heated = new HashSet<>();
    private record Reading(double degrees,double felt,Sample sample,boolean outside) {
        String text() {
            String place = sample.room ? "В доме" : outside ? "На улице" : "Под крышей";
            return String.format(java.util.Locale.forLanguageTag("ru"),"%s %+.1f °C",place,degrees);
        }
    }

    String thermometer(Player p) {
        if (p.getWorld()!=weather.getWorld() || !snow.winter(p.getLocation()))
            return "Вне зоны зимнего климата";
        return read(p,false).text();
    }

    private Reading read(Player p, boolean advance) {
        var loc = p.getLocation();
        int x = loc.getBlockX(), y = loc.getBlockY(), z = loc.getBlockZ();
        World w = weather.getWorld();
        boolean outside = surface(w,x,z) <= y;
        var climate = weather.climate;
        boolean storm = weather.getMode()==WeatherManager.Mode.BLIZZARD;
        double wind = !climate.windy ? 0 : storm ? Math.max(climate.wind,15) : climate.wind;
        double air = weather.air() - Math.max(0,y-w.getSeaLevel())*.06;
        Sample sample = samples.get(p.getUniqueId());
        if (sample == null || sample.expires <= clock || sample.roof == outside
                || Math.abs(sample.x-x)+Math.abs(sample.y-y)+Math.abs(sample.z-z)>4) {
            boolean room = !outside && wallCount(w,x,y+1,z)>=3;
            Source heat = !room || heating ? scan(w,x,y,z,room) : new Source(key(x,y,z),0);
            sample = new Sample(x,y,z,clock+3+Math.floorMod(p.getEntityId(),3),heat,room,!outside);
            samples.put(p.getUniqueId(),sample);
        }
        if (sample.room) {
            long cell = sample.source.anchor;
            double retained = rooms.getOrDefault(cell,0.0);
            if (advance && sample.source.heat > 0 && heated.add(cell)) {
                retained = Math.min(sample.source.heat,retained + 1.1);
                rooms.put(cell,retained);
            }
            air = Math.max(-5,air*.25) + retained;
        } else air += sample.source.heat + (outside ? 0 : 4);
        return new Reading(air, outside ? air - wind*.42 : air, sample, outside);
    }

    private void process(Player p) {
        var loc = p.getLocation();
        var data = p.getPersistentDataContainer();
        int food = data.getOrDefault(meal,PersistentDataType.INTEGER,0);
        if (food > 0) data.set(meal,PersistentDataType.INTEGER,food-1);
        if (!snow.winter(loc)) {
            data.remove(body);
            data.remove(damp);
            return;
        }
        boolean measuring = instrument.held(p);
        Reading r = read(p,true);
        if (measuring) instrument.update(p,r.degrees);
        Sample sample = r.sample;
        double air = r.felt;
        if (effects && r.outside) atmosphere(p,weather.getMode()==WeatherManager.Mode.BLIZZARD);
        if (!enabled || p.getGameMode()==GameMode.CREATIVE) {
            if (hud!=null && hud.show(p,r.text(),-1,false)) return;
            if (measuring) p.sendActionBar(Component.text(r.text(),NamedTextColor.AQUA));
            return;
        }
        int wet = p.isInWater() ? 75 : Math.max(0,data.getOrDefault(damp,PersistentDataType.INTEGER,0)
                - (sample.source.heat>=10 ? 6 : 1));
        if (wet > 0) data.set(damp,PersistentDataType.INTEGER,wet);
        else data.remove(damp);
        double before = data.getOrDefault(body,PersistentDataType.DOUBLE,100.0);
        double warmth = Thermal.next(before,air,leatherPieces(p.getInventory()),wet>0,p.isSprinting(),
                food>0,p.isSleeping() || p.hasPotionEffect(PotionEffectType.FIRE_RESISTANCE),difficulty);
        if (effects && warmth < 35 && p.getFreezeTicks() < 45 && p.getMaxFreezeTicks()>45 && !p.isInWater())
            p.setFreezeTicks((int)Math.min(p.getMaxFreezeTicks()-1,45+(35-warmth)*2));
        if (warmth >= 100) data.remove(body);
        else data.set(body,PersistentDataType.DOUBLE,warmth);
        if (warmth < 30 && slowness && !p.hasPotionEffect(PotionEffectType.SLOWNESS))
            p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS,42,0,true,false,false));
        if (warmth <= 0 && clock%5==0) p.damage(1);
        if (hud!=null && hud.show(p,measuring?r.text():Math.round(r.degrees)+"°C",(int)warmth,wet>0)) return;
        if (warmth < 80 || wet > 0) {
            boolean rising = warmth > before;
            String label = rising ? "🔥 Согреваетесь" : warmth < 25 ? "❄ Найдите укрытие!" : "❄ Прохладно";
            p.sendActionBar(Component.text((measuring ? r.text()+" · " : "")+label+" "+(int)warmth+"%"+(wet>0 ? " · Мокро" : ""),
                    rising ? NamedTextColor.GOLD : NamedTextColor.AQUA));
        } else if (measuring) {
            p.sendActionBar(Component.text(r.text(),NamedTextColor.AQUA));
        }
    }

    void particles(long ticks) {
        if (!effects) return;
        var mode = weather.getMode();
        boolean storm = mode == WeatherManager.Mode.BLIZZARD;
        Climate c = weather.climate;
        var rng = java.util.concurrent.ThreadLocalRandom.current();
        World w = weather.getWorld();
        if (!storm && (mode != WeatherManager.Mode.SNOW || ticks%10!=0)) return;
        double pulse = .5 + .32*Math.sin(ticks*.052) + .18*Math.sin(ticks*.123);
        for (Player p : w.getPlayers()) {
            if (p.isDead() || p.getGameMode()==GameMode.SPECTATOR) continue;
            if (storm && !flakes(p)) continue;
            var loc = p.getLocation();
            if (!snow.winter(loc) || surface(w,loc.getBlockX(),loc.getBlockZ()) > loc.getBlockY()) continue;
            var eye = p.getEyeLocation();
            double yaw = Math.toRadians(eye.getYaw());
            double fx = -Math.sin(yaw), fz = Math.cos(yaw);
            boolean white = storm && c.whiteout();
            double speed = !c.windy ? 0 : storm ? .34 + pulse*.38 : .06;
            double vx = speed*c.dx(), vz = speed*c.dz();
            int streaks = storm ? (white ? 26 : 16) + (int)(12*pulse) : 3;
            // A broad flurry plus individual upwind streaks across the player's view.
            if (storm) {
                p.spawnParticle(Particle.SNOWFLAKE,eye.clone().add(fx*3,1,fz*3),
                        white ? 65 : 35,3.8,2.1,3.8,.075);
            }
            for (int i=0;i<streaks;i++) {
                double x = eye.getX()+fx*3-vx*5+rng.nextDouble(-5,5);
                double z = eye.getZ()+fz*3-vz*5+rng.nextDouble(-5,5);
                double y = eye.getY()+rng.nextDouble(-1.3,4);
                p.spawnParticle(Particle.SNOWFLAKE,x,y,z,0,vx,rng.nextDouble(-.20,-.06),vz,1);
            }
        }
    }

    private void atmosphere(Player p,boolean storm) {
        var eye = p.getEyeLocation();
        Climate c = weather.climate;
        if (storm || weather.getMode()==WeatherManager.Mode.SNOW) {
            if (storm && c.whiteout() && !p.hasPotionEffect(PotionEffectType.DARKNESS))
                p.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS,60,0,true,false,false));
        } else if (c.lights() && weather.getMode()==WeatherManager.Mode.CLEAR) {
            for(int i=-18;i<=18;i++) {
                var color = org.bukkit.Color.fromRGB(65,200+i*2,185+i*3);
                p.spawnParticle(Particle.DUST,eye.clone().add(i,15+2*Math.sin(i*.3+clock*.3),-12),
                        5,.45,1,.4,0,new Particle.DustOptions(color,2f));
            }
        }
    }

    static boolean isFire(Block b) {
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

    // Bounded flood fill through passable cells. Open exterior doors leak heat.
    private Source scan(World w,int x,int y,int z,boolean room) {
        record Node(int x,int y,int z,int distance) {}
        var seen = new HashSet<Long>();
        var queue = new ArrayDeque<Node>();
        queue.add(new Node(x,y,z,0));
        seen.add(key(x,y,z));
        double heat = 0;
        long anchor = key(x,y,z);
        boolean draft = false;
        int limit = room ? radius : 4;
        while (!queue.isEmpty() && seen.size()<1100) {
            var n = queue.remove();
            if (n.distance>=limit) continue;
            for (int[] o : NEIGHBORS) {
                int nx=n.x+o[0],ny=n.y+o[1],nz=n.z+o[2];
                if (ny<w.getMinHeight() || ny>=w.getMaxHeight() || !w.isChunkLoaded(nx>>4,nz>>4)
                        || !seen.add(key(nx,ny,nz))) continue;
                Block b=w.getBlockAt(nx,ny,nz);
                if (isHeat(b)) {
                    double power = isFire(b) ? 25 : 3;
                    heat=Math.max(heat,power*(room ? 1 : 1-n.distance*.18));
                }
                if (!passable(b)) continue;
                if (room && surface(w,nx,nz)<=ny) {
                    draft=true;
                    continue;
                }
                anchor = Math.min(anchor,key(nx,ny,nz));
                queue.add(new Node(nx,ny,nz,n.distance+1));
            }
        }
        return new Source(anchor,draft ? heat*.35 : heat);
    }

    boolean greenhouse(Block crop) {
        World w = crop.getWorld();
        int x=crop.getX(), y=crop.getY(), z=crop.getZ();
        return heating && surface(w,x,z)>y && wallCount(w,x,y+1,z)>=3
                && scan(w,x,y,z,true).heat >= 8;
    }

    private int wallCount(World w, int x, int y, int z) {
        int walls = 0;
        for (int[] d : HORIZONTAL) {
            for (int i = 1; i <= roomRay; i++) {
                if (!w.isChunkLoaded((x+d[0]*i)>>4,(z+d[1]*i)>>4)) break;
                if (obstructed(w, x + d[0] * i, y, z + d[1] * i)) {
                    walls++;
                    break;
                }
            }
        }
        return walls;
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
