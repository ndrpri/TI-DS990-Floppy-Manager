import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.util.Comparator.comparingInt;

final class Tx5Volume extends Volume {
    private static final int SIZE = FloppyImage.FD1000;
    private static final int DESCRIPTOR = 134;
    private static final int BITMAP_BYTES = 254;
    private static final int PRIMARY = 22;
    private static final int SECONDARIES = 70;
    private static final int MAX_EXTENTS = 17;
    private final Map<Directory, List<Entry>> catalog = new LinkedHashMap<>();
    private final Set<Integer> visited = new HashSet<>();
    private final BitSet reserved = new BitSet();
    private final int units;
    private final int bitmapStart;
    private final int bitmapSectors;

    Tx5Volume(FloppyImage image, byte[] disk) throws IOException {
        super(image, disk);
        units = FloppyImage.u16(disk, 8);
        bitmapStart = disk[10] & 255;
        bitmapSectors = disk[11] & 255;
        int root = FloppyImage.u16(disk, 64);
        FloppyImage.require(units > 0 && units <= disk.length / SIZE && bitmapStart > 0
                        && bitmapSectors > 0 && bitmapStart + bitmapSectors <= units
                        && units <= bitmapSectors * BITMAP_BYTES * 8 && root > 0 && root < units
                        && FloppyImage.u16(disk, 12) == SIZE && FloppyImage.u16(disk, 66) == DESCRIPTOR
                        && FloppyImage.u16(disk, 68) == 1,
                "Non è stato riconosciuto un volume TX5 FD1000 con un settore per unità di allocazione.");
        reserved.set(0, bitmapStart + bitmapSectors);
        readDirectory(root, "", 0);
        FloppyImage.require(!catalog.isEmpty(), "Catalogo TX5 mancante.");
    }

    private int address(int unit) {
        return unit * SIZE;
    }

    private int word(int unit, int offset) {
        return FloppyImage.u16(disk, address(unit) + offset);
    }

    private void readDirectory(int sector, String parent, int depth) throws IOException {
        FloppyImage.require(depth <= 64 && sector > 0 && sector < units && visited.add(sector),
                "Riferimento circolare o non valido nel catalogo TX5.");
        int slots = word(sector, 0);
        FloppyImage.require(slots > 0 && sector + slots < units, "Dimensione catalogo TX5 non valida.");
        reserved.set(sector, sector + slots + 1);
        String directoryName = parent.isEmpty() ? "VCATALOG" : parent;
        var directory = new Directory(directoryName, sector);
        List<Entry> items = new ArrayList<>();
        catalog.put(directory, items);
        List<Entry> subdirectories = new ArrayList<>();
        for (int slot = 1; slot <= slots; slot++) {
            int position = sector + slot;
            byte[] fdr = descriptor(position);
            if (emptyDescriptor(fdr, 0)) continue;
            String name = label(fdr, 4, 8);
            int length = FloppyImage.u16(fdr, 20);
            FloppyImage.require(!name.isBlank() && length > 0 && length <= SIZE, "Voce del catalogo TX5 non valida.");
            String type = type(fdr);
            Entry entry = new Entry(directoryName, name, type, recordCount(fdr), length, position);
            for (Extent extent : extents(fdr, units)) reserved.set(extent.start(), extent.start() + extent.count());
            if ("D".equals(type)) {
                if (FloppyImage.u16(fdr, 24) != sector) subdirectories.add(entry);
            } else {
                items.add(entry);
            }
        }
        items.sort(Comparator.comparing(Entry::name));
        for (Entry entry : subdirectories) {
            String path = parent.isEmpty() ? entry.name() : parent + "." + entry.name();
            readDirectory(word(entry.position(), 24), path, depth + 1);
        }
    }

    private static boolean emptyDescriptor(byte[] data, int start) {
        return blank(data, start + 4, 8, 0) || blank(data, start + 4, 8, ' ');
    }

    private byte[] descriptor(int sector) {
        return Arrays.copyOfRange(disk, address(sector), address(sector) + DESCRIPTOR);
    }

    private static String type(byte[] fdr) {
        int flags = FloppyImage.u16(fdr, 16);
        return switch (flags >>> 14) {
            case 1 -> "D";
            case 2 -> "P";
            case 0 -> switch ((flags >>> 9) & 3) {
                case 1 -> "S";
                case 2 -> "R";
                default -> "?";
            };
            default -> "?";
        };
    }

    private static long recordCount(byte[] fdr) {
        long end = FloppyImage.u32(fdr, 32);
        return "S".equals(type(fdr)) ? Math.max(0, end - 1) : end;
    }

    private static List<Extent> extents(byte[] fdr, int units) throws IOException {
        List<Extent> result = new ArrayList<>();
        BitSet seen = new BitSet();
        extent(fdr, PRIMARY, units, result, seen);
        for (int offset = SECONDARIES; offset < DESCRIPTOR; offset += 4) {
            extent(fdr, offset, units, result, seen);
        }
        return result;
    }

