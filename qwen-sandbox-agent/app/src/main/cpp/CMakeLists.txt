cmake_minimum_required(VERSION 3.22.1)
project("qwenagent")

# PTY JNI library (lightweight, no llama.cpp dependency)
add_library(qwenagent_pty SHARED pty_jni.cpp)

find_library(LOG_LIB log)
target_link_libraries(qwenagent_pty PRIVATE ${LOG_LIB})

target_compile_options(qwenagent_pty PRIVATE -O2 -DNDEBUG)
