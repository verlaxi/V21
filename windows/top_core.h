#ifndef TOP_CORE_H
#define TOP_CORE_H

#include <stdint.h>
#include <stddef.h>

#ifdef BUILD_DLL
#define TOP_API __declspec(dllexport)
#else
#define TOP_API __declspec(dllimport)
#endif

typedef struct {
    char     vless_uri[1024];
    char     server_name[128];
    char     host[128];
    int      port;
    char     proto_type[32];
    uint64_t used_bytes;
    uint64_t total_bytes;
    uint64_t expire_unix;
    uint64_t down_speed;
    uint64_t up_speed;
} TopSubInfo;

TOP_API int  top_start(const char *vless_uri);
TOP_API void top_stop(void);
TOP_API int  top_is_running(void);
TOP_API int  top_ping(const char *host, int port, int timeout_ms);
TOP_API int  top_fetch_sub(const char *sub_url, TopSubInfo *out_info);
TOP_API int  top_fetch_sub_multi(const char *sub_url, char out_uris[9][1024], int max_nodes, TopSubInfo *out_first);
TOP_API void top_get_traffic_stats(uint64_t *total_bytes, uint64_t *down_bps, uint64_t *up_bps);

TOP_API void top_set_edge_mux(int enabled);
TOP_API void top_set_options(int kill_zapret, int block_quic);
TOP_API void top_get_options(int *kill_zapret, int *block_quic);

TOP_API int  top_read_logs(char *out_buf, size_t max_len);
TOP_API void top_clear_logs(void);

#endif