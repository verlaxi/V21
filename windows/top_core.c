#define _CRT_SECURE_NO_WARNINGS
#define _WIN32_WINNT 0x0600
#define BUILD_DLL
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <winhttp.h>
#include <iphlpapi.h>
#include <netioapi.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <ctype.h>
#include "top_core.h"

static PROCESS_INFORMATION pi = {0};
static HANDLE hLogFile = NULL;
static char g_routed_server_ip[64] = {0};
static char g_physical_gw[64] = {0};
static char g_log_file_path[MAX_PATH + 128] = {0};

static char g_bypass_ips[32][32];
static int  g_bypass_count = 0;

static int g_opt_kill_zapret = 1;
static int g_opt_block_quic  = 1;
static volatile LONG g_opt_edge_mux = 0;

static uint64_t g_last_rx = 0;
static uint64_t g_last_tx = 0;
static DWORD    g_last_tick = 0;

typedef struct {
    int  is_valid;
    char uuid[256];
    char host[128];
    int  port;
    char security[32];
    char type[32];
    char sni[128];
    char pbk[128];
    char sid[32];
    char fp[32];
    char flow[64];
    char spx[64];
    char path[128];
    char mode[32];
    char name[128];
    char host_header[128];
} VlessConfig;

static void get_base_dir(char *buf, size_t size) {
    GetModuleFileNameA(NULL, buf, (DWORD)size);
    char *last_slash = strrchr(buf, '\\');
    if (last_slash) *last_slash = '\0';
}

static int run_cmd_silent(const char *cmd) {
    STARTUPINFOA si = {0};
    PROCESS_INFORMATION p = {0};
    si.cb = sizeof(si);
    si.dwFlags = STARTF_USESHOWWINDOW;
    si.wShowWindow = SW_HIDE;

    char mutable_cmd[1024];
    snprintf(mutable_cmd, sizeof(mutable_cmd), "cmd.exe /c %s", cmd);

    if (!CreateProcessA(NULL, mutable_cmd, NULL, NULL, FALSE, CREATE_NO_WINDOW, NULL, NULL, &si, &p)) {
        return -1;
    }
    WaitForSingleObject(p.hProcess, 6000);
    DWORD exit_code = 1;
    GetExitCodeProcess(p.hProcess, &exit_code);
    CloseHandle(p.hProcess);
    CloseHandle(p.hThread);
    return (int)exit_code;
}

TOP_API void top_set_edge_mux(int enabled) {
    InterlockedExchange(&g_opt_edge_mux, enabled ? 1 : 0);
}

TOP_API void top_set_options(int kill_zapret, int block_quic) {
    g_opt_kill_zapret = kill_zapret ? 1 : 0;
    g_opt_block_quic  = block_quic  ? 1 : 0;
    if (g_opt_kill_zapret && top_is_running()) {
        run_cmd_silent("taskkill /f /im winws.exe >nul 2>&1");
        run_cmd_silent("net stop zapret >nul 2>&1");
    }
}

TOP_API void top_get_options(int *kill_zapret, int *block_quic) {
    if (kill_zapret) *kill_zapret = g_opt_kill_zapret;
    if (block_quic)  *block_quic  = g_opt_block_quic;
}

