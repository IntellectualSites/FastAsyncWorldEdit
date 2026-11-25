package com.fastasyncworldedit.core.history;

import com.fastasyncworldedit.core.Fawe;
import com.fastasyncworldedit.core.configuration.Settings;
import com.fastasyncworldedit.core.database.DBHandler;
import com.fastasyncworldedit.core.database.RollbackDatabase;
import com.fastasyncworldedit.core.history.changeset.FaweStreamChangeSet;
import com.fastasyncworldedit.core.history.changeset.SimpleChangeSetSummary;
import com.fastasyncworldedit.core.internal.io.FaweInputStream;
import com.fastasyncworldedit.core.internal.io.FaweOutputStream;
import com.fastasyncworldedit.core.math.IntPair;
import com.fastasyncworldedit.core.util.MainUtil;
import com.sk89q.jnbt.NBTInputStream;
import com.sk89q.jnbt.NBTOutputStream;
import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.extension.platform.Actor;
import com.sk89q.worldedit.function.operation.ChangeSetExecutor;
import com.sk89q.worldedit.internal.util.LogManagerCompat;
import com.sk89q.worldedit.regions.Region;
import com.sk89q.worldedit.world.World;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Store the change on disk
 * - High disk usage
 * - Moderate CPU usage
 * - Minimal memory usage
 * - Slow
 */
public class DiskStorageHistory extends FaweStreamChangeSet {

    private static final Logger LOGGER = LogManagerCompat.getLogger();
    private static final Map<String, Map<UUID, Integer>> NEXT_INDEX = new ConcurrentHashMap<>();

    private UUID uuid;
    private Path bdFile;
    private Path bioFile;
    private Path nbtfFile;
    private Path nbttFile;
    private Path entfFile;
    private Path enttFile;

    /*
     * Block data
     *
     * [header]
     * {int origin x, int origin z}
     *
     * [contents]...
     * { short rel x, short rel z, unsigned byte y, short combinedFrom, short combinedTo }
     */
    private FaweOutputStream osBD;
    // biome
    private FaweOutputStream osBIO;
    // NBT From
    private NBTOutputStream osNBTF;
    // NBT To
    private NBTOutputStream osNBTT;
    // Entity Create From
    private NBTOutputStream osENTCF;
    // Entity Create To
    private NBTOutputStream osENTCT;

    private int index;

    public DiskStorageHistory(World world, UUID uuid) {
        super(world);
        init(uuid, world.getName());
    }

    private void init(UUID uuid, String worldName) {
        final Path folder = Fawe.platform().getPath()
                .resolve(Settings.settings().paths().history())
                .resolve(worldName)
                .resolve(uuid.toString());

        final int max = NEXT_INDEX.computeIfAbsent(worldName, _worldName -> new ConcurrentHashMap<>())
                .compute(uuid, (_uuid, id) -> (id == null ? MainUtil.getMaxFileId(folder) : id) + 1) - 1;

        init(uuid, max);
    }

    public DiskStorageHistory(World world, UUID uuid, int index) {
        super(world);
        init(uuid, index);
    }

    /**
     * Create a history object whose files are located in the given folder.
     *
     * @param folder the folder containing the history files
     * @param world  the world the edit was made in
     * @param uuid   the uuid of the actor who made the edit
     * @param i      the index of the edit
     * @since 3.0.0
     */
    public DiskStorageHistory(Path folder, World world, UUID uuid, int i) {
        super(world);
        this.uuid = uuid;
        this.index = i;
        initFiles(folder);
    }

    private void initFiles(Path folder) {
        nbtfFile = folder.resolve(index + ".nbtf");
        nbttFile = folder.resolve(index + ".nbtt");
        entfFile = folder.resolve(index + ".entf");
        enttFile = folder.resolve(index + ".entt");
        //Switch file ending due to new (sort-of) format. (Added e for Extended height)
        bdFile = folder.resolve(index + ".bd");
        bioFile = folder.resolve(index + ".bio");
    }

    private void init(UUID uuid, int i) {
        this.uuid = uuid;
        this.index = i;
        Path folder = Fawe.platform().getPath()
                .resolve(Settings.settings().paths().history())
                .resolve(getWorld().getName())
                .resolve(uuid.toString());
        initFiles(folder);
    }

    @Override
    public void delete() {
        deleteFiles();
        if (Settings.settings().history().useDatabase()) {
            RollbackDatabase db = DBHandler.dbHandler().getDatabase(getWorld());
            db.delete(uuid, index);
        }
    }

