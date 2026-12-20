cmake_minimum_required(VERSION 3.22.1)
project(neptype_jni LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

get_filename_component(TRANSCRIBE_CPP_DIR
    "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/transcribe.cpp"
    ABSOLUTE
)

if(NOT EXISTS "${TRANSCRIBE_CPP_DIR}/CMakeLists.txt")
    message(FATAL_ERROR "transcribe.cpp not found at: ${TRANSCRIBE_CPP_DIR}")
endif()

# Configure transcribe.cpp + ggml for static Android ARM64 embedding with hardware dotprod + fp16 SIMD
set(TRANSCRIBE_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_TOOLS    OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_SHARED   OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_INSTALL        OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_USE_OPENMP     OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_METAL          OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_VULKAN         OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_CUDA           OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_HIP            OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE               OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP               OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ARM_ARCH         "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
set(GGML_CPU_REPACK           ON  CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE            ON  CACHE BOOL "" FORCE)

add_subdirectory("${TRANSCRIBE_CPP_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/transcribe_cpp_build")

# transcribe.cpp/src/CMakeLists.txt references ${CMAKE_SOURCE_DIR}/include; ensure the real include dir is visible.
target_include_directories(transcribe PUBLIC "${TRANSCRIBE_CPP_DIR}/include")

add_library(neptype_jni SHARED
    neptype_jni.cpp
    cadence_punct.cpp
)

target_include_directories(neptype_jni PRIVATE
    "${TRANSCRIBE_CPP_DIR}/include"
    "${TRANSCRIBE_CPP_DIR}/ggml/include"
)

target_link_libraries(neptype_jni PRIVATE
    transcribe
    ggml
    log
)

# Android 15+/17 16 KB page-size compatibility
target_link_options(neptype_jni PRIVATE
    "-Wl,-z,max-page-size=16384"
)
