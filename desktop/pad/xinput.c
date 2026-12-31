/*
 * Lets the Steam Controller and Switch controllers work without Steam and without a driver.
 *
 * Windows lists the first as a keyboard and mouse only, and the others as something few games understand. SDL (zlib
 * license) can read them, so this offers what SDL reads under the names of Windows' own Xbox controller functions. RomM TV reads its menus' buttons through it, and a
 * copy beside RetroArch does the same for games. Real Xbox controllers are passed on to Windows, one place later.
 */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#define SDL_MAIN_HANDLED
#include <SDL3/SDL.h>
#include <SDL3/SDL_main.h>
#include <stdlib.h>

typedef struct { WORD buttons; BYTE lt, rt; SHORT lx, ly, rx, ry; } Pad;
typedef struct { DWORD packet; Pad pad; } State;
typedef struct { WORD low, high; } Rumble;

static INIT_ONCE once = INIT_ONCE_STATIC_INIT;
static CRITICAL_SECTION lock;
static HANDLE looked;             /* set after the first look for a controller */
static State now;                 /* guarded by lock */
static Rumble rumble;             /* guarded by lock */
static volatile LONG here, first; /* what's connected now (see RommSteamPad); ever connected, so it keeps the first place */
static volatile LONG paused;      /* Switch controllers are left to someone else for now */
static BOOL game;                 /* started by RomM TV beside a game */

/* What's pressed, for RomM TV: it can't talk to the controller itself while the game does */
typedef struct { DWORD at; Pad pad; } Told;
static Told *told;

static DWORD(WINAPI *realGet)(DWORD, State *);
static DWORD(WINAPI *realSet)(DWORD, Rumble *);
static DWORD(WINAPI *realCaps)(DWORD, DWORD, void *);
static DWORD(WINAPI *realBattery)(DWORD, BYTE, void *);
static DWORD(WINAPI *realKeys)(DWORD, DWORD, void *);

static SHORT up(Sint16 v) { return v == -32768 ? 32767 : (SHORT)-v; } /* SDL counts down as positive, Xbox up */

static Pad readPad(SDL_Gamepad *g)
{
    /* In menus the button marked A confirms, wherever it is. Games go by place, like an Xbox controller. */
    BOOL swap = !game && SDL_GetGamepadButtonLabel(g, SDL_GAMEPAD_BUTTON_EAST) == SDL_GAMEPAD_BUTTON_LABEL_A;
    static const struct { SDL_GamepadButton from; WORD to; } map[] = {
        {SDL_GAMEPAD_BUTTON_DPAD_UP, 0x1}, {SDL_GAMEPAD_BUTTON_DPAD_DOWN, 0x2},
        {SDL_GAMEPAD_BUTTON_DPAD_LEFT, 0x4}, {SDL_GAMEPAD_BUTTON_DPAD_RIGHT, 0x8},
        {SDL_GAMEPAD_BUTTON_START, 0x10}, {SDL_GAMEPAD_BUTTON_BACK, 0x20},
        {SDL_GAMEPAD_BUTTON_LEFT_STICK, 0x40}, {SDL_GAMEPAD_BUTTON_RIGHT_STICK, 0x80},
        {SDL_GAMEPAD_BUTTON_LEFT_SHOULDER, 0x100}, {SDL_GAMEPAD_BUTTON_RIGHT_SHOULDER, 0x200},
        {SDL_GAMEPAD_BUTTON_GUIDE, 0x400},
        {SDL_GAMEPAD_BUTTON_SOUTH, 0x1000}, {SDL_GAMEPAD_BUTTON_EAST, 0x2000},
        {SDL_GAMEPAD_BUTTON_WEST, 0x4000}, {SDL_GAMEPAD_BUTTON_NORTH, 0x8000},
    };
    Pad p = {0};
    for (int i = 0; i < (int)SDL_arraysize(map); i++)
        if (SDL_GetGamepadButton(g, map[i].from)) p.buttons |= map[i].to;
    if (swap) p.buttons = (WORD)((p.buttons & ~0x3000) | ((p.buttons & 0x1000) << 1) | ((p.buttons & 0x2000) >> 1));
    p.lt = (BYTE)(SDL_GetGamepadAxis(g, SDL_GAMEPAD_AXIS_LEFT_TRIGGER) >> 7);
    p.rt = (BYTE)(SDL_GetGamepadAxis(g, SDL_GAMEPAD_AXIS_RIGHT_TRIGGER) >> 7);
    p.lx = SDL_GetGamepadAxis(g, SDL_GAMEPAD_AXIS_LEFTX);
    p.ly = up(SDL_GetGamepadAxis(g, SDL_GAMEPAD_AXIS_LEFTY));
    p.rx = SDL_GetGamepadAxis(g, SDL_GAMEPAD_AXIS_RIGHTX);
    p.ry = up(SDL_GetGamepadAxis(g, SDL_GAMEPAD_AXIS_RIGHTY));
    return p;
}

