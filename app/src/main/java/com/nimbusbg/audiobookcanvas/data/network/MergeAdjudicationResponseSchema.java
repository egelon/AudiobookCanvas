package com.nimbusbg.audiobookcanvas.data.network;

public class MergeAdjudicationResponseSchema
{
    private String schema;

    public MergeAdjudicationResponseSchema()
    {
        schema = "{\n" +
                "  \"name\": \"merge_adjudication_response\",\n" +
                "  \"strict\": true,\n" +
                "  \"schema\": {\n" +
                "    \"type\": \"object\",\n" +
                "    \"properties\": {\n" +
                "      \"groups\": {\n" +
                "        \"type\": \"array\",\n" +
                "        \"items\": {\n" +
                "          \"type\": \"object\",\n" +
                "          \"properties\": {\n" +
                "            \"canonical_name\": { \"type\": \"string\" },\n" +
                "            \"members\": {\n" +
                "              \"type\": \"array\",\n" +
                "              \"items\": { \"type\": \"string\" }\n" +
                "            },\n" +
                "            \"confidence\": { \"type\": \"number\" }\n" +
                "          },\n" +
                "          \"required\": [\"canonical_name\", \"members\", \"confidence\"],\n" +
                "          \"additionalProperties\": false\n" +
                "        }\n" +
                "      }\n" +
                "    },\n" +
                "    \"required\": [\"groups\"],\n" +
                "    \"additionalProperties\": false\n" +
                "  }\n" +
                "}";
    }

    public String getSchema()
    {
        return schema;
    }
}
