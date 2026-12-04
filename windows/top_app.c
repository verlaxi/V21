#define _CRT_SECURE_NO_WARNINGS
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <shellapi.h>
#include <shlobj.h>
#include <dwmapi.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <ctype.h>
#include "top_core.h"

#define WM_TRAYICON      (WM_USER + 1)
#define WM_APP_HIDE_UI   (WM_USER + 2)
#define WM_APP_FULL_EXIT (WM_USER + 3)
#define WM_APP_SHOW_UI   (WM_USER + 4)

#define ID_TRAY_OPEN     1001
#define ID_TRAY_TOGGLE   1002
#define ID_TRAY_EXIT     1003

typedef int  (*pfn_top_start)(const char *);
typedef void (*pfn_top_stop)(void);
typedef int  (*pfn_top_is_running)(void);
typedef int  (*pfn_top_ping)(const char *, int, int);
typedef int  (*pfn_top_fetch_sub)(const char *, TopSubInfo *);
typedef int  (*pfn_top_fetch_multi)(const char *, char [9][1024], int, TopSubInfo *);
typedef void (*pfn_top_get_traffic)(uint64_t *, uint64_t *, uint64_t *);
typedef void (*pfn_top_set_edge_mux)(int);
typedef void (*pfn_top_set_options)(int, int);
typedef void (*pfn_top_get_options)(int *, int *);
typedef int  (*pfn_top_read_logs)(char *, size_t);
typedef void (*pfn_top_clear_logs)(void);

static pfn_top_start       fn_start       = NULL;
static pfn_top_stop        fn_stop        = NULL;
static pfn_top_is_running  fn_is_running  = NULL;
static pfn_top_ping        fn_ping        = NULL;
static pfn_top_fetch_sub   fn_fetch_sub   = NULL;
static pfn_top_fetch_multi fn_fetch_multi = NULL;
static pfn_top_get_traffic fn_get_traffic = NULL;
static pfn_top_set_options fn_set_options = NULL;
static pfn_top_set_edge_mux fn_set_edge_mux = NULL;
static int g_edge_mux = 0;
static pfn_top_get_options fn_get_options = NULL;
static pfn_top_read_logs   fn_read_logs   = NULL;
static pfn_top_clear_logs  fn_clear_logs  = NULL;

static TopSubInfo      g_sub = {0};
static char            g_sub_url[1024] = {0};
static char            g_master_sub_url[1024] = {0}; // Хранит https:// ссылку подписки, если она задана
static char            g_nodes[9][1024] = {{0}};
static int             g_active_node = 0;

static char            g_status_note[256] = "";
static int             g_last_ping = -1;
static volatile int    g_app_running = 1;

static HWND            g_tray_hwnd = NULL;
static NOTIFYICONDATAW g_nid = {0};
static HICON           g_icon_red = NULL;
static HICON           g_icon_yellow = NULL;
static UINT            g_wm_taskbar_created = 0;
static char            g_base_dir[MAX_PATH] = {0};

static int is_running_as_admin(void) {
    BOOL is_admin = FALSE;
    PSID admin_group = NULL;
    SID_IDENTIFIER_AUTHORITY nt_authority = SECURITY_NT_AUTHORITY;
    if (AllocateAndInitializeSid(&nt_authority, 2, SECURITY_BUILTIN_DOMAIN_RID,
                                 DOMAIN_ALIAS_RID_ADMINS, 0, 0, 0, 0, 0, 0, &admin_group)) {
        CheckTokenMembership(NULL, admin_group, &is_admin);
        FreeSid(admin_group);
    }
    return is_admin ? 1 : 0;
}

static void ensure_admin_privileges(void) {
    if (is_running_as_admin()) return;
    char exe_path[MAX_PATH] = {0};
    GetModuleFileNameA(NULL, exe_path, MAX_PATH);
    SHELLEXECUTEINFOA sei = { sizeof(sei) };
    sei.lpVerb = "runas";
    sei.lpFile = exe_path;
    sei.nShow  = SW_SHOWNORMAL;
    if (ShellExecuteExA(&sei)) {
        ExitProcess(0);
    }
}

static void fill_v21_icon_pixels(uint32_t *pixels, int w, int h, int connected, int bottom_up) {
    uint32_t bg = 0xFF0A0A0E;
    uint32_t accent = connected ? 0xFFFCE300 : 0xFFE62E2D;

    for (int y = 0; y < h; y++) {
        int py = bottom_up ? (h - 1 - y) : y;
        for (int x = 0; x < w; x++) {
            int border = (x < 2 || x >= w - 2 || y < 2 || y >= h - 2);
            pixels[py * w + x] = border ? accent : bg;
        }
    }

    for (int y = 7; y <= 24; y++) {
        int py = bottom_up ? (h - 1 - y) : y;
        for (int x = 6; x <= 8; x++)   pixels[py * w + x] = accent;
        for (int x = 11; x <= 13; x++) pixels[py * w + x] = accent;
        int slash1_x = 21 - ((y - 7) * 5) / 17;
        int slash2_x = 26 - ((y - 7) * 5) / 17;
        for (int dx = 0; dx < 2; dx++) {
            if (slash1_x + dx >= 4 && slash1_x + dx < 28) pixels[py * w + slash1_x + dx] = accent;
            if (slash2_x + dx >= 4 && slash2_x + dx < 28) pixels[py * w + slash2_x + dx] = accent;
        }
    }
    for (int y = 15; y <= 17; y++) {
        int py = bottom_up ? (h - 1 - y) : y;
        for (int x = 14; x <= 17; x++) pixels[py * w + x] = accent;
    }
}

