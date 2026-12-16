package ru.miacomsoft.api.vosk_api.device;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.Structure;
import ru.miacomsoft.api.vosk_api.Log;

/**
 * Определение версии Windows и поддержки Application Loopback API.
 *
 * Application Loopback API (AUDIOCLIENT_ACTIVATION_TYPE_PROCESS_LOOPBACK,
 * ActivateAudioInterfaceAsync с VIRTUAL_AUDIO_DEVICE_PROCESS_LOOPBACK)
 * доступен только в Windows 10 версии 2004 (build 19041) и новее.
 *
 * На Linux / macOS / старых Windows:
 *   • supportsProcessLoopback() == false
 *   • GUI не показывает выбор процесса (только «системный звук» и микрофоны)
 *   • серверный режим не принимает process-loopback источники
 */
public final class WindowsVersion {

    /** Минимальный build Windows для Application Loopback API. */
    public static final int MIN_BUILD_PROCESS_LOOPBACK = 19041;

    private static volatile int cachedBuild = -1;
    private static volatile Boolean cachedSupportsProcessLoopback = null;

    private WindowsVersion() {}

    public static boolean isWindows() {
        return Platform.isWindows();
    }

    /**
     * Build number Windows (например, 19041, 22631).
     * -1 если ОС не Windows или не удалось определить.
     */
    public static int getBuildNumber() {
        if (!isWindows()) return -1;
        int c = cachedBuild;
        if (c != -1) return c;

        int result;
        try {
            RTL_OSVERSIONINFOW info = new RTL_OSVERSIONINFOW();
            info.dwOSVersionInfoSize = info.size();
            int ntStatus = Ntdll.INSTANCE.RtlGetVersion(info);
            if (ntStatus == 0) {
                result = info.dwBuildNumber;
            } else {
                Log.warn("WindowsVersion: RtlGetVersion returned 0x"
                        + Integer.toHexString(ntStatus) + " — using fallback");
                result = parseFromOsVersion();
            }
        } catch (Throwable t) {
            Log.warn("WindowsVersion: RtlGetVersion failed: " + t.getMessage()
                    + " — using fallback");
            result = parseFromOsVersion();
        }

        cachedBuild = result;
        return result;
    }

    /**
     * true если ОС поддерживает Application Loopback API
     * (Windows 10 2004, build 19041+).
     */
    public static boolean supportsProcessLoopback() {
        Boolean c = cachedSupportsProcessLoopback;
        if (c != null) return c;

        boolean result = isWindows() && getBuildNumber() >= MIN_BUILD_PROCESS_LOOPBACK;
        cachedSupportsProcessLoopback = result;

        if (isWindows()) {
            Log.info("WindowsVersion: build=" + getBuildNumber()
                    + ", process-loopback=" + (result ? "supported" : "not supported"));
        } else {
            Log.info("WindowsVersion: non-Windows OS ("
                    + System.getProperty("os.name", "?") + "), process-loopback=not supported");
        }
        return result;
    }

    // ============================================================
    //  Fallback: разбор os.version, если RtlGetVersion не сработал
    // ============================================================

    private static int parseFromOsVersion() {
        String osv = System.getProperty("os.version", "");
        if (osv.startsWith("10.")) return 10240; // Windows 10 (точный build неизвестен)
        if (osv.startsWith("6.3")) return 9600;  // Windows 8.1
        if (osv.startsWith("6.2")) return 9200;  // Windows 8
        if (osv.startsWith("6.1")) return 7600;  // Windows 7
        return 0;
    }

    // ============================================================
    //  ntdll.RtlGetVersion — не врёт (в отличие от GetVersionEx)
    // ============================================================

    @Structure.FieldOrder({
            "dwOSVersionInfoSize",
            "dwMajorVersion",
            "dwMinorVersion",
            "dwBuildNumber",
            "dwPlatformId",
            "szCSDVersion"
    })
    public static class RTL_OSVERSIONINFOW extends Structure {
        public int dwOSVersionInfoSize;
        public int dwMajorVersion;
        public int dwMinorVersion;
        public int dwBuildNumber;
        public int dwPlatformId;
        public short[] szCSDVersion = new short[128]; // WCHAR[128]
    }

    interface Ntdll extends Library {
        Ntdll INSTANCE = Native.load("ntdll", Ntdll.class);
        int RtlGetVersion(RTL_OSVERSIONINFOW lpVersionInformation);
    }
}