/* For the build's own test: a made-up controller that taps A, then holds Start + Select to quit */
static SDL_Joystick *pretend(void)
{
    SDL_VirtualJoystickDesc d;
    SDL_INIT_INTERFACE(&d);
    d.type = SDL_JOYSTICK_TYPE_GAMEPAD;
    d.naxes = SDL_GAMEPAD_AXIS_COUNT;
    d.nbuttons = SDL_GAMEPAD_BUTTON_COUNT;
    d.name = "Pretend controller";
    return SDL_OpenJoystick(SDL_AttachVirtualJoystick(&d));
}

/* Every controller there is, as one: any of them can use the menus */
static Pad together(SDL_Gamepad *const *pads, int n)
{
    Pad all = readPad(pads[0]);
    for (int i = 1; i < n; i++) {
        Pad p = readPad(pads[i]);
        all.buttons |= p.buttons;
        if (abs(p.lx) > abs(all.lx)) all.lx = p.lx;
        if (abs(p.ly) > abs(all.ly)) all.ly = p.ly;
    }
    return all;
}

static void switchPads(const char *on)
{
    SDL_SetHint(SDL_HINT_JOYSTICK_HIDAPI_SWITCH, on);
    SDL_SetHint(SDL_HINT_JOYSTICK_HIDAPI_JOY_CONS, on);
}

