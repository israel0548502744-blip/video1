Runs `vidzy_t5.cpp` on a PC with a tiny made-up T5, to test the bridge without the 2.9 GB file (first build ~20 min on 4 cores):

    bash ../../../native/fetch_sdcpp.sh && pip install gguf numpy
    cmake -B build -DCMAKE_BUILD_TYPE=Release . && cmake --build build -j4 --target vidzy_t5
    python3 make_tiny_t5.py tiny.gguf ref.f32 3 9 1131 3 20400 1180 190 1434 2983 1
    javac -d jc T5Native.java
    java -cp jc com.vidzy.app.engine.T5Native $PWD/build/libvidzy_t5.so tiny.gguf "a red fox running through fresh snow" out.f32

`out.f32` (the bridge) and `ref.f32` (T5's encoder in numpy, same weights and token ids) must agree.
2026-12-23: 10 tokens, largest difference 0.0033 on values up to 3.8, correlation 0.9999998; padding changed
the real rows by at most 0.0003. This run found two bugs, both fixed: a build setting (GGML_MAX_NAME) and a
crash when the encoder was released.
