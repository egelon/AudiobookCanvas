package com.nimbusbg.audiobookcanvas.data.network;

public class CharacterLinesResponseSchema
{
    private String schema;
    
    public CharacterLinesResponseSchema()
    {
        schema = "{\n" +
                "  \"name\": \"character_lines_response\",\n" +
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
                "      }\n" +
                "    },\n" +
                "    \"required\": [\n" +
                "      \"characterLines\",\n" +
                "      \"characters\"\n" +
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
