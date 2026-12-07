package hledjolf.loader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Trees over folders, and over jars and zips without unpacking them. */
public final class Trees {
    /** A file bigger than this isn't read. */
    static final long MAX_BYTES = 8L << 20;

    private Trees() {}

    /** A mod's jar, zip or unpacked folder; a missing one is empty. */
    public static Tree mod(Path file) {
        if (file == null) return EMPTY;
        if (Files.isDirectory(file)) return new Folder(file, false);
        return Files.isRegularFile(file) ? new Zip(file) : EMPTY;
    }

    /** A folder files may be written into; it needn't exist yet. */
    public static Tree folder(Path root) {
        return new Folder(root, true);
    }

    public static final Tree EMPTY = new Tree() {
        @Override
        public List<String> list(String path) {
            return List.of();
        }

        @Override
        public String read(String path) throws IOException {
            throw new IOException("no file " + path);
        }
    };

    /** A tree below a path of another. */
    static Tree under(Tree t, String prefix) {
        return new Tree() {
            @Override
            public List<String> list(String path) throws IOException {
                List<String> out = new ArrayList<>();
                for (String f : t.list(prefix + path)) out.add(f.substring(prefix.length()));
                return out;
            }

            @Override
            public String read(String path) throws IOException {
                return t.read(prefix + path);
            }

            @Override
            public void write(String path, String text) throws IOException {
                t.write(prefix + path, text);
            }

            @Override
            public String show(String path) {
                return t.show(prefix + path);
            }
        };
    }

    private record Folder(Path root, boolean writable) implements Tree {
        private Path at(String path) throws IOException {
            Path p = root.resolve(path).normalize();
            if (!p.startsWith(root.normalize())) throw new IOException("outside the folder: " + path);
            return p;
        }

        @Override
        public List<String> list(String path) throws IOException {
            Path p = at(path);
            if (Files.isRegularFile(p)) return List.of(path);
            if (!Files.isDirectory(p)) return List.of();
            List<String> out = new ArrayList<>();
            try (Stream<Path> s = Files.walk(p)) {
                for (Path f : (Iterable<Path>) s.filter(Files::isRegularFile)::iterator) out.add(root.relativize(f).toString().replace('\\', '/'));
            }
            Collections.sort(out);
            return out;
        }

        @Override
        public String read(String path) throws IOException {
            Path p = at(path);
            if (Files.size(p) > MAX_BYTES) throw new IOException("bigger than " + (MAX_BYTES >> 20) + " MB");
            return Files.readString(p, StandardCharsets.UTF_8);
        }

        @Override
        public void write(String path, String text) throws IOException {
            if (!writable) throw new IOException("read only");
            Path p = at(path);
            Files.createDirectories(p.getParent());
            Path tmp = p.resolveSibling(p.getFileName() + ".new");
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
            }
        }

        @Override
        public String show(String path) {
            return root.resolve(path).toString();
        }
    }

    private record Zip(Path file) implements Tree {
        @Override
        public List<String> list(String path) throws IOException {
            String dir = path.endsWith("/") ? path : path + "/";
            List<String> out = new ArrayList<>();
            try (ZipFile z = new ZipFile(file.toFile())) {
                for (var e = z.entries(); e.hasMoreElements(); ) {
                    ZipEntry x = e.nextElement();
                    if (!x.isDirectory() && (x.getName().equals(path) || x.getName().startsWith(dir))) out.add(x.getName());
                }
            }
            Collections.sort(out);
            return out;
        }

        @Override
        public String read(String path) throws IOException {
            try (ZipFile z = new ZipFile(file.toFile())) {
                ZipEntry e = z.getEntry(path);
                if (e == null) throw new IOException("no file " + path);
                try (InputStream in = z.getInputStream(e)) {
                    byte[] b = in.readNBytes((int) MAX_BYTES + 1);
                    if (b.length > MAX_BYTES) throw new IOException("bigger than " + (MAX_BYTES >> 20) + " MB");
                    return new String(b, StandardCharsets.UTF_8);
                }
            }
        }

        @Override
        public String show(String path) {
            return file.getFileName() + "!/" + path;
        }
    }
}
