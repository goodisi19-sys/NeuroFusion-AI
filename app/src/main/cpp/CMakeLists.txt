cmake_minimum_required(VERSION 3.22.1)
project(neuroprobe)
add_library(neuroprobe SHARED probe.cpp)
target_link_libraries(neuroprobe neuralnetworks dl)
