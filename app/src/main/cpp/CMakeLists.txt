cmake_minimum_required(VERSION 3.22.1)

project(astrl LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(PREBUILT ${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/${ANDROID_ABI})

# llama.cpp b12921, built as static archives for ${ANDROID_ABI} (all four ABIs).
foreach(lib llama ggml ggml-cpu ggml-base)
    add_library(${lib} STATIC IMPORTED)
    set_target_properties(${lib} PROPERTIES
        IMPORTED_LOCATION ${PREBUILT}/lib${lib}.a)
endforeach()

add_library(astrl SHARED native-lib.cpp)

target_include_directories(astrl PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/include)

# Static archives need their dependencies repeated for the linker to resolve
# the circular references between libllama and the ggml variants.
target_link_libraries(astrl
    llama
    ggml
    ggml-cpu
    ggml-base
    ggml-cpu
    ggml
    android
    log
    m
    dl)
