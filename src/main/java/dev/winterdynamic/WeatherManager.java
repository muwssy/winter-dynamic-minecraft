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
    final Climate climate;
    private int clock;
    private String warning = "";

    private final int durationMinSec;
    private final int durationMaxSec;

    private boolean smsPrefix;
    private int secondsSinceSave;

    WeatherManager(WinterDynamic plugin) {
        this.plugin = plugin;
        var cfg = plugin.getConfig();
        String name = cfg.getString("world", "auto");
        this.world = name.equalsIgnoreCase("auto") ? Bukkit.getWorlds().stream()
                .filter(w -> w.getEnvironment() == World.Environment.NORMAL).findFirst().orElse(null)
                : Bukkit.getWorld(name);
        this.dataFile = new File(plugin.getDataFolder(), "data.yml");

        this.smsPrefix = cfg.getBoolean("chat.sms-prefix", true);
        // длительность каждого события выбирается случайно между min и max (сек)
        this.durationMinSec = Math.max(10, cfg.getInt("events.duration-min-seconds", 180));
        this.durationMaxSec = Math.max(durationMinSec, cfg.getInt("events.duration-max-seconds", 1200));
        // событие с прогнозом стартует через случайное время от min до max (сек)
        this.startDelayMinSec = Math.max(10, cfg.getInt("events.start-delay-min-seconds", 180));
        this.startDelayMaxSec = Math.max(startDelayMinSec, cfg.getInt("events.start-delay-max-seconds", 1200));
        climate = new Climate(new java.util.Random(), cfg.getBoolean("features.rare-events", true),
                cfg.getBoolean("features.wind", true));

        // значения из config.yml, которые перекрывает data.yml
        var d = YamlConfiguration.loadConfiguration(dataFile);
        this.mode = parseMode(d.getString("mode"), Mode.NATURAL);
        this.prevMode = parseMode(d.getString("prevMode"), Mode.NATURAL);
        this.maxLayers = clampLayers(d.getInt("maxLayers", cfg.getInt("snow.max-layers", 4)));
        this.forecastSec = d.getInt("forecastSec", cfg.getInt("events.forecast-seconds", 300));
        this.randomEnabled = cfg.getBoolean("features.dynamic-weather", true) && d.getBoolean("randomEnabled", true);
        try {
            climate.restore(d.getString("climate-v2"));
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("Ошибка чтения климата " + ex.getMessage());
        }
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
    boolean automatic() { return randomEnabled && mode == Mode.NATURAL && active == null; }

    public Mode getMode() {
        if (!automatic()) return mode;
        return climate.storm() ? Mode.BLIZZARD : climate.snow ? Mode.SNOW : Mode.CLEAR;
    }

    double air() {
        if (active == Event.THAW) return 5;
        if (getMode() == Mode.BLIZZARD) return Math.min(-19, climate.temperature);
        if (getMode() == Mode.SNOW) return Math.min(-3, climate.temperature);
        return climate.temperature;
    }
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

    /** Full forecast: queue is authoritative; future climate front choices are estimates. */
    java.util.List<String> forecast() {
        var lines = new java.util.ArrayList<String>();
        lines.add("❄ Прогноз погоды · " + world.getName());
        lines.add("Сейчас: " + climate.report());
        if (active != null) {
            int until = pending != null ? Math.min(activeSec, pendingSec) : activeSec;
            lines.add("Идёт: " + eventLabel(active) + " · ещё " + BarManager.clock(until)
                    + (pending != null && pendingSec < activeSec ? " (до следующего события)" : ""));
        }
        if (pending != null) {
            lines.add("Запланировано: " + eventLabel(pending) + " · через " + BarManager.clock(pendingSec)
                    + " · длительность " + BarManager.clock(durationMinSec) + "–" + BarManager.clock(durationMaxSec));
        }
        if (active == null && pending == null) lines.add("Ручных событий в очереди нет.");
        Mode base = active != null ? prevMode : mode;
        if (base == Mode.NATURAL && !randomEnabled) lines.add("Ванильная погода: её случайные осадки не прогнозируются плагином.");
        lines.add("Оценка на ближайшие 30 минут (сценарии автоклимата, не гарантия):");
        var rows=ClimateForecast.estimate(climate,world.getTime(),clock%10);
        for (var r : rows) {
            int t=r.minutes()*60;
            String forced=null;
            if (pending != null && t>=pendingSec && t < pendingSec+durationMaxSec) {
                forced=eventLabel(pending) + (t < pendingSec+durationMinSec-1 ? " (запланировано)" : " (может ещё идти)");
            } else if (active!=null && t < activeSec && (pending==null || t<pendingSec)) {
                forced=eventLabel(active)+" (ручное)";
            } else if (base!=Mode.NATURAL) {
                forced=switch(base) { case CLEAR -> "Ясно (ручной режим)"; case SNOW -> "Снег (ручной режим)"; case BLIZZARD -> "Метель (ручной режим)"; default -> null; };
            } else if (!randomEnabled) forced="Осадки ванильные — неизвестно";
            String conditions = forced!=null ? forced :
                    "снег "+r.snow()+"%, метель "+r.storm()+"%, оттепель "+r.thaw()+"%";
            lines.add("+"+r.minutes()+" мин · "+conditions+" · климат ≈ "+r.temperature()+" °C, ветер "+r.wind()+" м/с, влажность "+r.humidity()+"%, "+r.pressure()+" гПа");
        }
        lines.add("Ручные события могут изменить температуру и осадки; пропуск ночи меняет оценку. Время — при 20 TPS.");
        return lines;
    }

    private static String eventLabel(Event e) {
        return switch(e) { case SNOWFALL -> "Снегопад"; case BLIZZARD -> "Снежная буря"; case THAW -> "Оттепель"; };
    }

    // ---------- запуск и выключение ----------

    /** Вызывается после проверки мира: применяет сохранённую погоду. */
    void restore() {
        applyWorld();
        plugin.getLogger().info("Погода восстановлена: " + mode);
    }

    /** Сохраняет состояние и возвращает обычный ход погоды миру. */
    void shutdown() {
        save();
        if (world != null && getMode() != Mode.NATURAL) world.setWeatherDuration(100);
    }

    // ---------- ручное управление (только админы, проверка в командах) ----------

    private void clearQueue() {
        pending = null;
        pendingSec = pendingTotalSec = 0;
        pendingNoticed = false;
    }

    public void setMode(Mode newMode) {
        clearQueue();
        warning = "";
        if (active != null) {
            announceEnd(active);
            active = null;
            activeSec = 0;
            activeTotalSec = 0;
        }
        if (newMode == Mode.NATURAL) world.setClearWeatherDuration(0);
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
        plugin.getConfig().set("features.dynamic-weather",enabled);
        plugin.saveConfig();
        setMode(Mode.NATURAL);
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

        if (++clock % 10 == 0) {
            climate.step(world.getTime());
            syncSky();
            if (automatic()) {
                String next = climate.great > 0 && climate.storm() ? "Великая метель. Переждите бурю в укрытии."
                        : climate.whiteout() ? "Белая мгла. Видимость падает."
                        : climate.storm() ? "Началась снежная буря."
                        : climate.lights() ? "На небе северное сияние."
                        : climate.frost() ? "Морозная ночь. Держитесь ближе к огню."
                        : climate.calm > 0 ? "Ветер стихает. Наступает затишье."
                        : air() > 0 ? "Мороз отступает. Начинается оттепель."
                        : climate.target < 994 && air() < -8 && climate.windy ? "Ветер усиливается. Возможна метель."
                        : climate.snow ? "Идёт снег." : "";
                if (!next.equals(warning) && !next.isEmpty()) broadcast(text(next, NamedTextColor.AQUA));
                warning = next;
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
        syncSky();
        save();
    }

    private void syncSky() {
        Mode sky = getMode();
        if (sky == Mode.NATURAL) return;
        boolean wet = sky == Mode.SNOW || sky == Mode.BLIZZARD;
        if (world.hasStorm() != wet) world.setStorm(wet);
        if (world.isThundering()) world.setThundering(false);
        world.setWeatherDuration(400);
        world.setThunderDuration(400);
        world.setClearWeatherDuration(wet ? 0 : 400);
    }

    void save() {
        var d = new YamlConfiguration();
        d.set("mode", mode.name());
        d.set("prevMode", prevMode.name());
        d.set("maxLayers", maxLayers);
        d.set("forecastSec", forecastSec);
        d.set("randomEnabled", randomEnabled);
        d.set("climate-v2", climate.save());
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
        for (Player p : world.getPlayers()) {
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
        for (Player p : world.getPlayers()) {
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
        for (Player p : world.getPlayers()) {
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
            case SNOWFALL -> text("Снегопад", NamedTextColor.WHITE);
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

    private static int clampLayers(int v) {
        return Math.max(1, Math.min(8, v));
    }
}
