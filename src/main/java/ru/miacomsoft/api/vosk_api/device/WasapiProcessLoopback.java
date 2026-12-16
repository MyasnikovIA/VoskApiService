package ru.miacomsoft.api.vosk_api.device;

import com.sun.jna.AltCallingConvention;
import com.sun.jna.Callback;
import com.sun.jna.CallbackReference;
import com.sun.jna.Function;
import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.win32.StdCallLibrary;
import ru.miacomsoft.api.vosk_api.Log;
import ru.miacomsoft.api.vosk_api.client.TranscriptClient;
import ru.miacomsoft.api.vosk_api.vosk.VoskEngine;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Захват звука конкретного процесса (Application Loopback API,
 * Windows 10 2004+ / build 19041+).
 *
 * Поддерживает одиночный и многоканальный режимы.
 */
public final class WasapiProcessLoopback implements AudioSource {

    private static final long BUFFER_DURATION_HNS = 500L * 10_000L;
    private static final int  IDLE_SLEEP_MS       = 10;
    private static final long COMPLETION_TIMEOUT_MS = 10_000;

    private final long       pid;
    private final String     processName;
    private final int        targetSampleRate;
    private final VoskEngine engine;     // nullable
    private final String     deviceName; // nullable

    private volatile boolean running = false;
    private Thread thread;
    private volatile Pointer audioClient;
    private volatile Pointer captureClient;

    // ---- Completion handler state ----
    private final CountDownLatch completionLatch = new CountDownLatch(1);
    private volatile int     activateResult = -1;
    private volatile Pointer activatedAudioClient = null;

    // ---- Keep callbacks/memory alive ----
    @SuppressWarnings("FieldMayBeFinal")
    private Object[] callbackRefs;
    private Memory   comObjMemory;
    private Memory   vtableMemory;

    // ---- Совместимый конструктор ----

    public WasapiProcessLoopback(AudioDeviceEntry device, int targetSampleRate) {
        this(device, targetSampleRate, null, null);
    }

    // ---- Многоканальный конструктор ----

    public WasapiProcessLoopback(AudioDeviceEntry device, int targetSampleRate,
                                 VoskEngine engine, String deviceName) {
        if (device == null) throw new IllegalArgumentException("device is null");
        if (!device.isProcess()) {
            throw new IllegalArgumentException("device is not PROCESS: " + device.type);
        }
        if (!WindowsVersion.supportsProcessLoopback()) {
            throw new IllegalStateException(
                    "Process loopback not supported on this OS "
                            + "(requires Windows 10 2004+ / build "
                            + WindowsVersion.MIN_BUILD_PROCESS_LOOPBACK + "+)");
        }
        this.pid = parsePid(device.id);
        this.processName = device.name;
        this.targetSampleRate = targetSampleRate;
        this.engine = engine;
        this.deviceName = (deviceName == null || deviceName.isBlank())
                ? null : deviceName;
    }

