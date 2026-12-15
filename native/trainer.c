/*
 * libgtatrainer.so - in-process trainer for GTA San Andreas (Android, arm64)
 * Рассчитан на libGame.so с BuildID 560b47107a5a82dbe7d12d8e5acb68e3361c29b4
 * (v2.11.264, 64-bit). Все оффсеты получены дизассемблированием этой сборки.
 *
 * Как работает:
 *  1. libGame.so (после tools/patch_libgame.py) подтягивает эту библиотеку как зависимость.
 *  2. Фоновый поток ждёт загрузки libGame.so, находит экспортируемые символы через dlsym
 *     и подменяет слот CPlayerPed::ProcessControl в vtable -> наш код работает в игровом потоке.
 *  3. Лаунчер-оверлей шлёт текстовые команды по 127.0.0.1:38211.
 */
#define _GNU_SOURCE
#include <android/log.h>
#include <arpa/inet.h>
#include <dlfcn.h>
#include <errno.h>
#include <math.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <unistd.h>

#define TAG "GTATrainer"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

#define PORT 38211

/* ---- оффсеты (build 560b4710, arm64) ---- */
#define PI_STRIDE        0x1D8   /* sizeof(CPlayerInfo)                       */
#define PI_PED           0x000   /* CPlayerInfo::m_pPed                       */
#define PI_MONEY         0x0F0   /* int32 деньги                              */
#define PI_MAXHEALTH     0x18B   /* uint8 макс. здоровье                      */
#define PI_MAXARMOUR     0x18C   /* uint8 макс. броня                         */
#define ENT_PLACE_POS    0x008   /* CSimpleTransform: x,y,z                   */
#define ENT_PLACE_HEAD   0x014   /* heading                                   */
#define ENT_MATRIX       0x018   /* CMatrix*                                  */
#define ENT_FLAGS        0x028   /* uint32, bit0 = bUsesCollision             */
#define MAT_TOP          0x010   /* вектор "вперёд"                           */
#define MAT_POS          0x030
#define PHYS_FLAGS       0x064   /* физ. флаги: биты 18..23 = *proof/invuln    */
#define PHYS_SPEED       0x068   /* CVector m_vecMoveSpeed                    */
#define PED_HEALTH       0x6AC
#define PED_ARMOUR       0x6B4
#define PED_INVEH_BYTE   0x585   /* bit0 = в транспорте                       */
#define PED_VEHICLE      0x708
#define VEH_HEALTH       0x634
#define SAFE_MASK        0x00FC0000u

/* ---- функции игры ---- */
typedef void *(*fn_FindPlayerPed)(int);
typedef void (*fn_VehicleCheat)(int);
typedef void *(*fn_GetPad)(int);
typedef int (*fn_PadAxis)(void *);
typedef void (*fn_ProcessControl)(void *);

static fn_FindPlayerPed   p_FindPlayerPed;
static fn_VehicleCheat    p_VehicleCheat;
static fn_GetPad          p_GetPad;
static fn_PadAxis         p_WalkUD, p_WalkLR;
static uint8_t           *p_Players;
static int8_t            *p_PlayerInFocus;
static fn_ProcessControl  g_orig;
static atomic_int         g_hooked;

/* ---- состояние, которым управляет оверлей ---- */
static atomic_int  g_god, g_fly, g_noclip, g_hold;
static atomic_uint g_speed_bits;       /* float */
static atomic_int  g_req_money;        /* накопленная выдача денег */
static atomic_int  g_req_heal;
static atomic_int  g_req_vehicle;      /* 0 = нет запроса */

static float speed_get(void) { unsigned b = atomic_load(&g_speed_bits); float f; memcpy(&f, &b, 4); return f; }
static void speed_set(float f) { unsigned b; memcpy(&b, &f, 4); atomic_store(&g_speed_bits, b); }

/* ---- утилиты доступа к памяти игры ---- */
#define AT(base, off, T) (*(T *)((uint8_t *)(base) + (off)))

static uint8_t *player_info(void) {
    if (!p_Players || !p_PlayerInFocus) return NULL;
    int idx = *p_PlayerInFocus;
    if (idx < 0 || idx > 1) idx = 0;
    return p_Players + (size_t)idx * PI_STRIDE;
}

