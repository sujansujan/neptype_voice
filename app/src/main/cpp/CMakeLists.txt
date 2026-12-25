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

# -----------------------------------------------------------------------------
# Optional Android Vulkan GPU Backend (auto-enabled when glslc + Vulkan-Hpp +
# host C++ compiler for vulkan-shaders-gen are available)
# -----------------------------------------------------------------------------
option(NEPTYPE_ENABLE_VULKAN "Enable Vulkan GPU offload on Android when build tools exist" ON)
set(NEPTYPE_VULKAN_HPP_DIR "" CACHE PATH "Directory containing vulkan/vulkan.hpp")
set(NEPTYPE_HOST_CC "" CACHE FILEPATH "Host C compiler for vulkan-shaders-gen")
set(NEPTYPE_HOST_CXX "" CACHE FILEPATH "Host C++ compiler for vulkan-shaders-gen")

set(NEPTYPE_VULKAN_ACTIVE OFF)

if(NEPTYPE_ENABLE_VULKAN AND ANDROID)
    # 1. Locate glslc inside Android NDK shader-tools
    if(CMAKE_HOST_SYSTEM_NAME STREQUAL "Windows")
        set(_ndk_host_tag "windows-x86_64")
        set(_exe_ext ".exe")
    elseif(CMAKE_HOST_SYSTEM_NAME STREQUAL "Darwin")
        set(_ndk_host_tag "darwin-x86_64")
        set(_exe_ext "")
    else()
        set(_ndk_host_tag "linux-x86_64")
        set(_exe_ext "")
    endif()

    set(_ndk_glslc "${ANDROID_NDK}/shader-tools/${_ndk_host_tag}/glslc${_exe_ext}")
    if(NOT EXISTS "${_ndk_glslc}")
        find_program(_ndk_glslc NAMES glslc NO_CMAKE_FIND_ROOT_PATH)
    endif()

    # 2. Locate vulkan/vulkan.hpp (matching NDK VK_HEADER_VERSION)
    set(_vhpp_dir "${NEPTYPE_VULKAN_HPP_DIR}")
    if(NOT _vhpp_dir AND DEFINED ENV{VULKAN_SDK} AND EXISTS "$ENV{VULKAN_SDK}/Include/vulkan/vulkan.hpp")
        set(_vhpp_dir "$ENV{VULKAN_SDK}/Include")
    elseif(NOT _vhpp_dir AND DEFINED ENV{VULKAN_SDK} AND EXISTS "$ENV{VULKAN_SDK}/include/vulkan/vulkan.hpp")
        set(_vhpp_dir "$ENV{VULKAN_SDK}/include")
    elseif(NOT _vhpp_dir AND EXISTS "${CMAKE_CURRENT_LIST_DIR}/vulkan-hpp/vulkan/vulkan.hpp")
        set(_vhpp_dir "${CMAKE_CURRENT_LIST_DIR}/vulkan-hpp")
    endif()

    # 3. Locate host C/C++ compiler for ggml's vulkan-shaders-gen ExternalProject
    set(NEPTYPE_RESOLVED_HOST_CC "${NEPTYPE_HOST_CC}")
    set(NEPTYPE_RESOLVED_HOST_CXX "${NEPTYPE_HOST_CXX}")
    if(NOT NEPTYPE_RESOLVED_HOST_CC)
        find_program(NEPTYPE_RESOLVED_HOST_CC NAMES gcc clang cl NO_CMAKE_FIND_ROOT_PATH)
    endif()
    if(NOT NEPTYPE_RESOLVED_HOST_CXX)
        find_program(NEPTYPE_RESOLVED_HOST_CXX NAMES g++ clang++ cl NO_CMAKE_FIND_ROOT_PATH)
    endif()

    # 4. Locate NDK sysroot Vulkan headers + libvulkan.so + spirv-headers
    set(_ndk_sysroot_inc "${CMAKE_SYSROOT}/usr/include")
    set(_ndk_spirv_inc "${ANDROID_NDK}/sources/third_party/shaderc/third_party/spirv-tools/external/spirv-headers/include")
    find_library(_ndk_vulkan_lib NAMES vulkan)

    if(EXISTS "${_ndk_glslc}" AND EXISTS "${_vhpp_dir}/vulkan/vulkan.hpp" AND EXISTS "${_ndk_spirv_inc}/spirv/unified1/spirv.hpp" AND _ndk_vulkan_lib AND NEPTYPE_RESOLVED_HOST_CC AND NEPTYPE_RESOLVED_HOST_CXX)
        message(STATUS "NepType Vulkan GPU backend ENABLED:")
        message(STATUS "  glslc:       ${_ndk_glslc}")
        message(STATUS "  vulkan.hpp:  ${_vhpp_dir}")
        message(STATUS "  spirv-hdrs:  ${_ndk_spirv_inc}")
        message(STATUS "  libvulkan:   ${_ndk_vulkan_lib}")
        message(STATUS "  host CXX:    ${NEPTYPE_RESOLVED_HOST_CXX}")

        set(Vulkan_INCLUDE_DIR "${_ndk_sysroot_inc}" CACHE PATH "" FORCE)
        set(Vulkan_LIBRARY "${_ndk_vulkan_lib}" CACHE FILEPATH "" FORCE)
        set(Vulkan_GLSLC_EXECUTABLE "${_ndk_glslc}" CACHE FILEPATH "" FORCE)
        set(SPIRV-Headers_DIR "${CMAKE_CURRENT_LIST_DIR}/cmake" CACHE PATH "" FORCE)
        list(PREPEND CMAKE_PREFIX_PATH "${CMAKE_CURRENT_LIST_DIR}/cmake")
        list(APPEND CMAKE_FIND_ROOT_PATH "${CMAKE_CURRENT_LIST_DIR}/cmake")

        configure_file(
            "${CMAKE_CURRENT_LIST_DIR}/cmake/host-toolchain.cmake.in"
            "${CMAKE_CURRENT_BINARY_DIR}/neptype-host-toolchain.cmake"
            @ONLY
        )
        set(GGML_VULKAN_SHADERS_GEN_TOOLCHAIN "${CMAKE_CURRENT_BINARY_DIR}/neptype-host-toolchain.cmake" CACHE FILEPATH "" FORCE)
        set(GGML_VULKAN_SPIRV_INCLUDE_DIR "${_ndk_spirv_inc}" CACHE PATH "" FORCE)

        # Make <vulkan/vulkan.hpp> visible to ggml-vulkan while keeping NDK's <vulkan/vulkan_core.h>
        include_directories(SYSTEM "${_vhpp_dir}")
        set(NEPTYPE_VULKAN_ACTIVE ON)
    else()
        message(WARNING "NepType Vulkan GPU backend DISABLED (missing host compiler, glslc, or vulkan.hpp); building CPU-only.")
    endif()
