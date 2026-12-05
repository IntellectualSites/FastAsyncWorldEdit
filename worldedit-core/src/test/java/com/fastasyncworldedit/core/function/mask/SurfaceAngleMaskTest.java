package com.fastasyncworldedit.core.function.mask;

import com.fastasyncworldedit.core.function.pattern.MaskedPattern;
import com.fastasyncworldedit.core.math.MutableBlockVector3;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.extent.cache.LastAccessExtentCache;
import com.sk89q.worldedit.function.pattern.Pattern;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.world.block.BaseBlock;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.registry.BlockMaterial;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Regression tests for #3721: {@link SurfaceAngleMask} must not move the position it is given. Brushes pass one
 * reused {@link MutableBlockVector3} as both the get and the set position, so a moved position made
 * {@link MaskedPattern} measure the angle and write the block one block away from the tested one.
 */
class SurfaceAngleMaskTest {

    private static final BlockVector3 ORIGIN = BlockVector3.at(0, 64, 0);

    private enum Neighbour {
        EAST(1, 0, 0),
        WEST(-1, 0, 0),
        UP(0, 1, 0),
        DOWN(0, -1, 0),
        SOUTH(0, 0, 1),
        NORTH(0, 0, -1);

        private final int x;
        private final int y;
        private final int z;

