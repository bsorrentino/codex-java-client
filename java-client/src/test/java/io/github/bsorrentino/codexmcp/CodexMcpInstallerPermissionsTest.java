/* Verifies MCP bundle installation behavior using temporary files only.
 * Tests do not launch the server, access the network, or modify the user's Codex directory. */
package io.github.bsorrentino.codexmcp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Covers permission preservation at the filesystem-copy boundary used for JAR installation. */
class CodexMcpInstallerPermissionsTest {
    @TempDir
    Path temporaryDirectory;

    /**
     * Preserves the source executable mode when the host filesystem supports POSIX permissions.
     *
     * @throws IOException if creating the fixture, changing its mode, or copying it fails
     */
    @Test
    void preservesExecutablePermissions() throws IOException {
        // Build an isolated source tree so the test cannot alter project files or a real installation.
        var sourceDirectory = temporaryDirectory.resolve("source");
        var destinationDirectory = temporaryDirectory.resolve("installed");
        Files.createDirectories(sourceDirectory);
        var sourceExecutable = sourceDirectory.resolve("codex");
        Files.writeString(sourceExecutable, "fixture");

        // Windows filesystems may not expose POSIX permission attributes.
        assumeTrue(Files.getFileAttributeView(sourceExecutable, PosixFileAttributeView.class) != null);
        Set<PosixFilePermission> sourcePermissions = PosixFilePermissions.fromString("rwxr-x--x");
        Files.setPosixFilePermissions(sourceExecutable, sourcePermissions); // Mode 0751 exercises non-default executable bits.

        // The installer uses this same tree-copy operation for filesystem and JAR-backed resources.
        CodexMcpInstaller.copyDirectory(sourceDirectory, destinationDirectory);

        assertEquals(sourcePermissions,
                Files.getPosixFilePermissions(destinationDirectory.resolve("codex")));
    }
}