TOP_API int top_read_logs(char *out_buf, size_t max_len) {
    if (!out_buf || max_len == 0) return 0;
    out_buf[0] = '\0';

    char base_dir[MAX_PATH];
    get_base_dir(base_dir, sizeof(base_dir));

    char p1[MAX_PATH + 64], p2[MAX_PATH + 64], p3[MAX_PATH + 64];
    snprintf(p1, sizeof(p1), "%s\\core\\xray_output.log", base_dir);
    snprintf(p2, sizeof(p2), "%s\\core\\Xray-windows-64\\xray_output.log", base_dir);
    snprintf(p3, sizeof(p3), "%s\\xray_output.log", base_dir);

    const char *candidates[3] = {
        g_log_file_path[0] ? g_log_file_path : p1,
        p2,
        p3
    };

    HANDLE hFile = INVALID_HANDLE_VALUE;
    for (int i = 0; i < 3; i++) {
        hFile = CreateFileA(candidates[i], GENERIC_READ,
                            FILE_SHARE_READ | FILE_SHARE_WRITE, NULL,
                            OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
        if (hFile != INVALID_HANDLE_VALUE) break;
    }

    if (hFile == INVALID_HANDLE_VALUE) {
        strncpy(out_buf, "[V21 LOG] Журнал пока не создан. Включи туннель, чтобы Xray записал события.", max_len - 1);
        return 1;
    }

    LARGE_INTEGER fsize;
    if (GetFileSizeEx(hFile, &fsize) && fsize.QuadPart > 0) {
        LONGLONG read_len = (LONGLONG)(max_len - 1);
        if (fsize.QuadPart > read_len) {
            LARGE_INTEGER offset;
            offset.QuadPart = fsize.QuadPart - read_len;
            SetFilePointerEx(hFile, offset, NULL, FILE_BEGIN);
        } else {
            read_len = fsize.QuadPart;
        }
        DWORD bytes_read = 0;
        if (ReadFile(hFile, out_buf, (DWORD)read_len, &bytes_read, NULL)) {
            out_buf[bytes_read] = '\0';
            for (DWORD k = 0; k < bytes_read; k++) {
                unsigned char c = (unsigned char)out_buf[k];
                if ((c < 32 && c != '\n' && c != '\r' && c != '\t') || c >= 127) {
                    out_buf[k] = ' ';
                }
            }
        }
    } else {
        strncpy(out_buf, "[V21 LOG] Туннель работает штатно, ошибок и предупреждений нет.", max_len - 1);
    }

    CloseHandle(hFile);
    return 1;
}

TOP_API void top_clear_logs(void) {
    if (g_log_file_path[0] != '\0') {
        HANDLE hFile = CreateFileA(g_log_file_path, GENERIC_WRITE,
                                   FILE_SHARE_READ | FILE_SHARE_WRITE, NULL,
                                   TRUNCATE_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
        if (hFile != INVALID_HANDLE_VALUE) {
            CloseHandle(hFile);
        }
    }
}

TOP_API void top_get_traffic_stats(uint64_t *total_bytes, uint64_t *down_bps, uint64_t *up_bps) {
    *total_bytes = 0;
    *down_bps = 0;
    *up_bps = 0;

    if (!top_is_running()) {
        g_last_rx = 0;
        g_last_tx = 0;
        g_last_tick = 0;
        return;
    }

    MIB_IF_ROW2 row;
    ZeroMemory(&row, sizeof(row));
    if (ConvertInterfaceAliasToLuid(L"MyVPN_TUN", &row.InterfaceLuid) != NO_ERROR) {
        return;
    }
    if (GetIfEntry2(&row) != NO_ERROR) {
        return;
    }

    uint64_t rx = row.InOctets;
    uint64_t tx = row.OutOctets;
    *total_bytes = rx + tx;

    DWORD now = GetTickCount();
    if (g_last_tick > 0 && now > g_last_tick) {
        DWORD dt_ms = now - g_last_tick;
        if (dt_ms >= 200) {
            *down_bps = (rx >= g_last_rx) ? ((rx - g_last_rx) * 1000ULL / dt_ms) : 0;
            *up_bps   = (tx >= g_last_tx) ? ((tx - g_last_tx) * 1000ULL / dt_ms) : 0;
            g_last_rx = rx;
            g_last_tx = tx;
            g_last_tick = now;
        }
    } else {
        g_last_rx = rx;
        g_last_tx = tx;
        g_last_tick = now;
    }
}

static int get_default_gateway_and_ip(char *out_gw, size_t gw_len, char *out_ip, size_t ip_len) {
    strcpy(out_gw, "");
    strcpy(out_ip, "0.0.0.0");

    ULONG buf_len = sizeof(IP_ADAPTER_INFO) * 32;
    IP_ADAPTER_INFO *adapters = (IP_ADAPTER_INFO *)malloc(buf_len);
    if (!adapters) return 0;

    if (GetAdaptersInfo(adapters, &buf_len) == ERROR_BUFFER_OVERFLOW) {
        free(adapters);
        adapters = (IP_ADAPTER_INFO *)malloc(buf_len);
        if (!adapters) return 0;
    }

    int found = 0;
    if (GetAdaptersInfo(adapters, &buf_len) == NO_ERROR) {
        for (IP_ADAPTER_INFO *a = adapters; a != NULL; a = a->Next) {
            if (strstr(a->Description, "Wintun") ||
                strstr(a->Description, "Sing-Box") ||
                strstr(a->Description, "TAP-") ||
                strstr(a->Description, "VPN") ||
                strstr(a->AdapterName, "MyVPN_TUN")) {
                continue;
            }

            const char *gw = a->GatewayList.IpAddress.String;
            const char *ip = a->IpAddressList.IpAddress.String;
            if (gw && gw[0] != '\0' && strcmp(gw, "0.0.0.0") != 0 &&
                ip && ip[0] != '\0' && strcmp(ip, "0.0.0.0") != 0 &&
                strncmp(ip, "10.0.85.", 8) != 0 &&
                strncmp(ip, "172.18.", 7) != 0 &&
                strncmp(ip, "169.254.", 8) != 0) {
                strncpy(out_gw, gw, gw_len - 1);
                out_gw[gw_len - 1] = '\0';
                strncpy(out_ip, ip, ip_len - 1);
                out_ip[ip_len - 1] = '\0';
                found = 1;
                break;
            }
        }
    }
    free(adapters);
    return found;
}

static int resolve_host_ipv4(const char *host, char *out_ip, size_t max_len) {
    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa) != 0) return 0;

    struct in_addr addr;
    if (inet_pton(AF_INET, host, &addr) == 1) {
        strncpy(out_ip, host, max_len - 1);
        out_ip[max_len - 1] = '\0';
        WSACleanup();
        return 1;
    }

    struct addrinfo hints = {0}, *res = NULL;
    hints.ai_family = AF_INET;
    hints.ai_socktype = SOCK_STREAM;
    int ok = 0;
    if (getaddrinfo(host, NULL, &hints, &res) == 0 && res) {
        struct sockaddr_in *ipv4 = (struct sockaddr_in *)res->ai_addr;
        inet_ntop(AF_INET, &(ipv4->sin_addr), out_ip, (socklen_t)max_len);
        freeaddrinfo(res);
        ok = 1;
    }
    WSACleanup();
    return ok;
}

static void add_ru_direct_routes(const char *gateway_ip) {
    if (!gateway_ip || !gateway_ip[0]) return;
    g_bypass_count = 0;

    const char *static_nets[][2] = {
        { "77.88.8.8",     "255.255.255.255" },
        { "77.88.8.1",     "255.255.255.255" },
        { "87.240.128.0",  "255.255.192.0"   },
        { "93.186.224.0",  "255.255.240.0"   },
        { "185.32.248.0",  "255.255.252.0"   }
    };

    char cmd[512];
    for (int i = 0; i < 5; i++) {
        snprintf(cmd, sizeof(cmd), "route add %s mask %s %s metric 1 >nul 2>&1",
                 static_nets[i][0], static_nets[i][1], gateway_ip);
        run_cmd_silent(cmd);
        strncpy(g_bypass_ips[g_bypass_count++], static_nets[i][0], 31);
    }

    const char *ru_domains[] = {
        "vk.com", "api.vk.com", "login.vk.com", "id.vk.com",
        "userapi.com", "sun9-1.userapi.com", "yandex.ru"
    };
    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa) == 0) {
        for (int i = 0; i < 7 && g_bypass_count < 30; i++) {
            struct addrinfo hints = {0}, *res = NULL;
            hints.ai_family = AF_INET;
            hints.ai_socktype = SOCK_STREAM;
            if (getaddrinfo(ru_domains[i], NULL, &hints, &res) == 0 && res) {
                for (struct addrinfo *p = res; p != NULL && g_bypass_count < 30; p = p->ai_next) {
                    char ip_str[32] = {0};
                    struct sockaddr_in *ipv4 = (struct sockaddr_in *)p->ai_addr;
                    inet_ntop(AF_INET, &(ipv4->sin_addr), ip_str, sizeof(ip_str));
                    if (ip_str[0]) {
                        snprintf(cmd, sizeof(cmd), "route add %s mask 255.255.255.255 %s metric 1 >nul 2>&1", ip_str, gateway_ip);
                        run_cmd_silent(cmd);
                        strncpy(g_bypass_ips[g_bypass_count++], ip_str, 31);
                    }
                }
                freeaddrinfo(res);
            }
        }
        WSACleanup();
    }
}

static void remove_ru_direct_routes(void) {
    char cmd[256];
    for (int i = 0; i < g_bypass_count; i++) {
        if (g_bypass_ips[i][0]) {
            snprintf(cmd, sizeof(cmd), "route delete %s >nul 2>&1", g_bypass_ips[i]);
            run_cmd_silent(cmd);
        }
    }
    g_bypass_count = 0;
}

