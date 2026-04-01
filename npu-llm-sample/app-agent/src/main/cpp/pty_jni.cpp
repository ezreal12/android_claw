#include <jni.h>
#include <string>
#include <vector>
#include <pty.h>
#include <unistd.h>
#include <fcntl.h>
#include <dirent.h>
#include <signal.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <cerrno>
#include <cstdlib>
#include <android/log.h>
#include <ctime>
#include <mutex>

#define TAG "PtyJni"

static char s_ptyLogPath[512] = {};
static std::mutex s_ptyLogMtx;

static void ptyFileLog(const char* lvl, const char* tag, const char* fmt, ...) {
    if (s_ptyLogPath[0] == '\0') return;
    std::lock_guard<std::mutex> lk(s_ptyLogMtx);
    FILE* f = std::fopen(s_ptyLogPath, "a");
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

#define LOGI(...) do { __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__); ptyFileLog("I", TAG, __VA_ARGS__); } while(0)
#define LOGE(...) do { __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__); ptyFileLog("E", TAG, __VA_ARGS__); } while(0)

static std::string jstringToStdString(JNIEnv* env, jstring jstr) {
    if (!jstr) return "";
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return "";
    std::string result(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return result;
}

extern "C" {

JNIEXPORT void JNICALL
Java_com_example_npuagent_sandbox_PtyNative_nativeSetLogPath(
        JNIEnv* env, jobject, jstring path) {
    const char* p = env->GetStringUTFChars(path, nullptr);
    if (p) {
        strncpy(s_ptyLogPath, p, sizeof(s_ptyLogPath) - 1);
        s_ptyLogPath[sizeof(s_ptyLogPath) - 1] = '\0';
        env->ReleaseStringUTFChars(path, p);
    }
}

JNIEXPORT jint JNICALL
Java_com_example_npuagent_sandbox_PtyNative_nativeCreateSubprocess(
        JNIEnv* env, jobject /* thiz */,
        jstring cmd, jobjectArray args, jstring workDir, jobjectArray envVars,
        jint rows, jint cols) {

    std::string cmdStr = jstringToStdString(env, cmd);
    std::string workDirStr = jstringToStdString(env, workDir);

    // Collect args from Java parameter
    std::vector<std::string> argStrings;
    if (args) {
        int argLen = env->GetArrayLength(args);
        for (int i = 0; i < argLen; i++) {
            auto jstr = (jstring) env->GetObjectArrayElement(args, i);
            argStrings.push_back(jstringToStdString(env, jstr));
            env->DeleteLocalRef(jstr);
        }
    }

    // Collect environment variables
    std::vector<std::string> envStrings;
    std::vector<char*> envPtrs;
    if (envVars) {
        int envLen = env->GetArrayLength(envVars);
        for (int i = 0; i < envLen; i++) {
            auto jstr = (jstring) env->GetObjectArrayElement(envVars, i);
            envStrings.push_back(jstringToStdString(env, jstr));
            env->DeleteLocalRef(jstr);
        }
        for (auto& s : envStrings) envPtrs.push_back(const_cast<char*>(s.c_str()));
        envPtrs.push_back(nullptr);
    }

    struct winsize ws;
    ws.ws_row = static_cast<unsigned short>(rows);
    ws.ws_col = static_cast<unsigned short>(cols);
    ws.ws_xpixel = 0;
    ws.ws_ypixel = 0;

    int ptm;
    pid_t pid = forkpty(&ptm, nullptr, nullptr, &ws);

    if (pid < 0) {
        LOGE("forkpty failed: %s", strerror(errno));
        return -1;
    }

    if (pid == 0) {
        // Child process

        // Unblock all signals (Termux pattern) - Android may have blocked some
        sigset_t signals_to_unblock;
        sigfillset(&signals_to_unblock);
        sigprocmask(SIG_UNBLOCK, &signals_to_unblock, nullptr);

        // Close all fds > 2 that leaked from Android Java process
        DIR* proc_fd_dir = opendir("/proc/self/fd");
        if (proc_fd_dir) {
            int dir_fd = dirfd(proc_fd_dir);
            struct dirent* entry;
            while ((entry = readdir(proc_fd_dir)) != nullptr) {
                int fd_num = atoi(entry->d_name);
                if (fd_num > 2 && fd_num != dir_fd) {
                    close(fd_num);
                }
            }
            closedir(proc_fd_dir);
        }

        if (!workDirStr.empty()) {
            chdir(workDirStr.c_str());
        }

        // Set environment
        if (!envPtrs.empty()) {
            for (auto& s : envStrings) {
                putenv(const_cast<char*>(s.c_str()));
            }
        }

        // Build argv: first element is cmd, then args from parameter
        std::vector<const char*> argv;
        argv.push_back(cmdStr.c_str());
        for (auto& s : argStrings) argv.push_back(s.c_str());
        argv.push_back(nullptr);

        execvp(cmdStr.c_str(), const_cast<char**>(argv.data()));

        // If exec fails
        LOGE("execvp failed for %s: %s", cmdStr.c_str(), strerror(errno));
        _exit(127);
    }

    // Parent process
    LOGI("Created subprocess pid=%d ptm_fd=%d cmd=%s", pid, ptm, cmdStr.c_str());
    return ptm;
}

JNIEXPORT void JNICALL
Java_com_example_npuagent_sandbox_PtyNative_nativeResizeWindow(
        JNIEnv* /* env */, jobject /* thiz */,
        jint fd, jint rows, jint cols) {
    struct winsize ws;
    ws.ws_row = static_cast<unsigned short>(rows);
    ws.ws_col = static_cast<unsigned short>(cols);
    ws.ws_xpixel = 0;
    ws.ws_ypixel = 0;
    ioctl(fd, TIOCSWINSZ, &ws);
}

JNIEXPORT void JNICALL
Java_com_example_npuagent_sandbox_PtyNative_nativeClose(
        JNIEnv* /* env */, jobject /* thiz */, jint fd) {
    close(fd);
    LOGI("Closed PTY fd=%d", fd);
}

JNIEXPORT jint JNICALL
Java_com_example_npuagent_sandbox_PtyNative_nativeWaitFor(
        JNIEnv* /* env */, jobject /* thiz */, jint pid) {
    int status = 0;
    waitpid(pid, &status, 0);
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    return -1;
}

} // extern "C"
