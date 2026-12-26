import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.UIManager;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;

public final class GestoreFloppy extends JFrame {
    private static final String TITLE = "Gestore floppy DS990/1";
    private static final String ARCHIVE_SUFFIX = ".ds990file";
    private final JButton open = new JButton("Apri immagine…");
    private final JButton extract = new JButton("Estrai…");
    private final JButton insert = new JButton("Inserisci…");
    private final JButton save = new JButton("Salva copia…");
    private final JLabel heading = new JLabel("Nessuna immagine aperta");
    private final JLabel details = new JLabel("Apri un’immagine FD800 o FD1000 per visualizzarne il catalogo.");
    private final JLabel status = new JLabel(" ");
    private final JComboBox<Volume.Directory> directories = new JComboBox<>();
    private final EntryTable model = new EntryTable();
    private final JTable table = new JTable(model);
    private Path lastDirectory;
    private Path source;
    private Volume volume;
    private boolean dirty;
    private boolean busy;

    private GestoreFloppy() {
        super(TITLE);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) {
                if (!busy && confirmDiscard()) dispose();
            }
        });

        JPanel body = new JPanel(new BorderLayout(0, 12));
        body.setBorder(BorderFactory.createEmptyBorder(15, 17, 12, 17));
        setContentPane(body);

        JPanel north = new JPanel(new BorderLayout(0, 10));
        JPanel toolbar = new JPanel(new GridLayout(1, 0, 8, 0));
        toolbar.add(open);
        toolbar.add(extract);
        toolbar.add(insert);
        toolbar.add(save);
        north.add(toolbar, BorderLayout.NORTH);

        JPanel identity = new JPanel(new GridLayout(0, 1, 0, 3));
        heading.setFont(heading.getFont().deriveFont(Font.BOLD, 19f));
        identity.add(heading);
        identity.add(details);
        north.add(identity, BorderLayout.CENTER);

        JPanel chooser = new JPanel(new BorderLayout(10, 0));
        JLabel directoryLabel = new JLabel("Directory");
        directoryLabel.setLabelFor(directories);
        chooser.add(directoryLabel, BorderLayout.WEST);
        chooser.add(directories, BorderLayout.CENTER);
        north.add(chooser, BorderLayout.SOUTH);
        body.add(north, BorderLayout.NORTH);

        directories.setRenderer(new DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(
                    JList<?> list, Object value, int i, boolean selected, boolean focus) {
                if (value instanceof Volume.Directory directory) value = directory.name();
                return super.getListCellRendererComponent(list, value, i, selected, focus);
            }
        });

        table.setFillsViewportHeight(true);
        table.setAutoCreateRowSorter(true);
        table.setRowHeight(26);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.getTableHeader().setReorderingAllowed(false);
        table.getColumnModel().getColumn(0).setPreferredWidth(340);
        table.getColumnModel().getColumn(1).setPreferredWidth(90);
        table.getColumnModel().getColumn(2).setPreferredWidth(90);
        table.getColumnModel().getColumn(3).setPreferredWidth(130);
        body.add(new JScrollPane(table), BorderLayout.CENTER);
        body.add(status, BorderLayout.SOUTH);

        open.addActionListener(event -> open());
        extract.addActionListener(event -> extract());
        insert.addActionListener(event -> insert());
        save.addActionListener(event -> save());
        directories.addActionListener(event -> showDirectory());
        table.getSelectionModel().addListSelectionListener(event -> updateControls());
        setMinimumSize(new Dimension(690, 390));
        setSize(820, 560);
        setLocationByPlatform(true);
        updateControls();
    }

    private JFileChooser fileChooser() {
        return lastDirectory == null ? new JFileChooser() : new JFileChooser(lastDirectory.toFile());
    }

    private void remember(Path path) {
        lastDirectory = Files.isDirectory(path) ? path : path.toAbsolutePath().getParent();
    }

    private boolean confirmDiscard() {
        return !dirty || JOptionPane.showConfirmDialog(this,
                "Scartare le modifiche in memoria?", TITLE, JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION;
    }

    private void open() {
        JFileChooser dialog = fileChooser();
        dialog.setDialogTitle("Apri immagine floppy");
        dialog.setFileFilter(new FileNameExtensionFilter("Immagini FD800 o FD1000", "img", "dsk", "hfe"));
        if (dialog.showOpenDialog(this) != JFileChooser.APPROVE_OPTION || !confirmDiscard()) return;
        open(dialog.getSelectedFile().toPath());
    }

    private void open(Path path) {
        remember(path);
        background("Lettura dell’immagine…", () -> Volume.open(path), loaded -> {
            volume = loaded;
            source = path;
            dirty = false;
            directories.setModel(new DefaultComboBoxModel<>(volume.directories().toArray(Volume.Directory[]::new)));
            showDirectory();
            showVolume();
            status.setText(volume.image.writeRestriction().isEmpty()
                    ? "Immagine aperta. Le modifiche vengono salvate in un nuovo file."
                    : volume.image.writeRestriction());
        });
    }

    private void showDirectory() {
        Volume.Directory selected = (Volume.Directory) directories.getSelectedItem();
        model.set(volume == null || selected == null ? List.of() : volume.entries(selected));
        updateControls();
    }

    private void showVolume() {
        heading.setText(volume.name() + "  ·  " + source.getFileName());
        details.setText(volume.image.format() + "  ·  " + volume.freeUnits() + " unità di allocazione libere");
        setTitle(TITLE + (dirty ? " *" : ""));
    }

    private void updateControls() {
        boolean loaded = volume != null && !busy;
        open.setEnabled(!busy);
        directories.setEnabled(loaded);
        table.setEnabled(loaded);
        extract.setEnabled(loaded && table.getSelectedRowCount() > 0);
        insert.setEnabled(loaded && volume.image.writeRestriction().isEmpty());
        save.setEnabled(loaded && dirty);
    }

    private void extract() {
        List<Volume.Entry> selected = new ArrayList<>();
        for (int row : table.getSelectedRows()) selected.add(model.entry(table.convertRowIndexToModel(row)));
        Object choice = JOptionPane.showInputDialog(this,
                "L’archivio DS990 conserva il tipo, i record e i dati per reinserirli in un disco.",
                "Formato di estrazione", JOptionPane.QUESTION_MESSAGE, null,
                new String[]{"Archivio DS990", "Dati binari"}, "Archivio DS990");
        if (choice == null) return;
        boolean archive = "Archivio DS990".equals(choice);
        String suffix = archive ? ARCHIVE_SUFFIX : ".bin";
        JFileChooser dialog = fileChooser();
        List<Path> targets = new ArrayList<>();
        if (selected.size() == 1) {
            dialog.setDialogTitle("Salva il file estratto");
            dialog.setSelectedFile(Path.of(safeName(selected.get(0).name()) + suffix).toFile());
            if (dialog.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
            targets.add(withSuffix(dialog.getSelectedFile().toPath(), suffix));
        } else {
            dialog.setDialogTitle("Scegli una cartella per i file estratti");
            dialog.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (dialog.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
            Path folder = dialog.getSelectedFile().toPath();
            for (var entry : selected) targets.add(folder.resolve(safeName(entry.name()) + suffix));
        }
        remember(targets.get(0));
        Volume current = volume;
        background("Estrazione in corso…", () -> {
            // Calcola tutti i risultati prima di creare i file di destinazione.
            for (Path destination : targets) {
                FloppyImage.require(!Files.exists(destination), "Esiste già " + destination.getFileName() + ".");
            }
            FloppyImage.require(targets.stream().map(p -> p.toString().toUpperCase(Locale.ROOT)).distinct().count()
                    == targets.size(), "Alcuni nomi coincidono sul computer. Estrai quei file singolarmente.");
            if (archive) {
                List<Volume.NativeFile> files = new ArrayList<>();
                for (var entry : selected) files.add(current.extract(entry));
                for (int i = 0; i < targets.size(); i++) Volume.writeNativeFile(targets.get(i), files.get(i));
            } else {
                List<byte[]> files = new ArrayList<>();
                for (var entry : selected) files.add(current.extractData(entry));
                for (int i = 0; i < targets.size(); i++) Volume.saveData(targets.get(i), files.get(i));
            }
            return targets.size();
        }, count -> status.setText(count == 1 ? "File estratto." : count + " file estratti."));
    }

    private void insert() {
        JFileChooser dialog = fileChooser();
        dialog.setDialogTitle("Scegli il file da inserire");
        if (dialog.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path input = dialog.getSelectedFile().toPath();
        remember(input);
        Volume current = volume;
        Volume.Directory directory = (Volume.Directory) directories.getSelectedItem();
        try {
            FloppyImage.require(Files.size(input) <= 1_200_000, "File troppo grande per un floppy DS990/1.");
            boolean archive = input.toString().toLowerCase(Locale.ROOT).endsWith(ARCHIVE_SUFFIX)
                    || Volume.isNativeFile(input);
            Volume.NativeFile imported = archive ? Volume.readNativeFile(input) : null;
            boolean fd800 = current.image.sectorSize == FloppyImage.FD800;
            int maximum = fd800 ? 10 : 8;
            String candidate = imported == null ? defaultName(input, maximum) : imported.name();
            JTextField nameField = new JTextField(candidate, 12);
            JSpinner lengthField = new JSpinner(new SpinnerNumberModel(256, 1, 288, 1));
            JPanel fields = new JPanel(new GridLayout(0, 1, 0, 5));
            JLabel label = new JLabel("Nome sul floppy (" + maximum + " caratteri al massimo)");
            label.setLabelFor(nameField);
            fields.add(label);
            fields.add(nameField);
            if (!archive && fd800) fields.add(new JLabel("Il file deve contenere testo ASCII."));
            if (!archive && !fd800) {
                fields.add(new JLabel("Byte per record relativo TX5"));
                fields.add(lengthField);
                fields.add(new JLabel("L’ultimo record viene completato con byte zero."));
            }
            if (JOptionPane.showConfirmDialog(this, fields, "Inserisci nel catalogo",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
            String name = nameField.getText().strip().toUpperCase(Locale.ROOT);
            int length = (int) lengthField.getValue();
            background("Inserimento in corso…", () -> {
                Volume.NativeFile file = archive ? imported : current.hostFile(name, Files.readAllBytes(input), length);
                return current.insert(directory, name, file);
            }, edited -> {
                volume = edited;
                dirty = true;
                showDirectory();
                showVolume();
                status.setText(name + " inserito. Usa Salva copia per creare l’immagine modificata.");
                for (int i = 0; i < model.getRowCount(); i++) {
                    if (model.entry(i).name().equals(name)) {
                        int row = table.convertRowIndexToView(i);
                        table.setRowSelectionInterval(row, row);
                        table.scrollRectToVisible(table.getCellRect(row, 0, true));
                        break;
                    }
                }
            });
        } catch (IOException error) {
            showError(error);
        }
    }

    private void save() {
        String filename = source.getFileName().toString();
        int dot = filename.lastIndexOf('.');
        String suffix = volume.image.format().endsWith("HFE v1") ? ".hfe"
                : filename.toLowerCase(Locale.ROOT).endsWith(".dsk") ? ".dsk" : ".img";
        JFileChooser dialog = fileChooser();
        dialog.setDialogTitle("Salva una nuova copia dell’immagine");
        dialog.setSelectedFile(Path.of((dot > 0 ? filename.substring(0, dot) : filename) + "-modificato" + suffix).toFile());
        if (dialog.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path destination = withSuffix(dialog.getSelectedFile().toPath(), suffix);
        remember(destination);
        Volume current = volume;
        background("Salvataggio della copia…", () -> {
            current.save(destination);
            return destination;
        }, path -> {
            dirty = false;
            showVolume();
            status.setText("Salvato " + path.getFileName() + ".");
        });
    }

    private <T> void background(String message, Callable<T> work, Consumer<T> success) {
        busy = true;
        status.setText(message);
        updateControls();
        new SwingWorker<T, Void>() {
            @Override protected T doInBackground() throws Exception { return work.call(); }

            @Override protected void done() {
                try {
                    success.accept(get());
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    showError(error);
                } catch (ExecutionException error) {
                    showError(error.getCause());
                } finally {
                    busy = false;
                    updateControls();
                }
            }
        }.execute();
    }

    private void showError(Throwable error) {
        status.setText("Operazione interrotta.");
        JOptionPane.showMessageDialog(this, error.getMessage(), TITLE, JOptionPane.ERROR_MESSAGE);
    }

    private static String defaultName(Path path, int maximum) {
        String name = path.getFileName().toString().toUpperCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        name = name.replaceAll("[^A-Z0-9$]", "");
        if (name.isEmpty()) return "FILE";
        return name.substring(0, Math.min(maximum, name.length()));
    }

    private static String safeName(String name) {
        String safe = name.replaceAll("[^A-Za-z0-9$ _-]", "_").strip();
        if (safe.isEmpty() || safe.matches("(?i)CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")) return "DS990-" + safe;
        return safe;
    }

    private static Path withSuffix(Path path, String suffix) {
        String filename = path.getFileName().toString();
        return filename.toLowerCase(Locale.ROOT).endsWith(suffix) ? path : path.resolveSibling(filename + suffix);
    }

    private static final class EntryTable extends AbstractTableModel {
        private static final String[] HEADERS = {"Nome", "Tipo", "Record", "Byte per record"};
        private List<Volume.Entry> entries = List.of();

        void set(List<Volume.Entry> values) {
            entries = values;
            fireTableDataChanged();
        }

        Volume.Entry entry(int row) { return entries.get(row); }
        @Override public int getRowCount() { return entries.size(); }
        @Override public int getColumnCount() { return HEADERS.length; }
        @Override public String getColumnName(int column) { return HEADERS[column]; }
        @Override public Class<?> getColumnClass(int column) { return column > 1 ? Long.class : String.class; }

        @Override public Object getValueAt(int row, int column) {
            Volume.Entry entry = entry(row);
            return switch (column) {
                case 0 -> entry.name();
                case 1 -> entry.type();
                case 2 -> entry.records();
                case 3 -> (long) entry.recordSize();
                default -> throw new IndexOutOfBoundsException(column);
            };
        }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (ReflectiveOperationException | javax.swing.UnsupportedLookAndFeelException ignored) {
                // Il look and feel Java resta disponibile su tutte le piattaforme.
            }
            GestoreFloppy window = new GestoreFloppy();
            window.setVisible(true);
            if (args.length == 1) window.open(Path.of(args[0]));
        });
    }
}
