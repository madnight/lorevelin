#include <jni.h>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>
#include <exception>
#include "sentencepiece_processor.h"

namespace {
constexpr jsize MAX_BYTES = 8192;
constexpr size_t MAX_TOKENS = 8192;
constexpr int XLMR_PIECES = 250000;

void failure(JNIEnv* env, const char* message) {
    if (!env->ExceptionCheck()) {
        jclass type = env->FindClass("java/io/IOException");
        if (type != nullptr) env->ThrowNew(type, message);
    }
}

std::string bytes(JNIEnv* env, jbyteArray input) {
    if (input == nullptr) return {};
    const jsize n = env->GetArrayLength(input);
    if (n <= 0 || n > MAX_BYTES) return {};
    std::string result(static_cast<size_t>(n), '\0');
    env->GetByteArrayRegion(input, 0, n, reinterpret_cast<jbyte*>(result.data()));
    if (env->ExceptionCheck()) return {};
    return result;
}

// Fairseq/XLM-R's normal vocabulary is shifted by one, apart from its reserved IDs.
int xlmr_id(uint32_t value) {
    if (value == 0) return 3;
    if (value == 1) return 0;
    if (value == 2) return 2;
    return static_cast<int>(value) + 1;
}

using Processor = sentencepiece::SentencePieceProcessor;

Processor* processor(jlong handle) {
    return reinterpret_cast<Processor*>(static_cast<intptr_t>(handle));
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_beuke_localreader_SatTokenizer_nativeOpen(JNIEnv* env, jobject, jbyteArray path) {
    try {
        auto filename = bytes(env, path);
        if (filename.empty() || filename.find('\0') != std::string::npos) {
            failure(env, "Invalid tokenizer asset path");
            return 0;
        }
        auto model = std::make_unique<Processor>();
        if (!model->Load(filename).ok() || model->GetPieceSize() != XLMR_PIECES || model->unk_id() != 0) {
            failure(env, "Could not load pinned XLM-R tokenizer");
            return 0;
        }
        return static_cast<jlong>(reinterpret_cast<intptr_t>(model.release()));
    } catch (const std::exception&) {
        failure(env, "Tokenizer initialization failed");
        return 0;
    }
}

extern "C" JNIEXPORT jintArray JNICALL
Java_org_beuke_localreader_SatTokenizer_nativeEncode(JNIEnv* env, jobject, jlong handle, jbyteArray text) {
    try {
        auto* model = processor(handle);
        auto input = bytes(env, text);
        if (model == nullptr || input.empty()) {
            failure(env, "Invalid bounded tokenizer request");
            return nullptr;
        }
        sentencepiece::ImmutableSentencePieceText encoded;
        if (!model->Encode(input, encoded.mutable_proto()).ok() || encoded.pieces_size() > MAX_TOKENS) {
            failure(env, "Could not tokenize bounded input");
            return nullptr;
        }
        std::vector<jint> result;
        result.reserve(encoded.pieces_size() * 2);
        for (const auto& piece : encoded.pieces()) {
            if (piece.id() >= static_cast<uint32_t>(XLMR_PIECES) || piece.end() > input.size()) {
                failure(env, "Tokenizer returned invalid offset");
                return nullptr;
            }
            result.push_back(xlmr_id(piece.id()));
            // SentencePiece's native immutable proto uses original UTF-8 byte offsets.
            result.push_back(static_cast<jint>(piece.end()));
        }
        const auto size = static_cast<jsize>(result.size());
        jintArray output = env->NewIntArray(size);
        if (output != nullptr && size > 0) env->SetIntArrayRegion(output, 0, size, result.data());
        return output;
    } catch (const std::exception&) {
        failure(env, "Tokenizer inference failed");
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_beuke_localreader_SatTokenizer_nativeClose(JNIEnv*, jobject, jlong handle) {
    delete processor(handle);
}
