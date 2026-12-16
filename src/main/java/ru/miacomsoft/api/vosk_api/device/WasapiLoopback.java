package ru.miacomsoft.api.vosk_api.device;

import com.sun.jna.Function;
import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import ru.miacomsoft.api.vosk_api.Log;
import ru.miacomsoft.api.vosk_api.client.TranscriptClient;
import ru.miacomsoft.api.vosk_api.vosk.VoskEngine;

import java.util.ArrayList;
import java.util.List;

/**
 * Захват системного звука (loopback) через Windows WASAPI.
 *
 * Поддерживает одиночный и многоканальный режимы:
 *   • Одиночный:  new WasapiLoopback(device, rate) — статический движок,
 *     default-deviceName.
 *   • Многоканальный: new WasapiLoopback(device, rate, engine, deviceName) —
 *     свой VoskEngine-инстанс и своё имя для отправки.
 */
public final class WasapiLoopback implements AudioSource {

    private static final long BUFFER_DURATION_HNS = 500L * 10_000L;
    private static final int  IDLE_SLEEP_MS = 10;

    private final String     endpointId;
    private final String     friendlyName;
    private final int        targetSampleRate;
    private final VoskEngine engine;     // nullable
    private final String     deviceName; // nullable

    private volatile boolean running = false;
    private Thread thread;
    private volatile Pointer audioClient;
    private volatile Pointer captureClient;

    // ---- Совместимый конструктор ----

    public WasapiLoopback(AudioDeviceEntry device, int targetSampleRate) {
        this(device, targetSampleRate, null, null);
    }

    // ---- Многоканальный конструктор ----

    public WasapiLoopback(AudioDeviceEntry device, int targetSampleRate,
                          VoskEngine engine, String deviceName) {
        if (device == null) throw new IllegalArgumentException("device is null");
        if (!device.isLoopback()) {
            throw new IllegalArgumentException("device is not LOOPBACK: " + device.type);
        }
        this.endpointId = device.id;
        this.friendlyName = device.name;
        this.targetSampleRate = targetSampleRate;
        this.engine = engine;
        this.deviceName = (deviceName == null || deviceName.isBlank())
                ? null : deviceName;
    }

    public static boolean isSupported() {
        return Platform.isWindows();
    }

    @Override
    public void start() {
        if (!isSupported()) {
            Log.error("WasapiLoopback: not supported on this OS (" + Platform.getOSType() + ")");
            return;
        }
        if (running) return;
        running = true;
        thread = new Thread(this::run, "wasapi-loopback");
        thread.setDaemon(true);
        thread.start();
        Log.info("WasapiLoopback started (device='" + friendlyName
                + "', sampleRate=" + targetSampleRate
                + ", deviceName='" + (deviceName == null ? "<default>" : deviceName) + "'"
                + ", engine=" + (engine == null ? "static" : "instance") + ")");
    }

    @Override
    public void stop() {
        running = false;
        try {
            Pointer ac = audioClient;
            if (ac != null) vtInt(ac, 11); // IAudioClient::Stop()
        } catch (Throwable ignored) {}
        Thread t = thread;
        if (t != null) t.interrupt();
        Log.info("WasapiLoopback stopped");
    }

    @Override
    public boolean isRunning() {
        return running && thread != null && thread.isAlive();
    }

    // ============================================================
    //  Перечисление устройств воспроизведения (loopback-источники)
    // ============================================================

