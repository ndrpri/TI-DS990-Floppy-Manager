import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

final class FloppyImage {
    static final int CYLINDERS = 77;
    static final int SECTORS = 26;
    static final int FD800 = 128;
    static final int FD1000 = 288;

    final byte[] raw;
    final int sectorSize;
    private final Hfe hfe;

    private FloppyImage(byte[] raw, int sectorSize, Hfe hfe) {
        this.raw = raw;
        this.sectorSize = sectorSize;
        this.hfe = hfe;
    }

    static FloppyImage open(Path path) throws IOException {
        require(Files.size(path) <= 8_000_000, "Dimensione dell’immagine non supportata.");
        byte[] source = Files.readAllBytes(path);
        if (startsWith(source, "HXCPICFE")) {
            Hfe hfe = new Hfe(source);
            return new FloppyImage(hfe.raw, hfe.sectorSize, hfe);
        }
        require(!startsWith(source, "HXCHFEV3"), "È supportato HFE v1.");
        if (source.length == CYLINDERS * SECTORS * FD800) {
            return new FloppyImage(source, FD800, null);
        }
        if (source.length == CYLINDERS * 2 * SECTORS * FD1000) {
            return new FloppyImage(source, FD1000, null);
        }
        throw new IOException("Immagine attesa FD800 1S (256.256 byte), FD1000 2S (1.153.152 byte) oppure HFE v1.");
    }

    String format() {
        return (sectorSize == FD800 ? "FD800 · 1S · 128 B/settore" : "FD1000 · 2S · 288 B/settore")
                + (hfe == null ? " · IMG/DSK" : " · HFE v1");
    }

    String writeRestriction() {
        if (hfe == null) return "";
        if (hfe.badCrc != 0) return hfe.badCrc + " campi HFE con CRC errato. Apertura in sola lettura.";
        if ((hfe.source[20] & 255) != 255) return "Immagine HFE protetta da scrittura.";
        return "";
    }

    byte[] encode(byte[] edited) throws IOException {
        require(edited.length == raw.length, "Geometria dell’immagine modificata incompatibile.");
        require(writeRestriction().isEmpty(), writeRestriction());
        return hfe == null ? edited : hfe.encode(edited);
    }

    static int u16(byte[] data, int offset) {
        return ((data[offset] & 255) << 8) | (data[offset + 1] & 255);
    }

    static long u32(byte[] data, int offset) {
        return ((long) u16(data, offset) << 16) | u16(data, offset + 2);
    }

    static void put16(byte[] data, int offset, int value) {
        data[offset] = (byte) (value >>> 8);
        data[offset + 1] = (byte) value;
    }

    static void put32(byte[] data, int offset, int value) {
        put16(data, offset, value >>> 16);
        put16(data, offset + 2, value);
    }

    static void require(boolean condition, String reason) throws IOException {
        if (!condition) throw new IOException(reason);
    }

    private static boolean startsWith(byte[] bytes, String signature) {
        if (bytes.length < signature.length()) return false;
        for (int i = 0; i < signature.length(); i++) {
            if (bytes[i] != signature.charAt(i)) return false;
        }
        return true;
    }

    private static final class Hfe {
        private record Field(int bit, byte[] bytes) {}
        private record Track(int start, int length) {}
        private record Location(int bit, int mark) {}

        private static final int FM_ID = fm(0xfe, 0xc7);
        private static final int FM_DATA = fm(0xfb, 0xc7);
        private static final int FM_DELETED = fm(0xf8, 0xc7);
        private final byte[] source;
        private final byte[] raw;
        private final int sides;
        private final int sectorSize;
        private final Track[] tracks;
        private final Location[] locations;
        private int badCrc;

