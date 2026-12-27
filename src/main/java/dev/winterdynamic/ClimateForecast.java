package dev.winterdynamic;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Read-only ensemble forecast. Each member has an independent RNG and a copied climate snapshot. */
final class ClimateForecast {
    private static final int RUNS=48;
    private static final int[] MINUTES={5,10,20,30};
    record Row(int minutes,int temperature,int wind,int humidity,int pressure,int snow,int storm,int thaw) {}
    private ClimateForecast() {}
    static List<Row> estimate(Climate current,long worldTime,int clockRemainder) {
        String snapshot=current.save();
        double[][] totals=new double[MINUTES.length][7];
        int remaining=10-Math.floorMod(clockRemainder,10);
        for (int run=0;run<RUNS;run++) {
            // Stable result for the same climate snapshot/time, independent of the live RNG.
            var copy=new Climate(new Random(31L*snapshot.hashCode()+0x9E3779B97F4A7C15L*run+worldTime/200),current.rare,current.windy);
            copy.restore(snapshot);
            int next=remaining;
            for (int i=0;i<MINUTES.length;i++) {
                int horizon=MINUTES[i]*60;
                while (next<=horizon) {
                    copy.step(Math.floorMod(worldTime+20L*next,24000));
                    next+=10;
                }
                double[] a=totals[i];
                a[0]+=copy.temperature; a[1]+=copy.wind; a[2]+=copy.humidity; a[3]+=copy.pressure;
                if(copy.storm()) a[5]++; else if(copy.snow) a[4]++;
                if(copy.temperature>0) a[6]++;
            }
        }
        var rows=new ArrayList<Row>();
        for(int i=0;i<MINUTES.length;i++) {
            var a=totals[i];
            rows.add(new Row(MINUTES[i],mean(a[0]),mean(a[1]),mean(a[2]),mean(a[3]),pct(a[4]),pct(a[5]),pct(a[6])));
        }
        return List.copyOf(rows);
    }
    private static int mean(double v){return (int)Math.round(v/RUNS);}
    private static int pct(double v){return (int)Math.round(100*v/RUNS);}
}