static void url_decode(char *str) {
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

// Удаляем смайлики и служебные теги из названия, оставляя чистое имя и протокол
static void clean_display_name(char *name, const char *type) {
    char *vless_tail = strstr(name, "vless://");
    if (vless_tail) *vless_tail = '\0';
    char *http_tail = strstr(name, "http");
    if (http_tail) *http_tail = '\0';

    // Пропускаем не-ASCII символы (например, эмодзи черепа в начале)
    unsigned char *p = (unsigned char *)name;
    while (*p && (*p >= 128 || isspace(*p))) {
        p++;
    }
    if (p != (unsigned char *)name) {
        memmove(name, p, strlen((char *)p) + 1);
    }

    char *proto_tag = strstr(name, "(VLESS");
    if (!proto_tag) proto_tag = strstr(name, "[VLESS");
    if (!proto_tag) proto_tag = strstr(name, " - VLESS");
    if (proto_tag) *proto_tag = '\0';

    char *first_close_paren = strchr(name, ')');
    if (first_close_paren) {
        *(first_close_paren + 1) = '\0';
    }

    size_t len = strlen(name);
    while (len > 0 && isspace((unsigned char)name[len - 1])) {
        name[--len] = '\0';
    }
    if (name[0] == '\0') {
        if (type && _stricmp(type, "xhttp") == 0) strcpy(name, "Banditos Rezervus [XHTTP]");
        else strcpy(name, "Banditos Main [TCP]");
    }
}

static void get_query_param(const char *query, const char *key, char *out_val, size_t max_len) {
    out_val[0] = '\0';
    if (!query || !key) return;

    char search_key[64];
    snprintf(search_key, sizeof(search_key), "%s=", key);
    size_t key_len = strlen(search_key);

    const char *p = query;
    while ((p = strstr(p, search_key)) != NULL) {
        if (p == query || *(p - 1) == '&' || *(p - 1) == '?') {
            const char *val_start = p + key_len;
            const char *val_end = strpbrk(val_start, "&#\r\n ");
            size_t len = val_end ? (size_t)(val_end - val_start) : strlen(val_start);
            if (len >= max_len) len = max_len - 1;
            memcpy(out_val, val_start, len);
            out_val[len] = '\0';
            url_decode(out_val);
            return;
        }
        p += key_len;
    }
}

static void normalize_base64_rawurl(char *s) {
    for (char *p = s; *p; ++p) {
        if (*p == '+') *p = '-';
        else if (*p == '/') *p = '_';
        else if (*p == '=') { *p = '\0'; break; }
    }
}

static int base64_decode_str(const char *in, char *out, size_t out_max) {
    size_t out_len = 0;
    unsigned int val = 0;
    int valb = -8;
    for (const unsigned char *p = (const unsigned char *)in; *p; ++p) {
        if (isspace(*p) || *p == '=') continue;
        int d = -1;
        if (*p >= 'A' && *p <= 'Z') d = *p - 'A';
        else if (*p >= 'a' && *p <= 'z') d = *p - 'a' + 26;
        else if (*p >= '0' && *p <= '9') d = *p - '0' + 52;
        else if (*p == '+' || *p == '-') d = 62;
        else if (*p == '/' || *p == '_') d = 63;
        if (d == -1) return 0;

        val = (val << 6) + d;
        valb += 6;
        if (valb >= 0) {
            if (out_len + 1 >= out_max) break;
            out[out_len++] = (char)((val >> valb) & 0xFF);
            valb -= 8;
        }
    }
    out[out_len] = '\0';
    return (int)out_len;
}

static size_t profile_prefix(const char *uri) {
    if (_strnicmp(uri, "vless://", 8) == 0) return 8;
    if (_strnicmp(uri, "hysteria2://", 12) == 0) return 12;
    if (_strnicmp(uri, "hy2://", 6) == 0) return 6;
    return 0;
}

static const char *find_profile(const char *text) {
    for (const char *p = text; *p; ++p) {
        if (profile_prefix(p)) return p;
    }
    return NULL;
}

static int decode_profile_auth(char *auth) {
    char *src = auth, *dst = auth;
    while (*src) {
        if (*src != '%') {
            *dst++ = *src++;
            continue;
        }
        if (!isxdigit((unsigned char)src[1]) || !isxdigit((unsigned char)src[2])) return 0;
        char hex[3] = {src[1], src[2], '\0'};
        int value = (int)strtol(hex, NULL, 16);
        if (value == 0) return 0;
        *dst++ = (char)value;
        src += 3;
    }
    *dst = '\0';
    return 1;
}

static int parse_profile_uri(const char *uri, VlessConfig *cfg) {
    memset(cfg, 0, sizeof(*cfg));
    if (!uri) return 0;
    while (isspace((unsigned char)*uri)) uri++;
    size_t prefix = profile_prefix(uri);
    if (!prefix) return 0;
    int hy2 = prefix != 8;
    const char *auth = uri + prefix;
    const char *authority_end = auth + strcspn(auth, "/?# \r\n\t");
    const char *at = memchr(auth, '@', (size_t)(authority_end - auth));
    if (!at || at == auth || (size_t)(at - auth) >= sizeof(cfg->uuid)) return 0;
    memcpy(cfg->uuid, auth, (size_t)(at - auth));
    if ((hy2 && !decode_profile_auth(cfg->uuid)) || (!hy2 && strlen(cfg->uuid) < 8)) return 0;

    const char *host = at + 1;
    const char *colon = memchr(host, ':', (size_t)(authority_end - host));
    const char *host_end = colon ? colon : authority_end;
    size_t length = (size_t)(host_end - host);
    if (!length || length >= sizeof(cfg->host)) return 0;
    for (const char *p = host; p < host_end; ++p) {
        if (!isalnum((unsigned char)*p) && *p != '.' && *p != '-' && *p != '_') return 0;
    }
    memcpy(cfg->host, host, length);
    cfg->port = 443;
    if (colon) {
        char *end;
        long port = strtol(colon + 1, &end, 10);
        if (end != authority_end || port < 1 || port > 65535) return 0;
        cfg->port = (int)port;
    }

    const char *hash = strchr(authority_end, '#');
    const char *query = strchr(authority_end, '?');
    if (query && hash && query > hash) query = NULL;
    if (query) {
        get_query_param(query, "sni", cfg->sni, sizeof(cfg->sni));
        if (!cfg->sni[0]) get_query_param(query, "servername", cfg->sni, sizeof(cfg->sni));
        if (hy2) {
            get_query_param(query, "obfs", cfg->sid, sizeof(cfg->sid));
            get_query_param(query, "obfs-password", cfg->pbk, sizeof(cfg->pbk));
            if (cfg->sid[0] && (_stricmp(cfg->sid, "salamander") != 0 || !cfg->pbk[0])) return 0;
        } else {
            get_query_param(query, "security", cfg->security, sizeof(cfg->security));
            get_query_param(query, "type", cfg->type, sizeof(cfg->type));
            get_query_param(query, "pbk", cfg->pbk, sizeof(cfg->pbk));
            get_query_param(query, "sid", cfg->sid, sizeof(cfg->sid));
            get_query_param(query, "fp", cfg->fp, sizeof(cfg->fp));
            get_query_param(query, "flow", cfg->flow, sizeof(cfg->flow));
            get_query_param(query, "spx", cfg->spx, sizeof(cfg->spx));
            get_query_param(query, "path", cfg->path, sizeof(cfg->path));
            get_query_param(query, "mode", cfg->mode, sizeof(cfg->mode));
            get_query_param(query, "host", cfg->host_header, sizeof(cfg->host_header));
        }
    }

    if (hy2) {
        strcpy(cfg->type, "hy2");
        strcpy(cfg->security, "tls");
    } else {
        if (!cfg->type[0]) strcpy(cfg->type, "tcp");
        if (!cfg->security[0]) strcpy(cfg->security, "reality");
        if (!cfg->fp[0]) strcpy(cfg->fp, "firefox");
        if (_stricmp(cfg->type, "websocket") == 0) strcpy(cfg->type, "ws");
        if (_stricmp(cfg->type, "splithttp") == 0) strcpy(cfg->type, "xhttp");
        if (!strcmp(cfg->path, "/cbn/v1/assets")) strcpy(cfg->path, "/cdn/v1/assets");
        if (_stricmp(cfg->security, "reality") == 0) {
            normalize_base64_rawurl(cfg->pbk);
            size_t key_length = strlen(cfg->pbk);
            if (key_length < 42 || key_length > 44 || !cfg->sni[0]) return 0;
        }
    }
    if (!cfg->sni[0]) strcpy(cfg->sni, cfg->host);

    if (hash && hash[1]) {
        strncpy(cfg->name, hash + 1, sizeof(cfg->name) - 1);
        cfg->name[strcspn(cfg->name, "\r\n")] = '\0';
        url_decode(cfg->name);
    }
    if (!cfg->name[0] && (hy2 || _stricmp(cfg->type, "ws") == 0)) {
        snprintf(cfg->name, sizeof(cfg->name), "%s", hy2 ? "Hysteria 2" : "VLESS WS");
    }
    clean_display_name(cfg->name, cfg->type);
    cfg->is_valid = 1;
    return 1;
}


TOP_API int top_ping(const char *host, int port, int timeout_ms) {
    if (!host || port <= 0) return -1;
    if (timeout_ms <= 0) timeout_ms = 2000;

    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa) != 0) return -1;

    struct addrinfo hints = {0}, *res = NULL;
    hints.ai_family = AF_INET;
    hints.ai_socktype = SOCK_STREAM;
    hints.ai_protocol = IPPROTO_TCP;

    char port_str[16];
    snprintf(port_str, sizeof(port_str), "%d", port);

    if (getaddrinfo(host, port_str, &hints, &res) != 0 || !res) {
        WSACleanup();
        return -1;
    }

    SOCKET sock = socket(res->ai_family, res->ai_socktype, res->ai_protocol);
    if (sock == INVALID_SOCKET) {
        freeaddrinfo(res);
        WSACleanup();
        return -1;
    }

    u_long mode = 1;
    ioctlsocket(sock, FIONBIO, &mode);

    LARGE_INTEGER freq, t_start, t_end;
    QueryPerformanceFrequency(&freq);
    QueryPerformanceCounter(&t_start);

    connect(sock, res->ai_addr, (int)res->ai_addrlen);

    fd_set write_fds, err_fds;
    FD_ZERO(&write_fds);
    FD_ZERO(&err_fds);
    FD_SET(sock, &write_fds);
    FD_SET(sock, &err_fds);

    struct timeval tv;
    tv.tv_sec = timeout_ms / 1000;
    tv.tv_usec = (timeout_ms % 1000) * 1000;

    int ping_ms = -1;
    int sel = select(0, NULL, &write_fds, &err_fds, &tv);
    if (sel > 0 && FD_ISSET(sock, &write_fds) && !FD_ISSET(sock, &err_fds)) {
        int so_error = 0;
        int len = sizeof(so_error);
        getsockopt(sock, SOL_SOCKET, SO_ERROR, (char*)&so_error, &len);
        if (so_error == 0) {
            QueryPerformanceCounter(&t_end);
            ping_ms = (int)(((t_end.QuadPart - t_start.QuadPart) * 1000) / freq.QuadPart);
            if (ping_ms == 0) ping_ms = 1;
        }
    }

    closesocket(sock);
    freeaddrinfo(res);
    WSACleanup();
    return ping_ms;
}

