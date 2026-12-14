package cn.eado1027.track;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;

public final class TripStoreTest {
    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("eado-trip-store-test-");
        directory.toFile().deleteOnExit();
        TripStore store = new TripStore(directory.toFile());
        long time = 1_700_000_000_000L;
        check(store.list().length == 0, "initially empty");
        store.flushPending();
        check(!store.isOpen() && store.list().length == 0, "flush without a journal is a no-op");
        store.begin(time);
        store.append(10.00010, 20.00010, time);
        store.append(10, 19, time);
        store.append(10.00040, 20.00120, time + 4000);
        store.append(Double.NaN, 20.00120, time + 5000);
        store.checkpoint();
        store.append(10.00060, 20.00200, time + 100000);
        store.flushPending();
        store.flushPending();
        check(store.isOpen(), "flush does not end the active trip");
        check(store.list().length == 0, "active journal is not listed");
        store.finish();
        File[] files = store.list();
        check(files.length == 1 && !store.isOpen(), "finished file is listed");
        files[0].deleteOnExit();
        verify(files[0], 3, 2);
        String xml = new String(Files.readAllBytes(files[0].toPath()), StandardCharsets.UTF_8);
        check(xml.contains("2023-11-14T22:13:20.000Z") && !xml.contains("lon=\"19.0\""), "UTC time and duplicate filter");

        store.begin(time + 200_000);
        store.append(10.00010, 20.00010, time + 200_000);
        store.finish();
        check(store.list().length == 1, "one fix is not a recorded trip");

        Path interrupted = directory.resolve("trip-" + (time + 300_000) + ".journal");
        Files.write(interrupted, ((time + 300_000) + ",10.00060,20.00200;\n"
                + (time + 301_000) + ",10.04424,20.52810;\n"
                + (time + 302_000) + ",10.04425,20.").getBytes(StandardCharsets.US_ASCII));
        store.recover();
        check(!Files.exists(interrupted) && store.list().length == 2, "recover interrupted trip");
        File recovered = directory.resolve("trip-" + (time + 300_000) + ".gpx").toFile();
        recovered.deleteOnExit();
        check(store.list()[0].equals(recovered), "latest trip first");
        verify(recovered, 2, 1);
        store.recover();
        check(store.list().length == 2, "recovery is idempotent");

        Path other = Files.createTempFile("eado-deletion-boundary-", ".gpx");
        other.toFile().deleteOnExit();
        Path alias = directory.resolve("trip-10.gpx");
        Files.createSymbolicLink(alias, other);
        alias.toFile().deleteOnExit();
        Path unrelated = directory.resolve("trip-not-a-record.gpx");
        Files.createFile(unrelated).toFile().deleteOnExit();
        Path directoryNamedTrip = Files.createDirectory(directory.resolve("trip-11.gpx"));
        directoryNamedTrip.toFile().deleteOnExit();
        check(!store.deleteCompleted("../" + other.getFileName()) && Files.exists(other), "outside path is never removed");
        check(!store.deleteCompleted(alias.getFileName().toString()) && Files.exists(alias) && Files.exists(other), "aliases are not deleted or followed");
        check(!store.deleteCompleted(unrelated.getFileName().toString()) && Files.exists(unrelated), "unrecognized name is not deleted");
        check(!store.deleteCompleted(directoryNamedTrip.getFileName().toString()) && Files.isDirectory(directoryNamedTrip), "directories are not treated as trips");

        Path awaitingRecovery = Files.createFile(directory.resolve(recovered.getName().replace(".gpx", ".journal")));
        awaitingRecovery.toFile().deleteOnExit();
        check(!store.deleteCompleted(recovered.getName()) && recovered.isFile(), "GPX with an uncommitted journal is not deleted");
        Files.delete(awaitingRecovery);
        check(store.deleteCompleted(recovered.getName()) && !recovered.exists(), "selected finalized file is removed");
        check(!store.deleteCompleted(recovered.getName()) && files[0].isFile(), "missing record does not remove any other file");

