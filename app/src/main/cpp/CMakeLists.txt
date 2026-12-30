cmake_minimum_required(VERSION 3.22)
project(palmosandroid LANGUAGES C CXX)
set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_EXTENSIONS ON)
get_filename_component(UPSTREAM "${CMAKE_CURRENT_SOURCE_DIR}/../../../../upstream" ABSOLUTE)
if(NOT EXISTS "${UPSTREAM}/src/uarm/Makefile")
  message(FATAL_ERROR "Run tools/fetch-upstream.sh before building")
endif()
include(upstream-sources.cmake)
add_library(palmcore SHARED bridge.cpp netlib.cpp card_import.cpp
  ${UPSTREAM}/src/vfs/fatfs/ff.c ${UPSTREAM}/src/vfs/fatfs/ffunicode.c
  ${UPSTREAM}/src/vfs/fatfs/ffsystem.c ${UPSTREAM}/src/vfs/fatfs/fattime.c
  ${UPSTREAM_SOURCES})
target_include_directories(palmcore PRIVATE ${UPSTREAM}/src/vfs ${UPSTREAM}/src/common ${UPSTREAM}/src/common/zip ${UPSTREAM}/src/uarm ${UPSTREAM}/src/uarm/uarm)
if(NOT ANDROID)
  target_compile_definitions(palmcore PRIVATE _FILE_OFFSET_BITS=64)
endif() # KitKat lacks 64-bit stdio symbols; guest files are limited to 64 MB
target_link_options(palmcore PRIVATE "-Wl,--wrap=_Z14patch68kHandlet")
# 64-bit Android devices can use 16 KiB memory pages. Keep 32-bit legacy
# linker settings untouched.
if(ANDROID AND (ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64"))
  target_link_options(palmcore PRIVATE "-Wl,-z,max-page-size=16384")
endif()
target_compile_options(palmcore PRIVATE -O2 -Wno-multichar -Wno-unused-parameter)
if(NOT ANDROID)
  find_package(JNI REQUIRED COMPONENTS JVM)
  target_include_directories(palmcore PRIVATE ${JNI_INCLUDE_DIRS})
endif()
