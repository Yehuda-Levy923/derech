package com.derech.app;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.HttpURLConnection;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Reads entries of a zip file on a server using range requests. Only the directory and the needed
 * entries are downloaded, and nothing is stored. Broken downloads resume from the same byte.
 */
final class RemoteZip implements GtfsImporter.GtfsSource {
    private final String url;
    final long length;
    final long modifiedAt;
    // Detects a file that changes during the download.
    private final String etag;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final TimetableUpdater.StopSignal stopSignal;

    private static final class Entry {
        long packedSize;
        long size;
        long headerOffset;
        int method;
    }

    static final class RangesUnsupported extends IOException {
        RangesUnsupported() {
            super("the server can't send parts of the file");
        }
    }

    RemoteZip(String url, TimetableUpdater.StopSignal stop) throws IOException {
        this.url = url;
        this.stopSignal = stop;
        HttpURLConnection connection = Http.open(url, 30000);
        try {
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("Range", "bytes=0-0");
            int code = connection.getResponseCode();
            if (code == 200) {
                throw new RangesUnsupported();
            }
            if (code != 206) {
                throw new Http.HttpError(code, 0);
            }
            String contentRange = connection.getHeaderField("Content-Range");
            int slash = contentRange == null ? -1 : contentRange.lastIndexOf('/');
            if (slash < 0) {
                throw new RangesUnsupported();
            }
            try {
                length = Long.parseLong(contentRange.substring(slash + 1).trim());
            } catch (NumberFormatException e) {
                throw new RangesUnsupported();
            }
            modifiedAt = Math.max(0, connection.getLastModified());
            String tag = connection.getHeaderField("ETag");
            etag = tag == null || tag.startsWith("W/") ? connection.getHeaderField("Last-Modified") : tag;
        } finally {
            connection.disconnect();
        }
        readDirectory();
    }

    private static int readU16(byte[] bytes, int at) {
        return (bytes[at] & 255) | (bytes[at + 1] & 255) << 8;
    }

    private static long readU32(byte[] bytes, int at) {
        return (readU16(bytes, at) | (long) readU16(bytes, at + 2) << 16) & 0xffffffffL;
    }

    private static long readU64(byte[] bytes, int at) {
        return readU32(bytes, at) | readU32(bytes, at + 4) << 32;
    }

    private byte[] readRange(long from, long to) throws IOException {
        InputStream in = new RangeStream(from, to);
        try {
            byte[] bytes = Http.read(in, 1 << 24);
            if (bytes.length != to - from + 1) {
                throw new IOException("the download was cut off");
            }
            return bytes;
        } finally {
            in.close();
        }
    }

    private void readDirectory() throws IOException {
        long from = Math.max(0, length - 66000);
        byte[] tail = readRange(from, length - 1);
        int endRecord = tail.length - 22;
        while (endRecord >= 0 && readU32(tail, endRecord) != 0x06054b50L) {
            endRecord--;
        }
        if (endRecord < 0) {
            throw new IOException("the timetable file is damaged");
        }
        int n = readU16(tail, endRecord + 10);
        long size = readU32(tail, endRecord + 12);
        long at = readU32(tail, endRecord + 16);
        if (n == 0xffff || size == 0xffffffffL || at == 0xffffffffL) {
            if (endRecord < 20 || readU32(tail, endRecord - 20) != 0x07064b50L) {
                throw new IOException("the timetable file is damaged");
            }
            long zip64At = readU64(tail, endRecord - 20 + 8);
            byte[] zip64 = readRange(zip64At, zip64At + 55);
            size = readU64(zip64, 40);
            at = readU64(zip64, 48);
        }
        if (size > 1 << 22 || at + size > length) {
            throw new IOException("the timetable file is damaged");
        }
        byte[] directory = at >= from
                ? Arrays.copyOfRange(tail, (int) (at - from), (int) (at - from + size))
                : readRange(at, at + size - 1);
        for (int offset = 0; offset + 46 <= directory.length && readU32(directory, offset) == 0x02014b50L; ) {
            Entry entry = new Entry();
            entry.method = readU16(directory, offset + 10);
            entry.packedSize = readU32(directory, offset + 20);
            entry.size = readU32(directory, offset + 24);
            entry.headerOffset = readU32(directory, offset + 42);
            int nameLength = readU16(directory, offset + 28);
            int extraLength = readU16(directory, offset + 30);
            int commentLength = readU16(directory, offset + 32);
            String name = new String(directory, offset + 46, nameLength, "UTF-8");
            for (int extra = offset + 46 + nameLength, end = extra + extraLength;
                    extra + 4 <= end;
                    extra += 4 + readU16(directory, extra + 2)) {
                if (readU16(directory, extra) == 1) {
                    int field = extra + 4;
                    if (entry.size == 0xffffffffL) {
                        entry.size = readU64(directory, field);
                        field += 8;
                    }
                    if (entry.packedSize == 0xffffffffL) {
                        entry.packedSize = readU64(directory, field);
                        field += 8;
                    }
                    if (entry.headerOffset == 0xffffffffL) {
                        entry.headerOffset = readU64(directory, field);
                    }
                }
            }
            entries.put(name.substring(name.lastIndexOf('/') + 1), entry);
            offset += 46 + nameLength + extraLength + commentLength;
        }
        if (entries.isEmpty()) {
            throw new IOException("the timetable file is damaged");
        }
    }

