package dev.winterdynamic;

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

public final class WinterDynamic extends JavaPlugin {

    private WeatherManager weather;
    private SnowManager snow;
    private ColdManager cold;
    private BarManager bars;
    private long ticks;
    private WinterLife life;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        weather = new WeatherManager(this);
        if (weather.getWorld() == null) {
            getLogger().severe("Мир из config.yml не найден, плагин выключен");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        snow = new SnowManager(this, weather);
        cold = new ColdManager(this, weather);
        bars = new BarManager(this, weather);
        var events = getServer().getPluginManager();
        cold.instrument.register();
        events.registerEvents(cold.instrument,this);
        events.registerEvents(cold, this);
        events.registerEvents(snow, this);
        life = new WinterLife(this);
        events.registerEvents(life,this);
        events.registerEvents(snow.ice,this);
        weather.restore();

        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS,
                event -> event.registrar().register(WinterCommands.build(this), "Погода и снег Winter Dynamic"));

        // 1 тик = 50 мс. Шаг снега каждые 5 тиков, секундные события каждые 20 тиков.
        Bukkit.getScheduler().runTaskTimer(this, this::tick, 1L, 1L);
        getLogger().info("WinterDynamic 2.1.6 загружен");
    }

    @Override
    public void onDisable() {
        if (snow != null) snow.settle();
        if (cold != null) cold.instrument.unregister();
        if (bars != null) bars.hideAll();
        if (weather != null && weather.getWorld() != null) weather.shutdown();
    }

    private void tick() {
        ticks++;
        if (ticks % 2 == 0) cold.particles(ticks);
        if (ticks % 5 == 0) {
            snow.step();
        }
        if (ticks % 20 == 0) {
            weather.tickSecond();
            cold.tickSecond();
            life.tick();
            bars.tickSecond();
        }
    }

    public WeatherManager getWeather() { return weather; }
    public SnowManager getSnow() { return snow; }
    public ColdManager getCold() { return cold; }
    public BarManager getBars() { return bars; }
}
