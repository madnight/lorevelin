#include <jni.h>
#include <espeak-ng/speak_lib.h>
#include <string>
#include <mutex>
#include <vector>
#include <stdexcept>

namespace {
std::mutex engine;
bool initialized = false;
/// Copy a bounded UTF-8 byte array and reject embedded NUL or JNI errors.
std::string bytes(JNIEnv* env, jbyteArray input, jsize limit) {
    if (!input) throw std::invalid_argument("Null phonemizer input");
    jsize n = env->GetArrayLength(input);
    if (n <= 0 || n > limit) throw std::invalid_argument("Phonemizer input limit");
    std::string result(static_cast<size_t>(n), '\0');
    env->GetByteArrayRegion(input, 0, n, reinterpret_cast<jbyte*>(result.data()));
    if (env->ExceptionCheck() || result.find('\0') != std::string::npos) throw std::invalid_argument("Invalid phonemizer input");
    return result;
}
/// Translate the native failure into IOException without masking a pending Java exception.
void fail(JNIEnv* env, const char* message) {
    if (!env->ExceptionCheck()) {
        auto type = env->FindClass("java/io/IOException");
        if (type) env->ThrowNew(type, message);
    }
}
}
/// Serialize eSpeak access and return bounded phonemes to the Kotlin inference frontend.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_org_beuke_localreader_EspeakPhonemizer_nativePhonemes(JNIEnv* env, jobject, jbyteArray path, jbyteArray voice, jbyteArray text) {
    try {
        std::lock_guard<std::mutex> guard(engine);
        auto p = bytes(env,path,4096);
        auto v = bytes(env,voice,64);
        auto input = bytes(env,text,8192);
        if (!initialized) {
            if (espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS,0,p.c_str(),espeakINITIALIZE_DONT_EXIT) <= 0)
                throw std::runtime_error("Could not initialize local eSpeak");
            initialized = true;
        }
        if (espeak_SetVoiceByName(v.c_str()) != EE_OK)
            throw std::runtime_error("Could not select phonemizer voice");
        const void* cursor = input.c_str();
        std::string result;
        for (size_t i = 0; cursor && i < 8192; ++i) {
            const void* before = cursor;
            const char* phonemes = espeak_TextToPhonemes(&cursor,espeakCHARS_UTF8,2 | 0x80 | ('^' << 8));
            if (phonemes && *phonemes) {
                if (!result.empty()) result += ' ';
                result += phonemes;
            }
            if (result.size() > 32768 || cursor == before) throw std::runtime_error("Phonemizer exceeded safe bounds");
        }
        auto output = env->NewByteArray(static_cast<jsize>(result.size()));
        if (output) env->SetByteArrayRegion(output,0,static_cast<jsize>(result.size()),reinterpret_cast<const jbyte*>(result.data()));
        return output;
    } catch (const std::exception& e) { fail(env,e.what()); return nullptr; }
}