    public void deleteFiles() {
        for (Path file : List.of(bdFile, nbtfFile, nbttFile, entfFile, enttFile, bioFile)) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                LOGGER.warn("Could not delete history file {}", file, e);
            }
        }
    }

    public void undo(Actor actor, Region[] regions) {
        try {
            close();
        } catch (IOException e) {
            e.printStackTrace();
            return;
        }
        try (EditSession session = toEditSession(actor, regions)) {
            session.setBlocks(this, ChangeSetExecutor.Type.UNDO);
        }
    }

    public void undo(Actor actor) {
        undo(actor, null);
    }

    public void redo(Actor actor, Region[] regions) {
        try {
            close();
        } catch (IOException e) {
            e.printStackTrace();
            return;
        }
        EditSession session = toEditSession(actor, regions);
        session.setBlocks(this, ChangeSetExecutor.Type.REDO);
    }

    public void redo(Actor actor) {
        redo(actor, null);
    }

    public UUID getUUID() {
        return uuid;
    }

    /**
     * @since 3.0.0
     */
    public Path getBDPath() {
        return bdFile;
    }

    /**
     * @since 3.0.0
     */
    public Path getNbtfPath() {
        return nbtfFile;
    }

    /**
     * @since 3.0.0
     */
    public Path getNbttPath() {
        return nbttFile;
    }

    /**
     * @since 3.0.0
     */
    public Path getEntfPath() {
        return entfFile;
    }

    /**
     * @since 3.0.0
     */
    public Path getEnttPath() {
        return enttFile;
    }

    /**
     * @since 3.0.0
     */
    public Path getBioPath() {
        return bioFile;
    }

    /**
     * Get the last modification time of this edit's block history file.
     *
     * @return the time in milliseconds since the epoch, or {@code 0} if the file does not exist or cannot be read
     * @since 3.0.0
     */
    public long getLastModified() {
        try {
            return Files.getLastModifiedTime(bdFile).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    public int getIndex() {
        return index;
    }

    @Override
    public void flush() {
        super.flush();
        synchronized (this) {
            try {
                if (osBD != null) {
                    osBD.flush();
                }
                if (osBIO != null) {
                    osBIO.flush();
                }
                if (osNBTF != null) {
                    osNBTF.flush();
                }
                if (osNBTT != null) {
                    osNBTT.flush();
                }
                if (osENTCF != null) {
                    osENTCF.flush();
                }
                if (osENTCT != null) {
                    osENTCT.flush();
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    @Override
    public void close() throws IOException {
        super.close();
        synchronized (this) {
            try {
                if (osBD != null) {
                    osBD.close();
                    osBD = null;
                }
                if (osBIO != null) {
                    osBIO.close();
                    osBIO = null;
                }
                if (osNBTF != null) {
                    osNBTF.close();
                    osNBTF = null;
                }
                if (osNBTT != null) {
                    osNBTT.close();
                    osNBTT = null;
                }
                if (osENTCF != null) {
                    osENTCF.close();
                    osENTCF = null;
                }
                if (osENTCT != null) {
                    osENTCT.close();
                    osENTCT = null;
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    /**
     * Equivalent of {@link File#length()}: a missing or unreadable file counts as empty.
     */
    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0L;
        }
    }

    @Override
    public int getCompressedSize() {
        return (int) sizeOf(bdFile);
    }

    @Override
    public long getSizeInMemory() {
        return 80;
    }

    @Override
    public long getSizeOnDisk() {
        return sizeOf(bdFile)
                + sizeOf(bioFile)
                + sizeOf(nbtfFile)
                + sizeOf(nbttFile)
                + sizeOf(entfFile)
                + sizeOf(enttFile);
    }

    @Override
    public FaweOutputStream getBlockOS(int x, int y, int z) throws IOException {
        if (osBD != null) {
            return osBD;
        }
        synchronized (this) {
            Files.createDirectories(bdFile.getParent());
            osBD = getCompressedOS(Files.newOutputStream(bdFile));
            writeHeader(osBD, x, y, z);
            return osBD;
        }
    }

    @Override
    public FaweOutputStream getBiomeOS() throws IOException {
        if (osBIO != null) {
            return osBIO;
        }
        synchronized (this) {
            Files.createDirectories(bioFile.getParent());
            osBIO = getCompressedOS(Files.newOutputStream(bioFile));
            return osBIO;
        }
    }

    @Override
    public NBTOutputStream getEntityCreateOS() throws IOException {
        if (osENTCT != null) {
            return osENTCT;
        }
        Files.createDirectories(enttFile.getParent());
        osENTCT = new NBTOutputStream(getCompressedOS(Files.newOutputStream(enttFile)));
        return osENTCT;
    }

    @Override
    public NBTOutputStream getEntityRemoveOS() throws IOException {
        if (osENTCF != null) {
            return osENTCF;
        }
        Files.createDirectories(entfFile.getParent());
        osENTCF = new NBTOutputStream(getCompressedOS(Files.newOutputStream(entfFile)));
        return osENTCF;
    }

    @Override
    public NBTOutputStream getTileCreateOS() throws IOException {
        if (osNBTT != null) {
            return osNBTT;
        }
        Files.createDirectories(nbttFile.getParent());
        osNBTT = new NBTOutputStream(getCompressedOS(Files.newOutputStream(nbttFile)));
        return osNBTT;
    }

    @Override
    public NBTOutputStream getTileRemoveOS() throws IOException {
        if (osNBTF != null) {
            return osNBTF;
        }
        Files.createDirectories(nbtfFile.getParent());
        osNBTF = new NBTOutputStream(getCompressedOS(Files.newOutputStream(nbtfFile)));
        return osNBTF;
    }

    @Override
    public FaweInputStream getBlockIS() throws IOException {
        if (!Files.exists(bdFile)) {
            return null;
        }
        try {
            FaweInputStream is = MainUtil.getCompressedIS(Files.newInputStream(bdFile));
            readHeader(is);
            return is;
        } catch (IOException e) {
            LOGGER.error("Could not load block history file {}", bdFile);
            throw e;
        }
    }

    @Override
    public FaweInputStream getBiomeIS() throws IOException {
        if (!Files.exists(bioFile)) {
            return null;
        }
        try {
            return MainUtil.getCompressedIS(Files.newInputStream(bioFile));
        } catch (IOException e) {
            LOGGER.error("Could not load biome history file {}", bioFile);
            throw e;
        }
    }

    @Override
    public NBTInputStream getEntityCreateIS() throws IOException {
        if (!Files.exists(enttFile)) {
            return null;
        }
        try {
            return new NBTInputStream(MainUtil.getCompressedIS(Files.newInputStream(enttFile)));
        } catch (IOException e) {
            LOGGER.error("Could not load entity create history file {}", enttFile);
            throw e;
        }
    }

    @Override
    public NBTInputStream getEntityRemoveIS() throws IOException {
        if (!Files.exists(entfFile)) {
            return null;
        }
        try {
            return new NBTInputStream(MainUtil.getCompressedIS(Files.newInputStream(entfFile)));
        } catch (IOException e) {
            LOGGER.error("Could not load entity remove history file {}", entfFile);
            throw e;
        }
    }

    @Override
    public NBTInputStream getTileCreateIS() throws IOException {
        if (!Files.exists(nbttFile)) {
            return null;
        }
        try {
            return new NBTInputStream(MainUtil.getCompressedIS(Files.newInputStream(nbttFile)));
        } catch (IOException e) {
            LOGGER.error("Could not load tile create history file {}", nbttFile);
            throw e;
        }
    }

    @Override
    public NBTInputStream getTileRemoveIS() throws IOException {
        if (!Files.exists(nbtfFile)) {
            return null;
        }
        try {
            return new NBTInputStream(MainUtil.getCompressedIS(Files.newInputStream(nbtfFile)));
        } catch (IOException e) {
            LOGGER.error("Could not load tile remove history file {}", nbtfFile);
            throw e;
        }
    }

    @Override
    public SimpleChangeSetSummary summarize(Region region, boolean shallow) {
        if (Files.exists(bdFile)) {
            return super.summarize(region, shallow);
        }
        return null;
    }

    public IntPair readHeader() {
        int ox = getOriginX();
        int oz = getOriginZ();
        if (ox == 0 && oz == 0 && Files.exists(bdFile)) {
            try (var is = Files.newInputStream(bdFile); var gis = MainUtil.getCompressedIS(is)) {
                // skip mode
                gis.skipFully(1);
                // skip version
                gis.skipFully(1);
                // origin
                ox = ((gis.read() << 24) + (gis.read() << 16) + (gis.read() << 8) + gis.read());
                oz = ((gis.read() << 24) + (gis.read() << 16) + (gis.read() << 8) + gis.read());
                setOrigin(ox, oz);
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
        return new IntPair(ox, oz);
    }

    @Override
    public boolean isRecordingChanges() {
        // TODO Auto-generated method stub
        return false;
    }

    @Override
    public void setRecordChanges(boolean recordChanges) {
        // TODO Auto-generated method stub

    }

}