static float *entity_pos(void *e) {
    void *m = AT(e, ENT_MATRIX, void *);
    return m ? (float *)((uint8_t *)m + MAT_POS) : (float *)((uint8_t *)e + ENT_PLACE_POS);
}

static void entity_forward(void *e, float *fx, float *fy) {
    void *m = AT(e, ENT_MATRIX, void *);
    if (m) {
        float *t = (float *)((uint8_t *)m + MAT_TOP);
        *fx = t[0]; *fy = t[1];
    } else {
        float h = AT(e, ENT_PLACE_HEAD, float);
        *fx = -sinf(h); *fy = cosf(h);
    }
    float l = sqrtf((*fx) * (*fx) + (*fy) * (*fy));
    if (l > 1e-4f) { *fx /= l; *fy /= l; } else { *fx = 0; *fy = 1; }
}

static void set_collision(void *e, int on) {
    if (!e) return;
    uint32_t *f = &AT(e, ENT_FLAGS, uint32_t);
    if (on) *f |= 1u; else *f &= ~1u;
}

static void *player_vehicle(void *ped) {
    if (!(AT(ped, PED_INVEH_BYTE, uint8_t) & 1)) return NULL;
    return AT(ped, PED_VEHICLE, void *);
}

/* ---- покадровая логика (игровой поток) ---- */
static void *s_last_veh;
static int s_god_prev, s_noclip_prev;

static void on_frame(void *ped) {
    uint8_t *info = player_info();
    if (!info || AT(info, PI_PED, void *) != ped) return;

    void *veh = player_vehicle(ped);

    /* выдача денег */
    int m = atomic_exchange(&g_req_money, 0);
    if (m) {
        int64_t v = (int64_t)AT(info, PI_MONEY, int32_t) + m;
        if (v > 2147483647LL) v = 2147483647LL;
        if (v < -2147483647LL) v = -2147483647LL;
        AT(info, PI_MONEY, int32_t) = (int32_t)v;
    }

    /* выдача здоровья + брони */
    if (atomic_exchange(&g_req_heal, 0)) {
        float mh = (float)AT(info, PI_MAXHEALTH, uint8_t); if (mh < 100.f) mh = 100.f;
        float ma = (float)AT(info, PI_MAXARMOUR, uint8_t); if (ma < 100.f) ma = 100.f;
        AT(ped, PED_HEALTH, float) = mh;
        AT(ped, PED_ARMOUR, float) = ma;
        if (veh) AT(veh, VEH_HEALTH, float) = 1000.f;
    }

    /* бессмертие */
    if (atomic_load(&g_god)) {
        float mh = (float)AT(info, PI_MAXHEALTH, uint8_t); if (mh < 100.f) mh = 100.f;
        AT(ped, PED_HEALTH, float) = mh;
        AT(ped, PHYS_FLAGS, uint32_t) |= SAFE_MASK;
        if (veh) {
            if (AT(veh, VEH_HEALTH, float) < 1000.f) AT(veh, VEH_HEALTH, float) = 1000.f;
            AT(veh, PHYS_FLAGS, uint32_t) |= SAFE_MASK;
        }
        s_god_prev = 1;
    } else if (s_god_prev) {
        AT(ped, PHYS_FLAGS, uint32_t) &= ~SAFE_MASK;
        if (veh) AT(veh, PHYS_FLAGS, uint32_t) &= ~SAFE_MASK;
        s_god_prev = 0;
    }

    /* спавн транспорта (через штатный CCheat::VehicleCheat) */
    int vm = atomic_exchange(&g_req_vehicle, 0);
    if (vm >= 400 && vm <= 611 && p_VehicleCheat) p_VehicleCheat(vm);

    /* полёт / ноуклип */
    int fly = atomic_load(&g_fly), nc = atomic_load(&g_noclip);

    if (s_last_veh && s_last_veh != veh) { /* игрок вышел из машины */
        if (s_noclip_prev) set_collision(s_last_veh, 1);
    }
    s_last_veh = veh;

    if (fly || nc) {
        void *mover = veh ? veh : ped;
        int hold = atomic_load(&g_hold);
        float fwd = 0.f, up = 0.f;
        if (hold & 1) fwd += 1.f;
        if (hold & 2) fwd -= 1.f;
        if (hold & 4) up += 1.f;
        if (hold & 8) up -= 1.f;

        if (!veh && p_GetPad && p_WalkUD && p_WalkLR) {
            void *pad = p_GetPad(0);
            if (pad) {
                float lr = (float)(int16_t)p_WalkLR(pad);
                float ud = (float)(int16_t)p_WalkUD(pad);
                float mag = sqrtf(lr * lr + ud * ud) / 128.f;
                if (mag > 1.f) mag = 1.f;
                if (mag > 0.08f && fabsf(fwd) < 0.01f) fwd = mag;
            }
        }

        float fx, fy;
        entity_forward(mover, &fx, &fy);
        float sp = speed_get();
        float *v = (float *)((uint8_t *)mover + PHYS_SPEED);
        v[0] = fx * fwd * sp * 0.6f;
        v[1] = fy * fwd * sp * 0.6f;
        v[2] = up * sp * 0.5f;

        if (nc) {
            set_collision(ped, 0);
            if (veh) set_collision(veh, 0);
            /* ноуклип: страхуем от падения/застревания — гарантируем движение даже при нулевой скорости */
            AT(ped, PHYS_FLAGS, uint32_t) |= SAFE_MASK;
            s_noclip_prev = 1;
        }
    }
    if (!nc && s_noclip_prev) {
        set_collision(ped, 1);
        if (veh) set_collision(veh, 1);
        if (!atomic_load(&g_god)) AT(ped, PHYS_FLAGS, uint32_t) &= ~SAFE_MASK;
        s_noclip_prev = 0;
    }
}

