package com.sk89q.worldedit.extent.clipboard.io;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.Set;

class ClipboardFormatsTest {

    @Test
    void findByPath() {
        Assertions.assertSame(
                BuiltInClipboardFormat.SPONGE_V1_SCHEMATIC,
                ClipboardFormats.findByPath(getTestSchematic("sponge1.schem"))
        );
        Assertions.assertSame(
                BuiltInClipboardFormat.FAST_V2,
                ClipboardFormats.findByPath(getTestSchematic("sponge2.schem"))
        );
        Assertions.assertSame(
                BuiltInClipboardFormat.FAST_V3,
                ClipboardFormats.findByPath(getTestSchematic("sponge3.schem"))
        );
        Assertions.assertSame(
                BuiltInClipboardFormat.MCEDIT_SCHEMATIC,
                ClipboardFormats.findByPath(getTestSchematic("mcedit.mce"))
        );
        Assertions.assertSame(
                BuiltInClipboardFormat.MINECRAFT_STRUCTURE,
                ClipboardFormats.findByPath(getTestSchematic("minecraft_structure.nbt"))
        );
        Assertions.assertSame(
                BuiltInClipboardFormat.PNG,
                ClipboardFormats.findByPath(getTestSchematic("1x1.png"))
        );

        Assertions.assertNull(
                ClipboardFormats.findByPath(getTestSchematic("custom_format.xyz"))
        );
        ClipboardFormats.registerClipboardFormat(new CustomTestingClipboardFormat());
        Assertions.assertInstanceOf(
                CustomTestingClipboardFormat.class,
                ClipboardFormats.findByPath(getTestSchematic("custom_format.xyz"))
        );
    }

    private static Path getTestSchematic(String name) {
        return Path.of("src", "test", "resources", "fastasyncworldedit", "schematics", name);
    }

    private static final class CustomTestingClipboardFormat implements ClipboardFormat {

        @Override
        public String getName() {
            return "Custom Testing Format";
        }

        @Override
        public boolean isFormat(final Path file) {
            return file.getFileName().toString().endsWith(".xyz");
        }

        @Override
        public Set<String> getAliases() {
            return Set.of();
        }

        @Override
        public ClipboardReader getReader(final InputStream inputStream) {
            return null;
        }

        @Override
        public ClipboardWriter getWriter(final OutputStream outputStream) {
            return null;
        }

        @Override
        public String getPrimaryFileExtension() {
            return "";
        }

        @Override
        public Set<String> getFileExtensions() {
            return Set.of();
        }

        @Override
        public Set<String> getExplicitFileExtensions() {
            return Set.of();
        }

    }

}
