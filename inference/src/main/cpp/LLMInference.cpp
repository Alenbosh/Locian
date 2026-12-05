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
#include <android/log.h>
#include <algorithm>
#include <cctype>
#include <atomic>
#include <cmath>
#include <cstring>
#include <mutex>
#include <stdexcept>
#include <thread>
#include <tuple>

#define TAG "[LocianInference-Cpp]"
#define LOGi(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGe(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {
std::mutex g_backendInitMutex;
bool g_backendsInitialized = false;

bool abortInferenceCallback(void* userData) {
    auto* flag = static_cast<std::atomic<bool>*>(userData);
    return flag && flag->load(std::memory_order_relaxed);
}

bool isNaturalStopChar(char c) {
    return c == '.' || c == '!' || c == '?' || c == '\n' || c == '`';
}

bool endsAtNaturalBoundary(const std::string& text) {
    size_t i = text.size();
    while (i > 0 && std::isspace(static_cast<unsigned char>(text[i - 1]))) {
        --i;
    }
    if (i == 0) return false;
    return isNaturalStopChar(text[i - 1]);
}
} // namespace

void
LLMInference::initBackends(const char *nativeLibDir) {
    std::lock_guard<std::mutex> lock(g_backendInitMutex);
    if (g_backendsInitialized) {
        return;
    }
    if (nativeLibDir != nullptr && strlen(nativeLibDir) > 0) {
        LOGi("Loading GGML backends from: %s", nativeLibDir);
        ggml_backend_load_all_from_path(nativeLibDir);
    } else {
        LOGi("Loading GGML backends from default search path");
        ggml_backend_load_all();
    }
    llama_backend_init();

    size_t devCount = ggml_backend_dev_count();
    LOGi("Registered %zu GGML backend device(s)", devCount);
    for (size_t i = 0; i < devCount; ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (dev) {
            LOGi("  Backend[%zu]: %s (%s)", i, ggml_backend_dev_name(dev), ggml_backend_dev_description(dev));
        }
    }
    g_backendsInitialized = true;
}

