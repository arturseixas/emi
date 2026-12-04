cmake_minimum_required(VERSION 3.22)
project(emi_native C CXX)

set(THIRD_PARTY ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party)

# --- sqlite-vec como extensão carregável (BundledSQLiteDriver.addExtension) ---
add_library(sqlite_vec SHARED ${THIRD_PARTY}/sqlite-vec/sqlite-vec.c)
target_include_directories(sqlite_vec PRIVATE ${THIRD_PARTY}/sqlite ${THIRD_PARTY}/sqlite-vec)
target_compile_options(sqlite_vec PRIVATE -O2 -Wno-unused-function -Wno-unused-variable)
if (ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_definitions(sqlite_vec PRIVATE SQLITE_VEC_ENABLE_NEON)
endif()
target_link_libraries(sqlite_vec m)

# --- whisper.cpp (estático) + JNI ---
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(WHISPER_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
set(GGML_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_CCACHE OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
if (ANDROID_ABI STREQUAL "arm64-v8a")
    # Tensor G5 (Cortex-X4/A725/A520) suporta dotprod, fp16 e i8mm; armv8.2 cobre todos os Pixels arm64.
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
endif()
add_subdirectory(${THIRD_PARTY}/whisper.cpp ${CMAKE_BINARY_DIR}/whisper EXCLUDE_FROM_ALL)

add_library(emi_whisper SHARED whisper_jni.cpp)
target_link_libraries(emi_whisper PRIVATE whisper android log)
target_compile_options(emi_whisper PRIVATE -O2 -fvisibility=hidden)
target_link_options(emi_whisper PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
