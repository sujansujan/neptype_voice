# Resolves SPIRV-Headers::SPIRV-Headers directly from Android NDK's bundled shaderc spirv-headers.
if(NOT TARGET SPIRV-Headers::SPIRV-Headers)
    set(_ndk_spirv_inc "${ANDROID_NDK}/sources/third_party/shaderc/third_party/spirv-tools/external/spirv-headers/include")
    if(EXISTS "${_ndk_spirv_inc}/spirv/unified1/spirv.hpp")
        add_library(SPIRV-Headers::SPIRV-Headers INTERFACE IMPORTED)
        set_target_properties(SPIRV-Headers::SPIRV-Headers PROPERTIES
            INTERFACE_INCLUDE_DIRECTORIES "${_ndk_spirv_inc}"
        )
        set(SPIRV-Headers_FOUND TRUE)
    elseif(DEFINED GGML_VULKAN_SPIRV_INCLUDE_DIR AND EXISTS "${GGML_VULKAN_SPIRV_INCLUDE_DIR}")
        add_library(SPIRV-Headers::SPIRV-Headers INTERFACE IMPORTED)
        set_target_properties(SPIRV-Headers::SPIRV-Headers PROPERTIES
            INTERFACE_INCLUDE_DIRECTORIES "${GGML_VULKAN_SPIRV_INCLUDE_DIR}"
        )
        set(SPIRV-Headers_FOUND TRUE)
    else()
        set(SPIRV-Headers_FOUND FALSE)
    endif()
endif()
