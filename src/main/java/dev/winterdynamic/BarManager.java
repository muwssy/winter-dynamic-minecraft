package dev.winterdynamic;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/** Полоса (bossbar) с обратным отсчётом до события и во время него. Работает вместе с чатом. */
public final class BarManager {

    private final WinterDynamic plugin;
    private final WeatherManager weather;
    private final BossBar bar = BossBar.bossBar(Component.empty(), 0f, BossBar.Color.WHITE, BossBar.Overlay.PROGRESS);
    private final Set<Player> shown = new HashSet<>();
    private boolean enabled;

    BarManager(WinterDynamic plugin, WeatherManager weather) {
        this.plugin = plugin;
        this.weather = weather;
        this.enabled = plugin.getConfig().getBoolean("bossbar.enabled", true);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean value) {
        enabled = value;
        plugin.getConfig().set("bossbar.enabled", value);
        plugin.saveConfig();
        if (!value) hideAll();
    }

    public void tickSecond() {
        if (!enabled) {
            hideAll();
            return;
        }

        WeatherManager.Event active = weather.getActive();
        WeatherManager.Event pend = weather.getPending();

        if (active != null) {
            int total = Math.max(1, weather.getActiveTotalSec());
            bar.name(Component.text()
                    .append(WeatherManager.eventTitle(active))
                    .append(Component.text(" · осталось " + clock(weather.getActiveSec()), NamedTextColor.GRAY))
                    .build());
            bar.progress(clamp(weather.getActiveSec() / (float) total));
            bar.color(color(active));
        } else if (pend != null) {
            int total = Math.max(1, weather.getPendingTotalSec());
            bar.name(Component.text()
                    .append(Component.text("Прогноз: через " + clock(weather.getPendingSec()) + " будет ", NamedTextColor.GRAY))
                    .append(WeatherManager.eventName(pend))
                    .build());
            bar.progress(clamp(1f - weather.getPendingSec() / (float) total));
            bar.color(color(pend));
        } else {
            hideAll();
            return;
        }

        sync(new HashSet<>(weather.getWorld().getPlayers()));
    }

    public void hideAll() {
        for (Player p : shown) {
            p.hideBossBar(bar);
        }
        shown.clear();
    }

    private void sync(Set<Player> want) {
        for (Player p : new ArrayList<>(shown)) {
            if (!want.contains(p) || !p.isOnline()) {
                p.hideBossBar(bar);
                shown.remove(p);
            }
        }
        for (Player p : want) {
            if (shown.add(p)) {
                p.showBossBar(bar);
            }
        }
    }

    static String clock(int sec) {
        int s = Math.max(0, sec);
        return (s / 60) + ":" + String.format("%02d", s % 60);
    }

    private static float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static BossBar.Color color(WeatherManager.Event e) {
        return switch (e) {
            case SNOWFALL -> BossBar.Color.WHITE;
            case THAW -> BossBar.Color.GREEN;
            case BLIZZARD -> BossBar.Color.BLUE;
        };
    }
}
