import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Smart Restaurant Reservation & Seating Management (in-memory demo)
 * Features: best-fit table allocation, double-booking prevention, waitlist with
 * auto-promotion, walk-ins, no-show release, alternative slot suggestions, occupancy report.
 * Run: javac RestaurantSystem.java && java RestaurantSystem   (Java 17+)
 */
public class RestaurantSystem {

    enum Status { CONFIRMED, SEATED, COMPLETED, CANCELLED, NO_SHOW, WAITLISTED }

    record Table(int id, int capacity, String section) {}

    static class Reservation {
        private static int counter = 1;
        final int id = counter++;
        final String customer;
        final String phone;
        final int partySize;
        LocalDateTime start;
        final Duration duration;
        int tableId = -1;
        Status status;

        Reservation(String customer, String phone, int partySize, LocalDateTime start, Duration duration) {
            this.customer = customer;
            this.phone = phone;
            this.partySize = partySize;
            this.start = start;
            this.duration = duration;
        }

        LocalDateTime end() { return start.plus(duration); }

        boolean isActive() { return status == Status.CONFIRMED || status == Status.SEATED; }

        @Override public String toString() {
            return String.format("#%d %-8s party=%d %s table=%s [%s]",
                    id, customer, partySize, start.toLocalTime(),
                    tableId < 0 ? "-" : "T" + tableId, status);
        }
    }

    static class ReservationService {
        static final Duration DEFAULT_DURATION = Duration.ofMinutes(90);
        static final Duration NO_SHOW_GRACE = Duration.ofMinutes(15);

        private final List<Table> tables = new ArrayList<>();
        private final Map<Integer, Reservation> reservations = new LinkedHashMap<>();
        private final Deque<Reservation> waitlist = new ArrayDeque<>();

        void addTable(Table t) { tables.add(t); }

        private int maxCapacity() {
            return tables.stream().mapToInt(Table::capacity).max().orElse(0);
        }

        private static boolean overlaps(LocalDateTime s1, LocalDateTime e1, LocalDateTime s2, LocalDateTime e2) {
            return s1.isBefore(e2) && s2.isBefore(e1);
        }

        /** Best-fit: smallest free table that fits the party, so big tables stay free for big groups. */
        private Optional<Table> findBestTable(int party, LocalDateTime start, Duration d) {
            LocalDateTime end = start.plus(d);
            return tables.stream()
                    .filter(t -> t.capacity() >= party)
                    .filter(t -> reservations.values().stream()
                            .noneMatch(r -> r.isActive() && r.tableId == t.id()
                                    && overlaps(start, end, r.start, r.end())))
                    .min(Comparator.comparingInt(Table::capacity).thenComparingInt(Table::id));
        }

        synchronized Reservation reserve(String name, String phone, int party, LocalDateTime start) {
            if (party <= 0) throw new IllegalArgumentException("Party size must be positive");
            if (party > maxCapacity())
                throw new IllegalArgumentException("Party too large (max table size " + maxCapacity() + ")");

            Reservation r = new Reservation(name, phone, party, start, DEFAULT_DURATION);
            reservations.put(r.id, r);
            Optional<Table> table = findBestTable(party, start, r.duration);
            if (table.isPresent()) {
                r.tableId = table.get().id();
                r.status = Status.CONFIRMED;
            } else {
                r.status = Status.WAITLISTED;
                waitlist.addLast(r);
            }
            return r;
        }

        synchronized boolean cancel(int reservationId) {
            Reservation r = reservations.get(reservationId);
            if (r == null || r.status == Status.COMPLETED || r.status == Status.CANCELLED) return false;
            waitlist.remove(r);
            r.status = Status.CANCELLED;
            promoteWaitlist();
            return true;
        }

        /** Whenever a table frees up, give it to the earliest waitlisted party that now fits. */
        private void promoteWaitlist() {
            for (Iterator<Reservation> it = waitlist.iterator(); it.hasNext(); ) {
                Reservation w = it.next();
                Optional<Table> t = findBestTable(w.partySize, w.start, w.duration);
                if (t.isPresent()) {
                    w.tableId = t.get().id();
                    w.status = Status.CONFIRMED;
                    it.remove();
                    System.out.println("  [notify] " + w.customer + " (" + w.phone
                            + "): your table is confirmed -> T" + w.tableId);
                }
            }
        }

        synchronized boolean seat(int reservationId) {
            Reservation r = reservations.get(reservationId);
            if (r == null || r.status != Status.CONFIRMED) return false;
            r.status = Status.SEATED;
            return true;
        }

        synchronized boolean complete(int reservationId) {
            Reservation r = reservations.get(reservationId);
            if (r == null || r.status != Status.SEATED) return false;
            r.status = Status.COMPLETED;
            promoteWaitlist();
            return true;
        }

        /** Walk-in guests: seat immediately if a table is free for the standard duration. */
        synchronized Optional<Reservation> walkIn(String name, int party, LocalDateTime now) {
            if (party <= 0 || party > maxCapacity()) return Optional.empty();
            Optional<Table> t = findBestTable(party, now, DEFAULT_DURATION);
            if (t.isEmpty()) return Optional.empty();
            Reservation r = new Reservation(name, "walk-in", party, now, DEFAULT_DURATION);
            r.tableId = t.get().id();
            r.status = Status.SEATED;
            reservations.put(r.id, r);
            return Optional.of(r);
        }

