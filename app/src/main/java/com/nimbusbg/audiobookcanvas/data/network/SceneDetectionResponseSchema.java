package com.nimbusbg.audiobookcanvas.data.network;

/**
 * Strict response schema for the DEDICATED scene-detection call (separate from NER).
 *
 * <p>Scene detection used to be folded into the NER completion
 * (a combined scene-aware NER schema); that made a single gpt-6.2-sol reasoning
 * response large enough to routinely blow the network read timeout. Scene detection
 * is now its own LLM call (used only when an OpenAI key is present; the free tier
 * uses the on-device analyzer instead), so this schema returns ONLY a top-level
 * {@code scenes} array — the same scene object shape the
 * {@code LlmSceneAnalyzer.parseChunkScenes} parser expects.
 *
 * <p>Each scene object: {@code start_line}/{@code end_line} (0-based line indices into
 * the chunk's input lines, {@code end_line} INCLUSIVE), {@code valence}/{@code arousal}
 * (numbers — the raw mood signal; atmosphere families + intensity are derived later),
 * {@code primary}/{@code secondary} (advisory atmosphere words), {@code description},
 * {@code participants} (canonical names), and the carry-forward flags
 * {@code continues_open} / {@code open_at_end}.
 *
 * <p>{@code strict:true}, {@code additionalProperties:false}, all properties required.
 */
public class SceneDetectionResponseSchema
{
    private String schema;

    public SceneDetectionResponseSchema()
    {
        schema = "{\n" +
                "  \"name\": \"scene_detection_response\",\n" +
                "  \"strict\": true,\n" +
                "  \"schema\": {\n" +
                "    \"type\": \"object\",\n" +
                "    \"properties\": {\n" +
                "      \"scenes\": {\n" +
                "        \"type\": \"array\",\n" +
                "        \"items\": {\n" +
                "          \"type\": \"object\",\n" +
                "          \"properties\": {\n" +
                "            \"start_line\": {\n" +
                "              \"type\": \"integer\"\n" +
                "            },\n" +
                "            \"end_line\": {\n" +
                "              \"type\": \"integer\"\n" +
                "            },\n" +
                "            \"valence\": {\n" +
                "              \"type\": \"number\"\n" +
                "            },\n" +
                "            \"arousal\": {\n" +
                "              \"type\": \"number\"\n" +
                "            },\n" +
                "            \"primary\": {\n" +
                "              \"type\": \"string\"\n" +
                "            },\n" +
                "            \"secondary\": {\n" +
                "              \"type\": \"string\"\n" +
                "            },\n" +
                "            \"description\": {\n" +
                "              \"type\": \"string\"\n" +
                "            },\n" +
                "            \"participants\": {\n" +
                "              \"type\": \"array\",\n" +
                "              \"items\": {\n" +
                "                \"type\": \"string\"\n" +
                "              }\n" +
                "            },\n" +
                "            \"continues_open\": {\n" +
                "              \"type\": \"boolean\"\n" +
                "            },\n" +
                "            \"open_at_end\": {\n" +
                "              \"type\": \"boolean\"\n" +
                "            }\n" +
                "          },\n" +
                "          \"required\": [\n" +
                "            \"start_line\",\n" +
                "            \"end_line\",\n" +
                "            \"valence\",\n" +
                "            \"arousal\",\n" +
                "            \"primary\",\n" +
                "            \"secondary\",\n" +
                "            \"description\",\n" +
                "            \"participants\",\n" +
                "            \"continues_open\",\n" +
                "            \"open_at_end\"\n" +
                "          ],\n" +
                "          \"additionalProperties\": false\n" +
                "        }\n" +
                "      }\n" +
                "    },\n" +
                "    \"required\": [\n" +
                "      \"scenes\"\n" +
                "    ],\n" +
                "    \"additionalProperties\": false\n" +
                "  }\n" +
                "}";
    }

    public String getSchema()
    {
        return schema;
    }
}