static uint64_t parse_header_uint64(const char *hdr, const char *key) {
    const char *p = strstr(hdr, key);
    if (!p) return 0;
    p += strlen(key);
    return (uint64_t)_strtoui64(p, NULL, 10);
}

// Умное извлечение уникальных протоколов/серверов из текста подписки без дубликатов
static int extract_unique_profiles(const char *text, char out_uris[9][1024], int max_nodes, TopSubInfo *out_first) {
    int count = 0;
    VlessConfig parsed_list[9];
    memset(parsed_list, 0, sizeof(parsed_list));

    const char *p = text;
    while (p && *p && count < max_nodes) {
        const char *vpos = find_profile(p);
        if (!vpos) break;

        size_t line_len = strcspn(vpos, "\r\n ");
        // На случай если две ссылки склеены без пробела
        const char *next_vless = find_profile(vpos + profile_prefix(vpos));
        if (next_vless && (size_t)(next_vless - vpos) < line_len) {
            line_len = (size_t)(next_vless - vpos);
        }

        char candidate[1024] = {0};
        if (line_len >= sizeof(candidate)) line_len = sizeof(candidate) - 1;
        memcpy(candidate, vpos, line_len);
        candidate[line_len] = '\0';

        VlessConfig cfg;
        if (parse_profile_uri(candidate, &cfg)) {
            // Проверяем, нет ли уже такого же протокола + порта + хоста в списке
            int is_duplicate = 0;
            for (int i = 0; i < count; i++) {
                if (_stricmp(parsed_list[i].host, cfg.host) == 0 &&
                    parsed_list[i].port == cfg.port &&
                    _stricmp(parsed_list[i].type, cfg.type) == 0) {
                    is_duplicate = 1;
                    break;
                }
            }

            if (!is_duplicate) {
                parsed_list[count] = cfg;
                strncpy(out_uris[count], candidate, 1023);
                out_uris[count][1023] = '\0';

                if (count == 0 && out_first) {
                    strncpy(out_first->vless_uri, candidate, sizeof(out_first->vless_uri) - 1);
                    strncpy(out_first->server_name, cfg.name, sizeof(out_first->server_name) - 1);
                    strncpy(out_first->host, cfg.host, sizeof(out_first->host) - 1);
                    strncpy(out_first->proto_type, cfg.type, sizeof(out_first->proto_type) - 1);
                    out_first->port = cfg.port;
                }
                count++;
            }
        }

        p = vpos + line_len;
    }

    return count;
}