    public static List<AudioDeviceEntry> listOutputDevices() {
        List<AudioDeviceEntry> result = new ArrayList<>();
        if (!isSupported()) return result;

        int hr = initCom();
        boolean weInitializedCom = (hr == 0 || hr == 1);

        Pointer enumerator = null;
        Pointer collection = null;
        try {
            enumerator = createDeviceEnumerator();
            if (enumerator == null) {
                Log.error("WasapiLoopback: failed to create IMMDeviceEnumerator");
                return result;
            }

            Memory collOut = new Memory(Native.POINTER_SIZE);
            int rc = vtInt(enumerator, 3,
                    WasapiStructs.eRender,
                    WasapiStructs.DEVICE_STATE_ACTIVE,
                    collOut);
            if (rc < 0) {
                Log.error("WasapiLoopback: EnumAudioEndpoints failed: 0x"
                        + Integer.toHexString(rc));
                return result;
            }
            collection = collOut.getPointer(0);
            if (collection == null) return result;

            Memory countOut = new Memory(4);
            rc = vtInt(collection, 3, countOut);
            if (rc < 0) return result;
            int count = countOut.getInt(0);

            for (int i = 0; i < count; i++) {
                Pointer device = null;
                try {
                    Memory devOut = new Memory(Native.POINTER_SIZE);
                    rc = vtInt(collection, 4, i, devOut);
                    if (rc < 0) continue;
                    device = devOut.getPointer(0);
                    if (device == null) continue;

                    String id = readDeviceId(device);
                    String name = readFriendlyName(device);
                    if (id == null || id.isEmpty()) continue;
                    if (name == null || name.isEmpty()) name = id;

                    result.add(new AudioDeviceEntry(name, id, AudioDeviceEntry.Type.LOOPBACK));
                } finally {
                    if (device != null) release(device);
                }
            }

            Log.info("WasapiLoopback: found " + result.size() + " render device(s)");
            return result;

        } catch (Throwable t) {
            Log.error("WasapiLoopback: enumeration failed: " + t.getMessage(), t);
            return result;
        } finally {
            if (collection != null) release(collection);
            if (enumerator != null) release(enumerator);
            if (weInitializedCom) {
                try { Ole32.INSTANCE.CoUninitialize(); } catch (Throwable ignored) {}
            }
        }
    }

    // ============================================================
    //  Capture loop
    // ============================================================

