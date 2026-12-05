#include <jni.h>
#include <llama.h>
#include <atomic>
#include <algorithm>
#include <memory>
#include <string>
#include <vector>
#include <mutex>
#include <exception>

namespace {
std::atomic<bool> stopped{false};
std::mutex gate;
llama_model * model = nullptr;
std::string loaded;
std::once_flag backend;
bool abort_cb(void *) { return stopped.load(); }
std::string bytes(JNIEnv * env, jbyteArray arr) {
    if (!arr) return {};
    std::string s(env->GetArrayLength(arr), '\0');
    if (!s.empty()) env->GetByteArrayRegion(arr, 0, s.size(), reinterpret_cast<jbyte *>(s.data()));
    return s;
}
std::string sanitize(std::string s) {
    // Do not allow message contents to manufacture ChatML role boundaries.
    for (const std::string marker : {"<|im_start|>", "<|im_end|>", "<|endoftext|>"}) {
        size_t pos = 0;
        while ((pos = s.find(marker, pos)) != std::string::npos) { s.replace(pos, 1, "< "); pos += marker.size()+1; }
    }
    return s;
}
std::vector<llama_token> tokenize(const llama_vocab * vocab, const std::string & s) {
    int n = llama_tokenize(vocab, s.data(), s.size(), nullptr, 0, false, true);
    std::vector<llama_token> t(std::max(0, -n));
    if (t.empty()) return t;
    n = llama_tokenize(vocab, s.data(), s.size(), t.data(), t.size(), false, true);
    if (n < 0) return {};
    t.resize(n); return t;
}
}
extern "C" JNIEXPORT void JNICALL Java_com_wad_local_NativeEngine_resetCancel(JNIEnv *, jclass) { stopped.store(false); }
extern "C" JNIEXPORT void JNICALL Java_com_wad_local_NativeEngine_cancel(JNIEnv *, jclass) { stopped.store(true); }
extern "C" JNIEXPORT jstring JNICALL Java_com_wad_local_NativeEngine_generate(JNIEnv * env, jclass, jstring path, jobjectArray turns, jboolean thinking, jint context, jint limit, jfloat temperature, jint threads, jint topK, jfloat topP, jobject sink) {
    auto result = [&](const char * s) { return env->NewStringUTF(s); };
    try {
        std::lock_guard<std::mutex> lock(gate);
        if (stopped) return result("stopped");
        std::call_once(backend, [] { llama_backend_init(); });
        const char * p = env->GetStringUTFChars(path, nullptr);
        if (!p) return nullptr;
        std::string file(p); env->ReleaseStringUTFChars(path, p);
        if (!model || loaded != file) {
            if (model) { llama_model_free(model); model = nullptr; }
            auto mp = llama_model_default_params(); mp.n_gpu_layers = 0; mp.use_mmap = true;
            model = llama_model_load_from_file(file.c_str(), mp);
            if (!model) return result("Could not load the model. Verify storage and available memory.");
            loaded = file;
        }
        if (stopped) return result("stopped");
        const auto * vocab = llama_model_get_vocab(model);
        std::vector<std::string> msgs;
        for (jsize i = 0; i < env->GetArrayLength(turns); ++i) {
            auto arr = (jbyteArray) env->GetObjectArrayElement(turns, i);
            msgs.push_back(sanitize(bytes(env, arr))); env->DeleteLocalRef(arr);
        }
        if (msgs.empty() || msgs.size()%2 == 0) return result("A user message is required.");
        std::vector<llama_token> prompt;
        // Preserve system instruction and newest complete conversation pairs.
        for (size_t start=0; start<msgs.size(); start+=2) {
            std::string text = "<|im_start|>system\nYou are WAD, a helpful offline assistant. Be accurate and acknowledge uncertainty.<|im_end|>\n";
            for (size_t i=start;i<msgs.size();i++) {
                text += i%2==0 ? "<|im_start|>user\n" : "<|im_start|>assistant\n";
                text += msgs[i];
                if (i==msgs.size()-1) text += thinking ? "\n/think" : "\n/no_think";
                text += "<|im_end|>\n";
            }
            text += "<|im_start|>assistant\n";
            if (!thinking) text += "<think>\n\n</think>\n\n";
            prompt = tokenize(vocab,text);
            if (!prompt.empty() && prompt.size()+limit+8 <= (size_t) context) break;
        }
        if (prompt.empty() || prompt.size()+limit+8 > (size_t)context) return result("Message exceeds the available context. Shorten it or increase context in Settings.");
        auto cp = llama_context_default_params(); cp.n_ctx=context; cp.n_batch=256; cp.n_ubatch=128; cp.n_threads=threads; cp.n_threads_batch=threads; cp.abort_callback=abort_cb; cp.offload_kqv=false;
        std::unique_ptr<llama_context, decltype(&llama_free)> ctx(llama_init_from_model(model,cp),llama_free);
        if (!ctx) return result("Not enough memory to initialize context. Try a smaller context in Settings.");
        for (size_t off=0; off<prompt.size();off+=128) {
            if (stopped) return result("stopped");
            int n=std::min<size_t>(128,prompt.size()-off);
            if (llama_decode(ctx.get(),llama_batch_get_one(prompt.data()+off,n)) != 0) return result(stopped?"stopped":"Prompt evaluation failed.");
        }
        std::unique_ptr<llama_sampler,decltype(&llama_sampler_free)> sampler(llama_sampler_chain_init(llama_sampler_chain_default_params()),llama_sampler_free);
        if (!sampler) return result("Sampler initialization failed.");
        llama_sampler_chain_add(sampler.get(),llama_sampler_init_top_k(topK));
        llama_sampler_chain_add(sampler.get(),llama_sampler_init_top_p(topP,1));
        llama_sampler_chain_add(sampler.get(),llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(sampler.get(),llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
        jclass sinkClass=env->GetObjectClass(sink); jmethodID cb=env->GetMethodID(sinkClass,"token","([B)V"); env->DeleteLocalRef(sinkClass);
        if (!cb) return nullptr;
        for (int i=0;i<limit && !stopped;i++) {
            llama_token token=llama_sampler_sample(sampler.get(),ctx.get(),-1);
            if (llama_vocab_is_eog(vocab,token)) return result("done");
            char local[256]; int n=llama_token_to_piece(vocab,token,local,sizeof(local),0,true);
            std::vector<char> large; const char * data=local;
            if(n<0){large.resize(-n);n=llama_token_to_piece(vocab,token,large.data(),large.size(),0,true);data=large.data();}
            if(n>0){jbyteArray chunk=env->NewByteArray(n); if(!chunk)return nullptr; env->SetByteArrayRegion(chunk,0,n,reinterpret_cast<const jbyte*>(data)); env->CallVoidMethod(sink,cb,chunk);env->DeleteLocalRef(chunk);if(env->ExceptionCheck())return nullptr;}
            if (i+1<limit && !stopped && llama_decode(ctx.get(),llama_batch_get_one(&token,1)) != 0) return result(stopped?"stopped":"Token evaluation failed.");
        }
        return result(stopped?"stopped":"limit");
    } catch (const std::exception &) { return result("Native inference failed. Reduce context or close other apps."); }
}