        Hfe(byte[] source) throws IOException {
            this.source = source;
            require(source.length >= 512 && source[8] == 0, "Intestazione HFE v1 incompleta o incompatibile.");
            sides = source[10] & 255;
            require(source[9] == CYLINDERS && (sides == 1 || sides == 2), "Geometria HFE attesa di 77 cilindri e 1 o 2 lati.");
            sectorSize = sides == 1 ? FD800 : FD1000;
            tracks = new Track[CYLINDERS * sides];
            locations = new Location[tracks.length * SECTORS];
            raw = new byte[locations.length * sectorSize];
            int table = little(source, 18) * 512;
            require(table >= 512 && table + CYLINDERS * 4 <= source.length, "Tabella tracce HFE fuori dal file.");
            BitSet used = new BitSet();
            for (int cylinder = 0; cylinder < CYLINDERS; cylinder++) {
                int block = little(source, table + cylinder * 4);
                int length = little(source, table + cylinder * 4 + 2);
                int blocks = (length + 511) / 512;
                int occupied = used.nextSetBit(block);
                require(length >= 1024 && length % 2 == 0
                                && block * 512 >= table + CYLINDERS * 4
                                && (block + blocks) * 512 <= source.length
                                && (occupied < 0 || occupied >= block + blocks),
                        "Traccia HFE incompleta o sovrapposta al cilindro " + cylinder + ".");
                used.set(block, block + blocks);
                for (int side = 0; side < sides; side++) {
                    int number = cylinder * sides + side;
                    Track track = new Track(block * 512 + side * 256, length / 2);
                    tracks[number] = track;
                    decodeTrack(trackBytes(source, track), number, cylinder, side);
                }
            }
        }

        private void decodeTrack(byte[] data, int track, int cylinder, int side) throws IOException {
            boolean mfm = sides == 2;
            int idMark = mfm ? 0x0a : 0xfe;
            int length = data.length * 8;
            int code = 0;
            List<Field> fields = new ArrayList<>();
            for (int bit = -31; bit < length + 31; bit++) {
                code = (code << 1) | readBit(data, bit);
                if (bit < 0) continue;
                if (mfm ? (code & ~1) != 0x11112244 : code != FM_ID && code != FM_DATA && code != FM_DELETED) continue;
                int start = bit - 31;
                // La marca TI MFM inizia a metà della firma usata per riconoscerla.
                int position = start + (mfm ? 16 : 0);
                if (position < 0 || position >= length) continue;
                int mark = readEncodedByte(data, position);
                int bytes = mark == idMark ? (mfm ? 6 : 4) : sectorSize;
                byte[] field = new byte[bytes + 3];
                for (int i = 0; i < field.length; i++) {
                    field[i] = (byte) readEncodedByte(data, position + i * (mfm ? 16 : 32));
                }
                fields.add(new Field(position, field));
            }
            require(fields.size() == SECTORS * 2, "Attesi 26 settori TI al cilindro " + cylinder + ", lato " + side + ".");
            int first = (fields.get(0).bytes[0] & 255) == idMark ? 0 : 1;
            for (int i = 0; i < fields.size(); i += 2) {
                Field id = fields.get((first + i) % fields.size());
                Field payload = fields.get((first + i + 1) % fields.size());
                byte[] header = id.bytes;
                int mark = payload.bytes[0] & 255;
                int sector = mfm ? header[4] & 255 : (header[3] & 255) - 1;
                boolean validId = mfm
                        ? u16(header, 1) == ((side << 11) | cylinder) && header[3] == SECTORS
                                && u16(header, 5) == FD1000
                        : (header[1] & 255) == cylinder && header[2] == 0 && header[4] == 0;
                require(header.length == (mfm ? 9 : 7) && (header[0] & 255) == idMark && validId
                                && sector >= 0 && sector < SECTORS && payload.bytes.length == sectorSize + 3
                                && (mfm ? mark == 0x0b : mark == 0xfb || mark == 0xf8),
                        "Indirizzo o campo dati HFE incompatibile al cilindro " + cylinder + ", lato " + side + ".");
                int number = track * SECTORS + sector;
                require(locations[number] == null, "Settore duplicato nel contenitore HFE.");
                locations[number] = new Location(payload.bit, mark);
                System.arraycopy(payload.bytes, 1, raw, number * sectorSize, sectorSize);
                if (crc(header, header.length) != 0) badCrc++;
                if (crc(payload.bytes, payload.bytes.length) != 0) badCrc++;
            }
        }