void
LLMInference::loadModel(const char *model_path, float minP, float temperature, float topP,
                        float repeatPenalty, int repeatLastN, bool storeChats, long contextSize,
                        const char *chatTemplate, const char *systemPrompt, int nThreads,
                        bool useMmap, bool useMlock) {
    LOGi("loading model from: %s (threads: %d, ctx: %ld, topP: %.2f, minP: %.2f, repPen: %.2f, mmap: %d)",
         model_path, nThreads, contextSize, topP, minP, repeatPenalty, useMmap);

    initBackends(nullptr);

    llama_model_params model_params = llama_model_default_params();
    if (useMmap && useMlock) {
        model_params.load_mode = LLAMA_LOAD_MODE_MMAP_MLOCK;
    } else if (useMmap) {
        model_params.load_mode = LLAMA_LOAD_MODE_MMAP;
    } else if (useMlock) {
        model_params.load_mode = LLAMA_LOAD_MODE_MLOCK;
    } else {
        model_params.load_mode = LLAMA_LOAD_MODE_NONE;
    }

    _model = llama_model_load_from_file(model_path, model_params);
    if (!_model) {
        LOGe("failed to load model from %s", model_path);
        throw std::runtime_error("loadModel() failed: unable to load model from file");
    }

    uint32_t safeCtx = contextSize > 0 ? static_cast<uint32_t>(contextSize) : 2048U;
    _nBatch = std::min<uint32_t>(512U, safeCtx);
    if (_nBatch == 0) _nBatch = 512U;

    int hwThreads = static_cast<int>(std::thread::hardware_concurrency());
    int batchThreads = (nThreads < 4 && hwThreads >= 4) ? 4 : nThreads;

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = safeCtx;
    ctx_params.n_batch = _nBatch;
    ctx_params.n_ubatch = _nBatch;
    ctx_params.n_threads = nThreads;
    ctx_params.n_threads_batch = batchThreads;
    ctx_params.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
    ctx_params.abort_callback = abortInferenceCallback;
    ctx_params.abort_callback_data = &_abortRequested;
    ctx_params.no_perf = true;
    if (safeCtx >= 4096U) {
        ctx_params.type_k = GGML_TYPE_Q8_0;
        // Keep Value cache in F16 to preserve attention precision on small GQA models
        ctx_params.type_v = GGML_TYPE_F16;
    }

    _ctx = llama_init_from_model(_model, ctx_params);
    if (!_ctx && safeCtx >= 4096U) {
        LOGi("Q8_0 KV cache init unsupported by model; falling back to F16 KV cache");
        ctx_params.type_k = GGML_TYPE_F16;
        ctx_params.type_v = GGML_TYPE_F16;
        _ctx = llama_init_from_model(_model, ctx_params);
    }
    if (!_ctx) {
        LOGe("llama_init_from_model() returned null");
        throw std::runtime_error("llama_init_from_model() returned null");
    }

    llama_sampler_chain_params sampler_params = llama_sampler_chain_default_params();
    sampler_params.no_perf = true;
    _sampler = llama_sampler_chain_init(sampler_params);

    const llama_vocab* vocab = llama_model_get_vocab(_model);
    int32_t nVocab = llama_vocab_n_tokens(vocab);

    int32_t nSuppress = 0;
    const llama_token* suppress = llama_vocab_get_suppress_tokens(vocab, &nSuppress);
    if (suppress && nSuppress > 0) {
        std::vector<llama_logit_bias> suppressBias;
        suppressBias.reserve(nSuppress);
        for (int32_t i = 0; i < nSuppress; ++i) {
            suppressBias.push_back({suppress[i], -INFINITY});
        }
        llama_sampler_chain_add(_sampler, llama_sampler_init_logit_bias(nVocab, suppressBias.size(), suppressBias.data()));
    }

    // Prune candidates first so penalties/top_p/min_p don't scan full vocabulary per token
    llama_sampler_chain_add(_sampler, llama_sampler_init_top_k(40));

    if (repeatPenalty > 1.0f && repeatLastN > 0) {
        llama_sampler_chain_add(_sampler, llama_sampler_init_penalties(
            nVocab,
            repeatLastN,
            repeatPenalty,
            0.0f,
            0.0f
        ));
    }
    if (topP > 0.0f && topP < 1.0f) {
        llama_sampler_chain_add(_sampler, llama_sampler_init_top_p(topP, 1));
    }
    if (minP >= 0.01f) {
        llama_sampler_chain_add(_sampler, llama_sampler_init_min_p(minP, 1));
    }
    llama_sampler_chain_add(_sampler, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(_sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    _messages.clear();
    _evaluatedTokens.clear();
    _tokensToPrefill.clear();
    _pendingTokens.clear();
    _supportsThinkingToggle = true;
    _thinkingStartTag = "<think>";
    _thinkingEndTag = "</think>";
    _resetStopStrings({});

    _systemPrompt = (systemPrompt && strlen(systemPrompt) > 0) ? systemPrompt : "";
    if (!_systemPrompt.empty()) {
        _messages.push_back({"system", _systemPrompt});
    }

    if (chatTemplate == nullptr || strlen(chatTemplate) == 0) {
        const char* defaultTemplate = llama_model_chat_template(_model, nullptr);
        _chatTemplate = defaultTemplate ? defaultTemplate : "";
    } else {
        _chatTemplate = chatTemplate;
    }

    _chatTemplates = common_chat_templates_init(_model, _chatTemplate.c_str());
    this->_storeChats = storeChats;
    _prewarmSystemPrompt();
}

void
LLMInference::_prewarmSystemPrompt() {
    if (!_ctx || !_model || !_chatTemplates || _systemPrompt.empty()) return;
    _abortRequested.store(false);

    std::vector<common_chat_msg> probeMsgs;
    common_chat_msg sysMsg;
    sysMsg.role = "system";
    sysMsg.content = _systemPrompt;
    probeMsgs.push_back(std::move(sysMsg));

    common_chat_msg userMsg;
    userMsg.role = "user";
    userMsg.content = "__LOCIAN_PREWARM__";
    probeMsgs.push_back(std::move(userMsg));

    common_chat_templates_inputs inputs;
    inputs.messages = probeMsgs;
    inputs.use_jinja = true;
    inputs.add_generation_prompt = false;

    std::string probe;
    try {
        probe = common_chat_templates_apply(_chatTemplates.get(), inputs).prompt.str();
    } catch (const std::exception&) {
        inputs.use_jinja = false;
        inputs.chat_template_kwargs.clear();
        probe = common_chat_templates_apply(_chatTemplates.get(), inputs).prompt.str();
    }

    size_t pos = probe.find("__LOCIAN_PREWARM__");
    if (pos == std::string::npos || pos == 0) return;

    std::string sysPrefix = probe.substr(0, pos);
    const llama_vocab* vocab = llama_model_get_vocab(_model);
    std::vector<llama_token> prefixTokens = _tokenizeChatPrompt(vocab, sysPrefix);
    if (prefixTokens.empty() || prefixTokens.size() >= llama_n_ctx(_ctx) / 2) return;

    llama_memory_t mem = llama_get_memory(_ctx);
    llama_memory_clear(mem, false);
    _evaluatedTokens.clear();

    auto t0 = ggml_time_us();
    size_t offset = 0;
    while (offset < prefixTokens.size()) {
        int32_t chunk = static_cast<int32_t>(std::min<size_t>(prefixTokens.size() - offset, _nBatch));
        llama_batch batch = llama_batch_get_one(prefixTokens.data() + offset, chunk);
        if (llama_decode(_ctx, batch) < 0) {
            llama_memory_clear(mem, false);
            _evaluatedTokens.clear();
            return;
        }
        _evaluatedTokens.insert(
            _evaluatedTokens.end(),
            prefixTokens.begin() + offset,
            prefixTokens.begin() + offset + chunk
        );
        offset += chunk;
    }
    auto t1 = ggml_time_us();
    LOGi("Prewarmed %zu system prefix tokens + mmap pages in %.1f ms",
         _evaluatedTokens.size(), (t1 - t0) / 1000.0);
}

std::string
LLMInference::_stripThinkingBlocks(const std::string& text) const {
    if (text.empty()) return "";

    auto stripTagPair = [](const std::string& input, const std::string& openTag, const std::string& closeTag) -> std::string {
        size_t closePos = input.find(closeTag);
        if (closePos == std::string::npos) {
            size_t openPos = input.find(openTag);
            if (openPos != std::string::npos) {
                return input.substr(0, openPos);
            }
            return input;
        }
        size_t openPos = input.find(openTag);
        std::string result;
        if (openPos != std::string::npos && openPos < closePos) {
            result = input.substr(0, openPos) + input.substr(closePos + closeTag.size());
        } else {
            // Prefilled openTag case: everything before closeTag was thinking
            result = input.substr(closePos + closeTag.size());
        }
        return result;
    };

    std::string cleaned = stripTagPair(text, "<think>", "</think>");
    cleaned = stripTagPair(cleaned, "<thought>", "</thought>");
    cleaned = stripTagPair(cleaned, "<|channel>thought", "<channel|>");

    size_t first = cleaned.find_first_not_of(" \t\r\n");
    if (first == std::string::npos) return "";
    size_t last = cleaned.find_last_not_of(" \t\r\n");
    return cleaned.substr(first, last - first + 1);
}

std::vector<llama_token>
LLMInference::_tokenizeChatPrompt(const llama_vocab* vocab, const std::string& prompt) const {
    // Tokenize formatted chat prompt with add_special=false so templates starting with {{bos_token}}
    // never produce duplicate BOS tokens; prepend BOS once only if required and not already present.
    std::vector<llama_token> tokens = common_tokenize(vocab, prompt, false, true);
    if (llama_vocab_get_add_bos(vocab)) {
        llama_token bos = llama_vocab_bos(vocab);
        if (bos != LLAMA_TOKEN_NULL && (tokens.empty() || tokens[0] != bos)) {
            tokens.insert(tokens.begin(), bos);
        }
    }
    return tokens;
}

void
LLMInference::_resetStopStrings(const std::vector<std::string>& templateStops) {
    _stopStrings = {
        "<|eot_id|>",
        "<|end_of_text|>",
        "<|im_end|>",
        "<|im_start|>",
        "<end_of_turn>",
        "<start_of_turn>",
        "<|endoftext|>",
        "<｜end▁of▁sentence｜>",
        "<｜User｜>",
        "<｜Assistant｜>",
        "<｜user｜>",
        "<|user|>",
        "<|assistant|>",
        "<|turn>",
        "<turn|>",
        "<|end|>",
        "<|EOT|>"
    };
    for (const auto& s : templateStops) {
        if (!s.empty() && std::find(_stopStrings.begin(), _stopStrings.end(), s) == _stopStrings.end()) {
            _stopStrings.push_back(s);
        }
    }
}

void
LLMInference::addChatMessage(const char *message, const char *role) {
    if (message && role) {
        if (strcmp(role, "assistant") == 0) {
            std::string cleaned = _stripThinkingBlocks(message);
            if (!cleaned.empty()) {
                _messages.push_back({role, std::move(cleaned)});
            }
        } else {
            _messages.push_back({role, message});
        }
    }
}

void
LLMInference::setSystemPrompt(const char *systemPrompt) {
    _systemPrompt = (systemPrompt && strlen(systemPrompt) > 0) ? systemPrompt : "";
    if (!_messages.empty() && _messages[0].role == "system") {
        if (_systemPrompt.empty()) {
            _messages.erase(_messages.begin());
        } else {
            _messages[0].content = _systemPrompt;
        }
    } else if (!_systemPrompt.empty()) {
        _messages.insert(_messages.begin(), {"system", _systemPrompt});
    }
}

void
LLMInference::clearMessages() {
    _abortRequested.store(true);
    _messages.clear();
    _response.clear();
    _cacheResponseTokens.clear();
    _evaluatedTokens.clear();
    _tokensToPrefill.clear();
    _pendingTokens.clear();
    _prefillOffset = 0;
    _kvSessionActive = false;
    _activeSystemPromptInKv.clear();
    _promptPrefilledThink = false;
    _insideThink = false;
    _stopOnNextLoop = false;
    _thinkingTokens = 0;
    _generatedOutputTokens = 0;
    if (_ctx) {
        llama_memory_clear(llama_get_memory(_ctx), false);
    }
    if (!_systemPrompt.empty()) {
        _messages.push_back({"system", _systemPrompt});
    }
}

float
LLMInference::getResponseGenerationSpeed() const {
    if (_responseNumTokens == 0 || _responseGenerationTime <= 0) {
        return 0.0f;
    }
    return (float)_responseNumTokens / ((float)_responseGenerationTime / 1e6f);
}

float
LLMInference::getTimeToFirstToken() const {
    if (_timeToFirstToken <= 0) {
        return 0.0f;
    }
    return (float)_timeToFirstToken / 1e6f;
}

int
LLMInference::getContextSizeUsed() const {
    return _nCtxUsed;
}

bool
LLMInference::startCompletion(const char *query) {
    return startCompletion(query, nullptr, nullptr, -1, 256, true);
}

bool
LLMInference::startCompletion(const char *query,
                              const char *contextBlock,
                              const char *systemPromptOverride,
                              int maxNewTokens,
                              int maxThinkingTokens,
                              bool enableThinking) {
    llama_sampler_reset(_sampler);
    _abortRequested.store(false);
    _cacheResponseTokens.clear();
    _response.clear();
    _tokensToPrefill.clear();
    _pendingTokens.clear();
    _prefillOffset = 0;

    _responseGenerationTime = 0;
    _responseNumTokens = 0;
    _timeToFirstToken = 0;
    _isPrefill = true;

    _maxResponseTokens = maxNewTokens;
    _maxThinkingTokens = maxThinkingTokens;
    _enableThinking = enableThinking;
    _generatedOutputTokens = 0;
    _stopOnNextLoop = false;

    if (systemPromptOverride != nullptr) {
        setSystemPrompt(systemPromptOverride);
    } else if (!_systemPrompt.empty() && (_messages.empty() || _messages[0].role != "system")) {
        _messages.insert(_messages.begin(), {"system", _systemPrompt});
    }

    const bool canTryIncremental = _kvSessionActive &&
        _systemPrompt == _activeSystemPromptInKv &&
        !_messages.empty() &&
        _messages.back().role == "assistant";

    addChatMessage(query, "user");

    std::string contextStr = (contextBlock && strlen(contextBlock) > 0) ? contextBlock : "";
    std::string latestUserContent = !contextStr.empty()
        ? (contextStr + "\n\nUser request:\n" + _messages.back().content)
        : _messages.back().content;

    auto applyTemplateRaw = [&](const std::vector<common_chat_msg>& chatMsgs,
                                bool addGenerationPrompt,
                                bool useThinking) -> std::tuple<std::string, bool, common_chat_params> {
        if (!_chatTemplates) {
            _chatTemplates = common_chat_templates_init(_model, _chatTemplate.c_str());
        }

        common_chat_templates_inputs inputs;
        inputs.messages = chatMsgs;
        inputs.use_jinja = true;
        inputs.add_generation_prompt = addGenerationPrompt;
        inputs.enable_thinking = useThinking;

        common_chat_params chatParams;
        bool usedJinja = true;
        try {
            chatParams = common_chat_templates_apply(_chatTemplates.get(), inputs);
        } catch (const std::exception &e) {
            LOGe("Jinja template failed: %s — retrying with legacy renderer", e.what());
            inputs.use_jinja = false;
            inputs.chat_template_kwargs.clear();
            chatParams = common_chat_templates_apply(_chatTemplates.get(), inputs);
            usedJinja = false;
        }
        return {chatParams.prompt.str(), usedJinja, std::move(chatParams)};
    };

    auto applyTemplate = [&](const std::vector<ChatMessage>& msgs, bool includeContext) -> std::tuple<std::string, bool, common_chat_params> {
        std::vector<common_chat_msg> chatMsgs;
        chatMsgs.reserve(msgs.size());
        int lastUserIdx = -1;
        for (int i = 0; i < static_cast<int>(msgs.size()); ++i) {
            if (msgs[i].role == "user") {
                lastUserIdx = i;
            }
        }

        for (int i = 0; i < static_cast<int>(msgs.size()); ++i) {
            common_chat_msg msg;
            msg.role = msgs[i].role;
            if (includeContext && !contextStr.empty() && i == lastUserIdx) {
                msg.content = contextStr + "\n\nUser request:\n" + msgs[i].content;
            } else {
                msg.content = msgs[i].content;
            }
            chatMsgs.push_back(std::move(msg));
        }

        return applyTemplateRaw(chatMsgs, true, enableThinking);
    };

    auto finalizeThinkPrefill = [&](std::string& formattedPrompt, const common_chat_params& chatParams) {
        _promptPrefilledThink = false;
        _insideThink = false;
        _thinkingTokens = 0;

        _thinkingStartTag = !chatParams.thinking_start_tag.empty() ? chatParams.thinking_start_tag : "<think>";
        _thinkingEndTag = "</think>";
        for (const auto& tag : chatParams.thinking_end_tags) {
            if (!tag.empty()) {
                _thinkingEndTag = tag;
                break;
            }
        }
        _resetStopStrings(chatParams.additional_stops);

        size_t lastThink = formattedPrompt.rfind(_thinkingStartTag);
        if (lastThink == std::string::npos && _thinkingStartTag != "<think>") {
            lastThink = formattedPrompt.rfind("<think>");
            if (lastThink != std::string::npos) {
                _thinkingStartTag = "<think>";
                _thinkingEndTag = "</think>";
            }
        }
        if (lastThink != std::string::npos) {
            size_t lastCloseThink = formattedPrompt.rfind(_thinkingEndTag);
            if (lastCloseThink == std::string::npos || lastCloseThink < lastThink) {
                if (!enableThinking || _maxThinkingTokens <= 0) {
                    formattedPrompt += "\n" + _thinkingEndTag + "\n\n";
                    LOGi("Auto-closed prefilled %s tag for fast non-thinking response", _thinkingStartTag.c_str());
                } else {
                    _promptPrefilledThink = true;
                    _insideThink = true;
                    LOGi("Detected unclosed %s tag prefilled in prompt", _thinkingStartTag.c_str());
                }
            }
        }
    };

    const llama_vocab* vocab = llama_model_get_vocab(_model);
    uint32_t contextSize = llama_n_ctx(_ctx);
    size_t reserveTokens = (contextSize > 512) ? 384 : (contextSize / 4);
    if (_maxResponseTokens > 0 && _maxResponseTokens < 320) {
        reserveTokens = std::min<size_t>(reserveTokens, static_cast<size_t>(_maxResponseTokens) + 48);
    }
    size_t maxPromptTokens = (contextSize > reserveTokens) ? (contextSize - reserveTokens) : (contextSize * 3 / 4);

    // O(1) Incremental Prompt Processing: keep prior user/assistant KV cache intact and feed only the new turn
    if (canTryIncremental) {
        static const char* kMarker = "__LOCIAN_TURN_MARKER__";
        std::vector<common_chat_msg> probeMsgs;
        if (!_systemPrompt.empty()) {
            common_chat_msg sysMsg;
            sysMsg.role = "system";
            sysMsg.content = _systemPrompt;
            probeMsgs.push_back(std::move(sysMsg));
        }
        common_chat_msg dummyUser;
        dummyUser.role = "user";
        dummyUser.content = "q";
        probeMsgs.push_back(std::move(dummyUser));

        common_chat_msg dummyAss;
        dummyAss.role = "assistant";
        dummyAss.content = kMarker;
        probeMsgs.push_back(std::move(dummyAss));

        auto [fmtPast, pastJinja, pastChatParams] = applyTemplateRaw(probeMsgs, false, enableThinking);

        common_chat_msg newUser;
        newUser.role = "user";
        newUser.content = latestUserContent;
        probeMsgs.push_back(std::move(newUser));

        auto [fmtWithNew, newJinja, newChatParams] = applyTemplateRaw(probeMsgs, true, enableThinking);

        size_t markerPos = fmtPast.rfind(kMarker);
        if (markerPos != std::string::npos &&
            fmtWithNew.size() > fmtPast.size() &&
            fmtWithNew.compare(0, fmtPast.size(), fmtPast) == 0) {
            std::string turnClosingDelimiter = fmtPast.substr(markerPos + strlen(kMarker));
            std::string newUserPromptPart = fmtWithNew.substr(fmtPast.size());
            std::string deltaPrompt = turnClosingDelimiter + newUserPromptPart;
            finalizeThinkPrefill(deltaPrompt, newChatParams);

            std::vector<llama_token> deltaTokens = common_tokenize(vocab, deltaPrompt, false, true);
            llama_memory_t mem = llama_get_memory(_ctx);
            llama_pos cachedPosMax = llama_memory_seq_pos_max(mem, 0);
            size_t cachedLen = (cachedPosMax >= 0) ? static_cast<size_t>(cachedPosMax + 1) : 0;

            if (!deltaTokens.empty() &&
                cachedLen == _evaluatedTokens.size() &&
                cachedLen + deltaTokens.size() <= maxPromptTokens) {
                _tokensToPrefill = std::move(deltaTokens);
                _prefillOffset = 0;
                _activeSystemPromptInKv = _systemPrompt;
                LOGi("Incremental KV fast-path: reusing %zu tokens, decoding only %zu new tokens",
                     cachedLen, _tokensToPrefill.size());
                return newJinja;
            }
        }
    }

    auto [prompt, usedJinja, chatParams] = applyTemplate(_messages, !contextStr.empty());

    finalizeThinkPrefill(prompt, chatParams);
    _promptTokens = _tokenizeChatPrompt(vocab, prompt);

    size_t systemOffset = (!_messages.empty() && _messages[0].role == "system") ? 1 : 0;

    while (_promptTokens.size() > maxPromptTokens && (_messages.size() - systemOffset) > 2) {
        LOGi("Prompt tokens (%zu) exceed threshold (%zu). Sliding context window...", _promptTokens.size(), maxPromptTokens);
        _messages.erase(_messages.begin() + systemOffset);
        if ((_messages.size() - systemOffset) > 0 && _messages[systemOffset].role == "assistant") {
            _messages.erase(_messages.begin() + systemOffset);
        }

        auto [newPrompt, newJinja, newParams] = applyTemplate(_messages, !contextStr.empty());
        prompt = std::move(newPrompt);
        usedJinja = newJinja;
        finalizeThinkPrefill(prompt, newParams);
        _promptTokens = _tokenizeChatPrompt(vocab, prompt);
    }

    // If prompt still exceeds maxPromptTokens even with minimal history, drop injected context block first
    if (_promptTokens.size() > maxPromptTokens && !contextStr.empty()) {
        LOGi("Prompt still exceeds budget (%zu > %zu); dropping retrieved context block", _promptTokens.size(), maxPromptTokens);
        auto [newPrompt, newJinja, newParams] = applyTemplate(_messages, false);
        prompt = std::move(newPrompt);
        usedJinja = newJinja;
        finalizeThinkPrefill(prompt, newParams);
        _promptTokens = _tokenizeChatPrompt(vocab, prompt);
    }

    // Hard safety cap so llama_decode never overflows n_ctx
    if (_promptTokens.size() >= contextSize - 8 && contextSize > 16) {
        size_t hardCap = contextSize - 16;
        LOGi("Truncating oversized prompt from %zu to %zu tokens", _promptTokens.size(), hardCap);
        _promptTokens.erase(_promptTokens.begin(), _promptTokens.begin() + (_promptTokens.size() - hardCap));
    }

    // Incremental KV Cache Prefix Reuse (LCP matching against _evaluatedTokens)
    llama_memory_t mem = llama_get_memory(_ctx);
    llama_pos cachedPosMax = llama_memory_seq_pos_max(mem, 0);
    size_t cachedLen = (cachedPosMax >= 0) ? static_cast<size_t>(cachedPosMax + 1) : 0;

    size_t lcp = 0;
    if (cachedLen == _evaluatedTokens.size() && !_promptTokens.empty()) {
        size_t limit = std::min(_evaluatedTokens.size(), _promptTokens.size() - 1);
        while (lcp < limit && _evaluatedTokens[lcp] == _promptTokens[lcp]) {
            ++lcp;
        }
    }

    int32_t nSwa = llama_model_n_swa(_model);
    if (lcp < _evaluatedTokens.size() && nSwa > 0 && _evaluatedTokens.size() > static_cast<size_t>(nSwa)) {
        // SWA caches may have evicted early positions; rebuild cleanly rather than attending across gaps.
        lcp = 0;
    }

    if (lcp == 0) {
        llama_memory_clear(mem, false);
        _evaluatedTokens.clear();
    } else if (lcp < _evaluatedTokens.size()) {
        if (!llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(lcp), -1)) {
            LOGi("Partial KV cache trim unsupported by model; clearing KV cache");
            llama_memory_clear(mem, false);
            _evaluatedTokens.clear();
            lcp = 0;
        } else {
            _evaluatedTokens.resize(lcp);
        }
    }

    _tokensToPrefill.assign(_promptTokens.begin() + lcp, _promptTokens.end());
    _prefillOffset = 0;
    _activeSystemPromptInKv = _systemPrompt;
    LOGi("Prompt=%zu tokens | KV hit=%zu | Decode=%zu (maxResp=%d, maxThink=%d)",
         _promptTokens.size(), lcp, _tokensToPrefill.size(), _maxResponseTokens, _maxThinkingTokens);

    return usedJinja;
}

bool
LLMInference::_isValidUtf8(const char *response) {
    if (!response) {
        return true;
    }
    const unsigned char *bytes = (const unsigned char *) response;
    int num;
    while (*bytes != 0x00) {
        if ((*bytes & 0x80) == 0x00) {
            num = 1;
        } else if ((*bytes & 0xE0) == 0xC0) {
            num = 2;
        } else if ((*bytes & 0xF0) == 0xE0) {
            num = 3;
        } else if ((*bytes & 0xF8) == 0xF0) {
            num = 4;
        } else {
            return false;
        }

        bytes += 1;
        for (int i = 1; i < num; ++i) {
            if ((*bytes & 0xC0) != 0x80) {
                return false;
            }
            bytes += 1;
        }
    }
    return true;
}

void
LLMInference::_rollbackPartialKvCache() {
    if (!_ctx) return;
    llama_memory_t mem = llama_get_memory(_ctx);
    llama_pos posMax = llama_memory_seq_pos_max(mem, 0);
    size_t memLen = (posMax >= 0) ? static_cast<size_t>(posMax + 1) : 0;
    if (memLen > _evaluatedTokens.size()) {
        if (!llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(_evaluatedTokens.size()), -1)) {
            llama_memory_clear(mem, false);
            _evaluatedTokens.clear();
        }
    }
}