// Скачивает подписку или разбирает строку и раскладывает уникальные протоколы по слотам
TOP_API int top_fetch_sub_multi(const char *sub_url, char out_uris[9][1024], int max_nodes, TopSubInfo *out_first) {
    if (!sub_url || !out_uris || max_nodes <= 0) return 0;
    if (max_nodes > 9) max_nodes = 9;
    if (out_first) memset(out_first, 0, sizeof(TopSubInfo));

    while (*sub_url && isspace((unsigned char)*sub_url)) sub_url++;

    // Если передано одну или несколько прямых ссылок vless://
    if (profile_prefix(sub_url) != 0) {
        return extract_unique_profiles(sub_url, out_uris, max_nodes, out_first);
    }

    WCHAR w_url[1024] = {0};
    MultiByteToWideChar(CP_UTF8, 0, sub_url, -1, w_url, 1024);

    URL_COMPONENTS urlComp = {0};
    urlComp.dwStructSize = sizeof(urlComp);
    WCHAR w_host[256] = {0};
    WCHAR w_path[512] = {0};
    urlComp.lpszHostName = w_host;
    urlComp.dwHostNameLength = 256;
    urlComp.lpszUrlPath = w_path;
    urlComp.dwUrlPathLength = 512;

    if (!WinHttpCrackUrl(w_url, 0, 0, &urlComp)) return 0;

    HINTERNET hSession = WinHttpOpen(L"TOP-VPN-Client/1.0", WINHTTP_ACCESS_TYPE_NO_PROXY, WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0);
    if (!hSession) return 0;

    HINTERNET hConnect = WinHttpConnect(hSession, w_host, urlComp.nPort, 0);
    if (!hConnect) { WinHttpCloseHandle(hSession); return 0; }

    DWORD flags = (urlComp.nScheme == INTERNET_SCHEME_HTTPS) ? WINHTTP_FLAG_SECURE : 0;
    HINTERNET hRequest = WinHttpOpenRequest(hConnect, L"GET", w_path, NULL, WINHTTP_NO_REFERER, WINHTTP_DEFAULT_ACCEPT_TYPES, flags);
    if (!hRequest) { WinHttpCloseHandle(hConnect); WinHttpCloseHandle(hSession); return 0; }

    if (flags & WINHTTP_FLAG_SECURE) {
        DWORD sec_flags = SECURITY_FLAG_IGNORE_UNKNOWN_CA |
                          SECURITY_FLAG_IGNORE_CERT_WRONG_USAGE |
                          SECURITY_FLAG_IGNORE_CERT_CN_INVALID |
                          SECURITY_FLAG_IGNORE_CERT_DATE_INVALID;
        WinHttpSetOption(hRequest, WINHTTP_OPTION_SECURITY_FLAGS, &sec_flags, sizeof(sec_flags));
    }

    int count = 0;
    if (WinHttpSendRequest(hRequest, WINHTTP_NO_ADDITIONAL_HEADERS, 0, WINHTTP_NO_REQUEST_DATA, 0, 0, 0) &&
        WinHttpReceiveResponse(hRequest, NULL)) {

        if (out_first) {
            WCHAR w_userinfo[512] = {0};
            DWORD ui_len = sizeof(w_userinfo);
            if (WinHttpQueryHeaders(hRequest, WINHTTP_QUERY_CUSTOM, L"Subscription-Userinfo", w_userinfo, &ui_len, WINHTTP_NO_HEADER_INDEX)) {
                char userinfo[512] = {0};
                WideCharToMultiByte(CP_UTF8, 0, w_userinfo, -1, userinfo, sizeof(userinfo), NULL, NULL);
                uint64_t up   = parse_header_uint64(userinfo, "upload=");
                uint64_t down = parse_header_uint64(userinfo, "download=");
                out_first->used_bytes  = up + down;
                out_first->total_bytes = parse_header_uint64(userinfo, "total=");
                out_first->expire_unix = parse_header_uint64(userinfo, "expire=");
            }
        }

        static char body[32768];
        static char decoded[32768];
        memset(body, 0, sizeof(body));
        memset(decoded, 0, sizeof(decoded));

        DWORD total_read = 0, dwSize = 0, dwDownloaded = 0;
        while (WinHttpQueryDataAvailable(hRequest, &dwSize) && dwSize > 0) {
            if (total_read + dwSize >= sizeof(body) - 1) dwSize = (DWORD)(sizeof(body) - 1 - total_read);
            if (WinHttpReadData(hRequest, body + total_read, dwSize, &dwDownloaded)) {
                total_read += dwDownloaded;
            }
            if (total_read >= sizeof(body) - 1) break;
        }
        body[total_read] = '\0';

        const char *target_text = body;
        if (find_profile(body) == NULL) {
            if (base64_decode_str(body, decoded, sizeof(decoded)) > 0) {
                target_text = decoded;
            }
        }

        // Очищаем целевой массив перед заполнением свежими данными из подписки (никаких заглушек!)
        for (int i = 0; i < max_nodes; i++) {
            out_uris[i][0] = '\0';
        }
        count = extract_unique_profiles(target_text, out_uris, max_nodes, out_first);
    }

    WinHttpCloseHandle(hRequest);
    WinHttpCloseHandle(hConnect);
    WinHttpCloseHandle(hSession);
    return count;
}

TOP_API int top_fetch_sub(const char *sub_url, TopSubInfo *out_info) {
    char temp_uris[9][1024];
    memset(temp_uris, 0, sizeof(temp_uris));
    int c = top_fetch_sub_multi(sub_url, temp_uris, 1, out_info);
    return (c > 0) ? 1 : 0;
}

