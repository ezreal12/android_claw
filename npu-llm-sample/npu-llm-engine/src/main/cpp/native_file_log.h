#pragma once
/**
 * Shared native file logger for npu-llm-engine C++ code.
 * Writes to the same log file as AppLogger.kt (npu-agent.log).
 * Uses C++17 inline variables to avoid ODR violations across TUs.
 */

#include <cstdio>
#include <cstdarg>
#include <cstring>
#include <ctime>
#include <mutex>

namespace npu_log {

inline char g_path[512] = {};
inline std::mutex g_mtx;

inline void setPath(const char* p) {
    std::lock_guard<std::mutex> lk(g_mtx);
    std::strncpy(g_path, p, sizeof(g_path) - 1);
    g_path[sizeof(g_path) - 1] = '\0';
}

inline void fileLog(const char* lvl, const char* tag, const char* fmt, ...) {
    if (g_path[0] == '\0') return;
    std::lock_guard<std::mutex> lk(g_mtx);
    FILE* f = std::fopen(g_path, "a");
    if (!f) return;

    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    struct tm tm;
    localtime_r(&ts.tv_sec, &tm);
    std::fprintf(f, "%04d-%02d-%02d %02d:%02d:%02d.%03ld %s/%s: ",
                 tm.tm_year + 1900, tm.tm_mon + 1, tm.tm_mday,
                 tm.tm_hour, tm.tm_min, tm.tm_sec,
                 ts.tv_nsec / 1000000, lvl, tag);

    va_list a;
    va_start(a, fmt);
    std::vfprintf(f, fmt, a);
    va_end(a);

    std::fprintf(f, "\n");
    std::fclose(f);
}

}  // namespace npu_log