static void generate_ico_file_on_disk(const char *filename) {
    #pragma pack(push, 1)
    typedef struct { uint16_t idReserved; uint16_t idType; uint16_t idCount; } ICONDIR_HDR;
    typedef struct {
        uint8_t bWidth; uint8_t bHeight; uint8_t bColorCount; uint8_t bReserved;
        uint16_t wPlanes; uint16_t wBitCount; uint32_t dwBytesInRes; uint32_t dwImageOffset;
    } ICONDIRENTRY_HDR;
    #pragma pack(pop)

    uint32_t pixels[32 * 32];
    uint8_t  and_mask[32 * 4];
    memset(and_mask, 0, sizeof(and_mask));
    fill_v21_icon_pixels(pixels, 32, 32, 0, 1);

    BITMAPINFOHEADER bih;
    ZeroMemory(&bih, sizeof(bih));
    bih.biSize        = sizeof(BITMAPINFOHEADER);
    bih.biWidth       = 32;
    bih.biHeight      = 64;
    bih.biPlanes      = 1;
    bih.biBitCount    = 32;
    bih.biCompression = BI_RGB;
    bih.biSizeImage   = sizeof(pixels) + sizeof(and_mask);

    ICONDIR_HDR dir = { 0, 1, 1 };
    ICONDIRENTRY_HDR entry = {
        32, 32, 0, 0, 1, 32,
        (uint32_t)(sizeof(bih) + sizeof(pixels) + sizeof(and_mask)),
        (uint32_t)(sizeof(dir) + sizeof(entry))
    };

    FILE *f = fopen(filename, "wb");
    if (f) {
        fwrite(&dir, 1, sizeof(dir), f);
        fwrite(&entry, 1, sizeof(entry), f);
        fwrite(&bih, 1, sizeof(bih), f);
        fwrite(pixels, 1, sizeof(pixels), f);
        fwrite(and_mask, 1, sizeof(and_mask), f);
        fclose(f);
    }
}

static HICON create_procedural_v21_icon(int connected) {
    int w = 32, h = 32;
    BITMAPV5HEADER bi;
    ZeroMemory(&bi, sizeof(bi));
    bi.bV5Size        = sizeof(BITMAPV5HEADER);
    bi.bV5Width       = w;
    bi.bV5Height      = -h;
    bi.bV5Planes      = 1;
    bi.bV5BitCount    = 32;
    bi.bV5Compression = BI_BITFIELDS;
    bi.bV5RedMask     = 0x00FF0000;
    bi.bV5GreenMask   = 0x0000FF00;
    bi.bV5BlueMask    = 0x000000FF;
    bi.bV5AlphaMask   = 0xFF000000;

    HDC hdc = GetDC(NULL);
    uint32_t *pixels = NULL;
    HBITMAP hColor = CreateDIBSection(hdc, (BITMAPINFO *)&bi, DIB_RGB_COLORS, (void **)&pixels, NULL, 0);
    ReleaseDC(NULL, hdc);
    if (!hColor || !pixels) return LoadIconA(NULL, IDI_SHIELD);

    fill_v21_icon_pixels(pixels, w, h, connected, 0);

    HBITMAP hMask = CreateBitmap(w, h, 1, 1, NULL);
    ICONINFO ii;
    ZeroMemory(&ii, sizeof(ii));
    ii.fIcon    = TRUE;
    ii.hbmMask  = hMask;
    ii.hbmColor = hColor;
    HICON hIcon = CreateIconIndirect(&ii);

    DeleteObject(hColor);
    DeleteObject(hMask);
    return hIcon ? hIcon : LoadIconA(NULL, IDI_SHIELD);
}

static HICON load_app_icon(int connected) {
    if (connected) return create_procedural_v21_icon(1);
    HINSTANCE hInst = GetModuleHandleA(NULL);
    HICON hIcon = LoadIconA(hInst, "IDI_ICON1");
    if (!hIcon) hIcon = LoadIconA(hInst, MAKEINTRESOURCEA(1));
    if (!hIcon) {
        hIcon = (HICON)LoadImageA(NULL, "app.ico", IMAGE_ICON, 32, 32, LR_LOADFROMFILE);
    }
    if (hIcon) return hIcon;
    return create_procedural_v21_icon(0);
}

