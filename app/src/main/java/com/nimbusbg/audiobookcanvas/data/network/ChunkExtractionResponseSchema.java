package com.nimbusbg.audiobookcanvas.data.network;

/**
 * Strict response schema for the UNIFIED per-chunk extraction call.
 *
 * <p>This single gpt-5.4 reasoning response replaces what used to be several
 * separate LLM round-trips (book profiling, cast building, scene detection, and
 * NER). For each processed chunk the model returns all four sections at once:
 *
 * <ul>
 *   <li>{@code book_profile} — language, title, author, and a genre guess with a
 *       confidence score and short reasoning.</li>
 *   <li>{@code cast} — the characters seen so far, each with a canonical name,
 *       aliases, and coarse attributes (gender, age, narrative role, prominence).</li>
 *   <li>{@code scene_breakdown} — the chunk split into scenes, each carrying a
 *       {@code start_line}/{@code end_line} range (inclusive), a raw mood signal
 *       ({@code valence}/{@code arousal}), a description, participants,
 *       carry-forward flags ({@code continues_open}/{@code open_at_end}), and a
 *       list of {@code sound_cues} (ambience beds and one-shots).</li>
 *   <li>{@code ner_block} — the per-line dialogue/narration attribution the audio
 *       pipeline consumes (same shape as {@code CharacterLinesResponseSchema}'s
 *       {@code characterLines} items).</li>
 * </ul>
 *
 * <p>{@code strict:true}; every object sets {@code additionalProperties:false} and
 * lists all of its properties in {@code required}. Object nesting is kept shallow
 * (deepest path: root -&gt; scene_breakdown item -&gt; sound_cues item = 3 object
 * levels, well under the 5-level ceiling).
 */
public class ChunkExtractionResponseSchema
{
    private String schema;