        Neighbour(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    @FunctionalInterface
    private interface Terrain {

        boolean isSolid(int x, int y, int z);

    }

    /**
     * Solid everywhere except the given neighbour of {@link #ORIGIN}.
     */
    private static Terrain pocket(Neighbour open) {
        return (x, y, z) -> !(x == ORIGIN.x() + open.x && y == ORIGIN.y() + open.y && z == ORIGIN.z() + open.z);
    }

    /**
     * Heights by x, constant along z: flat ground, a 45 degree staircase, a steep slope and a cliff down to a ledge.
     */
    private static Terrain slope() {
        return (x, y, z) -> {
            int height;
            if (x < 0) {
                height = 64;
            } else if (x <= 9) {
                height = 64 + x;
            } else if (x <= 13) {
                height = 74 + 2 * (x - 9);
            } else {
                height = 68;
            }
            return y <= height;
        };
    }

    private static BlockState block(boolean air) {
        BlockMaterial material = mock(BlockMaterial.class);
        when(material.isAir()).thenReturn(air);
        BaseBlock baseBlock = mock(BaseBlock.class);
        when(baseBlock.getMaterial()).thenReturn(material);
        BlockState state = mock(BlockState.class);
        when(state.isAir()).thenReturn(air);
        when(state.getMaterial()).thenReturn(material);
        when(state.toBaseBlock()).thenReturn(baseBlock);
        return state;
    }

    private static Extent extent(Terrain terrain) {
        return extent(terrain, position -> {
        });
    }

    /**
     * @param onLookup called on every block lookup with a copy of the requested position, before the block is returned
     */
    private static Extent extent(Terrain terrain, Consumer<BlockVector3> onLookup) {
        BlockState solid = block(false);
        BlockState air = block(true);
        Function<BlockVector3, BlockState> lookup = position -> {
            onLookup.accept(position);
            return terrain.isSolid(position.x(), position.y(), position.z()) ? solid : air;
        };
        Extent extent = mock(Extent.class);
        when(extent.getMinY()).thenReturn(-64);
        when(extent.getMaxY()).thenReturn(319);
        when(extent.getBlock(any(BlockVector3.class)))
                .thenAnswer(invocation -> lookup.apply(invocation.<BlockVector3>getArgument(0).toImmutable()));
        when(extent.getBlock(anyInt(), anyInt(), anyInt())).thenAnswer(invocation -> {
            int x = invocation.getArgument(0);
            int y = invocation.getArgument(1);
            int z = invocation.getArgument(2);
            return lookup.apply(BlockVector3.at(x, y, z));
        });
        return extent;
    }

    @ParameterizedTest
    @EnumSource(Neighbour.class)
    void detectsAirOnEachSide(Neighbour open) {
        assertDetectsAir(extent(pocket(open)), "air to the " + open);
        // LastAccessExtentCache keeps the position object it was given as its cache key
        assertDetectsAir(new LastAccessExtentCache(extent(pocket(open))), "air to the " + open + ", through the cache");
    }

    private static void assertDetectsAir(Extent extent, String where) {
        // 0 to 180 accepts any exposed block, so the result only depends on finding the air neighbour
        SurfaceAngleMask mask = new SurfaceAngleMask(extent, 0, 180, 1);
        MutableBlockVector3 reused = new MutableBlockVector3(ORIGIN);

        assertTrue(mask.test(ORIGIN), "fresh position, " + where);
        boolean reusedResult = mask.test(reused);
        assertEquals(ORIGIN, reused.toImmutable(), "reused position after test, " + where);
        assertTrue(reusedResult, "reused position, " + where);
    }

    @Test
    void maskedPatternWritesAtTestedPosition() throws Exception {
        Extent extent = extent(slope());
        SurfaceAngleMask mask = new SurfaceAngleMask(extent, 0, 35, 1);
        RecordingPattern inRange = new RecordingPattern();
        RecordingPattern outOfRange = new RecordingPattern();
        Pattern pattern = new MaskedPattern(mask, inRange, outOfRange);
        // EditSession#setBlock(int, int, int, Pattern) passes one reused position as both get and set
        MutableBlockVector3 position = new MutableBlockVector3();
        Set<BlockVector3> inRangeWrites = new HashSet<>();
        List<String> wrong = new ArrayList<>();

        for (int x = -4; x <= 16; x++) {
            for (int y = 60; y <= 84; y++) {
                for (int z = -2; z <= 2; z++) {
                    BlockVector3 tested = BlockVector3.at(x, y, z);
                    boolean expectInRange = mask.test(tested);
                    inRange.last = null;
                    outOfRange.last = null;

                    pattern.apply(extent, position.setComponents(x, y, z), position);

                    BlockVector3 written = expectInRange ? inRange.last : outOfRange.last;
                    BlockVector3 other = expectInRange ? outOfRange.last : inRange.last;
                    if (!tested.equals(written) || other != null) {
                        wrong.add(tested + ": in range wrote " + inRange.last + ", out of range wrote " + outOfRange.last);
                    }
                    if (inRange.last != null) {
                        inRangeWrites.add(inRange.last);
                    }
                }
            }
        }

        assertTrue(wrong.isEmpty(),
                () -> wrong.size() + " wrong writes, first: " + wrong.subList(0, Math.min(10, wrong.size())));
        // Checked by hand from the terrain, independent of the mask
        assertTrue(inRangeWrites.contains(BlockVector3.at(-3, 64, 0)), "flat ground is in range");
        assertTrue(inRangeWrites.contains(BlockVector3.at(5, 69, 0)), "45 degree staircase is in range");
        assertFalse(inRangeWrites.contains(BlockVector3.at(-3, 60, 0)), "buried block is not");
        assertFalse(inRangeWrites.contains(BlockVector3.at(13, 72, 0)), "cliff face is not");
    }

    @Test
    void reentrantCallDoesNotDisturbProbes() {
        BlockVector3 firstProbe = ORIGIN.add(1, 0, 0);
        BlockVector3 enclosed = BlockVector3.at(100, 64, 100);
        AtomicReference<SurfaceAngleMask> self = new AtomicReference<>();
        AtomicBoolean entered = new AtomicBoolean();
        AtomicReference<Boolean> inner = new AtomicReference<>();
        // An extent that consults the same mask while serving a lookup, on the same thread
        Extent extent = extent(pocket(Neighbour.WEST), position -> {
            if (position.equals(firstProbe) && entered.compareAndSet(false, true)) {
                inner.set(self.get().test(enclosed));
            }
        });
        SurfaceAngleMask mask = new SurfaceAngleMask(extent, 0, 180, 1);
        self.set(mask);

        boolean outer = mask.test(ORIGIN);

        assertEquals(Boolean.FALSE, inner.get(), "inner call: enclosed block");
        assertTrue(outer, "outer call: air to the west");
    }

    private static final class RecordingPattern implements Pattern {

        private BlockVector3 last;

        @Override
        public BaseBlock applyBlock(BlockVector3 position) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean apply(Extent extent, BlockVector3 get, BlockVector3 set) {
            last = set.toImmutable();
            return true;
        }

    }

}