        long current = time + 400_000;
        store.begin(current);
        store.append(10.00010, 20.00010, current);
        String activeJournal = "trip-" + current + ".journal";
        check(!store.deleteCompleted(activeJournal) && Files.isRegularFile(directory.resolve(activeJournal)), "active record survives deletion");
        store.append(10.00040, 20.00120, current + 4000);
        store.finish();
        File currentGpx = directory.resolve("trip-" + current + ".gpx").toFile();
        currentGpx.deleteOnExit();
        verify(currentGpx, 2, 1);
        String currentHash = sha(currentGpx);
        check(store.acknowledgeCompleted(currentGpx.getName(), repeat('0', 64), 8 * 1024 * 1024)
                == TripStore.Acknowledgement.HASH_MISMATCH && currentGpx.isFile(), "wrong saved-content receipt never deletes");
        check(store.acknowledgeCompleted(currentGpx.getName(), currentHash, 1)
                == TripStore.Acknowledgement.NOT_READY && currentGpx.isFile(), "oversized acknowledged file remains");
        check(store.acknowledgeCompleted("../" + other.getFileName(), currentHash, 8 * 1024 * 1024)
                == TripStore.Acknowledgement.NOT_READY && Files.exists(other), "ACK cannot traverse directories");
        check(store.acknowledgeCompleted(alias.getFileName().toString(), currentHash, 8 * 1024 * 1024)
                == TripStore.Acknowledgement.NOT_READY && Files.exists(alias) && Files.exists(other), "ACK cannot follow aliases");
        check(store.acknowledgeCompleted(directoryNamedTrip.getFileName().toString(), currentHash, 8 * 1024 * 1024)
                == TripStore.Acknowledgement.NOT_READY, "ACK cannot remove a directory");
        Path pendingTemp = directory.resolve(currentGpx.getName() + ".tmp");
        Files.createFile(pendingTemp).toFile().deleteOnExit();
        check(store.acknowledgeCompleted(currentGpx.getName(), currentHash, 8 * 1024 * 1024)
                == TripStore.Acknowledgement.NOT_READY && currentGpx.isFile(), "publishing GPX is not deletable");
        Files.delete(pendingTemp);
        Path pendingJournal = directory.resolve(currentGpx.getName().replace(".gpx", ".journal"));
        Files.createFile(pendingJournal).toFile().deleteOnExit();
        check(store.acknowledgeCompleted(currentGpx.getName(), currentHash, 8 * 1024 * 1024)
                == TripStore.Acknowledgement.NOT_READY && currentGpx.isFile(), "journal-backed GPX is not deletable");
        Files.delete(pendingJournal);
        Files.write(currentGpx.toPath(), (new String(Files.readAllBytes(currentGpx.toPath()), StandardCharsets.UTF_8) + "\n")
                .getBytes(StandardCharsets.UTF_8));
        check(store.acknowledgeCompleted(currentGpx.getName(), currentHash, 8 * 1024 * 1024)
                == TripStore.Acknowledgement.HASH_MISMATCH && currentGpx.isFile(), "same filename with changed bytes is retained");
        check(store.acknowledgeCompleted(currentGpx.getName(), sha(currentGpx), 8 * 1024 * 1024)
                == TripStore.Acknowledgement.DELETED && !currentGpx.exists(), "durable exact-content ACK deletes only that GPX");
        check(store.acknowledgeCompleted(currentGpx.getName(), shaBytes(new byte[]{1}), 8 * 1024 * 1024)
                == TripStore.Acknowledgement.ALREADY_ABSENT && files[0].isFile(), "repeated ACK is idempotent without deleting another trip");
        long activeTime = current + 200_000;
        store.begin(activeTime);
        store.append(10.2, 20.4, activeTime);
        check(store.acknowledgeCompleted("trip-" + activeTime + ".gpx", currentHash, 8 * 1024 * 1024)
                == TripStore.Acknowledgement.NOT_READY && store.isOpen(), "ACK never deletes an active journal or claims it absent");
        store.append(10.2005, 20.4005, activeTime + 1000);
        store.finish();
        directory.resolve("trip-" + activeTime + ".gpx").toFile().deleteOnExit();
        check(java.util.Arrays.stream(store.list()).anyMatch(file -> file.equals(files[0]))
                && java.util.Arrays.stream(store.list()).anyMatch(file -> file.getName().equals("trip-" + activeTime + ".gpx")),
                "unsent tracks remain listed after ACK deletion");
        File concurrent = directory.resolve("trip-" + activeTime + ".gpx").toFile();
        final String concurrentHash = sha(concurrent);
        final TripStore.Acknowledgement[] outcomes = new TripStore.Acknowledgement[2];
        final Throwable[] failures = new Throwable[2];
        final java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(2);
        final java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        Thread[] acknowledgers = new Thread[2];
        for (int i = 0; i < acknowledgers.length; i++) {
            final int index = i;
            acknowledgers[i] = new Thread(() -> {
                ready.countDown();
                try {
                    go.await();
                    outcomes[index] = new TripStore(directory.toFile()).acknowledgeCompleted(
                            concurrent.getName(), concurrentHash, 8 * 1024 * 1024);
                } catch (Throwable error) { failures[index] = error; }
            });
            acknowledgers[i].start();
        }
        check(ready.await(2, java.util.concurrent.TimeUnit.SECONDS), "concurrent ACK workers ready");
        go.countDown();
        for (Thread thread : acknowledgers) thread.join(2000);
        check(!acknowledgers[0].isAlive() && !acknowledgers[1].isAlive()
                && failures[0] == null && failures[1] == null, "independent store ACKs finish safely");
        check((outcomes[0] == TripStore.Acknowledgement.DELETED && outcomes[1] == TripStore.Acknowledgement.ALREADY_ABSENT)
                || (outcomes[1] == TripStore.Acknowledgement.DELETED && outcomes[0] == TripStore.Acknowledgement.ALREADY_ABSENT),
                "concurrent ACKs delete once and report idempotent absence");
        check(files[0].isFile(), "concurrent ACKs retain another unsent trip");
        System.out.println("TripStoreTest passed");
    }

    private static String sha(File file) throws Exception { return shaBytes(Files.readAllBytes(file.toPath())); }
    private static String shaBytes(byte[] bytes) throws Exception {
        StringBuilder text = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes))
            text.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return text.toString();
    }
    private static String repeat(char value, int count) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) text.append(value);
        return text.toString();
    }

    private static void verify(File file, int points, int segments) throws Exception {
        Document xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file);
        check(xml.getDocumentElement().getTagName().equals("gpx"), "GPX root");
        check(xml.getElementsByTagName("trkpt").getLength() == points, "point count");
        check(xml.getElementsByTagName("trkseg").getLength() == segments, "gap segment count");
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
