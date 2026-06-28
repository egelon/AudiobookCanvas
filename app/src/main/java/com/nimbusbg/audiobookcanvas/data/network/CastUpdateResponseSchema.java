package com.nimbusbg.audiobookcanvas.data.network;

public class CastUpdateResponseSchema
{
    private String schema;

    public CastUpdateResponseSchema()
    {
        schema = "{\n" +
                "  \"name\": \"cast_update_response\",\n" +
                "  \"strict\": true,\n" +
                "  \"schema\": {\n" +
                "    \"type\": \"object\",\n" +
                "    \"properties\": {\n" +
                "      \"characters\": {\n" +
                "        \"type\": \"array\",\n" +
                "        \"items\": {\n" +
                "          \"type\": \"object\",\n" +
                "          \"properties\": {\n" +
                "            \"canonical_name\": { \"type\": \"string\" },\n" +
                "            \"aliases\": {\n" +
                "              \"type\": \"array\",\n" +
                "              \"items\": { \"type\": \"string\" }\n" +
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
                "            }\n" +
                "          },\n" +
                "          \"required\": [\"canonical_name\", \"aliases\", \"gender\", \"age\"],\n" +
                "          \"additionalProperties\": false\n" +
                "        }\n" +
                "      }\n" +
                "    },\n" +
                "    \"required\": [\"characters\"],\n" +
                "    \"additionalProperties\": false\n" +
                "  }\n" +
                "}";
    }

    public String getSchema()
    {
        return schema;
    }
}
