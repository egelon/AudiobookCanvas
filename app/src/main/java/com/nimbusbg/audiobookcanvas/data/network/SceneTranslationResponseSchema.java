package com.nimbusbg.audiobookcanvas.data.network;

/**
 * Strict response schema for the per-scene TRANSLATION call
 * (see {@code GptApiRepository.translateScene}, Phase 6 of the 2026-07-04
 * scene-anchored plan, Amendment D).
 *
 * <p>One {@code gpt-6.2-sol} call translates ONE scene's lines into a target
 * language. The response carries two top-level sections:
 *
 * <ul>
 *   <li>{@code translations} — exactly one {@code {id, text}} object per input
 *       line id: {@code id} echoes the input line's id, {@code text} is the
 *       literary translation of that line (line boundaries preserved — the
 *       model must never merge or split lines).</li>
 *   <li>{@code glossary_additions} — {@code {source, rendering}} pairs for any
 *       NEW name/term rendering the model introduced in this scene, so later
 *       scenes reuse the same rendering (may be empty).</li>
 * </ul>
 *
 * <p>{@code strict:true}; every object sets {@code additionalProperties:false}
 * and lists all of its properties in {@code required}.
 */
public class SceneTranslationResponseSchema
{
    private String schema;

    public SceneTranslationResponseSchema()
    {
        schema = "{\n" +
                "  \"name\": \"scene_translation_response\",\n" +
                "  \"strict\": true,\n" +
                "  \"schema\": {\n" +
                "    \"type\": \"object\",\n" +
                "    \"properties\": {\n" +
                "      \"translations\": {\n" +
                "        \"type\": \"array\",\n" +
                "        \"items\": {\n" +
                "          \"type\": \"object\",\n" +
                "          \"properties\": {\n" +
                "            \"id\": {\n" +
                "              \"type\": \"integer\"\n" +
                "            },\n" +
                "            \"text\": {\n" +
                "              \"type\": \"string\"\n" +
                "            }\n" +
                "          },\n" +
                "          \"required\": [\n" +
                "            \"id\",\n" +
                "            \"text\"\n" +
                "          ],\n" +
                "          \"additionalProperties\": false\n" +
                "        }\n" +
                "      },\n" +
                "      \"glossary_additions\": {\n" +
                "        \"type\": \"array\",\n" +
                "        \"items\": {\n" +
                "          \"type\": \"object\",\n" +
                "          \"properties\": {\n" +
                "            \"source\": {\n" +
                "              \"type\": \"string\"\n" +
                "            },\n" +
                "            \"rendering\": {\n" +
                "              \"type\": \"string\"\n" +
                "            }\n" +
                "          },\n" +
                "          \"required\": [\n" +
                "            \"source\",\n" +
                "            \"rendering\"\n" +
                "          ],\n" +
                "          \"additionalProperties\": false\n" +
                "        }\n" +
                "      }\n" +
                "    },\n" +
                "    \"required\": [\n" +
                "      \"translations\",\n" +
                "      \"glossary_additions\"\n" +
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
