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

#pragma once
#include "chat.h"
#include "common.h"
#include "llama.h"
#include <string>
#include <vector>

struct ChatMessage {
    std::string role;
    std::string content;
};

class LLMInference {
    llama_context* _ctx       = nullptr;
    llama_model*   _model     = nullptr;
    llama_sampler* _sampler   = nullptr;
    llama_token    _currToken = 0;
    llama_batch*   _batch     = nullptr;

    std::vector<ChatMessage> _messages;
    std::vector<char>        _formattedMessages;
    std::vector<llama_token> _promptTokens;
    std::string              _chatTemplate;
    std::string              _systemPrompt;

    std::string _response;
    std::string _cacheResponseTokens;
    bool _storeChats = false;
    bool _promptPrefilledThink = false;
    bool _insideThink = false;
    int  _thinkingTokens = 0;
    int  _maxThinkingTokens = 384;
    std::vector<llama_token> _forceTokens;

    int64_t _responseGenerationTime = 0;
    long    _responseNumTokens      = 0;
    int64_t _timeToFirstToken       = 0;
    bool _isPrefill = false;

    int _nCtxUsed = 0;

    bool _isValidUtf8(const char* response);

public:
    void loadModel(const char* modelPath, float minP, float temperature, float topP,
                   float repeatPenalty, int repeatLastN, bool storeChats, long contextSize,
                   const char* chatTemplate, const char* systemPrompt, int nThreads,
                   bool useMmap, bool useMlock);

    void addChatMessage(const char* message, const char* role);

    void clearMessages();

    float getResponseGenerationSpeed() const;

    float getTimeToFirstToken() const;

    int getContextSizeUsed() const;

    bool startCompletion(const char* query);

    std::string completionLoop();

    void stopCompletion();

    ~LLMInference();
};