static int escape_json_string(const char *value, char *out, size_t capacity) {
    size_t used = 0;
    for (const unsigned char *p = (const unsigned char *)value; *p; ++p) {
        if (*p < 0x20) {
            if (used + 6 >= capacity) return 0;
            snprintf(out + used, capacity - used, "\\u%04x", (unsigned)*p);
            used += 6;
        } else {
            if (used + 2 >= capacity) return 0;
            if (*p == '"' || *p == '\\') out[used++] = '\\';
            out[used++] = (char)*p;
        }
    }
    out[used] = '\0';
    return 1;
}


static int generate_config(const char *config_path, const char *core_dir, const VlessConfig *vless, const char *local_ip) {
    if (!vless || !vless->is_valid) {
        return 0;
    }

    char send_through_prop[128] = "";
    if (local_ip && local_ip[0] != '\0' && strcmp(local_ip, "0.0.0.0") != 0) {
        snprintf(send_through_prop, sizeof(send_through_prop), "      \"sendThrough\": \"%s\",\n", local_ip);
    }

    char plain_host[768], credential[1536], sni[768], path[768], host_header[768];
    if (!escape_json_string(vless->host, plain_host, sizeof(plain_host)) ||
        !escape_json_string(vless->uuid, credential, sizeof(credential)) ||
        !escape_json_string(vless->sni, sni, sizeof(sni)) ||
        !escape_json_string(vless->path, path, sizeof(path)) ||
        !escape_json_string(vless->host_header, host_header, sizeof(host_header))) return 0;

    char outbound_proxy[8192];
    int length;
    if (_stricmp(vless->type, "hy2") == 0) {
        char mask[1024] = "";
        if (vless->sid[0]) {
            char password[768];
            if (!escape_json_string(vless->pbk, password, sizeof(password))) return 0;
            snprintf(mask, sizeof(mask),
                ",\"finalmask\":{\"udp\":[{\"type\":\"salamander\",\"settings\":{\"password\":\"%s\"}}]}", password);
        }
        length = snprintf(outbound_proxy, sizeof(outbound_proxy),
            "{\"tag\":\"proxy\",\"protocol\":\"hysteria\","
            "\"settings\":{\"version\":2,\"address\":\"%s\",\"port\":%d},"
            "\"streamSettings\":{\"network\":\"hysteria\",\"security\":\"tls\","
            "\"tlsSettings\":{\"serverName\":\"%s\",\"alpn\":[\"h3\"]},"
            "\"hysteriaSettings\":{\"version\":2,\"auth\":\"%s\"}%s}}",
            plain_host, vless->port, sni, credential, mask);
    } else {
        char security[32], type[32], fp[192], key[768], sid[192], spx[384], mode[192], flow[384];
        if (!escape_json_string(vless->security, security, sizeof(security)) ||
            !escape_json_string(vless->type, type, sizeof(type)) ||
            !escape_json_string(vless->fp, fp, sizeof(fp)) ||
            !escape_json_string(vless->pbk, key, sizeof(key)) ||
            !escape_json_string(vless->sid, sid, sizeof(sid)) ||
            !escape_json_string(vless->spx, spx, sizeof(spx)) ||
            !escape_json_string(vless->mode, mode, sizeof(mode)) ||
            !escape_json_string(vless->flow, flow, sizeof(flow))) return 0;
        char transport[1664] = "", tls[2400] = "";
        if (_stricmp(vless->type, "xhttp") == 0) {
            snprintf(transport, sizeof(transport),
                ",\"xhttpSettings\":{\"path\":\"%s\",\"mode\":\"%s\"}",
                path[0] ? path : "/cdn/v1/assets", mode[0] ? mode : "auto");
        } else if (_stricmp(vless->type, "ws") == 0) {
            snprintf(transport, sizeof(transport),
                ",\"wsSettings\":{\"path\":\"%s\",\"host\":\"%s\"}", path[0] ? path : "/", host_header);
        }
        if (_stricmp(vless->security, "reality") == 0) {
            snprintf(tls, sizeof(tls),
                ",\"realitySettings\":{\"fingerprint\":\"%s\",\"serverName\":\"%s\","
                "\"publicKey\":\"%s\",\"shortId\":\"%s\",\"spiderX\":\"%s\"}",
                fp, sni, key, sid, spx[0] ? spx : "/");
        } else if (_stricmp(vless->security, "tls") == 0) {
            snprintf(tls, sizeof(tls),
                ",\"tlsSettings\":{\"serverName\":\"%s\",\"fingerprint\":\"%s\"%s}", sni, fp,
                _stricmp(vless->type, "ws") == 0 ? ",\"alpn\":[\"http/1.1\"]" : "");
        }
        const char *mux = "";
        if (InterlockedCompareExchange(&g_opt_edge_mux, 0, 0) &&
            _stricmp(vless->name, "V21-EDGE") == 0 &&
            _stricmp(vless->type, "ws") == 0 && _stricmp(vless->security, "tls") == 0) {
            mux = ",\"mux\":{\"enabled\":true,\"concurrency\":4,\"xudpConcurrency\":-1,\"xudpProxyUDP443\":\"skip\"}";
        }
        length = snprintf(outbound_proxy, sizeof(outbound_proxy),
            "{\"tag\":\"proxy\",\"protocol\":\"vless\","
            "\"settings\":{\"vnext\":[{\"address\":\"%s\",\"port\":%d,"
            "\"users\":[{\"id\":\"%s\",\"encryption\":\"none\",\"flow\":\"%s\"}]}]},"
            "\"streamSettings\":{\"network\":\"%s\",\"security\":\"%s\"%s%s}%s}",
            plain_host, vless->port, credential,
            _stricmp(vless->type, "tcp") == 0 ? flow : "", type, security, transport, tls, mux);
    }
    if (length < 0 || (size_t)length >= sizeof(outbound_proxy)) return 0;


    char geoip_file[MAX_PATH + 128];
    char geosite_file[MAX_PATH + 128];
    snprintf(geoip_file, sizeof(geoip_file), "%s\\geoip.dat", core_dir);
    snprintf(geosite_file, sizeof(geosite_file), "%s\\geosite.dat", core_dir);
    int has_geo = (GetFileAttributesA(geoip_file) != INVALID_FILE_ATTRIBUTES) &&
                  (GetFileAttributesA(geosite_file) != INVALID_FILE_ATTRIBUTES);

    char quic_rule[512] = "";
    if (g_opt_block_quic) {
        snprintf(quic_rule, sizeof(quic_rule),
            "      {\n"
            "        \"type\": \"field\",\n"
            "        \"network\": \"udp\",\n"
            "        \"port\": \"443\",\n"
            "        \"outboundTag\": \"block\"\n"
            "      },\n");
    }

    char ru_rules[1536] = "";
    if (has_geo) {
        snprintf(ru_rules, sizeof(ru_rules),
            "      {\n"
            "        \"type\": \"field\",\n"
            "        \"domain\": [\"geosite:category-ru\", \"domain:ru\", \"domain:su\", \"domain:xn--p1ai\", \"domain:vk.com\", \"domain:vk.ru\", \"domain:userapi.com\", \"domain:vkuseraudio.net\", \"domain:vkuservideo.net\", \"domain:mycdn.me\"],\n"
            "        \"outboundTag\": \"direct\"\n"
            "      },\n"
            "      {\n"
            "        \"type\": \"field\",\n"
            "        \"ip\": [\"77.88.8.8\", \"77.88.8.1\", \"geoip:ru\"],\n"
            "        \"outboundTag\": \"direct\"\n"
            "      },\n");
    } else {
        snprintf(ru_rules, sizeof(ru_rules),
            "      {\n"
            "        \"type\": \"field\",\n"
            "        \"domain\": [\"domain:ru\", \"domain:su\", \"domain:xn--p1ai\", \"domain:vk.com\", \"domain:vk.ru\", \"domain:userapi.com\", \"domain:vkuseraudio.net\", \"domain:vkuservideo.net\", \"domain:yandex.ru\", \"domain:yandex.net\", \"domain:mail.ru\", \"domain:ozon.ru\", \"domain:wb.ru\", \"domain:gosuslugi.ru\"],\n"
            "        \"outboundTag\": \"direct\"\n"
            "      },\n"
            "      {\n"
            "        \"type\": \"field\",\n"
            "        \"ip\": [\"77.88.8.8\", \"77.88.8.1\"],\n"
            "        \"outboundTag\": \"direct\"\n"
            "      },\n");
    }

    char dns_and_routing[4096];
    snprintf(dns_and_routing, sizeof(dns_and_routing),
        "  \"routing\": {\n"
        "    \"domainStrategy\": \"IPIfNonMatch\",\n"
        "    \"rules\": [\n"
        "%s"
        "      {\n"
        "        \"type\": \"field\",\n"
        "        \"ip\": [\"fe80::/10\", \"ff00::/8\", \"224.0.0.0/4\", \"255.255.255.255/32\"],\n"
        "        \"outboundTag\": \"block\"\n"
        "      },\n"
        "      {\n"
        "        \"type\": \"field\",\n"
        "        \"ip\": [\"192.168.0.0/16\", \"127.0.0.0/8\", \"10.0.0.0/8\", \"172.16.0.0/12\"],\n"
        "        \"outboundTag\": \"direct\"\n"
        "      },\n"
        "%s"
        "      {\n"
        "        \"type\": \"field\",\n"
        "        \"inboundTag\": [\"tun-in\", \"socks-in\"],\n"
        "        \"outboundTag\": \"proxy\"\n"
        "      }\n"
        "    ]\n"
        "  }\n", quic_rule, ru_rules);

    char full_json[20480];
    snprintf(full_json, sizeof(full_json),
        "{\n"
        "  \"log\": {\n"
        "    \"loglevel\": \"info\"\n"
        "  },\n"
        "  \"inbounds\": [\n"
        "    {\n"
        "      \"tag\": \"tun-in\",\n"
        "      \"port\": 0,\n"
        "      \"protocol\": \"tun\",\n"
        "      \"settings\": {\n"
        "        \"name\": \"MyVPN_TUN\",\n"
        "        \"MTU\": 1500\n"
        "      },\n"
        "      \"sniffing\": {\n"
        "        \"enabled\": true,\n"
        "        \"destOverride\": [\"http\", \"tls\"],\n"
        "        \"routeOnly\": true\n"
        "      }\n"
        "    },\n"
        "    {\n"
        "      \"tag\": \"socks-in\",\n"
        "      \"port\": 10821,\n"
        "      \"listen\": \"127.0.0.1\",\n"
        "      \"protocol\": \"socks\",\n"
        "      \"settings\": {\n"
        "        \"udp\": true\n"
        "      },\n"
        "      \"sniffing\": {\n"
        "        \"enabled\": true,\n"
        "        \"destOverride\": [\"http\", \"tls\"],\n"
        "        \"routeOnly\": true\n"
        "      }\n"
        "    }\n"
        "  ],\n"
        "  \"outbounds\": [\n"
        "%s,\n"
        "    {\n"
        "      \"tag\": \"direct\",\n"
        "%s"
        "      \"protocol\": \"freedom\"\n"
        "    },\n"
        "    {\n"
        "      \"tag\": \"block\",\n"
        "      \"protocol\": \"blackhole\"\n"
        "    }\n"
        "  ],\n"
        "%s"
        "}\n",
        outbound_proxy, send_through_prop, dns_and_routing);

    FILE *fp = fopen(config_path, "wb");
    if (!fp) return 0;
    fwrite(full_json, 1, strlen(full_json), fp);
    fclose(fp);
    return 1;
}

