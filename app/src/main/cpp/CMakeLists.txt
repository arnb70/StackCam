cmake_minimum_required(VERSION 3.22.1)

project("stacking_engine" LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(
    stacking_engine
    SHARED
    stacking_engine.cpp
    linear_dng_writer.cpp
)

if(DEFINED OPENCV_PREFAB_INCLUDE AND DEFINED OPENCV_PREFAB_LIB)
    # Direct AAR prefab extraction path (used on native ARM64 builds without x86_64 NDK).
    message(STATUS "Using OpenCV from extracted prefab: ${OPENCV_PREFAB_LIB}")
    add_library(opencv_java4 SHARED IMPORTED)
    set_target_properties(opencv_java4 PROPERTIES
        IMPORTED_LOCATION "${OPENCV_PREFAB_LIB}"
        INTERFACE_INCLUDE_DIRECTORIES "${OPENCV_PREFAB_INCLUDE}"
    )
    set(OPENCV_LINK_TARGET opencv_java4)
    target_include_directories(stacking_engine PRIVATE "${OPENCV_PREFAB_INCLUDE}")
else()
    # Standard AGP Prefab integration (Android Studio / desktop NDK builds).
    find_package(OpenCV REQUIRED CONFIG)
    set(OPENCV_LINK_TARGET OpenCV::opencv_java4)
endif()

find_library(log-lib log)
find_library(android-lib android)

if(log-lib)
    set(LOG_LINK_TARGET ${log-lib})
else()
    set(LOG_LINK_TARGET log)
endif()

if(android-lib)
    set(ANDROID_LINK_TARGET ${android-lib})
else()
    set(ANDROID_LINK_TARGET android)
endif()

target_link_libraries(
    stacking_engine
    ${OPENCV_LINK_TARGET}
    ${LOG_LINK_TARGET}
    ${ANDROID_LINK_TARGET}
)
