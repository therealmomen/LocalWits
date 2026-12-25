cmake_minimum_required(VERSION 3.31)
project(localmind-vectors LANGUAGES C)

add_library(localmind-vectors SHARED vectors.c sqlite3.c sqlite-vec.c)
target_compile_definitions(localmind-vectors PRIVATE
    SQLITE_CORE SQLITE_THREADSAFE=1 SQLITE_OMIT_LOAD_EXTENSION SQLITE_DQS=0 SQLITE_DEFAULT_MEMSTATUS=0 SQLITE_TEMP_STORE=2)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_definitions(localmind-vectors PRIVATE SQLITE_VEC_ENABLE_NEON)
endif()
# Android's own libsqlite.so has functions of the same names.
target_compile_options(localmind-vectors PRIVATE -O2 -fvisibility=hidden)
target_link_libraries(localmind-vectors PRIVATE m)
