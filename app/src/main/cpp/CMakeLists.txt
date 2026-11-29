cmake_minimum_required(VERSION 3.22.1)
project(ytmusic_presence)

find_package(discord_partner_sdk REQUIRED CONFIG)
add_library(ytmusic_presence SHARED discord_bridge.cpp)
target_compile_features(ytmusic_presence PRIVATE cxx_std_17)
target_link_libraries(ytmusic_presence PRIVATE discord_partner_sdk::discord_partner_sdk android log)
