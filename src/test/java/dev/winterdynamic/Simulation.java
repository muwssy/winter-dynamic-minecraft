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
        // A forecast must not mutate the snapshot OR consume the live RNG.
        var liveA=new Climate(new Random(318),true,true);
        var liveB=new Climate(new Random(318),true,true);
        for(int i=0;i<100;i++){ liveA.step(i*200L); liveB.step(i*200L); }
        var snapshot=liveA.save();
        var rows=ClimateForecast.estimate(liveA,20000L,3);
        check(rows.size()==4 && rows.getFirst().minutes()==5 && rows.getLast().minutes()==30);
        check(rows.equals(ClimateForecast.estimate(liveA,20000L,3)));
        check(snapshot.equals(liveA.save()));
        for(var r:rows) check(r.snow()>=0 && r.storm()>=0 && r.thaw()>=0
                && r.snow()+r.storm()+r.thaw()<=101 && r.humidity()>=0 && r.humidity()<=100);
        for(int i=0;i<100;i++){ liveA.step((i+100)*200L%24000); liveB.step((i+100)*200L%24000); }
        check(liveA.save().equals(liveB.save()));
        var calmForecast=ClimateForecast.estimate(quiet,12000,0);
        check(calmForecast.stream().allMatch(r->r.storm()==0 && r.wind()==0));
        System.out.println("Read-only climate forecast regression passed");
        // Original full-layer threshold: never roll early, no chance at the cap.
        for(int max=1;max<=8;max++) {
            for(int layers=0;layers<max;layers++) check(!RoofRoute.ready(layers,max));
            check(RoofRoute.ready(max,max));
            for(int layers=max;layers<=8;layers++) check(RoofRoute.ready(layers,max));
        }
        System.out.println("Roof full-layer threshold regression passed (all caps 1–8)");
        // A stepped wooden roof with a flat lip and a turn, then a drop at the eave.
        var ledges=new HashMap<String,RoofRoute.Cell>();
        for(var cell:List.of(
                new RoofRoute.Cell(0,12,0,RoofRoute.Kind.ROOF),
                new RoofRoute.Cell(1,12,0,RoofRoute.Kind.ROOF),
                new RoofRoute.Cell(2,11,0,RoofRoute.Kind.ROOF),
                new RoofRoute.Cell(2,10,1,RoofRoute.Kind.ROOF),
                new RoofRoute.Cell(2,10,2,RoofRoute.Kind.ROOF),
                new RoofRoute.Cell(2,4,3,RoofRoute.Kind.GROUND),
                new RoofRoute.Cell(1,15,1,RoofRoute.Kind.ROOF)))
            ledges.put(cell.x()+":"+cell.z(),cell);
        var route=RoofRoute.find(ledges.get("0:0"),(x,z)->ledges.get(x+":"+z));
        check(route.size()==5 && route.getFirst().y()==12 && route.getLast().kind()==RoofRoute.Kind.GROUND);
        var previous=ledges.get("0:0");
        for(var cell:route) {
            check(cell.y()<=previous.y() && Math.abs(cell.x()-previous.x())+Math.abs(cell.z()-previous.z())==1);
            previous=cell;
        }
        // Raised wall on the only exit prevents a route, not a jump or teleport.
        ledges.put("2:2",new RoofRoute.Cell(2,14,2,RoofRoute.Kind.ROOF));
        check(RoofRoute.find(ledges.get("0:0"),(x,z)->ledges.get(x+":"+z)).isEmpty());
        // Direct eave: adjacent roof evidence plus real drop even if start is the last ledge.
        var eave=new RoofRoute.Cell(0,8,0,RoofRoute.Kind.ROOF);
        check(RoofRoute.find(eave,(x,z)-> x==1 && z==0?new RoofRoute.Cell(1,4,0,RoofRoute.Kind.GROUND)
                : x==-1 && z==0?new RoofRoute.Cell(-1,8,0,RoofRoute.Kind.ROOF):null).size()==1);
        // No avalanche from an isolated plank or ordinary one-block raised floor.
        check(RoofRoute.find(eave,(x,z)->x==1 && z==0?new RoofRoute.Cell(1,4,0,RoofRoute.Kind.GROUND):null).isEmpty());
        check(RoofRoute.find(eave,(x,z)->x==1 && z==0?new RoofRoute.Cell(1,7,0,RoofRoute.Kind.GROUND)
                :x==-1 && z==0?new RoofRoute.Cell(-1,8,0,RoofRoute.Kind.ROOF):null).isEmpty());
        int[] pile={8,3,0,5};
        int before=Arrays.stream(pile).sum();
        int remainder=RoofRoute.fill(pile,12);
        check(remainder==0 && Arrays.stream(pile).sum()==before+12
                && Arrays.stream(pile).allMatch(n->n<=8));
        before=Arrays.stream(pile).sum();
        remainder=RoofRoute.fill(pile,40);
        check(Arrays.stream(pile).sum()+remainder==before+40 && Arrays.stream(pile).allMatch(n->n<=8));
        System.out.println("Stepped roof, flat lip, turning eave, obstruction and snow-layer conservation regression passed");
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
