/* Command-line and filesystem entry point for installing the bundled Codex MCP server.
 * Installation is side-effect-free until explicitly requested and does not require MCP configuration. */
package io.github.bsorrentino.codexmcp;

import java.io.IOException;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

/**
 * Installs the Node MCP bundle into the current user's Codex MCP directory.
 *
 * <p>The JAR owns the bundled JavaScript distribution and replaces the installed copy only when
 * the {@code -install-codex-mcp} command is invoked. The installed layout is stable for clients:
 * {@code ~/.codex-mcp/dist/index.js}.
 *
 * <p><b>Thread safety:</b> Installation methods may be called concurrently; repeated calls must
 * leave one valid copy at the destination.
 * <b>Lifecycle:</b> Installation writes under the current user's home directory and does not start Node.
 */
public final class CodexMcpInstaller {
    /** Classpath directory containing all files in the Node MCP distribution. */
    private static final String BUNDLE_RESOURCE = "/codex-mcp/dist";
    /** Installed JavaScript entry point relative to {@link #getInstallDirectory()}. */
    public static final String SERVER_RELATIVE_PATH = "dist/index.js";
    /** POSIX mode used by the assembly descriptor for bundled executable tools. */
    private static final Set<PosixFilePermission> EXECUTABLE_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE,
            PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_EXECUTE,
            PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_EXECUTE);

    /** Prevents instantiation of this command-line utility. */
    private CodexMcpInstaller() { }

    /**
     * Installs when explicitly requested and otherwise prints executable JAR usage.
     * @param args command arguments; exactly {@code -install-codex-mcp} invokes installation
     * @throws IOException if the destination cannot be created or the bundle cannot be copied
     * @throws IllegalArgumentException if an unknown argument is supplied
     */
    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            System.out.print("""
                    Usage:
                      java -jar <java-client-name>.jar install-codex-mcp
                    """);
            return;
        }
        if (args.length != 1 || !"install-codex-mcp".equals(args[0])) {
            throw new IllegalArgumentException("Unknown argument. Use install-codex-mcp.");
        }

        Path installDirectory = getInstallDirectory();
        Path installed = install(installDirectory);

        System.out.printf("""
        Codex MCP installed at %s
        Server command: node %s
        """, installDirectory, installed);
    }

    /**
     * Returns the stable per-user installation directory.
     * @return normalized {@code ~/.codex-mcp}; the directory is not created by this method
     */
    public static Path getInstallDirectory() {
        return Path.of(System.getProperty("user.home"),
                ".codex-mcp")
                .toAbsolutePath()
                .normalize();
    }

    /**
     * Copies the JAR-bundled MCP server below the current user's home directory.
     *
     * <p>Copies every bundle file with its available attributes, preserving subdirectories and replacing existing files.
     * Supports both unpacked classpath directories and JAR resources. Writes the module package
     * metadata alongside the installed distribution; callers must avoid modifying it during installation.
     *
     * @return absolute installed server entry-point path
     * @throws IOException if the resource location cannot be read or directories or files cannot be written
     * @throws IllegalStateException if the executable JAR has no bundled server resource
     */
    public static Path install( Path installDirectory) throws IOException {
        final var serverDirectory = installDirectory.resolve("dist");

        // Resolve the bundle directory before copying its contents into the installed distribution.
        final var bundle = CodexMcpInstaller.class.getResource(BUNDLE_RESOURCE);
        if (bundle == null) {
            throw new IllegalStateException("Missing bundled Codex MCP resource: " + BUNDLE_RESOURCE);
        }
        try {
            // A private ZIP filesystem keeps concurrent installations from sharing a closeable handle.
            if (bundle.openConnection() instanceof JarURLConnection connection) {
                try (var fileSystem = FileSystems.newFileSystem(Path.of(connection.getJarFileURL().toURI()))) {
                    copyDirectory(fileSystem.getPath(BUNDLE_RESOURCE), serverDirectory);
                }
            } else {
                // Development builds expose resources directly as filesystem directories.
                copyDirectory(Path.of(bundle.toURI()), serverDirectory);
            }
        } catch (URISyntaxException e) {
            throw new IOException("Invalid bundled Codex MCP resource location: " + bundle, e);
        }

        // Declare ESM semantics for the copied JavaScript without changing any bundled files.
        final var packageJson = installDirectory.resolve("package.json");
        Files.writeString(packageJson, """
                {
                  "type": "module",
                  "private": true
                }
                """, StandardCharsets.UTF_8);
        return installDirectory.resolve(SERVER_RELATIVE_PATH).toAbsolutePath().normalize();
    }

    /**
     * Copies a resource directory tree, retaining its relative layout and available file attributes.
     *
     * <p>The source may belong to a ZIP filesystem; it must remain open until this method returns.
     * Destination files are written directly, so readers may observe an installation in progress.
     * File attributes such as executable permissions are copied when supported by both filesystems.
     *
     * @param source non-null, existing bundle directory
     * @param destination non-null installation directory, created if absent
     * @throws IOException if traversal, directory creation, or copying fails
     */
    static void copyDirectory(Path source, Path destination) throws IOException {
        // Close the traversal stream promptly, including when a copy fails.
        try (var paths = Files.walk(source)) {
            for (var iterator = paths.iterator(); iterator.hasNext();) {
                final var path = iterator.next();
                // Resolve text rather than a Path because source and destination may use different providers.
                final var target = destination.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(target);
                } else {
                    // Copy available attributes, then restore executable bits when the source is a ZIP entry.
                    Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                    if (isExecutableBundleResource(source.relativize(path))
                            && Files.getFileAttributeView(path, PosixFileAttributeView.class) == null) {
                        // ZIP resources have no POSIX view, so restore the mode recorded by the assembly descriptor.
                        markExecutable(target);
                    }
                }
            }
        }
    }

    /**
     * Identifies packaged tools by the directories used for executables in the bundled npm dependencies.
     *
     * @param relativePath file path relative to the MCP distribution root
     * @return true when the file is below a {@code bin} or {@code codex-path} directory
     */
    private static boolean isExecutableBundleResource(Path relativePath) {
        for (var parent = relativePath.getParent(); parent != null; parent = parent.getParent()) {
            var directory = parent.getFileName().toString();
            if ("bin".equals(directory) || "codex-path".equals(directory)) {
                return true; // These dependency directories contain the packaged tools that must remain runnable.
            }
        }
        return false; // Files outside the dependency executable directories retain their copied mode.
    }

    /**
     * Restores the assembly's executable mode when a ZIP filesystem discarded its stored permission bits.
     *
     * @param target copied bundle file whose intended POSIX mode is 0755
     * @throws IOException if permissions cannot be updated
     */
    private static void markExecutable(Path target) throws IOException {
        // A non-POSIX destination has no executable mode to preserve.
        if (Files.getFileAttributeView(target, PosixFileAttributeView.class) == null) {
            return;
        }

        // The archive marks these entries 0755; ZIP filesystem copies otherwise default to non-executable files.
        Files.setPosixFilePermissions(target, EXECUTABLE_PERMISSIONS);
    }
}
