package com.nimbusbg.audiobookcanvas.data.network;

import java.util.List;

public class GptChatRequest
{
    String model;
    private List<GptChatMessage> messages;

    // Reasoning models (e.g. gpt-6.2-sol) use these instead of the classic sampling
    // params: they reject temperature/top_p/frequency_penalty/presence_penalty and
    // require max_completion_tokens in place of max_tokens. Both are nullable so Gson
    // omits them from the JSON when unset.
    private String reasoning_effort;
    private Integer max_completion_tokens;

    private GptResponseFormat response_format;

    // Add getters and setters.

    public String getModel()
    {
        return model;
    }

    public void setModel(String model)
    {
        this.model = model;
    }

    public List<GptChatMessage> getMessages()
    {
        return messages;
    }

    public void setMessages(List<GptChatMessage> messages)
    {
        this.messages = messages;
    }

    public String getReasoning_effort()
    {
        return reasoning_effort;
    }

    public void setReasoning_effort(String reasoning_effort)
    {
        this.reasoning_effort = reasoning_effort;
    }

    public Integer getMax_completion_tokens()
    {
        return max_completion_tokens;
    }

    public void setMax_completion_tokens(Integer max_completion_tokens)
    {
        this.max_completion_tokens = max_completion_tokens;
    }

    public GptResponseFormat getResponse_format()
    {
        return response_format;
    }

    public void setResponse_format(GptResponseFormat response_format)
    {
        this.response_format = response_format;
    }
}
