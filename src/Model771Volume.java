import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;

final class Model771Volume extends Volume {
    private static final int SIZE = FloppyImage.FD800;
    private static final int BLOCK_SECTORS = 6;
    private static final int BLOCK_BYTES = SIZE * BLOCK_SECTORS;
    private static final int BLOCKS = FloppyImage.CYLINDERS * FloppyImage.SECTORS / BLOCK_SECTORS;
    private static final int BITMAP = 25;
    private static final int BAD_BLOCKS = 26;
    private static final int FIRST_SLOT = 30;
    private static final int ENTRIES_PER_SECTOR = 8;
    private static final int LAST_SLOT = 6 * ENTRIES_PER_SECTOR;
    private static final int ENTRY_SIZE = 16;
    private static final int FIRST_EXTENT = 20;
    private static final int PROGRAM = 2;
    private static final Directory ROOT = new Directory("Catalogo 771", 0);
    private final List<Entry> catalog = new ArrayList<>();
    private final BitSet reserved = new BitSet();

    Model771Volume(FloppyImage image, byte[] disk) throws IOException {
        super(image, disk);
        reserved.set(0, 6);
        for (int slot = 0; slot < LAST_SLOT; slot++) {
            int p = slotOffset(slot);
            if (blank(disk, p, ENTRY_SIZE, '.') || blank(disk, p, ENTRY_SIZE, 0)) continue;
            FloppyImage.require((disk[p + 12] & 255) == 0x55,
                    "Non è stato riconosciuto un catalogo 771 FD800.");
            String name = label(disk, p, 10);
            int kind = disk[p + 13] & 255;
            int first = FloppyImage.u16(disk, p + 10);
            FloppyImage.require(!name.isBlank() && first >= 6 && first < BLOCKS,
                    "Voce del catalogo 771 non valida.");
            byte[] control = control(first);
            FloppyImage.require(FloppyImage.u16(control, 0) == slot
                            && FloppyImage.u16(control, FIRST_EXTENT) == first,
                    "Puntatore al file 771 incoerente.");
            List<Extent> extents = extents(control);
            for (Extent extent : extents) {
                int shared = reserved.nextSetBit(extent.start());
                FloppyImage.require(shared < 0 || shared >= extent.start() + extent.count(),
                        "File 771 con unità di allocazione sovrapposte.");
                reserved.set(extent.start(), extent.start() + extent.count());
            }
            int records = kind == PROGRAM ? FloppyImage.u16(control, 12) : dataRecords(control);
            int recordSize = kind == PROGRAM ? FloppyImage.u16(control, 8) : SIZE - 2;
            catalog.add(new Entry(ROOT.name(), name, kind == PROGRAM ? "Programma" : "Dati", records, recordSize, slot));
        }
        // I bit oltre la capacità fisica sono riservati in entrambe le mappe.
        for (int block = BLOCKS; block < 1024; block++) {
            FloppyImage.require(marked(BITMAP, block) && marked(BAD_BLOCKS, block),
                    "Mappe di allocazione 771 non riconosciute.");
        }
        catalog.sort(Comparator.comparing(Entry::name));
    }

    private static int offset(int logicalSector) {
        int cylinder = logicalSector / FloppyImage.SECTORS;
        int sector = logicalSector % FloppyImage.SECTORS;
        // Interleave software: prima gli ID dispari, poi quelli pari, con passo 6.
        int physical = (4 + 6 * sector + sector / 13) % FloppyImage.SECTORS;
        return (cylinder * FloppyImage.SECTORS + physical) * SIZE;
    }

    private static int slotOffset(int slot) {
        return offset(FIRST_SLOT + slot / ENTRIES_PER_SECTOR) + (slot % ENTRIES_PER_SECTOR) * ENTRY_SIZE;
    }

    private byte[] control(int first) throws IOException {
        int start = offset(first * BLOCK_SECTORS);
        byte[] control = Arrays.copyOfRange(disk, start, start + SIZE);
        FloppyImage.require(FloppyImage.u16(control, 2) == 0x4643 && FloppyImage.u16(control, 4) == 0x422a,
                "Record di controllo 771 senza firma FCB*.");
        return control;
    }