static void hook_process(void *ped) {
    g_orig(ped);
    on_frame(ped);
}

/* ---- установка хука в vtable ---- */
static int install_hook(void *h) {
    void **vt = (void **)dlsym(h, "_ZTV10CPlayerPed");
    void *target = dlsym(h, "_ZN10CPlayerPed14ProcessControlEv");
    if (!vt || !target) { LOGE("vtable/ProcessControl not found"); return 0; }
    for (int i = 2; i < 160; i++) {
        if (vt[i] == target) {
            void **slot = &vt[i];
            long pg = sysconf(_SC_PAGESIZE);
            uintptr_t page = (uintptr_t)slot & ~(uintptr_t)(pg - 1);
            if (mprotect((void *)page, (size_t)pg * 2, PROT_READ | PROT_WRITE) != 0) {
                LOGE("mprotect failed: %d", errno);
                return 0;
            }
            g_orig = (fn_ProcessControl)target;
            __atomic_store_n(slot, (void *)hook_process, __ATOMIC_SEQ_CST);
            __builtin___clear_cache((char *)page, (char *)page + pg);
            LOGI("hooked vtable slot %d", i);
            return 1;
        }
    }
    LOGE("ProcessControl slot not found in vtable");
    return 0;
}

static void *init_thread(void *arg) {
    (void)arg;
    void *h = NULL;
    for (int i = 0; i < 600 && !h; i++) {
        h = dlopen("libGame.so", RTLD_NOW | RTLD_NOLOAD);
        if (!h) sleep(1);
    }
    if (!h) { LOGE("libGame.so not found"); return NULL; }
    sleep(4); /* даём игре дойти до JNI_OnLoad / инициализации */

    p_FindPlayerPed = (fn_FindPlayerPed)dlsym(h, "_Z13FindPlayerPedi");
    p_VehicleCheat  = (fn_VehicleCheat)dlsym(h, "_ZN6CCheat12VehicleCheatEi");
    p_GetPad        = (fn_GetPad)dlsym(h, "_ZN4CPad6GetPadEi");
    p_WalkUD        = (fn_PadAxis)dlsym(h, "_ZN4CPad16GetPedWalkUpDownEv");
    p_WalkLR        = (fn_PadAxis)dlsym(h, "_ZN4CPad19GetPedWalkLeftRightEv");
    p_Players       = (uint8_t *)dlsym(h, "_ZN6CWorld7PlayersE");
    p_PlayerInFocus = (int8_t *)dlsym(h, "_ZN6CWorld13PlayerInFocusE");
    LOGI("syms: FPP=%p VC=%p pad=%p players=%p focus=%p",
         (void *)p_FindPlayerPed, (void *)p_VehicleCheat, (void *)p_GetPad,
         (void *)p_Players, (void *)p_PlayerInFocus);
    if (!p_Players || !p_PlayerInFocus) { LOGE("core symbols missing - wrong libGame build?"); return NULL; }

    if (install_hook(h)) atomic_store(&g_hooked, 1);
    return NULL;
}