    private void run() {
        int hr = initCom();
        boolean weInitializedCom = (hr == 0 || hr == 1);

        Pointer enumerator = null;
        Pointer device = null;
        Pointer mixFmtPtr = null;

        try {
            enumerator = createDeviceEnumerator();
            if (enumerator == null) {
                Log.error("WasapiLoopback: failed to create IMMDeviceEnumerator");
                return;
            }

            if (endpointId == null || endpointId.isEmpty()) {
                Memory devOut = new Memory(Native.POINTER_SIZE);
                int rc = vtInt(enumerator, 4,
                        WasapiStructs.eRender,
                        WasapiStructs.eMultimedia,
                        devOut);
                if (rc < 0) {
                    Log.error("WasapiLoopback: GetDefaultAudioEndpoint failed: 0x"
                            + Integer.toHexString(rc));
                    return;
                }
                device = devOut.getPointer(0);
            } else {
                device = getDeviceById(enumerator, endpointId);
            }

            if (device == null) {
                Log.error("WasapiLoopback: device not found (id='" + endpointId
                        + "', name='" + friendlyName + "')");
                return;
            }
            Log.info("WasapiLoopback: opened device '" + friendlyName + "'");

            Pointer ac = activateAudioClient(device);
            if (ac == null) {
                Log.error("WasapiLoopback: IAudioClient activation failed");
                return;
            }
            audioClient = ac;

            Memory fmtOut = new Memory(Native.POINTER_SIZE);
            int rc = vtInt(ac, 8, fmtOut);
            if (rc < 0) {
                Log.error("WasapiLoopback: GetMixFormat failed: 0x"
                        + Integer.toHexString(rc));
                return;
            }
            mixFmtPtr = fmtOut.getPointer(0);
            if (mixFmtPtr == null) {
                Log.error("WasapiLoopback: mix format pointer is null");
                return;
            }

            Format mixFmt = parseWaveFormat(mixFmtPtr);
            Log.info(String.format(
                    "WasapiLoopback: mix format = %d Hz, %d ch, %d bit, %s",
                    mixFmt.sampleRate, mixFmt.channels, mixFmt.bitsPerSample,
                    mixFmt.isFloat ? "float" : "pcm"));

            rc = vtInt(ac, 3,
                    WasapiStructs.AUDCLNT_SHAREMODE_SHARED,
                    WasapiStructs.AUDCLNT_STREAMFLAGS_LOOPBACK,
                    BUFFER_DURATION_HNS,
                    0L,
                    mixFmtPtr,
                    null);
            if (rc < 0) {
                Log.error("WasapiLoopback: IAudioClient::Initialize failed: 0x"
                        + Integer.toHexString(rc));
                return;
            }

            try { Ole32.INSTANCE.CoTaskMemFree(mixFmtPtr); } catch (Throwable ignored) {}
            mixFmtPtr = null;

            Pointer cc = activateCaptureClient(ac);
            if (cc == null) {
                Log.error("WasapiLoopback: IAudioCaptureClient activation failed");
                return;
            }
            captureClient = cc;

            rc = vtInt(ac, 10); // Start
            if (rc < 0) {
                Log.error("WasapiLoopback: IAudioClient::Start failed: 0x"
                        + Integer.toHexString(rc));
                return;
            }
            Log.info("WasapiLoopback: capturing...");

            int bytesPerFrame = mixFmt.channels * (mixFmt.bitsPerSample / 8);
            TranscriptClient tc = TranscriptClient.get();

            Memory pDataOut   = new Memory(Native.POINTER_SIZE);
            Memory pFramesOut = new Memory(4);
            Memory pFlagsOut  = new Memory(4);
            Memory pDevPosOut = new Memory(8);
            Memory pQpcPosOut = new Memory(8);
            Memory pNextOut   = new Memory(4);

            try (VoskEngine.Stream stream = openStream()) {
                while (running) {
                    rc = vtInt(cc, 5, pNextOut);
                    if (rc < 0) {
                        Log.warn("WasapiLoopback: GetNextPacketSize failed: 0x"
                                + Integer.toHexString(rc));
                        Thread.sleep(IDLE_SLEEP_MS);
                        continue;
                    }
                    int nextFrames = pNextOut.getInt(0);
                    if (nextFrames == 0) {
                        Thread.sleep(IDLE_SLEEP_MS);
                        continue;
                    }

                    rc = vtInt(cc, 3, pDataOut, pFramesOut, pFlagsOut,
                            pDevPosOut, pQpcPosOut);
                    if (rc < 0) {
                        Log.warn("WasapiLoopback: GetBuffer failed: 0x"
                                + Integer.toHexString(rc));
                        Thread.sleep(IDLE_SLEEP_MS);
                        continue;
                    }

                    Pointer dataPtr = pDataOut.getPointer(0);
                    int numFrames = pFramesOut.getInt(0);
                    int flags = pFlagsOut.getInt(0);

                    if (numFrames > 0 && dataPtr != null) {
                        boolean silent = (flags & WasapiStructs.AUDCLNT_BUFFERFLAGS_SILENT) != 0;

                        if (!silent) {
                            byte[] chunk = dataPtr.getByteArray(0, numFrames * bytesPerFrame);

                            float[] mono = decodeToMonoFloat(chunk, mixFmt);
                            float[] resampled = resample(mono, mixFmt.sampleRate, targetSampleRate);
                            byte[] pcm16 = floatToInt16Le(resampled);

                            String finalText = stream.acceptAndMaybeFinal(pcm16);
                            if (finalText != null && !finalText.isEmpty()) {
                                Log.info("WasapiLoopback: RECOGNIZED ("
                                        + finalText.length() + " chars): "
                                        + shorten(finalText));
                                sendRecognized(tc, finalText);
                            } else {
                                String partial = stream.getLastPartial();
                                if (partial != null && !partial.isEmpty()) {
                                    sendPartial(tc, partial);
                                }
                            }
                        }
                    }

                    rc = vtInt(cc, 4, numFrames); // ReleaseBuffer
                    if (rc < 0) {
                        Log.warn("WasapiLoopback: ReleaseBuffer failed: 0x"
                                + Integer.toHexString(rc));
                    }
                }

                String tail = stream.finish();
                if (tail != null && !tail.isEmpty()) {
                    Log.info("WasapiLoopback: RECOGNIZED (tail): " + shorten(tail));
                    sendRecognized(tc, tail);
                }
            }

        } catch (InterruptedException ie) {
            // stop() — нормальное завершение
        } catch (Throwable t) {
            Log.error("WasapiLoopback: capture failed: " + t.getMessage(), t);
        } finally {
            try {
                if (audioClient != null) vtInt(audioClient, 11);
            } catch (Throwable ignored) {}

            try {
                if (captureClient != null) {
                    release(captureClient);
                    captureClient = null;
                }
            } catch (Throwable ignored) {}

            try {
                if (audioClient != null) {
                    release(audioClient);
                    audioClient = null;
                }
            } catch (Throwable ignored) {}

            if (mixFmtPtr != null) {
                try { Ole32.INSTANCE.CoTaskMemFree(mixFmtPtr); } catch (Throwable ignored) {}
            }
            if (device != null) release(device);
            if (enumerator != null) release(enumerator);
            if (weInitializedCom) {
                try { Ole32.INSTANCE.CoUninitialize(); } catch (Throwable ignored) {}
            }
            running = false;
            Log.info("WasapiLoopback: stopped");
        }
    }

