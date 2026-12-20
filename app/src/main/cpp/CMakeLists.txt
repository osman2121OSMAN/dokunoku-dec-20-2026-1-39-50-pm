cmake_minimum_required(VERSION 3.22.1)

project("master_sandbox_native" LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(
    master_sandbox_native
    SHARED
    src/native_engine.cpp
    src/io_redirect.cpp
    src/net_block.cpp
    src/jni_bridge.cpp
)

target_include_directories(
    master_sandbox_native
    PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/include
)

target_compile_options(
    master_sandbox_native
    PRIVATE
    -Wall
    -Wextra
    -Wpedantic
    -O2
    -fvisibility=hidden
)

# Android 15/16 16 KB ELF segment page-size alignment compliance
target_link_options(
    master_sandbox_native
    PRIVATE
    -Wl,-z,max-page-size=16384
)

find_library(log-lib log)
find_library(android-lib android)

target_link_libraries(
    master_sandbox_native
    ${log-lib}
    ${android-lib}
)
