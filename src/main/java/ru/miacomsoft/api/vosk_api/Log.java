package ru.miacomsoft.api.vosk_api;

/**
 * Простой логгер с уровнями.
 * По умолчанию печатает INFO/WARN/ERROR, DEBUG выключен.
 * Флаг DEBUG включается программно (Log.setDebug(true)) или через config.json.
 */
public final class Log {

    private static volatile boolean debugEnabled = false;

    private Log() {}

    public static void setDebug(boolean enabled) {
        debugEnabled = enabled;
    }

    public static boolean isDebugEnabled() {
        return debugEnabled;
    }

    public static void debug(String message) {
        if (debugEnabled) {
            System.out.println("[DEBUG] " + message);
        }
    }

    public static void info(String message) {
        System.out.println("[INFO] " + message);
    }

    public static void warn(String message) {
        System.out.println("[WARN] " + message);
    }

    public static void error(String message) {
        System.err.println("[ERROR] " + message);
    }

    public static void error(String message, Throwable t) {
        System.err.println("[ERROR] " + message);
        if (t != null) {
            t.printStackTrace(System.err);
        }
    }
}