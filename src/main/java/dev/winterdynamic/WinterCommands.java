package dev.winterdynamic;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.function.Predicate;

/** Команды /winter на Brigadier. Изменять погоду и настройки могут только админы. */
public final class WinterCommands {

    static final String ADMIN = "winterdynamic.admin";
    private static final Predicate<CommandSourceStack> ADMIN_ONLY = src -> src.getSender().hasPermission(ADMIN);

    private static final List<String> MODES = List.of("natural", "plugin", "clear", "off");
    private static final List<String> EVENTS = List.of("snowfall", "thaw", "blizzard");
    private static final List<String> WHEN = List.of("now", "forecast");
    private static final List<String> ON_OFF = List.of("on", "off");

    private WinterCommands() {
    }

    static LiteralCommandNode<CommandSourceStack> build(WinterDynamic plugin) {
        return Commands.literal("winter")
                .executes(ctx -> ok(() -> menu(sender(ctx), plugin)))
                .then(Commands.literal("menu").executes(ctx -> ok(() -> menu(sender(ctx), plugin))))
                .then(Commands.literal("status").executes(ctx -> ok(() -> menu(sender(ctx), plugin))))
                .then(Commands.literal("temp").executes(ctx -> ok(() -> {
                    if (sender(ctx) instanceof Player p)
                        plugin.getCold().instrument.describe(p);
                    else sender(ctx).sendMessage(red("Градусник доступен в игре"));
                })))
                .then(Commands.literal("thermometer")
                        .executes(ctx -> ok(() -> {
                            if (sender(ctx) instanceof Player p) plugin.getCold().instrument.describe(p);
                        }))
                        .then(Commands.literal("give").requires(ADMIN_ONLY).executes(ctx -> ok(() -> {
                            if (sender(ctx) instanceof Player p) plugin.getCold().instrument.give(p);
                            else sender(ctx).sendMessage(red("Выполни команду в игре"));
                        }))))
                .then(Commands.literal("particles")
                        .executes(ctx -> ok(() -> particles(ctx,plugin,null)))
                        .then(Commands.argument("state",StringArgumentType.word()).suggests(suggest(ON_OFF))
                                .executes(ctx -> ok(() -> particles(ctx,plugin,StringArgumentType.getString(ctx,"state"))))))
                .then(Commands.literal("weather").requires(ADMIN_ONLY)
                        .then(Commands.argument("mode", StringArgumentType.word()).suggests(suggest(MODES))
                                .executes(ctx -> ok(() -> setWeather(ctx, plugin)))))
                .then(Commands.literal("event").requires(ADMIN_ONLY)
                        .then(Commands.argument("type", StringArgumentType.word()).suggests(suggest(EVENTS))
                                .then(Commands.argument("when", StringArgumentType.word()).suggests(suggest(WHEN))
                                        .executes(ctx -> ok(() -> startEvent(ctx, plugin))))))
                .then(Commands.literal("cancel").requires(ADMIN_ONLY)
                        .executes(ctx -> ok(() -> cancel(sender(ctx), plugin))))
                .then(Commands.literal("random").requires(ADMIN_ONLY)
                        .then(Commands.argument("state", StringArgumentType.word()).suggests(suggest(ON_OFF))
                                .executes(ctx -> ok(() -> setRandom(ctx, plugin)))))
                .then(Commands.literal("layers").requires(ADMIN_ONLY)
                        .then(Commands.argument("n", IntegerArgumentType.integer(1, 8))
                                .executes(ctx -> ok(() -> setLayers(ctx, plugin)))))
                .then(Commands.literal("forecast")
                        .executes(ctx -> ok(() -> showForecast(sender(ctx), plugin)))
                        .then(Commands.argument("sec", IntegerArgumentType.integer(10, 3600)).requires(ADMIN_ONLY)
                                .executes(ctx -> ok(() -> setForecast(ctx, plugin)))))
                .then(Commands.literal("sms").requires(ADMIN_ONLY)
                        .then(Commands.argument("state", StringArgumentType.word()).suggests(suggest(ON_OFF))
                                .executes(ctx -> ok(() -> setSms(ctx, plugin)))))
                .then(Commands.literal("bossbar").requires(ADMIN_ONLY)
                        .then(Commands.argument("state", StringArgumentType.word()).suggests(suggest(ON_OFF))
                                .executes(ctx -> ok(() -> setBossbar(ctx, plugin)))))
                .build();
    }

