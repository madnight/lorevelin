# Offline speech recognition notices

- Sherpa-ONNX v1.13.4: Apache-2.0. Release artifact `sherpa-onnx-1.13.4.aar` is checksum-pinned. Only the API classes and JNI bridge are shipped. Source: https://github.com/k2-fsa/sherpa-onnx/tree/v1.13.4 . Includes upstream native dependencies; consult upstream notices and the Apache license.
- ONNX Runtime Android 1.27.0: MIT. One official Android runtime artifact is shared by the existing Nano and ASR engine. Source: https://github.com/microsoft/onnxruntime/tree/v1.27.0 .
- Whisper Tiny: MIT, OpenAI. https://github.com/openai/whisper . INT8 ONNX conversion pinned to https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/tree/65176e2deb88badc814a94058666cadccc29b61c .
- Silero VAD: MIT, Silero Team. https://github.com/snakers4/silero-vad . Model downloaded from the sherpa-onnx ASR model release and verified by SHA-256.

No speech recognition model or voice service is downloaded at app runtime. See the accompanying license files and build source for exact asset hashes.
