import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

abstract class Volume {
    record Entry(String directory, String name, String type, long records, int recordSize, int position) {}
    record Directory(String name, int position) {}
    record NativeFile(String name, int sectorSize, byte[] descriptor, byte[] data) {}
    record Extent(int start, int count) {}

    private static final byte[] SIGNATURE = "DS990F01".getBytes(StandardCharsets.US_ASCII);
    final FloppyImage image;
    final byte[] disk;

    Volume(FloppyImage image, byte[] disk) {
        this.image = image;
        this.disk = disk;
    }

    static Volume open(Path path) throws IOException {
        FloppyImage image = FloppyImage.open(path);
        if (image.sectorSize == FloppyImage.FD1000) return new Tx5Volume(image, image.raw);
        return new Model771Volume(image, image.raw);
    }

    abstract String name();
    abstract List<Directory> directories();
    abstract List<Entry> entries(Directory directory);
    abstract int freeUnits();
    abstract NativeFile extract(Entry entry) throws IOException;
    abstract byte[] extractData(Entry entry) throws IOException;
    abstract NativeFile hostFile(String name, byte[] data, int recordSize) throws IOException;
    abstract Volume insert(Directory directory, String name, NativeFile file) throws IOException;

    static boolean isNativeFile(Path source) throws IOException {
        try (var in = Files.newInputStream(source)) {
            return Arrays.equals(in.readNBytes(SIGNATURE.length), SIGNATURE);
        }
    }

    static NativeFile readNativeFile(Path source) throws IOException {
        try (var in = new DataInputStream(Files.newInputStream(source))) {
            FloppyImage.require(Arrays.equals(in.readNBytes(SIGNATURE.length), SIGNATURE), "Archivio DS990 non valido.");
            int sectorSize = in.readUnsignedShort();
            String name = in.readUTF();
            int descriptorSize = in.readUnsignedShort();
            int size = in.readInt();
            int expected = sectorSize == FloppyImage.FD800 ? 16 + FloppyImage.FD800 : 134;
            FloppyImage.require((sectorSize == FloppyImage.FD800 || sectorSize == FloppyImage.FD1000)
                            && name.length() <= 10 && descriptorSize == expected && size >= 0
                            && size <= 1_153_152 && size % sectorSize == 0,
                    "Metadati dell’archivio DS990 non validi.");
            byte[] descriptor = in.readNBytes(descriptorSize);
            byte[] data = in.readNBytes(size);
            FloppyImage.require(descriptor.length == descriptorSize && data.length == size && in.read() == -1,
                    "Lunghezza dell’archivio DS990 non valida.");
            return new NativeFile(name, sectorSize, descriptor, data);
        }
    }

    static void writeNativeFile(Path destination, NativeFile file) throws IOException {
        writeNew(destination, temp -> {
            try (var out = new DataOutputStream(Files.newOutputStream(temp))) {
                out.write(SIGNATURE);
                out.writeShort(file.sectorSize);
                out.writeUTF(file.name);
                out.writeShort(file.descriptor.length);
                out.writeInt(file.data.length);
                out.write(file.descriptor);
                out.write(file.data);
            }
        });
    }

    void save(Path destination) throws IOException {
        saveData(destination, image.encode(disk));
    }

    static void saveData(Path destination, byte[] data) throws IOException {
        writeNew(destination, temp -> Files.write(temp, data));
    }

    private interface FileWriter {
        void write(Path path) throws IOException;
    }

    private static void writeNew(Path destination, FileWriter writer) throws IOException {
        Path parent = destination.toAbsolutePath().getParent();
        Path temp = Files.createTempFile(parent, ".ds990-", ".tmp");
        try {
            writer.write(temp);
            Files.move(temp, destination);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    static String label(byte[] bytes, int offset, int length) {
        return new String(bytes, offset, length, StandardCharsets.ISO_8859_1).stripTrailing();
    }

    static boolean blank(byte[] bytes, int offset, int length, int fill) {
        for (int i = offset; i < offset + length; i++) {
            if ((bytes[i] & 255) != fill) return false;
        }
        return true;
    }

    static void putName(byte[] bytes, int offset, int length, String name) {
        Arrays.fill(bytes, offset, offset + length, (byte) ' ');
        byte[] value = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(value, 0, bytes, offset, value.length);
    }
}
