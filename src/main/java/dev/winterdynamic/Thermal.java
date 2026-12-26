package dev.winterdynamic;

final class Thermal {
    static double next(double warmth, double air, int leather, boolean wet, boolean sprint,
                       boolean meal, boolean protectedFromCold, double difficulty) {
        double effective = air + leather * 4 + (sprint ? 4 : 0) + (meal ? 10 : 0) - (wet ? 14 : 0);
        double rate = protectedFromCold ? 3 : effective >= -8 ? 1 + (effective + 8) / 10
                : Math.max(-2.5, (effective + 8) / 24) * difficulty;
        return Math.clamp(warmth + rate, 0, 100);
    }
}
