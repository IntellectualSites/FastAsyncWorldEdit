package com.fastasyncworldedit.core.queue.implementation.blocks;

import com.fastasyncworldedit.core.history.change.MutableBiomeChange;
import com.fastasyncworldedit.core.history.changeset.AbstractChangeSet;
import com.fastasyncworldedit.core.history.changeset.ChangeExchangeCoordinator;
import com.fastasyncworldedit.core.history.changeset.FaweStreamChangeSet;
import com.fastasyncworldedit.core.history.changeset.NullChangeSet;
import com.fastasyncworldedit.core.internal.io.FaweInputStream;
import com.fastasyncworldedit.core.internal.io.FaweOutputStream;
import com.fastasyncworldedit.core.queue.IChunk;
import com.fastasyncworldedit.core.queue.IChunkGet;
import com.fastasyncworldedit.util.StubPlatform;
import com.sk89q.jnbt.NBTInputStream;
import com.sk89q.jnbt.NBTOutputStream;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.event.platform.PlatformsRegisteredEvent;
import com.sk89q.worldedit.extension.platform.Capability;
import com.sk89q.worldedit.extension.platform.Platform;
import com.sk89q.worldedit.extension.platform.PlatformManager;
import com.sk89q.worldedit.extension.platform.Preference;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.history.UndoContext;
import com.sk89q.worldedit.history.change.Change;
import com.sk89q.worldedit.internal.Constants;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.world.World;
import com.sk89q.worldedit.world.biome.BiomeType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Isolated
class PerBlockBiomeTest {

    private static BiomeType plains;
    private static BiomeType desert;
    private static BiomeType jungle;
    private static Platform platform26_4;

    @BeforeAll
    static void setUpClass() {
        plains = getOrRegisterBiome("minecraft:plains");
        desert = getOrRegisterBiome("minecraft:desert");
        jungle = getOrRegisterBiome("minecraft:jungle");
        // Register 26.4 platform before CharSetBlocks is initialized so BIOME_SECTION_SIZE resolves to 4096
        platform26_4 = registerPlatform(Constants.DATA_VERSION_MC_26_4, Preference.PREFERRED);
        assertEquals(4096, CharSetBlocks.BIOME_SECTION_SIZE);
    }

    @AfterAll
    static void tearDownClass() {
        if (platform26_4 != null) {
            WorldEdit.getInstance().getPlatformManager().unregister(platform26_4);
            platform26_4 = null;
        }
    }

    private static BiomeType getOrRegisterBiome(String id) {
        BiomeType existing = BiomeType.REGISTRY.getMap().get(id);
        if (existing != null) {
            return existing;
        }
        return BiomeType.REGISTRY.register(id, new BiomeType(id));
    }

    private static Platform registerPlatform(int dataVersion, Preference preference) {
        PlatformManager pm = WorldEdit.getInstance().getPlatformManager();
        Platform platform = new StubPlatform() {
            @Override
            public int getDataVersion() {
                return dataVersion;
            }

            @Override
            public Map<Capability, Preference> getCapabilities() {
                return Map.of(Capability.WORLD_EDITING, preference);
            }
        };
        pm.register(platform);
        WorldEdit.getInstance().getEventBus().post(new PlatformsRegisteredEvent());
        return platform;
    }

    @Test
    void resolveBiomeSectionSizeMatchesDataVersion() {
        assertEquals(4096, CharSetBlocks.resolveBiomeSectionSize());

        PlatformManager pm = WorldEdit.getInstance().getPlatformManager();
        pm.unregister(platform26_4);
        Platform platform26_3 = registerPlatform(Constants.DATA_VERSION_MC_26_3, Preference.PREFERRED);
        try {
            assertEquals(64, CharSetBlocks.resolveBiomeSectionSize());
        } finally {
            pm.unregister(platform26_3);
            platform26_4 = registerPlatform(Constants.DATA_VERSION_MC_26_4, Preference.PREFERRED);
        }
    }