static HWND find_ui_window(void) {
    HWND hwnd = NULL;
    while ((hwnd = FindWindowExA(NULL, hwnd, NULL, NULL)) != NULL) {
        char title[256] = {0};
        GetWindowTextA(hwnd, title, sizeof(title));
        if (strstr(title, "V21 // DEMA CONTROL") != NULL) {
            BOOL dark = TRUE;
            COLORREF cap = RGB(6, 6, 8);
            COLORREF txt = RGB(240, 240, 244);
            DwmSetWindowAttribute(hwnd, 20, &dark, sizeof(dark));
            DwmSetWindowAttribute(hwnd, 35, &cap, sizeof(cap));
            DwmSetWindowAttribute(hwnd, 36, &txt, sizeof(txt));
            if (g_icon_red) {
                HICON cur = (fn_is_running && fn_is_running()) ? g_icon_yellow : g_icon_red;
                SendMessageA(hwnd, WM_SETICON, ICON_SMALL, (LPARAM)cur);
                SendMessageA(hwnd, WM_SETICON, ICON_BIG,   (LPARAM)cur);
            }
            return hwnd;
        }
    }
    return NULL;
}

static void launch_or_restore_ui(void) {
    HWND ui = find_ui_window();
    if (ui) {
        ShowWindow(ui, SW_SHOW);
        ShowWindow(ui, SW_RESTORE);
        SetForegroundWindow(ui);
        return;
    }
    char cmd[MAX_PATH * 2];
    snprintf(cmd, sizeof(cmd),
        "cmd.exe /c start \"\" msedge.exe --app=\"http://127.0.0.1:19888/?v=%lu\" --window-size=1080,650",
        GetTickCount());
    WinExec(cmd, SW_HIDE);
}

static void hide_ui_to_tray(void) {
    HWND ui = find_ui_window();
    if (ui) ShowWindow(ui, SW_HIDE);
    g_nid.uFlags = NIF_INFO;
    wcscpy(g_nid.szInfoTitle, L"V21 // DEMA CONTROL");
    wcscpy(g_nid.szInfo, L"Приложение свернуто в системный трей.");
    g_nid.dwInfoFlags = NIIF_INFO;
    Shell_NotifyIconW(NIM_MODIFY, &g_nid);
}

static void close_ui_window(void) {
    HWND ui = find_ui_window();
    if (ui) PostMessageA(ui, WM_CLOSE, 0, 0);
}

static void update_tray_tooltip(void) {
    int active = (fn_is_running && fn_is_running()) ? 1 : 0;
    g_nid.uFlags = NIF_ICON | NIF_MESSAGE | NIF_TIP;
    g_nid.hIcon  = active ? g_icon_yellow : g_icon_red;
    wcscpy(g_nid.szTip, active ? L"V21 VPN // Подключено (Trench)" : L"V21 VPN // Отключено (Dema)");
    Shell_NotifyIconW(NIM_MODIFY, &g_nid);
}

static void toggle_vpn_state(void) {
    int currently_active = (fn_is_running && fn_is_running());
    if (currently_active) {
        if (fn_stop) fn_stop();
        g_status_note[0] = '\0';
    } else {
        if (!is_running_as_admin()) {
            strcpy(g_status_note, "Error: Run V21 as Administrator for TUN adapter");
            update_tray_tooltip();
            return;
        }
        if (g_sub.vless_uri[0] == '\0') {
            strcpy(g_status_note, "Error: Выбранный сектор пуст. Вставь ссылку подписки или ключ VLESS / Hysteria 2.");
            update_tray_tooltip();
            return;
        }
        if (fn_start && fn_start(g_sub.vless_uri) == 1) {
            g_status_note[0] = '\0';
        } else {
            strcpy(g_status_note, "Error: Xray TUN failed (открой вкладку LOGS слева для проверки)");
        }
    }
    update_tray_tooltip();
}

static void url_decode_inplace(char *str) {
    char *src = str, *dst = str;
    while (*src) {
        if (*src == '%' && isxdigit((unsigned char)src[1]) && isxdigit((unsigned char)src[2])) {
            char hex[3] = { src[1], src[2], '\0' };
            *dst++ = (char)strtol(hex, NULL, 16);
            src += 3;
        } else if (*src == '+') {
            *dst++ = ' ';
            src++;
        } else {
            *dst++ = *src++;
        }
    }
    *dst = '\0';
}

static void save_nodes_file(void) {
    FILE *f = fopen("sub.txt", "wb");
    if (!f) return;
    if (g_master_sub_url[0] != '\0') {
        fprintf(f, "SUB=%s\n", g_master_sub_url);
    }
    for (int i = 0; i < 9; i++) {
        if (g_nodes[i][0] != '\0') {
            fprintf(f, "%s\n", g_nodes[i]);
        } else {
            fprintf(f, "EMPTY\n");
        }
    }
    fclose(f);
}

static int is_profile_uri(const char *text) {
    return _strnicmp(text, "vless://", 8) == 0 ||
           _strnicmp(text, "hysteria2://", 12) == 0 ||
           _strnicmp(text, "hy2://", 6) == 0;
}

static int ping_selected_profile(int timeout_ms) {
    if (!fn_ping || _stricmp(g_sub.proto_type, "hy2") == 0 || !g_sub.host[0]) return -1;
    return fn_ping(g_sub.host, g_sub.port > 0 ? g_sub.port : 443, timeout_ms);
}