static int wait_for_tun_adapter(int timeout_ms) {
    int elapsed = 0;
    while (elapsed < timeout_ms) {
        if (!top_is_running()) {
            return 0;
        }
        NET_LUID luid;
        if (ConvertInterfaceAliasToLuid(L"MyVPN_TUN", &luid) == NO_ERROR) {
            Sleep(350);
            return 1;
        }
        if (elapsed >= 2500 && top_is_running()) {
            return 1;
        }
        Sleep(250);
        elapsed += 250;
    }
    return top_is_running();
}

static void configure_tun_interface(const char *server_ip, const char *gateway_ip) {
    char cmd[512];

    if (g_opt_kill_zapret) {
        run_cmd_silent("taskkill /f /im winws.exe >nul 2>&1");
        run_cmd_silent("net stop zapret >nul 2>&1");
    }

    if (gateway_ip && gateway_ip[0]) {
        strncpy(g_physical_gw, gateway_ip, sizeof(g_physical_gw) - 1);
        add_ru_direct_routes(gateway_ip);
    }

    if (server_ip && server_ip[0] && gateway_ip && gateway_ip[0]) {
        snprintf(cmd, sizeof(cmd), "route delete %s >nul 2>&1", server_ip);
        run_cmd_silent(cmd);
        snprintf(cmd, sizeof(cmd), "route add %s mask 255.255.255.255 %s metric 1 >nul 2>&1", server_ip, gateway_ip);
        run_cmd_silent(cmd);
        strncpy(g_routed_server_ip, server_ip, sizeof(g_routed_server_ip) - 1);
    }

    run_cmd_silent("netsh interface ip set address name=\"MyVPN_TUN\" source=static addr=10.0.85.2 mask=255.255.255.0 gateway=none >nul 2>&1");
    run_cmd_silent("netsh interface ip set dns name=\"MyVPN_TUN\" static 77.88.8.8 >nul 2>&1");
    run_cmd_silent("netsh interface ip add dns name=\"MyVPN_TUN\" 1.1.1.1 index=2 >nul 2>&1");
    run_cmd_silent("netsh interface ipv4 set subinterface \"MyVPN_TUN\" mtu=1500 store=active >nul 2>&1");
    Sleep(450);

    run_cmd_silent("route delete 0.0.0.0 mask 128.0.0.0 10.0.85.1 >nul 2>&1");
    run_cmd_silent("route delete 128.0.0.0 mask 128.0.0.0 10.0.85.1 >nul 2>&1");
    run_cmd_silent("route add 0.0.0.0 mask 128.0.0.0 10.0.85.1 metric 2 >nul 2>&1");
    run_cmd_silent("route add 128.0.0.0 mask 128.0.0.0 10.0.85.1 metric 2 >nul 2>&1");
}

