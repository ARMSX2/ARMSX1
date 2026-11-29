# ArmSX1 libretro core (PSX Lab engine): the C++ engine plus the native pieces shared with the Android app.
cmake_minimum_required(VERSION 3.16)
project(armsx1_libretro C CXX)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE Release)
endif()

set(APP_CPP ${CMAKE_CURRENT_SOURCE_DIR}/../app/src/main/cpp)

set(CHDR_WANT_TESTS OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
add_subdirectory(${APP_CPP}/vendor/libchdr libchdr EXCLUDE_FROM_ALL)

# The engine as a static library: linked into the libretro core here and into the iOS app (psxlab/ios).
add_library(psxlab_engine STATIC
  src/engine/bus.cpp
  src/engine/cdrom.cpp
  src/engine/disc.cpp
  src/engine/dma.cpp
  src/engine/gpu.cpp
  src/engine/machine.cpp
  src/engine/mdec.cpp
  src/engine/serial.cpp
  ${APP_CPP}/cpu_arm64.cpp)
target_include_directories(psxlab_engine PUBLIC src ${APP_CPP})
target_link_libraries(psxlab_engine PUBLIC chdr-static)

add_library(armsx1_libretro SHARED src/libretro.cpp)
target_include_directories(armsx1_libretro PRIVATE include)
target_link_libraries(armsx1_libretro PRIVATE psxlab_engine)
set_target_properties(armsx1_libretro PROPERTIES PREFIX "" CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN ON)
if(MINGW)
  target_link_options(armsx1_libretro PRIVATE -static -static-libgcc -static-libstdc++)
endif()
if(ANDROID)
  target_link_libraries(armsx1_libretro PRIVATE log)
endif()