    @Test
    void charSetBlocksUses4096PerSectionOn26_4() {
        CharSetBlocks set = CharSetBlocks.newInstance(0, 0);
        try {
            set.setBiome(2, 70, 5, jungle);

            BiomeType[][] biomes = set.getBiomes();
            assertNotNull(biomes);
            int layerIdx = (70 >> 4) - set.getMinSectionPosition();
            assertEquals(4096, biomes[layerIdx].length);
            assertEquals(jungle, set.getBiomeType(2, 70, 5));
            // Neighboring blocks inside the same 4x4x4 cell must remain untouched
            assertNull(set.getBiomeType(0, 68, 4));
            assertNull(set.getBiomeType(1, 70, 5));
            assertNull(set.getBiomeType(3, 70, 5));
            assertNull(set.getBiomeType(2, 71, 5));

            // Resizing downward must preserve 4096-entry sections and leave untouched sections null
            set.setBiome(1, -16, 1, desert);
            assertEquals(jungle, set.getBiomeType(2, 70, 5));
            assertEquals(desert, set.getBiomeType(1, -16, 1));
            assertFalse(set.hasBiomes(0));
            assertTrue(set.hasBiomes(-1));
            assertTrue(set.hasBiomes(4));

            ThreadUnsafeCharBlocks copy = set.createCopy();
            assertEquals(jungle, copy.getBiomeType(2, 70, 5));
            assertEquals(desert, copy.getBiomeType(1, -16, 1));
            assertNull(copy.getBiomeType(1, 70, 5));
        } finally {
            set.recycle();
        }
    }

    @Test
    void charSetBlocksSupports64EntrySections() {
        CharSetBlocks set = CharSetBlocks.newInstance(0, 0);
        try {
            int layerIdx = (70 >> 4) - set.getMinSectionPosition();
            set.biomes = new BiomeType[16][];
            set.biomes[layerIdx] = new BiomeType[64];
            set.setBiome(6, 70, 10, desert);

            assertEquals(64, set.getBiomes()[layerIdx].length);
            assertEquals(desert, set.getBiomeType(6, 70, 10));
            assertEquals(desert, set.getBiomeType(4, 68, 8));
            assertNull(set.getBiomeType(0, 68, 8));
        } finally {
            set.recycle();
        }
    }

    @Test
    void abstractChangeSetRecordsExactPerBlockBiomeDiffs() {
        CharSetBlocks set = CharSetBlocks.newInstance(0, 0);
        try {
            // Repro 1: desert at x=0..1, plains at x=2..15 -> set all to jungle
            for (int y = 64; y < 80; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        set.setBiome(x, y, z, jungle);
                    }
                }
            }

            IChunk chunk = mock();
            when(chunk.getX()).thenReturn(0);
            when(chunk.getZ()).thenReturn(0);

            IChunkGet get = mock();
            when(get.getMinSectionPosition()).thenReturn(4);
            when(get.getMaxSectionPosition()).thenReturn(4);
            when(get.getBiomeType(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                int x = inv.getArgument(0);
                return x <= 1 ? desert : plains;
            });

            Map<BlockVector3, BiomeType[]> recorded = new HashMap<>();
            AbstractChangeSet changeSet = new RecordingChangeSet(recorded);
            changeSet.processSet(chunk, get, set);

