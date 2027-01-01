/*
 * Lets the Steam Controller, Switch and PlayStation controllers work without Steam and without a driver.
 *
 * Windows lists the first as a keyboard and mouse only, and the others as something few games understand. SDL (zlib
 * license) can read them, so this offers what SDL reads under the names of Windows' own Xbox controller functions. RomM TV reads its menus' buttons through it, and a
 * copy beside an emulator does the same for games. Real Xbox controllers are passed on to Windows.
 *
 * Beside a game it also decides who's player 1, 2, 3 and 4: see "the order" below.
 */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#define SDL_MAIN_HANDLED
#include <SDL3/SDL.h>
#include <SDL3/SDL_main.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>

typedef struct { WORD buttons; BYTE lt, rt; SHORT lx, ly, rx, ry; } Pad;
typedef struct { DWORD packet; Pad pad; } State;
typedef struct { WORD low, high; } Rumble;

static INIT_ONCE once = INIT_ONCE_STATIC_INIT;
static CRITICAL_SECTION lock;
static HANDLE looked;             /* set after the first look for a controller */
static State now;                 /* guarded by lock */
static volatile LONG here, first; /* what's connected now (see RommSteamPad); ever connected, so it keeps the first place */
static volatile LONG paused;      /* Switch and PlayStation controllers are left to someone else for now */
static BOOL game;                 /* started by RomM TV beside a game */

/*
 * The order. RomM TV gives it in ROMM_ORDER, and changes it during a game through shared memory: controllers by comma,
 * player 1 first. "S1a2b3c4d" is one SDL reads (see idOf), "S*" any of those, "X0" to "X3" Windows' own Xbox places,
 * and a "-" in front means games don't get it. One that's asleep keeps its place. Ones that aren't named come last.
 */
#define PLACES 4
#define MOST 8
typedef struct { BOOL sdl, off; DWORD id; int real; } Want;
typedef struct { LONG version; char order[252]; } Orders;
typedef struct { SDL_Gamepad *g; DWORD id; WORD vendor, product; State now; Rumble rumble, sent; Uint64 rumbleAt; char name[48]; } Mine;
typedef struct { int kind; /* 0 nobody, 1 SDL, 2 Windows */ DWORD id; int real; } Place;
static Want want[16];             /* these three: guarded by lock */
static int wants;
static Place place[PLACES];
static Mine mine[MOST];           /* changed by watch, under lock */
static int mines;
static BOOL realThere[4];
static Orders *orders;
static LONG ordersSeen;

/* What's pressed, for RomM TV: it can't talk to the controller itself while the game does */
typedef struct { DWORD at; Pad pad; } Told;
static Told *told;

static DWORD(WINAPI *realGet)(DWORD, State *);
static DWORD(WINAPI *realSet)(DWORD, Rumble *);
static DWORD(WINAPI *realCaps)(DWORD, DWORD, void *);
static DWORD(WINAPI *realBattery)(DWORD, BYTE, void *);
static DWORD(WINAPI *realKeys)(DWORD, DWORD, void *);
static DWORD(WINAPI *realCapsEx)(DWORD, DWORD, DWORD, void *); /* not documented: also tells what make it is */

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
static SDL_Joystick *pretend(const char *name)
{
    SDL_VirtualJoystickDesc d;
    SDL_INIT_INTERFACE(&d);
    d.type = SDL_JOYSTICK_TYPE_GAMEPAD;
    d.naxes = SDL_GAMEPAD_AXIS_COUNT;
    d.nbuttons = SDL_GAMEPAD_BUTTON_COUNT;
    d.name = name;
    return SDL_OpenJoystick(SDL_AttachVirtualJoystick(&d));
}

/* Every controller there is, as one: any of them can use the menus */
static Pad together(void)
{
    Pad all = {0};
    for (int i = 0; i < mines; i++) {
        Pad p = mine[i].now.pad;
        all.buttons |= p.buttons;
        if (abs(p.lx) > abs(all.lx)) all.lx = p.lx;
        if (abs(p.ly) > abs(all.ly)) all.ly = p.ly;
        if (abs(p.ry) > abs(all.ry)) all.ry = p.ry;
    }
    return all;
}

/* The same in every program, and as long as the controller is connected the same way */
static DWORD idOf(SDL_Gamepad *g)
{
    const char *from = SDL_GetGamepadPath(g);
    DWORD h = 2166136261u;
    if (!from || !*from) from = SDL_GetGamepadName(g);
    for (; from && *from; from++) h = (h ^ (BYTE)*from) * 16777619u;
    return h ? h : 1;
}

