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
#include <cstring>
#include <iomanip>
#include <iostream>

#define TAG "[LocianInference-Cpp]"
#define LOGi(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGe(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

void
LLMInference::loadModel(const char *model_path, float minP, float temperature, float topP,
                        float repeatPenalty, int repeatLastN, bool storeChats, long contextSize,
                        const char *chatTemplate, const char *systemPrompt, int nThreads,
                        bool useMmap, bool useMlock) {
    LOGi("loading model from: %s (threads: %d, ctx: %ld, topP: %.2f, minP: %.2f, repPen: %.2f, mmap: %d)",
         model_path, nThreads, contextSize, topP, minP, repeatPenalty, useMmap);

    ggml_backend_load_all();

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

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = contextSize;
    ctx_params.n_batch = contextSize;
    ctx_params.n_threads = nThreads;
    ctx_params.no_perf = true;

    _ctx = llama_init_from_model(_model, ctx_params);
    if (!_ctx) {
        LOGe("llama_init_from_model() returned null");
        throw std::runtime_error("llama_init_from_model() returned null");
    }

    llama_sampler_chain_params sampler_params = llama_sampler_chain_default_params();
    sampler_params.no_perf = true;
    _sampler = llama_sampler_chain_init(sampler_params);

    if (repeatPenalty > 1.0f && repeatLastN > 0) {
        int32_t nVocab = llama_vocab_n_tokens(llama_model_get_vocab(_model));
        llama_sampler_chain_add(_sampler, llama_sampler_init_penalties(
            nVocab,
            repeatLastN,
            repeatPenalty,
            0.05f,
            0.05f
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

    _formattedMessages = std::vector<char>(llama_n_ctx(_ctx));
    _messages.clear();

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
    this->_storeChats = storeChats;
}

void
LLMInference::addChatMessage(const char *message, const char *role) {
    if (message && role) {
        _messages.push_back({role, message});
    }
}

void
LLMInference::clearMessages() {
    _messages.clear();
    _response.clear();
    _cacheResponseTokens.clear();
    _promptPrefilledThink = false;
    _insideThink = false;
    _thinkingTokens = 0;
    _forceTokens.clear();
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
    llama_memory_clear(llama_get_memory(_ctx), false);
    llama_sampler_reset(_sampler);
    _cacheResponseTokens.clear();

    if (!_storeChats) {
        _formattedMessages.clear();
        _formattedMessages = std::vector<char>(llama_n_ctx(_ctx));
    }
    _responseGenerationTime = 0;
    _responseNumTokens = 0;
    _timeToFirstToken       = 0;
    _isPrefill              = true;

    // Ensure system prompt is at the beginning if configured
    if (!_systemPrompt.empty()) {
        if (_messages.empty() || _messages[0].role != "system") {
            _messages.insert(_messages.begin(), {"system", _systemPrompt});
        }
    }

    addChatMessage(query, "user");

    auto applyTemplate = [&](const std::vector<ChatMessage>& msgs) -> std::pair<std::string, bool> {
        std::vector<common_chat_msg> chatMsgs;
        chatMsgs.reserve(msgs.size());
        for (const ChatMessage& message : msgs) {
            common_chat_msg msg;
            msg.role    = message.role;
            msg.content = message.content;
            chatMsgs.push_back(msg);
        }
        auto templates = common_chat_templates_init(_model, _chatTemplate.c_str());

        common_chat_templates_inputs inputs;
        inputs.messages = chatMsgs;
        inputs.use_jinja = true;
        // NOTE: We deliberately do NOT define inputs.chat_template_kwargs["tools"].
        // When tools is defined, models like LLaMA 3.2 switch to JSON function-calling mode!

        std::string promptStr;
        bool usedJinja = true;
        try {
            promptStr = common_chat_templates_apply(templates.get(), inputs).prompt.str();
        } catch (const std::exception &e) {
            LOGe("Jinja template failed: %s — retrying with legacy renderer", e.what());
            inputs.use_jinja = false;
            inputs.chat_template_kwargs.clear();
            promptStr = common_chat_templates_apply(templates.get(), inputs).prompt.str();
            usedJinja = false;
        }
        return {promptStr, usedJinja};
    };

    auto [prompt, usedJinja] = applyTemplate(_messages);
    _promptTokens = common_tokenize(llama_model_get_vocab(_model), prompt, true, true);

    // Sliding window context management:
    // Reserve at least 384 tokens for generation to prevent abrupt context exhaustion.
    uint32_t contextSize = llama_n_ctx(_ctx);
    size_t reserveTokens = (contextSize > 512) ? 384 : (contextSize / 4);
    size_t maxPromptTokens = (contextSize > reserveTokens) ? (contextSize - reserveTokens) : contextSize;

    size_t systemOffset = (!_systemPrompt.empty() && !_messages.empty() && _messages[0].role == "system") ? 1 : 0;

    while (_promptTokens.size() > maxPromptTokens && (_messages.size() - systemOffset) > 2) {
        LOGi("Prompt tokens (%zu) exceed threshold (%zu). Sliding context window...", _promptTokens.size(), maxPromptTokens);
        // Erase the oldest non-system message turn (user query)
        _messages.erase(_messages.begin() + systemOffset);

        // Also erase the following assistant turn if present
        if ((_messages.size() - systemOffset) > 0 && _messages[systemOffset].role == "assistant") {
            _messages.erase(_messages.begin() + systemOffset);
        }

        auto [newPrompt, newJinja] = applyTemplate(_messages);
        prompt = newPrompt;
        usedJinja = newJinja;
        _promptTokens = common_tokenize(llama_model_get_vocab(_model), prompt, true, true);
    }

    _promptPrefilledThink = false;
    _insideThink = false;
    _thinkingTokens = 0;
    _forceTokens.clear();
    size_t lastThink = prompt.rfind("<think>");
    if (lastThink != std::string::npos) {
        size_t lastCloseThink = prompt.rfind("</think>");
        if (lastCloseThink == std::string::npos || lastCloseThink < lastThink) {
            _promptPrefilledThink = true;
            _insideThink = true;
            LOGi("Detected unclosed <think> tag prefilled in prompt");
        }
    }

    delete _batch;
    _batch = new llama_batch(llama_batch_get_one(_promptTokens.data(), _promptTokens.size()));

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

std::string
LLMInference::completionLoop() {
    if (_promptPrefilledThink) {
        _promptPrefilledThink = false;
        _insideThink = true;
        _thinkingTokens = 0;
        _response += "<think>\n";
        return "<think>\n";
    }

    uint32_t contextSize = llama_n_ctx(_ctx);
    _nCtxUsed = llama_memory_seq_pos_max(llama_get_memory(_ctx), 0) + 1;
    if (_nCtxUsed + _batch->n_tokens >= contextSize - 4) {
        LOGi("Context size capacity reached (%d / %u). Concluding response gracefully.", _nCtxUsed, contextSize);
        if (_insideThink) {
            _response += "\n</think>\n";
            _insideThink = false;
        }
        if (_storeChats && !_response.empty()) {
            addChatMessage(_response.c_str(), "assistant");
        }
        _response.clear();
        return "[EOG]";
    }

    auto start = ggml_time_us();
    if (llama_decode(_ctx, *_batch) < 0) {
        throw std::runtime_error("llama_decode() failed");
    }

    _currToken = llama_sampler_sample(_sampler, _ctx, -1);
    auto end   = ggml_time_us();

    if (_isPrefill) {
        _isPrefill = false;
        _timeToFirstToken = (end - start);
    } else {
        _responseGenerationTime += (end - start);
        _responseNumTokens += 1;
    }

    const struct llama_vocab *vocab = llama_model_get_vocab(_model);
    if (llama_vocab_is_eog(vocab, _currToken) ||
        _currToken == llama_vocab_eos(vocab) ||
        _currToken == llama_vocab_eot(vocab)) {
        if (_insideThink) {
            _response += "\n</think>\n";
            _insideThink = false;
        }
        if (_storeChats && !_response.empty()) {
            addChatMessage(_response.c_str(), "assistant");
        }
        _response.clear();
        return "[EOG]";
    }

    std::string piece = common_token_to_piece(_ctx, _currToken, true);

    // Stop token cleanup: don't emit raw end tokens to the user
    if (piece == "<|eot_id|>" || piece == "<|end_of_text|>" || piece == "<|im_end|>" || piece == "<end_of_turn>") {
        if (_insideThink) {
            _response += "\n</think>\n";
            _insideThink = false;
        }
        if (_storeChats && !_response.empty()) {
            addChatMessage(_response.c_str(), "assistant");
        }
        _response.clear();
        return "[EOG]";
    }

    // Thinking state tracking & budget enforcement:
    if (piece.find("<think>") != std::string::npos) {
        _insideThink = true;
    }

    if (_insideThink) {
        _thinkingTokens++;
        if (piece.find("</think>") != std::string::npos) {
            _insideThink = false;
        } else if (_thinkingTokens >= _maxThinkingTokens) {
            LOGi("Thinking token budget reached (%d tokens). Force-closing <think> tag.", _thinkingTokens);
            _insideThink = false;

            // Prepare tokens to decode </think>\n on next step so model transitions to answer
            _forceTokens = common_tokenize(vocab, "\n</think>\n\n", false, false);
            delete _batch;
            if (!_forceTokens.empty()) {
                _batch = new llama_batch(llama_batch_get_one(_forceTokens.data(), _forceTokens.size()));
            } else {
                _batch = new llama_batch(llama_batch_get_one(&_currToken, 1));
            }

            std::string closeChunk = piece + "\n</think>\n\n";
            _response += closeChunk;
            _cacheResponseTokens.clear();
            return closeChunk;
        }
    }

    _cacheResponseTokens += piece;

    delete _batch;
    _batch = new llama_batch(llama_batch_get_one(&_currToken, 1));

    if (_isValidUtf8(_cacheResponseTokens.c_str())) {
        _response += _cacheResponseTokens;
        std::string valid_utf8_piece = _cacheResponseTokens;
        _cacheResponseTokens.clear();
        return valid_utf8_piece;
    }

    return "";
}

void
LLMInference::stopCompletion() {
    if (_insideThink) {
        _response += "\n</think>\n";
        _insideThink = false;
    }
    if (_storeChats && !_response.empty()) {
        addChatMessage(_response.c_str(), "assistant");
    }
    _response.clear();
}

LLMInference::~LLMInference() {
    _messages.clear();
    if (_ctx) llama_free(_ctx);
    if (_model) llama_model_free(_model);
    delete _batch;
    if (_sampler) llama_sampler_free(_sampler);
}