static const char *profile_label(const char *type) {
    if (_stricmp(type, "hy2") == 0) return "HY2";
    if (_stricmp(type, "ws") == 0) return "WS";
    if (_stricmp(type, "xhttp") == 0) return "XHTTP";
    return "TCP";
}

static void load_saved_sub(void) {
    memset(g_nodes, 0, sizeof(g_nodes));
    g_master_sub_url[0] = '\0';

    FILE *f = fopen("sub.txt", "rb");
    if (!f) f = fopen("key.txt", "rb");
    if (f) {
        int idx = 0;
        char line[1024];
        while (fgets(line, sizeof(line), f)) {
            line[strcspn(line, "\r\n ")] = '\0';
            if (strncmp(line, "SUB=", 4) == 0) {
                strncpy(g_master_sub_url, line + 4, sizeof(g_master_sub_url) - 1);
                continue;
            }
            if (idx < 9) {
                // Игнорируем старую тестовую заглушку reserve.dema.node, если она осталась в sub.txt
                if (strstr(line, "reserve.dema.node") != NULL) {
                    g_nodes[idx][0] = '\0';
                    idx++;
                } else if (is_profile_uri(line)) {
                    strncpy(g_nodes[idx], line, sizeof(g_nodes[idx]) - 1);
                    idx++;
                } else if (strncmp(line, "http", 4) == 0 && g_master_sub_url[0] == '\0') {
                    strncpy(g_master_sub_url, line, sizeof(g_master_sub_url) - 1);
                } else if (strcmp(line, "EMPTY") == 0) {
                    g_nodes[idx][0] = '\0';
                    idx++;
                }
            }
        }
        fclose(f);
    }

    // Если сохранена ссылка подписки https://, автоматически подтягиваем все протоколы по башням
    if (g_master_sub_url[0] != '\0' && fn_fetch_multi) {
        TopSubInfo first_info = {0};
        char fetched[9][1024] = {{0}};
        int count = fn_fetch_multi(g_master_sub_url, fetched, 9, &first_info);
        if (count > 0) {
            for (int i = 0; i < 9; i++) {
                strncpy(g_nodes[i], fetched[i], sizeof(g_nodes[i]) - 1);
            }
            save_nodes_file();
        }
    }

    g_active_node = 0;
    strncpy(g_sub_url, g_nodes[0], sizeof(g_sub_url) - 1);

    if (g_sub_url[0] != '\0' && fn_fetch_sub) {
        if (fn_fetch_sub(g_sub_url, &g_sub)) {
            g_last_ping = fn_ping ? ping_selected_profile(1200) : -1;
            return;
        }
    }
    memset(&g_sub, 0, sizeof(g_sub));
    strcpy(g_sub.server_name, "Empty Sector");
    strcpy(g_sub.proto_type, "NONE");
    g_last_ping = -1;
}

static void save_sub_to_disk(const char *url) {
    while (*url && isspace((unsigned char)*url)) url++;

    if (strcmp(url, "EMPTY") == 0 || url[0] == '\0') {
        g_sub_url[0] = '\0';
        g_nodes[g_active_node][0] = '\0';
        memset(&g_sub, 0, sizeof(g_sub));
        strcpy(g_sub.server_name, "Empty Sector");
        strcpy(g_sub.proto_type, "NONE");
        g_last_ping = -1;
        save_nodes_file();
        return;
    }

    // Если пользователь вставил ссылку подписки (https://...) ИЛИ текст с несколькими ключами vless://
    int is_http_sub = (strncmp(url, "http://", 7) == 0 || strncmp(url, "https://", 8) == 0);
    int has_multiple_profiles = is_profile_uri(url) && (strpbrk(url, "\r\n") != NULL || strstr(strstr(url, "://") + 3, "://") != NULL);

    if ((is_http_sub || has_multiple_profiles) && fn_fetch_multi) {
        char fetched[9][1024] = {{0}};
        TopSubInfo first_info = {0};
        int count = fn_fetch_multi(url, fetched, 9, &first_info);
        if (count > 0) {
            if (is_http_sub) {
                strncpy(g_master_sub_url, url, sizeof(g_master_sub_url) - 1);
            }
            // Распределяем уникальные протоколы по башням, а остальные оставляем пустыми
            for (int i = 0; i < 9; i++) {
                if (i < count) {
                    strncpy(g_nodes[i], fetched[i], sizeof(g_nodes[i]) - 1);
                } else {
                    g_nodes[i][0] = '\0';
                }
            }
            g_active_node = 0;
            strncpy(g_sub_url, g_nodes[0], sizeof(g_sub_url) - 1);
            g_sub = first_info;
            g_last_ping = fn_ping ? ping_selected_profile(1200) : -1;
            g_status_note[0] = '\0';
            save_nodes_file();
            return;
        } else {
            strcpy(g_status_note, "Error: Не удалось получить серверы по ссылке подписки");
            return;
        }
    }

    TopSubInfo selected = {0};
    if (!is_profile_uri(url) || !fn_fetch_sub || !fn_fetch_sub(url, &selected)) {
        strcpy(g_status_note, "Error: Неверный формат ссылки VLESS или Hysteria 2");
        return;
    }
    for (int i = 0; i < 9; i++) {
        if (i != g_active_node && strcmp(g_nodes[i], url) == 0) {
            g_nodes[i][0] = '\0';
        }
    }
    strncpy(g_sub_url, url, sizeof(g_sub_url) - 1);
    strncpy(g_nodes[g_active_node], url, sizeof(g_nodes[g_active_node]) - 1);
    g_sub = selected;
    g_last_ping = ping_selected_profile(1200);
    g_status_note[0] = '\0';
    save_nodes_file();
}

