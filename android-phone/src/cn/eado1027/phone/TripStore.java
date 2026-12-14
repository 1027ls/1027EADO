package cn.eado1027.phone;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

/**
 * App-private, atomic local trips, Java 8 / Android API 26+.
 * All operations do disk I/O and belong on a worker, not the UI thread.
 * A successful import means the record and its directory entry were synced;
 * only THEN may a sync client ACK the exact received GPX SHA-256 to the car.
 * This store never sends an ACK, accesses the network, or deletes a car trip.
 */
public final class TripStore {
    public static final String SOURCE_CAR = "car";
    public static final String SOURCE_PHONE = "phone";
    public static final String SOURCE_IMPORTED = "imported";
    public static final int MAX_GPX_BYTES = 8 * 1024 * 1024;
    public static final int MAX_POINTS = 100_000;

    private static final int MAGIC = 0x45415450; // EATP
    private static final int VERSION = 1;
    private static final int MAX_RECORD_BYTES = MAX_GPX_BYTES + 4096;
    private static final long MAX_TIME = 253_402_300_799_999L;
    private static final long PHONE_GAP_MS = 90_000L;
    private static final String NS_11 = "http://www.topografix.com/GPX/1/1";
    private static final String NS_10 = "http://www.topografix.com/GPX/1/0";
    private static final Pattern ID = Pattern.compile("(?:car|phone|imported)-[0-9a-f]{64}");
    private static final Pattern DOCTYPE = Pattern.compile("<!\\s*DOCTYPE", Pattern.CASE_INSENSITIVE);
    private static final Object LOCK = new Object();
    private final File directory;

    public static final class Point {
        public final double latitude;
        public final double longitude;
        public final long timeMillis;
        /** Do not draw or add distance from the previous point across this boundary. */
        public final boolean segmentStart;

        public Point(double latitude, double longitude, long timeMillis) {
            this(latitude, longitude, timeMillis, false);
        }

        public Point(double latitude, double longitude, long timeMillis, boolean segmentStart) {
            this.latitude = latitude;
            this.longitude = longitude;
            this.timeMillis = timeMillis;
            this.segmentStart = segmentStart;
        }
    }

    public static final class Trip {
        public final String id;
        public final String name;
        public final String source;
        public final long startedAtMs;
        public final long endedAtMs;
        public final double distanceMeters;
        public final List<Point> points;
        /** SHA-256 of the exact original GET/import bytes, suitable for the existing ACK protocol. */
        public final String gpxSha256;

        private Trip(String id, String name, String source, List<Point> points, String sha) {
            this.id = id;
            this.name = name;
            this.source = source;
            this.points = Collections.unmodifiableList(new ArrayList<Point>(points));
            this.startedAtMs = points.get(0).timeMillis;
            this.endedAtMs = points.get(points.size() - 1).timeMillis;
            this.gpxSha256 = sha;
            double distance = 0;
            for (int i = 1; i < points.size(); i++) {
                if (!points.get(i).segmentStart) distance += meters(points.get(i - 1), points.get(i));
            }
            this.distanceMeters = distance;
        }
    }

    public TripStore(Context context) throws IOException {
        this(new File(requireContext(context).getFilesDir(), "trips-v1"));
    }

    // Same implementation, accessible to package-local host tests without Android app storage.
    TripStore(File directory) throws IOException {
        this.directory = directory;
        synchronized (LOCK) {
            Files.createDirectories(directory.toPath());
            if (!directory.isDirectory()) throw new IOException("Trip directory unavailable");
            syncDirectory(directory);
            if (directory.getParentFile() != null) syncDirectory(directory.getParentFile());
        }
    }

