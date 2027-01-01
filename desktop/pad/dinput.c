/*
 * RetroArch only uses Xbox-style controllers that DirectInput lists too, and Windows doesn't list the Steam
 * Controller there. Beside RetroArch, this passes everything on to Windows' own DirectInput and adds one entry
 * to the list; RetroArch then reads the controller through xinput.c.
 */
#define DIRECTINPUT_VERSION 0x0800
#define CINTERFACE
#define COBJMACROS
#include <windows.h>
#include <initguid.h>
#include <dinput.h>

typedef struct { IDirectInput8WVtbl *lpVtbl; IDirectInput8W *real; LONG refs; BOOL wide; } Input;

/* A wired Xbox 360 controller's, which RetroArch takes for an Xbox-style one. SteamPad.kt adds button settings for NAME. */
static const GUID product = {0x028E045E, 0, 0, {0, 0, 'P', 'I', 'D', 'V', 'I', 'D'}};
static const GUID instance = {0x526F6D4D, 0x5456, 0x5041, {0x44, 1, 2, 3, 4, 5, 6, 7}};
#define NAME "Steam Controller (RomM TV)"
#define WIDEN2(x) L##x
#define WIDEN(x) WIDEN2(x)
#define REAL(p) (((Input *)(p))->real)

static HRESULT WINAPI query(IDirectInput8W *p, REFIID id, void **out)
{
    if (IsEqualGUID(id, &IID_IUnknown) || IsEqualGUID(id, ((Input *)p)->wide ? &IID_IDirectInput8W : &IID_IDirectInput8A)) {
        InterlockedIncrement(&((Input *)p)->refs);
        *out = p;
        return S_OK;
    }
    return IDirectInput8_QueryInterface(REAL(p), id, out);
}
static ULONG WINAPI addRef(IDirectInput8W *p) { return InterlockedIncrement(&((Input *)p)->refs); }
static ULONG WINAPI release(IDirectInput8W *p)
{
    ULONG left = InterlockedDecrement(&((Input *)p)->refs);
    if (!left) { IDirectInput8_Release(REAL(p)); HeapFree(GetProcessHeap(), 0, p); }
    return left;
}
static HRESULT WINAPI createDevice(IDirectInput8W *p, REFGUID g, LPDIRECTINPUTDEVICE8W *d, LPUNKNOWN u)
{
    /* It's only named, never read, here: any real device will do */
    return IDirectInput8_CreateDevice(REAL(p), !memcmp(g, &instance, sizeof(GUID) - 1) ? &GUID_SysMouse : g, d, u);
}
/*
 * Windows does list Switch and PlayStation controllers, as something other than Xbox-style ones. RetroArch would give
 * the same controller a second player that way, so the ones xinput.c already reads are left out.
 */
typedef struct { LPDIENUMDEVICESCALLBACKW each; LPVOID data; WORD known[8][2]; int many; } Filter;
typedef struct { DWORD id; WORD vendor, product; BYTE rest[60]; } About; /* as in xinput.c */

/* The start of both kinds of DIDEVICEINSTANCE is the same, and this only needs that */
static BOOL CALLBACK others(LPCDIDEVICEINSTANCEW d, LPVOID p)
{
    Filter *f = p;
    for (int i = 0; i < f->many; i++)
        if (d->guidProduct.Data1 == (DWORD)MAKELONG(f->known[i][0], f->known[i][1])) return DIENUM_CONTINUE;
    return f->each(d, f->data);
}

static void fillFilter(Filter *f)
{
    About all[8];
    HMODULE m = LoadLibraryA("xinput1_4.dll");
    int(WINAPI *pads)(About *, int) = m ? (void *)GetProcAddress(m, "RommPads") : NULL;
    f->many = pads ? pads(all, 8) : 0;
    for (int i = 0; i < f->many; i++) { f->known[i][0] = all[i].vendor; f->known[i][1] = all[i].product; }
}

