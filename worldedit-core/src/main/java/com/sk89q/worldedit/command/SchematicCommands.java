/*
 * WorldEdit, a Minecraft world manipulation toolkit
 * Copyright (C) sk89q <http://www.sk89q.com>
 * Copyright (C) WorldEdit team and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.sk89q.worldedit.command;

import com.fastasyncworldedit.core.configuration.Caption;
import com.fastasyncworldedit.core.configuration.Settings;
import com.fastasyncworldedit.core.event.extent.ActorSaveClipboardEvent;
import com.fastasyncworldedit.core.extent.clipboard.MultiClipboardHolder;
import com.fastasyncworldedit.core.extent.clipboard.URIClipboardHolder;
import com.fastasyncworldedit.core.internal.exception.FaweException;
import com.fastasyncworldedit.core.math.transform.MutatingOperationTransformHolder;
import com.fastasyncworldedit.core.util.MainUtil;
import com.google.common.collect.Multimap;
import com.sk89q.worldedit.LocalConfiguration;
import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.command.argument.Arguments;
import com.sk89q.worldedit.command.util.AsyncCommandBuilder;
import com.sk89q.worldedit.command.util.CommandPermissions;
import com.sk89q.worldedit.command.util.CommandPermissionsConditionGenerator;
import com.sk89q.worldedit.extension.platform.Actor;
import com.sk89q.worldedit.extension.platform.Capability;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormat;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormats;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardReader;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardWriter;
import com.sk89q.worldedit.extent.clipboard.io.share.ClipboardShareDestination;
import com.sk89q.worldedit.extent.clipboard.io.share.ClipboardShareMetadata;
import com.sk89q.worldedit.internal.util.LogManagerCompat;
import com.sk89q.worldedit.math.transform.AffineTransform;
import com.sk89q.worldedit.math.transform.Transform;
import com.sk89q.worldedit.session.ClipboardHolder;
import com.sk89q.worldedit.util.formatting.component.ErrorFormat;
import com.sk89q.worldedit.util.formatting.component.PaginationBox;
import com.sk89q.worldedit.util.formatting.component.TextComponentProducer;
import com.sk89q.worldedit.util.formatting.text.Component;
import com.sk89q.worldedit.util.formatting.text.TextComponent;
import com.sk89q.worldedit.util.formatting.text.TranslatableComponent;
import com.sk89q.worldedit.util.formatting.text.event.ClickEvent;
import com.sk89q.worldedit.util.formatting.text.event.HoverEvent;
import com.sk89q.worldedit.util.formatting.text.format.TextColor;
import com.sk89q.worldedit.util.io.Closer;
import com.sk89q.worldedit.util.io.file.FilenameException;
import org.apache.logging.log4j.Logger;
import org.enginehub.piston.annotation.Command;
import org.enginehub.piston.annotation.CommandContainer;
import org.enginehub.piston.annotation.param.Arg;
import org.enginehub.piston.annotation.param.ArgFlag;
import org.enginehub.piston.annotation.param.Switch;
import org.enginehub.piston.exception.StopExecutionException;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;

import static com.fastasyncworldedit.core.util.ReflectionUtils.as;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;

/**
 * Commands that work with schematic files.
 */
@CommandContainer(superTypes = CommandPermissionsConditionGenerator.Registration.class)
public class SchematicCommands {

    private static final Logger LOGGER = LogManagerCompat.getLogger();
    private final WorldEdit worldEdit;

    /**
     * Create a new instance.
     *
     * @param worldEdit reference to WorldEdit
     */
    public SchematicCommands(WorldEdit worldEdit) {
        checkNotNull(worldEdit);
        this.worldEdit = worldEdit;
    }

