package dev.winterdynamic;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Погода и события. Состояние сохраняется в data.yml и восстанавливается после перезапуска.
 */
public final class WeatherManager {

    public enum Mode { CLEAR, SNOW, BLIZZARD, NATURAL }
    public enum Event { SNOWFALL, THAW, BLIZZARD }

    private static final int SAVE_EVERY_SEC = 30;

    private final WinterDynamic plugin;
    private final World world;
    private final File dataFile;

    private Mode mode;
    private Mode prevMode;
    private int maxLayers;

    private Event active;
    private int activeSec;
    private int activeTotalSec;

    private Event pending;
    private int pendingSec;
    private int pendingTotalSec;
    private boolean pendingNoticed;
    private final int startDelayMinSec;
    private final int startDelayMaxSec;
    private int forecastSec;

    private boolean randomEnabled;
    private int randomSec;
    private final int randomIntervalSec;
    private final int randomChance;
    private final Event[] randomPool;

    private final int durationMinSec;
    private final int durationMaxSec;

    private boolean smsPrefix;
    private int secondsSinceSave;

    WeatherManager(WinterDynamic plugin) {
        this.plugin = plugin;
        var cfg = plugin.getConfig();
        this.world = Bukkit.getWorld(cfg.getString("world", "world"));
        this.dataFile = new File(plugin.getDataFolder(), "data.yml");

        this.smsPrefix = cfg.getBoolean("chat.sms-prefix", true);
        // длительность каждого события выбирается случайно между min и max (сек)
        this.durationMinSec = Math.max(10, cfg.getInt("events.duration-min-seconds", 180));
        this.durationMaxSec = Math.max(durationMinSec, cfg.getInt("events.duration-max-seconds", 1200));
        // событие с прогнозом стартует через случайное время от min до max (сек)
        this.startDelayMinSec = Math.max(10, cfg.getInt("events.start-delay-min-seconds", 180));
        this.startDelayMaxSec = Math.max(startDelayMinSec, cfg.getInt("events.start-delay-max-seconds", 1200));
        this.randomIntervalSec = cfg.getInt("events.random-interval-seconds", 1200);
        this.randomChance = cfg.getInt("events.random-chance-percent", 35);
        this.randomPool = parsePool(cfg.getStringList("events.random-pool"));

        // значения из config.yml, которые перекрывает data.yml
        var d = YamlConfiguration.loadConfiguration(dataFile);
        this.mode = parseMode(d.getString("mode"), Mode.NATURAL);
        this.prevMode = parseMode(d.getString("prevMode"), Mode.NATURAL);
        this.maxLayers = clampLayers(d.getInt("maxLayers", cfg.getInt("snow.max-layers", 4)));
        this.forecastSec = d.getInt("forecastSec", cfg.getInt("events.forecast-seconds", 300));
        this.randomEnabled = d.getBoolean("randomEnabled", cfg.getBoolean("events.random-enabled", true));
        this.randomSec = d.getInt("randomSec", randomIntervalSec);
        this.active = parseEvent(d.getString("active"));
        this.activeSec = d.getInt("activeSec", 0);
        this.activeTotalSec = d.getInt("activeTotalSec", activeSec);
        this.pending = parseEvent(d.getString("pending"));
        this.pendingSec = d.getInt("pendingSec", 0);
        this.pendingTotalSec = d.getInt("pendingTotalSec", pendingSec);
        this.pendingNoticed = d.getBoolean("pendingNoticed", false);
    }

    // ---------- геттеры ----------

    public World getWorld() { return world; }
    public Mode getMode() { return mode; }
    public Event getActive() { return active; }
    public int getActiveSec() { return activeSec; }
    public int getActiveTotalSec() { return activeTotalSec; }
    public Event getPending() { return pending; }
    public int getPendingSec() { return pendingSec; }
    public int getPendingTotalSec() { return pendingTotalSec; }
    public int getMaxLayers() { return maxLayers; }
    public int getForecastSec() { return forecastSec; }
    public boolean isRandomEnabled() { return randomEnabled; }
    public boolean isSmsPrefix() { return smsPrefix; }

    // ---------- запуск и выключение ----------

    /** Вызывается после проверки мира: применяет сохранённую погоду. */
    void restore() {
        applyWorld();
        plugin.getLogger().info("Погода восстановлена: " + mode);
    }

