package com.example.openradiofm.ui.main;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Base64;
import java.util.Date;
import java.util.zip.GZIPInputStream;

public class LogUploadTest {
    @Test public void fileNameIsSafeInAUrl() {
        String n = LogUpload.fileName(new Date(0), "c0d611d-dirty /x");
        assertTrue(n, n.matches("\\d{4}-\\d\\d-\\d\\d_\\d{6}_c0d611d-dirtyx\\.txt\\.gz"));
        assertTrue(LogUpload.fileName(new Date(0), null).matches("\\d{4}-\\d\\d-\\d\\d_\\d{6}\\.txt\\.gz"));
    }

    @Test public void base64LengthMatchesTheEncoder() {
        for (int n = 0; n < 50; n++) {
            assertEquals(Base64.getEncoder().encode(new byte[n]).length, LogUpload.base64Length(n));
        }
    }

    @Test public void packJoinsOldThenCurrentAndSkipsMissing() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("logupload").toFile();
        File old = new File(dir, "old.txt"), cur = new File(dir, "cur.txt"), gz = new File(dir, "out.gz");
        try (FileOutputStream o = new FileOutputStream(old)) { o.write("first\n".getBytes()); }
        try (FileOutputStream o = new FileOutputStream(cur)) { o.write("second\n".getBytes()); }
        assertEquals(13, LogUpload.pack(gz, old, new File(dir, "missing.txt"), cur));
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (InputStream in = new GZIPInputStream(new FileInputStream(gz))) {
            int c;
            while ((c = in.read()) >= 0) b.write(c);
        }
        assertEquals("first\nsecond\n", b.toString());
        assertEquals(0, LogUpload.pack(gz, new File(dir, "missing.txt")));
    }

    @Test public void sizesReadWell() {
        assertEquals("1 KB", LogUpload.size(10));
        assertEquals("412 KB", LogUpload.size(412_300));
        assertEquals("1.5 MB", LogUpload.size(1_500_000));
    }
}