/* ---- сервер команд ---- */
static void reply(int c, const char *s) { send(c, s, strlen(s), MSG_NOSIGNAL); }

static void handle_line(int c, char *line) {
    char cmd[16] = {0};
    char arg[64] = {0};
    int n = sscanf(line, "%15s %63s", cmd, arg);
    if (n < 1) return;
    if (!strcmp(cmd, "ping")) {
        char b[64]; snprintf(b, sizeof b, "PONG hooked=%d\n", atomic_load(&g_hooked)); reply(c, b);
    } else if (!strcmp(cmd, "god"))    { atomic_store(&g_god, atoi(arg) != 0); reply(c, "OK\n"); }
    else if (!strcmp(cmd, "fly"))      { atomic_store(&g_fly, atoi(arg) != 0); reply(c, "OK\n"); }
    else if (!strcmp(cmd, "noclip"))   { atomic_store(&g_noclip, atoi(arg) != 0); reply(c, "OK\n"); }
    else if (!strcmp(cmd, "speed"))    { float f = (float)atof(arg); if (f < 0.1f) f = 0.1f; if (f > 6.f) f = 6.f; speed_set(f); reply(c, "OK\n"); }
    else if (!strcmp(cmd, "hold"))     { atomic_store(&g_hold, atoi(arg) & 15); }
    else if (!strcmp(cmd, "money"))    { atomic_fetch_add(&g_req_money, atoi(arg)); reply(c, "OK\n"); }
    else if (!strcmp(cmd, "heal"))     { atomic_store(&g_req_heal, 1); reply(c, "OK\n"); }
    else if (!strcmp(cmd, "veh"))      { atomic_store(&g_req_vehicle, atoi(arg)); reply(c, "OK\n"); }
    else reply(c, "ERR\n");
}

static void *server_thread(void *arg) {
    (void)arg;
    int s = socket(AF_INET, SOCK_STREAM, 0);
    if (s < 0) { LOGE("socket: %d", errno); return NULL; }
    int one = 1;
    setsockopt(s, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
    struct sockaddr_in a; memset(&a, 0, sizeof a);
    a.sin_family = AF_INET; a.sin_port = htons(PORT); a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    for (int i = 0; i < 30; i++) {
        if (bind(s, (struct sockaddr *)&a, sizeof a) == 0) break;
        sleep(1);
    }
    if (listen(s, 2) != 0) { LOGE("listen: %d", errno); return NULL; }
    for (;;) {
        int c = accept(s, NULL, NULL);
        if (c < 0) { usleep(200000); continue; }
        setsockopt(c, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
        char buf[256]; size_t len = 0;
        for (;;) {
            ssize_t r = recv(c, buf + len, sizeof buf - 1 - len, 0);
            if (r <= 0) break;
            len += (size_t)r; buf[len] = 0;
            char *start = buf, *nl;
            while ((nl = strchr(start, '\n'))) { *nl = 0; handle_line(c, start); start = nl + 1; }
            len = strlen(start); memmove(buf, start, len + 1);
            if (len >= sizeof buf - 1) len = 0;
        }
        atomic_store(&g_hold, 0);
        close(c);
    }
    return NULL;
}

__attribute__((constructor)) static void trainer_ctor(void) {
    speed_set(1.0f);
    pthread_t t1, t2;
    pthread_create(&t1, NULL, init_thread, NULL);   pthread_detach(t1);
    pthread_create(&t2, NULL, server_thread, NULL); pthread_detach(t2);
}