/* Under lock */
static void readOrder(const char *from)
{
    wants = 0;
    while (*from && wants < (int)SDL_arraysize(want)) {
        Want w = {0};
        if (*from == '-') { w.off = TRUE; from++; }
        if (*from == 'S') { w.sdl = TRUE; w.id = from[1] == '*' ? 0 : strtoul(from + 1, NULL, 16); want[wants++] = w; }
        else if (*from == 'X' && from[1] >= '0' && from[1] <= '3') { w.real = from[1] - '0'; want[wants++] = w; }
        from += strcspn(from, ",");
        if (*from) from++;
    }
}

/* Under lock: who sits where, by the order and what's connected */
static void arrange(void)
{
    BOOL usedMine[MOST] = {FALSE}, usedReal[4] = {FALSE};
    int n = 0;
    /* Named ones first, so "any" doesn't take one that has a place of its own */
    for (int w = 0; w < wants; w++)
        for (int i = 0; i < mines; i++)
            if (want[w].sdl && want[w].id == mine[i].id) usedMine[i] = TRUE;
    for (int w = 0; w < wants; w++) {
        Place p = {want[w].sdl ? 1 : 2, want[w].id, want[w].real};
        if (want[w].sdl && !p.id)
            for (int i = 0; i < mines; i++)
                if (!usedMine[i]) { usedMine[i] = TRUE; p.id = mine[i].id; break; }
        if (!want[w].sdl) usedReal[p.real] = TRUE;
        if (!want[w].off && n < PLACES) place[n++] = p;
    }
    for (int i = 0; i < mines && n < PLACES; i++)
        if (!usedMine[i]) { Place p = {1, mine[i].id, 0}; place[n++] = p; }
    for (int i = 0; i < 4 && n < PLACES; i++)
        if (!usedReal[i] && realThere[i]) { Place p = {2, 0, i}; place[n++] = p; }
    while (n < PLACES) { Place p = {0, 0, 0}; place[n++] = p; }
}

/* Under lock */
static Mine *byId(DWORD id)
{
    for (int i = 0; i < mines; i++) if (mine[i].id == id) return &mine[i];
    return NULL;
}

static void switchPads(const char *on)
{
    SDL_SetHint(SDL_HINT_JOYSTICK_HIDAPI_SWITCH, on);
    SDL_SetHint(SDL_HINT_JOYSTICK_HIDAPI_JOY_CONS, on);
    SDL_SetHint(SDL_HINT_JOYSTICK_HIDAPI_PS4, on);
    SDL_SetHint(SDL_HINT_JOYSTICK_HIDAPI_PS5, on);
}

