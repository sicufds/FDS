cmake_minimum_required(VERSION 3.22.1)
project(fds_tiny CXX)
add_library(fds_tiny SHARED tiny_train.cpp jni.cpp)
target_compile_features(fds_tiny PRIVATE cxx_std_17)
# 调试包也要按最快的来编，不然慢几十倍
target_compile_options(fds_tiny PRIVATE -O3 -ffast-math -fno-finite-math-only -fvisibility=hidden -Wall -Wextra -Wno-psabi)
target_link_options(fds_tiny PRIVATE -Wl,-z,max-page-size=16384)
