package com.sk89q.worldedit.command;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class UtilityCommandsTest {

    private static Path touch(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        return Files.createFile(file);
    }

    private static Set<String> collect(Path root, Path start, Predicate<File> descend) throws IOException {
        List<File> found = new ArrayList<>();
        UtilityCommands.allFilesRecursive(root.toFile(), start.toFile(), descend, found::add);
        return found.stream()
                .map(f -> root.relativize(f.toPath()).toString().replace(File.separatorChar, '/'))
                .collect(Collectors.toSet());
    }

    @Test
    void listsFilesOfAllSubfolders(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectory(tmp.resolve("schematics"));
        touch(root.resolve("a.schem"));
        touch(root.resolve("sub/b.schem"));
        touch(root.resolve("sub/deep/c.schem"));
        Files.createDirectories(root.resolve("empty"));

        assertEquals(Set.of("a.schem", "sub/b.schem", "sub/deep/c.schem"), collect(root, root, f -> true));
        assertEquals(Set.of("sub/b.schem", "sub/deep/c.schem"), collect(root, root.resolve("sub"), f -> true));
    }

    @Test
    void skipsFoldersRejectedByPredicate(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectory(tmp.resolve("schematics"));
        touch(root.resolve("a.schem"));
        touch(root.resolve("skip/b.schem"));

        assertEquals(Set.of("a.schem"), collect(root, root, f -> !f.getName().equals("skip")));
    }

    @Test
    void neverFollowsSymlinks(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectory(tmp.resolve("schematics"));
        Path outside = Files.createDirectory(tmp.resolve("outside"));
        touch(root.resolve("a.schem"));
        Path secret = touch(outside.resolve("secret.schem"));
        try {
            Files.createSymbolicLink(root.resolve("linkdir"), outside);
            Files.createSymbolicLink(root.resolve("linkfile.schem"), secret);
            Files.createSymbolicLink(root.resolve("loop"), root);
        } catch (UnsupportedOperationException | IOException e) {
            assumeTrue(false, "symbolic links not supported here");
        }

        assertEquals(Set.of("a.schem"), collect(root, root, f -> true));
    }

    @Test
    void rootBehindSymlinkKeepsGivenPaths(@TempDir Path tmp) throws IOException {
        Path realRoot = Files.createDirectory(tmp.resolve("real"));
        touch(realRoot.resolve("sub/b.schem"));
        Path root = tmp.resolve("schematics");
        try {
            Files.createSymbolicLink(root, realRoot);
        } catch (UnsupportedOperationException | IOException e) {
            assumeTrue(false, "symbolic links not supported here");
        }

        assertEquals(Set.of("sub/b.schem"), collect(root, root, f -> true));
    }

    @Test
    void listsNothingOutsideRoot(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectory(tmp.resolve("schematics"));
        Path outside = Files.createDirectory(tmp.resolve("outside"));
        touch(outside.resolve("secret.schem"));

        List<File> found = new ArrayList<>();
        UtilityCommands.allFilesRecursive(root.toFile(), outside.toFile(), f -> true, found::add);
        UtilityCommands.allFilesRecursive(root.toFile(), root.resolve("..").toFile(), f -> true, found::add);
        UtilityCommands.allFilesRecursive(root.toFile(), root.resolve("missing").toFile(), f -> true, found::add);
        assertEquals(List.of(), found);
    }

}