static DWORD WINAPI watch(void *unused)
{
    LONG was = 0;
    SDL_Joystick *fake = NULL, *fake2 = NULL;
    Uint64 lookAt = 0, realAt = 0, start;
    (void)unused; (void)fake2;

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
    if (GetEnvironmentVariableA("ROMM_PAD_TEST", NULL, 0)) fake = pretend("Pretend controller");
    if (GetEnvironmentVariableA("ROMM_PAD_TEST2", NULL, 0)) fake2 = pretend("Second controller"); /* never pressed */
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
        {
            BOOL changed = FALSE;
            for (int i = 0; i < mines; i++) {
                if (SDL_GamepadConnected(mine[i].g)) continue;
                SDL_CloseGamepad(mine[i].g);
                EnterCriticalSection(&lock);
                memmove(&mine[i], &mine[i + 1], (size_t)(mines - i - 1) * sizeof mine[0]);
                mines--;
                i--;
                changed = TRUE;
                LeaveCriticalSection(&lock);
            }
            if (t >= lookAt) {
                int n = 0;
                SDL_JoystickID *ids = SDL_GetGamepads(&n);
                for (int i = 0; i < n && mines < MOST; i++) {
                    Mine m = {0};
                    if (SDL_GetGamepadFromID(ids[i]) || !(m.g = SDL_OpenGamepad(ids[i]))) continue;
                    m.id = idOf(m.g);
                    m.vendor = SDL_GetGamepadVendor(m.g);
                    m.product = SDL_GetGamepadProduct(m.g);
                    SDL_strlcpy(m.name, SDL_GetGamepadName(m.g) ? SDL_GetGamepadName(m.g) : "", sizeof m.name);
                    EnterCriticalSection(&lock);
                    while (byId(m.id)) m.id++; /* two without an address of their own */
                    mine[mines++] = m;
                    changed = TRUE;
                    LeaveCriticalSection(&lock);
                }
                SDL_free(ids);
                lookAt = t + 250;
            }
            if (game && t >= realAt) {
                /* Xbox controllers that come later get a place too. Looking is slow for Windows, so not often */
                for (int i = 0; i < 4; i++) {
                    State s;
                    BOOL there = realGet && realGet(i, &s) == ERROR_SUCCESS;
                    if (there != realThere[i]) { realThere[i] = there; changed = TRUE; }
                }
                realAt = t + 3000;
            }
            if (orders && orders->version != ordersSeen) {
                char text[sizeof orders->order];
                ordersSeen = orders->version;
                memcpy(text, orders->order, sizeof text);
                text[sizeof text - 1] = 0;
                EnterCriticalSection(&lock);
                readOrder(text);
                LeaveCriticalSection(&lock);
                changed = TRUE;
            }
            EnterCriticalSection(&lock);
            for (int i = 0; i < mines; i++) {
                Pad p = readPad(mine[i].g);
                if (memcmp(&p, &mine[i].now.pad, sizeof p)) { mine[i].now.pad = p; mine[i].now.packet++; }
            }
            {
                Pad p = together();
                if (memcmp(&p, &now.pad, sizeof p)) { now.pad = p; now.packet++; }
                if (told && mines) { told->pad = p; told->at = GetTickCount(); }
            }
            if (changed) arrange();
            LeaveCriticalSection(&lock);
        }
        for (int i = 0; i < mines; i++) {
            Mine *m = &mine[i];
            Rumble r;
            EnterCriticalSection(&lock);
            r = m->rumble;
            LeaveCriticalSection(&lock);
            if (r.low != m->sent.low || r.high != m->sent.high || ((r.low || r.high) && t >= m->rumbleAt)) {
                SDL_RumbleGamepad(m->g, r.low, r.high, r.low || r.high ? 2000 : 0);
                m->sent = r;
                m->rumbleAt = t + 1000;
            }
        }
        if (mines) InterlockedExchange(&first, 1);
        {
            LONG kind = 0;
            for (int i = 0; i < mines; i++) {
                LONG k = mine[i].vendor == 0x057E ? 2 : mine[i].vendor == 0x28DE ? 1 : 3;
                if (!kind || k < kind) kind = k;
            }
            InterlockedExchange(&here, kind);
        }
        /* A second one may come a moment after the first */
        if ((mines && t - start > (game ? 600u : 0u)) || t - start > 3000) SetEvent(looked);
        SDL_Delay(mines ? 4 : 30);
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
        realCapsEx = (void *)GetProcAddress(real, (LPCSTR)108);
    }
    if (game) {
        HANDLE m = CreateFileMappingW(INVALID_HANDLE_VALUE, NULL, PAGE_READWRITE, 0, sizeof(Told), L"Local\\RommTvPad");
        char order[256];
        DWORD size = GetEnvironmentVariableA("ROMM_ORDER", order, sizeof order);
        if (m) told = MapViewOfFile(m, FILE_MAP_WRITE, 0, 0, sizeof(Told));
        m = OpenFileMappingW(FILE_MAP_READ, FALSE, L"Local\\RommTvOrder");
        if (m) orders = MapViewOfFile(m, FILE_MAP_READ, 0, 0, sizeof(Orders));
        if (orders) ordersSeen = orders->version;
        /* Without one: a controller SDL reads first, then Windows' own */
        readOrder(size && size < sizeof order ? order : "S*,X0,X1,X2");
        arrange();
    }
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

/* Leaves Switch and PlayStation controllers alone (1) while another program talks to them, or reads them again (0) */
__declspec(dllexport) void WINAPI RommPadPause(int on) { InterlockedExchange(&paused, on); ready(); }

/* 1 while a Steam Controller is connected, 2 for a Switch controller, 3 for another that SDL reads, 0 for none */
__declspec(dllexport) int WINAPI RommSteamPad(void) { ready(); return here; }

typedef struct { DWORD id; WORD vendor, product; Pad pad; char name[48]; } About;

/* For RomM TV: everything SDL reads, one by one. Returns how many. */
__declspec(dllexport) int WINAPI RommPads(About *out, int most)
{
    int n;
    ready();
    EnterCriticalSection(&lock);
    for (n = 0; n < mines && n < most; n++) {
        out[n].id = mine[n].id; out[n].vendor = mine[n].vendor; out[n].product = mine[n].product; out[n].pad = mine[n].now.pad;
        memcpy(out[n].name, mine[n].name, sizeof out[n].name);
    }
    LeaveCriticalSection(&lock);
    return n;
}

