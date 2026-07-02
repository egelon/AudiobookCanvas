package com.nimbusbg.audiobookcanvas.data.network;

import java.util.Arrays;
import java.util.List;

public class LineItemSchemaProperties
{
    private String type;
    private LineProperties properties;
    private List<String> required;
    private boolean additionalProperties;

    public LineItemSchemaProperties() {
        this.type = "object";
        this.properties = new LineProperties();
        // Arrays.asList, not List.of — java.util.List.of is Android API 30+ and
        // minSdk is 29 with no core-library desugaring (NoSuchMethodError on Android 10).
        this.required = Arrays.asList("line", "character");
        this.additionalProperties = false;
    }
}