    /** Сохраняет состояние и возвращает обычный ход погоды миру. */
    void shutdown() {
        save();
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "gamerule advance_weather true");
    }

    // ---------- ручное управление (только админы, проверка в командах) ----------

    public void setMode(Mode newMode) {
        if (active != null) {
            announceEnd(active);
            active = null;
            activeSec = 0;
            activeTotalSec = 0;
        }
        if (newMode != mode) {
            Mode old = mode;
            mode = newMode;
            broadcast(sms().append(text("Закончилось: ", NamedTextColor.WHITE)).append(modeName(old)));
            broadcast(sms().append(text("Началось: ", NamedTextColor.WHITE)).append(modeName(newMode)));
        }
        applyWorld();
    }

    public void setMaxLayers(int layers) {
        maxLayers = clampLayers(layers);
        applyWorld();
    }

    public void setForecastSec(int sec) {
        forecastSec = sec;
        save();
    }

    public void setRandomEnabled(boolean enabled) {
        randomEnabled = enabled;
        randomSec = randomIntervalSec;
        save();
    }

    public void setSmsPrefix(boolean enabled) {
        smsPrefix = enabled;
        plugin.getConfig().set("chat.sms-prefix", enabled);
        plugin.saveConfig();
    }

    /**
     * Запуск события. С прогнозом: старт через случайное время, а уведомление
     * приходит за forecastSec до старта. Без прогноза: сразу.
     */
    public void startEvent(Event e, boolean withForecast) {
        if (withForecast) {
            pending = e;
            pendingTotalSec = ThreadLocalRandom.current().nextInt(startDelayMinSec, startDelayMaxSec + 1);
            pendingSec = pendingTotalSec;
            pendingNoticed = false;
            if (forecastSec >= pendingSec) {
                pendingNoticed = true;
                announceForecast(e, pendingSec);
            }
            save();
        } else {
            startNow(e);
        }
    }

    /** Отмена ожидающего и идущего события. */
    public void cancelAll() {
        if (pending != null) {
            pending = null;
            pendingSec = 0;
            pendingTotalSec = 0;
            pendingNoticed = false;
            broadcast(sms().append(text("Ожидаемое событие отменено", NamedTextColor.WHITE)));
            save();
        }
        if (active != null) {
            endEvent();
        }
    }

    // ---------- секундный тик ----------

    public void tickSecond() {
        if (pending != null) {
            pendingSec--;
            if (!pendingNoticed && pendingSec <= forecastSec) {
                pendingNoticed = true;
                announceForecast(pending, pendingSec);
            }
            if (pendingSec <= 0) {
                Event e = pending;
                pending = null;
                pendingSec = 0;
                pendingTotalSec = 0;
                pendingNoticed = false;
                startNow(e);
            }
        }

        if (active != null) {
            activeSec--;
            if (activeSec <= 0) {
                endEvent();
            }
        }

        if (randomEnabled) {
            randomSec--;
            if (randomSec <= 0) {
                randomSec = randomIntervalSec;
                if (pending == null && active == null && randomPool.length > 0
                        && ThreadLocalRandom.current().nextInt(100) < randomChance) {
                    Event e = randomPool[ThreadLocalRandom.current().nextInt(randomPool.length)];
                    startEvent(e, true);
                }
            }
        }

        if (++secondsSinceSave >= SAVE_EVERY_SEC) {
            secondsSinceSave = 0;
            save();
        }
    }

    // ---------- внутреннее ----------

    private void startNow(Event e) {
        if (active != null) {
            endEvent();
        }
        prevMode = mode;
        active = e;
        activeSec = ThreadLocalRandom.current().nextInt(durationMinSec, durationMaxSec + 1);
        activeTotalSec = activeSec;
        mode = switch (e) {
            case SNOWFALL -> Mode.SNOW;
            case THAW -> Mode.CLEAR;
            case BLIZZARD -> Mode.BLIZZARD;
        };
        applyWorld();
        announceStart(e);
    }

    private void endEvent() {
        announceEnd(active);
        mode = prevMode;
        active = null;
        activeSec = 0;
        activeTotalSec = 0;
        applyWorld();
    }

    /** Приводит погоду мира к режиму и сохраняет состояние. */
    private void applyWorld() {
        var console = Bukkit.getConsoleSender();
        Bukkit.dispatchCommand(console, "gamerule advance_weather " + (mode == Mode.NATURAL));
        Bukkit.dispatchCommand(console, "gamerule max_snow_accumulation_height " + maxLayers);

        switch (mode) {
            case CLEAR -> {
                world.setStorm(false);
                world.setThundering(false);
            }
            case SNOW -> {
                world.setStorm(true);
                world.setThundering(false);
            }
            case BLIZZARD -> {
                world.setStorm(true);
                world.setThundering(false); // молний в буре нет
            }
            case NATURAL -> { /* погодой управляет сам мир */ }
        }
        save();
    }

    void save() {
        var d = new YamlConfiguration();
        d.set("mode", mode.name());
        d.set("prevMode", prevMode.name());
        d.set("maxLayers", maxLayers);
        d.set("forecastSec", forecastSec);
        d.set("randomEnabled", randomEnabled);
        d.set("randomSec", randomSec);
        d.set("active", active == null ? null : active.name());
        d.set("activeSec", activeSec);
        d.set("activeTotalSec", activeTotalSec);
        d.set("pending", pending == null ? null : pending.name());
        d.set("pendingSec", pendingSec);
        d.set("pendingTotalSec", pendingTotalSec);
        d.set("pendingNoticed", pendingNoticed);
        try {
            plugin.getDataFolder().mkdirs();
            d.save(dataFile);
        } catch (IOException ex) {
            plugin.getLogger().warning("Не удалось сохранить data.yml: " + ex.getMessage());
        }
    }

    // ---------- сообщения ----------

    private void announceStart(Event e) {
        broadcast(sms().append(text("Началось: ", NamedTextColor.WHITE)).append(eventTitle(e)));
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.sendActionBar(sms().append(text("Началось: ", NamedTextColor.WHITE)).append(eventTitle(e)));
        }
    }

    private void announceEnd(Event e) {
        broadcast(sms().append(text("Закончилось: ", NamedTextColor.WHITE)).append(eventTitle(e)));
    }

    private void announceForecast(Event e, int sec) {
        int min = (sec + 59) / 60;
        broadcast(sms()
                .append(text("Через " + min + " " + minuteWord(min) + " будет ", NamedTextColor.WHITE))
                .append(eventName(e)));
        bell(1.0f);
    }

    private void announceSoon(Event e) {
        broadcast(sms().append(text("Через минуту будет ", NamedTextColor.WHITE)).append(eventName(e)));
        bell(1.3f);
    }

    private void bell(float pitch) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.playSound(p.getLocation(), Sound.BLOCK_BELL_USE, SoundCategory.MASTER, 1f, pitch);
        }
    }

    private Component sms() {
        if (!smsPrefix) return Component.empty();
        return text("[SMS] ", NamedTextColor.GREEN);
    }

    private static Component text(String s, NamedTextColor c) {
        return Component.text(s, c);
    }

    private void broadcast(Component c) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.sendMessage(c);
        }
    }

    static Component modeName(Mode m) {
        return switch (m) {
            case CLEAR -> text("Ясная погода", NamedTextColor.YELLOW);
            case SNOW -> text("Снегопад", NamedTextColor.WHITE);
            case BLIZZARD -> text("Снежная буря", NamedTextColor.AQUA);
            case NATURAL -> text("Обычная погода", NamedTextColor.GRAY);
        };
    }

    static Component eventTitle(Event e) {
        return switch (e) {
            case SNOWFALL -> text("Суточный снегопад", NamedTextColor.WHITE);
            case THAW -> text("Оттепель", NamedTextColor.GREEN);
            case BLIZZARD -> text("Снежная буря", NamedTextColor.AQUA);
        };
    }

    static Component eventName(Event e) {
        return switch (e) {
            case SNOWFALL -> text("суточный снегопад", NamedTextColor.WHITE);
            case THAW -> text("оттепель", NamedTextColor.GREEN);
            case BLIZZARD -> text("снежная буря", NamedTextColor.AQUA);
        };
    }

    static String minuteWord(int n) {
        int last = n % 10;
        int lastTwo = n % 100;
        if (last == 1 && lastTwo != 11) return "минуту";
        if (last >= 2 && last <= 4 && (lastTwo < 12 || lastTwo > 14)) return "минуты";
        return "минут";
    }

    // ---------- помощники ----------

    private static Mode parseMode(String s, Mode def) {
        if (s == null) return def;
        try {
            return Mode.valueOf(s.toUpperCase());
        } catch (IllegalArgumentException ex) {
            return def;
        }
    }

    private static Event parseEvent(String s) {
        if (s == null) return null;
        try {
            return Event.valueOf(s.toUpperCase());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static Event[] parsePool(List<String> names) {
        var list = new ArrayList<Event>();
        for (String n : names) {
            Event e = parseEvent(n);
            if (e != null) list.add(e);
        }
        return list.isEmpty() ? Event.values() : list.toArray(new Event[0]);
    }

    private static int clampLayers(int v) {
        return Math.max(1, Math.min(8, v));
    }
}