    private static void showForecast(CommandSender s, WinterDynamic plugin) {
        for (String line : plugin.getWeather().forecast())
            s.sendMessage(Component.text(line, NamedTextColor.AQUA));
    }

    // ---------- обработчики ----------

    private static void particles(CommandContext<CommandSourceStack> ctx, WinterDynamic plugin, String state) {
        if (!(sender(ctx) instanceof Player p)) {
            sender(ctx).sendMessage(red("Личная настройка доступна в игре"));
            return;
        }
        if (state!=null && !ON_OFF.contains(state)) {
            p.sendMessage(red("/winter particles on или off"));
            return;
        }
        ColdManager cold = plugin.getCold();
        boolean show = state == null ? !cold.flakes(p) : state.equals("on");
        cold.flakes(p,show);
        p.sendMessage(Component.text(show ? "Частицы бури включены для тебя" : "Частицы бури скрыты для тебя",
                NamedTextColor.AQUA));
    }

    private static void setWeather(CommandContext<CommandSourceStack> ctx, WinterDynamic plugin) {
        WeatherManager w = plugin.getWeather();
        switch (StringArgumentType.getString(ctx, "mode")) {
            case "natural" -> w.setMode(WeatherManager.Mode.NATURAL);
            case "clear", "off" -> w.setMode(WeatherManager.Mode.CLEAR);
            case "plugin" -> w.setMode(WeatherManager.Mode.SNOW);
            default -> {
                sender(ctx).sendMessage(red("Неизвестный режим погоды"));
                return;
            }
        }
        menu(sender(ctx), plugin);
    }

    private static void startEvent(CommandContext<CommandSourceStack> ctx, WinterDynamic plugin) {
        WeatherManager.Event e = switch (StringArgumentType.getString(ctx, "type")) {
            case "snowfall" -> WeatherManager.Event.SNOWFALL;
            case "thaw" -> WeatherManager.Event.THAW;
            case "blizzard" -> WeatherManager.Event.BLIZZARD;
            default -> null;
        };
        if (e == null) {
            sender(ctx).sendMessage(red("Неизвестное событие"));
            return;
        }
        boolean forecast = StringArgumentType.getString(ctx, "when").equalsIgnoreCase("forecast");
        plugin.getWeather().startEvent(e, forecast);
        menu(sender(ctx), plugin);
    }

    private static void cancel(CommandSender s, WinterDynamic plugin) {
        plugin.getWeather().cancelAll();
        menu(s, plugin);
    }

    private static void setRandom(CommandContext<CommandSourceStack> ctx, WinterDynamic plugin) {
        plugin.getWeather().setRandomEnabled(on(ctx, "state"));
        menu(sender(ctx), plugin);
    }

    private static void setLayers(CommandContext<CommandSourceStack> ctx, WinterDynamic plugin) {
        plugin.getWeather().setMaxLayers(IntegerArgumentType.getInteger(ctx, "n"));
        menu(sender(ctx), plugin);
    }

    private static void setForecast(CommandContext<CommandSourceStack> ctx, WinterDynamic plugin) {
        plugin.getWeather().setForecastSec(IntegerArgumentType.getInteger(ctx, "sec"));
        menu(sender(ctx), plugin);
    }

    private static void setSms(CommandContext<CommandSourceStack> ctx, WinterDynamic plugin) {
        plugin.getWeather().setSmsPrefix(on(ctx, "state"));
        menu(sender(ctx), plugin);
    }

    private static void setBossbar(CommandContext<CommandSourceStack> ctx, WinterDynamic plugin) {
        plugin.getBars().setEnabled(on(ctx, "state"));
        menu(sender(ctx), plugin);
    }

    // ---------- меню ----------