static void send_http_response(SOCKET client, const char *content_type, const char *body, size_t body_len) {
    char header[512];
    int hlen = snprintf(header, sizeof(header),
        "HTTP/1.1 200 OK\r\n"
        "Content-Type: %s\r\n"
        "Access-Control-Allow-Origin: *\r\n"
        "Cache-Control: no-store, no-cache, must-revalidate, max-age=0\r\n"
        "Pragma: no-cache\r\n"
        "Content-Length: %zu\r\n"
        "Connection: close\r\n\r\n",
        content_type, body_len);
    send(client, header, hlen, 0);
    send(client, body, (int)body_len, 0);
}

static void json_escape(const char *in, char *out, size_t out_max) {
    size_t j = 0;
    for (size_t i = 0; in[i] != '\0' && j + 6 < out_max; i++) {
        unsigned char c = (unsigned char)in[i];
        if (c == '\"') { out[j++] = '\\'; out[j++] = '\"'; }
        else if (c == '\\') { out[j++] = '\\'; out[j++] = '\\'; }
        else if (c == '\n') { out[j++] = '\\'; out[j++] = 'n'; }
        else if (c == '\r') { }
        else if (c == '\t') { out[j++] = ' '; out[j++] = ' '; }
        else if (c >= 32) { out[j++] = (char)c; }
    }
    out[j] = '\0';
}

static void send_json_state(SOCKET client) {
    static char json[12288];
    int core_run = (fn_is_running && fn_is_running()) ? 1 : 0;

    uint64_t live_total = 0, down_bps = 0, up_bps = 0;
    if (fn_get_traffic) {
        fn_get_traffic(&live_total, &down_bps, &up_bps);
    }
    uint64_t display_used = (live_total > 0) ? live_total : g_sub.used_bytes;

    int opt_zapret = 1, opt_quic = 1;
    if (fn_get_options) {
        fn_get_options(&opt_zapret, &opt_quic);
    }

    int slots_mask = 0;
    char slot_names_json[2048] = "[";
    for (int i = 0; i < 9; i++) {
        char sname[128] = "EMPTY SECTOR";
        if (g_nodes[i][0] != '\0') {
            slots_mask |= (1 << i);
            TopSubInfo tmp = {0};
            if (fn_fetch_sub && fn_fetch_sub(g_nodes[i], &tmp) && tmp.server_name[0]) {
                snprintf(sname, sizeof(sname), "%s [%s]",
                         tmp.server_name,
                         profile_label(tmp.proto_type));
            } else {
                strcpy(sname, "ACTIVE NODE");
            }
        }
        char esc_s[256];
        json_escape(sname, esc_s, sizeof(esc_s));
        strcat(slot_names_json, "\"");
        strcat(slot_names_json, esc_s);
        strcat(slot_names_json, i < 8 ? "\"," : "\"]");
    }

    char esc_server[256], esc_proto[64], esc_url[1200], esc_master[1200], esc_note[512];
    json_escape(g_sub.server_name[0] ? g_sub.server_name : "Empty Sector", esc_server, sizeof(esc_server));
    json_escape(g_sub.proto_type[0] ? g_sub.proto_type : "NONE", esc_proto, sizeof(esc_proto));
    json_escape(g_sub_url, esc_url, sizeof(esc_url));
    json_escape(g_master_sub_url, esc_master, sizeof(esc_master));
    json_escape(g_status_note, esc_note, sizeof(esc_note));

    snprintf(json, sizeof(json),
        "{\"running\":%d,\"server\":\"%s\",\"proto\":\"%s\",\"ping\":%d,"
        "\"used_bytes\":%llu,\"total_bytes\":%llu,"
        "\"down_bps\":%llu,\"up_bps\":%llu,"
        "\"node_id\":%d,\"slots_mask\":%d,\"slot_names\":%s,"
        "\"opt_zapret\":%d,\"opt_quic\":%d,\"opt_edge_mux\":%d,"
        "\"saved_url\":\"%s\",\"master_sub\":\"%s\",\"note\":\"%s\"}",
        core_run,
        esc_server,
        esc_proto,
        g_last_ping,
        (unsigned long long)display_used,
        (unsigned long long)g_sub.total_bytes,
        (unsigned long long)down_bps,
        (unsigned long long)up_bps,
        g_active_node,
        slots_mask,
        slot_names_json,
        opt_zapret,
        opt_quic,
        g_edge_mux,
        esc_url,
        esc_master,
        esc_note);
    send_http_response(client, "application/json; charset=utf-8", json, strlen(json));
}

