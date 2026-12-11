import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Web front for RestaurantSystem. No Maven/Spring needed.
 * Run: javac RestaurantSystem.java RestaurantServer.java && java RestaurantServer
 * Then open http://localhost:8080
 */
public class RestaurantServer {
    static final RestaurantSystem.ReservationService svc = new RestaurantSystem.ReservationService();

    static String msg(String m) {
        return "{\"message\":\"" + m.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
    }

    static LocalDateTime time(Map<String, String> p) {
        return LocalDate.now().atTime(LocalTime.parse(p.getOrDefault("time", "19:00")));
    }

    static Map<String, String> params(HttpExchange ex) throws IOException {
        Map<String, String> m = new HashMap<>();
        String q = ex.getRequestURI().getRawQuery();
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        for (String s : new String[]{q == null ? "" : q, body}) {
            for (String kv : s.split("&")) {
                if (kv.isEmpty()) continue;
                String[] x = kv.split("=", 2);
                m.put(URLDecoder.decode(x[0], StandardCharsets.UTF_8),
                      x.length > 1 ? URLDecoder.decode(x[1], StandardCharsets.UTF_8) : "");
            }
        }
        return m;
    }

    static String handle(String path, Map<String, String> p) {
        switch (path) {
            case "/api/state":
                return svc.stateJson(time(p));
            case "/api/reserve": {
                String name = p.getOrDefault("name", "").trim();
                if (name.isEmpty()) throw new IllegalArgumentException("Name is required");
                var r = svc.reserve(name, p.getOrDefault("phone", ""),
                        Integer.parseInt(p.get("party")), time(p));
                return msg(r.status == RestaurantSystem.Status.CONFIRMED
                        ? "Reservation #" + r.id + " confirmed at table T" + r.tableId
                        : "No table free - " + name + " added to the waitlist (#" + r.id + ")");
            }
            case "/api/cancel":
                return msg(svc.cancel(Integer.parseInt(p.get("id"))) ? "Cancelled" : "Cannot cancel");
            case "/api/seat":
                return msg(svc.seat(Integer.parseInt(p.get("id"))) ? "Guests seated" : "Cannot seat");
            case "/api/complete":
                return msg(svc.complete(Integer.parseInt(p.get("id"))) ? "Table freed" : "Cannot complete");
            case "/api/walkin": {
                var r = svc.walkIn(p.getOrDefault("name", "Walk-in"),
                        Integer.parseInt(p.get("party")), time(p));
                return msg(r.isPresent() ? "Walk-in seated at T" + r.get().tableId
                        : "No table available - offer the waitlist");
            }
            case "/api/noshows":
                return msg("Released " + svc.releaseNoShows(time(p)) + " no-show(s)");
            case "/api/slots": {
                List<String> s = svc.suggestSlots(Integer.parseInt(p.get("party")), time(p))
                        .stream().map(t -> t.toLocalTime().toString()).collect(Collectors.toList());
                return msg(s.isEmpty() ? "No free slots nearby" : "Free slots: " + String.join(", ", s));
            }
            default:
                return null;
        }
    }

    public static void main(String[] args) throws Exception {
        int[][] layout = {{1, 2}, {2, 2}, {3, 2}, {4, 4}, {5, 4}, {6, 6}, {7, 8}};
        for (int[] l : layout)
            svc.addTable(new RestaurantSystem.Table(l[0], l[1], l[1] <= 2 ? "Window" : l[1] <= 6 ? "Main" : "Private"));

        int port = System.getenv("PORT") != null ? Integer.parseInt(System.getenv("PORT")) : 8080;
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/", ex -> {
            int code = 200;
            String type = "application/json; charset=utf-8";
            String out;
            try {
                String path = ex.getRequestURI().getPath();
                if (path.equals("/")) {
                    type = "text/html; charset=utf-8";
                    out = Files.readString(Path.of("index.html"));
                } else {
                    out = handle(path, params(ex));
                    if (out == null) { code = 404; out = msg("Not found"); }
                }
            } catch (Exception e) {
                code = 400;
                out = msg(e.getMessage() == null ? "Invalid request" : e.getMessage());
            }
            byte[] bytes = out.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", type);
            ex.sendResponseHeaders(code, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();
        System.out.println("Server running -> http://localhost:" + port);
    }
}
