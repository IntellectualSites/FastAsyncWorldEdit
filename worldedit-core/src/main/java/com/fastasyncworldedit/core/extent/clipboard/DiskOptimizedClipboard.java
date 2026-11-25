package com.fastasyncworldedit.core.extent.clipboard;

import com.fastasyncworldedit.core.Fawe;
import com.fastasyncworldedit.core.configuration.Settings;
import com.fastasyncworldedit.core.internal.exception.FaweClipboardVersionMismatchException;
import com.fastasyncworldedit.core.internal.io.ByteBufferInputStream;
import com.fastasyncworldedit.core.jnbt.streamer.IntValueReader;
import com.fastasyncworldedit.core.math.IntTriple;
import com.fastasyncworldedit.core.nbt.FaweCompoundTag;
import com.fastasyncworldedit.core.util.MainUtil;
import com.fastasyncworldedit.core.util.NbtUtils;
import com.fastasyncworldedit.core.util.ReflectionUtils;
import com.google.common.collect.Collections2;
import com.sk89q.jnbt.CompoundTag;
import com.sk89q.jnbt.DoubleTag;
import com.sk89q.jnbt.ListTag;
import com.sk89q.jnbt.NBTInputStream;
import com.sk89q.jnbt.NBTOutputStream;
import com.sk89q.jnbt.Tag;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.entity.BaseEntity;
import com.sk89q.worldedit.extent.clipboard.BlockArrayClipboard;
import com.sk89q.worldedit.internal.util.LogManagerCompat;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.Region;
import com.sk89q.worldedit.world.biome.BiomeType;
import com.sk89q.worldedit.world.biome.BiomeTypes;
import com.sk89q.worldedit.world.block.BaseBlock;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.block.BlockStateHolder;
import com.sk89q.worldedit.world.block.BlockTypes;
import com.sk89q.worldedit.world.block.BlockTypesCache;
import org.apache.logging.log4j.Logger;
import org.enginehub.linbus.tree.LinCompoundTag;
import org.enginehub.linbus.tree.LinTagType;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A clipboard with disk backed storage. (lower memory + loads on crash)
 * - Uses an auto closable FileChannel for getting / setting id / data
 * - I don't know how to reduce nbt / entities to O(2) complexity, so it is stored in memory.
 */
public class DiskOptimizedClipboard extends LinearClipboard {

    public static final int VERSION = 2;
    private static final Logger LOGGER = LogManagerCompat.getLogger();
    private static final int HEADER_SIZE = 27; // Current header size
    private static final int VERSION_1_HEADER_SIZE = 22; // Header size of "version 1"
    private static final int VERSION_2_HEADER_SIZE = 27; // Header size of "version 2" i.e. when NBT/entities could be saved
    private static final Map<String, LockHolder> LOCK_HOLDER_CACHE = new ConcurrentHashMap<>();

    private final HashMap<IntTriple, FaweCompoundTag> nbtMap;
    private final int headerSize;
    private final Path path;

    private MappedByteBuffer byteBuffer = null;

    private FileChannel fileChannel = null;
    private boolean hasBiomes = false;
    private boolean canHaveBiomes = true;
    private int nbtBytesRemaining;

    /**
     * Creates a new DiskOptimizedClipboard for the given region. Creates or overwrites a file using the given UUID as a name.
     */
    public DiskOptimizedClipboard(Region region, UUID uuid) {
        this(
                region.getDimensions(),
                (Fawe.instance() != null ? Fawe.platform().getPath() : Path.of("."))
                        .resolve(Settings.settings().paths().clipboard())
                        .resolve(uuid + ".bd")
        );
        setOffset(region.getMinimumPoint());
        setOrigin(region.getMinimumPoint());
    }

