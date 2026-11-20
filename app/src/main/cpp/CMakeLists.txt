cmake_minimum_required(VERSION 3.31.5)
project(klippernoti_ai LANGUAGES C CXX)

add_library(klippernoti_ai SHARED qq_llama.cpp)
target_compile_features(klippernoti_ai PRIVATE cxx_std_17)
set_target_properties(klippernoti_ai PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN YES)

# Keep the APK installable on the ABIs supported by the Java/Kotlin app.
if(NOT ANDROID_ABI STREQUAL "arm64-v8a")
    return()
endif()

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod" CACHE STRING "" FORCE)

include(FetchContent)
FetchContent_Declare(llama_cpp
    URL https://codeload.github.com/ggml-org/llama.cpp/tar.gz/52975342ff6b85127ff31930d39e36725fd08809
    URL_HASH SHA256=f95bbd6dd124e0a8b9730498939fd427a9b2d7bd6766c01bb4a055e1e15970c8)
FetchContent_MakeAvailable(llama_cpp)

target_compile_definitions(klippernoti_ai PRIVATE KLIPPERNOTI_LLAMA)
target_link_libraries(klippernoti_ai PRIVATE llama)
