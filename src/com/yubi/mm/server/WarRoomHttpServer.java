package com.yubi.mm.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yubi.mm.sim.TelemetrySnapshot;
import com.yubi.mm.sim.TournamentSimulator;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Zero-Bloat Embedded JDK HttpServer + Server-Sent Events (SSE) Telemetry Broadcaster.
 *
 * Architectural Separation of Concerns:
 * - Single-writer simulation thread runs batches of ticks and publishes a conflated snapshot string
 *   into a volatile reference (`latestJsonSnapshot`) at 25 Hz (every 40ms).
 * - HTTP/SSE threads read `latestJsonSnapshot` lock-free and push to connected React War-Room clients.
 */
public final class WarRoomHttpServer {

    private final int port;
    private final TournamentSimulator simulator;
    private final TelemetrySnapshot snapshotScratch = new TelemetrySnapshot();
    private final List<OutputStream> sseClients = new CopyOnWriteArrayList<>();
    private final AtomicBoolean paused = new AtomicBoolean(false);
    private volatile String latestJsonSnapshot = "{}";

    private HttpServer server;
    private ScheduledExecutorService simLoopExecutor;

    public WarRoomHttpServer(int port, TournamentSimulator simulator) {
        this.port = port;
        this.simulator = simulator;
    }

    public void start() throws IOException {
        simulator.reset(TournamentSimulator.BENCHMARK_SUITE[3]);
        simulator.populateSnapshot(snapshotScratch);
        latestJsonSnapshot = snapshotScratch.toJson();

        server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        server.setExecutor(Executors.newCachedThreadPool());

        server.createContext("/api/snapshot", this::handleSnapshot);
        server.createContext("/api/stream", this::handleSseStream);
        server.createContext("/api/action", this::handleControlAction);
        server.createContext("/", this::handleStaticAsset);

        server.start();

        // Single-writer simulation loop running 12 ticks every 40ms (25 Hz UI refresh)
        simLoopExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "mm-single-writer-sim");
            t.setDaemon(true);
            return t;
        });

        simLoopExecutor.scheduleAtFixedRate(() -> {
            try {
                if (!paused.get()) {
                    for (int i = 0; i < 12; i++) {
                        simulator.stepTick();
                    }
                }
                simulator.populateSnapshot(snapshotScratch);
                String json = snapshotScratch.toJson();
                latestJsonSnapshot = json;
                broadcastSse(json);
            } catch (Throwable ignored) {
                // Keep daemon alive even if a single client disconnects abruptly
            }
        }, 0L, 40L, TimeUnit.MILLISECONDS);
    }

    private void broadcastSse(String json) {
        if (sseClients.isEmpty()) {
            return;
        }
        byte[] payload = ("data: " + json + "\n\n").getBytes(StandardCharsets.UTF_8);
        for (OutputStream out : sseClients) {
            try {
                out.write(payload);
                out.flush();
            } catch (IOException disconnected) {
                sseClients.remove(out);
                try {
                    out.close();
                } catch (IOException ignored) {}
            }
        }
    }

    private void handleSnapshot(HttpExchange ex) throws IOException {
        addCors(ex);
        byte[] body = latestJsonSnapshot.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(200, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
    }

    private void handleSseStream(HttpExchange ex) throws IOException {
        addCors(ex);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.sendResponseHeaders(200, 0);

        OutputStream out = ex.getResponseBody();
        byte[] initial = ("data: " + latestJsonSnapshot + "\n\n").getBytes(StandardCharsets.UTF_8);
        out.write(initial);
        out.flush();
        sseClients.add(out);
    }

    private void handleControlAction(HttpExchange ex) throws IOException {
        addCors(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            return;
        }
        URI uri = ex.getRequestURI();
        String query = uri.getQuery() == null ? "" : uri.getQuery();
        String cmd = extractParam(query, "cmd");
        String val = extractParam(query, "val");
        executeCommand(cmd, val);

        byte[] ok = "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(200, ok.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(ok);
        }
    }

    private void handleStaticAsset(HttpExchange ex) throws IOException {
        String rawPath = ex.getRequestURI().getPath();
        if (rawPath == null || rawPath.equals("/") || rawPath.isEmpty()) {
            rawPath = "/index.html";
        }
        if (rawPath.contains("..")) {
            ex.sendResponseHeaders(403, -1);
            return;
        }

        byte[] bytes = loadWebAsset(rawPath);
        if (bytes == null && !rawPath.contains(".")) {
            bytes = loadWebAsset("/index.html");
            rawPath = "/index.html";
        }
        if (bytes == null) {
            byte[] notFound = "War-Room UI bundle not found. Run `npm run build` inside src/ui.".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(404, notFound.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(notFound);
            }
            return;
        }

        ex.getResponseHeaders().set("Content-Type", contentTypeFor(rawPath));
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    void executeCommand(String cmd, String val) {
        switch (cmd) {
            case "sniper" -> simulator.triggerSniperAttack();
            case "spoof" -> simulator.triggerSpoofAttack();
            case "crash" -> simulator.injectFlashShockTicks(-45L);
            case "pump" -> simulator.injectFlashShockTicks(45L);
            case "pause" -> paused.set(true);
            case "resume" -> paused.set(false);
            case "reset" -> simulator.reset(TournamentSimulator.BENCHMARK_SUITE[3]);
            case "maxpos" -> {
                long newMax = Math.max(10L, Math.min(250L, Long.parseLong(val.isEmpty() ? "80" : val)));
                simulator.updateMaxPositionCeiling(newMax);
            }
            default -> {}
        }
    }

    byte[] loadWebAsset(String assetPath) throws IOException {
        // 1. Try local dev output directory first if present
        Path fsPath = Path.of("src", "resources", "webui", assetPath.substring(1));
        if (Files.exists(fsPath) && Files.isRegularFile(fsPath)) {
            return Files.readAllBytes(fsPath);
        }
        // 2. Fallback to JAR classpath resource (/webui/...)
        try (InputStream is = WarRoomHttpServer.class.getResourceAsStream("/webui" + assetPath)) {
            if (is != null) {
                return is.readAllBytes();
            }
        }
        return null;
    }

    private static String contentTypeFor(String path) {
        if (path.endsWith(".html")) return "text/html; charset=utf-8";
        if (path.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (path.endsWith(".css")) return "text/css; charset=utf-8";
        if (path.endsWith(".svg")) return "image/svg+xml";
        if (path.endsWith(".json")) return "application/json; charset=utf-8";
        return "application/octet-stream";
    }

    private static void addCors(HttpExchange ex) {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
    }

    private static String extractParam(String query, String key) {
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(key)) {
                return pair.substring(eq + 1);
            }
        }
        return "";
    }

    public void stop() {
        if (simLoopExecutor != null) {
            simLoopExecutor.shutdownNow();
        }
        if (server != null) {
            server.stop(0);
        }
    }
}