    // ---- Хелперы: выбор движка и отправка с учётом deviceName ----

    private VoskEngine.Stream openStream() throws java.io.IOException {
        if (engine != null) return engine.createStream();   // ← было engine.newStream()
        return VoskEngine.newStream();
    }

    private void sendRecognized(TranscriptClient tc, String text) {
        if (tc == null || text == null || text.isEmpty()) return;
        if (deviceName != null) tc.sendRecognized(text, deviceName);
        else                    tc.sendRecognized(text);
    }

    private void sendPartial(TranscriptClient tc, String text) {
        if (tc == null || text == null || text.isEmpty()) return;
        if (deviceName != null) tc.sendPartial(text, deviceName);
        else                    tc.sendPartial(text);
    }

    // ============================================================
    //  Активация интерфейсов
    // ============================================================

    private static Pointer activateAudioClient(Pointer device) {
        Memory iid = new Memory(16);
        writeGuid(iid, WasapiStructs.IID_IAudioClient);
        Memory outPtr = new Memory(Native.POINTER_SIZE);
        int rc = vtInt(device, 3, iid, WasapiStructs.CLSCTX_ALL, null, outPtr);
        if (rc < 0) return null;
        return outPtr.getPointer(0);
    }

    private static Pointer activateCaptureClient(Pointer audioClient) {
        Memory iid = new Memory(16);
        writeGuid(iid, WasapiStructs.IID_IAudioCaptureClient);
        Memory outPtr = new Memory(Native.POINTER_SIZE);
        int rc = vtInt(audioClient, 14, iid, outPtr);
        if (rc < 0) return null;
        return outPtr.getPointer(0);
    }

    // ============================================================
    //  Конвертация формата
    // ============================================================

    private static float[] decodeToMonoFloat(byte[] raw, Format fmt) {
        int ch = fmt.channels;
        int bps = fmt.bitsPerSample / 8;
        int frameSize = bps * ch;
        int frames = raw.length / frameSize;
        if (frames <= 0) return new float[0];

        float[] mono = new float[frames];
        for (int i = 0; i < frames; i++) {
            float sum = 0f;
            for (int c = 0; c < ch; c++) {
                int off = i * frameSize + c * bps;
                float sample;
                if (fmt.isFloat) {
                    if (bps == 4) {
                        int v = ((raw[off + 3] & 0xFF) << 24)
                                | ((raw[off + 2] & 0xFF) << 16)
                                | ((raw[off + 1] & 0xFF) << 8)
                                |  (raw[off] & 0xFF);
                        sample = Float.intBitsToFloat(v);
                    } else {
                        sample = 0f;
                    }
                } else {
                    if (bps == 2) {
                        short s = (short) ((raw[off + 1] << 8) | (raw[off] & 0xFF));
                        sample = s / 32768f;
                    } else if (bps == 3) {
                        int v = (raw[off] & 0xFF)
                                | ((raw[off + 1] & 0xFF) << 8)
                                | (raw[off + 2] << 16);
                        if ((v & 0x800000) != 0) v |= 0xFF000000;
                        sample = v / 8388608f;
                    } else if (bps == 4) {
                        int v = ((raw[off + 3] & 0xFF) << 24)
                                | ((raw[off + 2] & 0xFF) << 16)
                                | ((raw[off + 1] & 0xFF) << 8)
                                |  (raw[off] & 0xFF);
                        sample = v / 2147483648f;
                    } else {
                        sample = 0f;
                    }
                }
                sum += sample;
            }
            mono[i] = sum / ch;
        }
        return mono;
    }

