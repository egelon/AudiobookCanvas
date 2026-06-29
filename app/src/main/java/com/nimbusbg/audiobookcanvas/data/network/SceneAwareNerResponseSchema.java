package com.nimbusbg.audiobookcanvas.data.network;

/**
 * Scene-aware extension of {@link CharacterLinesResponseSchema}: the same per-chunk
 * NER output ({@code characterLines} + {@code characters}) plus a top-level
 * {@code scenes} array used by the LLM scene analyzer (Task 10).
 *
 * <p>Each scene object: {@code start_line}/{@code end_line} (0-based line indices into
 * the chunk's input lines, {@code end_line} INCLUSIVE), {@code valence}/{@code arousal}
 * (numbers, the raw mood signal — atmosphere families + intensity are derived later),
 * {@code primary}/{@code secondary} (the model's best-guess atmosphere words, advisory),
 * {@code description}, {@code participants} (canonical names), and the carry-forward
 * flags {@code continues_open} / {@code open_at_end}.
 *
 * <p>{@code strict:true}, {@code additionalProperties:false}, all properties required —
 * matching the existing NER schema's structured-output guarantees.
 */
public class SceneAwareNerResponseSchema
{
    private String schema;

    public SceneAwareNerResponseSchema()
    {
        schema = "{\n" +
                "  \"name\": \"scene_aware_ner_response\",\n" +
                "  \"strict\": true,\n" +
                "  \"schema\": {\n" +
                "    \"type\": \"object\",\n" +
                "    \"properties\": {\n" +
                "      \"characterLines\": {\n" +
                "        \"type\": \"array\",\n" +
                "        \"items\": {\n" +
                "          \"type\": \"object\",\n" +
                "          \"properties\": {\n" +
                "            \"reasoning\": {\n" +
                "              \"type\": \"string\"\n" +
                "            },\n" +
                "            \"line\": {\n" +
                "              \"type\": \"string\"\n" +
                "            },\n" +
                "            \"character\": {\n" +
                "              \"type\": \"string\"\n" +
                "            },\n" +
                "            \"surface_form\": {\n" +
                "              \"type\": \"string\"\n" +
                "            },\n" +
                "            \"canonical_name\": {\n" +
                "              \"type\": \"string\"\n" +
                "            },\n" +
                "            \"is_new_entity\": {\n" +
                "              \"type\": \"boolean\"\n" +
                "            },\n" +
                "            \"confidence\": {\n" +
                "              \"type\": \"number\"\n" +
                "            }\n" +
                "          },\n" +
                "          \"required\": [\n" +
                "            \"reasoning\",\n" +
                "            \"line\",\n" +
                "            \"character\",\n" +
                "            \"surface_form\",\n" +
                "            \"canonical_name\",\n" +
                "            \"is_new_entity\",\n" +
                "            \"confidence\"\n" +
                "          ],\n" +
                "          \"additionalProperties\": false\n" +
                "        }\n" +
                "      },\n" +
                "      \"characters\": {\n" +
                "        \"type\": \"array\",\n" +
                "        \"items\": {\n" +
                "          \"type\": \"object\",\n" +
                "          \"properties\": {\n" +
                "            \"character\": {\n" +
                "              \"type\": \"string\"\n" +
                "            },\n" +
                "            \"gender\": {\n" +
                "              \"enum\": [\n" +
                "                \"male\",\n" +
                "                \"female\",\n" +
                "                \"unknown\"\n" +
                "              ]\n" +
                "            }\n" +
                "          },\n" +
                "          \"required\": [\n" +
                "            \"character\",\n" +
                "            \"gender\"\n" +
                "          ],\n" +
                "          \"additionalProperties\": false\n" +
                "        }\n" +
                "      },\n" +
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
                "      \"characterLines\",\n" +
                "      \"characters\",\n" +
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