    static void menu(CommandSender s, WinterDynamic plugin) {
        WeatherManager w = plugin.getWeather();
        boolean admin = s.hasPermission(ADMIN);

        s.sendMessage(Component.text("━━━━━━━ ", NamedTextColor.DARK_GRAY)
                .append(Component.text("❄ Winter Dynamic ", NamedTextColor.AQUA))
                .append(Component.text("v2.1.8", NamedTextColor.GRAY))
                .append(Component.text(" ━━━━━━━", NamedTextColor.DARK_GRAY)));

        if (s instanceof Player p) {
            s.sendMessage(toggle("Мои частицы бури",plugin.getCold().flakes(p),"/winter particles ",
                    "Только дополнительные снежинки бури на твоём экране"));
            s.sendMessage(btn(plugin.getCold().instrument.held(p) ? "Градусник · "+plugin.getCold().thermometer(p) : "Градусник · рецепт",NamedTextColor.AQUA,
                    "/winter temp","Показания или рецепт градусника"));
        }
        s.sendMessage(Component.text(w.climate.report(), NamedTextColor.AQUA));
        s.sendMessage(btn("Прогноз на 30 минут", NamedTextColor.AQUA, "/winter forecast",
                "Подробный прогноз и запланированные события"));
        s.sendMessage(Component.text("Погода", NamedTextColor.GOLD));
        s.sendMessage(Component.text("  Сейчас: ", NamedTextColor.GRAY)
                .append(Component.text(w.automatic() ? "Автоклимат" : "Ручной режим",
                        NamedTextColor.WHITE)).append(Component.text(" · ")).append(WeatherManager.modeName(w.getMode())));
        if (admin) {
            boolean vanilla = w.automatic() || w.getMode() == WeatherManager.Mode.NATURAL;
            s.sendMessage(Component.text("  ")
                    .append(btn(vanilla ? "[По умолчанию]" : "По умолчанию", NamedTextColor.GRAY,
                            "/winter weather natural", "Автоклимат или обычная погода"))
                    .append(sp())
                    .append(btn(!vanilla && w.getMode() == WeatherManager.Mode.SNOW ? "[Снег]" : "Снег", NamedTextColor.WHITE,
                            "/winter weather plugin", "Постоянный снегопад"))
                    .append(sp())
                    .append(btn(!vanilla && w.getMode() == WeatherManager.Mode.CLEAR ? "[Ясно]" : "Ясно",
                            NamedTextColor.YELLOW, "/winter weather clear", "Остановить осадки и отменить прогноз")));
        }

        s.sendMessage(Component.text("События", NamedTextColor.GOLD));
        if (w.getActive() != null) {
            s.sendMessage(Component.text("  Идёт: ", NamedTextColor.GRAY)
                    .append(WeatherManager.eventName(w.getActive()))
                    .append(Component.text(", осталось " + BarManager.clock(w.getActiveSec()), NamedTextColor.GRAY)));
        }
        if (w.getPending() != null) {
            s.sendMessage(Component.text("  Ожидается: ", NamedTextColor.GRAY)
                    .append(WeatherManager.eventName(w.getPending()))
                    .append(Component.text(", через " + BarManager.clock(w.getPendingSec()), NamedTextColor.GRAY)));
        }
        if (w.getActive() == null && w.getPending() == null) {
            s.sendMessage(Component.text("  Событий нет", NamedTextColor.GRAY));
        }

        if (admin) {
            s.sendMessage(Component.text("  С прогнозом:", NamedTextColor.GRAY));
            s.sendMessage(Component.text("  ")
                    .append(btn("Снегопад", NamedTextColor.WHITE, "/winter event snowfall forecast", "Прогноз, потом снегопад"))
                    .append(sp())
                    .append(btn("Оттепель", NamedTextColor.GREEN, "/winter event thaw forecast", "Прогноз, потом оттепель"))
                    .append(sp())
                    .append(btn("Буря", NamedTextColor.AQUA, "/winter event blizzard forecast", "Прогноз, потом буря")));
            s.sendMessage(Component.text("  Сразу:", NamedTextColor.GRAY));
            s.sendMessage(Component.text("  ")
                    .append(btn("Снегопад", NamedTextColor.WHITE, "/winter event snowfall now", "Без прогноза"))
                    .append(sp())
                    .append(btn("Оттепель", NamedTextColor.GREEN, "/winter event thaw now", "Без прогноза"))
                    .append(sp())
                    .append(btn("Буря", NamedTextColor.AQUA, "/winter event blizzard now", "Без прогноза"))
                    .append(sp())
                    .append(btn("Отменить", NamedTextColor.RED, "/winter cancel", "Отменить ожидание и событие")));

            s.sendMessage(Component.text("Снежный покров", NamedTextColor.GOLD));
            s.sendMessage(Component.text("  Максимум слоёв: ", NamedTextColor.GRAY)
                    .append(Component.text(String.valueOf(w.getMaxLayers()), NamedTextColor.WHITE))
                    .append(Component.text("  "))
                    .append(btn("−", NamedTextColor.RED, "/winter layers " + (w.getMaxLayers() - 1), "Меньше слоёв"))
                    .append(sp())
                    .append(btn("+", NamedTextColor.GREEN, "/winter layers " + (w.getMaxLayers() + 1), "Больше слоёв")));

            s.sendMessage(Component.text("Настройки", NamedTextColor.GOLD));
            s.sendMessage(Component.text("  Прогноз за: ", NamedTextColor.GRAY)
                    .append(forecastBtn(w, 60, "1 мин"))
                    .append(sp())
                    .append(forecastBtn(w, 300, "5 мин"))
                    .append(sp())
                    .append(forecastBtn(w, 600, "10 мин")));
            s.sendMessage(toggle("Автоклимат", w.automatic(), "/winter random ",
                    "Включить климат или вернуть ванильную погоду"));
            s.sendMessage(toggle("Уведомления [SMS]", w.isSmsPrefix(), "/winter sms ",
                    "Префикс [SMS] в уведомлениях"));
            s.sendMessage(toggle("Боссбар", plugin.getBars().isEnabled(), "/winter bossbar ",
                    "Боссбар с таймером погоды и прогноза"));
        } else {
            s.sendMessage(Component.text("Менять погоду и настройки может администратор.", NamedTextColor.GRAY));
        }

        s.sendMessage(Component.text("━━━━━━━━━━━━━━━━━━━━━━━━━━━━", NamedTextColor.DARK_GRAY));
    }

