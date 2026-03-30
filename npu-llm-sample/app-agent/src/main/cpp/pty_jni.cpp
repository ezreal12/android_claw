#include <jni.h>
#include <string>
#include <vector>
#include <pty.h>
#include <unistd.h>
#include <fcntl.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <cerrno>
#include <cstdlib>
#include <android/log.h>

#define TAG "PtyJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static std::string jstringToStdString(JNIEnv* env, jstring jstr) {
    if (!jstr) return "";
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return "";
    std::string result(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return result;
}

extern "C" {

JNIEXPORT jint JNICALL
Java_com_example_npuagent_sandbox_PtyNative_nativeCreateSubprocess(
        JNIEnv* env, jobject /* thiz */,
        jstring cmd, jstring workDir, jobjectArray envVars,
        jint rows, jint cols) {

    std::string cmdStr = jstringToStdString(env, cmd);
    std::string workDirStr = jstringToStdString(env, workDir);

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
        if (!workDirStr.empty()) {
            chdir(workDirStr.c_str());
        }

        // Set environment
        if (!envPtrs.empty()) {
            for (auto& s : envStrings) {
                putenv(const_cast<char*>(s.c_str()));
            }
        }

        // Execute shell
        const char* args[] = {cmdStr.c_str(), "-l", nullptr};
        execvp(cmdStr.c_str(), const_cast<char**>(args));

        // If exec fails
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