    public ChunkExtractionResponseSchema()
    {
        schema = "{\n" +
                "  \"name\": \"chunk_extraction_response\",\n" +
                "  \"strict\": true,\n" +
                "  \"schema\": {\n" +
                "    \"type\": \"object\",\n" +
                "    \"properties\": {\n" +
                "      \"book_profile\": {\n" +
                "        \"type\": \"object\",\n" +
                "        \"properties\": {\n" +
                "          \"language\": {\n" +
                "            \"type\": \"string\"\n" +
                "          },\n" +
                "          \"title\": {\n" +
                "            \"type\": \"string\"\n" +
                "          },\n" +
                "          \"author\": {\n" +
                "            \"type\": \"string\"\n" +
                "          },\n" +
                "          \"genre\": {\n" +
                "            \"type\": \"string\"\n" +
                "          },\n" +
                "          \"genre_confidence\": {\n" +
                "            \"type\": \"number\"\n" +
                "          },\n" +
                "          \"genre_reasoning\": {\n" +
                "            \"type\": \"string\"\n" +
                "          }\n" +
                "        },\n" +
                "        \"required\": [\n" +
                "          \"language\",\n" +
                "          \"title\",\n" +
                "          \"author\",\n" +
                "          \"genre\",\n" +
                "          \"genre_confidence\",\n" +
                "          \"genre_reasoning\"\n" +
                "        ],\n" +
                "        \"additionalProperties\": false\n" +
                "      },\n" +
                "      \"cast\": {\n" +
                "        \"type\": \"array\",\n" +
                "        \"items\": {\n" +
                "          \"type\": \"object\",\n" +
                "          \"properties\": {\n" +
                "            \"canonical_name\": {\n" +
                "              \"type\": \"string\"\n" +
                "            },\n" +
                "            \"aliases\": {\n" +
                "              \"type\": \"array\",\n" +
                "              \"items\": {\n" +
                "                \"type\": \"string\"\n" +
                "              }\n" +
                "            },\n" +
                "            \"gender\": {\n" +
                "              \"enum\": [\n" +
                "                \"male\",\n" +
                "                \"female\",\n" +
                "                \"unknown\"\n" +
                "              ]\n" +
                "            },\n" +
                "            \"age\": {\n" +
                "              \"enum\": [\n" +
                "                \"child\",\n" +
                "                \"young\",\n" +
                "                \"adult\",\n" +
                "                \"old\",\n" +
                "                \"unknown\"\n" +
                "              ]\n" +
                "            },\n" +
                "            \"role\": {\n" +
                "              \"enum\": [\n" +
                "                \"protagonist\",\n" +
                "                \"antagonist\",\n" +
                "                \"deuteragonist\",\n" +
                "                \"mentor\",\n" +
                "                \"love_interest\",\n" +
                "                \"ally\",\n" +
                "                \"foil\",\n" +
                "                \"comic_relief\",\n" +
                "                \"other\"\n" +
                "              ]\n" +
                "            },\n" +
                "            \"prominence\": {\n" +
                "              \"enum\": [\n" +
                "                \"major\",\n" +
                "                \"secondary\",\n" +
                "                \"minor\",\n" +
                "                \"background\"\n" +
                "              ]\n" +
                "            }\n" +
                "          },\n" +
                "          \"required\": [\n" +
                "            \"canonical_name\",\n" +
                "            \"aliases\",\n" +
                "            \"gender\",\n" +
                "            \"age\",\n" +
                "            \"role\",\n" +
                "            \"prominence\"\n" +
                "          ],\n" +
                "          \"additionalProperties\": false\n" +
                "        }\n" +
                "      },\n" +
                "      \"scene_breakdown\": {\n" +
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
                "            },\n" +
                "            \"sound_cues\": {\n" +
                "              \"type\": \"array\",\n" +
                "              \"items\": {\n" +
                "                \"type\": \"object\",\n" +
                "                \"properties\": {\n" +
                // NOTE: 'key' is a plain string for now; it will be constrained to the
                // SemanticVocabulary enum in a later phase (do NOT enum-constrain it yet).
                "                  \"key\": {\n" +
                "                    \"type\": \"string\"\n" +
                "                  },\n" +
                "                  \"role\": {\n" +
                "                    \"enum\": [\n" +
                "                      \"bed\",\n" +
                "                      \"oneshot\"\n" +
                "                    ]\n" +
                "                  },\n" +
                "                  \"intensity\": {\n" +
                "                    \"type\": \"integer\"\n" +
                "                  },\n" +
                "                  \"prominence\": {\n" +
                "                    \"type\": \"integer\"\n" +
                "                  },\n" +
                "                  \"density_per_min\": {\n" +
                "                    \"type\": \"integer\"\n" +
                "                  },\n" +
                "                  \"distance\": {\n" +
                "                    \"enum\": [\n" +
                "                      \"far\",\n" +
                "                      \"mid\",\n" +
                "                      \"near\"\n" +
                "                    ]\n" +
                "                  }\n" +
                "                },\n" +
                "                \"required\": [\n" +
                "                  \"key\",\n" +
                "                  \"role\",\n" +
                "                  \"intensity\",\n" +
                "                  \"prominence\",\n" +
                "                  \"density_per_min\",\n" +
                "                  \"distance\"\n" +
                "                ],\n" +
                "                \"additionalProperties\": false\n" +
                "              }\n" +
                "            }\n" +
                "          },\n" +
                "          \"required\": [\n" +
                "            \"start_line\",\n" +
                "            \"end_line\",\n" +
                "            \"valence\",\n" +
                "            \"arousal\",\n" +
                "            \"description\",\n" +
                "            \"participants\",\n" +
                "            \"continues_open\",\n" +
                "            \"open_at_end\",\n" +
                "            \"sound_cues\"\n" +
                "          ],\n" +
                "          \"additionalProperties\": false\n" +
                "        }\n" +
                "      },\n" +
                "      \"ner_block\": {\n" +
                "        \"type\": \"array\",\n" +
                "        \"items\": {\n" +
                "          \"type\": \"object\",\n" +
                "          \"properties\": {\n" +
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
                "            \"line\",\n" +
                "            \"character\",\n" +
                "            \"surface_form\",\n" +
                "            \"canonical_name\",\n" +
                "            \"is_new_entity\",\n" +
                "            \"confidence\"\n" +
                "          ],\n" +
                "          \"additionalProperties\": false\n" +
                "        }\n" +
                "      }\n" +
                "    },\n" +
                "    \"required\": [\n" +
                "      \"book_profile\",\n" +
                "      \"cast\",\n" +
                "      \"scene_breakdown\",\n" +
                "      \"ner_block\"\n" +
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
