package dev.rikumi.flymemod;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

final class CollapsedTileSelection {
    record Tile(Object tile, String spec, int page, int x, int y, int width, int height) {}
    static List<Tile> firstFour(List<Tile> tiles) {
        List<Tile> ordered=new ArrayList<>(tiles);
        ordered.sort(Comparator.comparingInt(Tile::page).thenComparingInt(Tile::y).thenComparingInt(Tile::x));
        List<Tile> result=new ArrayList<>(4);
        var seen=new HashSet<String>();
        for (Tile tile:ordered) {
            if (tile.width!=1 || tile.height!=1 || tile.page<0 || tile.x<0 || tile.x>=4 || tile.y<0 || !seen.add(tile.spec)) continue;
            result.add(tile);if(result.size()==4)break;
        }
        return result;
    }
    static int pendingMinimum(int nativeHeight,int desired,int laidOut) {
        return Math.max(0,nativeHeight+desired-laidOut);
    }
}