    private static List<Extent> extents(byte[] control) throws IOException {
        List<Extent> result = new ArrayList<>();
        BitSet seen = new BitSet();
        for (int i = FIRST_EXTENT; i + 1 < control.length; i += 4) {
            int first = FloppyImage.u16(control, i);
            if (first == 0xffff) {
                FloppyImage.require(!result.isEmpty(), "File 771 senza unità di allocazione.");
                return result;
            }
            FloppyImage.require(i + 3 < control.length, "Lista delle unità 771 incompleta.");
            int count = FloppyImage.u16(control, i + 2);
            int existing = seen.nextSetBit(first);
            FloppyImage.require(first >= 6 && count > 0 && first + count <= BLOCKS
                            && (existing < 0 || existing >= first + count),
                    "Extent 771 non valido o sovrapposto.");
            result.add(new Extent(first, count));
            seen.set(first, first + count);
        }
        throw new IOException("Lista delle unità 771 senza terminatore.");
    }

    private static int dataRecords(byte[] control) {
        return FloppyImage.u16(control, 10) * BLOCK_SECTORS + FloppyImage.u16(control, 12);
    }

    private boolean marked(int map, int block) {
        return (disk[offset(map) + block / 8] & (128 >>> (block % 8))) != 0;
    }

    private boolean unavailable(int block) {
        return reserved.get(block) || marked(BITMAP, block) || marked(BAD_BLOCKS, block);
    }

    @Override String name() { return "Disco 771"; }
    @Override List<Directory> directories() { return List.of(ROOT); }
    @Override List<Entry> entries(Directory directory) { return catalog; }

    @Override int freeUnits() {
        int count = 0;
        for (int block = 6; block < BLOCKS; block++) {
            if (!unavailable(block)) count++;
        }
        return count;
    }

    @Override NativeFile extract(Entry entry) throws IOException {
        int start = slotOffset(entry.position());
        byte[] control = control(FloppyImage.u16(disk, start + 10));
        byte[] descriptor = Arrays.copyOfRange(disk, start, start + ENTRY_SIZE + SIZE);
        System.arraycopy(control, 0, descriptor, ENTRY_SIZE, SIZE);
        var data = new ByteArrayOutputStream();
        for (Extent extent : extents(control)) {
            int limit = (extent.start() + extent.count()) * BLOCK_SECTORS;
            for (int sector = extent.start() * BLOCK_SECTORS; sector < limit; sector++) {
                data.write(disk, offset(sector), SIZE);
            }
        }
        return new NativeFile(entry.name(), SIZE, descriptor, data.toByteArray());
    }

    @Override byte[] extractData(Entry entry) throws IOException {
        NativeFile file = extract(entry);
        byte[] data = file.data();
        if ((file.descriptor()[13] & 255) == PROGRAM) {
            long length = entry.records() * entry.recordSize();
            FloppyImage.require(entry.recordSize() == 256 && length + 2 * SIZE <= data.length,
                    "Record programma 771 non riconosciuti.");
            return Arrays.copyOfRange(data, 2 * SIZE, 2 * SIZE + (int) length);
        }
        int records = (int) entry.records();
        checkDataRecords(data, records, entry.position());
        var output = new ByteArrayOutputStream(records * (SIZE - 2));
        for (int i = 1; i <= records; i++) output.write(data, i * SIZE + 2, SIZE - 2);
        return output.toByteArray();
    }

    @Override NativeFile hostFile(String name, byte[] data, int ignored) throws IOException {
        var stream = new ByteArrayOutputStream();
        for (int i = 0; i < data.length; i++) {
            int c = data[i] & 255;
            if (c == '\r' || c == '\n') {
                stream.write(0xff);
                if (c == '\r' && i + 1 < data.length && data[i + 1] == '\n') i++;
            } else {
                FloppyImage.require(c == '\t' || c >= 32 && c < 127, "L’importazione 771 richiede testo ASCII.");
                stream.write(c);
            }
        }
        stream.write(0xfb);
        byte[] text = stream.toByteArray();
        int records = (text.length + SIZE - 3) / (SIZE - 2);
        int blocks = (records + BLOCK_SECTORS) / BLOCK_SECTORS;
        FloppyImage.require(blocks <= BLOCKS - 6, "File troppo grande per un FD800.");
        byte[] descriptor = new byte[ENTRY_SIZE + SIZE];
        descriptor[12] = 0x55;
        byte[] control = new byte[SIZE];
        System.arraycopy("FCB*".getBytes(StandardCharsets.US_ASCII), 0, control, 2, 4);
        FloppyImage.put16(control, 10, records / BLOCK_SECTORS);
        FloppyImage.put16(control, 12, records % BLOCK_SECTORS);
        FloppyImage.put16(control, 16, 1);
        FloppyImage.put16(control, 18, 2);
        setExtent(control, 6, blocks);
        System.arraycopy(control, 0, descriptor, ENTRY_SIZE, SIZE);
        byte[] allocated = new byte[blocks * BLOCK_BYTES];
        System.arraycopy(control, 0, allocated, 0, SIZE);
        for (int i = 0; i < records; i++) {
            int position = (i + 1) * SIZE;
            int source = i * (SIZE - 2);
            FloppyImage.put16(allocated, position, (i + 1) & 255);
            System.arraycopy(text, source, allocated, position + 2, Math.min(SIZE - 2, text.length - source));
        }
        return new NativeFile(name, SIZE, descriptor, allocated);
    }

