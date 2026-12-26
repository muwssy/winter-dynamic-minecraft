package dev.winterdynamic;

import java.util.*;

public final class Simulation {
    private static void check(boolean valid) {
        if (!valid) throw new AssertionError();
    }

    public static void main(String[] args) {
        var pace = new SnowPace();
        pace.changed(1,0,true,false);
        check(!pace.ready(1,359) && pace.ready(1,360) && pace.ready(2,0));
        pace.changed(1,0,true,true);
        check(!pace.ready(1,179) && pace.ready(1,180));
        pace.changed(1,0,false,false);
        check(!pace.ready(1,299) && pace.ready(1,300));
        check(!pace.walk(1,1) && !pace.walk(1,2) && !pace.walk(1,5));
        check(!pace.walk(1,9) && pace.walk(1,13) && !pace.walk(1,17));
        pace.prune(600);
        check(!pace.walk(1,601) && !pace.walk(1,605) && !pace.walk(1,609) && pace.walk(1,613));
        pace.trampled(7,600);
        check(pace.recovery(7,840)==0 && pace.recovery(7,1320)==.5 && pace.recovery(7,1800)==1);
        pace.changed(8,600,false,false);
        pace.warmed(8,600);
        check(!pace.ready(8,679) && pace.ready(8,680));
        var c = new Climate(new Random(2050),true,true);
        var phases = EnumSet.noneOf(Climate.Phase.class);
        int storms=0, warm=0, lights=0, great=0, white=0, snow=0;
        for (int i=0;i<120000;i++) {
            c.step(i%120*200L);
            phases.add(c.phase);
            check(c.temperature > -35 && c.temperature < 12);
            check(c.humidity>=0 && c.humidity<=100 && c.wind>=0);
            if (c.storm()) storms++;
            if (c.temperature>0) warm++;
            if (c.lights()) lights++;
            if (c.whiteout()) white++;
            if (c.great>0) great++;
            if (c.snow) snow++;
            if (i%37==0) {
                var copy = new Climate(new Random(1),true,true);
                copy.restore(c.save());
                check(copy.save().equals(c.save()));
            }
        }
        System.out.printf("1000 days, 120000 steps: snow=%d storm=%d thaw=%d aurora=%d whiteout=%d great=%d%n",
                snow,storms,warm,lights,white,great);
        check(phases.size()==5 && storms>0 && warm>0 && lights>0 && white>0 && great>0);
        var quiet = new Climate(new Random(15),false,false);
        for (int i=0;i<10000;i++) {
            quiet.step(i%120*200L);
            check(!quiet.storm() && !quiet.lights() && quiet.wind==0 && quiet.great==0);
        }
        double cold = Thermal.next(50,-20,0,false,false,false,false,1);
        check(cold<50 && cold>49);
        check(Thermal.next(50,-20,4,false,false,false,false,1)>50);
        check(Thermal.next(50,-20,0,true,false,false,false,1)<cold);
        check(Thermal.next(50,-20,0,false,true,true,false,1)>50);
        check(Thermal.next(50,-25,0,true,false,false,true,1)>50);
        check(Thermal.next(0,-25,0,true,false,false,false,2)==0);
        check(Thermal.next(99,10,0,false,false,false,false,1)==100);
    }
}
