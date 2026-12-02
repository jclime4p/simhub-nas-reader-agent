package callpolicy;

import static callpolicy.CallAllowlist.Outcome.CLOCK_UNAVAILABLE;
import static callpolicy.CallAllowlist.Outcome.DUPLICATE_ATTEMPT;
import static callpolicy.CallAllowlist.Outcome.SESSION_BUSY;
import static callpolicy.CallAllowlist.Outcome.APPROVED;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Persistent installation-wide attempt history and active session. */
public final class DailyQuota {
    record Reservation(CallAllowlist.Outcome outcome, int used) {}

    private record State(Instant lastSeen, Set<UUID> used, CallAllowlist.Attempt active) {}

    private final Path directory;
    private final UUID installation;

    public DailyQuota(Path directory, UUID installation) {
        this.directory = directory.toAbsolutePath().normalize();
        this.installation = Objects.requireNonNull(installation);
    }

    /** Creates a new store once. Reopening an existing store uses the constructor. */
    public static DailyQuota initialize(Path directory, UUID installation, Clock clock) throws IOException {
        DailyQuota quota = new DailyQuota(directory, installation);
        Instant now = clock.instant();
        CallAllowlist.utcDay(now);
        Files.createDirectory(quota.directory);
        Files.createFile(quota.directory.resolve("lock"));
        quota.write(new State(now, Set.of(), null));
        syncDirectory(quota.directory.getParent());
        return quota;
    }

    static DailyQuota openPersonal(Path directory, Clock clock) throws IOException {
        Path target = directory.toAbsolutePath().normalize();
        Path marker = target.resolveSibling("." + target.getFileName() + ".installation");
        if (Files.exists(marker, NOFOLLOW_LINKS)) {
            DailyQuota quota = new DailyQuota(target, UUID.fromString(Files.readString(marker).strip()));
            quota.verifyAvailable();
            return quota;
        }
        if (Files.exists(target, NOFOLLOW_LINKS)) {
            // An explicitly configured directory may already contain an older signed-mode quota.
            DailyQuota quota = new DailyQuota(target, UUID.fromString(readRows(target)[1]));
            quota.verifyAvailable();
            writeInstallationMarker(marker, quota.installation());
            return quota;
        }

        // Keep the marker outside the ledger so a missing ledger never resets an existing quota.
        UUID installation = UUID.randomUUID();
        writeInstallationMarker(marker, installation);
        return initialize(target, installation, clock);
    }

    UUID installation() {
        return installation;
    }

    void verifyAvailable() throws IOException {
        synchronized (DailyQuota.class) {
            try (FileChannel channel = FileChannel.open(directory.resolve("lock"), WRITE);
                 FileLock lock = channel.tryLock()) {
                if (lock == null) throw new IOException("quota store is busy");
                read();
                syncDirectory(directory);
            }
        }
    }

    Reservation reserve(CallAllowlist.Attempt attempt, Instant now) throws IOException {
        // File locks are process-wide in the JVM. Serialize here before locking across processes.
        synchronized (DailyQuota.class) {
            try (FileChannel channel = FileChannel.open(directory.resolve("lock"), WRITE);
                 FileLock lock = channel.tryLock()) {
                if (lock == null) throw new IOException("quota store is busy");
                State previous = read();
                if (now.isBefore(previous.lastSeen())) {
                    return new Reservation(CLOCK_UNAVAILABLE, previous.used().size());
                }

                LocalDate today = CallAllowlist.utcDay(now);
                Set<UUID> used = new HashSet<>();
                if (today.equals(CallAllowlist.utcDay(previous.lastSeen()))) used.addAll(previous.used());
                CallAllowlist.Attempt active = previous.active();

                CallAllowlist.Outcome outcome;
                if (used.contains(attempt.id())) {
                    outcome = DUPLICATE_ATTEMPT;
                } else if (active != null) {
                    outcome = SESSION_BUSY;
                } else {
                    used.add(attempt.id());
                    active = attempt;
                    outcome = APPROVED;
                }

                State next = new State(now, used, active);
                if (!next.equals(previous)) write(next);
                return new Reservation(outcome, used.size());
            }
        }
    }

