cmake_minimum_required(VERSION 3.22)
project(psxdisc LANGUAGES C CXX)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(CHDR_WANT_TESTS OFF CACHE BOOL "" FORCE)
add_subdirectory(vendor/libchdr)
add_library(psxdisc SHARED chd_jni.c)
target_link_libraries(psxdisc PRIVATE chdr-static)
target_compile_options(psxdisc PRIVATE -Wall -Wextra -Werror)

# Independently replaceable LGPL DSP module; full corresponding sources are vendored.
file(GLOB TEMPO_SOURCES CONFIGURE_DEPENDS vendor/soundtouch/source/SoundTouch/*.cpp)
add_library(psxtempo SHARED tempo_jni.cpp ${TEMPO_SOURCES})
target_include_directories(psxtempo PRIVATE vendor/soundtouch/include)
target_compile_features(psxtempo PRIVATE cxx_std_17)
target_compile_definitions(psxtempo PRIVATE SOUNDTOUCH_FLOAT_SAMPLES)
if(ANDROID_ABI STREQUAL "arm64-v8a")
  target_compile_definitions(psxtempo PRIVATE SOUNDTOUCH_USE_NEON)
endif()
target_compile_options(psxtempo PRIVATE -O3 -ffast-math)

add_library(psxgpu SHARED raster_jni.cpp texture_hash.cpp hardware_gpu.cpp vulkan_output.cpp vulkan_gpu.cpp vulkan_gpu_jni.cpp shader_chain.cpp shader_jni.cpp frame_generation_jni.cpp stereo_jni.cpp vk_dispatch.cpp)
# No libvulkan here: every Vulkan call goes through vk_dispatch.h's pointers, filled from a library
# opened at run time, so a replacement GPU driver (an adrenotools pack) can stand in for the system's.
target_link_libraries(psxgpu PRIVATE EGL GLESv3 android log dl)
target_compile_options(psxgpu PRIVATE -include "${CMAKE_CURRENT_SOURCE_DIR}/vk_dispatch.h")
set(PSXLAB_ADRENOTOOLS "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../third_party/libadrenotools")
if(EXISTS "${PSXLAB_ADRENOTOOLS}/CMakeLists.txt" AND ANDROID_ABI STREQUAL "arm64-v8a")
    # BSD-2-Clause. Also builds the hook libraries it loads by path from the app's library folder.
    add_subdirectory("${PSXLAB_ADRENOTOOLS}" adrenotools)
    target_link_libraries(psxgpu PRIVATE adrenotools)
    target_compile_definitions(psxgpu PRIVATE PSXLAB_HAVE_ADRENOTOOLS)
endif()
target_compile_features(psxgpu PRIVATE cxx_std_17)
target_compile_options(psxgpu PRIVATE -O3 -fwrapv -Wall -Wextra)

# Lossless Scaling frame generation, ported from ARMSX2 (from Eden, from lsfg-vk). GPL-3.0-or-later;
# see lsfg/README.md. The shim/ headers stand in for the PCSX2 ones the port includes.
file(GLOB PSXLAB_LSFG_SOURCES CONFIGURE_DEPENDS lsfg/*.cpp)
add_library(psxlsfg STATIC ${PSXLAB_LSFG_SOURCES})
target_include_directories(psxlsfg PUBLIC lsfg lsfg/shim)
target_compile_features(psxlsfg PUBLIC cxx_std_20)
target_compile_options(psxlsfg PRIVATE -O2 -include "${CMAKE_CURRENT_SOURCE_DIR}/vk_dispatch.h")
target_link_libraries(psxlsfg PUBLIC log)

add_library(psxcore SHARED gte_jni.cpp spu_jni.cpp cpu_jni.cpp cpu_arm64.cpp mdec_jni.cpp)
target_compile_features(psxcore PRIVATE cxx_std_17)
target_compile_options(psxcore PRIVATE -O3 -fwrapv -Wall -Wextra)

# Optional MPL-2.0 postprocessing runtime. Standalone builds without it retain plain rendering.
target_compile_definitions(psxgpu PRIVATE ARMSX_ENABLE_VULKAN)
set(PSXLAB_LIBRA_INCLUDE "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../third_party/librashader/include")
if(EXISTS "${PSXLAB_LIBRA_INCLUDE}/librashader_min.h")
    target_include_directories(psxgpu PRIVATE "${PSXLAB_LIBRA_INCLUDE}")
    target_compile_definitions(psxgpu PRIVATE ARMSX_ENABLE_SHADERS)
endif()

# RetroAchievements for the ArmSX1 host. The vendored MIT rcheevos lives in the ArmSX1 checkout;
# standalone PSX Lab builds without it simply omit the module.
set(PSXLAB_RCHEEVOS "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../third_party/rcheevos")
if(EXISTS "${PSXLAB_RCHEEVOS}/include/rc_client.h")
    file(GLOB PSXLAB_RC_SOURCES CONFIGURE_DEPENDS "${PSXLAB_RCHEEVOS}/src/rcheevos/*.c" "${PSXLAB_RCHEEVOS}/src/rapi/*.c")
    add_library(psxlab_rcheevos STATIC ${PSXLAB_RC_SOURCES}
        "${PSXLAB_RCHEEVOS}/src/rc_client.c" "${PSXLAB_RCHEEVOS}/src/rc_compat.c"
        "${PSXLAB_RCHEEVOS}/src/rc_util.c" "${PSXLAB_RCHEEVOS}/src/rc_version.c"
        "${PSXLAB_RCHEEVOS}/src/rhash/cdreader.c" "${PSXLAB_RCHEEVOS}/src/rhash/hash.c"
        "${PSXLAB_RCHEEVOS}/src/rhash/hash_disc.c" "${PSXLAB_RCHEEVOS}/src/rhash/md5.c")
    target_include_directories(psxlab_rcheevos PUBLIC "${PSXLAB_RCHEEVOS}/include" PRIVATE "${PSXLAB_RCHEEVOS}/src")
    target_compile_definitions(psxlab_rcheevos PUBLIC RC_NO_THREADS=1 RC_HASH_NO_ENCRYPTED RC_HASH_NO_ROM RC_HASH_NO_ZIP)
    target_compile_options(psxlab_rcheevos PRIVATE -O2 -fno-fast-math)
    add_library(psxachievements SHARED achievements_jni.cpp)
    target_compile_features(psxachievements PRIVATE cxx_std_17)
    target_compile_options(psxachievements PRIVATE -O2 -Wall -Wextra)
    target_link_libraries(psxachievements PRIVATE psxlab_rcheevos log)
    target_link_options(psxachievements PRIVATE -Wl,--no-undefined)
endif()