/* For RomM TV: one of Windows' own places. 1 if there's a controller; its make only when asked for (ids). */
__declspec(dllexport) int WINAPI RommReal(int i, Pad *pad, WORD *ids)
{
    State s;
    ready();
    if (!realGet || realGet(i, &s) != ERROR_SUCCESS) return 0;
    *pad = s.pad;
    if (ids) {
        struct { BYTE caps[20]; WORD vendor, product, version, x; DWORD y; } more = {0};
        ids[0] = ids[1] = 0;
        if (realCapsEx && realCapsEx(1, i, 0, &more) == ERROR_SUCCESS) { ids[0] = more.vendor; ids[1] = more.product; }
    }
    return 1;
}

static Place placeOf(DWORD i)
{
    Place p;
    EnterCriticalSection(&lock);
    p = place[i];
    LeaveCriticalSection(&lock);
    return p;
}

__declspec(dllexport) DWORD WINAPI XInputGetState(DWORD i, State *s)
{
    Place p;
    ready();
    if (!s || i >= PLACES) return ERROR_BAD_ARGUMENTS;
    if (!game) {
        /* RomM TV's menus: every controller SDL reads is the first one */
        if (!first || i) return realGet ? realGet(first ? i - 1 : i, s) : ERROR_DEVICE_NOT_CONNECTED;
        if (!here) return ERROR_DEVICE_NOT_CONNECTED;
        EnterCriticalSection(&lock);
        *s = now;
        LeaveCriticalSection(&lock);
        return ERROR_SUCCESS;
    }
    p = placeOf(i);
    if (p.kind == 2) return realGet ? realGet(p.real, s) : ERROR_DEVICE_NOT_CONNECTED;
    if (!p.kind) return ERROR_DEVICE_NOT_CONNECTED;
    /* A sleeping controller keeps its place, and works again when it wakes */
    memset(s, 0, sizeof *s);
    EnterCriticalSection(&lock);
    { Mine *m = byId(p.id); if (m) *s = m->now; }
    LeaveCriticalSection(&lock);
    return ERROR_SUCCESS;
}

__declspec(dllexport) DWORD WINAPI XInputSetState(DWORD i, Rumble *r)
{
    Place p;
    ready();
    if (!r || i >= PLACES) return ERROR_BAD_ARGUMENTS;
    if (!game) return ERROR_SUCCESS;
    p = placeOf(i);
    if (p.kind == 2) return realSet ? realSet(p.real, r) : ERROR_DEVICE_NOT_CONNECTED;
    if (!p.kind) return ERROR_DEVICE_NOT_CONNECTED;
    EnterCriticalSection(&lock);
    { Mine *m = byId(p.id); if (m) m->rumble = *r; }
    LeaveCriticalSection(&lock);
    return ERROR_SUCCESS;
}

__declspec(dllexport) DWORD WINAPI XInputGetCapabilities(DWORD i, DWORD flags, void *caps)
{
    Place p;
    ready();
    if (!caps || i >= PLACES) return ERROR_BAD_ARGUMENTS;
    p = placeOf(i);
    if (p.kind == 2) return realCaps ? realCaps(p.real, flags, caps) : ERROR_DEVICE_NOT_CONNECTED;
    if (!p.kind) return ERROR_DEVICE_NOT_CONNECTED;
    {
        /* type, subtype, flags, then every button and motor it could have */
        BYTE *b = caps;
        memset(b, 0, 20);
        b[0] = 1; b[1] = 1;
        memset(b + 4, 0xFF, 16);
    }
    return ERROR_SUCCESS;
}

__declspec(dllexport) DWORD WINAPI XInputGetBatteryInformation(DWORD i, BYTE type, void *info)
{
    Place p = {0, 0, 0};
    ready();
    if (i < PLACES) p = placeOf(i);
    return p.kind == 2 && realBattery ? realBattery(p.real, type, info) : ERROR_DEVICE_NOT_CONNECTED;
}

__declspec(dllexport) DWORD WINAPI XInputGetKeystroke(DWORD i, DWORD reserved, void *key)
{
    Place p = {0, 0, 0};
    ready();
    if (i >= PLACES) return ERROR_EMPTY;
    p = placeOf(i);
    return p.kind == 2 && realKeys ? realKeys(p.real, reserved, key) : p.kind ? ERROR_EMPTY : ERROR_DEVICE_NOT_CONNECTED;
}

__declspec(dllexport) void WINAPI XInputEnable(BOOL on) { (void)on; }