    /**
     * Creates a new DiskOptimizedClipboard with the given dimensions. Creates a new file with a random UUID name.
     *
     * @deprecated Use {@link DiskOptimizedClipboard#DiskOptimizedClipboard(Region, UUID)} or
     *         {@link DiskOptimizedClipboard#DiskOptimizedClipboard(BlockVector3, Path)} to avoid creating a large number of
     *         clipboard
     *         files that won't be cleaned until `clipboard.delete-after-days` and a server restart.
     */
    @Deprecated(forRemoval = true, since = "2.3.0")
    public DiskOptimizedClipboard(BlockVector3 dimensions) {
        this(
                dimensions,
                (Fawe.platform() != null ? Fawe.platform().getPath() : Path.of("."))
                        .resolve(Settings.settings().paths().clipboard())
                        .resolve(UUID.randomUUID() + ".bd")
        );
    }

    public DiskOptimizedClipboard(BlockVector3 dimensions, Path path) {
        super(dimensions, BlockVector3.ZERO);
        headerSize = HEADER_SIZE;
        if (headerSize + ((long) getVolume() << 1) >= Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "Dimensions too large for this clipboard format. Use //lazycopy for large selections.");
        } else if (headerSize + ((long) getVolume() << 1) + (long) ((getHeight() >> 2) + 1) * ((getLength() >> 2) + 1) * ((getWidth() >> 2) + 1) >= Integer.MAX_VALUE) {
            LOGGER.error("Dimensions are too large for biomes to be stored in a DiskOptimizedClipboard");
            canHaveBiomes = false;
        }
        nbtMap = new HashMap<>();
        try {
            this.path = path;
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            if (Files.notExists(path)) {
                Files.createFile(path);
            }
            this.fileChannel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE);
            long fileLength = (long) (getVolume() << 1) + (long) headerSize;
            fileChannel.truncate(0);
            resize(fileChannel, fileLength);
            this.nbtBytesRemaining = Integer.MAX_VALUE - (int) fileLength;
            init();
            // write getLength() etc
            byteBuffer.putChar(2, (char) (VERSION));
            byteBuffer.putChar(4, (char) getWidth());
            byteBuffer.putChar(6, (char) getHeight());
            byteBuffer.putChar(8, (char) getLength());
        } catch (IOException e) {
            close();
            throw new RuntimeException(e);
        } catch (Throwable t) {
            close();
            throw t;
        }
    }

    /**
     * Load an existing file as a DiskOptimizedClipboard. The file MUST exist and MUST be created as a DiskOptimizedClipboard
     * with data written to it.
     * @deprecated Will be made private, use {@link DiskOptimizedClipboard#loadFromFile(Path)}
     */
    @Deprecated(forRemoval = true, since = "2.6.2")
    public DiskOptimizedClipboard(Path path) {
        this(path, VERSION);;
    }

    /**
     * Load an existing file as a DiskOptimizedClipboard. The file MUST exist and MUST be created as a DiskOptimizedClipboard
     * with data written to it.
     *
     * @param path            Path to read from
     * @param versionOverride An override version to allow loading of older clipboards if required
     * @deprecated Will be made private, use {@link DiskOptimizedClipboard#loadFromFile(Path)}
     */
    @Deprecated(forRemoval = true, since = "2.6.2")
    public DiskOptimizedClipboard(Path path, int versionOverride) {
        super(readSize(path, versionOverride), BlockVector3.ZERO);
        headerSize = getHeaderSizeOverrideFromVersion(versionOverride);
        nbtMap = new HashMap<>();
        try {
            this.path = path;
            this.fileChannel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE);
            long size = fileChannel.size();
            this.nbtBytesRemaining = Integer.MAX_VALUE - (int) size;
            init();

            int biomeLength = ((getHeight() >> 2) + 1) * ((getLength() >> 2) + 1) * ((getWidth() >> 2) + 1);
            canHaveBiomes = (long) headerSize + biomeLength < Integer.MAX_VALUE;

            if (headerSize >= VERSION_2_HEADER_SIZE) {
                readBiomeStatusFromHeader();
                int nbtCount = readNBTSavedCountFromHeader();
                int entitiesCount = readEntitiesSavedCountFromHeader();
                if (Settings.settings().clipboard().saveClipboardNbtToDisk() && (nbtCount + entitiesCount > 0)) {
                    loadNBTFromFileFooter(nbtCount, entitiesCount, biomeLength);
                }
            } else if (canHaveBiomes && size - headerSize == ((long) getVolume() << 1) + biomeLength) {
                hasBiomes = true;
            }
            getAndSetOffsetAndOrigin();
        } catch (IOException e) {
            close();
            throw new RuntimeException(e);
        } catch (Throwable t) {
            close();
            throw t;
        }
    }

    public static DiskOptimizedClipboard loadFromFile(final Path path) {
        try {
            return new DiskOptimizedClipboard(path);
        } catch (FaweClipboardVersionMismatchException e) { // Attempt to recover
            int version = e.getClipboardVersion();
            return new DiskOptimizedClipboard(path, version);
        }
    }

    private static BlockVector3 readSize(Path path, int expectedVersion) {
        try (DataInputStream is = new DataInputStream(Files.newInputStream(path))) {
            is.skipBytes(2);
            int version = is.readChar();
            if (version != expectedVersion) {
                throw new FaweClipboardVersionMismatchException(expectedVersion, version);
            }
            return BlockVector3.at(is.readChar(), is.readChar(), is.readChar());
        } catch (IOException e) {
            e.printStackTrace();
            throw new RuntimeException(e);
        }
    }

    private void loadNBTFromFileFooter(int nbtCount, int entitiesCount, long biomeLength) throws IOException {
        int biomeBlocksLength = headerSize + (getVolume() << 1) + (hasBiomes ? (int) biomeLength : 0);
        MappedByteBuffer tmp = fileChannel.map(FileChannel.MapMode.READ_ONLY, biomeBlocksLength, fileChannel.size());
        try (NBTInputStream nbtIS = new NBTInputStream(MainUtil.getCompressedIS(new ByteBufferInputStream(tmp)))) {
            Iterator<CompoundTag> iter = nbtIS.toIterator();
            while (nbtCount > 0 && iter.hasNext()) { // TileEntities are stored "before" entities
                LinCompoundTag tag = iter.next().toLinTag();
                int x = tag.getTag("x", LinTagType.intTag()).valueAsInt();
                int y = tag.getTag("y", LinTagType.intTag()).valueAsInt();
                int z = tag.getTag("z", LinTagType.intTag()).valueAsInt();
                IntTriple pos = new IntTriple(x, y, z);
                nbtMap.put(pos, FaweCompoundTag.of(tag));
                nbtCount--;
            }
            while (entitiesCount > 0 && iter.hasNext()) {
                CompoundTag tag = iter.next();
                Tag posTag = tag.getValue().get("Pos");
                if (posTag == null) {
                    LOGGER.warn("Missing pos tag: {}", tag);
                    return;
                }
                List<DoubleTag> pos = (List<DoubleTag>) posTag.getValue();
                double x = pos.get(0).getValue();
                double y = pos.get(1).getValue();
                double z = pos.get(2).getValue();
                BaseEntity entity = new BaseEntity(tag);
                BlockArrayClipboard.ClipboardEntity clipboardEntity = new BlockArrayClipboard.ClipboardEntity(
                        this,
                        x,
                        y,
                        z,
                        0f,
                        0f,
                        entity
                );
                this.entities.add(clipboardEntity);
                entitiesCount--;
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private int getHeaderSizeOverrideFromVersion(int versionOverride) {
        return switch (versionOverride) {
            case 1 -> VERSION_1_HEADER_SIZE;
            case 2 -> VERSION_2_HEADER_SIZE;
            default -> HEADER_SIZE;
        };
    }

    @Override
    public URI getURI() {
        return path.toUri();
    }

    public Path getPath() {
        return path;
    }

    /**
     * Sets the file length the same way {@link java.io.RandomAccessFile#setLength(long)} did: truncates when shrinking, and
     * extends with zero bytes when growing.
     */
    private static void resize(FileChannel channel, long length) throws IOException {
        long current = channel.size();
        if (length < current) {
            channel.truncate(length);
        } else if (length > current) {
            channel.write(ByteBuffer.wrap(new byte[1]), length - 1);
        }
    }

    /**
     * Ensures the file is writable after the clipboard is closed, as {@code File#setWritable(true)} did.
     */
    private static void makeWritable(Path path) throws IOException {
        if (Files.isWritable(path)) {
            return;
        }
        PosixFileAttributeView posix = Files.getFileAttributeView(path, PosixFileAttributeView.class);
        if (posix != null) {
            Set<PosixFilePermission> permissions = EnumSet.copyOf(Files.getPosixFilePermissions(path));
            permissions.add(PosixFilePermission.OWNER_WRITE);
            Files.setPosixFilePermissions(path, permissions);
        } else {
            Files.setAttribute(path, "dos:readonly", false);
        }
    }

    private void init() throws IOException {
        if (this.byteBuffer == null) {
            String fileName = path.getFileName().toString();
            if (Settings.settings().clipboard().lockClipboardFile()) {
                try {
                    FileLock lock = this.fileChannel.lock();
                    LOCK_HOLDER_CACHE.put(fileName, new LockHolder(lock));
                } catch (OverlappingFileLockException e) {
                    LockHolder existing = LOCK_HOLDER_CACHE.get(fileName);
                    if (existing != null) {
                        long ms = System.currentTimeMillis() - existing.lockHeldSince;
                        LOGGER.error(
                                "Cannot lock clipboard file {} acquired by thread {}, {}ms ago",
                                path.getFileName(),
                                existing.thread,
                                ms
                        );
                    }
                    // Rethrow to prevent clipboard access
                    throw e;
                }
            }
            this.byteBuffer = fileChannel.map(FileChannel.MapMode.READ_WRITE, 0, fileChannel.size());
        }
    }

    private boolean initBiome() {
        if (!canHaveBiomes) {
            return false;
        }
        if (!hasBiomes) {
            try {
                hasBiomes = true;
                close();
                this.fileChannel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE);
                // Since biomes represent a 4x4x4 cube, we store fewer biome bytes that volume at 1 byte per biome
                // +1 to each to allow for cubes that lie across the region boundary
                long length =
                        headerSize + ((long) getVolume() << 1) + (long) ((getHeight() >> 2) + 1) * ((getLength() >> 2) + 1) * ((getWidth() >> 2) + 1);
                resize(fileChannel, length);
                this.nbtBytesRemaining = Integer.MAX_VALUE - (int) length;
                init();
            } catch (IOException e) {
                e.printStackTrace();
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean hasBiomes() {
        return hasBiomes;
    }

    @Override
    public boolean setBiome(BlockVector3 position, BiomeType biome) {
        return setBiome(position.x(), position.y(), position.z(), biome);
    }

    @Override
    public boolean setBiome(int x, int y, int z, BiomeType biome) {
        setBiome(getBiomeIndex(x, y, z), biome);
        return true;
    }

    @Override
    public void setBiome(int index, BiomeType biome) {
        if (initBiome()) {
            try {
                byteBuffer.put(headerSize + (getVolume() << 1) + index, (byte) biome.getInternalId());
            } catch (IndexOutOfBoundsException e) {
                LOGGER.info((long) (getHeight() >> 2) * (getLength() >> 2) * (getWidth() >> 2));
                LOGGER.info(index);
                e.printStackTrace();
            }
        }
    }

    @Override
    public BiomeType getBiome(int index) {
        if (!hasBiomes()) {
            return null;
        }
        int biomeId = byteBuffer.get(headerSize + (getVolume() << 1) + index) & 0xFF;
        return BiomeTypes.get(biomeId);
    }

    @Override
    public void streamBiomes(IntValueReader task) {
        if (!hasBiomes()) {
            return;
        }
        int mbbIndex = headerSize + (getVolume() << 1);
        try {
            for (int y = 0; y < getHeight(); y++) {
                for (int z = 0; z < getLength(); z++) {
                    for (int x = 0; x < getWidth(); x++) {
                        int biome = byteBuffer.get(mbbIndex + getBiomeIndex(x, y, z)) & 0xFF;
                        task.applyInt(getIndex(x, y, z), biome);
                    }
                }
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public BiomeType getBiomeType(int x, int y, int z) {
        return getBiome(getBiomeIndex(x, y, z));
    }

    @Override
    public BiomeType getBiome(BlockVector3 position) {
        return getBiome(getBiomeIndex(position.x(), position.y(), position.z()));
    }

    public BlockArrayClipboard toClipboard() {
        try {
            Region region = getRegion();
            region.shift(offset);
            BlockArrayClipboard clipboard = new BlockArrayClipboard(region, this);
            clipboard.setOrigin(getOrigin().add(offset));
            return clipboard;
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return null;
    }

    @Override
    public void setOrigin(BlockVector3 origin) {
        super.setOrigin(origin);
        origin = origin.subtract(offset);
        try {
            byteBuffer.putShort(10, (short) origin.x());
            byteBuffer.putShort(12, (short) origin.y());
            byteBuffer.putShort(14, (short) origin.z());
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    @Override
    protected void setOffset(BlockVector3 offset) {
        super.setOffset(offset);
        try {
            byteBuffer.putShort(16, (short) offset.x());
            byteBuffer.putShort(18, (short) offset.y());
            byteBuffer.putShort(20, (short) offset.z());
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private void getAndSetOffsetAndOrigin() {
        int x = byteBuffer.getShort(16);
        int y = byteBuffer.getShort(18);
        int z = byteBuffer.getShort(20);
        super.setOffset(BlockVector3.at(x, y, z));
        int ox = byteBuffer.getShort(10);
        int oy = byteBuffer.getShort(12);
        int oz = byteBuffer.getShort(14);
        super.setOrigin(BlockVector3.at(ox, oy, oz));
    }

    @Override
    public void flush() {
        byteBuffer.force();
    }

    private void closeDirectBuffer(ByteBuffer cb) {
        if (cb == null || !cb.isDirect()) {
            return;
        }
        ReflectionUtils.getUnsafe().invokeCleaner(cb);
    }

    private void writeBiomeStatusToHeader() {
        byteBuffer.put(22, (byte) (hasBiomes ? 1 : 0));
    }

    private void writeNBTSavedCountToHeader(int count) {
        byteBuffer.putChar(23, (char) count);
    }

    private void writeEntitiesSavedCountToHeader(int count) {
        byteBuffer.putChar(25, (char) count);
    }

    private boolean readBiomeStatusFromHeader() {
        return this.hasBiomes = byteBuffer.get(22) == 1;
    }

    private int readNBTSavedCountFromHeader() {
        return byteBuffer.getChar(23);
    }

    private int readEntitiesSavedCountFromHeader() {
        return byteBuffer.getChar(25);
    }

    @Override
    @SuppressWarnings("ResultOfMethodCallIgnored")
    public void close() {
        try {
            if (byteBuffer != null) {
                if (headerSize >= VERSION_2_HEADER_SIZE) {
                    if (Settings.settings().clipboard().saveClipboardNbtToDisk()) {
                        try {
                            writeNBTToDisk();
                        } catch (Exception e) {
                            LOGGER.error("Unable to save NBT data to disk.", e);
                        }
                    }
                    writeBiomeStatusToHeader();
                }
                byteBuffer.force();
                fileChannel.close();
                makeWritable(path);
                MappedByteBuffer tmpBuffer = byteBuffer;
                byteBuffer = null;
                closeDirectBuffer(tmpBuffer);
                fileChannel = null;
            } else if (fileChannel != null) {
                fileChannel.close();
                fileChannel = null;
            }
        } catch (IOException e) {
            e.printStackTrace();
            if (fileChannel != null) {
                try {
                    fileChannel.close();
                    fileChannel = null;
                } catch (IOException ex) {
                    LOGGER.error("Could not close file channel on clipboard {}. If this belongs to a player, the server may " +
                            "need to be restarted for clipboard use to work.", getPath().getFileName(), ex);
                }
            }
        }
    }

    private void writeNBTToDisk() throws IOException {
        if (!nbtMap.isEmpty() || !entities.isEmpty()) {
            byte[] output = null;
            boolean entitiesFit = false;
            // Closing a BAOS does nothing
            ByteArrayOutputStream baOS = new ByteArrayOutputStream();
            try (NBTOutputStream nbtOS = new NBTOutputStream(MainUtil.getCompressedOS(
                    baOS,
                    Settings.settings().clipboard().compressionLevel()
            ))) {
                if (!nbtMap.isEmpty()) {
                    try {
                        for (FaweCompoundTag tag : nbtMap.values()) {
                            nbtOS.writeTag(new CompoundTag(tag.linTag()));
                        }
                    } catch (IOException e) {
                        e.printStackTrace();
                    }
                    nbtOS.flush();
                    if (baOS.size() > nbtBytesRemaining) {
                        LOGGER.warn(
                                "Clipboard file {} does not have enough remaining space to store NBT data on disk.",
                                path.getFileName()
                        );
                        writeNBTSavedCountToHeader(0);
                        writeEntitiesSavedCountToHeader(0);
                        return;
                    } else {
                        writeNBTSavedCountToHeader(nbtMap.size());
                        nbtBytesRemaining -= baOS.size();
                    }
                    output = baOS.toByteArray(); //Keep this in case entities are unable to fit.
                }

                if (!entities.isEmpty()) {
                    try {
                        for (BlockArrayClipboard.ClipboardEntity entity : entities) {
                            if (entity.getState() != null && entity.getState().getNbtData() != null) {
                                CompoundTag data = entity.getState().getNbtData();
                                HashMap<String, Tag<?, ?>> value = new HashMap<>(data.getValue());
                                List<DoubleTag> pos = new ArrayList<>(3);
                                pos.add(new DoubleTag(entity.getLocation().x()));
                                pos.add(new DoubleTag(entity.getLocation().y()));
                                pos.add(new DoubleTag(entity.getLocation().z()));
                                value.put("Pos", new ListTag(DoubleTag.class, pos));
                                nbtOS.writeTag(new CompoundTag(value));
                            }
                        }
                    } catch (IOException e) {
                        e.printStackTrace();
                    }
                    nbtOS.flush();
                    if (baOS.size() > nbtBytesRemaining) {
                        LOGGER.warn(
                                "Clipboard file {} does not have enough remaining space to store entity data on disk.",
                                path.getFileName()
                        );
                        writeEntitiesSavedCountToHeader(0);
                    } else {
                        entitiesFit = true;
                        writeEntitiesSavedCountToHeader(entities.size());
                    }
                }
            }

            if (entitiesFit) {
                output = baOS.toByteArray();
            }

            if (output == null) {
                return;
            }

            long currentLength = fileChannel.size();
            resize(fileChannel, currentLength + baOS.size());
            MappedByteBuffer tempBuffer = fileChannel.map(
                    FileChannel.MapMode.READ_WRITE,
                    currentLength,
                    baOS.size()
            );
            tempBuffer.put(output);
            tempBuffer.force();
            closeDirectBuffer(tempBuffer);
        } else {
            writeNBTSavedCountToHeader(0);
            writeEntitiesSavedCountToHeader(0);
        }
    }

    @Override
    public Collection<CompoundTag> getTileEntities() {
        return Collections2.transform(nbtMap.values(), fct -> new CompoundTag(fct.linTag()));
    }

    public int getIndex(int x, int y, int z) {
        return x + y * getArea() + z * getWidth();
    }

    public int getBiomeIndex(int x, int y, int z) {
        return (x >> 2) + (y >> 2) * (getWidth() >> 2) * (getLength() >> 2) + (z >> 2) * (getWidth() >> 2);
    }

    @Override
    public BaseBlock getFullBlock(int x, int y, int z) {
        return toBaseBlock(getBlock(x, y, z), x, y, z);
    }

    private BaseBlock toBaseBlock(BlockState state, int i) {
        if (state.getMaterial().hasContainer() && !nbtMap.isEmpty()) {
            FaweCompoundTag nbt;
            if (nbtMap.size() < 4) {
                nbt = null;
                for (Map.Entry<IntTriple, FaweCompoundTag> entry : nbtMap.entrySet()) {
                    IntTriple key = entry.getKey();
                    int index = getIndex(key.x(), key.y(), key.z());
                    if (index == i) {
                        nbt = entry.getValue();
                        break;
                    }
                }
            } else {
                int y = i / getArea();
                int newI = i - y * getArea();
                int z = newI / getWidth();
                int x = newI - z * getWidth();
                nbt = nbtMap.get(new IntTriple(x, y, z));
            }
            return state.toBaseBlock(nbt == null ? null : nbt.linTag());
        }
        return state.toBaseBlock();
    }

    private BaseBlock toBaseBlock(BlockState state, int x, int y, int z) {
        if (state.getMaterial().hasContainer() && !nbtMap.isEmpty()) {
            FaweCompoundTag nbt = nbtMap.get(new IntTriple(x, y, z));
            return state.toBaseBlock(nbt == null ? null : nbt.linTag());
        }
        return state.toBaseBlock();
    }

    @Override
    public BaseBlock getFullBlock(int i) {
        return toBaseBlock(getBlock(i), i);
    }

    @Override
    public BlockState getBlock(int index) {
        try {
            int diskIndex = headerSize + (index << 1);
            char ordinal = byteBuffer.getChar(diskIndex);
            return BlockState.getFromOrdinal(ordinal);
        } catch (IndexOutOfBoundsException ignored) {
        }
        return BlockTypes.AIR.getDefaultState();
    }

    @Override
    public BlockState getBlock(int x, int y, int z) {
        return getBlock(getIndex(x, y, z));
    }

    @Override
    public boolean tile(final int x, final int y, final int z, final FaweCompoundTag tile) throws WorldEditException {
        nbtMap.put(new IntTriple(x, y, z), NbtUtils.withPosition(tile, x, y, z));
        return true;
    }

    @Override
    public <B extends BlockStateHolder<B>> boolean setBlock(int x, int y, int z, B block) {
        try {
            int index = headerSize + (getIndex(x, y, z) << 1);
            char ordinal = block.getOrdinalChar();
            if (ordinal == BlockTypesCache.ReservedIDs.__RESERVED__) {
                ordinal = BlockTypesCache.ReservedIDs.AIR;
            }
            byteBuffer.putChar(index, ordinal);
            boolean hasNbt = block instanceof BaseBlock && block.hasNbtData();
            if (hasNbt) {
                setTile(x, y, z, block.getNbtData());
            }
            return true;
        } catch (Exception e) {
            e.printStackTrace();
        }
        return false;
    }

    @Override
    public <B extends BlockStateHolder<B>> boolean setBlock(int i, B block) {
        try {
            char ordinal = block.getOrdinalChar();
            int index = headerSize + (i << 1);
            byteBuffer.putChar(index, ordinal);
            boolean hasNbt = block instanceof BaseBlock && block.hasNbtData();
            if (hasNbt) {
                int y = i / getArea();
                int newI = i - y * getArea();
                int z = newI / getWidth();
                int x = newI - z * getWidth();
                setTile(x, y, z, block.getNbtData());
            }
            return true;
        } catch (Exception e) {
            e.printStackTrace();
        }
        return false;
    }

    private static class LockHolder {

        final FileLock lock;
        final long lockHeldSince;
        final String thread;

        LockHolder(FileLock lock) {
            this.lock = lock;
            lockHeldSince = System.currentTimeMillis();
            this.thread = Thread.currentThread().getName();
        }
    }


}
