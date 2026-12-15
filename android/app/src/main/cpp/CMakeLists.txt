cmake_minimum_required(VERSION 3.22)
project(navi LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_SYSTEM_ARCH "ARM")
    set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
    set(GGML_OPENMP ON CACHE BOOL "" FORCE)
endif()

# llama.cpp fijado a una versión concreta (con soporte para Qwen 3.5).
# Para compilar sin internet: -DLLAMA_SRC_DIR=/ruta/a/llama.cpp
set(LLAMA_COMMIT 08c00f2becc85024ef5cb4d705e402bf9a65b0a0)
if(DEFINED LLAMA_SRC_DIR)
    add_subdirectory(${LLAMA_SRC_DIR} build-llama)
else()
    include(FetchContent)
    FetchContent_Declare(llama
        URL https://github.com/ggml-org/llama.cpp/archive/${LLAMA_COMMIT}.tar.gz)
    FetchContent_MakeAvailable(llama)
endif()

add_library(navi SHARED navi.cpp)
target_link_libraries(navi llama ggml android log)