    private static long parsePid(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid PID: '" + s + "'", e);
        }
    }

    // ============================================================
    //  Публичный API
    // ============================================================

    @Override
    public void start() {
        if (!WindowsVersion.supportsProcessLoopback()) {
            Log.error("WasapiProcessLoopback: not supported on this OS");
            return;
        }
        if (running) return;
        running = true;
        thread = new Thread(this::run, "wasapi-process-loopback");
        thread.setDaemon(true);
        thread.start();
        Log.info("WasapiProcessLoopback started (process='" + processName
                + "', pid=" + pid + ", sampleRate=" + targetSampleRate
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
        Log.info("WasapiProcessLoopback stopped");
    }

    @Override
    public boolean isRunning() {
        return running && thread != null && thread.isAlive();
    }

    // ============================================================
    //  Capture loop
    // ============================================================

    private void run() {
        int hr = initCom();
        boolean weInitializedCom = (hr == 0 || hr == 1);

        Memory propVariantMem      = null;
        Memory activationParamsMem = null;
        Memory devicePathMem       = null;
        Memory iidAudioClientMem   = null;
        Pointer activationOperation = null;

        try {
            buildCompletionHandler();

            activationParamsMem = new Memory(WasapiStructs.AUDIOCLIENT_ACTIVATION_PARAMS_SIZE);
            activationParamsMem.clear();
            activationParamsMem.setInt(0,
                    WasapiStructs.AUDIOCLIENT_ACTIVATION_TYPE_PROCESS_LOOPBACK);
            activationParamsMem.setInt(4, (int) pid);
            activationParamsMem.setInt(8,
                    WasapiStructs.PROCESS_LOOPBACK_MODE_INCLUDE_TARGET_PROCESS_TREE);

            propVariantMem = buildPropVariantBlob(
                    activationParamsMem,
                    WasapiStructs.AUDIOCLIENT_ACTIVATION_PARAMS_SIZE);

            String devicePath = WasapiStructs.VIRTUAL_AUDIO_DEVICE_PROCESS_LOOPBACK;
            devicePathMem = new Memory((devicePath.length() + 1) * 2L);
            devicePathMem.setWideString(0, devicePath);

            iidAudioClientMem = new Memory(16);
            writeGuid(iidAudioClientMem, WasapiStructs.IID_IAudioClient);

            Memory opOut = new Memory(Native.POINTER_SIZE);
            hr = Mmdevapi.INSTANCE.ActivateAudioInterfaceAsync(
                    devicePathMem,
                    iidAudioClientMem,
                    propVariantMem,
                    comObjMemory,
                    opOut);
            if (hr < 0) {
                Log.error("WasapiProcessLoopback: ActivateAudioInterfaceAsync failed: 0x"
                        + Integer.toHexString(hr));
                return;
            }
            activationOperation = opOut.getPointer(0);
            if (activationOperation == null) {
                Log.error("WasapiProcessLoopback: activation operation is null");
                return;
            }

            if (!completionLatch.await(COMPLETION_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                Log.error("WasapiProcessLoopback: activation timed out ("
                        + COMPLETION_TIMEOUT_MS + " ms)");
                return;
            }

            if (activateResult < 0) {
                Log.error("WasapiProcessLoopback: activation failed: 0x"
                        + Integer.toHexString(activateResult));
                return;
            }

            Pointer ac = activatedAudioClient;
            if (ac == null) {
                Log.error("WasapiProcessLoopback: activated interface is null");
                return;
            }
            audioClient = ac;

            Memory fmtOut = new Memory(Native.POINTER_SIZE);
            int rc = vtInt(ac, 8, fmtOut);
            if (rc < 0) {
                Log.error("WasapiProcessLoopback: GetMixFormat failed: 0x"
                        + Integer.toHexString(rc));
                return;
            }
            Pointer mixFmtPtr = fmtOut.getPointer(0);
            if (mixFmtPtr == null) {
                Log.error("WasapiProcessLoopback: mix format pointer is null");
                return;
            }

            Format mixFmt;
            try {
                mixFmt = parseWaveFormat(mixFmtPtr);
                Log.info(String.format(
                        "WasapiProcessLoopback: mix format = %d Hz, %d ch, %d bit, %s",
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
                    Log.error("WasapiProcessLoopback: Initialize failed: 0x"
                            + Integer.toHexString(rc));
                    return;
                }
            } finally {
                try { Ole32.INSTANCE.CoTaskMemFree(mixFmtPtr); } catch (Throwable ignored) {}
            }

            Pointer cc = activateCaptureClient(ac);
            if (cc == null) {
                Log.error("WasapiProcessLoopback: IAudioCaptureClient activation failed");
                return;
            }
            captureClient = cc;

            rc = vtInt(ac, 10);
            if (rc < 0) {
                Log.error("WasapiProcessLoopback: Start failed: 0x"
                        + Integer.toHexString(rc));
                return;
            }
            Log.info("WasapiProcessLoopback: capturing (pid=" + pid + ")...");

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
                        Log.warn("WasapiProcessLoopback: GetNextPacketSize failed: 0x"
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
                        Log.warn("WasapiProcessLoopback: GetBuffer failed: 0x"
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
                                Log.info("WasapiProcessLoopback: RECOGNIZED ("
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

                    rc = vtInt(cc, 4, numFrames);
                    if (rc < 0) {
                        Log.warn("WasapiProcessLoopback: ReleaseBuffer failed: 0x"
                                + Integer.toHexString(rc));
                    }
                }

                String tail = stream.finish();
                if (tail != null && !tail.isEmpty()) {
                    Log.info("WasapiProcessLoopback: RECOGNIZED (tail): " + shorten(tail));
                    sendRecognized(tc, tail);
                }
            }

        } catch (InterruptedException ie) {
            // stop() — нормальное завершение
        } catch (Throwable t) {
            Log.error("WasapiProcessLoopback: capture failed: " + t.getMessage(), t);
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

            try {
                if (activationOperation != null) release(activationOperation);
            } catch (Throwable ignored) {}

            if (weInitializedCom) {
                try { Ole32.INSTANCE.CoUninitialize(); } catch (Throwable ignored) {}
            }
            running = false;
            Log.info("WasapiProcessLoopback: stopped");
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
    //  Фиктивный COM-объект IActivateAudioInterfaceCompletionHandler
    // ============================================================

    private void buildCompletionHandler() {
        vtableMemory = new Memory(4 * Native.POINTER_SIZE);
        comObjMemory = new Memory(Native.POINTER_SIZE);
        comObjMemory.setPointer(0, vtableMemory);

        QueryInterfaceFn qi = (Pointer thisPtr, Pointer riid, Pointer ppv) -> {
            return WasapiStructs.E_NOINTERFACE;
        };
        RefCountFn addRef = (Pointer thisPtr) -> 1;
        RefCountFn release = (Pointer thisPtr) -> 0;
        ActivateCompletedFn activateCompleted = (Pointer thisPtr, Pointer op) -> {
            try {
                Memory hrOut = new Memory(4);
                Memory ifaceOut = new Memory(Native.POINTER_SIZE);
                int rc = vtInt(op, 3, hrOut, ifaceOut);
                if (rc >= 0) {
                    int res = hrOut.getInt(0);
                    activateResult = res;
                    if (res >= 0) {
                        Pointer unk = ifaceOut.getPointer(0);
                        if (unk != null) {
                            activatedAudioClient = unk;
                        }
                    }
                } else {
                    Log.warn("WasapiProcessLoopback: GetActivateResult call failed: 0x"
                            + Integer.toHexString(rc));
                }
            } catch (Throwable t) {
                Log.error("WasapiProcessLoopback: callback error: " + t.getMessage(), t);
            } finally {
                completionLatch.countDown();
            }
            return 0;
        };

        vtableMemory.setPointer(0, CallbackReference.getFunctionPointer(qi));
        vtableMemory.setPointer(1L * Native.POINTER_SIZE,
                CallbackReference.getFunctionPointer(addRef));
        vtableMemory.setPointer(2L * Native.POINTER_SIZE,
                CallbackReference.getFunctionPointer(release));
        vtableMemory.setPointer(3L * Native.POINTER_SIZE,
                CallbackReference.getFunctionPointer(activateCompleted));

        callbackRefs = new Object[]{ qi, addRef, release, activateCompleted };
    }

    // ============================================================
    //  PROPVARIANT (VT_BLOB)
    // ============================================================

    private static Memory buildPropVariantBlob(Memory dataPtr, int dataLen) {
        int size = (Native.POINTER_SIZE == 8) ? 24 : 16;
        Memory mem = new Memory(size);
        mem.clear();

        mem.setShort(0, (short) WasapiStructs.VT_BLOB);
        mem.setInt(8, dataLen);

        if (Native.POINTER_SIZE == 8) {
            mem.setPointer(16, dataPtr);
        } else {
            mem.setPointer(12, dataPtr);
        }
        return mem;
    }

    // ============================================================
    //  Активация IAudioCaptureClient
    // ============================================================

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
    //  COM-вызовы (vtable)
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
    //  Callback interfaces (COM-совместимые, stdcall)
    // ============================================================

    private interface QueryInterfaceFn extends Callback, AltCallingConvention {
        int invoke(Pointer thisPtr, Pointer riid, Pointer ppv);
    }

    private interface RefCountFn extends Callback, AltCallingConvention {
        int invoke(Pointer thisPtr);
    }

    private interface ActivateCompletedFn extends Callback, AltCallingConvention {
        int invoke(Pointer thisPtr, Pointer activateOperation);
    }

    // ============================================================
    //  JNA-обёртки над DLL
    // ============================================================

    interface Mmdevapi extends StdCallLibrary {
        Mmdevapi INSTANCE = Native.load("mmdevapi", Mmdevapi.class);

        int ActivateAudioInterfaceAsync(
                Pointer deviceInterfacePath,
                Pointer riid,
                Pointer activationParams,
                Pointer completionHandler,
                Pointer activationOperation);
    }

    interface Ole32 extends Library {
        Ole32 INSTANCE = Native.load("ole32", Ole32.class);

        int  CoInitializeEx(Pointer pvReserved, int dwCoInit);
        void CoUninitialize();
        void CoTaskMemFree(Pointer pv);
    }
}