static void send_logs_plain(SOCKET client) {
    static char raw_log[16384];
    memset(raw_log, 0, sizeof(raw_log));

    if (fn_read_logs) {
        fn_read_logs(raw_log, sizeof(raw_log) - 1);
    } else {
        strcpy(raw_log, "[V21 Error] Модуль чтения логов не найден в top_core.dll.");
    }
    send_http_response(client, "text/plain; charset=utf-8", raw_log, strlen(raw_log));
}

static DWORD WINAPI http_server_thread(LPVOID lpParam) {
    SOCKET srv = (SOCKET)(uintptr_t)lpParam;

    while (g_app_running) {
        SOCKET client = accept(srv, NULL, NULL);
        if (client == INVALID_SOCKET) continue;

        find_ui_window();

        char req[2048] = {0};
        int r = recv(client, req, sizeof(req) - 1, 0);
        if (r > 0) {
            if (strncmp(req, "GET /status", 11) == 0) {
                send_json_state(client);
            } else if (strncmp(req, "GET /logs", 9) == 0) {
                send_logs_plain(client);
            } else if (strncmp(req, "GET /clear_logs", 15) == 0) {
                if (fn_clear_logs) fn_clear_logs();
                send_logs_plain(client);
            } else if (strncmp(req, "POST /edge_mux?", 15) == 0) {
                int enable = strncmp(req + 15, "enabled=1 ", 10) == 0;
                int disable = strncmp(req + 15, "enabled=0 ", 10) == 0;
                if (fn_set_edge_mux && (enable || disable) &&
                    strstr(req, "\r\nOrigin: http://127.0.0.1:19888\r\n")) {
                    DWORD value = enable ? 1 : 0;
                    if (RegSetKeyValueA(HKEY_CURRENT_USER, "Software\\V21", "EdgeMux",
                                        REG_DWORD, &value, sizeof(value)) == ERROR_SUCCESS) {
                        g_edge_mux = enable;
                        fn_set_edge_mux(g_edge_mux);
                    }
                }
                send_json_state(client);
            } else if (strncmp(req, "GET /set_opt?", 13) == 0) {
                int z = 1, q = 1;
                if (fn_get_options) fn_get_options(&z, &q);
                if (strstr(req, "zapret=0")) z = 0; else if (strstr(req, "zapret=1")) z = 1;
                if (strstr(req, "quic=0"))   q = 0; else if (strstr(req, "quic=1"))   q = 1;
                if (fn_set_options) fn_set_options(z, q);
                send_json_state(client);
            } else if (strncmp(req, "GET /net_reset", 14) == 0) {
                WinExec("cmd.exe /c ipconfig /flushdns & arp -d *", SW_HIDE);
                if (fn_ping && g_sub.host[0]) g_last_ping = ping_selected_profile(1200);
                send_json_state(client);
            } else if (strncmp(req, "GET /toggle", 11) == 0) {
                toggle_vpn_state();
                send_json_state(client);
            } else if (strncmp(req, "GET /ping", 9) == 0) {
                if (g_sub.host[0] && fn_ping) {
                    g_last_ping = ping_selected_profile(1200);
                } else {
                    g_last_ping = -1;
                }
                send_json_state(client);
            } else if (strncmp(req, "GET /switch_node?id=", 20) == 0) {
                int id = atoi(req + 20);
                if (id >= 0 && id < 9) {
                    g_active_node = id;
                    strncpy(g_sub_url, g_nodes[id], sizeof(g_sub_url) - 1);
                    if (g_sub_url[0] != '\0' && fn_fetch_sub && fn_fetch_sub(g_sub_url, &g_sub)) {
                        g_last_ping = fn_ping ? ping_selected_profile(900) : -1;
                        g_status_note[0] = '\0';
                    } else {
                        memset(&g_sub, 0, sizeof(g_sub));
                        strcpy(g_sub.server_name, "Empty Sector");
                        strcpy(g_sub.proto_type, "NONE");
                        g_last_ping = -1;
                    }
                }
                send_json_state(client);
            } else if (strncmp(req, "GET /sync", 9) == 0) {
                if (g_master_sub_url[0] && fn_fetch_multi) {
                    char fetched[9][1024] = {{0}};
                    TopSubInfo first_info = {0};
                    int count = fn_fetch_multi(g_master_sub_url, fetched, 9, &first_info);
                    if (count > 0) {
                        for (int i = 0; i < 9; i++) {
                            strncpy(g_nodes[i], (i < count) ? fetched[i] : "", sizeof(g_nodes[i]) - 1);
                        }
                        save_nodes_file();
                    }
                }
                strncpy(g_sub_url, g_nodes[g_active_node], sizeof(g_sub_url) - 1);
                if (g_sub_url[0] && fn_fetch_sub && fn_fetch_sub(g_sub_url, &g_sub)) {
                    if (fn_ping) g_last_ping = ping_selected_profile(1200);
                } else {
                    g_last_ping = -1;
                }
                send_json_state(client);
            } else if (strncmp(req, "GET /set_sub?url=", 17) == 0) {
                char *url_start = req + 17;
                char *url_end = strpbrk(url_start, " \r\n");
                if (url_end) *url_end = '\0';
                url_decode_inplace(url_start);
                save_sub_to_disk(url_start);
                send_json_state(client);
            } else if (strncmp(req, "GET /minimize_tray", 18) == 0) {
                send_json_state(client);
                PostMessageA(g_tray_hwnd, WM_APP_HIDE_UI, 0, 0);
            } else if (strncmp(req, "GET /quit_app", 13) == 0) {
                send_json_state(client);
                PostMessageA(g_tray_hwnd, WM_APP_FULL_EXIT, 0, 0);
            } else {
                FILE *f = fopen("index.html", "rb");
                if (f) {
                    fseek(f, 0, SEEK_END);
                    long fsize = ftell(f);
                    fseek(f, 0, SEEK_SET);
                    char *html = (char*)malloc(fsize + 1);
                    if (html) {
                        fread(html, 1, fsize, f);
                        send_http_response(client, "text/html; charset=utf-8", html, fsize);
                        free(html);
                    }
                    fclose(f);
                }
            }
        }
        closesocket(client);
    }
    return 0;
}

