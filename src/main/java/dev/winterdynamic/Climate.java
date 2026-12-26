package dev.winterdynamic;

import java.util.Random;

/** One step per 10 seconds. A climate day lasts 120 steps even if players skip the night. */
final class Climate {
    enum Phase {
        MILD("Мягкая зима", -5, 3, 6), COOLING("Похолодание", -12, 1, 3),
        SEVERE("Суровая зима", -20, 3, 7), WARMING("Потепление", -6, 1, 3),
        THAW("Оттепель", 5, 2, 4);
        final String label;
        final int base, min, max;
        Phase(String label, int base, int min, int max) {
            this.label = label;
            this.base = base;
            this.min = min;
            this.max = max;
        }
    }

    private final Random rng;
    Phase phase = Phase.MILD;
    int remaining, front = 0, target = 1000, direction, calm, great;
    double temperature = -5, pressure = 1006, humidity = 78, wind = 4;
    boolean aurora, night, rare, windy;
    boolean snow;

    Climate(Random rng, boolean rare, boolean windy) {
        this.rng = rng;
        this.rare = rare;
        this.windy = windy;
        resetDuration();
        if (!windy) wind = 0;
    }

    private void resetDuration() {
        remaining = 120 * rng.nextInt(phase.min, phase.max + 1);
    }

    void step(long time) {
        if (--remaining <= 0) {
            phase = Phase.values()[(phase.ordinal() + 1) % Phase.values().length];
            resetDuration();
        }
        boolean dark = time >= 13000 && time < 23000;
        if (dark && !night) aurora = rare && rng.nextInt(4) == 0;
        night = dark;
        if (!night) aurora = false;
        if (--front <= 0) {
            front = rng.nextInt(20, 61);
            target = rng.nextInt(984, 1031);
            direction = Math.floorMod(direction + rng.nextInt(-1, 2), 8);
            if (rare && phase == Phase.SEVERE && remaining > 240 && calm == 0 && great == 0
                    && windy && rng.nextInt(45) == 0) great = 240;
        }
        if (calm > 0) calm--;
        if (great > 0 && --great == 0) calm = 240;
        int goal = great > 0 ? 980 : calm > 0 ? 1030 : target;
        pressure += (goal - pressure) * .14;
        humidity += (Math.clamp(80 + (1005 - pressure) * 1.3, 35, 100) - humidity) * .18;
        wind = windy ? Math.max(0, wind + (Math.max(1, (1016 - pressure) * .64) - wind) * .2) : 0;
        double sun = Math.sin(time * Math.PI / 12000);
        temperature += (phase.base + 4 * sun - wind * .12 - temperature) * .16;
        snow = temperature < 0 && humidity >= (snow ? 72 : 80);
    }

    boolean storm() { return snow && wind >= 14 && temperature < -8; }
    boolean whiteout() { return rare && storm() && wind >= 20; }
    boolean lights() { return aurora && night && !snow && temperature < -10 && pressure > 1010; }
    boolean frost() { return rare && night && !snow && temperature < -18; }
    int dx() { return (int) Math.round(Math.cos(direction * Math.PI / 4)); }
    int dz() { return (int) Math.round(Math.sin(direction * Math.PI / 4)); }

    String report() {
        String event = great > 0 && storm() ? "Великая метель" : whiteout() ? "Белая мгла"
                : lights() ? "Северное сияние" : frost() ? "Морозная ночь"
                : calm > 0 && !snow ? "Затишье" : phase.label;
        return event + " · " + Math.round(temperature) + " °C · "
                + Math.round(wind) + " м/с " + "→↘↓↙←↖↑↗".charAt(direction)
                + " · " + Math.round(humidity) + "% · " + Math.round(pressure) + " гПа";
    }

    String save() {
        return String.join(" ", phase.name(), ""+remaining, ""+front, ""+target, ""+direction,
                ""+calm, ""+great, ""+temperature, ""+pressure, ""+humidity, ""+wind,
                ""+aurora, ""+night, ""+snow);
    }

    void restore(String data) {
        if (data == null) return;
        String[] a = data.split(" ");
        if (a.length != 14) return;
        phase = Phase.valueOf(a[0]);
        remaining = Integer.parseInt(a[1]);
        front = Integer.parseInt(a[2]);
        target = Integer.parseInt(a[3]);
        direction = Math.floorMod(Integer.parseInt(a[4]), 8);
        calm = rare ? Integer.parseInt(a[5]) : 0;
        great = rare && windy ? Integer.parseInt(a[6]) : 0;
        temperature = Double.parseDouble(a[7]);
        pressure = Double.parseDouble(a[8]);
        humidity = Double.parseDouble(a[9]);
        wind = windy ? Double.parseDouble(a[10]) : 0;
        aurora = rare && Boolean.parseBoolean(a[11]);
        night = Boolean.parseBoolean(a[12]);
        snow = Boolean.parseBoolean(a[13]);
    }
}
