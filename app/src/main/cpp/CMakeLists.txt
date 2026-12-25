cmake_minimum_required(VERSION 3.18)
project(dcrai C)
add_library(dcrai SHARED dcr_ai_jni.c DCRNeuralVC.c DCRAIVoiceCore.c DCRAIVoiceData.c)
set_target_properties(dcrai PROPERTIES C_STANDARD 11 C_VISIBILITY_PRESET hidden)
# -O3 и в отладочной сборке: без него нейросеть не успевает за речью
target_compile_options(dcrai PRIVATE -O3 -Wall -Wextra -fno-math-errno -fno-trapping-math
        -fno-signed-zeros -fassociative-math -freciprocal-math)
target_link_options(dcrai PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections)
target_link_libraries(dcrai m)