static LRESULT CALLBACK tray_wnd_proc(HWND hwnd, UINT msg, WPARAM wParam, LPARAM lParam) {
    if (g_wm_taskbar_created != 0 && msg == g_wm_taskbar_created) {
        Shell_NotifyIconW(NIM_ADD, &g_nid);
        return 0;
    }

    switch (msg) {
        case WM_APP_SHOW_UI:
            launch_or_restore_ui();
            return 0;

        case WM_TRAYICON:
            if (lParam == WM_LBUTTONDBLCLK || lParam == WM_LBUTTONUP) {
                launch_or_restore_ui();
            } else if (lParam == WM_RBUTTONUP) {
                POINT pt;
                GetCursorPos(&pt);
                HMENU hMenu = CreatePopupMenu();
                int active = (fn_is_running && fn_is_running());

                AppendMenuW(hMenu, MF_STRING, ID_TRAY_OPEN, L"Открыть V21 // DEMA CONTROL");
                AppendMenuW(hMenu, MF_STRING, ID_TRAY_TOGGLE, active ? L"Отключить туннель (В Дему)" : L"Включить туннель (Bandito)");
                AppendMenuW(hMenu, MF_SEPARATOR, 0, NULL);
                AppendMenuW(hMenu, MF_STRING, ID_TRAY_EXIT, L"Полный выход (Выключить VPN)");

                SetForegroundWindow(hwnd);
                TrackPopupMenu(hMenu, TPM_BOTTOMALIGN | TPM_LEFTALIGN, pt.x, pt.y, 0, hwnd, NULL);
                DestroyMenu(hMenu);
            }
            return 0;

        case WM_COMMAND:
            switch (LOWORD(wParam)) {
                case ID_TRAY_OPEN:
                    launch_or_restore_ui();
                    break;
                case ID_TRAY_TOGGLE:
                    toggle_vpn_state();
                    break;
                case ID_TRAY_EXIT:
                    PostMessageA(hwnd, WM_APP_FULL_EXIT, 0, 0);
                    break;
            }
            return 0;

        case WM_APP_HIDE_UI:
            hide_ui_to_tray();
            return 0;

        case WM_APP_FULL_EXIT:
            g_app_running = 0;
            if (fn_stop) fn_stop();
            close_ui_window();
            Shell_NotifyIconW(NIM_DELETE, &g_nid);
            PostQuitMessage(0);
            return 0;

        case WM_DESTROY:
            Shell_NotifyIconW(NIM_DELETE, &g_nid);
            PostQuitMessage(0);
            return 0;
    }
    return DefWindowProcA(hwnd, msg, wParam, lParam);
}

