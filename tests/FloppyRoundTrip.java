import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class FloppyRoundTrip {
    public static void main(String[] args) throws Exception {
        Path work = Files.createTempDirectory("ds990-roundtrip-");
        try {
            check(work, "fd800", fd800());
            check(work, "fd1000", fd1000());
        } finally {
            try (var files = Files.list(work)) {
                for (Path file : files.toList()) Files.delete(file);
            }
            Files.delete(work);
        }
    }

    private static void check(Path work, String drive, byte[] imageBytes) throws Exception {
        Path input = work.resolve(drive + ".img");
        Files.write(input, imageBytes);
        Volume empty = Volume.open(input);
        Volume.Directory root = empty.directories().get(0);
        byte[] contents = "DS990 FLOPPY TEST\nSECOND LINE".getBytes(StandardCharsets.US_ASCII);
        Volume.NativeFile file = empty.hostFile("PROVA", contents, 80);
        Volume withFile = empty.insert(root, file.name(), file);
        Volume.Entry entry = withFile.entries(root).get(0);
        byte[] extracted = withFile.extractData(entry);
        check(extracted.length > contents.length && extracted[0] == contents[0], "Host data import failed");

        Path archive = work.resolve(drive + ".ds990file");
        Volume.NativeFile original = withFile.extract(entry);
        Volume.writeNativeFile(archive, original);
        Volume.NativeFile loaded = Volume.readNativeFile(archive);
        check(Arrays.equals(loaded.descriptor(), original.descriptor()), "File metadata changed");
        check(Arrays.equals(loaded.data(), original.data()), "Allocated data changed");

        Volume edited = withFile.insert(root, "COPIA", loaded);
        Path output = work.resolve(drive + "-edited.img");
        edited.save(output);
        Volume reopened = Volume.open(output);
        check(reopened.entries(root).size() == 2, "Catalog size is incorrect");
        check(reopened.freeUnits() < withFile.freeUnits(), "Allocation bitmap was not updated");
        for (Volume.Entry copy : reopened.entries(root)) {
            check(Arrays.equals(reopened.extractData(copy), extracted), "Reinserted data differs");
        }
        try {
            edited.save(output);
            throw new AssertionError("Saving over an existing disk succeeded");
        } catch (FileAlreadyExistsException expected) {
            check(Arrays.equals(Volume.open(output).disk, edited.disk), "Existing disk was altered");
        }
        check(Arrays.equals(Files.readAllBytes(input), imageBytes), "Source disk was altered");
        System.out.println("OK  " + reopened.image.format());
    }

    static byte[] fd1000() {
        int length = 288;
        byte[] disk = new byte[77 * 2 * 26 * length];
        Volume.putName(disk, 0, 8, "DEMO");
        FloppyImage.put16(disk, 8, 4004);
        disk[10] = 2;
        disk[11] = 2;
        FloppyImage.put16(disk, 12, length);
        FloppyImage.put16(disk, 14, 1);
        FloppyImage.put16(disk, 64, 37);
        FloppyImage.put16(disk, 66, 134);
        FloppyImage.put16(disk, 68, 1);
        FloppyImage.put16(disk, 2 * length, 89);
        for (int i = 0; i < 89; i++) disk[2 * length + 2 + i / 8] |= (byte) (128 >>> (i % 8));

        int root = 37 * length;
        FloppyImage.put16(disk, root, 51);
        FloppyImage.put16(disk, root + 2, 1);
        FloppyImage.put16(disk, root + 4, 50);
        Volume.putName(disk, root + 8, 8, "VCATALOG");
        Volume.putName(disk, root + 18, 8, "VCATALOG");
        int entry = (37 + 8) * length;
        FloppyImage.put16(disk, entry, 1);
        FloppyImage.put16(disk, entry + 2, 8);
        Volume.putName(disk, entry + 4, 8, "VCATALOG");
        FloppyImage.put16(disk, entry + 16, 0x44a0);
        FloppyImage.put16(disk, entry + 18, 134);
        FloppyImage.put16(disk, entry + 20, 134);
        FloppyImage.put16(disk, entry + 22, 52);
        FloppyImage.put16(disk, entry + 24, 37);
        FloppyImage.put32(disk, entry + 32, 52);
        return disk;
    }

    private static byte[] fd800() {
        byte[] disk = new byte[77 * 26 * 128];
        // Six catalog sectors in the Model 771 software interleave order.
        for (int sector : new int[]{28, 34, 40, 46, 26, 32}) {
            Arrays.fill(disk, sector * 128, (sector + 1) * 128, (byte) '.');
        }
        disk[25 * 128] = (byte) 0xfc;
        for (int bit = 333; bit < 1024; bit++) {
            disk[25 * 128 + bit / 8] |= (byte) (128 >>> (bit % 8));
            disk[30 * 128 + bit / 8] |= (byte) (128 >>> (bit % 8));
        }
        return disk;
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
