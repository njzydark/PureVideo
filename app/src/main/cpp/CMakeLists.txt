cmake_minimum_required(VERSION 3.22)
project(pure C CXX)

add_library(pure SHARED titles.c)
target_include_directories(pure PRIVATE include)
target_link_libraries(pure PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/libbluray.a ${CMAKE_CURRENT_SOURCE_DIR}/libudfread.a dl m)
target_link_options(pure PRIVATE "-Wl,-z,max-page-size=16384")

if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/ass_prebuilt/lib/libass.a")
    add_library(pureass SHARED pure_ass_jni.c)
    target_include_directories(pureass PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/ass_prebuilt/include")
    set_target_properties(pureass PROPERTIES LINKER_LANGUAGE CXX)
    target_link_libraries(
        pureass
        PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}/ass_prebuilt/lib/libass.a"
        "${CMAKE_CURRENT_SOURCE_DIR}/ass_prebuilt/lib/libharfbuzz.a"
        "${CMAKE_CURRENT_SOURCE_DIR}/ass_prebuilt/lib/libfribidi.a"
        "${CMAKE_CURRENT_SOURCE_DIR}/ass_prebuilt/lib/libfreetype.a"
        jnigraphics
        z
        m
        log
    )
    target_link_options(pureass PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--gc-sections")
endif()

if(NOT DEFINED PUREVIDEO_QUICKJS_DIR OR NOT EXISTS "${PUREVIDEO_QUICKJS_DIR}/quickjs-amalgam.c")
    message(FATAL_ERROR "QuickJS-ng amalgamation source not found at PUREVIDEO_QUICKJS_DIR='${PUREVIDEO_QUICKJS_DIR}'. Run :app:prepareQuickJsSource via Gradle.")
endif()

add_library(
    purejs
    SHARED
    pure_js_jni.c
    "${PUREVIDEO_QUICKJS_DIR}/quickjs-amalgam.c"
)
target_include_directories(purejs PRIVATE "${PUREVIDEO_QUICKJS_DIR}")
target_compile_definitions(purejs PRIVATE QUICKJS_NG_BUILD _GNU_SOURCE)
target_compile_options(
    purejs
    PRIVATE
    -std=c11
    -Os
    -g0
    -ffunction-sections
    -fdata-sections
    -fvisibility=hidden
    -Wno-unused-parameter
    -Wno-sign-compare
    -Wno-missing-field-initializers
)
target_link_libraries(purejs PRIVATE m log)
target_link_options(purejs PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--gc-sections" "-Wl,-s")
