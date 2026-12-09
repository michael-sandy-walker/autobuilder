package com.walpro.autobuilder.core.build;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;

/**
 * Launched as a real child process by {@link BootGateTest} to stand in for a packaged
 * application. Serves a fixed endpoint surface: {@code /items} answers 200, {@code /missing}
 * 404, {@code /failing} 500, {@code /explained} 400 with a body naming its cause, everything else (including the readiness probe on {@code /}) 404.
 * The port comes from the {@code BOOT_GATE_TEST_PORT} environment variable when set (exercising
 * the gate's port-env-var handoff), else from {@code args[0]} (exercising the {@code {port}}
 * command-template substitution). Stays up until killed by the gate.
 */
public final class BootGateProbeServer {

    private BootGateProbeServer() {
    }

    public static void main(String[] args) throws Exception {
        String env = System.getenv("BOOT_GATE_TEST_PORT");
        int port = Integer.parseInt(env != null && !env.isBlank() ? env : args[0]);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/", ex -> respond(ex, 404));
        server.createContext("/items", ex -> respond(ex, 200));
        server.createContext("/missing", ex -> respond(ex, 404));
        server.createContext("/failing", ex -> respond(ex, 500));
        // T4-CB write-surface routes: /orders crashes on write (the recorded false-completion
        // class), /carts handles the write with a validation 400 (must never block).
        server.createContext("/orders", ex -> respond(ex, "POST".equals(ex.getRequestMethod()) ? 500 : 200));
        server.createContext("/carts", ex -> respond(ex, "POST".equals(ex.getRequestMethod()) ? 400 : 200));
        // T2-FS: a client error whose answer names its cause, beside a value that changes on every answer.
        server.createContext("/explained", ex -> respond(ex, 400,
                "{\"timestamp\":\"" + java.time.OffsetDateTime.now() + "\",\"message\":\"Name for argument of type "
                        + "[java.lang.Long] not specified, and parameter name information not available via reflection\"}"));
        server.start();
        Thread.sleep(120_000); // the gate destroys the process long before this elapses
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static void respond(HttpExchange exchange, int status) throws IOException {
        exchange.sendResponseHeaders(status, -1);
        exchange.close();
    }
}