    private static void extent(byte[] fdr, int offset, int units, List<Extent> result, BitSet seen) throws IOException {
        int count = FloppyImage.u16(fdr, offset);
        int start = FloppyImage.u16(fdr, offset + 2);
        if (count == 0) return;
        int existing = seen.nextSetBit(start);
        FloppyImage.require(start > 0 && start + count <= units && (existing < 0 || existing >= start + count),
                "Extent TX5 non valido o sovrapposto.");
        seen.set(start, start + count);
        result.add(new Extent(start, count));
    }

    @Override String name() { return label(disk, 0, 8); }
    @Override List<Directory> directories() { return List.copyOf(catalog.keySet()); }
    @Override List<Entry> entries(Directory directory) { return catalog.getOrDefault(directory, List.of()); }

    private int bitmapAddress(int unit) {
        int index = unit / 8;
        return address(bitmapStart + index / BITMAP_BYTES) + 2 + index % BITMAP_BYTES;
    }

    private boolean allocated(int unit) {
        return (disk[bitmapAddress(unit)] & (128 >>> (unit % 8))) != 0;
    }

    private BitSet unavailable() {
        BitSet result = (BitSet) reserved.clone();
        for (int unit = 0; unit < units; unit++) {
            if (allocated(unit)) result.set(unit);
        }
        return result;
    }

    @Override int freeUnits() { return units - unavailable().cardinality(); }

    @Override NativeFile extract(Entry entry) throws IOException {
        byte[] fdr = descriptor(entry.position());
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        for (Extent extent : extents(fdr, units)) {
            data.write(disk, address(extent.start()), extent.count() * SIZE);
        }
        return new NativeFile(entry.name(), SIZE, fdr, data.toByteArray());
    }

    @Override byte[] extractData(Entry entry) throws IOException {
        NativeFile file = extract(entry);
        byte[] data = file.data();
        byte[] fdr = file.descriptor();
        int length = entry.recordSize();
        long bytes = entry.records() * length;
        FloppyImage.require(bytes <= data.length, "Record logici oltre i dati allocati.");
        var output = new ByteArrayOutputStream((int) bytes);
        if ("S".equals(entry.type())) {
            for (int sector = 0; sector < data.length && output.size() < bytes; sector += SIZE) {
                for (int pos = 2; pos + 4 <= SIZE && output.size() < bytes;) {
                    int count = FloppyImage.u16(data, sector + pos);
                    if (count == 0 || pos + count + 4 > SIZE
                            || FloppyImage.u16(data, sector + pos + count + 2) != count) break;
                    output.write(data, sector + pos + 2, Math.min(count, (int) bytes - output.size()));
                    pos += count + 4;
                }
            }
        } else {
            FloppyImage.require(!"?".equals(entry.type()), "Usa l’archivio DS990 per estrarre un tipo di file sconosciuto.");
            int perUnit = (FloppyImage.u16(fdr, 16) & 0x20) != 0 ? 1 : SIZE / length;
            FloppyImage.require(entry.records() <= (long) perUnit * (data.length / SIZE),
                    "Numero di record TX5 non valido.");
            for (int record = 0; record < entry.records(); record++) {
                int offset = (record / perUnit) * SIZE + (record % perUnit) * length;
                output.write(data, offset, length);
            }
        }
        FloppyImage.require(output.size() == bytes, "Record TX5 incompleti. Usa l’archivio DS990 per conservare i settori.");
        return output.toByteArray();
    }

    @Override NativeFile hostFile(String name, byte[] data, int recordSize) throws IOException {
        FloppyImage.require(recordSize > 0 && recordSize <= SIZE, "Lunghezza record TX5 ammessa da 1 a 288 byte.");
        int records = (data.length + recordSize - 1) / recordSize;
        int perSector = SIZE / recordSize;
        int sectors = Math.max(2, (records + perSector - 1) / perSector + 1);
        FloppyImage.require(sectors <= units, "File troppo grande per un FD1000.");
        byte[] blocks = new byte[sectors * SIZE];
        for (int record = 0; record < records; record++) {
            int offset = record * recordSize;
            int destination = (record / perSector) * SIZE + (record % perSector) * recordSize;
            System.arraycopy(data, offset, blocks, destination, Math.min(recordSize, data.length - offset));
        }
        byte[] fdr = new byte[DESCRIPTOR];
        FloppyImage.put16(fdr, 16, 0x0c00 | (perSector == 1 ? 0x20 : 0));
        FloppyImage.put16(fdr, 18, SIZE);
        FloppyImage.put16(fdr, 20, recordSize);
        FloppyImage.put16(fdr, 22, sectors);
        FloppyImage.put16(fdr, 26, 48);
        FloppyImage.put16(fdr, 28, 70);
        FloppyImage.put32(fdr, 32, records);
        FloppyImage.put32(fdr, 36, records);
        fdr[66] = fdr[67] = 1;
        return new NativeFile(name, SIZE, fdr, blocks);
    }

