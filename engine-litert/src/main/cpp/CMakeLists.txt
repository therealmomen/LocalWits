cmake_minimum_required(VERSION 3.31)
project(share CXX ASM)

set(CMAKE_CXX_STANDARD 20)
add_compile_options(-Wall -Wextra -Werror -fvisibility=hidden)
add_link_options(-Wl,-z,max-page-size=16384)

add_library(share SHARED share.cpp passed.S)
# Whoever asks for the driver by this name gets this library, once it is loaded.
set_target_properties(share PROPERTIES NO_SONAME ON)
target_link_options(share PRIVATE -Wl,-soname,libOpenCL.so -Wl,-Bsymbolic)

add_library(shareloader SHARED loader.cpp)