TOP_API void top_stop(void) {
    run_cmd_silent("route delete 0.0.0.0 mask 128.0.0.0 10.0.85.1 >nul 2>&1");
    run_cmd_silent("route delete 128.0.0.0 mask 128.0.0.0 10.0.85.1 >nul 2>&1");
    remove_ru_direct_routes();

    if (g_routed_server_ip[0] != '\0') {
        char cmd[256];
        snprintf(cmd, sizeof(cmd), "route delete %s >nul 2>&1", g_routed_server_ip);
        run_cmd_silent(cmd);
        g_routed_server_ip[0] = '\0';
    }

    if (pi.hProcess != NULL) {
        TerminateProcess(pi.hProcess, 0);
        WaitForSingleObject(pi.hProcess, 3000);
        CloseHandle(pi.hProcess);
        CloseHandle(pi.hThread);
        pi.hProcess = NULL;
    }
    if (hLogFile != NULL) {
        CloseHandle(hLogFile);
        hLogFile = NULL;
    }
}

TOP_API int top_is_running(void) {
    if (pi.hProcess == NULL) return 0;
    DWORD exit_code = 0;
    if (GetExitCodeProcess(pi.hProcess, &exit_code) && exit_code == STILL_ACTIVE) {
        return 1;
    }
    return 0;
}

TOP_API int top_start(const char *vless_uri) {
    if (top_is_running()) {
        top_stop();
    }

    VlessConfig vless = {0};
    if (!parse_profile_uri(vless_uri, &vless)) {
        return 0;
    }

    char base_dir[MAX_PATH];
    char core_dir[MAX_PATH + 64];
    char xray_exe[MAX_PATH + 128];
    char config_path[MAX_PATH + 128];
    char cmd_line[MAX_PATH * 4];

    get_base_dir(base_dir, sizeof(base_dir));

    snprintf(core_dir, sizeof(core_dir), "%s\\core", base_dir);
    snprintf(xray_exe, sizeof(xray_exe), "%s\\xray.exe", core_dir);

    if (GetFileAttributesA(xray_exe) == INVALID_FILE_ATTRIBUTES) {
        snprintf(core_dir, sizeof(core_dir), "%s\\core\\Xray-windows-64", base_dir);
        snprintf(xray_exe, sizeof(xray_exe), "%s\\xray.exe", core_dir);
    }
    if (GetFileAttributesA(xray_exe) == INVALID_FILE_ATTRIBUTES) {
        snprintf(core_dir, sizeof(core_dir), "%s", base_dir);
        snprintf(xray_exe, sizeof(xray_exe), "%s\\xray.exe", core_dir);
    }
    if (GetFileAttributesA(xray_exe) == INVALID_FILE_ATTRIBUTES) {
        return 0;
    }

    char gw_ip[64] = {0};
    char local_ip[64] = {0};
    get_default_gateway_and_ip(gw_ip, sizeof(gw_ip), local_ip, sizeof(local_ip));

    char server_ip[64] = {0};
    resolve_host_ipv4(vless.host, server_ip, sizeof(server_ip));

    snprintf(config_path, sizeof(config_path), "%s\\config.json", core_dir);
    snprintf(g_log_file_path, sizeof(g_log_file_path), "%s\\xray_output.log", core_dir);

    VlessConfig outbound = vless;
    if (server_ip[0]) {
        if (_stricmp(vless.type, "ws") == 0 && !outbound.host_header[0]) {
            snprintf(outbound.host_header, sizeof(outbound.host_header), "%s", vless.host);
        }
        snprintf(outbound.host, sizeof(outbound.host), "%s", server_ip);
    }
    if (!generate_config(config_path, core_dir, &outbound, local_ip)) {
        return 0;
    }

    SECURITY_ATTRIBUTES sa = { sizeof(SECURITY_ATTRIBUTES), NULL, TRUE };
    hLogFile = CreateFileA(g_log_file_path, GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE, &sa, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);

    STARTUPINFOA si;
    ZeroMemory(&si, sizeof(si));
    si.cb = sizeof(si);
    si.dwFlags = STARTF_USESTDHANDLES | STARTF_USESHOWWINDOW;
    si.hStdOutput = hLogFile;
    si.hStdError  = hLogFile;
    si.wShowWindow = SW_HIDE;

    ZeroMemory(&pi, sizeof(pi));
    snprintf(cmd_line, sizeof(cmd_line), "\"%s\" run -c \"%s\"", xray_exe, config_path);

    if (!CreateProcessA(xray_exe, cmd_line, NULL, NULL, TRUE, CREATE_NO_WINDOW, NULL, core_dir, &si, &pi)) {
        if (hLogFile) { CloseHandle(hLogFile); hLogFile = NULL; }
        return 0;
    }

    g_last_rx = 0;
    g_last_tx = 0;
    g_last_tick = GetTickCount();

    if (wait_for_tun_adapter(6000) && top_is_running()) {
        configure_tun_interface(server_ip, gw_ip);
        return 1;
    } else {
        top_stop();
        return 0;
    }
}