static DWORD WINAPI watch(void *unused)
{
    SDL_Gamepad *pads[8] = {NULL}, *pad = NULL;
    int count = 0;
    LONG was = 0;
    SDL_Joystick *fake = NULL;
    Rumble sent = {0, 0};
    Uint64 lookAt = 0, start, rumbleAt = 0;
    (void)unused;

    /* Only the ones that need it: everything else already works through Windows */
    SDL_SetHint(SDL_HINT_JOYSTICK_HIDAPI, "0");
    SDL_SetHint(SDL_HINT_JOYSTICK_HIDAPI_STEAM, "1");
    SDL_SetHint(SDL_HINT_JOYSTICK_HIDAPI_SWITCH_HOME_LED, "0");
    SDL_SetHint(SDL_HINT_JOYSTICK_HIDAPI_JOYCON_HOME_LED, "0");
    was = paused;
    switchPads(was ? "0" : "1");
    SDL_SetHint(SDL_HINT_JOYSTICK_RAWINPUT, "0");
    SDL_SetHint(SDL_HINT_JOYSTICK_WGI, "0");
    SDL_SetHint(SDL_HINT_JOYSTICK_GAMEINPUT, "0");
    SDL_SetHint(SDL_HINT_JOYSTICK_DIRECTINPUT, "0");
    SDL_SetHint(SDL_HINT_XINPUT_ENABLED, "0");
    SDL_SetHint(SDL_HINT_JOYSTICK_ALLOW_BACKGROUND_EVENTS, "1");
    SDL_SetHint(SDL_HINT_NO_SIGNAL_HANDLERS, "1");
    SDL_SetMainReady();
    if (!SDL_Init(SDL_INIT_GAMEPAD)) { SetEvent(looked); return 1; }
    if (GetEnvironmentVariableA("ROMM_PAD_TEST", NULL, 0)) fake = pretend();
    start = SDL_GetTicks();

    for (;;) {
        Uint64 t = SDL_GetTicks();
        if (was != paused) {
            was = paused;
            switchPads(was ? "0" : "1");
        }
        SDL_UpdateGamepads();
        SDL_FlushEvents(SDL_EVENT_FIRST, SDL_EVENT_LAST);
        if (fake) {
            SDL_SetJoystickVirtualButton(fake, SDL_GAMEPAD_BUTTON_SOUTH, (t / 150) % 2 == 0);
            SDL_SetJoystickVirtualButton(fake, SDL_GAMEPAD_BUTTON_START, t - start > 15000);
            SDL_SetJoystickVirtualButton(fake, SDL_GAMEPAD_BUTTON_BACK, t - start > 15000);
        }
        for (int i = 0; i < count; i++) {
            if (SDL_GamepadConnected(pads[i])) continue;
            SDL_CloseGamepad(pads[i]);
            pads[i--] = pads[--count];
            sent.low = sent.high = 0;
        }
        if (t >= lookAt) {
            int n = 0;
            SDL_JoystickID *ids = SDL_GetGamepads(&n);
            for (int i = 0; i < n && count < 8; i++)
                if (!SDL_GetGamepadFromID(ids[i]) && (pads[count] = SDL_OpenGamepad(ids[i])) != NULL) count++;
            SDL_free(ids);
            lookAt = t + 250;
        }
        pad = count ? pads[0] : NULL;
        {
            Pad p = {0};
            Rumble r;
            if (pad) p = game ? readPad(pad) : together(pads, count);
            EnterCriticalSection(&lock);
            if (memcmp(&p, &now.pad, sizeof p)) { now.pad = p; now.packet++; }
            r = rumble;
            LeaveCriticalSection(&lock);
            if (told && pad) { told->pad = p; told->at = GetTickCount(); }
            if (pad && (r.low != sent.low || r.high != sent.high || ((r.low || r.high) && t >= rumbleAt))) {
                SDL_RumbleGamepad(pad, r.low, r.high, r.low || r.high ? 2000 : 0);
                sent = r;
                rumbleAt = t + 1000;
            }
        }
        if (pad) InterlockedExchange(&first, 1);
        {
            LONG kind = 0;
            for (int i = 0; i < count; i++) {
                LONG k = SDL_GetGamepadVendor(pads[i]) == 0x057E ? 2 : 1;
                if (!kind || k < kind) kind = k;
            }
            InterlockedExchange(&here, kind);
        }
        if (pad || t - start > 3000) SetEvent(looked);
        SDL_Delay(pad ? 4 : 30);
    }
}

static BOOL CALLBACK begin(INIT_ONCE *o, void *p, void **c)
{
    WCHAR path[MAX_PATH + 20];
    HMODULE real;
    HANDLE t;
    UINT n = GetSystemDirectoryW(path, MAX_PATH);
    (void)o; (void)p; (void)c;
    /* The thread below never ends, so this must stay loaded whatever the program does */
    GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_PIN, (LPCWSTR)(void *)watch, &real);
    InitializeCriticalSection(&lock);
    looked = CreateEventW(NULL, TRUE, FALSE, NULL);
    game = GetEnvironmentVariableA("ROMM_PAD", NULL, 0) != 0;
    lstrcpyW(path + n, L"\\xinput1_4.dll");
    real = LoadLibraryW(path);
    if (real) {
        realGet = (void *)GetProcAddress(real, (LPCSTR)100);
        if (!realGet) realGet = (void *)GetProcAddress(real, "XInputGetState");
        realSet = (void *)GetProcAddress(real, "XInputSetState");
        realCaps = (void *)GetProcAddress(real, "XInputGetCapabilities");
        realBattery = (void *)GetProcAddress(real, "XInputGetBatteryInformation");
        realKeys = (void *)GetProcAddress(real, "XInputGetKeystroke");
    }
    if (game) {
        HANDLE m = CreateFileMappingW(INVALID_HANDLE_VALUE, NULL, PAGE_READWRITE, 0, sizeof(Told), L"Local\\RommTvPad");
        if (m) told = MapViewOfFile(m, FILE_MAP_WRITE, 0, 0, sizeof(Told));
    }
    if (game) first = 1; /* a sleeping controller keeps its place, and works again when it wakes */
    t = CreateThread(NULL, 0, watch, NULL, 0, NULL);
    if (t) CloseHandle(t); else SetEvent(looked);
    return TRUE;
}

