package vn.yourhrm.saas.internal.application.reporting;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A finished export in a temporary file. {@link #open()} streams it to the response and deletes the file when the
 * stream is closed; {@link #discard()} deletes it without reading.
 *
 * @param rows   data rows written
 * @param sha256 checksum of the file
 */
public record ExportFile(Path path, String fileName, String mediaType, long size, int rows, String sha256) {

    public InputStream open() {
        try {
            return new FilterInputStream(Files.newInputStream(path)) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        Files.deleteIfExists(path);
                    }
                }
            };
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public byte[] readAndDiscard() {
        try (InputStream in = open()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void discard() {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // the temporary directory is cleaned by the OS
        }
    }
}