static HRESULT WINAPI enumDevices(IDirectInput8W *p, DWORD type, LPDIENUMDEVICESCALLBACKW each, LPVOID data, DWORD flags)
{
    char text[8];
    /* As many as RomM TV says it reads for the game */
    int many = GetEnvironmentVariableA("ROMM_PADS", text, sizeof text) ? text[0] - '0' : 1;
    for (int n = 0; n < many && (type == DI8DEVCLASS_GAMECTRL || type == DI8DEVCLASS_ALL); n++) {
        BOOL more;
        if (((Input *)p)->wide) {
            DIDEVICEINSTANCEW d;
            ZeroMemory(&d, sizeof d);
            d.dwSize = sizeof d; d.guidInstance = instance; d.guidInstance.Data4[7] = (BYTE)(7 + n); d.guidProduct = product;
            d.dwDevType = DI8DEVTYPE_GAMEPAD | (DI8DEVTYPEGAMEPAD_STANDARD << 8);
            lstrcpyW(d.tszInstanceName, WIDEN(NAME)); lstrcpyW(d.tszProductName, WIDEN(NAME));
            more = each(&d, data);
        } else {
            DIDEVICEINSTANCEA d;
            ZeroMemory(&d, sizeof d);
            d.dwSize = sizeof d; d.guidInstance = instance; d.guidInstance.Data4[7] = (BYTE)(7 + n); d.guidProduct = product;
            d.dwDevType = DI8DEVTYPE_GAMEPAD | (DI8DEVTYPEGAMEPAD_STANDARD << 8);
            lstrcpyA(d.tszInstanceName, NAME); lstrcpyA(d.tszProductName, NAME);
            more = ((LPDIENUMDEVICESCALLBACKA)each)(&d, data);
        }
        if (more == DIENUM_STOP) return DI_OK;
    }
    {
        Filter f = {each, data, {{0}}, 0};
        fillFilter(&f);
        return IDirectInput8_EnumDevices(REAL(p), type, others, &f, flags);
    }
}
static HRESULT WINAPI status(IDirectInput8W *p, REFGUID g) { return IDirectInput8_GetDeviceStatus(REAL(p), g); }
static HRESULT WINAPI panel(IDirectInput8W *p, HWND w, DWORD f) { return IDirectInput8_RunControlPanel(REAL(p), w, f); }
static HRESULT WINAPI initialize(IDirectInput8W *p, HINSTANCE i, DWORD v) { return IDirectInput8_Initialize(REAL(p), i, v); }
static HRESULT WINAPI find(IDirectInput8W *p, REFGUID g, LPCWSTR n, LPGUID o) { return IDirectInput8_FindDevice(REAL(p), g, n, o); }
static HRESULT WINAPI semantics(IDirectInput8W *p, LPCWSTR n, LPDIACTIONFORMATW f, LPDIENUMDEVICESBYSEMANTICSCBW c, LPVOID d, DWORD x)
{
    return IDirectInput8_EnumDevicesBySemantics(REAL(p), n, f, c, d, x);
}
static HRESULT WINAPI configure(IDirectInput8W *p, LPDICONFIGUREDEVICESCALLBACK c, LPDICONFIGUREDEVICESPARAMSW a, DWORD f, LPVOID d)
{
    return IDirectInput8_ConfigureDevices(REAL(p), c, a, f, d);
}
static IDirectInput8WVtbl table = {query, addRef, release, createDevice, enumDevices, status, panel, initialize, find, semantics, configure};

__declspec(dllexport) HRESULT WINAPI DirectInput8Create(HINSTANCE app, DWORD version, REFIID id, LPVOID *out, LPUNKNOWN outer)
{
    static HRESULT(WINAPI *real)(HINSTANCE, DWORD, REFIID, LPVOID *, LPUNKNOWN);
    HRESULT result;
    if (!real) {
        WCHAR path[MAX_PATH + 20];
        HMODULE m;
        lstrcpyW(path + GetSystemDirectoryW(path, MAX_PATH), L"\\dinput8.dll");
        m = LoadLibraryW(path);
        if (m) real = (void *)GetProcAddress(m, "DirectInput8Create");
        if (!real) return DIERR_GENERIC;
    }
    result = real(app, version, id, out, outer);
    if (SUCCEEDED(result) && GetEnvironmentVariableA("ROMM_PAD", NULL, 0)
        && (IsEqualGUID(id, &IID_IDirectInput8W) || IsEqualGUID(id, &IID_IDirectInput8A))) {
        Input *mine = HeapAlloc(GetProcessHeap(), 0, sizeof *mine);
        if (mine) {
            mine->lpVtbl = &table; mine->real = *out; mine->refs = 1;
            mine->wide = IsEqualGUID(id, &IID_IDirectInput8W);
            *out = mine;
        }
    }
    return result;
}
