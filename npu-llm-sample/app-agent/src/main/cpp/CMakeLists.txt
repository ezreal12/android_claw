cmake_minimum_required(VERSION 3.22.1)
project("npuagent")

# PTY JNI library (lightweight, no llama.cpp dependency)
add_library(npuagent_pty SHARED pty_jni.cpp)

find_library(LOG_LIB log)
target_link_libraries(npuagent_pty PRIVATE ${LOG_LIB})

target_compile_options(npuagent_pty PRIVATE -O2 -DNDEBUG)