            assertEquals(4096, recorded.size());
            assertEquals(desert, recorded.get(BlockVector3.at(1, 70, 5))[0]);
            assertEquals(jungle, recorded.get(BlockVector3.at(1, 70, 5))[1]);
            assertEquals(plains, recorded.get(BlockVector3.at(2, 70, 5))[0]);
            assertEquals(jungle, recorded.get(BlockVector3.at(2, 70, 5))[1]);
        } finally {
            set.recycle();
        }
    }

    @Test
    void abstractChangeSetRecordsHistoryWhenOnlyMinCornerMatches() {
        CharSetBlocks set = CharSetBlocks.newInstance(0, 0);
        try {
            // Repro 2: set desert across a 4x4x4 cell where only (0,64,0) is already desert
            for (int y = 64; y < 68; y++) {
                for (int z = 0; z < 4; z++) {
                    for (int x = 0; x < 4; x++) {
                        set.setBiome(x, y, z, desert);
                    }
                }
            }

            IChunk chunk = mock();
            when(chunk.getX()).thenReturn(0);
            when(chunk.getZ()).thenReturn(0);

            IChunkGet get = mock();
            when(get.getMinSectionPosition()).thenReturn(4);
            when(get.getMaxSectionPosition()).thenReturn(4);
            when(get.getBiomeType(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                int x = inv.getArgument(0);
                int y = inv.getArgument(1);
                int z = inv.getArgument(2);
                return (x == 0 && y == 64 && z == 0) ? desert : plains;
            });

            Map<BlockVector3, BiomeType[]> recorded = new HashMap<>();
            AbstractChangeSet changeSet = new RecordingChangeSet(recorded);
            changeSet.processSet(chunk, get, set);

            assertEquals(63, recorded.size());
            assertFalse(recorded.containsKey(BlockVector3.at(0, 64, 0)));
            assertEquals(plains, recorded.get(BlockVector3.at(1, 64, 0))[0]);
            assertEquals(desert, recorded.get(BlockVector3.at(1, 64, 0))[1]);
        } finally {
            set.recycle();
        }
    }

    @Test
    void streamChangeSetRoundTripsExactBlockCoordsAndReadsLegacyStreams() throws Exception {
        World world = mock();
        when(world.getMinY()).thenReturn(-64);

        InMemoryStreamChangeSet cs = new InMemoryStreamChangeSet(world);
        cs.addBiomeChange(2, 70, 5, plains, jungle);
        cs.addBiomeChange(-13, -64, -7, desert, plains);
        cs.addBiomeChange(100001, 319, -99999, jungle, desert);
        cs.close();

        // Verify .bio header writes magic, version, and current MC DataVersion
        try (FaweInputStream headerIn = cs.getBiomeIS()) {
            assertNotNull(headerIn);
            assertEquals(Integer.MIN_VALUE, headerIn.readInt());
            assertEquals(1, headerIn.readUnsignedByte());
            assertEquals(Constants.DATA_VERSION_MC_26_4, headerIn.readInt());
        }

        List<String> undone = new ArrayList<>();
        Extent extent = mock();
        doAnswer(inv -> {
            BlockVector3 pos = inv.getArgument(0);
            BiomeType b = inv.getArgument(1);
            undone.add(pos.x() + "," + pos.y() + "," + pos.z() + "=" + b.id());
            return true;
        }).when(extent).setBiome(any(BlockVector3.class), any(BiomeType.class));

        UndoContext ctx = new UndoContext();
        ctx.setExtent(extent);

        Iterator<MutableBiomeChange> it = cs.getBiomeIterator(false);
        while (it.hasNext()) {
            it.next().undo(ctx);
        }

        assertEquals(List.of(
                "2,70,5=" + plains.id(),
                "-13,-64,-7=" + desert.id(),
                "100001,319,-99999=" + jungle.id()
        ), undone);

        // Also verify biomeChangePopulator via getCoordinatedChanges
        undone.clear();
        try (ChangeExchangeCoordinator coordinator = cs.getCoordinatedChanges(null, 0, false)) {
            Change[] changes = new Change[16];
            while ((changes = coordinator.take(changes)) != null) {
                for (Change change : changes) {
                    if (change == null) {
                        break;
                    }
                    change.undo(ctx);
                }
            }
        }
        assertEquals(List.of(
                "2,70,5=" + plains.id(),
                "-13,-64,-7=" + desert.id(),
                "100001,319,-99999=" + jungle.id()
        ), undone);

        // Verify legacy headerless 4x4x4 biome stream still reads cleanly
        ByteArrayOutputStream legacyRaw = new ByteArrayOutputStream();
        try (FaweOutputStream out = new FaweOutputStream(legacyRaw)) {
            int lx = -16 >> 2;
            int lz = 24 >> 2;
            int ly = 68 >> 2;
            out.writeInt(lx);
            out.writeInt(lz);
            out.writeByte(ly + 128);
            out.writeVarInt(desert.getInternalId());
            out.writeVarInt(jungle.getInternalId());
        }
        InMemoryStreamChangeSet legacyCs = new InMemoryStreamChangeSet(world, legacyRaw.toByteArray());
        undone.clear();
        Iterator<MutableBiomeChange> legacyIt = legacyCs.getBiomeIterator(false);
        while (legacyIt.hasNext()) {
            legacyIt.next().undo(ctx);
        }
        assertEquals(List.of("-16,68,24=" + desert.id()), undone);
    }

    private static final class RecordingChangeSet extends NullChangeSet {

        private final Map<BlockVector3, BiomeType[]> recorded;

        private RecordingChangeSet(Map<BlockVector3, BiomeType[]> recorded) {
            super(mock(World.class));
            this.recorded = recorded;
        }

        @Override
        public void addBiomeChange(int x, int y, int z, BiomeType from, BiomeType to) {
            recorded.put(BlockVector3.at(x, y, z), new BiomeType[]{from, to});
        }

    }

    @SuppressWarnings("removal")
    private static final class InMemoryStreamChangeSet extends FaweStreamChangeSet {

        private final ByteArrayOutputStream rawOut = new ByteArrayOutputStream();
        private FaweOutputStream biomeOut;
        private byte[] frozen;

        private InMemoryStreamChangeSet(World world) {
            super(world, 0, true, false);
        }

        private InMemoryStreamChangeSet(World world, byte[] prebuilt) {
            super(world, 0, true, false);
            this.frozen = prebuilt;
        }

        @Override
        public void close() throws IOException {
            if (biomeOut != null) {
                biomeOut.flush();
                frozen = rawOut.toByteArray();
                biomeOut.close();
                biomeOut = null;
            }
            super.close();
        }

        @Override
        public int getCompressedSize() {
            return frozen == null ? 0 : frozen.length;
        }

        @Override
        public long getSizeInMemory() {
            return getCompressedSize();
        }

        @Override
        public FaweOutputStream getBlockOS(int x, int y, int z) {
            return null;
        }

        @Override
        public FaweOutputStream getBiomeOS() {
            if (biomeOut == null) {
                biomeOut = new FaweOutputStream(rawOut);
            }
            return biomeOut;
        }

        @Override
        public NBTOutputStream getEntityCreateOS() {
            return null;
        }

        @Override
        public NBTOutputStream getEntityRemoveOS() {
            return null;
        }

        @Override
        public NBTOutputStream getTileCreateOS() {
            return null;
        }

        @Override
        public NBTOutputStream getTileRemoveOS() {
            return null;
        }

        @Override
        public FaweInputStream getBlockIS() {
            return null;
        }

        @Override
        public FaweInputStream getBiomeIS() {
            return frozen == null ? null : new FaweInputStream(new ByteArrayInputStream(frozen));
        }

        @Override
        public NBTInputStream getEntityCreateIS() {
            return null;
        }

        @Override
        public NBTInputStream getEntityRemoveIS() {
            return null;
        }

        @Override
        public NBTInputStream getTileCreateIS() {
            return null;
        }

        @Override
        public NBTInputStream getTileRemoveIS() {
            return null;
        }

        @Override
        public boolean isRecordingChanges() {
            return true;
        }

        @Override
        public void setRecordChanges(boolean recordChanges) {
        }

    }

}