        private int readEncodedByte(byte[] data, int position) {
            int value = 0;
            int stride = sides == 2 ? 2 : 4;
            for (int bit = 0; bit < 8; bit++) {
                value = (value << 1) | readBit(data, position + bit * stride + stride / 2);
            }
            return value;
        }

        byte[] encode(byte[] edited) {
            byte[] copy = source.clone();
            for (int number = 0; number < tracks.length; number++) {
                Track track = tracks[number];
                byte[] data = null;
                for (int sector = number * SECTORS; sector < (number + 1) * SECTORS; sector++) {
                    int offset = sector * sectorSize;
                    if (Arrays.equals(raw, offset, offset + sectorSize, edited, offset, offset + sectorSize)) continue;
                    if (data == null) data = trackBytes(source, track);
                    rewrite(data, locations[sector], edited, offset);
                }
                if (data != null) {
                    for (int i = 0; i < data.length; i += 256) {
                        System.arraycopy(data, i, copy, track.start + i * 2, Math.min(256, data.length - i));
                    }
                }
            }
            return copy;
        }

        private void rewrite(byte[] track, Location location, byte[] data, int offset) {
            byte[] field = new byte[sectorSize + 3];
            field[0] = (byte) location.mark;
            System.arraycopy(data, offset, field, 1, sectorSize);
            put16(field, sectorSize + 1, crc(field, sectorSize + 1));
            boolean mfm = sides == 2;
            int position = location.bit + (mfm ? 16 : 0);
            int previous = location.mark & 1;
            for (int i = mfm ? 1 : 0; i < field.length; i++) {
                int value = field[i] & 255;
                if (mfm) {
                    for (int bit = 7; bit >= 0; bit--) {
                        int next = (value >>> bit) & 1;
                        writeBit(track, position++, (previous | next) ^ 1);
                        writeBit(track, position++, next);
                        previous = next;
                    }
                } else {
                    int encoded = fm(value, i == 0 ? 0xc7 : 0xff);
                    for (int bit = 31; bit >= 0; bit--) writeBit(track, position++, (encoded >>> bit) & 1);
                }
            }
            if (mfm) writeBit(track, position, (previous | readBit(track, position + 1)) ^ 1);
        }

        private static byte[] trackBytes(byte[] image, Track track) {
            byte[] data = new byte[track.length];
            for (int i = 0; i < data.length; i += 256) {
                System.arraycopy(image, track.start + i * 2, data, i, Math.min(256, data.length - i));
            }
            return data;
        }

        private static int little(byte[] array, int index) {
            return (array[index] & 255) | ((array[index + 1] & 255) << 8);
        }

        private static int readBit(byte[] data, int bit) {
            int index = Math.floorMod(bit, data.length * 8);
            return (data[index / 8] >>> (index % 8)) & 1;
        }

        private static void writeBit(byte[] data, int bit, int value) {
            int index = Math.floorMod(bit, data.length * 8);
            int mask = 1 << (index % 8);
            data[index / 8] = (byte) ((data[index / 8] & ~mask) | (value * mask));
        }

        private static int fm(int data, int clock) {
            int bits = 0;
            for (int i = 7; i >= 0; i--) {
                bits = (bits << 4) | (((clock >>> i) & 1) << 3) | (((data >>> i) & 1) << 1);
            }
            return bits;
        }

        private static int crc(byte[] data, int length) {
            int crc = 0xffff;
            for (int i = 0; i < length; i++) {
                crc ^= (data[i] & 255) << 8;
                for (int bit = 0; bit < 8; bit++) {
                    crc = ((crc << 1) ^ ((crc & 0x8000) == 0 ? 0 : 0x1021)) & 0xffff;
                }
            }
            return crc;
        }
    }
}