std::string
LLMInference::_finishCompletion() {
    bool wasAborted = _abortRequested.load(std::memory_order_relaxed);
    bool closedThinkForcefully = false;
    if (_insideThink) {
        _response += "\n" + _thinkingEndTag + "\n";
        _insideThink = false;
        closedThinkForcefully = true;
    }

    // Flush final emitted token (e.g. when _stopOnNextLoop triggered) so KV cache stays aligned
    if (!wasAborted && _stopOnNextLoop && !_pendingTokens.empty() && _ctx) {
        uint32_t contextSize = llama_n_ctx(_ctx);
        llama_pos posMax = llama_memory_seq_pos_max(llama_get_memory(_ctx), 0);
        int used = (posMax >= 0) ? (posMax + 1) : 0;
        if (used + static_cast<int>(_pendingTokens.size()) < static_cast<int>(contextSize) - 2) {
            llama_batch batch = llama_batch_get_one(_pendingTokens.data(), static_cast<int32_t>(_pendingTokens.size()));
            if (llama_decode(_ctx, batch) >= 0) {
                _evaluatedTokens.insert(_evaluatedTokens.end(), _pendingTokens.begin(), _pendingTokens.end());
            }
        }
    }

    if (_storeChats && !_response.empty()) {
        addChatMessage(_response.c_str(), "assistant");
    }

    _kvSessionActive = !wasAborted && !closedThinkForcefully && !_isPrefill && !_messages.empty() && _messages.back().role == "assistant";
    _response.clear();
    _cacheResponseTokens.clear();
    _pendingTokens.clear();
    _tokensToPrefill.clear();
    return "[EOG]";
}