    public List<Trip> list() throws IOException {
        synchronized (LOCK) {
            File[] files = directory.listFiles();
            if (files == null) throw new IOException("Cannot read trip directory");
            ArrayList<Trip> result = new ArrayList<Trip>();
            for (File file : files) {
                String name = file.getName();
                if (name.endsWith(".trip") && validId(name.substring(0, name.length() - 5))) {
                    result.add(read(file, name.substring(0, name.length() - 5)).trip);
                }
            }
            Collections.sort(result, new Comparator<Trip>() {
                @Override public int compare(Trip a, Trip b) {
                    int time = Long.compare(b.startedAtMs, a.startedAtMs);
                    return time != 0 ? time : a.id.compareTo(b.id);
                }
            });
            return Collections.unmodifiableList(result);
        }
    }

    /** Returns null only when the requested ID is absent/invalid; corrupt records throw. */
    public Trip get(String id) throws IOException {
        synchronized (LOCK) {
            if (!validId(id)) return null;
            File file = file(id);
            return Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS) ? read(file, id).trip : null;
        }
    }

    /**
     * Same source + exact GPX bytes has the same stable ID regardless of filename.
     * Source is normalized to the three public constants. No malformed point is
     * silently omitted: empty/one-point GPX, missing time, or invalid coordinates fail.
     */
    public Trip importGpx(byte[] bytes, String name, String source) throws IOException {
        String origin = normalizeSource(source);
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_GPX_BYTES)
            throw new IOException("GPX must be 1.." + MAX_GPX_BYTES + " bytes");
        byte[] snapshot = bytes.clone();
        Parsed parsed = parse(snapshot);
        String sha = sha256(snapshot);
        String id = origin + "-" + sha;
        String title = cleanName(name);
        if (title.isEmpty()) title = cleanName(parsed.name);
        if (title.isEmpty()) title = (SOURCE_PHONE.equals(origin) ? "手机行程 " : "行程 ")
                + Instant.ofEpochMilli(parsed.points.get(0).timeMillis).toString();
        synchronized (LOCK) {
            File target = file(id);
            if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                Record existing = read(target, id);
                // A previous attempt can have renamed successfully but failed its directory sync.
                syncFile(target);
                syncDirectory(directory);
                return existing.trip;
            }
            File temporary = File.createTempFile(".trip-", ".tmp", directory);
            try {
                try (FileOutputStream raw = new FileOutputStream(temporary);
                     DataOutputStream output = new DataOutputStream(raw)) {
                    output.writeInt(MAGIC);
                    output.writeInt(VERSION);
                    output.writeUTF(origin);
                    output.writeUTF(title);
                    output.writeInt(snapshot.length);
                    output.write(snapshot);
                    output.flush();
                    raw.getFD().sync();
                }
                // Same filesystem; failure is explicit rather than falling back to non-atomic copy.
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
                syncDirectory(directory);
                return new Trip(id, title, origin, parsed.points, sha);
            } finally {
                Files.deleteIfExists(temporary.toPath());
            }
        }
    }

    /** Deterministic GPX makes replaying an identical phone journal idempotent. */
    public Trip savePhoneTrip(List<Point> points) throws IOException {
        List<Point> checked = validatePhone(points);
        StringBuilder xml = new StringBuilder(Math.min(MAX_GPX_BYTES, checked.size() * 115 + 256));
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<gpx version=\"1.1\" creator=\"1027EADO Android\" xmlns=\"")
                .append(NS_11).append("\"><trk><trkseg>\n");
        for (int i = 0; i < checked.size(); i++) {
            Point point = checked.get(i);
            if (i > 0 && point.segmentStart) xml.append("</trkseg><trkseg>\n");
            xml.append("<trkpt lat=\"").append(decimal(point.latitude))
                    .append("\" lon=\"").append(decimal(point.longitude == 180 ? -180 : point.longitude))
                    .append("\"><time>").append(Instant.ofEpochMilli(point.timeMillis).toString())
                    .append("</time></trkpt>\n");
            if (xml.length() > MAX_GPX_BYTES) throw new IOException("Phone trip exceeds GPX size limit");
        }
        xml.append("</trkseg></trk></gpx>\n");
        return importGpx(xml.toString().getBytes(StandardCharsets.UTF_8), "", SOURCE_PHONE);
    }

    public boolean delete(String id) throws IOException {
        synchronized (LOCK) {
            if (!validId(id)) return false;
            boolean removed = Files.deleteIfExists(file(id).toPath());
            if (removed) syncDirectory(directory);
            return removed;
        }
    }

    /** Exact import bytes, not re-serialized points; no loss of segment/extension metadata. */
    public byte[] exportGpx(String id) throws IOException {
        synchronized (LOCK) {
            if (!validId(id) || !Files.exists(file(id).toPath(), LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Trip not found");
            return read(file(id), id).gpx;
        }
    }

    private Record read(File file, String expectedId) throws IOException {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)
                || file.length() <= 0 || file.length() > MAX_RECORD_BYTES)
            throw new IOException("Invalid trip record");
        try (DataInputStream input = new DataInputStream(new FileInputStream(file))) {
            if (input.readInt() != MAGIC || input.readInt() != VERSION) throw new IOException("Unknown trip record");
            String source = normalizeSource(input.readUTF());
            String name = input.readUTF();
            if (name.length() > 240) throw new IOException("Invalid trip title");
            int length = input.readInt();
            if (length <= 0 || length > MAX_GPX_BYTES) throw new IOException("Invalid stored GPX length");
            byte[] bytes = new byte[length];
            input.readFully(bytes);
            if (input.read() != -1) throw new IOException("Unexpected trip record data");
            String sha = sha256(bytes);
            if (!(source + "-" + sha).equals(expectedId)) throw new IOException("Trip integrity check failed");
            return new Record(new Trip(expectedId, name, source, parse(bytes).points, sha), bytes);
        }
    }

    private static Parsed parse(byte[] bytes) throws IOException {
        final String xml;
        try {
            String decoded = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            xml = decoded.startsWith("\uFEFF") ? decoded.substring(1) : decoded;
        } catch (CharacterCodingException badUtf8) {
            throw new IOException("GPX must be valid UTF-8", badUtf8);
        }
        // XML's DOCTYPE keyword cannot be escaped. Reject it before the XML parser
        // sees any input, independently of optional parser feature support on OEMs.
        if (DOCTYPE.matcher(xml).find()) throw new IOException("GPX DOCTYPE is forbidden");
        GpxHandler handler = new GpxHandler();
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            XMLReader reader = factory.newSAXParser().getXMLReader();
            feature(reader, "http://xml.org/sax/features/external-general-entities", false);
            feature(reader, "http://xml.org/sax/features/external-parameter-entities", false);
            feature(reader, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            feature(reader, "http://apache.org/xml/features/disallow-doctype-decl", true);
            reader.setEntityResolver((publicId, systemId) -> { throw new SAXException("External entities forbidden"); });
            reader.setContentHandler(handler);
            reader.setErrorHandler(handler);
            reader.parse(new InputSource(new StringReader(xml)));
        } catch (ParserConfigurationException | SAXException | RuntimeException malformed) {
            throw new IOException("Invalid GPX: " + safeError(malformed), malformed);
        }
        if (!handler.rootSeen || handler.points.size() < 2) throw new IOException("GPX needs at least two timed points");
        return new Parsed(handler.points, handler.name);
    }

    private static final class GpxHandler extends DefaultHandler {
        final ArrayList<Point> points = new ArrayList<Point>();
        final ArrayList<String> path = new ArrayList<String>();
        final StringBuilder text = new StringBuilder();
        String namespace = "", name = "";
        boolean rootSeen, newSegment = true, inPoint;
        int pointDepth, timeDepth, nameDepth, elements;
        double latitude, longitude;
        long time = -1;

        @Override public void startElement(String uri, String local, String qualified, Attributes attributes) throws SAXException {
            if (++elements > MAX_POINTS * 12 + 10000 || path.size() >= 32) fail("GPX structure limit");
            String tag = local.isEmpty() ? qualified : local;
            path.add(namespace.equals(uri) ? tag : "");
            int depth = path.size();
            if (depth == 1) {
                if (!"gpx".equals(tag) || !(uri.isEmpty() || NS_11.equals(uri) || NS_10.equals(uri))) fail("GPX root required");
                namespace = uri;
                path.set(0, "gpx");
                rootSeen = true;
            }
            if (timeDepth != 0 && depth > timeDepth) fail("Nested point time is invalid");
            if (!namespace.equals(uri)) return;
            if (depth == 2 && ("trk".equals(tag) || "rte".equals(tag))) newSegment = true;
            if (depth == 3 && "trkseg".equals(tag) && "trk".equals(path.get(1))) newSegment = true;
            boolean trackPoint = depth == 4 && "trkpt".equals(tag) && "trkseg".equals(path.get(2)) && "trk".equals(path.get(1));
            boolean routePoint = depth == 3 && "rtept".equals(tag) && "rte".equals(path.get(1));
            if (trackPoint || routePoint) {
                if (points.size() >= MAX_POINTS) fail("Too many GPX points");
                try {
                    latitude = Double.parseDouble(attributes.getValue("lat"));
                    longitude = Double.parseDouble(attributes.getValue("lon"));
                } catch (RuntimeException missing) { fail("Point coordinates required"); }
                if (!validCoordinates(latitude, longitude)) fail("Invalid point coordinates");
                inPoint = true;
                pointDepth = depth;
                time = -1;
            } else if (inPoint && depth == pointDepth + 1 && "time".equals(tag)) {
                if (time >= 0 || timeDepth != 0) fail("Duplicate point time");
                timeDepth = depth;
                text.setLength(0);
            } else if (depth == 3 && "name".equals(tag) && ("trk".equals(path.get(1)) || "rte".equals(path.get(1))) && name.isEmpty()) {
                nameDepth = depth;
                text.setLength(0);
            }
        }

        @Override public void characters(char[] chars, int start, int length) throws SAXException {
            if (timeDepth != 0 || nameDepth != 0) {
                if (text.length() + length > 1024) fail("GPX text field too long");
                text.append(chars, start, length);
            }
        }

        @Override public void endElement(String uri, String local, String qualified) throws SAXException {
            int depth = path.size();
            if (namespace.equals(uri)) {
                if (timeDepth == depth) {
                    try { time = OffsetDateTime.parse(text.toString().trim(), DateTimeFormatter.ISO_DATE_TIME).toInstant().toEpochMilli(); }
                    catch (DateTimeParseException | ArithmeticException invalid) { fail("Invalid point time"); }
                    if (time <= 0 || time > MAX_TIME) fail("Point time outside supported range");
                    timeDepth = 0;
                }
                if (nameDepth == depth) { name = cleanName(text.toString()); nameDepth = 0; }
                if (inPoint && pointDepth == depth) {
                    if (time <= 0) fail("Every point needs a time");
                    if (!points.isEmpty() && time <= points.get(points.size() - 1).timeMillis) fail("Point times must increase");
                    points.add(new Point(latitude, longitude, time, newSegment || points.isEmpty()));
                    newSegment = false;
                    inPoint = false;
                }
            }
            path.remove(depth - 1);
        }

        @Override public void error(org.xml.sax.SAXParseException error) throws SAXException { throw error; }
        @Override public void fatalError(org.xml.sax.SAXParseException error) throws SAXException { throw error; }
        private static void fail(String message) throws SAXException { throw new SAXException(message); }
    }

    private static List<Point> validatePhone(List<Point> input) throws IOException {
        if (input == null || input.size() > MAX_POINTS) throw new IOException("Invalid phone point count");
        ArrayList<Point> result = new ArrayList<Point>();
        for (Point point : input) {
            if (point == null || !validCoordinates(point.latitude, point.longitude) || point.timeMillis <= 0 || point.timeMillis > MAX_TIME)
                throw new IOException("Invalid phone point");
            Point previous = result.isEmpty() ? null : result.get(result.size() - 1);
            if (previous != null && point.timeMillis == previous.timeMillis && point.latitude == previous.latitude && point.longitude == previous.longitude) continue;
            if (previous != null && point.timeMillis <= previous.timeMillis) throw new IOException("Phone point times must increase");
            result.add(new Point(point.latitude, point.longitude, point.timeMillis, previous == null || point.segmentStart || point.timeMillis - previous.timeMillis > PHONE_GAP_MS));
        }
        if (result.size() < 2) throw new IOException("Phone trip needs at least two points");
        return result;
    }

    private static void feature(XMLReader reader, String name, boolean enabled) {
        try { reader.setFeature(name, enabled); }
        catch (SAXException unsupported) { /* DOCTYPE preflight + rejecting resolver remain mandatory. */ }
    }
    private static boolean validCoordinates(double lat, double lon) {
        return !Double.isNaN(lat) && !Double.isInfinite(lat) && !Double.isNaN(lon) && !Double.isInfinite(lon)
                && lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180;
    }
    private static double meters(Point a, Point b) {
        double lat = Math.toRadians(b.latitude - a.latitude), lon = Math.toRadians(b.longitude - a.longitude);
        double h = Math.sin(lat / 2) * Math.sin(lat / 2) + Math.cos(Math.toRadians(a.latitude))
                * Math.cos(Math.toRadians(b.latitude)) * Math.sin(lon / 2) * Math.sin(lon / 2);
        return 12_742_017.6 * Math.asin(Math.sqrt(Math.max(0, Math.min(1, h))));
    }
    private static String decimal(double value) { return java.math.BigDecimal.valueOf(value).toPlainString(); }
    private static String cleanName(String name) {
        if (name == null) return "";
        String value = name.replaceAll("[\\p{Cntrl}]", " ").trim();
        return value.length() <= 240 ? value : value.substring(0, 240);
    }
    private static String normalizeSource(String source) throws IOException {
        String value = source == null ? "" : source.trim().toLowerCase(Locale.ROOT);
        if (!(SOURCE_CAR.equals(value) || SOURCE_PHONE.equals(value) || SOURCE_IMPORTED.equals(value))) throw new IOException("Unknown trip source");
        return value;
    }
    private static String sha256(byte[] bytes) throws IOException {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder result = new StringBuilder(64);
            for (byte value : hash) { int v = value & 255; result.append(Character.forDigit(v >>> 4, 16)).append(Character.forDigit(v & 15, 16)); }
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new IOException("SHA-256 unavailable", impossible); }
    }
    private static String safeError(Exception error) {
        return error instanceof SAXException && error.getMessage() != null ? error.getMessage() : "malformed document";
    }
    private static Context requireContext(Context context) {
        if (context == null) throw new IllegalArgumentException("context required");
        Context app = context.getApplicationContext();
        return app == null ? context : app;
    }
    private static boolean validId(String id) { return id != null && ID.matcher(id).matches(); }
    private File file(String id) { return new File(directory, id + ".trip"); }
    private static void syncFile(File file) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file, true)) { output.getFD().sync(); }
    }
    private static void syncDirectory(File directory) throws IOException {
        FileDescriptor fd = null;
        try {
            fd = Os.open(directory.getAbsolutePath(), OsConstants.O_RDONLY, 0);
            Os.fsync(fd);
        } catch (ErrnoException failure) { throw new IOException("Cannot sync trip directory", failure); }
        finally { if (fd != null) try { Os.close(fd); } catch (ErrnoException ignored) { } }
    }
    private static final class Parsed {
        final List<Point> points;
        final String name;
        Parsed(List<Point> points, String name) { this.points = points; this.name = name; }
    }
    private static final class Record {
        final Trip trip;
        final byte[] gpx;
        Record(Trip trip, byte[] gpx) { this.trip = trip; this.gpx = gpx; }
    }
}