    private static float[] resample(float[] in, int srcRate, int dstRate) {
        if (srcRate == dstRate || in.length == 0) return in;
        double ratio = (double) srcRate / dstRate;
        int outLen = (int) Math.round(in.length / ratio);
        if (outLen <= 0) return new float[0];
        float[] out = new float[outLen];
        for (int i = 0; i < outLen; i++) {
            double pos = i * ratio;
            int idx = (int) pos;
            double frac = pos - idx;
            if (idx + 1 < in.length) {
                out[i] = (float) (in[idx] * (1 - frac) + in[idx + 1] * frac);
            } else {
                out[i] = in[Math.min(idx, in.length - 1)];
            }
        }
        return out;
    }

    private static byte[] floatToInt16Le(float[] samples) {
        byte[] out = new byte[samples.length * 2];
        for (int i = 0; i < samples.length; i++) {
            float s = Math.max(-1f, Math.min(1f, samples[i]));
            short v = (short) Math.round(s * 32767f);
            out[i * 2]     = (byte) (v & 0xFF);
            out[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return out;
    }

    // ============================================================
    //  COM-вызовы (низкоуровневые vtable)
    // ============================================================

    private static final int CC = Platform.isWindows()
            ? Function.ALT_CONVENTION
            : Function.C_CONVENTION;

    private static int vtInt(Pointer obj, int idx, Object... args) {
        Pointer vtable = obj.getPointer(0);
        Pointer fnPtr = vtable.getPointer((long) idx * Native.POINTER_SIZE);
        Function fn = Function.getFunction(fnPtr, CC, null);
        Object[] full = new Object[args.length + 1];
        full[0] = obj;
        System.arraycopy(args, 0, full, 1, args.length);
        Object r = fn.invoke(Integer.class, full);
        return (r instanceof Number) ? ((Number) r).intValue() : 0;
    }

    private static void release(Pointer obj) {
        try { vtInt(obj, 2); } catch (Throwable ignored) {}
    }

    private static int initCom() {
        return Ole32.INSTANCE.CoInitializeEx(null, WasapiStructs.COINIT_APARTMENTTHREADED);
    }

    private static Pointer createDeviceEnumerator() {
        Memory clsid = new Memory(16);
        writeGuid(clsid, WasapiStructs.CLSID_MMDeviceEnumerator);
        Memory iid = new Memory(16);
        writeGuid(iid, WasapiStructs.IID_IMMDeviceEnumerator);
        Memory outPtr = new Memory(Native.POINTER_SIZE);

        int hr = Ole32.INSTANCE.CoCreateInstance(clsid, null,
                WasapiStructs.CLSCTX_ALL, iid, outPtr);
        if (hr < 0) return null;
        return outPtr.getPointer(0);
    }

    private static Pointer getDeviceById(Pointer enumerator, String id) {
        Memory idMem = new Memory((id.length() + 1) * 2L);
        idMem.setWideString(0, id);
        Memory outPtr = new Memory(Native.POINTER_SIZE);
        int rc = vtInt(enumerator, 5, idMem, outPtr);
        if (rc < 0) return null;
        return outPtr.getPointer(0);
    }

    private static String readDeviceId(Pointer device) {
        Memory idOut = new Memory(Native.POINTER_SIZE);
        int rc = vtInt(device, 5, idOut);
        if (rc < 0) return null;
        Pointer p = idOut.getPointer(0);
        if (p == null) return null;
        try {
            return p.getWideString(0);
        } finally {
            try { Ole32.INSTANCE.CoTaskMemFree(p); } catch (Throwable ignored) {}
        }
    }

    private static String readFriendlyName(Pointer device) {
        Memory storeOut = new Memory(Native.POINTER_SIZE);
        int rc = vtInt(device, 4, 0, storeOut); // STGM_READ = 0
        if (rc < 0) return null;
        Pointer store = storeOut.getPointer(0);
        if (store == null) return null;
        try {
            Memory pkey = new Memory(20);
            writeGuid(pkey, WasapiStructs.PKEY_Device_FriendlyName_FMTID);
            pkey.setInt(16, WasapiStructs.PKEY_Device_FriendlyName_PID);

            Memory pv = new Memory(32);
            pv.clear();
            rc = vtInt(store, 5, pkey, pv);
            if (rc < 0) return null;

            short vt = pv.getShort(0);
            if ((vt & 0xFFFF) != WasapiStructs.VT_LPWSTR) return null;

            int ptrOff = (Native.POINTER_SIZE == 8) ? 8 : 4;
            Pointer strPtr = pv.getPointer(ptrOff);
            if (strPtr == null) return null;
            String result = strPtr.getWideString(0);

            try { Ole32.INSTANCE.PropVariantClear(pv); } catch (Throwable ignored) {}
            return result;
        } finally {
            release(store);
        }
    }

    // ============================================================
    //  Разбор WAVEFORMATEX / EXTENSIBLE
    // ============================================================

    private static final class Format {
        int sampleRate;
        int channels;
        int bitsPerSample;
        boolean isFloat;
    }

    private static Format parseWaveFormat(Pointer p) {
        if (p == null) throw new RuntimeException("null WAVEFORMATEX pointer");
        short wFormatTag = p.getShort(0);
        short nChannels  = p.getShort(2);
        int   nSamples   = p.getInt(4);
        short wBits      = p.getShort(14);

        int realFormat;
        if ((wFormatTag & 0xFFFF) == WasapiStructs.WAVE_FORMAT_EXTENSIBLE) {
            short sub = p.getShort(24);
            realFormat = sub & 0xFFFF;
        } else {
            realFormat = wFormatTag & 0xFFFF;
        }

        Format f = new Format();
        f.sampleRate = nSamples;
        f.channels = nChannels & 0xFFFF;
        f.bitsPerSample = wBits & 0xFFFF;
        if (realFormat == WasapiStructs.WAVE_FORMAT_IEEE_FLOAT) {
            f.isFloat = true;
        } else if (realFormat == WasapiStructs.WAVE_FORMAT_PCM) {
            f.isFloat = false;
        } else {
            throw new RuntimeException("Unsupported WAVE format tag: " + realFormat);
        }
        return f;
    }

    // ============================================================
    //  Утилиты
    // ============================================================

    private static void writeGuid(Memory mem, String uuid) {
        String[] p = uuid.split("-");
        mem.setInt(0, (int) Long.parseLong(p[0], 16));
        mem.setShort(4, (short) Integer.parseInt(p[1], 16));
        mem.setShort(6, (short) Integer.parseInt(p[2], 16));
        for (int i = 0; i < 2; i++) {
            mem.setByte(8 + i, (byte) Integer.parseInt(p[3].substring(i * 2, i * 2 + 2), 16));
        }
        for (int i = 0; i < 6; i++) {
            mem.setByte(10 + i, (byte) Integer.parseInt(p[4].substring(i * 2, i * 2 + 2), 16));
        }
    }

    private static String shorten(String s) {
        if (s == null) return "";
        return s.length() > 80 ? s.substring(0, 80) + "..." : s;
    }

    // ============================================================
    //  JNA-обёртка над ole32.dll
    // ============================================================

    interface Ole32 extends Library {
        Ole32 INSTANCE = Native.load("ole32", Ole32.class);
        int  CoInitializeEx(Pointer pvReserved, int dwCoInit);
        void CoUninitialize();
        int  CoCreateInstance(Pointer rclsid, Pointer pUnkOuter,
                              int dwClsContext, Pointer riid, Pointer ppv);
        void CoTaskMemFree(Pointer pv);
        int  PropVariantClear(Pointer pvar);
    }
}