    // ---------- помощники ----------

    private static int ok(Runnable action) {
        action.run();
        return Command.SINGLE_SUCCESS;
    }

    private static CommandSender sender(CommandContext<CommandSourceStack> ctx) {
        return ctx.getSource().getSender();
    }

    private static boolean on(CommandContext<CommandSourceStack> ctx, String arg) {
        return StringArgumentType.getString(ctx, arg).equalsIgnoreCase("on");
    }

    private static SuggestionProvider<CommandSourceStack> suggest(List<String> options) {
        return (ctx, builder) -> {
            for (String o : options) {
                builder.suggest(o);
            }
            return builder.buildFuture();
        };
    }

    private static String onOff(boolean v) {
        return v ? "вкл" : "выкл";
    }

    private static Component forecastBtn(WeatherManager w, int sec, String label) {
        boolean current = w.getForecastSec() == sec;
        return btn(current ? "[" + label + "]" : label, NamedTextColor.AQUA,
                "/winter forecast " + sec, "Уведомление о начале придёт за " + label + " до события");
    }

    /** Строка с тумблером: клик переключает вкл/выкл. */
    private static Component toggle(String label, boolean on, String commandPrefix, String hover) {
        return Component.text("  " + label + ": ", NamedTextColor.GRAY)
                .append(btn(on ? "[вкл]" : "[выкл]", on ? NamedTextColor.GREEN : NamedTextColor.RED,
                        commandPrefix + (on ? "off" : "on"), hover));
    }

    private static Component sp() {
        return Component.text(" ");
    }

    private static Component red(String s) {
        return Component.text(s, NamedTextColor.RED);
    }

    private static Component btn(String label, NamedTextColor color, String command, String hover) {
        return Component.text(label, color)
                .clickEvent(ClickEvent.runCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text(hover)));
    }
}
