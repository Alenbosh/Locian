// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Aman Kumar. All rights reserved.
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files (the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in
// all copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT.
//
// llama.cpp is a dependency of this module, licensed under MIT.
// See: external/llama.cpp/LICENSE

#include "LLMInference.h"
#include <jni.h>

extern "C" JNIEXPORT void JNICALL
Java_io_locian_inference_InferenceEngine_initBackends(
    JNIEnv* env, jobject /*thiz*/, jstring nativeLibDir) {
    if (nativeLibDir) {
        jboolean isCopy = true;
        const char* dirCstr = env->GetStringUTFChars(nativeLibDir, &isCopy);
        LLMInference::initBackends(dirCstr);
        env->ReleaseStringUTFChars(nativeLibDir, dirCstr);
    } else {
        LLMInference::initBackends(nullptr);
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_locian_inference_InferenceEngine_loadModel(
    JNIEnv* env, jobject thiz, jstring modelPath, jfloat minP,
    jfloat temperature, jfloat topP, jfloat repeatPenalty, jint repeatLastN,
    jboolean storeChats, jlong contextSize, jstring chatTemplate,
    jstring systemPrompt, jint nThreads, jboolean useMmap, jboolean useMlock) {

    jboolean isCopy = true;
    const char* modelPathCstr = env->GetStringUTFChars(modelPath, &isCopy);
    const char* chatTemplateCstr = chatTemplate ? env->GetStringUTFChars(chatTemplate, &isCopy) : nullptr;
    const char* systemPromptCstr = systemPrompt ? env->GetStringUTFChars(systemPrompt, &isCopy) : nullptr;
    auto* llmInference = new LLMInference();

    try {
        llmInference->loadModel(
            modelPathCstr, minP, temperature, topP, repeatPenalty, repeatLastN,
            storeChats, contextSize, chatTemplateCstr, systemPromptCstr,
            nThreads, useMmap, useMlock
        );
    } catch (const std::exception& error) {
        env->ReleaseStringUTFChars(modelPath, modelPathCstr);
        if (chatTemplateCstr) env->ReleaseStringUTFChars(chatTemplate, chatTemplateCstr);
        if (systemPromptCstr) env->ReleaseStringUTFChars(systemPrompt, systemPromptCstr);
        delete llmInference;
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
        return 0;
    }

    env->ReleaseStringUTFChars(modelPath, modelPathCstr);
    if (chatTemplateCstr) env->ReleaseStringUTFChars(chatTemplate, chatTemplateCstr);
    if (systemPromptCstr) env->ReleaseStringUTFChars(systemPrompt, systemPromptCstr);
    return reinterpret_cast<jlong>(llmInference);
}

extern "C" JNIEXPORT void JNICALL
Java_io_locian_inference_InferenceEngine_addChatMessage(
    JNIEnv* env, jobject thiz, jlong modelPtr, jstring message, jstring role) {
    jboolean isCopy = true;
    const char* messageCstr = env->GetStringUTFChars(message, &isCopy);
    const char* roleCstr = env->GetStringUTFChars(role, &isCopy);
    auto* llmInference = reinterpret_cast<LLMInference*>(modelPtr);
    if (llmInference) {
        llmInference->addChatMessage(messageCstr, roleCstr);
    }
    env->ReleaseStringUTFChars(message, messageCstr);
    env->ReleaseStringUTFChars(role, roleCstr);
}

extern "C" JNIEXPORT void JNICALL
Java_io_locian_inference_InferenceEngine_clearMessages(
    JNIEnv* env, jobject thiz, jlong modelPtr) {
    auto* llmInference = reinterpret_cast<LLMInference*>(modelPtr);
    if (llmInference) {
        llmInference->clearMessages();
    }
}

extern "C" JNIEXPORT void JNICALL
Java_io_locian_inference_InferenceEngine_setSystemPrompt(
    JNIEnv* env, jobject thiz, jlong modelPtr, jstring systemPrompt) {
    auto* llmInference = reinterpret_cast<LLMInference*>(modelPtr);
    if (!llmInference) return;
    if (systemPrompt) {
        jboolean isCopy = true;
        const char* promptCstr = env->GetStringUTFChars(systemPrompt, &isCopy);
        llmInference->setSystemPrompt(promptCstr);
        env->ReleaseStringUTFChars(systemPrompt, promptCstr);
    } else {
        llmInference->setSystemPrompt("");
    }
}

extern "C" JNIEXPORT jfloat JNICALL
Java_io_locian_inference_InferenceEngine_getResponseGenerationSpeed(
    JNIEnv* env, jobject thiz, jlong modelPtr) {
    auto* llmInference = reinterpret_cast<LLMInference*>(modelPtr);
    return llmInference ? llmInference->getResponseGenerationSpeed() : 0.0f;
}

extern "C" JNIEXPORT jfloat JNICALL
Java_io_locian_inference_InferenceEngine_getTimeToFirstToken(
    JNIEnv* env, jobject thiz, jlong modelPtr) {
    auto* llmInference = reinterpret_cast<LLMInference*>(modelPtr);
    return llmInference ? llmInference->getTimeToFirstToken() : 0.0f;
}

extern "C" JNIEXPORT jint JNICALL
Java_io_locian_inference_InferenceEngine_getContextSizeUsed(
    JNIEnv* env, jobject thiz, jlong modelPtr) {
    auto* llmInference = reinterpret_cast<LLMInference*>(modelPtr);
    return llmInference ? llmInference->getContextSizeUsed() : 0;
}

extern "C" JNIEXPORT void JNICALL
Java_io_locian_inference_InferenceEngine_close(
    JNIEnv* env, jobject thiz, jlong modelPtr) {
    auto* llmInference = reinterpret_cast<LLMInference*>(modelPtr);
    delete llmInference;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_locian_inference_InferenceEngine_startCompletion(
    JNIEnv* env, jobject thiz, jlong modelPtr, jstring prompt) {
    jboolean isCopy = true;
    const char* promptCstr = env->GetStringUTFChars(prompt, &isCopy);
    auto* llmInference = reinterpret_cast<LLMInference*>(modelPtr);
    if (!llmInference) {
        env->ReleaseStringUTFChars(prompt, promptCstr);
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "Model is not loaded");
        return JNI_FALSE;
    }
    bool usedJinja = false;
    try {
        usedJinja = llmInference->startCompletion(promptCstr);
    } catch (const std::exception& error) {
        env->ReleaseStringUTFChars(prompt, promptCstr);
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
        return JNI_FALSE;
    }
    env->ReleaseStringUTFChars(prompt, promptCstr);
    return usedJinja ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_locian_inference_InferenceEngine_startCompletionWithOptions(
    JNIEnv* env,
    jobject thiz,
    jlong modelPtr,
    jstring prompt,
    jstring contextBlock,
    jstring systemPromptOverride,
    jint maxNewTokens,
    jint maxThinkingTokens,
    jboolean enableThinking) {

    auto* llmInference = reinterpret_cast<LLMInference*>(modelPtr);
    if (!llmInference) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "Model is not loaded");
        return JNI_FALSE;
    }

    jboolean isCopy = true;
    const char* promptCstr = prompt ? env->GetStringUTFChars(prompt, &isCopy) : nullptr;
    const char* contextCstr = contextBlock ? env->GetStringUTFChars(contextBlock, &isCopy) : nullptr;
    const char* sysCstr = systemPromptOverride ? env->GetStringUTFChars(systemPromptOverride, &isCopy) : nullptr;

    bool usedJinja = false;
    try {
        usedJinja = llmInference->startCompletion(
            promptCstr ? promptCstr : "",
            contextCstr,
            sysCstr,
            static_cast<int>(maxNewTokens),
            static_cast<int>(maxThinkingTokens),
            enableThinking == JNI_TRUE
        );
    } catch (const std::exception& error) {
        if (promptCstr) env->ReleaseStringUTFChars(prompt, promptCstr);
        if (contextCstr) env->ReleaseStringUTFChars(contextBlock, contextCstr);
        if (sysCstr) env->ReleaseStringUTFChars(systemPromptOverride, sysCstr);
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
        return JNI_FALSE;
    }

    if (promptCstr) env->ReleaseStringUTFChars(prompt, promptCstr);
    if (contextCstr) env->ReleaseStringUTFChars(contextBlock, contextCstr);
    if (sysCstr) env->ReleaseStringUTFChars(systemPromptOverride, sysCstr);
    return usedJinja ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_locian_inference_InferenceEngine_completionLoop(
    JNIEnv* env, jobject thiz, jlong modelPtr) {
    auto* llmInference = reinterpret_cast<LLMInference*>(modelPtr);
    if (!llmInference) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "Model is not loaded");
        return nullptr;
    }
    try {
        std::string response = llmInference->completionLoop();
        return env->NewStringUTF(response.c_str());
    } catch (const std::exception& error) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_io_locian_inference_InferenceEngine_stopCompletion(
    JNIEnv* env, jobject thiz, jlong modelPtr) {
    auto* llmInference = reinterpret_cast<LLMInference*>(modelPtr);
    if (llmInference) {
        llmInference->stopCompletion();
    }
}