    //FAWE start
    //TODO filtering for directories, global, and private scheamtics needs to be reimplemented here
    private static List<Path> getFiles(Path root, String filter, ClipboardFormat format) {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
            for (Path entry : stream) {
                //Only get the files that match the format parameter
                if (format == null || format.isFormat(entry)) {
                    files.add(entry);
                }
            }
        } catch (IOException | DirectoryIteratorException e) {
            return null;
        }
        List<Path> fileList = new ArrayList<>();
        for (Path f : files) {
            if (Files.isDirectory(f)) {
                List<Path> subFiles = getFiles(f, filter, format);
                if (subFiles == null) {
                    continue; // empty subdir
                }
                fileList.addAll(subFiles);
            } else {
                fileList.add(f);
            }
        }
        return fileList;
    }

    @Command(
            name = "loadall",
            desc = "Load multiple clipboards (paste will randomly choose one)"
    )
    @Deprecated
    @CommandPermissions({"worldedit.clipboard.load", "worldedit.schematic.load", "worldedit.schematic.load.web", "worldedit.schematic.load.asset"})
    public void loadall(
            Actor actor, LocalSession session,
            @Arg(desc = "Format name.", def = "fast")
                    String formatName,
            @Arg(desc = "File name.")
                    String filename,
            @Switch(name = 'o', desc = "Overwrite/replace existing clipboard(s)")
                    boolean overwrite,
            @Switch(name = 'r', desc = "Apply random rotation (static by default)")
                    boolean randomRotate,
            @Switch(name = 'd', desc = "Random rotation is dynamic, changing each use")
                    boolean dynamicRandom
    ) throws FilenameException {
        final ClipboardFormat format = ClipboardFormats.findByAlias(formatName);
        if (format == null) {
            actor.print(Caption.of("fawe.worldedit.clipboard.clipboard.invalid.format", formatName));
            return;
        }
        try {
            MultiClipboardHolder all = ClipboardFormats.loadAllFromInput(actor, filename, null, true);
            if (all == null) {
                actor.print(Caption.of("fawe.worldedit.schematic.schematic.loaded", filename));
                return;
            }
            if (randomRotate) {
                for (ClipboardHolder holder : all) {
                    setRandomRotateTransform(dynamicRandom, holder);
                }
                setRandomRotateTransform(dynamicRandom, all);
            }
            if (overwrite) {
                session.setClipboard(all);
            } else {
                session.addClipboard(all);
            }
            actor.print(Caption.of("fawe.worldedit.schematic.schematic.loaded", filename));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void setRandomRotateTransform(boolean dynamicRandom, ClipboardHolder holder) {
        if (dynamicRandom) {
            MutatingOperationTransformHolder<AffineTransform> mutating = new MutatingOperationTransformHolder<>(
                    new AffineTransform(), t -> {
                int rotate = 90 * ThreadLocalRandom.current().nextInt(4);
                return t.rotateY(rotate);
            }
            );
            holder.setTransform(mutating);
        } else {
            AffineTransform transform = new AffineTransform();
            int rotate = 90 * ThreadLocalRandom.current().nextInt(4);
            transform = transform.rotateY(rotate);
            holder.setTransform(transform);
        }
    }

    @Command(
            name = "clear",
            desc = "Clear your clipboard"
    )
    @CommandPermissions({"worldedit.clipboard.clear", "worldedit.schematic.clear"})
    public void clear(Actor actor, LocalSession session) throws WorldEditException {
        session.setClipboard(null);
        actor.print(Caption.of("fawe.worldedit.clipboard.clipboard.cleared"));
    }

    @Command(
            name = "unload",
            desc = "Remove a clipboard from your multi-clipboard"
    )
    @CommandPermissions({"worldedit.clipboard.clear", "worldedit.schematic.clear"})
    public void unload(
            Actor actor, LocalSession session,
            @Arg(desc = "File name, requires extension.")
                    String fileName
    ) throws WorldEditException {
        URI uri;
        if (fileName.startsWith("file:/") || fileName.startsWith("http://") || fileName.startsWith("https://")) {
            uri = URI.create(fileName);
        } else {
            final LocalConfiguration config = this.worldEdit.getConfiguration();
            Path working = this.worldEdit.getWorkingDirectoryPath(config.saveDir);
            Path root = Settings.settings().paths().perPlayerSchematics() ? working.resolve(actor.getUniqueId().toString()) : working;
            uri = root.resolve(fileName).toUri();
        }

        ClipboardHolder clipboard = session.getClipboard();
        if (clipboard instanceof URIClipboardHolder identifiable) {
            if (identifiable.contains(uri)) {
                if (identifiable instanceof MultiClipboardHolder multi) {
                    multi.remove(uri);
                    if (multi.getHolders().isEmpty()) {
                        session.setClipboard(null);
                    }
                } else {
                    session.setClipboard(null);
                }
                actor.print(Caption.of("fawe.worldedit.clipboard.clipboard.cleared"));
                return;
            }
        }
        actor.print(Caption.of("fawe.worldedit.clipboard.clipboard.uri.not.found", fileName));
    }

    //FAWE start
    @Command(
            name = "move",
            aliases = {"m"},
            desc = "Move your loaded schematic"
    )
    @CommandPermissions({"worldedit.schematic.move", "worldedit.schematic.move.other"})
    public void move(Actor actor, LocalSession session, @Arg(desc = "Directory.") String directory) throws WorldEditException,
            IOException {
        LocalConfiguration config = worldEdit.getConfiguration();
        Path working = worldEdit.getWorkingDirectoryPath(config.saveDir);
        Path dir = Settings.settings().paths().perPlayerSchematics() ? working.resolve(actor.getUniqueId().toString()) : working;
        Path destDir;
        try {
            destDir = dir.resolve(directory);
        } catch (InvalidPathException e) {
            actor.print(Caption.of("worldedit.schematic.directory-does-not-exist", TextComponent.of(directory)));
            return;
        }
        if (!MainUtil.isInSubDirectory(working, destDir)) {
            actor.print(Caption.of("worldedit.schematic.directory-does-not-exist", TextComponent.of(String.valueOf(destDir))));
            return;
        }
        if (Settings.settings().paths().perPlayerSchematics() && !MainUtil.isInSubDirectory(dir, destDir) && !actor.hasPermission(
                "worldedit.schematic.move.other")) {
            actor.print(Caption.of("fawe.error.no-perm", "worldedit.schematic.move.other"));
            return;
        }
        ClipboardHolder clipboard = session.getClipboard();
        List<Path> sources = getFiles(clipboard);
        if (sources.isEmpty()) {
            actor.print(Caption.of("fawe.worldedit.schematic.schematic.none"));
            return;
        }
        try {
            Files.createDirectories(destDir);
        } catch (IOException e) {
            actor.print(Caption.of("worldedit.schematic.file-perm-fail", TextComponent.of(String.valueOf(destDir))));
            return;
        }
        for (Path source : sources) {
            Path destFile = destDir.resolve(source.getFileName());
            if (Files.exists(destFile)) {
                actor.print(Caption.of("fawe.worldedit.schematic.schematic.move.exists", destFile));
                continue;
            }
            if (Settings.settings().paths().perPlayerSchematics() && (!MainUtil.isInSubDirectory(
                    dir,
                    destFile
            ) || !MainUtil.isInSubDirectory(dir, source)) && !actor.hasPermission("worldedit.schematic.delete.other")) {
                actor.print(Caption.of("fawe.worldedit.schematic.schematic.move.failed", destFile,
                        Caption.of("fawe.error.no-perm", ("worldedit.schematic.move.other"))
                ));
                continue;
            }
            try {
                Path cached = source.resolveSibling("." + source.getFileName() + ".cached");
                Files.move(source, destFile);
                if (Files.exists(cached)) {
                    // Move the cached copy alongside the schematic (was previously moved onto the schematic itself)
                    Files.move(cached, destDir.resolve(cached.getFileName()));
                }
                actor.print(Caption.of("fawe.worldedit.schematic.schematic.move.success", source, destFile));
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
    }

    private List<Path> getFiles(ClipboardHolder clipboard) {
        Collection<URI> uris = Collections.emptyList();
        if (clipboard instanceof URIClipboardHolder) {
            uris = ((URIClipboardHolder) clipboard).getURIs();
        }
        List<Path> files = new ArrayList<>();
        for (URI uri : uris) {
            Path file = Path.of(uri);
            if (Files.exists(file)) {
                files.add(file);
            }
        }
        return files;
    }
    //FAWE end

    @Command(
            name = "load",
            desc = "Load a schematic into your clipboard"
    )
    @CommandPermissions({"worldedit.clipboard.load", "worldedit.schematic.load", "worldedit.schematic.load.asset", "worldedit.schematic.load.web", "worldedit.schematic.load.other"})
    public void load(
            Actor actor, LocalSession session,
            @Arg(desc = "File name.")
                    String filename,
            //FAWE start - use format-name, random rotation
            @Arg(desc = "Format name.", def = "")
                    String formatName,
            @Switch(name = 'r', desc = "Apply random rotation to the clipboard")
                    boolean randomRotate,
            @Switch(name = 'd', desc = "Random rotation is dynamic, changing each use")
                    boolean dynamicRandom
            //FAWE end
    ) throws FilenameException {
        LocalConfiguration config = worldEdit.getConfiguration();

        //FAWE start
        ClipboardFormat format;
        InputStream in;
        // if format is set explicitly, do not look up by extension!
        boolean noExplicitFormat = formatName == null;
        if (noExplicitFormat) {
            formatName = "fast";
        }
        try(final Closer closer = Closer.create()) {
            URI uri;
            if (formatName.startsWith("url:")) {
                String t = filename;
                filename = formatName;
                formatName = t;
            }
            if (filename.startsWith("url:")) {
                if (!actor.hasPermission("worldedit.schematic.load.web")) {
                    actor.print(Caption.of("fawe.error.no-perm", "worldedit.schematic.load.web"));
                    return;
                }
                UUID uuid = UUID.fromString(filename.substring(4));
                URI webUri = URI.create(Settings.settings().web().url());
                if ((format = ClipboardFormats.findByAlias(formatName)) == null) {
                    actor.print(Caption.of("worldedit.schematic.unknown-format", TextComponent.of(formatName)));
                    return;
                }
                // The interface requires the correct schematic extension - otherwise it can't be downloaded
                // So it basically only supports .schem files (sponge v2 + v3) - or the correct extensions is specified manually
                // Sadly it's not really an API endpoint but spits out the HTML source of the uploader - so no real handling
                // can happen
                URL url = webUri.resolve("uploads/" + uuid + "." + format.getPrimaryFileExtension()).toURL();
                final Path temp = Files.createTempFile("faweremoteschem", null);
                // delete temporary file when we're done
                closer.register((Closeable) () -> Files.deleteIfExists(temp));
                // write schematic into temporary file
                try (final InputStream urlIn = new BufferedInputStream(url.openStream());
                    final OutputStream tempOut = new BufferedOutputStream(Files.newOutputStream(temp))) {
                    urlIn.transferTo(tempOut);
                }
                // No format is specified -> try or fail
                if (noExplicitFormat && (format = ClipboardFormats.findByPath(temp)) == null) {
                    actor.print(Caption.of("fawe.worldedit.schematic.schematic.load-failure", TextComponent.of(filename)));
                    return;
                }
                in = Files.newInputStream(temp);
                uri = temp.toUri();
            } else {
                Path saveDir = worldEdit.getWorkingDirectoryPath(config.saveDir);
                Path dir = Settings.settings().paths().perPlayerSchematics() ? saveDir.resolve(actor.getUniqueId().toString()) : saveDir;
                Path file;
                if (filename.startsWith("#")) {
                    format = noExplicitFormat ? null : ClipboardFormats.findByAlias(formatName);
                    String[] extensions;
                    if (format != null) {
                        extensions = format.getFileExtensions().toArray(new String[0]);
                    } else {
                        extensions = ClipboardFormats.getFileExtensionArray();
                    }
                    File selected = actor.openFileOpenDialog(extensions);
                    file = selected == null ? null : selected.toPath();
                    if (file == null || !Files.exists(file)) {
                        actor.print(Caption.of("worldedit.schematic.load.does-not-exist", TextComponent.of(filename)));
                        return;
                    }
                } else {
                    if (Settings.settings().paths().perPlayerSchematics() && !actor.hasPermission("worldedit.schematic.load.other") && Pattern
                            .compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                            .matcher(filename)
                            .find()) {
                        actor.print(Caption.of("fawe.error.no-perm", "worldedit.schematic.load.other"));
                        return;
                    }
                    if (!noExplicitFormat) {
                        format = ClipboardFormats.findByAlias(formatName);
                    } else if (filename.matches(".*\\.\\w.*")) {
                        format = ClipboardFormats
                                .findByExplicitExtension(filename.substring(filename.lastIndexOf('.') + 1));
                    } else {
                        format = null;
                    }
                    file = MainUtil.resolve(dir, filename, format, false);
                }
                if (file == null || !Files.exists(file)) {
                    if (!filename.contains("../")) {
                        dir = this.worldEdit.getWorkingDirectoryPath(config.saveDir);
                        file = MainUtil.resolve(dir, filename, format, false);
                    }
                }
                if (file == null || !Files.exists(file) || !MainUtil.isInSubDirectory(saveDir, file)) {
                    actor.printError(TextComponent.of("Schematic " + filename + " does not exist! (" + (file != null && Files.exists(file)) +
                            "|" + file + "|" + (file != null && !MainUtil
                            .isInSubDirectory(saveDir, file)) + ")"));
                    return;
                }
                if (format == null) {
                    format = ClipboardFormats.findByPath(file);
                    if (format == null) {
                        if (noExplicitFormat) {
                            actor.print(Caption.of("fawe.worldedit.schematic.schematic.load-failure", TextComponent.of(file.getFileName().toString())));
                        } else {
                            actor.print(Caption.of("worldedit.schematic.unknown-format", TextComponent.of(formatName)));
                        }
                        return;
                    }
                }
                in = Files.newInputStream(file);
                // File#toURI to match the URIs held by URIClipboardHolder
                uri = file.toFile().toURI();
            }
            closer.register(in);
            format.hold(actor, uri, in);
            if (randomRotate) {
                setRandomRotateTransform(dynamicRandom, session.getClipboard());
            }
            actor.print(Caption.of("fawe.worldedit.schematic.schematic.loaded", filename));
        } catch (IllegalArgumentException e) {
            actor.print(Caption.of("worldedit.schematic.unknown-filename", TextComponent.of(filename)));
        } catch (EOFException e) {
            // EOFException is extending IOException - but the IOException error is too generic.
            // EOF mostly occurs when there was unexpected content in the schematic - due to the wrong reader (= version)
            actor.print(Caption.of("fawe.worldedit.schematic.schematic.load-failure",
                    TextComponent.of(e.getMessage() != null ? e.getMessage() : "EOFException"))); // often null...
            LOGGER.error("Error loading a schematic", e);
        } catch (IOException e) {
            actor.print(Caption.of("worldedit.schematic.file-not-exist", TextComponent.of(Objects.toString(e.getMessage()))));
            LOGGER.warn("Failed to load a saved clipboard", e);
        } catch (Exception e) {
            actor.print(Caption.of("fawe.worldedit.schematic.schematic.load-failure", TextComponent.of(e.getMessage())));
            LOGGER.error("Error loading a schematic", e);
        }
        //FAWE end
    }

    @Command(
            name = "save",
            desc = "Save your clipboard into a schematic file"
    )
    @CommandPermissions({"worldedit.clipboard.save", "worldedit.schematic.save", "worldedit.schematic.save.other", "worldedit.schematic.save.global"})
    public void save(
            Actor actor, LocalSession session,
            @Arg(desc = "File name.")
                    String filename,
            @Arg(desc = "Format name.", def = "fast") //FAWE: def: sponge -> fast
                ClipboardFormat format,
            @Switch(name = 'f', desc = "Overwrite an existing file.")
                    boolean allowOverwrite,
            //FAWE start
            @Switch(name = 'g', desc = "Bypasses per-player-schematic folders")
                    boolean global
    ) throws WorldEditException {

         if (global && !actor.hasPermission("worldedit.schematic.save.global")) {
             actor.print(Caption.of("fawe.error.no-perm", "worldedit.schematic.save.global"));
             return;
        }

        //FAWE end
        if (worldEdit.getPlatformManager().queryCapability(Capability.GAME_HOOKS).getDataVersion() == -1) {
            actor.print(TranslatableComponent.of("worldedit.schematic.unsupported-minecraft-version"));
            return;
        }

        LocalConfiguration config = worldEdit.getConfiguration();

        Path dir = worldEdit.getWorkingDirectoryPath(config.saveDir);

        //FAWE start
        if (!global && Settings.settings().paths().perPlayerSchematics()) {
            dir = dir.resolve(actor.getUniqueId().toString());
        }

        boolean other = false;
        if (filename.contains("../")) {
            other = true;
            if (!actor.hasPermission("worldedit.schematic.save.other")) {
                actor.print(Caption.of("fawe.error.no-perm", "worldedit.schematic.save.other"));
                return;
            }
            if (filename.startsWith("../")) {
                dir = worldEdit.getWorkingDirectoryPath(config.saveDir);
                filename = filename.substring(3);
            }
        }

        Path f = worldEdit.getSafeSaveFile(actor, dir.toFile(), filename, format.getPrimaryFileExtension()).toPath();
        String savedName = f.getFileName().toString();
        int i = savedName.lastIndexOf('.');
        if (i == -1 && savedName.isEmpty() || i == 0) {
            Path directory = f.getParent();
            int fileNumber = Files.exists(directory) ? MainUtil.getMaxFileId(directory) : 0;
            String extension = i == 0 ? savedName.substring(i + 1) : format.getPrimaryFileExtension();
            String name = String.format("%s.%s", fileNumber, extension);
            f = directory.resolve(name);
            filename += name;
        }
        boolean overwrite = Files.exists(f);
        if (overwrite) {
            if (!actor.hasPermission("worldedit.schematic.delete")) {
                throw new StopExecutionException(Caption.of("worldedit.schematic.already-exists"));
            }
            if (other) {
                if (!actor.hasPermission("worldedit.schematic.delete.other")) {
                    actor.print(Caption.of("fawe.error.no-perm", "worldedit.schematic.delete.other"));
                    return;
                }
            }
            if (!allowOverwrite) {
                actor.print(Caption.of("worldedit.schematic.save.already-exists"));
                return;
            }
        }
        //FAWE end

        // Create parent directories
        Path parent = f.getParent();
        if (parent != null && !Files.exists(parent)) {
            try {
                Files.createDirectories(parent);
            } catch (IOException e) {
                throw new StopExecutionException(Caption.of(
                        "worldedit.schematic.save.failed-directory"));
            }
        }

        ClipboardHolder holder = session.getClipboard();

        SchematicSaveTask task = new SchematicSaveTask(actor, f, dir, format, holder, overwrite);
        AsyncCommandBuilder
            .wrap(task, actor)
            .registerWithSupervisor(worldEdit.getSupervisor(), "Saving schematic " + filename)
            .setDelayMessage(Caption.of("worldedit.schematic.save.saving"))
            .onSuccess(
                overwrite
                    ? Caption.of("fawe.worldedit.schematic.schematic.overwritten")
                    : Caption.of("fawe.worldedit.schematic.schematic.saved", filename), null
            )
            .onFailure(
                Caption.of("worldedit.schematic.failed-to-save"),
                worldEdit.getPlatformManager().getPlatformCommandManager().getExceptionConverter()
            )
            .buildAndExec(worldEdit.getExecutorService());
    }

    @Command(
            name = "share",
            desc = "Share your clipboard as a schematic online"
    )
    @CommandPermissions({ "worldedit.clipboard.share", "worldedit.schematic.share" })
    public void share(Actor actor, LocalSession session,
                      @Arg(desc = "Schematic name. Defaults to name-millis", def = "")
                          String schematicName,
                      @Arg(desc = "Share location", def = "arkitektonika") //FAWE: def: ehpaste -> arkitektonika
                          ClipboardShareDestination destination,
                      @Arg(desc = "Format name", def = "fast") //FAWE: def: sponge -> fast
                          ClipboardFormat format) throws WorldEditException {
        if (worldEdit.getPlatformManager().queryCapability(Capability.GAME_HOOKS).getDataVersion() == -1) {
            actor.printError(TranslatableComponent.of("worldedit.schematic.unsupported-minecraft-version"));
            return;
        }

        if (format == null) {
            format = destination.getDefaultFormat();
        }

        if (!destination.supportsFormat(format)) {
            actor.printError(Caption.of( //FAWE: TranslatableComponent -> Caption
                "worldedit.schematic.share.unsupported-format",
                TextComponent.of(destination.getName()),
                TextComponent.of(format.getName())
            ));
            return;
        }

        ClipboardHolder holder = session.getClipboard();

        SchematicShareTask task = new SchematicShareTask(actor, holder, destination, format, schematicName);
        AsyncCommandBuilder.wrap(task, actor)
                .registerWithSupervisor(worldEdit.getSupervisor(), "Sharing schematic")
                .setDelayMessage(TranslatableComponent.of("worldedit.schematic.save.saving"))
                .setWorkingMessage(TranslatableComponent.of("worldedit.schematic.save.still-saving"))
                .onSuccess("Shared", (consumer -> consumer.accept(actor)))
                .onFailure("Failed to share schematic", worldEdit.getPlatformManager().getPlatformCommandManager().getExceptionConverter())
                .buildAndExec(worldEdit.getExecutorService());
    }

    @Command(
            name = "delete",
            aliases = {"d"},
            desc = "Delete a saved schematic"
    )
    @CommandPermissions("worldedit.schematic.delete")
    public void delete(
            Actor actor, LocalSession session,
            @Arg(desc = "File name.")
            String filename
    ) throws WorldEditException, IOException {
        LocalConfiguration config = worldEdit.getConfiguration();
        //FAWE start
        Path working = worldEdit.getWorkingDirectoryPath(config.saveDir);
        Path dir = Settings.settings().paths().perPlayerSchematics() ? working.resolve(actor.getUniqueId().toString()) : working;
        List<Path> files = new ArrayList<>();

        if (filename.equalsIgnoreCase("*")) {
            files.addAll(getFiles(session.getClipboard()));
        } else {
            try {
                files.add(MainUtil.resolveRelative(dir.resolve(filename)));
            } catch (InvalidPathException e) {
                actor.print(Caption.of("worldedit.schematic.delete.does-not-exist", TextComponent.of(filename)));
                return;
            }
        }

        if (files.isEmpty()) {
            actor.print(Caption.of("worldedit.schematic.delete.does-not-exist", TextComponent.of(filename)));
            return;
        }
        for (Path f : files) {
            if (!MainUtil.isInSubDirectory(working, f) || !Files.exists(f)) {
                actor.print(Caption.of("worldedit.schematic.delete.does-not-exist", TextComponent.of(filename)));
                continue;
            }
            if (Settings.settings().paths().perPlayerSchematics() && !MainUtil.isInSubDirectory(dir, f) && !actor.hasPermission(
                    "worldedit.schematic.delete.other")) {
                actor.print(Caption.of("fawe.error.no-perm", "worldedit.schematic.delete.other"));
                continue;
            }
            if (!deleteFile(f)) {
                actor.print(Caption.of("worldedit.schematic.delete.failed", TextComponent.of(filename)));
                continue;
            }
            actor.print(Caption.of("worldedit.schematic.delete.deleted", filename));
        }
        //FAWE end
    }

    //FAWE start
    private boolean deleteFile(Path file) {
        try {
            Files.delete(file);
        } catch (IOException e) {
            return false;
        }
        try {
            Files.deleteIfExists(file.resolveSibling("." + file.getFileName() + ".cached"));
        } catch (IOException ignored) {
            // Best effort, matches File#delete
        }
        return true;
    }
    //FAWE end

    @Command(
            name = "formats",
            aliases = {"listformats", "f"},
            desc = "List available formats"
    )
    @CommandPermissions(
            value = "worldedit.schematic.formats",
            queued = false
    )
    public void formats(Actor actor) {
        actor.print(Caption.of("worldedit.schematic.formats.title"));
        StringBuilder builder;
        boolean first = true;
        for (ClipboardFormat format : ClipboardFormats.getAll()) {
            builder = new StringBuilder();
            builder.append(format.getName()).append(": ");
            for (String lookupName : format.getAliases()) {
                if (!first) {
                    builder.append(", ");
                }
                builder.append(lookupName);
                first = false;
            }
            first = true;
            actor.print(TextComponent.of(builder.toString()));
        }
    }

    @Command(
            name = "list",
            aliases = {"all", "ls"},
            desc = "List saved schematics",
            descFooter = "Note: Format is not fully verified until loading."
    )
    @CommandPermissions(
            value = "worldedit.schematic.list",
            queued = false
    )
    public void list(
            Actor actor, LocalSession session,
            @ArgFlag(name = 'p', desc = "Page to view.", def = "1")
                    int page,
            @Switch(name = 'd', desc = "Sort by date, oldest first")
                    boolean oldFirst,
            @Switch(name = 'n', desc = "Sort by date, newest first")
                    boolean newFirst,
            @ArgFlag(name = 'f', desc = "Restricts by format.", def = "")
                    String formatName,
            @Arg(name = "filter", desc = "Filter for schematics", def = "all")
                    String filter, Arguments arguments
    ) throws WorldEditException {
        if (oldFirst && newFirst) {
            throw new StopExecutionException(Caption.of("worldedit.schematic.sorting-old-new"));
        }
        //FAWE start
        String pageCommand = "/" + arguments.get();
        LocalConfiguration config = worldEdit.getConfiguration();
        Path dir = worldEdit.getWorkingDirectoryPath(config.saveDir);

        String schemCmd = "//schematic";
        String loadSingle = schemCmd + " load";
        String loadMulti = schemCmd + " loadall";
        String unload = schemCmd + " unload";
        String delete = schemCmd + " delete";
        String list = schemCmd + " list";
        String showCmd = schemCmd + " show";

        List<String> args = filter.isEmpty() ? Collections.emptyList() : Arrays.asList(filter.split(" "));

        URIClipboardHolder multi = as(URIClipboardHolder.class, session.getExistingClipboard());

        final boolean hasShow = false;

        //If player forgot -p argument
        boolean playerFolder = Settings.settings().paths().perPlayerSchematics();
        UUID uuid = playerFolder ? actor.getUniqueId() : null;
        List<Path> files = UtilityCommands.getFiles(dir, actor, args, formatName, playerFolder, oldFirst, newFirst);
        List<Map.Entry<URI, String>> entries = UtilityCommands.filesToEntry(dir, files, uuid);

        Function<URI, Boolean> isLoaded = multi == null ? f -> false : multi::contains;

        List<Component> components = UtilityCommands.entryToComponent(dir, entries, isLoaded,
                (name, path, type, loaded) -> {
                    TextComponentProducer msg = new TextComponentProducer();

                    msg.append(Caption.of("worldedit.schematic.dash.symbol"));

                    if (loaded) {
                        msg.append(Caption.of("worldedit.schematic.minus.symbol")
                                .clickEvent(ClickEvent.of(ClickEvent.Action.SUGGEST_COMMAND, unload + " " + path))
                                .hoverEvent(HoverEvent.of(
                                        HoverEvent.Action.SHOW_TEXT,
                                        Caption.of("worldedit.schematic.unload")
                                )));
                    } else {
                        msg.append(Caption.of("worldedit.schematic.plus.symbol")
                                .clickEvent(ClickEvent.of(ClickEvent.Action.SUGGEST_COMMAND, loadMulti + " " + path))
                                .hoverEvent(HoverEvent.of(
                                        HoverEvent.Action.SHOW_TEXT,
                                        Caption.of("worldedit.schematic.clipboard")
                                )));
                    }
                    if (type != UtilityCommands.URIType.DIRECTORY) {
                        msg.append(Caption.of("worldedit.schematic.x.symbol")
                                .clickEvent(ClickEvent.of(ClickEvent.Action.SUGGEST_COMMAND, delete + " " + path))
                                .hoverEvent(HoverEvent.of(HoverEvent.Action.SHOW_TEXT, Caption.of("worldedit.schematic.delete")))
                        );
                    } else if (hasShow) {
                        msg.append(Caption.of("worldedit.schematic.0.symbol")
                                .clickEvent(ClickEvent.of(ClickEvent.Action.SUGGEST_COMMAND, showCmd + " " + path))
                                .hoverEvent(HoverEvent.of(
                                        HoverEvent.Action.SHOW_TEXT,
                                        Caption.of("worldedit.schematic.visualize")
                                ))
                        );
                    }
                    TextComponent msgElem = TextComponent.of(name);
                    if (type != UtilityCommands.URIType.DIRECTORY) {
                        msgElem = msgElem.clickEvent(ClickEvent.of(ClickEvent.Action.SUGGEST_COMMAND, loadSingle + " " + path));
                        msgElem = msgElem.hoverEvent(HoverEvent.of(
                                HoverEvent.Action.SHOW_TEXT,
                                Caption.of("worldedit.schematic.load")
                        ));
                    } else {
                        msgElem = msgElem.clickEvent(ClickEvent.of(ClickEvent.Action.SUGGEST_COMMAND, list + " " + path));
                        msgElem = msgElem.hoverEvent(HoverEvent.of(
                                HoverEvent.Action.SHOW_TEXT,
                                Caption.of("worldedit.schematic.list")
                        ));
                    }
                    msg.append(msgElem);

                    if (type == UtilityCommands.URIType.FILE) {
                        long filesize = 0;
                        try {
                            Path base = dir.toAbsolutePath();
                            filesize = Files.size((playerFolder ? base.resolve(uuid.toString()) : base).resolve(path));
                        } catch (IOException e) {
                            e.printStackTrace();
                        }
                        TextComponent sizeElem = TextComponent.of(String.format(" (%.1f kb)", filesize / 1000.0), TextColor.GRAY);
                        msg.append(sizeElem);
                    }
                    return msg.create();
                }
        );

        long totalBytes = 0;
        Path parentDir = playerFolder ? dir.toAbsolutePath().resolve(uuid.toString()) : dir.toAbsolutePath();
        try {
            List<Path> toAddUp = getFiles(parentDir, null, null);
            if (toAddUp != null && !toAddUp.isEmpty()) {
                for (Path schem : toAddUp) {
                    String schemName = schem.getFileName().toString();
                    if (schemName.endsWith(".schem") || schemName.endsWith(".schematic")) {
                        totalBytes += Files.size(schem);
                    }
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
        }

        String headerBytesElem = String.format("%.1fkb", totalBytes / 1000.0);

        if (Settings.settings().paths().perPlayerSchematics() && actor.getLimit().SCHEM_FILE_SIZE_LIMIT > -1) {
            headerBytesElem += String.format(
                    " / %dkb",
                    actor.getLimit().SCHEM_FILE_SIZE_LIMIT
            );
        }

        if (Settings.settings().paths().perPlayerSchematics()) {
            String fullHeader = "| My Schematics: " + headerBytesElem + " |";
            PaginationBox paginationBox = PaginationBox.fromComponents(fullHeader, pageCommand, components);
            actor.print(paginationBox.create(page));
        } else {
            String fullHeader = "| Schematics: " + headerBytesElem + " |";
            PaginationBox paginationBox = PaginationBox.fromComponents(fullHeader, pageCommand, components);
            actor.print(paginationBox.create(page));
        }
        //FAWE end

    }

    private static class SchematicLoadTask implements Callable<ClipboardHolder> {

        private final Actor actor;
        private final Path file;
        private final ClipboardFormat format;

        SchematicLoadTask(Actor actor, Path file, ClipboardFormat format) {
            this.actor = actor;
            this.file = file;
            this.format = format;
        }

        @Override
        public ClipboardHolder call() throws Exception {
            try (Closer closer = Closer.create()) {
                InputStream fis = closer.register(Files.newInputStream(file));
                BufferedInputStream bis = closer.register(new BufferedInputStream(fis));
                ClipboardReader reader = closer.register(format.getReader(bis));

                Clipboard clipboard = reader.read();
                LOGGER.info(actor.getName() + " loaded " + file.toRealPath());
                return new ClipboardHolder(clipboard);
            }
        }

    }

    private abstract static class SchematicOutputTask<T> implements Callable<T> {
        protected final Actor actor;
        protected final ClipboardFormat format;
        protected final ClipboardHolder holder;

        SchematicOutputTask(
                Actor actor,
                ClipboardFormat format,
                ClipboardHolder holder
        ) {
            this.actor = actor;
            this.format = format;
            this.holder = holder;
        }

        protected void writeToOutputStream(OutputStream outputStream) throws IOException, WorldEditException {
            Clipboard clipboard = holder.getClipboard();
            Transform transform = MutatingOperationTransformHolder.transform(holder.getTransform()); //FAWE: mutate transform
            Clipboard target = clipboard.transform(transform);

            try (Closer closer = Closer.create()) {
                OutputStream stream = closer.register(outputStream);
                BufferedOutputStream bos = closer.register(new BufferedOutputStream(stream));
                ClipboardWriter writer = closer.register(format.getWriter(bos));
                writer.write(target);
            }
        }
    }

    private static class SchematicSaveTask extends SchematicOutputTask<Void> {
        private final Actor actor;
        private Path file; //FAWE: un-finalize
        private final boolean overwrite;
        private final Path rootDir; //FAWE: add root-dir

        SchematicSaveTask(
                Actor actor,
                Path file,
                Path rootDir,
                ClipboardFormat format,
                ClipboardHolder holder,
                boolean overwrite
        ) {
            super(actor, format, holder);
            this.actor = actor;
            this.file = file;
            this.overwrite = overwrite;
            this.rootDir = rootDir; //FAWE: add root-dir
        }

        @Override
        public Void call() throws Exception {
            Clipboard clipboard = holder.getClipboard();
            Transform transform = MutatingOperationTransformHolder.transform(holder.getTransform()); //FAWE - mutating transform
            Clipboard target;

            //FAWE start
            boolean checkFilesize = Settings.settings().paths().perPlayerSchematics()
                    && actor.getLimit().SCHEM_FILE_SIZE_LIMIT > -1;

            double directorysizeKb = 0;
            final Path originalFile = file;
            final String SCHEMATIC_NAME = file.getFileName().toString();

            double oldKbOverwritten = 0;

            int numFiles = -1;
            if (checkFilesize) {
                List<Path> toAddUp = getFiles(rootDir, null, null);
                if (toAddUp != null && toAddUp.size() != 0) {
                    for (Path child : toAddUp) {
                        String childName = child.getFileName().toString();
                        if (childName.endsWith(".schem") || childName.endsWith(".schematic")) {
                            directorysizeKb += Files.size(child) / 1000.0;
                            numFiles++;
                        }
                    }
                }
                if (overwrite) {
                    oldKbOverwritten = Files.size(file) / 1000.0;
                    int iter = 1;
                    while (Files.exists(originalFile.resolveSibling(
                            SCHEMATIC_NAME + "." + iter + "." + format.getPrimaryFileExtension()))) {
                        iter++;
                    }
                    file = originalFile.resolveSibling(SCHEMATIC_NAME + "." + iter + "." + format.getPrimaryFileExtension());
                }
            }


            if (Settings.settings().paths().perPlayerSchematics() && actor.getLimit().SCHEM_FILE_NUM_LIMIT > -1) {

                if (numFiles == -1) {
                    numFiles = 0;
                    List<Path> toAddUp = getFiles(rootDir, null, null);
                    if (toAddUp != null && toAddUp.size() != 0) {
                        for (Path child : toAddUp) {
                            String childName = child.getFileName().toString();
                            if (childName.endsWith(".schem") || childName.endsWith(".schematic")) {
                                numFiles++;
                            }
                        }
                    }
                }
                int limit = actor.getLimit().SCHEM_FILE_NUM_LIMIT;

                if (numFiles >= limit) {
                    LOGGER.info(actor.getName() + " failed to save " + file.toAbsolutePath().normalize() + " - too many schematics!");
                    throw new FaweException(Caption.of("fawe.error.schematic.over.limit", numFiles, limit));
                }
            }
            //FAWE end

            // If we have a transform, bake it into the copy
            if (transform.isIdentity()) {
                target = clipboard;
            } else {
                target = clipboard.transform(transform);
            }

            try (Closer closer = Closer.create()) {
                OutputStream fos = closer.register(Files.newOutputStream(file));
                BufferedOutputStream bos = closer.register(new BufferedOutputStream(fos));
                ClipboardWriter writer = closer.register(format.getWriter(bos));
                //FAWE start
                URI uri = null;
                if (holder instanceof URIClipboardHolder) {
                    uri = ((URIClipboardHolder) holder).getURI(clipboard);
                }
                if (new ActorSaveClipboardEvent(actor, clipboard, uri, file.toFile().toURI()).call()) {
                    writer.write(target);
                    closer.close(); // release the new .schem file so that its size can be measured
                    double filesizeKb = Files.size(file) / 1000.0;

                    actor.print(Caption.of("fawe.worldedit.schematic.schematic.size", SCHEMATIC_NAME, String.format("%.1f", filesizeKb)));

                    if (checkFilesize) {

                        double curKb = filesizeKb + directorysizeKb;
                        int allocatedKb = actor.getLimit().SCHEM_FILE_SIZE_LIMIT;

                        if (overwrite) {
                            curKb -= oldKbOverwritten;
                        }

                        if ((curKb) > allocatedKb) {
                            Files.deleteIfExists(file);
                            LOGGER.info(actor.getName() + " failed to save " + SCHEMATIC_NAME + " - not enough space!");
                            throw new FaweException(Caption.of(
                                    "fawe.error.schematic.over.disk.limit",
                                    String.format("%.1f", curKb),
                                    String.format("%dkb", allocatedKb)
                            ));
                        }
                        if (overwrite) {
                            Files.move(file, originalFile, StandardCopyOption.REPLACE_EXISTING);
                        } else {
                            numFiles++;
                        }

                        actor.print(Caption.of("fawe.worldedit.schematic.schematic.disk.space", String.format("%.1f", (allocatedKb - curKb))));
                    }

                    if (Settings.settings().paths().perPlayerSchematics() && actor.getLimit().SCHEM_FILE_NUM_LIMIT > -1) {
                        actor.print(Caption.of("fawe.worldedit.schematic.schematic.slots.free", (actor.getLimit().SCHEM_FILE_NUM_LIMIT - numFiles)));
                    }
                    LOGGER.info(actor.getName() + " saved " + file.toAbsolutePath().normalize());
                } else {
                    actor.print(Caption.of("fawe.cancel.reason.manual"));
                }
            }
            //FAWE end
            return null;
        }
    }

    private static class SchematicShareTask extends SchematicOutputTask<Consumer<Actor>> {
        private final Actor actor;
        private final String name;
        private final ClipboardShareDestination destination;

        SchematicShareTask(Actor actor,
                           ClipboardHolder holder,
                           ClipboardShareDestination destination,
                           ClipboardFormat format,
                           String name) {
            super(actor, format, holder);
            this.actor = actor;
            this.name = name;
            this.destination = destination;
        }

        @Override
        public Consumer<Actor> call() throws Exception {
            ClipboardShareMetadata metadata = new ClipboardShareMetadata(
                format,
                this.actor.getName(),
                name == null ? actor.getName() + "-" + System.currentTimeMillis() : name
            );

            return destination.share(metadata, this::writeToOutputStream);
        }
    }

    private static class SchematicListTask implements Callable<Component> {

        private final String prefix;
        private final int sortType;
        private final int page;
        private final Path rootDir;
        private final String pageCommand;
        private final String filter;
        private final String formatName;

        SchematicListTask(
                String prefix, int sortType, int page, String pageCommand,
                String filter, String formatName
        ) {
            this.prefix = prefix;
            this.sortType = sortType;
            this.page = page;
            this.rootDir = WorldEdit.getInstance().getWorkingDirectoryPath(prefix);
            this.pageCommand = pageCommand;
            this.filter = filter;
            this.formatName = formatName;
        }

        @Override
        public Component call() throws Exception {
            ClipboardFormat format = ClipboardFormats.findByAlias(formatName);
            List<Path> fileList = getFiles(rootDir, filter, format);

            if (fileList == null || fileList.isEmpty()) {
                return ErrorFormat.wrap("No schematics found.");
            }

            //FAWE start
            Path[] files = new Path[fileList.size()];
            fileList.toArray(files);
            // cleanup file list
            Arrays.sort(files, (f1, f2) -> {
                // http://stackoverflow.com/questions/203030/best-way-to-list-files-in-java-sorted-by-date-modified
                int res;
                if (sortType == 0) { // use name by default
                    int p = f1.getParent().toString().compareTo(f2.getParent().toString());
                    if (p == 0) { // same parent, compare names
                        res = f1.getFileName().toString().compareTo(f2.getFileName().toString());
                    } else { // different parent, sort by that
                        res = p;
                    }
                } else {
                    res = Long.compare(UtilityCommands.lastModified(f1), UtilityCommands.lastModified(f2)); // use date if there is a flag
                    if (sortType == 1) {
                        res = -res; // flip date for newest first instead of oldest first
                    }
                }
                return res;
            });

            //FAWE end
            PaginationBox paginationBox = new SchematicPaginationBox(prefix, files, pageCommand);
            return paginationBox.create(page);
        }

    }

    private static class SchematicPaginationBox extends PaginationBox {

        //FAWE start - Expand to per player schematics
        private final String prefix;
        private final Path[] files;

        SchematicPaginationBox(String rootDir, Path[] files, String pageCommand) {
            super("worldedit.schematic.available", pageCommand);
            this.prefix = rootDir == null ? "" : rootDir;
            this.files = files;
            //FAWE end
        }

        @Override
        public Component getComponent(int number) {
            checkArgument(number < files.length && number >= 0);
            //FAWE start - Per player schematic support & translatable things
            Path file = files[number];
            String fileName = file.getFileName().toString();
            Multimap<String, ClipboardFormat> exts = ClipboardFormats.getFileExtensionMap();
            String format = exts.get(com.google.common.io.Files.getFileExtension(fileName))
                    .stream().findFirst().map(ClipboardFormat::getName).orElse("Unknown");
            boolean inRoot = file.getParent().getFileName().toString().equals(prefix);

            String path = inRoot ? fileName : file.toString().split(Pattern.quote(prefix + file.getFileSystem().getSeparator()))[1];

            return TextComponent.builder()
                    .content("")
                    .append(TranslatableComponent.of("worldedit.schematic.load.symbol")
                            .clickEvent(ClickEvent
                                    .of(ClickEvent.Action.RUN_COMMAND, "/schem load \"" + path + "\""))
                            .hoverEvent(HoverEvent.of(
                                    HoverEvent.Action.SHOW_TEXT,
                                    TranslatableComponent.of("worldedit.schematic.click-to-load")
                            )))
                    .append(TextComponent.space())
                    .append(TextComponent.of(path)
                            .hoverEvent(HoverEvent.of(HoverEvent.Action.SHOW_TEXT, TextComponent.of(format))))
                    .build();
            //FAWE end
        }

        @Override
        public int getComponentsSize() {
            return files.length;
        }

    }

}
