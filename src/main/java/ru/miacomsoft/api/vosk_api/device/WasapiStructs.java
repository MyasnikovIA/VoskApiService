package ru.miacomsoft.api.vosk_api.device;

import com.sun.jna.Structure;

/**
 * Native-структуры и константы для Windows Core Audio (WASAPI).
 * Используется в {@link WasapiLoopback}.
 *
 * Только Windows. На других ОС этот класс не задействован.
 */
public final class WasapiStructs {

    private WasapiStructs() {}

    // ============================================================
    //  GUID — 16 байт
    // ============================================================
    // typedef struct _GUID {
    //     DWORD Data1;      // 4 bytes
    //     WORD  Data2;      // 2 bytes
    //     WORD  Data3;      // 2 bytes
    //     BYTE  Data4[8];   // 8 bytes
    // } GUID;

    @Structure.FieldOrder({"data1", "data2", "data3", "data4"})
    public static class GUID extends Structure {
        public int data1;
        public short data2;
        public short data3;
        public byte[] data4 = new byte[8];

        public GUID() {}

        public GUID(String uuid) {
            // Формат: "BCDE0395-E52F-467C-8E3D-C4579291692E"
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
    // typedef struct tWAVEFORMATEX {
    //     WORD  wFormatTag;       // 2
    //     WORD  nChannels;        // 2
    //     DWORD nSamplesPerSec;   // 4
    //     DWORD nAvgBytesPerSec;  // 4
    //     WORD  nBlockAlign;      // 2
    //     WORD  wBitsPerSample;   // 2
    //     WORD  cbSize;           // 2
    // } WAVEFORMATEX;             // = 18 байт
    //
    // ВАЖНО: JNA по умолчанию выравнивает структуру до 4 байт → размер
    // в памяти JNA = 20 байт. Но мы ЭТУ структуру только читаем из
    // памяти, выделенной CoTaskMemAlloc (18 или 40 байт). Смещения полей
    // (0, 2, 4, 8, 12, 14, 16) совпадают с Windows — читаем корректно.
    // В WASAPI мы передаём ИСХОДНЫЙ указатель fmtPtr, а не этот struct.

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

    // PKEY_Device_FriendlyName = {A45C254E-DF1C-4EFD-8020-67D146A850E0}, 14
    public static final String PKEY_Device_FriendlyName_FMTID = "A45C254E-DF1C-4EFD-8020-67D146A850E0";
    public static final int    PKEY_Device_FriendlyName_PID   = 14;

    // ============================================================
    //  Константы COM / WASAPI
    // ============================================================

    public static final int CLSCTX_ALL = 0x17;

    // EDataFlow
    public static final int eRender  = 0; // устройства воспроизведения (наушники, динамики)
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

    // AUDCLNT_BUFFERFLAGS_*
    public static final int AUDCLNT_BUFFERFLAGS_DATA_DISCONTINUITY = 0x1;
    public static final int AUDCLNT_BUFFERFLAGS_SILENT             = 0x2;
}