int main(int argc, char *argv[]) {
    GetModuleFileNameA(NULL, g_base_dir, MAX_PATH);
    char *last_slash = strrchr(g_base_dir, '\\');
    if (last_slash) *last_slash = '\0';
    SetCurrentDirectoryA(g_base_dir);

    if (argc > 1 && strcmp(argv[1], "--gen-ico") == 0) {
        generate_ico_file_on_disk("app.ico");
        return 0;
    }

    if (GetFileAttributesA("app.ico") == INVALID_FILE_ATTRIBUTES) {
        generate_ico_file_on_disk("app.ico");
    }

    HWND existing_tray = FindWindowA("V21TrayHostClass", NULL);
    if (existing_tray != NULL) {
        PostMessageA(existing_tray, WM_APP_SHOW_UI, 0, 0);
        return 0;
    }

    ensure_admin_privileges();
    SetConsoleOutputCP(CP_UTF8);

    existing_tray = FindWindowA("V21TrayHostClass", NULL);
    if (existing_tray != NULL) {
        PostMessageA(existing_tray, WM_APP_SHOW_UI, 0, 0);
        return 0;
    }

    HANDLE hMutex = CreateMutexA(NULL, TRUE, "Local\\V21_DEMA_SINGLE_INSTANCE_LOCK");
    if (!hMutex || GetLastError() == ERROR_ALREADY_EXISTS) {
        launch_or_restore_ui();
        return 0;
    }

    HMODULE hDll = LoadLibraryA("top_core.dll");
    if (!hDll) {
        MessageBoxW(NULL, L"Не найден файл top_core.dll в папке с программой!", L"V21 Error", MB_ICONERROR);
        return 1;
    }

    fn_start       = (pfn_top_start)(void*)GetProcAddress(hDll, "top_start");
    fn_stop        = (pfn_top_stop)(void*)GetProcAddress(hDll, "top_stop");
    fn_is_running  = (pfn_top_is_running)(void*)GetProcAddress(hDll, "top_is_running");
    fn_ping        = (pfn_top_ping)(void*)GetProcAddress(hDll, "top_ping");
    fn_fetch_sub   = (pfn_top_fetch_sub)(void*)GetProcAddress(hDll, "top_fetch_sub");
    fn_fetch_multi = (pfn_top_fetch_multi)(void*)GetProcAddress(hDll, "top_fetch_sub_multi");
    fn_get_traffic = (pfn_top_get_traffic)(void*)GetProcAddress(hDll, "top_get_traffic_stats");
    fn_set_options = (pfn_top_set_options)(void*)GetProcAddress(hDll, "top_set_options");
    fn_get_options = (pfn_top_get_options)(void*)GetProcAddress(hDll, "top_get_options");
    fn_set_edge_mux = (pfn_top_set_edge_mux)(void*)GetProcAddress(hDll, "top_set_edge_mux");
    if (fn_set_edge_mux) {
        DWORD value = 0, size = sizeof(value);
        if (RegGetValueA(HKEY_CURRENT_USER, "Software\\V21", "EdgeMux",
                         RRF_RT_REG_DWORD, NULL, &value, &size) == ERROR_SUCCESS) {
            g_edge_mux = value == 1;
        }
        fn_set_edge_mux(g_edge_mux);
    }
    fn_read_logs   = (pfn_top_read_logs)(void*)GetProcAddress(hDll, "top_read_logs");
    fn_clear_logs  = (pfn_top_clear_logs)(void*)GetProcAddress(hDll, "top_clear_logs");

    if (fn_stop) fn_stop();

    load_saved_sub();

    WSADATA wsa;
    WSAStartup(MAKEWORD(2, 2), &wsa);

    SOCKET srv = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    int excl = 1;
    setsockopt(srv, SOL_SOCKET, SO_EXCLUSIVEADDRUSE, (const char*)&excl, sizeof(excl));

    struct sockaddr_in addr = {0};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = inet_addr("127.0.0.1");
    addr.sin_port = htons(19888);

    if (bind(srv, (struct sockaddr*)&addr, sizeof(addr)) != 0) {
        launch_or_restore_ui();
        return 0;
    }
    listen(srv, 10);

    g_wm_taskbar_created = RegisterWindowMessageA("TaskbarCreated");

    g_icon_red    = load_app_icon(0);
    g_icon_yellow = create_procedural_v21_icon(1);

    WNDCLASSA wc = {0};
    wc.lpfnWndProc   = tray_wnd_proc;
    wc.hInstance     = GetModuleHandleA(NULL);
    wc.hIcon         = g_icon_red;
    wc.lpszClassName = "V21TrayHostClass";
    RegisterClassA(&wc);

    g_tray_hwnd = CreateWindowExA(0, wc.lpszClassName, "V21 Tray Host", 0, 0, 0, 0, 0, NULL, NULL, wc.hInstance, NULL);

    g_nid.cbSize           = sizeof(NOTIFYICONDATAW);
    g_nid.hWnd             = g_tray_hwnd;
    g_nid.uID              = 1;
    g_nid.uFlags           = NIF_ICON | NIF_MESSAGE | NIF_TIP;
    g_nid.uCallbackMessage = WM_TRAYICON;
    g_nid.hIcon            = g_icon_red;
    wcscpy(g_nid.szTip, L"V21 VPN // Отключено (Dema)");
    Shell_NotifyIconW(NIM_ADD, &g_nid);

    SHChangeNotify(SHCNE_ASSOCCHANGED, SHCNF_IDLIST, NULL, NULL);

    CreateThread(NULL, 0, http_server_thread, (LPVOID)(uintptr_t)srv, 0, NULL);
    Sleep(150);

    launch_or_restore_ui();

    MSG msg;
    while (GetMessageA(&msg, NULL, 0, 0) > 0) {
        TranslateMessage(&msg);
        DispatchMessageA(&msg);
    }

    if (fn_stop) fn_stop();
    closesocket(srv);
    WSACleanup();
    FreeLibrary(hDll);
    if (hMutex) CloseHandle(hMutex);
    return 0;
}