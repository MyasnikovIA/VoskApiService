package ru.miacomsoft.api.vosk_api.device;

import com.sun.jna.Structure;

/**
 * Native-структуры и константы для Windows Core Audio (WASAPI).
 * Используется в {@link WasapiLoopback} и {@link WasapiProcessLoopback}.
 *
 * Только Windows. На других ОС этот класс не задействован.
 */
public final class WasapiStructs {

    private WasapiStructs() {}

    // ============================================================
    //  GUID — 16 байт
    // ============================================================

    @Structure.FieldOrder({"data1", "data2", "data3", "data4"})
    public static class GUID extends Structure {
        public int data1;
        public short data2;
        public short data3;
        public byte[] data4 = new byte[8];

        public GUID() {}

        public GUID(String uuid) {
            String[] p = uuid.split("-");
            if (p.length != 5) {
                throw new IllegalArgumentException("Bad GUID: " + uuid);
            }
            data1 = (int) Long.parseLong(p[0], 16);
            data2 = (short) Integer.parseInt(p[1], 16);
            data3 = (short) Integer.parseInt(p[2], 16);
            for (int i = 0; i < 2; i++) {
                data4[i] = (byte) Integer.parseInt(p[3].substring(i * 2, i * 2 + 2), 16);
            }
            for (int i = 0; i < 6; i++) {
                data4[2 + i] = (byte) Integer.parseInt(p[4].substring(i * 2, i * 2 + 2), 16);
            }
        }
    }

    // ============================================================
    //  WAVEFORMATEX
    // ============================================================

    @Structure.FieldOrder({"wFormatTag", "nChannels", "nSamplesPerSec",
            "nAvgBytesPerSec", "nBlockAlign", "wBitsPerSample",
            "cbSize"})
    public static class WAVEFORMATEX extends Structure {
        public short wFormatTag;
        public short nChannels;
        public int   nSamplesPerSec;
        public int   nAvgBytesPerSec;
        public short nBlockAlign;
        public short wBitsPerSample;
        public short cbSize;
    }

    // ============================================================
    //  CLSID / IID
    // ============================================================

    public static final String CLSID_MMDeviceEnumerator = "BCDE0395-E52F-467C-8E3D-C4579291692E";
    public static final String IID_IMMDeviceEnumerator  = "A95664D2-9614-4F35-A746-DE8DB63617E6";
    public static final String IID_IAudioClient         = "1CB9AD4C-DBFA-4c32-B178-C2F568A703B2";
    public static final String IID_IAudioCaptureClient  = "C8ADBD64-E71E-48a0-A4DE-185C395CD317";

    // Application Loopback (Windows 10 2004+)
    public static final String IID_IActivateAudioInterfaceCompletionHandler
            = "41D949AB-9862-444A-80F6-C261334DA5EB";
    public static final String IID_IActivateAudioInterfaceAsyncOperation
            = "72A22D78-CDE4-431D-B8CC-843A71199B6D";

    // PKEY_Device_FriendlyName
    public static final String PKEY_Device_FriendlyName_FMTID = "A45C254E-DF1C-4EFD-8020-67D146A850E0";
    public static final int    PKEY_Device_FriendlyName_PID   = 14;

    // ============================================================
    //  Константы COM / WASAPI
    // ============================================================

    public static final int CLSCTX_ALL = 0x17;

    // EDataFlow
    public static final int eRender  = 0;
    public static final int eCapture = 1;
    public static final int eAll     = 2;

    // ERole
    public static final int eConsole        = 0;
    public static final int eMultimedia     = 1;
    public static final int eCommunications = 2;

    // DEVICE_STATE_*
    public static final int DEVICE_STATE_ACTIVE     = 0x1;
    public static final int DEVICE_STATE_DISABLED   = 0x2;
    public static final int DEVICE_STATE_NOTPRESENT = 0x4;
    public static final int DEVICE_STATE_UNPLUGGED  = 0x8;

    // AUDCLNT_SHAREMODE_*
    public static final int AUDCLNT_SHAREMODE_SHARED    = 0;
    public static final int AUDCLNT_SHAREMODE_EXCLUSIVE = 1;

    // AUDCLNT_STREAMFLAGS_*
    public static final int AUDCLNT_STREAMFLAGS_LOOPBACK = 0x00020000;

    // PROPVARIANT vt
    public static final int VT_EMPTY  = 0;
    public static final int VT_LPWSTR = 31;
    public static final int VT_BLOB   = 0x41;

    // WAVE format tags
    public static final int WAVE_FORMAT_PCM        = 1;
    public static final int WAVE_FORMAT_IEEE_FLOAT = 3;
    public static final int WAVE_FORMAT_EXTENSIBLE = 0xFFFE;

    // WAVEFORMATEXTENSIBLE: первые 4 байта SubFormat GUID
    public static final int SUBFORMAT_PCM        = 1;
    public static final int SUBFORMAT_IEEE_FLOAT = 3;

    // COINIT_*
    public static final int COINIT_MULTITHREADED     = 0x0;
    public static final int COINIT_APARTMENTTHREADED = 0x2;

    // HRESULT
    public static final int S_OK                  = 0;
    public static final int S_FALSE               = 1;
    public static final int RPC_E_CHANGED_MODE    = 0x80010106;
    public static final int AUDCLNT_E_BUFFER_TOO_LARGE = 0x88890006;
    public static final int E_NOINTERFACE         = 0x80004002;

    // AUDCLNT_BUFFERFLAGS_*
    public static final int AUDCLNT_BUFFERFLAGS_DATA_DISCONTINUITY = 0x1;
    public static final int AUDCLNT_BUFFERFLAGS_SILENT             = 0x2;

    // ============================================================
    //  Application Loopback (Windows 10 2004+)
    // ============================================================
    // Device path для ActivateAudioInterfaceAsync
    //   #define VIRTUAL_AUDIO_DEVICE_PROCESS_LOOPBACK L"VAD\\Process_Loopback"
    public static final String VIRTUAL_AUDIO_DEVICE_PROCESS_LOOPBACK = "VAD\\Process_Loopback";

    // AUDIOCLIENT_ACTIVATION_TYPE
    public static final int AUDIOCLIENT_ACTIVATION_TYPE_DEFAULT          = 0;
    public static final int AUDIOCLIENT_ACTIVATION_TYPE_PROCESS_LOOPBACK = 1;

    // PROCESS_LOOPBACK_MODE
    public static final int PROCESS_LOOPBACK_MODE_INCLUDE_TARGET_PROCESS_TREE = 0;
    public static final int PROCESS_LOOPBACK_MODE_EXCLUDE_TARGET_PROCESS_TREE = 1;

    // Размер AUDIOCLIENT_ACTIVATION_PARAMS:
    //   ActivationType (4) + TargetProcessId (4) + ProcessLoopbackMode (4) = 12
    public static final int AUDIOCLIENT_ACTIVATION_PARAMS_SIZE = 12;
}