    @Override Volume insert(Directory directory, String name, NativeFile file) throws IOException {
        FloppyImage.require(image.writeRestriction().isEmpty(), image.writeRestriction());
        FloppyImage.require(ROOT.equals(directory), "Catalogo 771 non valido.");
        FloppyImage.require(name.matches("[A-Z0-9$][A-Z0-9$ _-]{0,9}") && name.equals(name.stripTrailing()),
                "Nome 771 da 1 a 10 caratteri alfanumerici, con spazi interni ammessi.");
        FloppyImage.require(file.sectorSize() == SIZE && file.descriptor().length == ENTRY_SIZE + SIZE
                        && file.data().length % BLOCK_BYTES == 0,
                "Archivio non compatibile con il filesystem 771.");
        int slot = -1;
        for (int i = 0; i < LAST_SLOT; i++) {
            int p = slotOffset(i);
            if (blank(disk, p, ENTRY_SIZE, '.') || blank(disk, p, ENTRY_SIZE, 0)) {
                if (slot < 0) slot = i;
            } else {
                FloppyImage.require(!name.equalsIgnoreCase(label(disk, p, 10)), "Esiste già un file con questo nome.");
            }
        }
        FloppyImage.require(slot >= 0, "Catalogo 771 pieno.");
        byte[] descriptor = file.descriptor().clone();
        byte[] control = Arrays.copyOfRange(descriptor, ENTRY_SIZE, descriptor.length);
        byte[] data = file.data().clone();
        int blocks = data.length / BLOCK_BYTES;
        FloppyImage.require((descriptor[12] & 255) == 0x55 && FloppyImage.u16(control, 2) == 0x4643
                        && FloppyImage.u16(control, 4) == 0x422a
                        && extents(control).stream().mapToInt(Extent::count).sum() == blocks
                        && Arrays.equals(control, 0, SIZE, data, 0, SIZE),
                "Record di controllo dell’archivio 771 incoerente.");
        int first = firstFreeRun(blocks);
        if ((descriptor[13] & 255) != PROGRAM) {
            int records = dataRecords(control);
            checkDataRecords(data, records, FloppyImage.u16(control, 0));
            for (int i = 1; i <= records; i++) data[i * SIZE] = (byte) slot;
        }
        FloppyImage.put16(control, 0, slot);
        setExtent(control, first, blocks);
        System.arraycopy(control, 0, data, 0, SIZE);
        putName(descriptor, 0, 10, name);
        FloppyImage.put16(descriptor, 10, first);
        byte[] edited = disk.clone();
        System.arraycopy(descriptor, 0, edited, slotOffset(slot), ENTRY_SIZE);
        for (int i = 0; i < blocks * BLOCK_SECTORS; i++) {
            System.arraycopy(data, i * SIZE, edited, offset(first * BLOCK_SECTORS + i), SIZE);
        }
        for (int block = first; block < first + blocks; block++) {
            edited[offset(BITMAP) + block / 8] |= (byte) (128 >>> (block % 8));
        }
        return new Model771Volume(image, edited);
    }

    private static void setExtent(byte[] control, int first, int count) {
        // La tabella termina con FFFF. Il riempimento dopo la tabella resta intatto.
        FloppyImage.put16(control, FIRST_EXTENT, first);
        FloppyImage.put16(control, FIRST_EXTENT + 2, count);
        FloppyImage.put16(control, FIRST_EXTENT + 4, 0xffff);
    }

    private static void checkDataRecords(byte[] data, int records, int slot) throws IOException {
        FloppyImage.require(records < data.length / SIZE && slot < LAST_SLOT,
                "Numero di record dati 771 non valido.");
        for (int i = 1; i <= records; i++) {
            FloppyImage.require(FloppyImage.u16(data, i * SIZE) == ((slot << 8) | (i & 255)),
                    "Sequenza dei record dati 771 non riconosciuta.");
        }
    }

    private int firstFreeRun(int blocks) throws IOException {
        int run = 0;
        for (int block = 6; block < BLOCKS; block++) {
            run = unavailable(block) ? 0 : run + 1;
            if (run == blocks) return block - blocks + 1;
        }
        throw new IOException("Spazio contiguo insufficiente sul disco 771.");
    }
}