static void ready(void)
{
    InitOnceExecuteOnce(&once, begin, NULL, NULL);
    /* RetroArch looks for controllers once, as it starts */
    if (game) WaitForSingleObject(looked, 4000);
}

/* Leaves Switch controllers alone (1) while another program talks to them, or reads them again (0) */
__declspec(dllexport) void WINAPI RommPadPause(int on) { InterlockedExchange(&paused, on); ready(); }

/* 1 while a Steam Controller is connected, 2 for a Switch controller, 0 for neither */
__declspec(dllexport) int WINAPI RommSteamPad(void) { ready(); return here; }

__declspec(dllexport) DWORD WINAPI XInputGetState(DWORD i, State *s)
{
    ready();
    if (!s) return ERROR_BAD_ARGUMENTS;
    if (first && i == 0) {
        if (!here && !game) return ERROR_DEVICE_NOT_CONNECTED;
        EnterCriticalSection(&lock);
        *s = now;
        LeaveCriticalSection(&lock);
        return ERROR_SUCCESS;
    }
    return realGet ? realGet(first ? i - 1 : i, s) : ERROR_DEVICE_NOT_CONNECTED;
}

__declspec(dllexport) DWORD WINAPI XInputSetState(DWORD i, Rumble *r)
{
    ready();
    if (!r) return ERROR_BAD_ARGUMENTS;
    if (first && i == 0) {
        EnterCriticalSection(&lock);
        rumble = *r;
        LeaveCriticalSection(&lock);
        return ERROR_SUCCESS;
    }
    return realSet ? realSet(first ? i - 1 : i, r) : ERROR_DEVICE_NOT_CONNECTED;
}

__declspec(dllexport) DWORD WINAPI XInputGetCapabilities(DWORD i, DWORD flags, void *caps)
{
    ready();
    if (!caps) return ERROR_BAD_ARGUMENTS;
    if (first && i == 0) {
        /* type, subtype, flags, then every button and motor it could have */
        BYTE *b = caps;
        memset(b, 0, 20);
        b[0] = 1; b[1] = 1;
        memset(b + 4, 0xFF, 16);
        return ERROR_SUCCESS;
    }
    return realCaps ? realCaps(first ? i - 1 : i, flags, caps) : ERROR_DEVICE_NOT_CONNECTED;
}

__declspec(dllexport) DWORD WINAPI XInputGetBatteryInformation(DWORD i, BYTE type, void *info)
{
    ready();
    if (first && i == 0) return ERROR_DEVICE_NOT_CONNECTED;
    return realBattery ? realBattery(first ? i - 1 : i, type, info) : ERROR_DEVICE_NOT_CONNECTED;
}

__declspec(dllexport) DWORD WINAPI XInputGetKeystroke(DWORD i, DWORD reserved, void *key)
{
    ready();
    if (first && i == 0) return ERROR_EMPTY;
    return realKeys ? realKeys(first && i != 0xFF ? i - 1 : i, reserved, key) : ERROR_DEVICE_NOT_CONNECTED;
}

__declspec(dllexport) void WINAPI XInputEnable(BOOL on) { (void)on; }
