package com.fastasyncworldedit.core.extent.clipboard;

import com.fastasyncworldedit.core.nbt.FaweCompoundTag;
import com.sk89q.worldedit.math.BlockVector3;
import org.enginehub.linbus.tree.LinCompoundTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DiskOptimizedClipboardTest {

    @Test
    void reloadAndCloseWithTilesDoesNotGrowFile(@TempDir Path tempDir) throws Exception {
        File file = tempDir.resolve("clipboard.bd").toFile();
        LinCompoundTag tileTag = LinCompoundTag.builder()
                .putString("id", "minecraft:chest")
                .putInt("x", 1)
                .putInt("y", 2)
                .putInt("z", 3)
                .build();

        try (DiskOptimizedClipboard clipboard = new DiskOptimizedClipboard(BlockVector3.at(8, 8, 8), file)) {
            clipboard.tile(1, 2, 3, FaweCompoundTag.of(tileTag));
        }

        long initialSize = file.length();

        for (int i = 0; i < 5; i++) {
            try (DiskOptimizedClipboard loaded = DiskOptimizedClipboard.loadFromFile(file)) {
                assertEquals(1, loaded.getTileEntities().size());
            }
            assertEquals(initialSize, file.length());
        }
    }

}