        /** Release tables of guests who haven't arrived within the grace period. */
        synchronized int releaseNoShows(LocalDateTime now) {
            int count = 0;
            for (Reservation r : reservations.values()) {
                if (r.status == Status.CONFIRMED && now.isAfter(r.start.plus(NO_SHOW_GRACE))) {
                    r.status = Status.NO_SHOW;
                    count++;
                }
            }
            if (count > 0) promoteWaitlist();
            return count;
        }

        /** Suggest nearby 30-minute slots (+/- 2 hours) that have a free table. */
        synchronized List<LocalDateTime> suggestSlots(int party, LocalDateTime desired) {
            List<LocalDateTime> out = new ArrayList<>();
            for (int m = -120; m <= 120; m += 30) {
                LocalDateTime s = desired.plusMinutes(m);
                if (findBestTable(party, s, DEFAULT_DURATION).isPresent()) out.add(s);
            }
            return out;
        }

        synchronized void printStatus(LocalDateTime at) {
            System.out.println("--- Floor status at " + at.toLocalTime() + " ---");
            for (Table t : tables) {
                String occupant = reservations.values().stream()
                        .filter(r -> r.isActive() && r.tableId == t.id()
                                && !at.isBefore(r.start) && at.isBefore(r.end()))
                        .map(r -> r.customer + " (" + r.status + ")")
                        .findFirst().orElse("free");
                System.out.printf("T%d [%d seats, %s]: %s%n", t.id(), t.capacity(), t.section(), occupant);
            }
            System.out.println("Waitlist: " + waitlist.stream().map(r -> r.customer)
                    .collect(Collectors.toList()));
        }

        private static String esc(String s) {
            return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
        }

        /** JSON snapshot of tables (occupancy at the given time) and all reservations, for the web UI. */
        synchronized String stateJson(LocalDateTime at) {
            StringBuilder sb = new StringBuilder("{\"tables\":[");
            for (int i = 0; i < tables.size(); i++) {
                Table t = tables.get(i);
                Reservation occ = reservations.values().stream()
                        .filter(r -> r.isActive() && r.tableId == t.id()
                                && !at.isBefore(r.start) && at.isBefore(r.end()))
                        .findFirst().orElse(null);
                if (i > 0) sb.append(',');
                sb.append("{\"id\":").append(t.id())
                  .append(",\"capacity\":").append(t.capacity())
                  .append(",\"section\":\"").append(esc(t.section())).append("\",\"occupant\":")
                  .append(occ == null ? "null"
                          : "\"" + esc(occ.customer) + "\",\"state\":\"" + occ.status + "\"")
                  .append('}');
            }
            sb.append("],\"reservations\":[");
            boolean first = true;
            for (Reservation r : reservations.values()) {
                if (!first) sb.append(',');
                first = false;
                sb.append(String.format(
                        "{\"id\":%d,\"customer\":\"%s\",\"phone\":\"%s\",\"party\":%d,\"time\":\"%s\",\"table\":%d,\"status\":\"%s\"}",
                        r.id, esc(r.customer), esc(r.phone), r.partySize, r.start.toLocalTime(), r.tableId, r.status));
            }
            return sb.append("]}").toString();
        }

        synchronized void printAll() {
            reservations.values().forEach(r -> System.out.println("  " + r));
        }
    }

    public static void main(String[] args) {
        ReservationService svc = new ReservationService();
        svc.addTable(new Table(1, 2, "Window"));
        svc.addTable(new Table(2, 2, "Window"));
        svc.addTable(new Table(3, 4, "Main"));
        svc.addTable(new Table(4, 6, "Main"));
        svc.addTable(new Table(5, 8, "Private"));

        LocalDateTime dinner = LocalDateTime.now().withHour(19).withMinute(0).withSecond(0).withNano(0);

        System.out.println("== Making reservations ==");
        Reservation a = svc.reserve("Asha", "98200-00001", 2, dinner);
        Reservation b = svc.reserve("Rohan", "98200-00002", 4, dinner);
        Reservation c = svc.reserve("Meera", "98200-00003", 2, dinner);
        Reservation d = svc.reserve("Kabir", "98200-00004", 2, dinner);   // no 2-seater left -> uses 6-seater
        Reservation e = svc.reserve("Isha", "98200-00005", 8, dinner);
        Reservation f = svc.reserve("Dev", "98200-00006", 8, dinner);     // must be waitlisted
        svc.printAll();

        System.out.println("\n== Alternative slots for another party of 8 at 19:00 ==");
        System.out.println("  " + svc.suggestSlots(8, dinner).stream()
                .map(t -> t.toLocalTime().toString()).collect(Collectors.toList()));

        System.out.println("\n== Seat Asha, then cancel Isha (waitlist auto-promotes Dev) ==");
        svc.seat(a.id);
        svc.cancel(e.id);

        System.out.println("\n== Walk-in party of 3 ==");
        svc.walkIn("Walk-in-1", 3, dinner)
                .ifPresentOrElse(r -> System.out.println("  Seated: " + r),
                        () -> System.out.println("  No table available, offer waitlist"));

        System.out.println("\n== 19:20 - release no-shows ==");
        System.out.println("  Released: " + svc.releaseNoShows(dinner.plusMinutes(20)));

        System.out.println();
        svc.printStatus(dinner.plusMinutes(30));
        System.out.println("\n== All reservations ==");
        svc.printAll();
    }
}
