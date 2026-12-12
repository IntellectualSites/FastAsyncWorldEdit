package com.fastasyncworldedit.core.function.mask;

import com.fastasyncworldedit.core.math.MutableBlockVector3;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.util.Direction;
import com.sk89q.worldedit.world.block.BaseBlock;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.registry.BlockMaterial;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SurfaceAngleMaskTest {

    private static final BlockVector3 POSITION = BlockVector3.at(0, 64, 0);

    // Brushes pass one reused MutableBlockVector3 to the mask: testing it must not move it (#3721)
    @ParameterizedTest
    @EnumSource(value = Direction.class, names = {"NORTH", "EAST", "SOUTH", "WEST", "UP", "DOWN"})
    void testDoesNotMoveMutablePosition(Direction airSide) {
        Extent extent = solidExcept(POSITION.add(airSide.toBlockVector()));
        SurfaceAngleMask mask = new SurfaceAngleMask(extent, 0, 180, 1); // 0 to 180 accepts any block next to air
        MutableBlockVector3 position = new MutableBlockVector3(POSITION);

        boolean result = mask.test(position);

        assertEquals(POSITION, position.toImmutable());
        assertTrue(result);
    }

    private static Extent solidExcept(BlockVector3 air) {
        BlockState airBlock = block(true);
        BlockState solidBlock = block(false);
        Extent extent = mock(Extent.class);
        when(extent.getMinY()).thenReturn(-64);
        when(extent.getMaxY()).thenReturn(319);
        when(extent.getBlock(any(BlockVector3.class)))
                .thenAnswer(invocation -> air.equals(invocation.getArgument(0)) ? airBlock : solidBlock);
        when(extent.getBlock(anyInt(), anyInt(), anyInt())).thenAnswer(invocation -> {
            BlockVector3 position = BlockVector3.at(
                    invocation.<Integer>getArgument(0),
                    invocation.<Integer>getArgument(1),
                    invocation.<Integer>getArgument(2)
            );
            return air.equals(position) ? airBlock : solidBlock;
        });
        return extent;
    }

    private static BlockState block(boolean isAir) {
        BlockMaterial material = mock(BlockMaterial.class);
        when(material.isAir()).thenReturn(isAir);
        BaseBlock baseBlock = mock(BaseBlock.class);
        when(baseBlock.getMaterial()).thenReturn(material);
        BlockState block = mock(BlockState.class);
        when(block.isAir()).thenReturn(isAir);
        when(block.getMaterial()).thenReturn(material);
        when(block.toBaseBlock()).thenReturn(baseBlock);
        return block;
    }

}
