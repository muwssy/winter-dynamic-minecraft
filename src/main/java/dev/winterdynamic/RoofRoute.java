package dev.winterdynamic;

import java.util.*;

/** Non-ascending route through actual adjacent roof columns to a supported ground landing. */
final class RoofRoute {
    enum Kind { ROOF, GROUND }
    record Cell(int x,int y,int z,Kind kind) {}
    interface Surface { Cell at(int x,int z); }
    private record Search(Cell cell,List<Cell> path,int flat,boolean descent) {}
    private record Visit(Cell cell,int flat,boolean descent) {}
    private static final int[][] SIDES={{1,0},{-1,0},{0,1},{0,-1}};
    private RoofRoute() {}

    static boolean ready(int layers,int maxLayers) { return layers>=maxLayers; }

    // Deposit every carried layer in order up to the per-cell maximum.
    static int fill(int[] layers,int amount) {
        for(int level=1;level<=8 && amount>0;level++)
            for(int i=0;i<layers.length && amount>0;i++)
                if(layers[i]<level){ layers[i]++;amount--; }
        return amount;
    }

    static List<Cell> find(Cell start,Surface surface) {
        boolean roofEvidence=false, uphillEvidence=false;
        for(var d:SIDES) {
            Cell c=surface.at(start.x+d[0],start.z+d[1]);
            if(c!=null && c.kind==Kind.ROOF && c.y>=start.y-1) roofEvidence=true;
            if(c!=null && c.kind==Kind.ROOF && c.y>start.y) uphillEvidence=true;
        }
        var queue=new ArrayDeque<Search>();
        var seen=new HashSet<Visit>();
        queue.add(new Search(start,List.of(),0,false));
        seen.add(new Visit(start,0,false));
        for(int visited=0;!queue.isEmpty() && visited<192;visited++) {
            Search node=queue.removeFirst();
            if(node.path.size()>=48) continue;
            var options=new ArrayList<Cell>();
            for(var d:SIDES) {
                Cell c=surface.at(node.cell.x+d[0],node.cell.z+d[1]);
                if(c!=null && c.y<=node.cell.y && !c.equals(start) && !node.path.contains(c)) options.add(c);
            }
            // Prefer a lower adjacent step, but allow a turn or several flat ledges.
            options.sort(Comparator.comparingInt(Cell::y));
            for(Cell next:options) {
                int drop=node.cell.y-next.y;
                int flat=drop==0?node.flat+1:0;
                if(flat>4) continue;
                boolean descent=node.descent || (drop>0 && next.kind==Kind.ROOF);
                var path=new ArrayList<>(node.path);path.add(next);
                if(next.kind==Kind.GROUND) {
                    // A roof must have a neighboring roof/step, and its exit must drop;
                    // a plank on a lawn is not an avalanche.
                    if(drop>0 && (descent || uphillEvidence || (roofEvidence && drop>=2))) return List.copyOf(path);
                    continue;
                }
                Visit v=new Visit(next,flat,descent);
                if(seen.add(v)) queue.addLast(new Search(next,List.copyOf(path),flat,descent));
            }
        }
        return List.of();
    }
}