    @Override
    public long size(String name) {
        Entry entry = entries.get(name);
        return entry == null ? -1 : entry.size;
    }

    long packedSize(String... names) {
        long total = 0;
        for (String name : names) {
            Entry entry = entries.get(name);
            if (entry != null) {
                total += entry.packedSize;
            }
        }
        return total;
    }

    @Override
    public InputStream open(String name) throws IOException {
        Entry entry = entries.get(name);
        if (entry == null) {
            return null;
        }
        byte[] localHeader = readRange(entry.headerOffset, entry.headerOffset + 29);
        if (readU32(localHeader, 0) != 0x04034b50L) {
            throw new IOException("the timetable file is damaged");
        }
        long data = entry.headerOffset + 30 + readU16(localHeader, 26) + readU16(localHeader, 28);
        InputStream raw = new RangeStream(data, data + entry.packedSize - 1);
        if (entry.method == 0) {
            return raw;
        }
        if (entry.method != 8) {
            throw new IOException("the timetable file is packed in an unknown way");
        }
        // Inflater may need an extra byte at the end of the input.
        Inflater inf = new Inflater(true);
        return new InflaterInputStream(
                new SequenceInputStream(raw, new ByteArrayInputStream(new byte[1])), inf, 1 << 16) {
            @Override
            public void close() throws IOException {
                super.close();
                inf.end();
            }
        };
    }

    @Override
    public void close() {}

    /** A range of the file that reconnects when the connection drops. */
    private final class RangeStream extends InputStream {
        private long position;
        private final long end;
        private HttpURLConnection connection;
        private InputStream input;
        private int failures;

        RangeStream(long from, long to) {
            position = from;
            end = to;
        }

        private void connect() throws IOException {
            connection = Http.open(url, 30000);
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("Range", "bytes=" + position + "-" + end);
            if (etag != null) {
                connection.setRequestProperty("If-Range", etag);
            }
            int code = connection.getResponseCode();
            if (code == 200) {
                connection.disconnect();
                connection = null;
                throw new FileChanged();
            }
            if (code != 206) {
                connection.disconnect();
                connection = null;
                throw new Http.HttpError(code, 0);
            }
            input = connection.getInputStream();
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
        }

        @Override
        public int read(byte[] target, int offset, int length) throws IOException {
            if (position > end) {
                return -1;
            }
            while (true) {
                if (stopSignal.isStopped()) {
                    throw new GtfsImporter.Cancelled();
                }
                try {
                    if (input == null) {
                        connect();
                    }
                    int count = input.read(target, offset, (int) Math.min(length, end - position + 1));
                    if (count < 0) {
                        throw new IOException("the download was cut off");
                    }
                    position += count;
                    if (count > 0) {
                        failures = 0;
                    }
                    return count;
                } catch (FileChanged e) {
                    throw new IOException("the timetable was just replaced on the server, try again");
                } catch (IOException e) {
                    close();
                    if (++failures > 6) {
                        throw e;
                    }
                    try {
                        Thread.sleep(1000L * failures * failures);
                    } catch (InterruptedException interrupted) {
                        throw e;
                    }
                }
            }
        }

        @Override
        public void close() throws IOException {
            input = null;
            if (connection != null) {
                connection.disconnect();
                connection = null;
            }
        }
    }

    private static final class FileChanged extends IOException {}
}