    void confirmEnd(CallAllowlist.Attempt attempt) throws IOException {
        synchronized (DailyQuota.class) {
            try (FileChannel channel = FileChannel.open(directory.resolve("lock"), WRITE);
                 FileLock lock = channel.tryLock()) {
                if (lock == null) throw new IOException("quota store is busy");
                State current = read();
                if (!attempt.equals(current.active())) throw new IOException("active attempt mismatch");
                write(new State(current.lastSeen(), current.used(), null));
            }
        }
    }

    private static String[] readRows(Path directory) throws IOException {
        String content = Files.readString(directory.resolve("state"));
        int separator = content.indexOf('\n');
        if (separator < 0) throw new IOException("invalid quota store");
        String body = content.substring(separator + 1);
        if (!checksum(body).equals(content.substring(0, separator))) {
            throw new IOException("invalid quota checksum");
        }

        String[] lines = body.split("\n", -1);
        if (lines.length < 5 || !"1".equals(lines[0]) || !lines[lines.length - 1].isEmpty()) {
            throw new IOException("invalid quota store");
        }
        return lines;
    }

    private State read() throws IOException {
        String[] lines = readRows(directory);
        if (!installation.toString().equals(lines[1])) throw new IOException("quota installation mismatch");
        try {
            Instant lastSeen = Instant.parse(lines[2]);
            LocalDate day = CallAllowlist.utcDay(lastSeen);
            Set<UUID> used = new HashSet<>();
            for (int i = 4; i < lines.length - 1; i++) {
                if (!used.add(UUID.fromString(lines[i]))) throw new IOException("duplicate quota entry");
            }

            CallAllowlist.Attempt active = null;
            if (!"-".equals(lines[3])) {
                String[] parts = lines[3].split(" ", -1);
                if (parts.length != 2) throw new IOException("invalid active attempt");
                active = new CallAllowlist.Attempt(UUID.fromString(parts[1]), LocalDate.parse(parts[0]));
                if (active.utcDay().isAfter(day)
                        || (active.utcDay().equals(day) && !used.contains(active.id()))) {
                    throw new IOException("invalid active attempt");
                }
            }
            return new State(lastSeen, used, active);
        } catch (DateTimeException | IllegalArgumentException e) {
            // Parsing exceptions can contain raw file data.
            throw new IOException("invalid quota entry");
        }
    }

    private static void writeInstallationMarker(Path marker, UUID installation) throws IOException {
        try (FileChannel channel = FileChannel.open(marker, WRITE, CREATE_NEW)) {
            ByteBuffer bytes = StandardCharsets.US_ASCII.encode(installation + "\n");
            while (bytes.hasRemaining()) channel.write(bytes);
            channel.force(true);
        }
        syncDirectory(marker.getParent());
    }

    private void write(State state) throws IOException {
        StringBuilder body = new StringBuilder("1\n").append(installation).append('\n')
                .append(state.lastSeen()).append('\n');
        if (state.active() == null) {
            body.append('-');
        } else {
            body.append(state.active().utcDay()).append(' ').append(state.active().id());
        }
        body.append('\n');
        state.used().stream().sorted().forEach(id -> body.append(id).append('\n'));
        String text = body.toString();

        Path pending = Files.createTempFile(directory, "quota-", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(pending, WRITE)) {
                ByteBuffer bytes = StandardCharsets.UTF_8.encode(checksum(text) + "\n" + text);
                while (bytes.hasRemaining()) channel.write(bytes);
                channel.force(true);
            }
            Files.move(pending, directory.resolve("state"), ATOMIC_MOVE, REPLACE_EXISTING);
            syncDirectory(directory);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private static void syncDirectory(Path directory) throws IOException {
        try (FileChannel channel = FileChannel.open(directory, READ)) {
            channel.force(true);
        }
    }

    private static String checksum(String text) {
        try {
            byte[] content = text.getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
