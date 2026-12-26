package dev.winterdynamic;

import dev.aurelium.auraskills.api.AuraSkillsApi;
import dev.aurelium.auraskills.api.event.skill.XpGainEvent;
import net.kyori.adventure.text.Component;
import static net.kyori.adventure.text.format.NamedTextColor.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerQuitEvent;
import java.util.*;
import java.util.concurrent.TimeUnit;

final class SkillsHud implements Listener {
    private final WinterDynamic plugin;
    private final AuraSkillsApi api=AuraSkillsApi.get();
    private record Gain(String skill,double amount,long until) {}
    private final Map<UUID,Gain> gains=new HashMap<>();
    private boolean failed;

    SkillsHud(WinterDynamic plugin) {
        this.plugin=plugin;
        plugin.getServer().getPluginManager().registerEvents(this,plugin);
    }

    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void xp(XpGainEvent event) {
        if (failed || event.getAmount()<=0 || event.getPlayer()==null) return;
        UUID id=event.getPlayer().getUniqueId();
        String skill=event.getSkill().getDisplayName(Locale.forLanguageTag("ru"),false);
        double amount=event.getAmount();
        if (event.isAsynchronous()) {
            plugin.getServer().getScheduler().runTask(plugin,()->recordGain(id,skill,amount));
        } else recordGain(id,skill,amount);
    }

    private void recordGain(UUID id,String skill,double amount) {
        long now=System.nanoTime();
        Gain last=gains.get(id);
        if (last!=null && last.until>now && last.skill.equals(skill)) amount+=last.amount;
        gains.put(id,new Gain(skill,amount,now+TimeUnit.SECONDS.toNanos(4)));
    }

    @EventHandler
    public void quit(PlayerQuitEvent e) { gains.remove(e.getPlayer().getUniqueId()); }

    boolean show(Player p,String temperature,int warmth,boolean wet) {
        if (failed) return false;
        try {
            var user=api.getUser(p.getUniqueId());
            if (user==null || !user.isLoaded()) return false;
            var line=render(p.getUniqueId(),temperature,warmth,wet,p.getHealth(),p.getMaxHealth(),
                    user.getMana(),user.getMaxMana());
            user.pauseActionBar(2,TimeUnit.SECONDS);
            p.sendActionBar(line);
            return true;
        } catch (RuntimeException | LinkageError e) {
            failed=true;
            plugin.getLogger().warning("AuraSkills HUD disabled: "+e);
            return false;
        }
    }

    private Component render(UUID id,String temp,int warmth,boolean wet,double hp,double maxHp,double mana,double maxMana) {
        Gain g=gains.get(id);
        if (g!=null && System.nanoTime()>=g.until) { gains.remove(id); g=null; }
        Component line=Component.text("❤ "+(int)Math.ceil(hp)+"/"+Math.round(maxHp)+"  ",RED)
                .append(Component.text("❄ "+temp,AQUA));
        if (warmth>=0) line=line.append(Component.text("  "+(warmth<25?"Укрытие! ":"Тепло ")+warmth+"%",
                warmth<25?RED:GOLD));
        if (wet) line=line.append(Component.text(" Мокро",BLUE));
        if (g==null) return line.append(Component.text("  ✦ "+(int)mana+"/"+Math.round(maxMana),LIGHT_PURPLE));
        String xp=java.math.BigDecimal.valueOf(g.amount).setScale(2,java.math.RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString();
        return line.append(Component.text("  "+g.skill+" +"+xp+" XP",GREEN));
    }
}