std::string
LLMInference::completionLoop() {
    if (_abortRequested.load(std::memory_order_relaxed) || _stopOnNextLoop) {
        return _finishCompletion();
    }

    if (_promptPrefilledThink) {
        _promptPrefilledThink = false;
        _insideThink = true;
        _thinkingTokens = 0;
        std::string openChunk = _thinkingStartTag + "\n";
        _response += openChunk;
        return openChunk;
    }

    uint32_t contextSize = llama_n_ctx(_ctx);

    if (_isPrefill) {
        auto prefillStart = ggml_time_us();
        while (_prefillOffset < _tokensToPrefill.size()) {
            if (_abortRequested.load(std::memory_order_relaxed)) {
                return _finishCompletion();
            }
            llama_pos posMax = llama_memory_seq_pos_max(llama_get_memory(_ctx), 0);
            int used = (posMax >= 0) ? (posMax + 1) : 0;
            size_t remaining = _tokensToPrefill.size() - _prefillOffset;
            int32_t chunkSize = static_cast<int32_t>(std::min<size_t>(remaining, _nBatch));
            if (used + chunkSize >= static_cast<int>(contextSize) - 4) {
                LOGi("Context size capacity reached during prefill (%d / %u).", used, contextSize);
                return _finishCompletion();
            }

            llama_batch batch = llama_batch_get_one(_tokensToPrefill.data() + _prefillOffset, chunkSize);
            int decodeRes = llama_decode(_ctx, batch);
            if (_abortRequested.load(std::memory_order_relaxed)) {
                _rollbackPartialKvCache();
                return _finishCompletion();
            }
            if (decodeRes < 0) {
                _rollbackPartialKvCache();
                throw std::runtime_error("llama_decode() failed during prefill");
            }
            _evaluatedTokens.insert(
                _evaluatedTokens.end(),
                _tokensToPrefill.begin() + _prefillOffset,
                _tokensToPrefill.begin() + _prefillOffset + chunkSize
            );
            _prefillOffset += chunkSize;
        }

        _currToken = llama_sampler_sample(_sampler, _ctx, -1);
        auto prefillEnd = ggml_time_us();
        _isPrefill = false;
        _timeToFirstToken = (prefillEnd - prefillStart);
        _nCtxUsed = llama_memory_seq_pos_max(llama_get_memory(_ctx), 0) + 1;
    } else {
        _nCtxUsed = llama_memory_seq_pos_max(llama_get_memory(_ctx), 0) + 1;
        if (_nCtxUsed + static_cast<int>(_pendingTokens.size()) >= static_cast<int>(contextSize) - 4) {
            LOGi("Context size capacity reached (%d / %u). Concluding response gracefully.", _nCtxUsed, contextSize);
            return _finishCompletion();
        }

        auto start = ggml_time_us();
        llama_batch batch = llama_batch_get_one(_pendingTokens.data(), static_cast<int32_t>(_pendingTokens.size()));
        int decodeRes = llama_decode(_ctx, batch);
        if (_abortRequested.load(std::memory_order_relaxed)) {
            _rollbackPartialKvCache();
            return _finishCompletion();
        }
        if (decodeRes < 0) {
            _rollbackPartialKvCache();
            throw std::runtime_error("llama_decode() failed");
        }
        _evaluatedTokens.insert(_evaluatedTokens.end(), _pendingTokens.begin(), _pendingTokens.end());
        _currToken = llama_sampler_sample(_sampler, _ctx, -1);
        auto end = ggml_time_us();

        _responseGenerationTime += (end - start);
        _responseNumTokens += 1;
    }

    const struct llama_vocab *vocab = llama_model_get_vocab(_model);
    if (llama_vocab_is_eog(vocab, _currToken) ||
        _currToken == llama_vocab_eos(vocab) ||
        _currToken == llama_vocab_eot(vocab)) {
        return _finishCompletion();
    }

    std::string piece = common_token_to_piece(_ctx, _currToken, true);

    if (std::find(_stopStrings.begin(), _stopStrings.end(), piece) != _stopStrings.end()) {
        return _finishCompletion();
    }

    // Thinking state tracking & budget enforcement
    if (piece.find(_thinkingStartTag) != std::string::npos || piece.find("<think>") != std::string::npos) {
        _insideThink = true;
    }

    if (_insideThink) {
        if (piece.find(_thinkingEndTag) != std::string::npos || piece.find("</think>") != std::string::npos) {
            _insideThink = false;
        } else {
            _thinkingTokens++;
            std::string combinedThink = _cacheResponseTokens + piece;
            bool validThinkUtf8 = _isValidUtf8(combinedThink.c_str());
            bool reachedSoftBudget = (_maxThinkingTokens <= 0) || (_thinkingTokens >= _maxThinkingTokens);
            bool hitHardThinkCap = (_maxThinkingTokens <= 0) || (_thinkingTokens >= _maxThinkingTokens + 28);
            if (reachedSoftBudget && validThinkUtf8 && (endsAtNaturalBoundary(combinedThink) || hitHardThinkCap)) {
                LOGi("Thinking token budget reached (%d / %d). Closing %s tag.",
                     _thinkingTokens, _maxThinkingTokens, _thinkingEndTag.c_str());
                _insideThink = false;

                std::string closeTagSeq = "\n" + _thinkingEndTag + "\n\n";
                // Must pass parse_special=true so special </think> / <channel|> tokens emit as real control tokens
                std::vector<llama_token> closeTokens = common_tokenize(vocab, closeTagSeq, false, true);
                _pendingTokens.clear();
                _pendingTokens.push_back(_currToken);
                _pendingTokens.insert(_pendingTokens.end(), closeTokens.begin(), closeTokens.end());

                std::string closeChunk = combinedThink + closeTagSeq;
                _response += closeChunk;
                _cacheResponseTokens.clear();
                return closeChunk;
            }
        }
    } else {
        _generatedOutputTokens++;
    }

    _cacheResponseTokens += piece;
    _pendingTokens = {_currToken};

    if (_isValidUtf8(_cacheResponseTokens.c_str())) {
        std::string candidateTail = _response + _cacheResponseTokens;
        for (const auto& stopStr : _stopStrings) {
            if (candidateTail.size() >= stopStr.size() &&
                candidateTail.compare(candidateTail.size() - stopStr.size(), stopStr.size(), stopStr) == 0) {
                size_t keepLen = (_cacheResponseTokens.size() > stopStr.size())
                    ? (_cacheResponseTokens.size() - stopStr.size())
                    : 0;
                std::string prefix = _cacheResponseTokens.substr(0, keepLen);
                _cacheResponseTokens.clear();
                if (!prefix.empty()) {
                    _response += prefix;
                    _stopOnNextLoop = true;
                    return prefix;
                }
                return _finishCompletion();
            }
        }

        _response += _cacheResponseTokens;
        std::string valid_utf8_piece = _cacheResponseTokens;
        _cacheResponseTokens.clear();

        if (_maxResponseTokens > 0 && !_insideThink && _generatedOutputTokens >= _maxResponseTokens) {
            if (endsAtNaturalBoundary(_response) || _generatedOutputTokens >= _maxResponseTokens + 24) {
                LOGi("Response length budget reached (%d / %d tokens). Finishing cleanly.",
                     _generatedOutputTokens, _maxResponseTokens);
                _stopOnNextLoop = true;
            }
        }

        return valid_utf8_piece;
    }

    return "";
}

void
LLMInference::stopCompletion() {
    _abortRequested.store(true, std::memory_order_relaxed);
}

LLMInference::~LLMInference() {
    _abortRequested.store(true, std::memory_order_relaxed);
    _messages.clear();
    _evaluatedTokens.clear();
    _tokensToPrefill.clear();
    _pendingTokens.clear();
    _chatTemplates.reset();
    if (_ctx) llama_free(_ctx);
    if (_model) llama_model_free(_model);
    if (_sampler) llama_sampler_free(_sampler);
}
