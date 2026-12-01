package dev.rikumi.flymemod;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A display-only projection; native cell coordinates and saved tile positions stay untouched. */
final class NetworkPlaybackGeometry {
    static final int NETWORK_ROW = -1;
    record Cell(int id, int x, int y, int width, int height) {
        int bottom() { return y + height; }
    }
    static Map<Integer, Cell> project(List<Cell> nativeCells, int networkId) {
        Cell network = nativeCells.stream().filter(c -> c.id == networkId).findFirst().orElseThrow();
        if (network.width != 2 || network.height != 2 || network.x < 0 || network.x > 2 || network.y < 0)
            throw new IllegalArgumentException("Network tile must occupy a valid 2x2 cell");
        Map<Integer, Cell> result = new LinkedHashMap<>();
        result.put(NETWORK_ROW, new Cell(NETWORK_ROW, 0, network.y, 4, 1));
        result.put(networkId, new Cell(networkId, network.x, network.y + 1, 2, 2));
        List<Cell> ordered = new ArrayList<>(nativeCells);
        ordered.sort(Comparator.comparingInt(Cell::y).thenComparingInt(Cell::x).thenComparingInt(Cell::id));
        for (Cell cell : ordered) {
            if (cell.id == networkId) continue;
            if (cell.x < 0 || cell.x + cell.width > 4 || cell.y < 0 || cell.width < 1 || cell.height < 1)
                throw new IllegalArgumentException("Invalid native grid cell");
            int y = cell.bottom() <= network.y ? cell.y : Math.max(network.y + 1, cell.y + 1);
            Cell next = new Cell(cell.id, cell.x, y, cell.width, cell.height);
            while (overlapsAny(next, result.values())) next = new Cell(cell.id, cell.x, ++y, cell.width, cell.height);
            result.put(next.id, next);
        }
        return result;
    }
    static boolean overlap(Cell a, Cell b) {
        return a.x < b.x+b.width && a.x+a.width > b.x && a.y < b.y+b.height && a.y+a.height > b.y;
    }
    private static boolean overlapsAny(Cell cell, Iterable<Cell> others) {
        for (Cell other : others) if (overlap(cell, other)) return true;
        return false;
    }
}
