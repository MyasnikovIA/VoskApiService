package ru.miacomsoft.api.vosk_api.server;

import com.sun.net.httpserver.HttpServer;
import ru.miacomsoft.api.vosk_api.Log;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.Executors;

/**
 * Управление жизненным циклом HTTP-сервера.
 * Используется и в серверном режиме (Main), и в GUI (GuiApp).
 */
public final class ServerManager {

    private HttpServer server;
    private int port = -1;

    public synchronized void start(int port) throws IOException {
        if (server != null) {
            Log.warn("ServerManager: server already running on port " + this.port);
            return;
        }
        HttpServer s = HttpServer.create(new InetSocketAddress(port), 0);
        s.setExecutor(Executors.newCachedThreadPool());
        s.createContext("/v1/tools/asr", new AsrHandler());
        s.createContext("/health",       new HealthHandler());
        s.createContext("/",             new RootHandler());
        s.start();
        this.server = s;
        this.port = port;
        Log.info("HTTP server started on port " + port);
    }

    public synchronized void stop() {
        if (server == null) return;
        try {
            server.stop(0);
            Log.info("HTTP server stopped (port " + port + ")");
        } catch (Exception e) {
            Log.warn("HTTP server stop error: " + e.getMessage());
        } finally {
            server = null;
            port = -1;
        }
    }

    public synchronized boolean isRunning() {
        return server != null;
    }

    public synchronized int getPort() {
        return port;
    }
}