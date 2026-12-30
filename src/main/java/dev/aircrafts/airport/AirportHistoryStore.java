package dev.aircrafts.airport;

import org.bukkit.Bukkit;
import org.bukkit.block.data.BlockData;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Disk-backed GZIP-compressed palette-indexed Undo & Redo journal for massive 4km 3-runway airport builds.
 * Streams every modified block {@code (x, y, z, beforePaletteId, afterPaletteId)} directly to compressed disk
 * so even multi-million-block builds + mountain clearings use minimal heap RAM while supporting 100% lossless
 * Undo (restores original terrain/buildings) and Redo (re-applies the airport).
 */
public final class AirportHistoryStore {

    private static final int MAGIC = 0x41495250; // "AIRP"
    private static final int FORMAT_VERSION = 1;

    public record HistoryEntry(
            String airportName,
            String worldName,
            Path journalFile,
            List<AirportLayout.AirportRunwaySpec> runways,
            long blockCount,
            List<String> paletteStrings
    ) {}

    public record BlockChange(int x, int y, int z, int beforeId, int afterId) {}

    /**
     * Streaming writer that records {@code (x, y, z, beforeDataString, afterDataString)} into a GZIP binary file.
     */
    public static final class JournalWriter implements AutoCloseable {
        private final Path file;
        private final DataOutputStream out;
        private final List<String> palette = new ArrayList<>();
        private final Map<String, Integer> paletteIndex = new HashMap<>();
        private long count = 0L;
        private boolean closed = false;

        public JournalWriter(Path file) throws IOException {
            this.file = file;
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            this.out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(file)), 65536));
            this.out.writeInt(MAGIC);
            this.out.writeInt(FORMAT_VERSION);
        }

        public void recordStrings(int x, int y, int z, String beforeData, String afterData) throws IOException {
            if (beforeData == null || afterData == null || beforeData.equals(afterData)) {
                return;
            }
            int beforeId = intern(beforeData);
            int afterId = intern(afterData);
            out.writeInt(x);
            out.writeShort(y);
            out.writeInt(z);
            out.writeInt(beforeId);
            out.writeInt(afterId);
            count++;
        }

        public void record(int x, int y, int z, BlockData before, BlockData after) throws IOException {
            if (before == null || after == null) return;
            recordStrings(x, y, z, before.getAsString(), after.getAsString());
        }

        private int intern(String dataString) {
            Integer existing = paletteIndex.get(dataString);
            if (existing != null) return existing;
            int id = palette.size();
            palette.add(dataString);
            paletteIndex.put(dataString, id);
            return id;
        }

        public long getCount() { return count; }
        public List<String> getPaletteSnapshot() { return List.copyOf(palette); }
        public Path getFile() { return file; }

        @Override
        public void close() throws IOException {
            if (!closed) {
                closed = true;
                out.flush();
                out.close();
            }
        }
    }

    /**
     * Streaming reader for Undo/Redo playback without loading the entire airport into RAM.
     */
    public static final class JournalReader implements AutoCloseable {
        private final DataInputStream in;
        private boolean eof = false;

        public JournalReader(Path file) throws IOException {
            this.in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(file)), 65536));
            int magic = in.readInt();
            int ver = in.readInt();
            if (magic != MAGIC || ver != FORMAT_VERSION) {
                throw new IOException("Invalid airport journal format (magic=" + magic + ", ver=" + ver + ")");
            }
        }

        public BlockChange next() throws IOException {
            if (eof) return null;
            try {
                int x = in.readInt();
                int y = in.readShort();
                int z = in.readInt();
                int beforeId = in.readInt();
                int afterId = in.readInt();
                return new BlockChange(x, y, z, beforeId, afterId);
            } catch (EOFException ex) {
                eof = true;
                return null;
            }
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    public static BlockData[] compilePalette(List<String> paletteStrings) {
        BlockData[] compiled = new BlockData[paletteStrings.size()];
        for (int i = 0; i < paletteStrings.size(); i++) {
            compiled[i] = Bukkit.createBlockData(paletteStrings.get(i));
        }
        return compiled;
    }

    public static void deleteQuietly(Path file) {
        if (file == null) return;
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
        }
    }
}