    @Override Volume insert(Directory directory, String name, NativeFile file) throws IOException {
        FloppyImage.require(image.writeRestriction().isEmpty(), image.writeRestriction());
        FloppyImage.require(catalog.containsKey(directory), "Directory TX5 non valida.");
        FloppyImage.require(name.matches("[A-Z0-9$]{1,8}"), "Nome TX5 da 1 a 8 caratteri A–Z, 0–9 o $.");
        byte[] fdr = file.descriptor().clone();
        FloppyImage.require(file.sectorSize() == SIZE && fdr.length == DESCRIPTOR,
                "Questo archivio appartiene a un altro filesystem.");
        int length = FloppyImage.u16(fdr, 20);
        FloppyImage.require(!"D".equals(type(fdr)) && length > 0 && length <= SIZE
                        && file.data().length % SIZE == 0,
                "Descrittore file TX5 non valido.");
        int base = directory.position();
        int slots = word(base, 0);
        int home = hash(name, slots);
        int slot = 0;
        int actual = 0;
        for (int d = 0; d < slots; d++) {
            int candidate = (home - 1 + d) % slots + 1;
            int start = address(base + candidate);
            if (emptyDescriptor(disk, start)) {
                if (slot == 0) slot = candidate;
            } else {
                FloppyImage.require(!name.equalsIgnoreCase(label(disk, start + 4, 8)), "Esiste già un file con questo nome.");
                actual++;
            }
        }
        FloppyImage.require(slot > 0 && word(base, 2) == actual && word(base, 4) == slots - actual,
                "Catalogo TX5 pieno o contatori incoerenti.");
        List<Extent> extents = allocate(file.data().length / SIZE);
        byte[] edited = disk.clone();
        int allocated = 0;
        for (int unit = 0; unit < units; unit++) {
            if (allocated(unit)) allocated++;
        }
        int source = 0;
        Arrays.fill(fdr, PRIMARY, PRIMARY + 4, (byte) 0);
        Arrays.fill(fdr, SECONDARIES, DESCRIPTOR, (byte) 0);
        for (int i = 0; i < extents.size(); i++) {
            Extent extent = extents.get(i);
            int offset = i == 0 ? PRIMARY : SECONDARIES + 4 * (i - 1);
            FloppyImage.put16(fdr, offset, extent.count());
            FloppyImage.put16(fdr, offset + 2, extent.start());
            System.arraycopy(file.data(), source, edited, address(extent.start()), extent.count() * SIZE);
            source += extent.count() * SIZE;
            for (int unit = extent.start(); unit < extent.start() + extent.count(); unit++) {
                edited[bitmapAddress(unit)] |= (byte) (128 >>> (unit % 8));
            }
            allocated += extent.count();
        }
        int homeOffset = address(base + home);
        // Il primo word appartiene allo slot, anche se ospita una collisione.
        FloppyImage.put16(fdr, 0, word(base + slot, 0));
        FloppyImage.put16(fdr, 2, home);
        putName(fdr, 4, 8, name);
        System.arraycopy(fdr, 0, edited, address(base + slot), DESCRIPTOR);
        FloppyImage.put16(edited, homeOffset, word(base + home, 0) + 1);
        FloppyImage.put16(edited, address(base) + 2, actual + 1);
        FloppyImage.put16(edited, address(base) + 4, slots - actual - 1);
        FloppyImage.put16(edited, address(bitmapStart), allocated);
        return new Tx5Volume(image, edited);
    }

    private List<Extent> allocate(int count) throws IOException {
        if (count == 0) return List.of();
        BitSet unavailable = unavailable();
        List<Extent> free = new ArrayList<>();
        for (int start = unavailable.nextClearBit(0); start < units;) {
            int next = unavailable.nextSetBit(start);
            int end = next < 0 ? units : Math.min(units, next);
            if (end - start >= count) return List.of(new Extent(start, count));
            free.add(new Extent(start, end - start));
            start = unavailable.nextClearBit(end);
        }
        free.sort(comparingInt(Extent::count).reversed());
        List<Extent> selected = new ArrayList<>();
        for (Extent extent : free) {
            int take = Math.min(count, extent.count());
            selected.add(new Extent(extent.start(), take));
            count -= take;
            if (count == 0) return selected;
            if (selected.size() == MAX_EXTENTS) break;
        }
        throw new IOException("Spazio libero insufficiente o troppo frammentato.");
    }

    private static int hash(String name, int slots) {
        int hash = 1;
        for (int i = 0; i < name.length(); i++) hash = ((hash * name.charAt(i)) % slots) + 1;
        return hash;
    }
}
