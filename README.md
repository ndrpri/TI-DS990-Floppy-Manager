# TI DS990 Model 1 Floppy Manager

A Java Swing desktop utility for viewing, extracting and inserting files in
Texas Instruments DS990/1 floppy images. It runs locally on macOS, Linux and
Windows with Java 17 or later.

![Floppy Manager showing the catalog of a synthetic FD1000 volume](docs/catalog.png)

## Download and run

Download [the JAR from the first alpha release](https://github.com/ndrpri/TI-DS990-Floppy-Manager/releases/tag/v0.1.0-alpha).
Run the JAR from a terminal in the download folder.

```sh
java -jar gestore-floppy-ds990.jar
```

You can also pass an image path as the first argument. The same JAR runs on
all three platforms. [Guida in italiano](docs/guida-it.md)

## Supported disks

| Drive | Geometry | Catalog | Image formats |
| --- | --- | --- | --- |
| FD800 | 1S/1D, 128 bytes per sector, 256,256 bytes raw | Model 771 | IMG, DSK, HFE v1 |
| FD1000 | 2S/2D, 288 bytes per sector, 1,153,152 bytes raw | TX5 | IMG, DSK, HFE v1 |

Raw images use logical sector order. A disk needs an initialized catalog.
The formats are the same ones used by the
[TI DS990 Model 1 Emulator](https://github.com/ndrpri/TI-DS990-Model1-Emulator).

## Work with a floppy image

1. **Apri immagine** opens an image. Choose a directory on TX5 volumes to
   view its files.
2. **Estrai** exports selected files. Choose **Archivio DS990** to keep the
   TI file metadata and allocated data in a `.ds990file` for later import.
   **Dati binari** exports the logical records as a single byte stream.
3. **Inserisci** adds a `.ds990file` to an image using the same filesystem.
   On TX5 you can also import a host file as fixed-length relative records.
   The final record is zero-padded if needed. On the Model 771 you can import
   ASCII text as native data records.
4. **Salva copia** saves a new image and leaves the source file intact.
   With HFE, the manager updates the affected data fields and their CRCs
   while keeping the original sector layout and headers.

A Model 771 insertion needs contiguous free space. Protected HFE images and
readable HFE files with CRC errors open in read-only mode.

## Build and test

Run these commands from the repository root with a JDK 17 or later.

```sh
javac --release 17 -encoding UTF-8 -d build src/FloppyImage.java src/Volume.java src/Tx5Volume.java src/Model771Volume.java src/GestoreFloppy.java tests/FloppyRoundTrip.java
java -cp build FloppyRoundTrip
javac --release 17 -encoding UTF-8 -d app-build src/FloppyImage.java src/Volume.java src/Tx5Volume.java src/Model771Volume.java src/GestoreFloppy.java
jar --create --file gestore-floppy-ds990.jar --main-class GestoreFloppy -C app-build . LICENSE
```

The public tests build synthetic 1S and 2S catalogs and exercise export,
import and saving a new image. On macOS, the desktop interface was checked
with a TX5 disk. In the DS990/1 emulator, original TI software loaded and ran
programs extracted and reinserted into both FD800 and FD1000 HFE images.

The project is licensed under the [MIT License](LICENSE).