endif()

# Configure transcribe.cpp + ggml for static Android ARM64 embedding:
# - armv8.2-a+dotprod+fp16 keeps llamafile tinyBLAS_Q0_ARM active for Q8_0 (avoids #194 i8mm fallback)
# - GGML_CPU_KLEIDIAI enables ARM's runtime-dispatched i8mm/SME/dotprod KleidiAI microkernels (SIGILL-safe!)
# - TRANSCRIBE_VULKAN enables Vulkan 1.2/1.3 mobile GPU acceleration when tools are present
set(TRANSCRIBE_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_TOOLS    OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_SHARED   OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_INSTALL        OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_USE_OPENMP     OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_METAL          OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_VULKAN         ${NEPTYPE_VULKAN_ACTIVE} CACHE BOOL "" FORCE)
set(TRANSCRIBE_CUDA           OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_HIP            OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE               OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP               OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ARM_ARCH         "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
set(GGML_CPU_REPACK           ON  CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI         ON  CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE            ON  CACHE BOOL "" FORCE)

# Keep ExternalProject (vulkan-shaders-gen) path short on Windows to avoid MAX_PATH
if(CMAKE_HOST_SYSTEM_NAME STREQUAL "Windows")
    include(ExternalProject)
    set_property(DIRECTORY PROPERTY EP_PREFIX "${CMAKE_CURRENT_BINARY_DIR}/ep")
endif()

add_subdirectory("${TRANSCRIBE_CPP_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/transcribe_cpp_build")

# transcribe.cpp/src/CMakeLists.txt references ${CMAKE_SOURCE_DIR}/include; ensure the real include dir is visible.
target_include_directories(transcribe PUBLIC "${TRANSCRIBE_CPP_DIR}/include")

add_library(neptype_jni SHARED
    neptype_jni.cpp
    cadence_punct.cpp
    gguf_quantize_q4.cpp
)

if(NEPTYPE_VULKAN_ACTIVE)
    target_compile_definitions(neptype_jni PRIVATE NEPTYPE_HAS_VULKAN=1)
endif()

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
